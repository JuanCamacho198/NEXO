mod parse;
#[cfg(test)]
mod tests;

use std::net::IpAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use reqwest::header::{HeaderMap, HeaderValue, COOKIE, SET_COOKIE};
use reqwest::StatusCode;
use serde_json::Value;
use url::{Host, Url};

use super::error::TorrentError;
use super::model::{info_hash_from_magnet, FilePriority, Torrent, TorrentFile};
use super::port::{TorrentClient, TorrentClientSettings, TorrentFuture};
use crate::commands::addon_fetch::{classify_host_literal, classify_ip, AddressClass};

pub const DEFAULT_UTORRENT_ENDPOINT: &str = "http://127.0.0.1:8080/gui/";
pub const MAX_RESPONSE_BYTES: usize = 2 * 1024 * 1024;

const REQUEST_TIMEOUT: Duration = Duration::from_secs(5);
const CONNECT_TIMEOUT: Duration = Duration::from_secs(4);
const MAX_SOURCE_BYTES: usize = 8192;
const MAX_TOKEN_BYTES: usize = 128;
const MAX_COOKIE_BYTES: usize = 512;
const MAX_HASHES: usize = 256;
const MAX_FILE_INDICES: usize = 10_000;
const MAX_USERNAME_BYTES: usize = 256;
const MAX_PASSWORD_BYTES: usize = 4096;
const MAX_ERROR_MESSAGE_CHARS: usize = 200;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum AllowedAction {
    AddUrl,
    GetFiles,
    GetProps,
    Start,
    Stop,
    Pause,
    Unpause,
    Remove,
    RemoveData,
    SetPrio,
}

impl AllowedAction {
    fn as_str(self) -> &'static str {
        match self {
            AllowedAction::AddUrl => "add-url",
            AllowedAction::GetFiles => "getfiles",
            AllowedAction::GetProps => "getprops",
            AllowedAction::Start => "start",
            AllowedAction::Stop => "stop",
            AllowedAction::Pause => "pause",
            AllowedAction::Unpause => "unpause",
            AllowedAction::Remove => "remove",
            AllowedAction::RemoveData => "removedata",
            AllowedAction::SetPrio => "setprio",
        }
    }
}

#[derive(Clone)]
struct UTorrentConfig {
    base_url: Url,
    username: String,
    password: String,
    request_timeout: Duration,
}

/// Validate an endpoint against the torrent endpoint guard without requiring
/// credentials. Settings validation and T11 reuse this before building a client.
pub fn validate_endpoint(endpoint: &str, allow_lan: bool) -> Result<(), TorrentError> {
    parse_endpoint(endpoint, allow_lan).map(|_| ())
}

fn parse_endpoint(raw: &str, allow_lan: bool) -> Result<Url, TorrentError> {
    let raw = raw.trim();
    let endpoint = if raw.is_empty() { DEFAULT_UTORRENT_ENDPOINT } else { raw };
    let mut url = Url::parse(endpoint)
        .map_err(|_| TorrentError::InvalidConfig("endpoint is not a valid URL".to_string()))?;
    if !url.username().is_empty() || url.password().is_some() {
        return Err(TorrentError::InvalidConfig(
            "endpoint must not embed credentials; use separate settings".to_string(),
        ));
    }
    if url.query().is_some() || url.fragment().is_some() {
        return Err(TorrentError::InvalidConfig(
            "endpoint must not include a query string or fragment".to_string(),
        ));
    }
    if !matches!(url.scheme(), "http" | "https") {
        return Err(TorrentError::InvalidConfig("endpoint must use http or https".to_string()));
    }
    validate_endpoint_host(&url, allow_lan)?;
    let normalized_path = normalize_base_path(url.path());
    url.set_path(&normalized_path);
    url.set_query(None);
    url.set_fragment(None);
    Ok(url)
}

impl UTorrentConfig {
    fn from_settings(settings: &TorrentClientSettings) -> Result<Self, TorrentError> {
        let url = parse_endpoint(settings.endpoint(), settings.allow_lan())?;

        let username = settings.username();
        if username.is_empty() || username.bytes().all(|byte| byte.is_ascii_whitespace()) {
            return Err(TorrentError::InvalidConfig("username is required".to_string()));
        }
        if username.len() > MAX_USERNAME_BYTES {
            return Err(TorrentError::InvalidConfig("username is too long".to_string()));
        }
        if username.bytes().any(|byte| byte.is_ascii_control()) {
            return Err(TorrentError::InvalidConfig(
                "username must not contain control characters".to_string(),
            ));
        }
        let password = settings.password();
        if password.len() > MAX_PASSWORD_BYTES {
            return Err(TorrentError::InvalidConfig("password is too long".to_string()));
        }

        Ok(Self {
            base_url: url,
            username: username.to_string(),
            password: password.to_string(),
            request_timeout: REQUEST_TIMEOUT,
        })
    }
}

fn normalize_base_path(path: &str) -> String {
    if path.is_empty() || path == "/" {
        return "/gui/".to_string();
    }
    let mut normalized = path.to_string();
    if !normalized.starts_with('/') {
        normalized.insert(0, '/');
    }
    if !normalized.ends_with('/') {
        normalized.push('/');
    }
    normalized
}

fn is_loopback_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => v4.is_loopback(),
        IpAddr::V6(v6) => {
            v6.is_loopback() || v6.to_ipv4_mapped().is_some_and(|v4| v4.is_loopback())
        }
    }
}

fn validate_ip(ip: IpAddr, allow_lan: bool) -> Result<(), TorrentError> {
    if is_loopback_ip(ip) {
        return Ok(());
    }
    if classify_ip(ip) == AddressClass::Lan {
        if allow_lan {
            return Ok(());
        }
        return Err(TorrentError::EndpointNotAllowed(format!(
            "{ip} is a LAN address; LAN access requires explicit opt-in"
        )));
    }
    Err(TorrentError::EndpointNotAllowed(format!("{ip} is not a loopback or LAN address")))
}

fn validate_endpoint_host(url: &Url, allow_lan: bool) -> Result<(), TorrentError> {
    let host = url
        .host()
        .ok_or_else(|| TorrentError::InvalidConfig("endpoint has no host".to_string()))?;
    match host {
        Host::Ipv4(ip) => validate_ip(IpAddr::V4(ip), allow_lan),
        Host::Ipv6(ip) => validate_ip(IpAddr::V6(ip), allow_lan),
        Host::Domain(domain) => {
            let lower = domain.trim_end_matches('.').to_ascii_lowercase();
            if lower == "localhost" {
                return Ok(());
            }
            match classify_host_literal(domain) {
                Some(AddressClass::Lan) if allow_lan => Ok(()),
                Some(AddressClass::Lan) => Err(TorrentError::EndpointNotAllowed(format!(
                    "{domain} is a LAN host; LAN access requires explicit opt-in"
                ))),
                Some(AddressClass::Blocked) | Some(AddressClass::Public) => Err(
                    TorrentError::EndpointNotAllowed(format!("blocked endpoint host: {domain}")),
                ),
                None => Err(TorrentError::EndpointNotAllowed(
                    "endpoint host must be localhost or a literal IP address".to_string(),
                )),
            }
        }
    }
}

#[derive(Default, Clone)]
struct SessionState {
    token: Option<String>,
    guid: Option<String>,
}

#[derive(Clone)]
struct Session {
    token: String,
    guid: String,
}

struct ApiResponse {
    status: StatusCode,
    body: Vec<u8>,
}

#[derive(Clone)]
pub struct UTorrentClient {
    config: Arc<UTorrentConfig>,
    http: reqwest::Client,
    session: Arc<Mutex<SessionState>>,
}

impl UTorrentClient {
    pub fn from_settings(settings: TorrentClientSettings) -> Result<Self, TorrentError> {
        let config = UTorrentConfig::from_settings(&settings)?;
        Self::from_config(config)
    }

    fn from_config(config: UTorrentConfig) -> Result<Self, TorrentError> {
        let http = reqwest::Client::builder()
            .timeout(config.request_timeout)
            .connect_timeout(CONNECT_TIMEOUT.min(config.request_timeout))
            .redirect(reqwest::redirect::Policy::none())
            .no_proxy()
            .user_agent("Nexo-Desktop-TorrentClient")
            .build()
            .map_err(|_| {
                TorrentError::InvalidConfig("could not build the HTTP client".to_string())
            })?;
        Ok(Self {
            config: Arc::new(config),
            http,
            session: Arc::new(Mutex::new(SessionState::default())),
        })
    }

    fn snapshot_session(&self) -> Result<Option<Session>, TorrentError> {
        let guard = self
            .session
            .lock()
            .map_err(|_| TorrentError::TokenFailed("session lock is poisoned".to_string()))?;
        Ok(match (guard.token.as_ref(), guard.guid.as_ref()) {
            (Some(token), Some(guid)) => Some(Session { token: token.clone(), guid: guid.clone() }),
            _ => None,
        })
    }

    fn store_session(&self, session: &Session) -> Result<(), TorrentError> {
        let mut guard = self
            .session
            .lock()
            .map_err(|_| TorrentError::TokenFailed("session lock is poisoned".to_string()))?;
        guard.token = Some(session.token.clone());
        guard.guid = Some(session.guid.clone());
        Ok(())
    }

    async fn ensure_session(&self) -> Result<Session, TorrentError> {
        if let Some(session) = self.snapshot_session()? {
            return Ok(session);
        }
        self.fetch_token(None).await
    }

    async fn fetch_token(&self, existing_guid: Option<&str>) -> Result<Session, TorrentError> {
        let url =
            self.config.base_url.join("token.html").map_err(|_| {
                TorrentError::InvalidConfig("invalid endpoint base path".to_string())
            })?;
        let mut request =
            self.http.get(url).basic_auth(&self.config.username, Some(&self.config.password));
        if let Some(guid) = existing_guid {
            let cookie = build_cookie_header(guid)?;
            request = request.header(COOKIE, cookie);
        }
        let response = request.send().await.map_err(map_reqwest_error)?;
        let status = response.status();
        if status == StatusCode::UNAUTHORIZED || status == StatusCode::FORBIDDEN {
            return Err(TorrentError::AuthFailed);
        }
        if !status.is_success() {
            return Err(TorrentError::UnexpectedStatus(status.as_u16()));
        }
        let new_guid = extract_guid(response.headers())?;
        let body = read_body_capped(response).await?;
        let html = String::from_utf8(body)
            .map_err(|_| TorrentError::TokenFailed("token page is not valid UTF-8".to_string()))?;
        let token = parse::extract_token_from_html(&html).ok_or_else(|| {
            if new_guid.is_none() && existing_guid.is_none() {
                TorrentError::WrongPort(
                    "token page did not contain a uTorrent token element".to_string(),
                )
            } else {
                TorrentError::TokenFailed(
                    "token page did not contain a uTorrent token element".to_string(),
                )
            }
        })?;
        validate_token(&token)?;
        let guid = match new_guid {
            Some(guid) => guid,
            None => existing_guid.map(ToOwned::to_owned).ok_or_else(|| {
                TorrentError::TokenFailed("token page did not set a GUID cookie".to_string())
            })?,
        };
        let session = Session { token, guid };
        self.store_session(&session)?;
        Ok(session)
    }

    fn build_api_url(&self, token: &str, params: &[(&str, String)]) -> Result<Url, TorrentError> {
        validate_token(token)?;
        let mut serializer = url::form_urlencoded::Serializer::new(String::new());
        for (key, value) in params {
            serializer.append_pair(key, value);
        }
        let encoded = serializer.finish();
        let query = if encoded.is_empty() {
            format!("token={token}")
        } else {
            format!("token={token}&{encoded}")
        };
        let mut url = self.config.base_url.clone();
        url.set_query(Some(&query));
        Ok(url)
    }

    async fn send_api_once(
        &self,
        token: &str,
        guid: &str,
        params: &[(&str, String)],
    ) -> Result<ApiResponse, TorrentError> {
        let url = self.build_api_url(token, params)?;
        let cookie = build_cookie_header(guid)?;
        let response = self
            .http
            .get(url)
            .basic_auth(&self.config.username, Some(&self.config.password))
            .header(COOKIE, cookie)
            .send()
            .await
            .map_err(map_reqwest_error)?;
        let status = response.status();
        if matches!(status.as_u16(), 300 | 400 | 401) || !status.is_success() {
            return Ok(ApiResponse { status, body: Vec::new() });
        }
        let body = read_body_capped(response).await?;
        Ok(ApiResponse { status, body })
    }

    async fn request_json(&self, params: &[(&str, String)]) -> Result<Value, TorrentError> {
        let session = self.ensure_session().await?;
        let first = self.send_api_once(&session.token, &session.guid, params).await?;
        let final_response = if is_refresh_trigger(&first) {
            let refreshed = self.fetch_token(Some(&session.guid)).await?;
            let retry = self.send_api_once(&refreshed.token, &refreshed.guid, params).await?;
            if is_refresh_trigger(&retry) {
                return Err(TorrentError::TokenFailed(format!(
                    "request was rejected after token refresh (HTTP {})",
                    retry.status.as_u16()
                )));
            }
            retry
        } else {
            first
        };
        if !final_response.status.is_success() {
            return Err(TorrentError::UnexpectedStatus(final_response.status.as_u16()));
        }
        let value: Value = serde_json::from_slice(&final_response.body)
            .map_err(|_| TorrentError::ParseError("response is not valid JSON".to_string()))?;
        if let Value::Object(map) = &value {
            if let Some(error) = map.get("error").and_then(Value::as_str) {
                if !error.trim().is_empty() {
                    return Err(TorrentError::ApiError(truncate_message(error)));
                }
            }
        }
        Ok(value)
    }

    async fn test_connection_inner(&self) -> Result<(), TorrentError> {
        let params = [("list", "1".to_string())];
        let value = self.request_json(&params).await?;
        parse::parse_list_value(&value).map(|_| ())
    }

    async fn add_url_inner(&self, source: &str) -> Result<Option<String>, TorrentError> {
        validate_add_source(source)?;
        let params =
            [("action", AllowedAction::AddUrl.as_str().to_string()), ("s", source.to_string())];
        self.request_json(&params).await?;
        Ok(info_hash_from_magnet(source))
    }

    async fn list_torrents_inner(&self) -> Result<Vec<Torrent>, TorrentError> {
        let params = [("list", "1".to_string())];
        let value = self.request_json(&params).await?;
        parse::parse_list_value(&value)
    }

    async fn get_files_inner(&self, hash: &str) -> Result<Vec<TorrentFile>, TorrentError> {
        let hash = normalize_hash(hash)?;
        let params =
            [("action", AllowedAction::GetFiles.as_str().to_string()), ("hash", hash.clone())];
        let value = self.request_json(&params).await?;
        parse::parse_files_value(&value, &hash)
    }

    async fn get_props_inner(&self, hash: &str) -> Result<Value, TorrentError> {
        let hash = normalize_hash(hash)?;
        let params = [("action", AllowedAction::GetProps.as_str().to_string()), ("hash", hash)];
        self.request_json(&params).await
    }

    async fn control_hashes(
        &self,
        action: AllowedAction,
        hashes: &[String],
    ) -> Result<(), TorrentError> {
        let normalized = normalize_hashes(hashes)?;
        let mut params: Vec<(&str, String)> = Vec::with_capacity(normalized.len() + 1);
        params.push(("action", action.as_str().to_string()));
        for hash in normalized {
            params.push(("hash", hash));
        }
        self.request_json(&params).await.map(|_| ())
    }

    async fn set_file_priorities_inner(
        &self,
        hash: &str,
        priority: FilePriority,
        file_indices: &[usize],
    ) -> Result<(), TorrentError> {
        let hash = normalize_hash(hash)?;
        if file_indices.len() > MAX_FILE_INDICES {
            return Err(TorrentError::InvalidInput("too many file indices".to_string()));
        }
        if file_indices.is_empty() {
            return Ok(());
        }
        let mut indices = Vec::with_capacity(file_indices.len());
        for &index in file_indices {
            if u32::try_from(index).is_err() {
                return Err(TorrentError::InvalidInput(format!("file index too large: {index}")));
            }
            indices.push(index);
        }
        indices.sort_unstable();
        indices.dedup();
        let mut params: Vec<(&str, String)> = Vec::with_capacity(indices.len() + 4);
        params.push(("action", AllowedAction::SetPrio.as_str().to_string()));
        params.push(("hash", hash));
        params.push(("p", priority.code().to_string()));
        for index in indices {
            params.push(("f", index.to_string()));
        }
        self.request_json(&params).await.map(|_| ())
    }
}

impl TorrentClient for UTorrentClient {
    fn test_connection(&self) -> TorrentFuture<'_, ()> {
        Box::pin(async move { self.test_connection_inner().await })
    }

    fn add_url<'a>(&'a self, source: &'a str) -> TorrentFuture<'a, Option<String>> {
        Box::pin(async move { self.add_url_inner(source).await })
    }

    fn list_torrents(&self) -> TorrentFuture<'_, Vec<Torrent>> {
        Box::pin(async move { self.list_torrents_inner().await })
    }

    fn get_files<'a>(&'a self, hash: &'a str) -> TorrentFuture<'a, Vec<TorrentFile>> {
        Box::pin(async move { self.get_files_inner(hash).await })
    }

    fn get_props<'a>(&'a self, hash: &'a str) -> TorrentFuture<'a, Value> {
        Box::pin(async move { self.get_props_inner(hash).await })
    }

    fn start_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.control_hashes(AllowedAction::Start, hashes).await })
    }

    fn stop_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.control_hashes(AllowedAction::Stop, hashes).await })
    }

    fn pause_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.control_hashes(AllowedAction::Pause, hashes).await })
    }

    fn unpause_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.control_hashes(AllowedAction::Unpause, hashes).await })
    }

    fn remove_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.control_hashes(AllowedAction::Remove, hashes).await })
    }

    fn remove_torrents_and_data<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.control_hashes(AllowedAction::RemoveData, hashes).await })
    }

    fn set_file_priorities<'a>(
        &'a self,
        hash: &'a str,
        priority: FilePriority,
        file_indices: &'a [usize],
    ) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.set_file_priorities_inner(hash, priority, file_indices).await })
    }
}

fn normalize_hash(hash: &str) -> Result<String, TorrentError> {
    let trimmed = hash.trim();
    if trimmed.len() == 40 && trimmed.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        Ok(trimmed.to_ascii_uppercase())
    } else {
        Err(TorrentError::InvalidInput(
            "info hash must be exactly 40 hexadecimal characters".to_string(),
        ))
    }
}

fn normalize_hashes(hashes: &[String]) -> Result<Vec<String>, TorrentError> {
    if hashes.is_empty() {
        return Err(TorrentError::InvalidInput("at least one info hash is required".to_string()));
    }
    if hashes.len() > MAX_HASHES {
        return Err(TorrentError::InvalidInput("too many info hashes in one request".to_string()));
    }
    hashes.iter().map(|hash| normalize_hash(hash)).collect()
}

fn validate_add_source(source: &str) -> Result<(), TorrentError> {
    if source.is_empty() || source.len() > MAX_SOURCE_BYTES {
        return Err(TorrentError::InvalidInput("torrent source is empty or too long".to_string()));
    }
    if source.bytes().any(|byte| byte.is_ascii_control() || byte == b' ') {
        return Err(TorrentError::InvalidInput(
            "torrent source contains whitespace or control characters".to_string(),
        ));
    }
    if source.get(..7).is_some_and(|prefix| prefix.eq_ignore_ascii_case("magnet:")) {
        return Ok(());
    }
    let parsed = Url::parse(source).map_err(|_| {
        TorrentError::InvalidInput("torrent source is not a valid URL or magnet".to_string())
    })?;
    if !matches!(parsed.scheme(), "http" | "https") || parsed.host_str().is_none() {
        return Err(TorrentError::InvalidInput(
            "torrent source must be a magnet, http or https URL".to_string(),
        ));
    }
    Ok(())
}

fn validate_token(token: &str) -> Result<(), TorrentError> {
    if token.is_empty() || token.len() > MAX_TOKEN_BYTES {
        return Err(TorrentError::TokenFailed("token has an invalid length".to_string()));
    }
    let safe = token.bytes().all(|byte| {
        byte.is_ascii_graphic()
            && !matches!(byte, b'&' | b'#' | b'%' | b'?' | b'<' | b'>' | b'"' | b'\'' | b'\\')
    });
    if !safe {
        return Err(TorrentError::TokenFailed("token contains unsafe characters".to_string()));
    }
    Ok(())
}

fn validate_guid(guid: &str) -> Result<(), TorrentError> {
    if guid.is_empty() || guid.len() > MAX_COOKIE_BYTES {
        return Err(TorrentError::TokenFailed("GUID cookie has an invalid length".to_string()));
    }
    build_cookie_header(guid).map(|_| ())
}

fn build_cookie_header(guid: &str) -> Result<HeaderValue, TorrentError> {
    HeaderValue::from_str(&format!("GUID={guid}")).map_err(|_| {
        TorrentError::TokenFailed("GUID cookie is not a valid header value".to_string())
    })
}

fn extract_guid(headers: &HeaderMap) -> Result<Option<String>, TorrentError> {
    for value in headers.get_all(SET_COOKIE) {
        let raw = value.to_str().map_err(|_| {
            TorrentError::TokenFailed("GUID cookie is not valid header text".to_string())
        })?;
        let Some(first) = raw.split(';').next() else {
            continue;
        };
        let Some((name, value)) = first.split_once('=') else {
            continue;
        };
        if !name.trim().eq_ignore_ascii_case("GUID") {
            continue;
        }
        let guid = value.trim().trim_matches('"');
        if guid.is_empty() {
            continue;
        }
        validate_guid(guid)?;
        return Ok(Some(guid.to_string()));
    }
    Ok(None)
}

fn is_refresh_trigger(response: &ApiResponse) -> bool {
    matches!(response.status.as_u16(), 300 | 400 | 401)
        || body_indicates_invalid_request(&response.body)
}

fn body_indicates_invalid_request(body: &[u8]) -> bool {
    if body.is_empty() {
        return false;
    }
    let Ok(text) = std::str::from_utf8(body) else {
        return false;
    };
    let trimmed = text.trim();
    if trimmed.eq_ignore_ascii_case("invalid request")
        || trimmed.eq_ignore_ascii_case("\"invalid request\"")
    {
        return true;
    }
    match serde_json::from_str::<Value>(trimmed) {
        Ok(Value::String(message)) => message.eq_ignore_ascii_case("invalid request"),
        Ok(Value::Object(map)) => map
            .get("error")
            .and_then(Value::as_str)
            .is_some_and(|message| message.eq_ignore_ascii_case("invalid request")),
        _ => false,
    }
}

async fn read_body_capped(mut response: reqwest::Response) -> Result<Vec<u8>, TorrentError> {
    if let Some(length) = response.content_length() {
        if length > MAX_RESPONSE_BYTES as u64 {
            return Err(TorrentError::ResponseTooLarge);
        }
    }
    let mut body = Vec::new();
    while let Some(chunk) = response.chunk().await.map_err(map_reqwest_error)? {
        if body.len().checked_add(chunk.len()).is_none_or(|total| total > MAX_RESPONSE_BYTES) {
            return Err(TorrentError::ResponseTooLarge);
        }
        body.extend_from_slice(&chunk);
    }
    Ok(body)
}

fn extract_io_kind(err: &reqwest::Error) -> Option<std::io::ErrorKind> {
    let mut source: Option<&(dyn std::error::Error + 'static)> = std::error::Error::source(err);
    while let Some(inner) = source {
        if let Some(io) = inner.downcast_ref::<std::io::Error>() {
            return Some(io.kind());
        }
        source = inner.source();
    }
    None
}

fn map_reqwest_error(err: reqwest::Error) -> TorrentError {
    if err.is_timeout() {
        return TorrentError::Timeout;
    }
    let io_kind = extract_io_kind(&err);
    let is_connect = err.is_connect();
    let message = err.without_url().to_string();
    if let Some(kind) = io_kind {
        return match kind {
            std::io::ErrorKind::ConnectionRefused => {
                TorrentError::ConnectionRefused(kind.to_string())
            }
            std::io::ErrorKind::TimedOut => TorrentError::Timeout,
            _ => TorrentError::Unreachable(kind.to_string()),
        };
    }
    if is_connect {
        TorrentError::Unreachable("connection failed".to_string())
    } else {
        TorrentError::Unreachable(message)
    }
}

fn truncate_message(message: &str) -> String {
    message.chars().take(MAX_ERROR_MESSAGE_CHARS).collect()
}
