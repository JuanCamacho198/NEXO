//! Addon resource fetch — Tauri command + transport guards.
//!
//! Transport guards only: HTTPS pre-check, SSRF address guard (literal host
//! classification, DNS vetting, pinned connections, manual redirects), 64KB
//! streaming cap, Nexo UA, no cookie store. Manifest JSON validation lives in
//! TS/Kotlin (`validateManifest` / `ManifestValidator`) so both platforms share
//! it.

use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::time::Duration;

use crate::state::AppState;
use serde::Serialize;

use super::CommandError;

pub const ADDON_MAX_BYTES: u64 = 64 * 1024;
pub const ADDON_USER_AGENT: &str = "Nexo/Desktop (contact: TBD)";
pub const ADDON_ALLOW_LOCAL_SETTING_KEY: &str = "addons.allowLocalNetwork";

pub const ERR_HTTPS_REQUIRED: &str = "ADDON_FETCH_HTTPS_REQUIRED";
pub const ERR_TOO_LARGE: &str = "ADDON_FETCH_TOO_LARGE";
pub const ERR_BAD_CONTENT_TYPE: &str = "ADDON_FETCH_BAD_CONTENT_TYPE";
pub const ERR_INVALID_MANIFEST: &str = "ADDON_FETCH_INVALID_MANIFEST";
pub const ERR_NETWORK: &str = "ADDON_FETCH_NETWORK";
pub const ERR_BLOCKED_ADDRESS: &str = "ADDON_FETCH_BLOCKED_ADDRESS";

const ADDON_MAX_REDIRECTS: usize = 5;
const ADDON_CONNECT_TIMEOUT_S: u64 = 10;
const ADDON_REQUEST_TIMEOUT_S: u64 = 30;

#[derive(Debug)]
pub struct AddonFetchError {
    pub code: String,
    pub detail: String,
}

impl std::fmt::Display for AddonFetchError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.detail)
    }
}

impl std::error::Error for AddonFetchError {}

fn error(code: &str, detail: impl Into<String>) -> AddonFetchError {
    AddonFetchError { code: code.to_string(), detail: detail.into() }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AddonResource {
    pub status: u16,
    pub content_type: Option<String>,
    pub body: Vec<u8>,
    pub etag: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AddressClass {
    Public,
    Lan,
    Blocked,
}

pub fn classify_ip(ip: IpAddr) -> AddressClass {
    match ip {
        IpAddr::V4(v4) => classify_ipv4(v4),
        IpAddr::V6(v6) => classify_ipv6(v6),
    }
}

fn classify_ipv4(ip: Ipv4Addr) -> AddressClass {
    let [a, b, c, d] = ip.octets();
    if a == 0 {
        return AddressClass::Blocked;
    }
    if a == 127 || a == 10 {
        return AddressClass::Lan;
    }
    if a == 172 && (16..=31).contains(&b) {
        return AddressClass::Lan;
    }
    if a == 192 && b == 168 {
        return AddressClass::Lan;
    }
    if a == 100 && (64..=127).contains(&b) {
        return AddressClass::Lan;
    }
    if a == 169 && b == 254 {
        return if c == 169 && d == 254 { AddressClass::Blocked } else { AddressClass::Lan };
    }
    if a >= 224 {
        return AddressClass::Blocked;
    }
    if a == 192 && b == 0 && (c == 0 || c == 2) {
        return AddressClass::Blocked;
    }
    if a == 198 && b == 51 && c == 100 {
        return AddressClass::Blocked;
    }
    if a == 203 && b == 0 && c == 113 {
        return AddressClass::Blocked;
    }
    if a == 198 && (b == 18 || b == 19) {
        return AddressClass::Blocked;
    }
    if a == 192 && b == 88 && c == 99 {
        return AddressClass::Blocked;
    }
    AddressClass::Public
}

fn classify_ipv6(ip: Ipv6Addr) -> AddressClass {
    let segments = ip.segments();
    if segments.iter().all(|&group| group == 0) {
        return AddressClass::Blocked;
    }
    if ip == Ipv6Addr::LOCALHOST {
        return AddressClass::Lan;
    }
    if let Some(v4) = ip.to_ipv4_mapped() {
        return classify_ipv4(v4);
    }
    let g0 = segments[0];
    let g1 = segments[1];
    let g2 = segments[2];
    if g0 == 0x0064 && g1 == 0xff9b {
        return AddressClass::Blocked;
    }
    if g0 == 0x2002 {
        return AddressClass::Blocked;
    }
    if g0 == 0x2001 && (g1 == 0x0000 || g1 == 0x0db8 || (g1 == 0x0002 && g2 == 0)) {
        return AddressClass::Blocked;
    }
    if segments == [0xfd00, 0x0ec2, 0, 0, 0, 0, 0, 0x0254] {
        return AddressClass::Blocked;
    }
    if (g0 & 0xfe00) == 0xfc00 {
        return AddressClass::Lan;
    }
    if (g0 & 0xffc0) == 0xfe80 {
        return AddressClass::Lan;
    }
    if (g0 & 0xff00) == 0xff00 {
        return AddressClass::Blocked;
    }
    if (g0 & 0xe000) == 0x2000 {
        return AddressClass::Public;
    }
    AddressClass::Blocked
}

pub fn is_allowed_class(class: AddressClass, allow_local: bool) -> bool {
    class == AddressClass::Public || (allow_local && class == AddressClass::Lan)
}

fn is_decimal_number(part: &str) -> bool {
    !part.is_empty() && part.bytes().all(|byte| byte.is_ascii_digit())
}

fn is_hex_number(part: &str) -> bool {
    let Some(digits) = part.strip_prefix("0x").or_else(|| part.strip_prefix("0X")) else {
        return false;
    };
    !digits.is_empty() && digits.bytes().all(|byte| byte.is_ascii_hexdigit())
}

fn is_octal_number(part: &str) -> bool {
    part.len() > 1
        && part.starts_with('0')
        && part.bytes().all(|byte| (b'0'..=b'7').contains(&byte))
}

fn last_label(host: &str) -> Option<&str> {
    let mut labels: Vec<&str> = host.split('.').collect();
    if matches!(labels.last(), Some(&"")) {
        if labels.len() == 1 {
            return None;
        }
        labels.pop();
    }
    labels.last().copied()
}

fn looks_numeric_host(host: &str) -> bool {
    let Some(last) = last_label(host) else {
        return false;
    };
    if last.is_empty() {
        return false;
    }
    is_decimal_number(last) || is_hex_number(last)
}

fn parse_ipv4_loose(input: &str) -> Option<Ipv4Addr> {
    let mut parts: Vec<&str> = input.split('.').collect();
    if parts.len() > 1 && matches!(parts.last(), Some(&"")) {
        parts.pop();
    }
    if parts.is_empty() || parts.len() > 4 {
        return None;
    }
    let mut numbers: Vec<u64> = Vec::with_capacity(parts.len());
    for part in parts {
        if part.is_empty() {
            return None;
        }
        let value =
            if let Some(digits) = part.strip_prefix("0x").or_else(|| part.strip_prefix("0X")) {
                if digits.is_empty() || !digits.bytes().all(|byte| byte.is_ascii_hexdigit()) {
                    return None;
                }
                u64::from_str_radix(digits, 16).ok()?
            } else if part.len() > 1 && part.starts_with('0') {
                if !is_octal_number(part) {
                    return None;
                }
                u64::from_str_radix(part, 8).ok()?
            } else {
                if !is_decimal_number(part) {
                    return None;
                }
                part.parse::<u64>().ok()?
            };
        numbers.push(value);
    }
    let last_index = numbers.len() - 1;
    for &number in &numbers[..last_index] {
        if number > 255 {
            return None;
        }
    }
    let last = numbers[last_index];
    if last >= 256u64.pow(4 - last_index as u32) {
        return None;
    }
    let mut value = last;
    for (index, &number) in numbers[..last_index].iter().enumerate() {
        value += number * 256u64.pow(3 - index as u32);
    }
    if value > u32::MAX as u64 {
        return None;
    }
    Some(Ipv4Addr::from(value as u32))
}

fn parse_ipv6_literal(input: &str) -> AddressClass {
    match input.parse::<Ipv6Addr>() {
        Ok(ip) => classify_ip(IpAddr::V6(ip)),
        Err(_) => AddressClass::Blocked,
    }
}

/// Classify a URL host when it is an IP literal or localhost-like name.
/// Returns `None` for a domain name that needs DNS resolution.
pub fn classify_host_literal(host: &str) -> Option<AddressClass> {
    if host.is_empty() {
        return Some(AddressClass::Blocked);
    }
    if let Some(inner) = host.strip_prefix('[').and_then(|rest| rest.strip_suffix(']')) {
        return Some(parse_ipv6_literal(inner));
    }
    if host.contains(':') {
        return Some(parse_ipv6_literal(host));
    }
    let lower = host.to_ascii_lowercase();
    let without_trailing_dot = lower.strip_suffix('.').unwrap_or(&lower);
    if without_trailing_dot == "localhost" || without_trailing_dot.ends_with(".localhost") {
        return Some(AddressClass::Lan);
    }
    if looks_numeric_host(&lower) {
        let class = parse_ipv4_loose(&lower).map_or(AddressClass::Blocked, classify_ipv4);
        return Some(class);
    }
    None
}

/// Validate a target given the addresses it resolved to (or its literal IP).
/// Fails closed on an empty list or any disallowed address.
pub fn validate_resolved(
    host: &str,
    addrs: &[SocketAddr],
    allow_local: bool,
) -> Result<(), AddonFetchError> {
    if classify_host_literal(host).is_some_and(|class| !is_allowed_class(class, allow_local)) {
        return Err(error(ERR_BLOCKED_ADDRESS, format!("blocked address: {host}")));
    }
    if addrs.is_empty() {
        return Err(error(ERR_BLOCKED_ADDRESS, format!("no addresses resolved for {host}")));
    }
    for addr in addrs {
        if !is_allowed_class(classify_ip(addr.ip()), allow_local) {
            return Err(error(
                ERR_BLOCKED_ADDRESS,
                format!("blocked address {host} resolved to {}", addr.ip()),
            ));
        }
    }
    Ok(())
}

fn check_url_literal_host(parsed: &url::Url, allow_local: bool) -> Result<(), AddonFetchError> {
    let host = parsed.host_str().ok_or_else(|| error(ERR_NETWORK, "URL has no host"))?;
    if classify_host_literal(host).is_some_and(|class| !is_allowed_class(class, allow_local)) {
        return Err(error(ERR_BLOCKED_ADDRESS, format!("blocked address: {host}")));
    }
    Ok(())
}

/// Resolve a redirect `Location` against the current URL and apply the
/// no-DNS half of the per-hop guard (https + literal host classification).
pub fn resolve_next_hop(current_url: &str, location: &str) -> Result<String, AddonFetchError> {
    resolve_next_hop_with_policy(current_url, location, false)
}

fn resolve_next_hop_with_policy(
    current_url: &str,
    location: &str,
    allow_local: bool,
) -> Result<String, AddonFetchError> {
    let base = url::Url::parse(current_url).map_err(|_| {
        error(ERR_HTTPS_REQUIRED, format!("install URL must be https: {current_url}"))
    })?;
    let joined = base
        .join(location)
        .map_err(|e| error(ERR_NETWORK, format!("invalid redirect location: {e}")))?;
    let next = joined.to_string();
    check_https(&next)?;
    check_url_literal_host(&joined, allow_local)?;
    Ok(next)
}

async fn resolve_host(host: &str, port: u16) -> Result<Vec<SocketAddr>, AddonFetchError> {
    let lookup_name = host.to_string();
    let lookup_result = tauri::async_runtime::spawn_blocking(move || {
        use std::net::ToSocketAddrs;
        (lookup_name.as_str(), port).to_socket_addrs().map(|iter| iter.collect::<Vec<SocketAddr>>())
    })
    .await
    .map_err(|e| error(ERR_NETWORK, format!("DNS lookup failed for {host}: {e}")))?;
    lookup_result.map_err(|e| error(ERR_NETWORK, format!("DNS lookup failed for {host}: {e}")))
}

/// Returns `Some((host, vetted_addrs))` when the request must be pinned to
/// resolved addresses; `None` for literal IP hosts (no DNS involved).
async fn vet_target(
    parsed: &url::Url,
    allow_local: bool,
) -> Result<Option<(String, Vec<SocketAddr>)>, AddonFetchError> {
    let port = parsed.port_or_known_default().unwrap_or(443);
    let Some(host) = parsed.host() else {
        return Err(error(ERR_NETWORK, "URL has no host"));
    };
    match host {
        url::Host::Ipv4(ip) => {
            let addr = SocketAddr::new(IpAddr::V4(ip), port);
            validate_resolved(&ip.to_string(), &[addr], allow_local)?;
            Ok(None)
        }
        url::Host::Ipv6(ip) => {
            let addr = SocketAddr::new(IpAddr::V6(ip), port);
            validate_resolved(&ip.to_string(), &[addr], allow_local)?;
            Ok(None)
        }
        url::Host::Domain(domain) => {
            let hostname = domain.to_string();
            if classify_host_literal(domain)
                .is_some_and(|class| !is_allowed_class(class, allow_local))
            {
                return Err(error(ERR_BLOCKED_ADDRESS, format!("blocked address: {hostname}")));
            }
            if looks_numeric_host(domain) {
                let Some(ip) = parse_ipv4_loose(domain) else {
                    return Err(error(ERR_BLOCKED_ADDRESS, format!("blocked address: {hostname}")));
                };
                let addr = SocketAddr::new(IpAddr::V4(ip), port);
                validate_resolved(domain, &[addr], allow_local)?;
                return Ok(Some((hostname, vec![addr])));
            }
            let resolved = resolve_host(domain, port).await?;
            validate_resolved(domain, &resolved, allow_local)?;
            Ok(Some((hostname, resolved)))
        }
    }
}

pub fn check_https(url: &str) -> Result<(), AddonFetchError> {
    let parsed = url::Url::parse(url)
        .map_err(|_| error(ERR_HTTPS_REQUIRED, format!("install URL must be https: {url}")))?;
    if parsed.scheme() != "https" {
        return Err(error(ERR_HTTPS_REQUIRED, format!("install URL must be https: {url}")));
    }
    Ok(())
}

/// Enforce the byte cap while streaming: abort with TOO_LARGE as soon as
/// accumulated bytes exceed `max` — never buffers the whole payload.
pub fn push_chunk(buf: &mut Vec<u8>, max: u64, chunk: &[u8]) -> Result<(), AddonFetchError> {
    let projected = buf.len() as u64 + chunk.len() as u64;
    if projected > max {
        return Err(error(ERR_TOO_LARGE, format!("resource exceeds {max} bytes")));
    }
    buf.extend_from_slice(chunk);
    Ok(())
}

fn base_client_builder() -> reqwest::ClientBuilder {
    // Deliberately NO cookie store: addon origins never receive or replay cookies.
    reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::none())
        .user_agent(ADDON_USER_AGENT)
        .connect_timeout(Duration::from_secs(ADDON_CONNECT_TIMEOUT_S))
        .timeout(Duration::from_secs(ADDON_REQUEST_TIMEOUT_S))
}

fn pinned_hop_client(host: &str, addrs: &[SocketAddr]) -> Result<reqwest::Client, AddonFetchError> {
    base_client_builder()
        .resolve_to_addrs(host, addrs)
        .build()
        .map_err(|e| error(ERR_NETWORK, format!("addon client build failed: {e}")))
}

fn addon_client() -> reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT.get_or_init(|| base_client_builder().build().expect("addon http client build")).clone()
}

fn same_origin(left: &url::Url, right: &url::Url) -> bool {
    left.scheme() == right.scheme()
        && left.host_str() == right.host_str()
        && left.port_or_known_default() == right.port_or_known_default()
}
/// Build the GET request for one hop. The conditional header is only sent when
/// the caller supplied a non-empty, valid header value; an invalid stored ETag
/// degrades to an unconditional request rather than failing the fetch.
fn build_addon_request(
    client: &reqwest::Client,
    url: &str,
    if_none_match: Option<&str>,
) -> Result<reqwest::Request, AddonFetchError> {
    let mut builder = client
        .get(url)
        .header(reqwest::header::USER_AGENT, ADDON_USER_AGENT)
        .header(reqwest::header::ACCEPT, "application/json");
    if let Some(tag) = if_none_match.map(str::trim).filter(|tag| !tag.is_empty()) {
        if let Ok(value) = reqwest::header::HeaderValue::from_str(tag) {
            builder = builder.header(reqwest::header::IF_NONE_MATCH, value);
        }
    }
    builder.build().map_err(|e| error(ERR_NETWORK, format!("addon request build failed: {e}")))
}
fn etag_from_headers(headers: &reqwest::header::HeaderMap) -> Option<String> {
    headers
        .get(reqwest::header::ETAG)
        .and_then(|value| value.to_str().ok())
        .map(|value| value.to_string())
}
/// A 304 response carries no body: do not stream it, so it can never trip the
/// size cap or a later payload parse.
fn should_read_response_body(status: u16) -> bool {
    status != 304
}
pub async fn fetch_resource(
    client: &reqwest::Client,
    url: &str,
    max_bytes: u64,
    allow_local: bool,
) -> Result<AddonResource, AddonFetchError> {
    fetch_resource_conditional(client, url, max_bytes, allow_local, None).await
}
/// Conditional fetch used by manifest refreshes. `If-None-Match` is sent on
/// the initial request and carried across same-origin redirect hops only;
/// a cross-origin redirect drops it so the ETag token is not disclosed to a
/// different origin.
pub async fn fetch_resource_conditional(
    _client: &reqwest::Client,
    url: &str,
    max_bytes: u64,
    allow_local: bool,
    if_none_match: Option<&str>,
) -> Result<AddonResource, AddonFetchError> {
    let initial = url::Url::parse(url)
        .map_err(|_| error(ERR_HTTPS_REQUIRED, format!("install URL must be https: {url}")))?;
    let mut current = url.to_string();
    let mut redirects_followed: usize = 0;
    loop {
        check_https(&current)?;
        let parsed = url::Url::parse(&current).map_err(|_| {
            error(ERR_HTTPS_REQUIRED, format!("install URL must be https: {current}"))
        })?;
        let pinned = vet_target(&parsed, allow_local).await?;
        let hop_client = match pinned {
            Some((host, addrs)) => pinned_hop_client(&host, &addrs)?,
            None => addon_client(),
        };
        let conditional = if same_origin(&initial, &parsed) { if_none_match } else { None };
        let request = build_addon_request(&hop_client, &current, conditional)?;
        let response = hop_client
            .execute(request)
            .await
            .map_err(|e| error(ERR_NETWORK, format!("addon request failed: {e}")))?;
        let status = response.status();
        if matches!(status.as_u16(), 301 | 302 | 303 | 307 | 308) {
            if redirects_followed >= ADDON_MAX_REDIRECTS {
                return Err(error(ERR_NETWORK, "too many redirects"));
            }
            let location = response
                .headers()
                .get(reqwest::header::LOCATION)
                .and_then(|value| value.to_str().ok())
                .ok_or_else(|| error(ERR_NETWORK, "redirect without location"))?;
            current = resolve_next_hop_with_policy(&current, location, allow_local)?;
            redirects_followed += 1;
            continue;
        }
        let status = status.as_u16();
        let content_type = response
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .map(|s| s.to_string());
        let etag = etag_from_headers(response.headers());
        let mut body: Vec<u8> = Vec::new();
        if should_read_response_body(status) {
            let mut stream = response.bytes_stream();
            while let Some(chunk) = futures_util::StreamExt::next(&mut stream).await {
                let chunk =
                    chunk.map_err(|e| error(ERR_NETWORK, format!("addon stream failed: {e}")))?;
                push_chunk(&mut body, max_bytes, &chunk)?;
            }
        }
        return Ok(AddonResource { status, content_type, body, etag });
    }
}

fn parse_allow_local_value(value_json: &str) -> bool {
    serde_json::from_str::<bool>(value_json).unwrap_or(false)
}

fn allow_local_from_settings(settings: &[crate::models::AppSettingDto]) -> bool {
    settings
        .iter()
        .find(|setting| setting.key == ADDON_ALLOW_LOCAL_SETTING_KEY)
        .is_some_and(|setting| parse_allow_local_value(&setting.value_json))
}

fn allow_local_from_state(state: &AppState) -> bool {
    let Ok(repository) = state.repository.lock() else {
        return false;
    };
    if !repository.has_desktop_parity_schema().unwrap_or(false) {
        return false;
    }
    match repository.get_settings() {
        Ok(settings) => allow_local_from_settings(&settings),
        Err(_) => false,
    }
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn fetchAddonResource(
    state: tauri::State<'_, AppState>,
    url: String,
    maxBytes: Option<u64>,
    ifNoneMatch: Option<String>,
) -> Result<AddonResource, CommandError> {
    let allow_local = allow_local_from_state(&state);
    let max_bytes = maxBytes.unwrap_or(ADDON_MAX_BYTES).min(ADDON_MAX_BYTES);
    fetch_resource_conditional(
        &addon_client(),
        &url,
        max_bytes,
        allow_local,
        ifNoneMatch.as_deref(),
    )
    .await
    .map_err(|e| CommandError::coded(&e.code, e.to_string()))
}

#[cfg(test)]
mod addon_fetch_tests {
    use super::*;

    #[test]
    fn classifier_matches_shared_conformance_fixture() {
        let raw = include_str!(concat!(
            env!("CARGO_MANIFEST_DIR"),
            "/../../packages/addon-protocol/test/fixtures/conformance/network-guard.json"
        ));
        let fixture: serde_json::Value = serde_json::from_str(raw).expect("fixture is valid JSON");
        let cases = fixture
            .get("cases")
            .and_then(|value| value.as_array())
            .expect("fixture has cases array");
        assert_eq!(cases.len(), 140, "fixture case count");
        for case in cases {
            let kind = case["kind"].as_str().expect("case kind");
            let input = case["input"].as_str().expect("case input");
            let expected = match case["class"].as_str().expect("case class") {
                "public" => AddressClass::Public,
                "lan" => AddressClass::Lan,
                "blocked" => AddressClass::Blocked,
                other => panic!("unknown class {other}"),
            };
            let actual = match kind {
                "ip" => input.parse::<IpAddr>().map(classify_ip).unwrap_or(AddressClass::Blocked),
                "host" => classify_host_literal(input)
                    .unwrap_or_else(|| panic!("host literal expected: {input}")),
                other => panic!("unknown kind {other}"),
            };
            assert_eq!(actual, expected, "kind={kind} input={input}");
        }
    }

    #[test]
    fn plain_hostnames_require_dns() {
        for host in ["example.com", "cdn.example.com", "8.8.8.8.example.com"] {
            assert_eq!(classify_host_literal(host), None, "{host}");
        }
    }

    #[test]
    fn literal_private_and_metadata_urls_are_blocked() {
        let cases = [
            ("https://127.0.0.1/manifest.json", false, Some(ERR_BLOCKED_ADDRESS)),
            ("https://10.0.0.1/manifest.json", false, Some(ERR_BLOCKED_ADDRESS)),
            ("https://192.168.1.10/manifest.json", false, Some(ERR_BLOCKED_ADDRESS)),
            ("https://[::1]/manifest.json", false, Some(ERR_BLOCKED_ADDRESS)),
            ("https://localhost/manifest.json", false, Some(ERR_BLOCKED_ADDRESS)),
            ("https://169.254.169.254/latest/meta-data", true, Some(ERR_BLOCKED_ADDRESS)),
            ("https://[fd00:ec2::254]/latest/meta-data", true, Some(ERR_BLOCKED_ADDRESS)),
            ("https://[::ffff:169.254.169.254]/latest/meta-data", true, Some(ERR_BLOCKED_ADDRESS)),
            ("https://127.0.0.1/manifest.json", true, None),
            ("https://[::1]/manifest.json", true, None),
            ("https://localhost/manifest.json", true, None),
            ("https://8.8.8.8/manifest.json", false, None),
        ];
        for (url, allow_local, expected_code) in cases {
            let parsed = url::Url::parse(url).expect("url parses");
            let result = check_url_literal_host(&parsed, allow_local);
            match expected_code {
                Some(code) => {
                    let err = result.expect_err(url);
                    assert_eq!(err.code, code, "{url} allow_local={allow_local}");
                }
                None => assert!(result.is_ok(), "{url} allow_local={allow_local}"),
            }
        }
    }

    #[test]
    fn fetch_resource_blocks_literal_targets_before_io() {
        let client = reqwest::Client::new();
        let cases = [
            ("https://127.0.0.1/manifest.json", false),
            ("https://169.254.169.254/latest/meta-data", false),
            ("https://169.254.169.254/latest/meta-data", true),
            ("https://[fd00:ec2::254]/latest/meta-data", true),
        ];
        for (url, allow_local) in cases {
            let err =
                tauri::async_runtime::block_on(fetch_resource(&client, url, 1024, allow_local))
                    .expect_err(url);
            assert_eq!(err.code, ERR_BLOCKED_ADDRESS, "{url} allow_local={allow_local}");
        }
    }

    #[test]
    fn validate_resolved_handles_loopback_and_metadata() {
        let loopback = SocketAddr::new(IpAddr::V4(Ipv4Addr::LOCALHOST), 443);
        assert_eq!(
            validate_resolved("127.0.0.1", &[loopback], false).unwrap_err().code,
            ERR_BLOCKED_ADDRESS
        );
        assert!(validate_resolved("127.0.0.1", &[loopback], true).is_ok());

        let metadata = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(169, 254, 169, 254)), 443);
        assert_eq!(
            validate_resolved("169.254.169.254", &[metadata], true).unwrap_err().code,
            ERR_BLOCKED_ADDRESS
        );
    }

    #[test]
    fn validate_resolved_rejects_any_disallowed_answer() {
        let public = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(8, 8, 8, 8)), 443);
        let private = SocketAddr::new(IpAddr::V4(Ipv4Addr::new(10, 0, 0, 5)), 443);
        assert!(validate_resolved("cdn.example", &[public], false).is_ok());
        assert!(validate_resolved("cdn.example", &[public, private], true).is_ok());
        assert_eq!(
            validate_resolved("cdn.example", &[public, private], false).unwrap_err().code,
            ERR_BLOCKED_ADDRESS
        );
        assert_eq!(
            validate_resolved("cdn.example", &[], false).unwrap_err().code,
            ERR_BLOCKED_ADDRESS
        );
    }

    #[test]
    fn redirect_to_http_is_https_required() {
        let err = resolve_next_hop(
            "https://public.example/addon.json",
            "http://public.example/addon.json",
        )
        .unwrap_err();
        assert_eq!(err.code, ERR_HTTPS_REQUIRED);
    }

    #[test]
    fn redirect_to_private_or_metadata_is_blocked() {
        for location in [
            "https://127.0.0.1/evil.json",
            "https://[::1]/evil.json",
            "https://localhost/evil.json",
            "https://169.254.169.254/latest/meta-data",
            "https://[fd00:ec2::254]/latest/meta-data",
        ] {
            let err = resolve_next_hop("https://public.example/addon.json", location).unwrap_err();
            assert_eq!(err.code, ERR_BLOCKED_ADDRESS, "{location}");
        }
    }

    #[test]
    fn redirect_to_proxied_public_hosts_passes() {
        assert_eq!(
            resolve_next_hop("https://public.example/addon.json", "https://cdn.example/next.json")
                .unwrap(),
            "https://cdn.example/next.json"
        );
        assert_eq!(
            resolve_next_hop("https://public.example/addon.json", "/next.json").unwrap(),
            "https://public.example/next.json"
        );
        assert_eq!(
            resolve_next_hop("https://public.example/addon.json", "https://8.8.8.8/next.json")
                .unwrap(),
            "https://8.8.8.8/next.json"
        );
        assert!(resolve_next_hop_with_policy(
            "https://public.example/addon.json",
            "https://127.0.0.1/next.json",
            true
        )
        .is_ok());
    }

    #[test]
    fn allow_local_setting_decoding_fails_closed() {
        assert!(parse_allow_local_value("true"));
        for raw in ["false", "1", "\"true\"", "", "not-json", "null"] {
            assert!(!parse_allow_local_value(raw), "{raw}");
        }
        let settings = vec![crate::models::AppSettingDto {
            key: ADDON_ALLOW_LOCAL_SETTING_KEY.to_string(),
            value_json: "true".to_string(),
            updated_at: String::new(),
        }];
        assert!(allow_local_from_settings(&settings));
        let other = vec![crate::models::AppSettingDto {
            key: "addons.other".to_string(),
            value_json: "true".to_string(),
            updated_at: String::new(),
        }];
        assert!(!allow_local_from_settings(&other));
        assert!(!allow_local_from_settings(&[]));
    }

    #[test]
    fn rejects_http_scheme_before_any_io() {
        let err = check_https("http://example.com/manifest.json").unwrap_err();
        assert_eq!(err.code, ERR_HTTPS_REQUIRED);
    }

    #[test]
    fn rejects_non_http_schemes_before_any_io() {
        for url in ["ftp://example.com/m.json", "file:///etc/manifest.json"] {
            let err = check_https(url).unwrap_err();
            assert_eq!(err.code, ERR_HTTPS_REQUIRED, "{url}");
        }
    }

    #[test]
    fn accepts_https_url() {
        check_https("https://example.com/manifest.json").unwrap();
    }

    #[test]
    fn rejects_malformed_url_as_https_required() {
        let err = check_https("not a url").unwrap_err();
        assert_eq!(err.code, ERR_HTTPS_REQUIRED);
    }

    #[test]
    fn accumulates_chunks_under_cap() {
        let mut buf = Vec::new();
        push_chunk(&mut buf, 1024, &[0u8; 512]).unwrap();
        push_chunk(&mut buf, 1024, &[0u8; 512]).unwrap();
        assert_eq!(buf.len(), 1024);
    }

    #[test]
    fn aborts_stream_when_cap_exceeded() {
        let mut buf = Vec::new();
        push_chunk(&mut buf, 64 * 1024, &[0u8; 60 * 1024]).unwrap();
        let err = push_chunk(&mut buf, 64 * 1024, &[0u8; 8 * 1024]).unwrap_err();
        assert_eq!(err.code, ERR_TOO_LARGE);
    }

    #[test]
    fn exact_cap_is_accepted() {
        let mut buf = Vec::new();
        push_chunk(&mut buf, 64 * 1024, &[0u8; 64 * 1024]).unwrap();
        assert_eq!(buf.len(), 64 * 1024);
    }
    #[test]
    fn request_sends_if_none_match_when_present() {
        let client = reqwest::Client::new();
        let request = build_addon_request(
            &client,
            "https://addons.example/manifest.json",
            Some("\"etag-v1\""),
        )
        .unwrap();
        let value =
            request.headers().get(reqwest::header::IF_NONE_MATCH).expect("If-None-Match header");
        assert_eq!(value.to_str().unwrap(), "\"etag-v1\"");
        assert_eq!(
            request.headers().get(reqwest::header::USER_AGENT).unwrap().to_str().unwrap(),
            ADDON_USER_AGENT
        );
    }
    #[test]
    fn request_omits_if_none_match_when_absent_blank_or_invalid() {
        let client = reqwest::Client::new();
        for tag in [None, Some(""), Some("   "), Some("bad\nvalue")] {
            let request =
                build_addon_request(&client, "https://addons.example/manifest.json", tag).unwrap();
            assert!(request.headers().get(reqwest::header::IF_NONE_MATCH).is_none(), "tag={tag:?}");
        }
    }
    #[test]
    fn etag_response_header_is_extracted() {
        let mut headers = reqwest::header::HeaderMap::new();
        headers.insert(reqwest::header::ETAG, reqwest::header::HeaderValue::from_static("\"v2\""));
        assert_eq!(etag_from_headers(&headers), Some("\"v2\"".to_string()));
        assert_eq!(etag_from_headers(&reqwest::header::HeaderMap::new()), None);
    }
    #[test]
    fn not_modified_status_skips_body_streaming() {
        assert!(!should_read_response_body(304));
        assert!(should_read_response_body(200));
        assert!(should_read_response_body(404));
    }
    #[test]
    fn conditional_header_is_carried_only_same_origin() {
        let initial = url::Url::parse("https://addons.example/a/manifest.json").unwrap();
        let same = url::Url::parse("https://addons.example/b/manifest.json").unwrap();
        let other_host = url::Url::parse("https://cdn.example/manifest.json").unwrap();
        let other_port = url::Url::parse("https://addons.example:8443/manifest.json").unwrap();
        assert!(same_origin(&initial, &same));
        assert!(!same_origin(&initial, &other_host));
        assert!(!same_origin(&initial, &other_port));
    }
    #[test]
    fn conditional_fetch_still_blocks_literal_targets_before_io() {
        let client = reqwest::Client::new();
        let err = tauri::async_runtime::block_on(fetch_resource_conditional(
            &client,
            "https://169.254.169.254/latest/meta-data",
            1024,
            true,
            Some("\"v1\""),
        ))
        .expect_err("metadata address stays blocked");
        assert_eq!(err.code, ERR_BLOCKED_ADDRESS);
    }
}
