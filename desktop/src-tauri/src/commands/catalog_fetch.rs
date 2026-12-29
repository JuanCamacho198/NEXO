//! Catalog feed fetch — Tauri command behind the Standard Ebooks rail.
//!
//! The webview must never fetch the Atom feed itself: standardebooks.org sends
//! no `Access-Control-Allow-Origin`, so a frontend `fetch` always dies on CORS
//! before a single byte arrives. This command performs the download in Rust
//! (no CORS) and returns the raw body text; the frontend parses it, so the
//! existing Atom mapper and its status→code mapping are unchanged.
//!
//! Transport only: HTTPS pre-check, Nexo UA, bounded redirects, timeouts and
//! no cookie store (same policy as `addon_fetch` / `update_feed` / `download`).
//! The Accept header is the Atom/XML media type this endpoint actually serves
//! — the update-feed precedent asks for `application/json`, which a catalog
//! feed would not answer. A non-2xx status surfaces
//! `CATALOG_FETCH_HTTP_{status}` and never echoes the body.

pub const CATALOG_FETCH_USER_AGENT: &str = "Nexo/Desktop (contact: TBD)";

use std::net::IpAddr;

use serde::Deserialize;

use super::CommandError;
pub const CATALOG_FETCH_MAX_REDIRECTS: usize = 5;
pub const CATALOG_FETCH_CONNECT_TIMEOUT_S: u64 = 15;
pub const CATALOG_FETCH_READ_TIMEOUT_S: u64 = 30;
/// Atom/XML first, permissive fallback so a feed served as `text/xml` still
/// answers instead of 406-ing.
pub const CATALOG_FETCH_ACCEPT: &str = "application/atom+xml, application/xml;q=0.9, */*;q=0.8";

// Module-private on purpose: `commands/mod.rs` re-exports every command module
// with a glob, and `addon_fetch` already exports `ERR_HTTPS_REQUIRED`,
// `ERR_NETWORK` and `check_https` with those exact names. Two globs exporting
// one name make it ambiguous (and `cargo clippy -D warnings` rejects the
// warning), so the catalog-local items stay unexported — same precedent as
// `update_feed.rs` / `download.rs`.
const ERR_HTTPS_REQUIRED: &str = "CATALOG_FETCH_HTTPS_REQUIRED";
const ERR_HTTP_PREFIX: &str = "CATALOG_FETCH_HTTP_";
const ERR_NETWORK: &str = "CATALOG_FETCH_NETWORK";

/// Payload for custom OPDS server fetches (Komga / Kavita / Calibre-Web).
/// Allows HTTPS anywhere and plain HTTP on loopback/LAN hosts, plus optional
/// HTTP Basic Auth.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct FetchCustomOpdsInput {
    pub url: String,
    pub username: Option<String>,
    pub password: Option<String>,
}

/// True when `host` is a loopback, RFC-1918 private LAN, `.local`/`.lan`, or
/// single-label hostname (e.g. `komga`, `nas`). Used by custom OPDS fetch &
/// download commands so local Komga/Kavita/Calibre-Web servers work over HTTP
/// while public remote endpoints still require HTTPS.
pub(crate) fn is_local_or_lan_host(host: &str) -> bool {
    let trimmed = host.trim().trim_matches(['[', ']']).to_ascii_lowercase();
    if trimmed.is_empty() {
        return false;
    }
    if trimmed == "localhost" || trimmed.ends_with(".local") || trimmed.ends_with(".lan") {
        return true;
    }
    if !trimmed.contains('.') && !trimmed.contains(':') {
        return true;
    }
    if let Ok(ip) = trimmed.parse::<IpAddr>() {
        return match ip {
            IpAddr::V4(v4) => v4.is_loopback() || v4.is_private() || v4.is_link_local(),
            IpAddr::V6(v6) => {
                v6.is_loopback()
                    || (v6.segments()[0] & 0xfe00) == 0xfc00
                    || (v6.segments()[0] & 0xffc0) == 0xfe80
            }
        };
    }
    false
}

/// Validates a user-configured OPDS URL: HTTPS is always allowed; plain HTTP is
/// allowed only for loopback/LAN hosts.
pub(crate) fn check_custom_opds_url(url: &str) -> Result<(), String> {
    let parsed = url::Url::parse(url).map_err(|_| format!("invalid OPDS URL: {url}"))?;
    match parsed.scheme() {
        "https" => Ok(()),
        "http" => {
            let host = parsed.host_str().unwrap_or("");
            if is_local_or_lan_host(host) {
                Ok(())
            } else {
                Err(format!("plain HTTP OPDS is only allowed for local/LAN hosts: {url}"))
            }
        }
        _ => Err(format!("unsupported OPDS scheme: {url}")),
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct CatalogFetchError {
    code: String,
    detail: String,
}

impl std::fmt::Display for CatalogFetchError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.detail)
    }
}

impl std::error::Error for CatalogFetchError {}

fn error(code: &str, detail: impl Into<String>) -> CatalogFetchError {
    CatalogFetchError { code: code.to_string(), detail: detail.into() }
}

fn check_https(url: &str) -> Result<(), CatalogFetchError> {
    let parsed = url::Url::parse(url)
        .map_err(|_| error(ERR_HTTPS_REQUIRED, format!("catalog URL must be https: {url}")))?;
    if parsed.scheme() != "https" {
        return Err(error(ERR_HTTPS_REQUIRED, format!("catalog URL must be https: {url}")));
    }
    Ok(())
}

fn catalog_fetch_client() -> reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT
        .get_or_init(|| {
            reqwest::Client::builder()
                .user_agent(CATALOG_FETCH_USER_AGENT)
                .redirect(reqwest::redirect::Policy::limited(CATALOG_FETCH_MAX_REDIRECTS))
                .connect_timeout(std::time::Duration::from_secs(CATALOG_FETCH_CONNECT_TIMEOUT_S))
                .timeout(std::time::Duration::from_secs(CATALOG_FETCH_READ_TIMEOUT_S))
                .build()
                .expect("catalog fetch http client build")
        })
        .clone()
}

async fn fetch_feed_body(client: &reqwest::Client, url: &str) -> Result<String, CatalogFetchError> {
    check_https(url)?;
    let response = client
        .get(url)
        .header(reqwest::header::USER_AGENT, CATALOG_FETCH_USER_AGENT)
        .header(reqwest::header::ACCEPT, CATALOG_FETCH_ACCEPT)
        .send()
        .await
        .map_err(|e| error(ERR_NETWORK, format!("catalog request failed: {e}")))?;
    let status = response.status();
    if !status.is_success() {
        return Err(error(
            &format!("{ERR_HTTP_PREFIX}{}", status.as_u16()),
            format!("catalog feed responded {status}"),
        ));
    }
    response.text().await.map_err(|e| error(ERR_NETWORK, format!("catalog read failed: {e}")))
}

async fn fetch_custom_opds_body(
    client: &reqwest::Client,
    input: &FetchCustomOpdsInput,
) -> Result<String, CatalogFetchError> {
    check_custom_opds_url(&input.url).map_err(|detail| error(ERR_HTTPS_REQUIRED, detail))?;
    let mut req = client
        .get(&input.url)
        .header(reqwest::header::USER_AGENT, CATALOG_FETCH_USER_AGENT)
        .header(reqwest::header::ACCEPT, CATALOG_FETCH_ACCEPT);
    if let Some(username) = input.username.as_deref().map(str::trim).filter(|u| !u.is_empty()) {
        req = req.basic_auth(username, input.password.as_deref());
    }
    let response = req
        .send()
        .await
        .map_err(|e| error(ERR_NETWORK, format!("custom OPDS request failed: {e}")))?;
    let status = response.status();
    if !status.is_success() {
        return Err(error(
            &format!("{ERR_HTTP_PREFIX}{}", status.as_u16()),
            format!("custom OPDS feed responded {status}"),
        ));
    }
    response.text().await.map_err(|e| error(ERR_NETWORK, format!("custom OPDS read failed: {e}")))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn fetchCatalogFeed(url: String) -> Result<String, CommandError> {
    fetch_feed_body(&catalog_fetch_client(), &url)
        .await
        .map_err(|e| CommandError::coded(&e.code, e.to_string()))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn fetchCustomOpdsFeed(payload: FetchCustomOpdsInput) -> Result<String, CommandError> {
    fetch_custom_opds_body(&catalog_fetch_client(), &payload)
        .await
        .map_err(|e| CommandError::coded(&e.code, e.to_string()))
}

#[cfg(test)]
mod catalog_fetch_tests {
    use super::*;

    #[test]
    fn rejects_http_scheme_before_any_io() {
        let err = check_https("http://standardebooks.org/feeds/atom/new-releases").unwrap_err();
        assert_eq!(err.code, ERR_HTTPS_REQUIRED);
    }

    #[test]
    fn rejects_non_http_schemes_before_any_io() {
        for url in [
            "ftp://standardebooks.org/feeds/atom/new-releases",
            "file:///C:/feeds/new-releases.xml",
            "data:application/atom+xml,<feed/>",
        ] {
            let err = check_https(url).unwrap_err();
            assert_eq!(err.code, ERR_HTTPS_REQUIRED, "{url}");
        }
    }

    #[test]
    fn accepts_https_url() {
        check_https("https://standardebooks.org/feeds/atom/new-releases").unwrap();
    }

    #[test]
    fn rejects_malformed_url_as_https_required() {
        let err = check_https("not a url").unwrap_err();
        assert_eq!(err.code, ERR_HTTPS_REQUIRED);
    }

    /// The feed is Atom/XML; asking for JSON (the update-feed header) is the
    /// exact mistake this command exists to avoid.
    #[test]
    fn accept_header_prefers_atom_xml() {
        assert!(CATALOG_FETCH_ACCEPT.starts_with("application/atom+xml"));
        assert!(!CATALOG_FETCH_ACCEPT.contains("application/json"));
    }

    #[test]
    fn custom_opds_allows_https_and_lan_http_only() {
        assert!(check_custom_opds_url("https://komga.example.com/opds/v1.2/catalog").is_ok());
        assert!(check_custom_opds_url("http://localhost:25600/opds/v1.2/catalog").is_ok());
        assert!(check_custom_opds_url("http://127.0.0.1:5000/api/opds/key").is_ok());
        assert!(check_custom_opds_url("http://192.168.1.50:25600/opds/v1.2/catalog").is_ok());
        assert!(check_custom_opds_url("http://10.0.0.12:8083/opds").is_ok());
        assert!(check_custom_opds_url("http://172.16.4.8:25600/opds").is_ok());
        assert!(check_custom_opds_url("http://komga.local:25600/opds").is_ok());
        assert!(check_custom_opds_url("http://nas:8080/opds").is_ok());

        assert!(check_custom_opds_url("http://example.com/opds").is_err());
        assert!(check_custom_opds_url("http://8.8.8.8/opds").is_err());
        assert!(check_custom_opds_url("file:///etc/passwd").is_err());
    }
}
