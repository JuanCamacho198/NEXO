//! Persistent torrent engine settings, credential wiring and connection test.
//!
//! The default engine is the in-process `builtin` engine; `utorrent` remains an
//! optional external engine. Non-secret settings live as scalar rows in
//! `app_settings` under the reserved `torrent.*` prefix; the generic
//! `upsertSettings` command rejects that prefix so the renderer cannot bypass
//! the master-switch consent invariant, the endpoint guard or the builtin
//! path/rate bounds. Credentials are stored only through the `CredentialStore`
//! port (DPAPI-backed `DpapiFileCredentialStore` in production), never in
//! `app_settings`, never returned to the renderer in clear and never logged.
//!
//! Persisted keys:
//! - `torrent.enabled`, `torrent.consentAcknowledged` (master switch + legal ack)
//! - `torrent.engine`: `"builtin"` (default) or `"utorrent"`
//! - `torrent.endpointHost`, `torrent.endpointPort`, `torrent.endpointBasePath`,
//!   `torrent.allowLan` (uTorrent external endpoint; validated on save regardless
//!   of the selected engine so stored fields can never hold unsafe values)
//! - `torrent.builtin.downloadDir`: custom absolute folder, `""` = default
//!   `<app_data>/torrents` resolved server-side
//! - `torrent.builtin.listenPort`: `0` = ephemeral (default) or 1..=65535
//! - `torrent.builtin.dht` (default true), `torrent.builtin.lsd` (default false),
//!   `torrent.builtin.upnp` (default false)
//! - `torrent.builtin.seedPolicy`: `"stop-after-import"` (default) or
//!   `"keep-seeding"`
//! - `torrent.builtin.downloadRateCapBps`, `torrent.builtin.uploadRateCapBps`:
//!   bytes per second, `0` = unlimited (default)

use std::net::{IpAddr, SocketAddr};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use tauri::State;

use crate::commands::torrent_engine::{EmbeddedEngineKey, EmbeddedEngineManager};
use crate::error::AppResult;
use crate::layout;
use crate::repository::LibraryRepository;
use crate::state::AppState;
use crate::torrent::{
    CredentialStore, DpapiFileCredentialStore, EmbeddedTorrentClient, EmbeddedTorrentSettings,
    TorrentClient, TorrentClientSettings, TorrentError, UTorrentClient, UTORRENT_SERVICE,
};

pub const TORRENT_ENABLED_SETTING_KEY: &str = "torrent.enabled";
pub const TORRENT_ENDPOINT_SCHEME_SETTING_KEY: &str = "torrent.endpointScheme";
pub const TORRENT_ENDPOINT_HOST_SETTING_KEY: &str = "torrent.endpointHost";
pub const TORRENT_ENDPOINT_PORT_SETTING_KEY: &str = "torrent.endpointPort";
pub const TORRENT_ENDPOINT_BASE_PATH_SETTING_KEY: &str = "torrent.endpointBasePath";
pub const TORRENT_ALLOW_LAN_SETTING_KEY: &str = "torrent.allowLan";
pub const TORRENT_CONSENT_ACKNOWLEDGED_SETTING_KEY: &str = "torrent.consentAcknowledged";
pub const TORRENT_ENGINE_SETTING_KEY: &str = "torrent.engine";
pub const TORRENT_BUILTIN_DOWNLOAD_DIR_SETTING_KEY: &str = "torrent.builtin.downloadDir";
pub const TORRENT_BUILTIN_LISTEN_PORT_SETTING_KEY: &str = "torrent.builtin.listenPort";
pub const TORRENT_BUILTIN_DHT_SETTING_KEY: &str = "torrent.builtin.dht";
pub const TORRENT_BUILTIN_LSD_SETTING_KEY: &str = "torrent.builtin.lsd";
pub const TORRENT_BUILTIN_UPNP_SETTING_KEY: &str = "torrent.builtin.upnp";
pub const TORRENT_BUILTIN_SEED_POLICY_SETTING_KEY: &str = "torrent.builtin.seedPolicy";
pub const TORRENT_BUILTIN_DOWNLOAD_RATE_CAP_SETTING_KEY: &str =
    "torrent.builtin.downloadRateCapBps";
pub const TORRENT_BUILTIN_UPLOAD_RATE_CAP_SETTING_KEY: &str = "torrent.builtin.uploadRateCapBps";
pub const TORRENT_SEED_RATIO_LIMIT_SETTING_KEY: &str = "torrent.seedRatioLimit";
pub const TORRENT_SEED_TIME_LIMIT_MINUTES_SETTING_KEY: &str = "torrent.seedTimeLimitMinutes";
pub const TORRENT_BUILTIN_SOCKS_PROXY_URL_SETTING_KEY: &str = "torrent.builtin.socksProxyUrl";
pub const TORRENT_BUILTIN_BIND_IP_SETTING_KEY: &str = "torrent.builtin.bindIp";

pub const DEFAULT_TORRENT_SCHEME: &str = "http";
pub const DEFAULT_TORRENT_HOST: &str = "127.0.0.1";
pub const DEFAULT_TORRENT_PORT: u16 = 8080;
pub const DEFAULT_TORRENT_BASE_PATH: &str = "/gui/";
pub const BUILTIN_TORRENTS_DIR_NAME: &str = "torrents";
pub const MAX_BUILTIN_DOWNLOAD_DIR_CHARS: usize = 1024;
pub const MAX_BUILTIN_RATE_CAP_BPS: u32 = 1_000_000_000;
pub const MAX_SEED_RATIO_LIMIT: f64 = 100.0;
pub const MAX_SEED_TIME_LIMIT_MINUTES: u32 = 525_600;

pub const UTORRENT_USERNAME_ACCOUNT: &str = "username";
pub const UTORRENT_PASSWORD_ACCOUNT: &str = "password";
pub const UTORRENT_CREDENTIALS_FILE_NAME: &str = "utorrent-credentials.bin";

const MAX_HOST_CHARS: usize = 255;
const MAX_BASE_PATH_BYTES: usize = 256;
const MAX_USERNAME_BYTES: usize = 256;
const MAX_PASSWORD_BYTES: usize = 4096;
const MAX_DETAIL_CHARS: usize = 300;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum TorrentEngine {
    #[default]
    Builtin,
    UTorrent,
}

impl TorrentEngine {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Builtin => "builtin",
            Self::UTorrent => "utorrent",
        }
    }
}

/// `stop-after-import` (default: seed only until the file is imported),
/// `keep-seeding`, or `remove-and-delete-after-import` (remove torrent and
/// delete downloaded data after a verified library import).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum TorrentSeedPolicy {
    #[default]
    StopAfterImport,
    KeepSeeding,
    RemoveAndDeleteAfterImport,
}

fn default_true() -> bool {
    true
}

/// Non-secret persisted torrent settings. T6 reads this with
/// [`load_torrent_settings`], builds the embedded engine with
/// [`embedded_settings_for`] and the uTorrent client with
/// [`build_utorrent_client`].
#[derive(Debug, Clone, PartialEq)]
pub struct TorrentSettingsRecord {
    pub enabled: bool,
    pub endpoint_scheme: String,
    pub endpoint_host: String,
    pub endpoint_port: u16,
    pub endpoint_base_path: String,
    pub allow_lan: bool,
    pub consent_acknowledged: bool,
    pub engine: TorrentEngine,
    /// Custom download folder; `None` means the default app-data `torrents/`.
    pub builtin_download_dir: Option<String>,
    /// `0` = ephemeral listener.
    pub builtin_listen_port: u16,
    pub builtin_dht: bool,
    pub builtin_lsd: bool,
    pub builtin_upnp: bool,
    pub builtin_seed_policy: TorrentSeedPolicy,
    /// Bytes per second; `0` = unlimited.
    pub builtin_download_rate_cap_bps: u32,
    pub builtin_upload_rate_cap_bps: u32,
    /// Optional upload ratio cap when `keep-seeding` is active.
    pub seed_ratio_limit: Option<f64>,
    /// Optional seeding duration cap in minutes when `keep-seeding` is active.
    pub seed_time_limit_minutes: Option<u32>,
    /// Optional SOCKS5/SOCKS5H proxy URL for the embedded engine.
    pub builtin_socks_proxy_url: Option<String>,
    /// Optional explicit IP address to bind the embedded engine listener to.
    pub builtin_bind_ip: Option<String>,
}

impl Default for TorrentSettingsRecord {
    fn default() -> Self {
        Self {
            enabled: false,
            endpoint_scheme: DEFAULT_TORRENT_SCHEME.to_string(),
            endpoint_host: DEFAULT_TORRENT_HOST.to_string(),
            endpoint_port: DEFAULT_TORRENT_PORT,
            endpoint_base_path: DEFAULT_TORRENT_BASE_PATH.to_string(),
            allow_lan: false,
            consent_acknowledged: false,
            engine: TorrentEngine::Builtin,
            builtin_download_dir: None,
            builtin_listen_port: 0,
            builtin_dht: true,
            builtin_lsd: false,
            builtin_upnp: false,
            builtin_seed_policy: TorrentSeedPolicy::StopAfterImport,
            builtin_download_rate_cap_bps: 0,
            builtin_upload_rate_cap_bps: 0,
            seed_ratio_limit: None,
            seed_time_limit_minutes: None,
            builtin_socks_proxy_url: None,
            builtin_bind_ip: None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentSettingsDto {
    pub enabled: bool,
    #[serde(default)]
    pub scheme: Option<String>,
    pub endpoint_host: String,
    pub endpoint_port: u16,
    pub endpoint_base_path: String,
    pub allow_lan: bool,
    pub consent_acknowledged: bool,
    pub has_stored_username: bool,
    pub has_stored_password: bool,
    pub engine: TorrentEngine,
    /// Custom builtin download folder; `""` means the default folder.
    pub builtin_download_dir: String,
    /// Server-resolved default folder (`<app_data>/torrents`).
    pub builtin_default_download_dir: String,
    pub builtin_listen_port: u16,
    pub builtin_dht: bool,
    pub builtin_lsd: bool,
    pub builtin_upnp: bool,
    pub builtin_seed_policy: TorrentSeedPolicy,
    pub builtin_download_rate_cap_bps: u32,
    pub builtin_upload_rate_cap_bps: u32,
    #[serde(default)]
    pub seed_ratio_limit: Option<f64>,
    #[serde(default)]
    pub seed_time_limit_minutes: Option<u32>,
    #[serde(default)]
    pub builtin_socks_proxy_url: Option<String>,
    #[serde(default)]
    pub builtin_bind_ip: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentSettingsInput {
    pub enabled: bool,
    #[serde(default)]
    pub scheme: Option<String>,
    pub endpoint_host: String,
    pub endpoint_port: u16,
    pub endpoint_base_path: String,
    pub allow_lan: bool,
    pub consent_acknowledged: bool,
    #[serde(default)]
    pub engine: TorrentEngine,
    #[serde(default)]
    pub builtin_download_dir: String,
    #[serde(default)]
    pub builtin_listen_port: u16,
    #[serde(default = "default_true")]
    pub builtin_dht: bool,
    #[serde(default)]
    pub builtin_lsd: bool,
    #[serde(default)]
    pub builtin_upnp: bool,
    #[serde(default)]
    pub builtin_seed_policy: TorrentSeedPolicy,
    #[serde(default)]
    pub builtin_download_rate_cap_bps: u32,
    #[serde(default)]
    pub builtin_upload_rate_cap_bps: u32,
    #[serde(default)]
    pub seed_ratio_limit: Option<f64>,
    #[serde(default)]
    pub seed_time_limit_minutes: Option<u32>,
    #[serde(default)]
    pub builtin_socks_proxy_url: Option<String>,
    #[serde(default)]
    pub builtin_bind_ip: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentCredentialsInput {
    pub username: String,
    /// `Some("")` stores a blank password (allowed by uTorrent); `None` keeps
    /// any previously stored password untouched.
    #[serde(default)]
    pub password: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentCredentialsStatusDto {
    pub has_stored_username: bool,
    pub has_stored_password: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub enum TorrentConnectionStatus {
    Ok,
    EndpointRejected,
    AuthFailed,
    Unreachable,
    ConnectionRefused,
    Timeout,
    WrongPort,
    BadToken,
    UnexpectedStatus,
    ParseError,
    ResponseTooLarge,
    ApiError,
    InvalidConfig,
    InvalidInput,
    MissingCredentials,
    CredentialStoreError,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentConnectionResultDto {
    pub status: TorrentConnectionStatus,
    pub detail: Option<String>,
}

pub fn credentials_path(app_data_dir: &Path) -> PathBuf {
    layout::secrets_dir(app_data_dir).join(UTORRENT_CREDENTIALS_FILE_NAME)
}

pub fn credential_store_for(app_data_dir: &Path) -> DpapiFileCredentialStore {
    DpapiFileCredentialStore::new(credentials_path(app_data_dir))
}

fn parse_bool_setting(settings: &[crate::models::AppSettingDto], key: &str) -> Option<bool> {
    settings
        .iter()
        .find(|setting| setting.key == key)
        .and_then(|setting| serde_json::from_str::<bool>(&setting.value_json).ok())
}

fn parse_string_setting(settings: &[crate::models::AppSettingDto], key: &str) -> Option<String> {
    settings
        .iter()
        .find(|setting| setting.key == key)
        .and_then(|setting| serde_json::from_str::<String>(&setting.value_json).ok())
        .map(|value| value.trim().to_string())
        .filter(|value| !value.is_empty())
}

fn parse_port_setting(settings: &[crate::models::AppSettingDto], key: &str) -> Option<u16> {
    settings
        .iter()
        .find(|setting| setting.key == key)
        .and_then(|setting| serde_json::from_str::<u16>(&setting.value_json).ok())
        .filter(|port| *port > 0)
}

fn parse_u16_setting(settings: &[crate::models::AppSettingDto], key: &str) -> Option<u16> {
    settings
        .iter()
        .find(|setting| setting.key == key)
        .and_then(|setting| serde_json::from_str::<u16>(&setting.value_json).ok())
}

fn parse_u32_setting(settings: &[crate::models::AppSettingDto], key: &str) -> Option<u32> {
    settings
        .iter()
        .find(|setting| setting.key == key)
        .and_then(|setting| serde_json::from_str::<u32>(&setting.value_json).ok())
}

fn parse_serde_setting<T: DeserializeOwned>(
    settings: &[crate::models::AppSettingDto],
    key: &str,
) -> Option<T> {
    settings
        .iter()
        .find(|setting| setting.key == key)
        .and_then(|setting| serde_json::from_str::<T>(&setting.value_json).ok())
}

fn parse_f64_setting(settings: &[crate::models::AppSettingDto], key: &str) -> Option<f64> {
    settings
        .iter()
        .find(|setting| setting.key == key)
        .and_then(|setting| serde_json::from_str::<Option<f64>>(&setting.value_json).ok().flatten())
}

fn parse_optional_u32_setting(settings: &[crate::models::AppSettingDto], key: &str) -> Option<u32> {
    settings
        .iter()
        .find(|setting| setting.key == key)
        .and_then(|setting| serde_json::from_str::<Option<u32>>(&setting.value_json).ok().flatten())
}

pub fn load_torrent_settings(repo: &LibraryRepository) -> AppResult<TorrentSettingsRecord> {
    let settings = repo.get_settings()?;
    let defaults = TorrentSettingsRecord::default();
    let endpoint_scheme = parse_string_setting(&settings, TORRENT_ENDPOINT_SCHEME_SETTING_KEY)
        .and_then(|value| validate_endpoint_scheme(Some(&value)).ok())
        .unwrap_or(defaults.endpoint_scheme);
    let seed_ratio_limit = parse_f64_setting(&settings, TORRENT_SEED_RATIO_LIMIT_SETTING_KEY)
        .filter(|value| value.is_finite() && *value > 0.0 && *value <= MAX_SEED_RATIO_LIMIT);
    let seed_time_limit_minutes =
        parse_optional_u32_setting(&settings, TORRENT_SEED_TIME_LIMIT_MINUTES_SETTING_KEY)
            .filter(|value| *value > 0 && *value <= MAX_SEED_TIME_LIMIT_MINUTES);
    let builtin_socks_proxy_url =
        parse_string_setting(&settings, TORRENT_BUILTIN_SOCKS_PROXY_URL_SETTING_KEY)
            .and_then(|value| validate_builtin_socks_proxy_url(Some(&value)).ok().flatten());
    let builtin_bind_ip = parse_string_setting(&settings, TORRENT_BUILTIN_BIND_IP_SETTING_KEY)
        .and_then(|value| validate_builtin_bind_ip(Some(&value)).ok().flatten());
    Ok(TorrentSettingsRecord {
        enabled: parse_bool_setting(&settings, TORRENT_ENABLED_SETTING_KEY)
            .unwrap_or(defaults.enabled),
        endpoint_scheme,
        endpoint_host: parse_string_setting(&settings, TORRENT_ENDPOINT_HOST_SETTING_KEY)
            .unwrap_or(defaults.endpoint_host),
        endpoint_port: parse_port_setting(&settings, TORRENT_ENDPOINT_PORT_SETTING_KEY)
            .unwrap_or(defaults.endpoint_port),
        endpoint_base_path: parse_string_setting(&settings, TORRENT_ENDPOINT_BASE_PATH_SETTING_KEY)
            .unwrap_or(defaults.endpoint_base_path),
        allow_lan: parse_bool_setting(&settings, TORRENT_ALLOW_LAN_SETTING_KEY)
            .unwrap_or(defaults.allow_lan),
        consent_acknowledged: parse_bool_setting(
            &settings,
            TORRENT_CONSENT_ACKNOWLEDGED_SETTING_KEY,
        )
        .unwrap_or(defaults.consent_acknowledged),
        engine: parse_serde_setting(&settings, TORRENT_ENGINE_SETTING_KEY)
            .unwrap_or(defaults.engine),
        builtin_download_dir: parse_string_setting(
            &settings,
            TORRENT_BUILTIN_DOWNLOAD_DIR_SETTING_KEY,
        ),
        builtin_listen_port: parse_u16_setting(&settings, TORRENT_BUILTIN_LISTEN_PORT_SETTING_KEY)
            .unwrap_or(defaults.builtin_listen_port),
        builtin_dht: parse_bool_setting(&settings, TORRENT_BUILTIN_DHT_SETTING_KEY)
            .unwrap_or(defaults.builtin_dht),
        builtin_lsd: parse_bool_setting(&settings, TORRENT_BUILTIN_LSD_SETTING_KEY)
            .unwrap_or(defaults.builtin_lsd),
        builtin_upnp: parse_bool_setting(&settings, TORRENT_BUILTIN_UPNP_SETTING_KEY)
            .unwrap_or(defaults.builtin_upnp),
        builtin_seed_policy: parse_serde_setting(
            &settings,
            TORRENT_BUILTIN_SEED_POLICY_SETTING_KEY,
        )
        .unwrap_or(defaults.builtin_seed_policy),
        builtin_download_rate_cap_bps: parse_u32_setting(
            &settings,
            TORRENT_BUILTIN_DOWNLOAD_RATE_CAP_SETTING_KEY,
        )
        .filter(|bps| *bps <= MAX_BUILTIN_RATE_CAP_BPS)
        .unwrap_or(defaults.builtin_download_rate_cap_bps),
        builtin_upload_rate_cap_bps: parse_u32_setting(
            &settings,
            TORRENT_BUILTIN_UPLOAD_RATE_CAP_SETTING_KEY,
        )
        .filter(|bps| *bps <= MAX_BUILTIN_RATE_CAP_BPS)
        .unwrap_or(defaults.builtin_upload_rate_cap_bps),
        seed_ratio_limit,
        seed_time_limit_minutes,
        builtin_socks_proxy_url,
        builtin_bind_ip,
    })
}

fn validate_host(raw: &str) -> Result<String, TorrentError> {
    let host = raw.trim();
    if host.is_empty() {
        return Err(TorrentError::InvalidConfig("endpoint host is required".to_string()));
    }
    if host.chars().count() > MAX_HOST_CHARS {
        return Err(TorrentError::InvalidConfig("endpoint host is too long".to_string()));
    }
    if host.bytes().any(|byte| byte.is_ascii_control() || byte.is_ascii_whitespace()) {
        return Err(TorrentError::InvalidConfig(
            "endpoint host must not contain whitespace or control characters".to_string(),
        ));
    }
    if host.contains(['/', '\\', '?', '#', '@']) {
        return Err(TorrentError::InvalidConfig(
            "endpoint host contains unsupported characters".to_string(),
        ));
    }
    if host.contains(':') && !(host.starts_with('[') && host.ends_with(']')) {
        return Err(TorrentError::InvalidConfig(
            "IPv6 hosts must be wrapped in brackets".to_string(),
        ));
    }
    Ok(host.to_string())
}

fn normalize_base_path(raw: &str) -> Result<String, TorrentError> {
    let path = raw.trim();
    if path.is_empty() || path == "/" {
        return Ok(DEFAULT_TORRENT_BASE_PATH.to_string());
    }
    if path.len() > MAX_BASE_PATH_BYTES {
        return Err(TorrentError::InvalidConfig("endpoint base path is too long".to_string()));
    }
    if path
        .bytes()
        .any(|byte| byte.is_ascii_control() || byte.is_ascii_whitespace() || byte == b'\\')
        || path.contains(['?', '#'])
    {
        return Err(TorrentError::InvalidConfig(
            "endpoint base path contains unsupported characters".to_string(),
        ));
    }
    if path.split('/').any(|segment| segment == "..") {
        return Err(TorrentError::InvalidConfig(
            "endpoint base path must not contain parent segments".to_string(),
        ));
    }
    let mut normalized = path.to_string();
    if !normalized.starts_with('/') {
        normalized.insert(0, '/');
    }
    if !normalized.ends_with('/') {
        normalized.push('/');
    }
    Ok(normalized)
}

pub fn validate_endpoint_scheme(raw: Option<&str>) -> Result<String, TorrentError> {
    let Some(raw) = raw else {
        return Ok(DEFAULT_TORRENT_SCHEME.to_string());
    };
    let trimmed = raw.trim().to_ascii_lowercase();
    if trimmed.is_empty() {
        return Ok(DEFAULT_TORRENT_SCHEME.to_string());
    }
    match trimmed.as_str() {
        "http" | "https" => Ok(trimmed),
        _ => Err(TorrentError::InvalidConfig(
            "endpoint scheme must be \"http\" or \"https\"".to_string(),
        )),
    }
}

pub fn build_endpoint_url_with_scheme(
    scheme: &str,
    host: &str,
    port: u16,
    base_path: &str,
) -> Result<String, TorrentError> {
    let scheme = validate_endpoint_scheme(Some(scheme))?;
    if port == 0 {
        return Err(TorrentError::InvalidConfig(
            "endpoint port must be between 1 and 65535".to_string(),
        ));
    }
    let host = validate_host(host)?;
    let base_path = normalize_base_path(base_path)?;
    Ok(format!("{scheme}://{host}:{port}{base_path}"))
}

pub fn build_endpoint_url(host: &str, port: u16, base_path: &str) -> Result<String, TorrentError> {
    build_endpoint_url_with_scheme(DEFAULT_TORRENT_SCHEME, host, port, base_path)
}

/// Validate scheme/host/port/base path AND run the torrent endpoint guard.
/// Returns the normalized endpoint URL; callers cannot skip the guard.
pub fn validate_endpoint_fields_with_scheme(
    scheme: &str,
    host: &str,
    port: u16,
    base_path: &str,
    allow_lan: bool,
) -> Result<String, TorrentError> {
    let endpoint = build_endpoint_url_with_scheme(scheme, host, port, base_path)?;
    crate::torrent::validate_endpoint(&endpoint, allow_lan)?;
    Ok(endpoint)
}

/// Validate host/port/base path AND run the torrent endpoint guard. Returns the
/// normalized endpoint URL; callers cannot skip the guard.
pub fn validate_endpoint_fields(
    host: &str,
    port: u16,
    base_path: &str,
    allow_lan: bool,
) -> Result<String, TorrentError> {
    validate_endpoint_fields_with_scheme(DEFAULT_TORRENT_SCHEME, host, port, base_path, allow_lan)
}

/// Validate the optional custom builtin download folder. Empty means the
/// server-resolved default folder; a custom folder must be an absolute path
/// with normal components only (no device paths, parent/current segments,
/// control characters) and a bounded length.
pub fn validate_builtin_download_dir(raw: &str) -> Result<Option<String>, TorrentError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(None);
    }
    if trimmed.chars().count() > MAX_BUILTIN_DOWNLOAD_DIR_CHARS {
        return Err(TorrentError::InvalidConfig("builtin download folder is too long".to_string()));
    }
    if trimmed.bytes().any(|byte| byte.is_ascii_control()) {
        return Err(TorrentError::InvalidConfig(
            "builtin download folder must not contain control characters".to_string(),
        ));
    }
    if trimmed.starts_with(r"\\?\") || trimmed.starts_with(r"\\.\") {
        return Err(TorrentError::InvalidConfig(
            "builtin download folder must not be a device path".to_string(),
        ));
    }
    if trimmed.split(['/', '\\']).any(|segment| segment == "..") {
        return Err(TorrentError::InvalidConfig(
            "builtin download folder must not contain parent segments".to_string(),
        ));
    }
    let path = Path::new(trimmed);
    if !path.is_absolute() {
        return Err(TorrentError::InvalidConfig(
            "builtin download folder must be an absolute path".to_string(),
        ));
    }
    let mut has_normal = false;
    for component in path.components() {
        match component {
            Component::Prefix(_) | Component::RootDir => {}
            Component::Normal(_) => has_normal = true,
            Component::CurDir | Component::ParentDir => {
                return Err(TorrentError::InvalidConfig(
                    "builtin download folder must not contain relative segments".to_string(),
                ));
            }
        }
    }
    if !has_normal {
        return Err(TorrentError::InvalidConfig(
            "builtin download folder must not be a root directory".to_string(),
        ));
    }
    Ok(Some(trimmed.to_string()))
}

pub fn validate_builtin_rate_cap(bps: u32) -> Result<u32, TorrentError> {
    if bps > MAX_BUILTIN_RATE_CAP_BPS {
        return Err(TorrentError::InvalidConfig(format!(
            "builtin rate cap must be between 0 and {MAX_BUILTIN_RATE_CAP_BPS} bytes per second"
        )));
    }
    Ok(bps)
}

pub fn validate_seed_ratio_limit(raw: Option<f64>) -> Result<Option<f64>, TorrentError> {
    let Some(value) = raw else {
        return Ok(None);
    };
    if !value.is_finite() || !(0.0..=MAX_SEED_RATIO_LIMIT).contains(&value) {
        return Err(TorrentError::InvalidConfig(format!(
            "seed ratio limit must be between 0 and {MAX_SEED_RATIO_LIMIT}"
        )));
    }
    if value == 0.0 {
        return Ok(None);
    }
    Ok(Some(value))
}

pub fn validate_seed_time_limit_minutes(raw: Option<u32>) -> Result<Option<u32>, TorrentError> {
    let Some(value) = raw else {
        return Ok(None);
    };
    if value == 0 {
        return Ok(None);
    }
    if value > MAX_SEED_TIME_LIMIT_MINUTES {
        return Err(TorrentError::InvalidConfig(format!(
            "seed time limit must be between 0 and {MAX_SEED_TIME_LIMIT_MINUTES} minutes"
        )));
    }
    Ok(Some(value))
}

pub fn validate_builtin_socks_proxy_url(raw: Option<&str>) -> Result<Option<String>, TorrentError> {
    let Some(raw) = raw else {
        return Ok(None);
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(None);
    }
    crate::torrent::embedded::validate_socks_proxy_url(trimmed)?;
    Ok(Some(trimmed.to_string()))
}

pub fn validate_builtin_bind_ip(raw: Option<&str>) -> Result<Option<String>, TorrentError> {
    let Some(raw) = raw else {
        return Ok(None);
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(None);
    }
    let ip: IpAddr = trimmed.parse().map_err(|_| {
        TorrentError::InvalidConfig(
            "builtin bind IP must be a valid IPv4 or IPv6 address".to_string(),
        )
    })?;
    Ok(Some(ip.to_string()))
}

pub fn save_torrent_settings(
    repo: &LibraryRepository,
    input: &TorrentSettingsInput,
) -> Result<TorrentSettingsRecord, String> {
    save_torrent_settings_with_default_dir(repo, input, None)
}

/// Save settings; `default_download_dir` lets the command collapse a custom
/// path equal to the server-resolved default folder back to "use default".
pub fn save_torrent_settings_with_default_dir(
    repo: &LibraryRepository,
    input: &TorrentSettingsInput,
    default_download_dir: Option<&Path>,
) -> Result<TorrentSettingsRecord, String> {
    if input.enabled && !input.consent_acknowledged {
        return Err(
            "torrent support cannot be enabled without acknowledging the legal responsibility warning"
                .to_string(),
        );
    }
    let scheme =
        validate_endpoint_scheme(input.scheme.as_deref()).map_err(|error| error.to_string())?;
    validate_endpoint_fields_with_scheme(
        &scheme,
        &input.endpoint_host,
        input.endpoint_port,
        &input.endpoint_base_path,
        input.allow_lan,
    )
    .map_err(|error| error.to_string())?;
    validate_builtin_rate_cap(input.builtin_download_rate_cap_bps)
        .map_err(|error| error.to_string())?;
    validate_builtin_rate_cap(input.builtin_upload_rate_cap_bps)
        .map_err(|error| error.to_string())?;
    let seed_ratio_limit =
        validate_seed_ratio_limit(input.seed_ratio_limit).map_err(|error| error.to_string())?;
    let seed_time_limit_minutes = validate_seed_time_limit_minutes(input.seed_time_limit_minutes)
        .map_err(|error| error.to_string())?;
    let builtin_socks_proxy_url =
        validate_builtin_socks_proxy_url(input.builtin_socks_proxy_url.as_deref())
            .map_err(|error| error.to_string())?;
    let builtin_bind_ip = validate_builtin_bind_ip(input.builtin_bind_ip.as_deref())
        .map_err(|error| error.to_string())?;
    let host = validate_host(&input.endpoint_host).map_err(|error| error.to_string())?;
    let base_path =
        normalize_base_path(&input.endpoint_base_path).map_err(|error| error.to_string())?;
    let mut download_dir = validate_builtin_download_dir(&input.builtin_download_dir)
        .map_err(|error| error.to_string())?;
    if let (Some(custom), Some(default)) = (download_dir.as_deref(), default_download_dir) {
        if Path::new(custom) == default {
            download_dir = None;
        }
    }
    let download_dir_value = download_dir.clone().unwrap_or_default();
    let seed_ratio_value = seed_ratio_limit.unwrap_or(0.0);
    let seed_time_value = seed_time_limit_minutes.unwrap_or(0);
    let socks_proxy_value = builtin_socks_proxy_url.clone().unwrap_or_default();
    let bind_ip_value = builtin_bind_ip.clone().unwrap_or_default();
    let values = [
        (TORRENT_ENABLED_SETTING_KEY, serde_json::to_string(&input.enabled).unwrap()),
        (TORRENT_ENDPOINT_SCHEME_SETTING_KEY, serde_json::to_string(&scheme).unwrap()),
        (TORRENT_ENDPOINT_HOST_SETTING_KEY, serde_json::to_string(&host).unwrap()),
        (TORRENT_ENDPOINT_PORT_SETTING_KEY, serde_json::to_string(&input.endpoint_port).unwrap()),
        (TORRENT_ENDPOINT_BASE_PATH_SETTING_KEY, serde_json::to_string(&base_path).unwrap()),
        (TORRENT_ALLOW_LAN_SETTING_KEY, serde_json::to_string(&input.allow_lan).unwrap()),
        (
            TORRENT_CONSENT_ACKNOWLEDGED_SETTING_KEY,
            serde_json::to_string(&input.consent_acknowledged).unwrap(),
        ),
        (TORRENT_ENGINE_SETTING_KEY, serde_json::to_string(&input.engine).unwrap()),
        (
            TORRENT_BUILTIN_DOWNLOAD_DIR_SETTING_KEY,
            serde_json::to_string(&download_dir_value).unwrap(),
        ),
        (
            TORRENT_BUILTIN_LISTEN_PORT_SETTING_KEY,
            serde_json::to_string(&input.builtin_listen_port).unwrap(),
        ),
        (TORRENT_BUILTIN_DHT_SETTING_KEY, serde_json::to_string(&input.builtin_dht).unwrap()),
        (TORRENT_BUILTIN_LSD_SETTING_KEY, serde_json::to_string(&input.builtin_lsd).unwrap()),
        (TORRENT_BUILTIN_UPNP_SETTING_KEY, serde_json::to_string(&input.builtin_upnp).unwrap()),
        (
            TORRENT_BUILTIN_SEED_POLICY_SETTING_KEY,
            serde_json::to_string(&input.builtin_seed_policy).unwrap(),
        ),
        (
            TORRENT_BUILTIN_DOWNLOAD_RATE_CAP_SETTING_KEY,
            serde_json::to_string(&input.builtin_download_rate_cap_bps).unwrap(),
        ),
        (
            TORRENT_BUILTIN_UPLOAD_RATE_CAP_SETTING_KEY,
            serde_json::to_string(&input.builtin_upload_rate_cap_bps).unwrap(),
        ),
        (TORRENT_SEED_RATIO_LIMIT_SETTING_KEY, serde_json::to_string(&seed_ratio_value).unwrap()),
        (
            TORRENT_SEED_TIME_LIMIT_MINUTES_SETTING_KEY,
            serde_json::to_string(&seed_time_value).unwrap(),
        ),
        (
            TORRENT_BUILTIN_SOCKS_PROXY_URL_SETTING_KEY,
            serde_json::to_string(&socks_proxy_value).unwrap(),
        ),
        (TORRENT_BUILTIN_BIND_IP_SETTING_KEY, serde_json::to_string(&bind_ip_value).unwrap()),
    ];
    let conn = repo.connection();
    let tx = conn.unchecked_transaction().map_err(|error| error.to_string())?;
    let now = chrono::Utc::now().to_rfc3339();
    for (key, value_json) in values {
        tx.execute(
            "INSERT INTO app_settings (key, value_json, updated_at)
             VALUES (?1, ?2, ?3)
             ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json, updated_at = excluded.updated_at",
            rusqlite::params![key, value_json, now],
        )
        .map_err(|error| error.to_string())?;
    }
    tx.commit().map_err(|error| error.to_string())?;
    Ok(TorrentSettingsRecord {
        enabled: input.enabled,
        endpoint_scheme: scheme,
        endpoint_host: host,
        endpoint_port: input.endpoint_port,
        endpoint_base_path: base_path,
        allow_lan: input.allow_lan,
        consent_acknowledged: input.consent_acknowledged,
        engine: input.engine,
        builtin_download_dir: download_dir,
        builtin_listen_port: input.builtin_listen_port,
        builtin_dht: input.builtin_dht,
        builtin_lsd: input.builtin_lsd,
        builtin_upnp: input.builtin_upnp,
        builtin_seed_policy: input.builtin_seed_policy,
        builtin_download_rate_cap_bps: input.builtin_download_rate_cap_bps,
        builtin_upload_rate_cap_bps: input.builtin_upload_rate_cap_bps,
        seed_ratio_limit,
        seed_time_limit_minutes,
        builtin_socks_proxy_url,
        builtin_bind_ip,
    })
}

pub fn default_builtin_download_dir(app_data_dir: &Path) -> PathBuf {
    app_data_dir.join(BUILTIN_TORRENTS_DIR_NAME)
}

pub fn effective_builtin_download_dir(
    settings: &TorrentSettingsRecord,
    app_data_dir: &Path,
) -> PathBuf {
    match settings.builtin_download_dir.as_deref() {
        Some(custom) => PathBuf::from(custom),
        None => default_builtin_download_dir(app_data_dir),
    }
}

/// Build embedded engine settings from the persisted record. T6 uses this to
/// instantiate the engine; the connection test uses it for a start+stop probe.
pub fn embedded_settings_for(
    settings: &TorrentSettingsRecord,
    app_data_dir: &Path,
) -> EmbeddedTorrentSettings {
    let download_root = effective_builtin_download_dir(settings, app_data_dir);
    let upload_cap =
        (settings.builtin_upload_rate_cap_bps > 0).then_some(settings.builtin_upload_rate_cap_bps);
    let download_cap = (settings.builtin_download_rate_cap_bps > 0)
        .then_some(settings.builtin_download_rate_cap_bps);
    let mut engine = EmbeddedTorrentSettings::new(download_root)
        .with_dht(settings.builtin_dht)
        .with_trackers(true)
        .with_local_service_discovery(settings.builtin_lsd)
        .with_upnp(settings.builtin_upnp)
        .with_rate_caps(upload_cap, download_cap)
        .with_socks_proxy_url(settings.builtin_socks_proxy_url.clone());
    if let Some(ip) = settings.builtin_bind_ip.as_deref().and_then(|raw| raw.parse::<IpAddr>().ok())
    {
        engine = engine.with_listen_addr(SocketAddr::new(ip, settings.builtin_listen_port));
    } else {
        engine = engine.with_listen_port(settings.builtin_listen_port);
    }
    engine
}

fn credential_status(store: &dyn CredentialStore) -> TorrentCredentialsStatusDto {
    let has_stored_username = store
        .load_password(UTORRENT_SERVICE, UTORRENT_USERNAME_ACCOUNT)
        .ok()
        .flatten()
        .is_some_and(|value| !value.trim().is_empty());
    let has_stored_password =
        store.load_password(UTORRENT_SERVICE, UTORRENT_PASSWORD_ACCOUNT).ok().flatten().is_some();
    TorrentCredentialsStatusDto { has_stored_username, has_stored_password }
}

fn validate_username(raw: &str) -> Result<String, String> {
    let username = raw.trim();
    if username.is_empty() {
        return Err("username is required".to_string());
    }
    if username.len() > MAX_USERNAME_BYTES {
        return Err("username is too long".to_string());
    }
    if username.bytes().any(|byte| byte.is_ascii_control()) {
        return Err("username must not contain control characters".to_string());
    }
    Ok(username.to_string())
}

fn validate_password(raw: &str) -> Result<String, String> {
    if raw.len() > MAX_PASSWORD_BYTES {
        return Err("password is too long".to_string());
    }
    Ok(raw.to_string())
}

pub fn save_torrent_credentials_with(
    store: &dyn CredentialStore,
    input: &TorrentCredentialsInput,
) -> Result<TorrentCredentialsStatusDto, String> {
    let username = validate_username(&input.username)?;
    let password = match &input.password {
        Some(raw) => Some(validate_password(raw)?),
        None => None,
    };
    let previous_username = store
        .load_password(UTORRENT_SERVICE, UTORRENT_USERNAME_ACCOUNT)
        .map_err(|error| error.to_string())?;
    store
        .save_password(UTORRENT_SERVICE, UTORRENT_USERNAME_ACCOUNT, &username)
        .map_err(|error| error.to_string())?;
    if let Some(password) = password {
        if let Err(error) =
            store.save_password(UTORRENT_SERVICE, UTORRENT_PASSWORD_ACCOUNT, &password)
        {
            match previous_username {
                Some(previous) => {
                    let _ =
                        store.save_password(UTORRENT_SERVICE, UTORRENT_USERNAME_ACCOUNT, &previous);
                }
                None => {
                    let _ = store.delete_password(UTORRENT_SERVICE, UTORRENT_USERNAME_ACCOUNT);
                }
            }
            return Err(error.to_string());
        }
    }
    Ok(credential_status(store))
}

pub fn clear_torrent_credentials_with(
    store: &dyn CredentialStore,
) -> Result<TorrentCredentialsStatusDto, String> {
    store
        .delete_password(UTORRENT_SERVICE, UTORRENT_USERNAME_ACCOUNT)
        .map_err(|error| error.to_string())?;
    store
        .delete_password(UTORRENT_SERVICE, UTORRENT_PASSWORD_ACCOUNT)
        .map_err(|error| error.to_string())?;
    Ok(TorrentCredentialsStatusDto { has_stored_username: false, has_stored_password: false })
}

pub fn get_torrent_settings_with(
    repo: &LibraryRepository,
    store: &dyn CredentialStore,
    app_data_dir: &Path,
) -> Result<TorrentSettingsDto, String> {
    let record = load_torrent_settings(repo).map_err(|error| error.to_string())?;
    Ok(torrent_settings_dto(&record, store, app_data_dir))
}

fn torrent_settings_dto(
    record: &TorrentSettingsRecord,
    store: &dyn CredentialStore,
    app_data_dir: &Path,
) -> TorrentSettingsDto {
    let status = credential_status(store);
    TorrentSettingsDto {
        enabled: record.enabled,
        scheme: Some(record.endpoint_scheme.clone()),
        endpoint_host: record.endpoint_host.clone(),
        endpoint_port: record.endpoint_port,
        endpoint_base_path: record.endpoint_base_path.clone(),
        allow_lan: record.allow_lan,
        consent_acknowledged: record.consent_acknowledged,
        has_stored_username: status.has_stored_username,
        has_stored_password: status.has_stored_password,
        engine: record.engine,
        builtin_download_dir: record.builtin_download_dir.clone().unwrap_or_default(),
        builtin_default_download_dir: default_builtin_download_dir(app_data_dir)
            .to_string_lossy()
            .into_owned(),
        builtin_listen_port: record.builtin_listen_port,
        builtin_dht: record.builtin_dht,
        builtin_lsd: record.builtin_lsd,
        builtin_upnp: record.builtin_upnp,
        builtin_seed_policy: record.builtin_seed_policy,
        builtin_download_rate_cap_bps: record.builtin_download_rate_cap_bps,
        builtin_upload_rate_cap_bps: record.builtin_upload_rate_cap_bps,
        seed_ratio_limit: record.seed_ratio_limit,
        seed_time_limit_minutes: record.seed_time_limit_minutes,
        builtin_socks_proxy_url: record.builtin_socks_proxy_url.clone(),
        builtin_bind_ip: record.builtin_bind_ip.clone(),
    }
}

enum ClientSetupError {
    Endpoint(TorrentError),
    MissingCredentials,
    CredentialStore(String),
    Settings(String),
}

fn load_stored_credentials(
    store: &dyn CredentialStore,
) -> Result<(String, String), ClientSetupError> {
    let username = store
        .load_password(UTORRENT_SERVICE, UTORRENT_USERNAME_ACCOUNT)
        .map_err(|error| ClientSetupError::CredentialStore(error.to_string()))?
        .map(|value| value.trim().to_string())
        .filter(|value| !value.is_empty())
        .ok_or(ClientSetupError::MissingCredentials)?;
    let password = store
        .load_password(UTORRENT_SERVICE, UTORRENT_PASSWORD_ACCOUNT)
        .map_err(|error| ClientSetupError::CredentialStore(error.to_string()))?
        .unwrap_or_default();
    Ok((username, password))
}

fn prepare_utorrent_client(
    repo: &LibraryRepository,
    store: &dyn CredentialStore,
) -> Result<UTorrentClient, ClientSetupError> {
    let settings = load_torrent_settings(repo)
        .map_err(|error| ClientSetupError::Settings(error.to_string()))?;
    prepare_utorrent_client_from_settings(&settings, store)
}

fn prepare_utorrent_client_from_settings(
    settings: &TorrentSettingsRecord,
    store: &dyn CredentialStore,
) -> Result<UTorrentClient, ClientSetupError> {
    let endpoint = validate_endpoint_fields_with_scheme(
        &settings.endpoint_scheme,
        &settings.endpoint_host,
        settings.endpoint_port,
        &settings.endpoint_base_path,
        settings.allow_lan,
    )
    .map_err(ClientSetupError::Endpoint)?;
    let (username, password) = load_stored_credentials(store)?;
    UTorrentClient::from_settings(TorrentClientSettings::new(
        endpoint,
        username,
        password,
        settings.allow_lan,
    ))
    .map_err(ClientSetupError::Endpoint)
}

/// Build a ready uTorrent client from persisted settings + stored credentials.
/// T11 torrent transfer commands should use this instead of trusting renderer
/// input; missing credentials map to `InvalidConfig`.
pub fn build_utorrent_client(
    repo: &LibraryRepository,
    store: &dyn CredentialStore,
) -> Result<UTorrentClient, TorrentError> {
    prepare_utorrent_client(repo, store).map_err(map_client_setup_error)
}
/// Build a uTorrent client from an already-loaded settings record. Used by the
/// T6 engine factory so commands load settings once under the repository lock.
pub fn build_utorrent_client_from_settings(
    settings: &TorrentSettingsRecord,
    store: &dyn CredentialStore,
) -> Result<UTorrentClient, TorrentError> {
    prepare_utorrent_client_from_settings(settings, store).map_err(map_client_setup_error)
}
fn map_client_setup_error(error: ClientSetupError) -> TorrentError {
    match error {
        ClientSetupError::Endpoint(err) => err,
        ClientSetupError::MissingCredentials => {
            TorrentError::InvalidConfig("torrent client credentials are not configured".to_string())
        }
        ClientSetupError::CredentialStore(message) => {
            TorrentError::InvalidConfig(format!("credential store is unavailable: {message}"))
        }
        ClientSetupError::Settings(message) => TorrentError::InvalidConfig(message),
    }
}

pub fn torrent_error_status(error: &TorrentError) -> TorrentConnectionStatus {
    match error {
        TorrentError::ConnectionRefused(_) => TorrentConnectionStatus::ConnectionRefused,
        TorrentError::Unreachable(_) => TorrentConnectionStatus::Unreachable,
        TorrentError::WrongPort(_) => TorrentConnectionStatus::WrongPort,
        TorrentError::AuthFailed => TorrentConnectionStatus::AuthFailed,
        TorrentError::TokenFailed(_) => TorrentConnectionStatus::BadToken,
        TorrentError::UnexpectedStatus(_) => TorrentConnectionStatus::UnexpectedStatus,
        TorrentError::ParseError(_) => TorrentConnectionStatus::ParseError,
        TorrentError::Timeout | TorrentError::MetadataTimeout => TorrentConnectionStatus::Timeout,
        TorrentError::ResponseTooLarge => TorrentConnectionStatus::ResponseTooLarge,
        TorrentError::ApiError(_) => TorrentConnectionStatus::ApiError,
        TorrentError::InvalidConfig(_) => TorrentConnectionStatus::InvalidConfig,
        TorrentError::InvalidInput(_) => TorrentConnectionStatus::InvalidInput,
        TorrentError::EndpointNotAllowed(_) => TorrentConnectionStatus::EndpointRejected,
    }
}

fn sanitize_detail(detail: impl Into<String>) -> String {
    detail
        .into()
        .chars()
        .filter(|character| !character.is_control())
        .take(MAX_DETAIL_CHARS)
        .collect()
}

fn result_from_torrent_error(error: TorrentError) -> TorrentConnectionResultDto {
    let status = torrent_error_status(&error);
    TorrentConnectionResultDto { status, detail: Some(sanitize_detail(error.to_string())) }
}

fn result_from_setup_error(error: ClientSetupError) -> TorrentConnectionResultDto {
    match error {
        ClientSetupError::Endpoint(error) => result_from_torrent_error(error),
        ClientSetupError::MissingCredentials => TorrentConnectionResultDto {
            status: TorrentConnectionStatus::MissingCredentials,
            detail: Some("torrent client credentials are not configured".to_string()),
        },
        ClientSetupError::CredentialStore(message) => TorrentConnectionResultDto {
            status: TorrentConnectionStatus::CredentialStoreError,
            detail: Some(sanitize_detail(message)),
        },
        ClientSetupError::Settings(message) => TorrentConnectionResultDto {
            status: TorrentConnectionStatus::InvalidConfig,
            detail: Some(sanitize_detail(message)),
        },
    }
}

pub async fn run_torrent_connection_test(client: &UTorrentClient) -> TorrentConnectionResultDto {
    match <UTorrentClient as TorrentClient>::test_connection(client).await {
        Ok(()) => TorrentConnectionResultDto { status: TorrentConnectionStatus::Ok, detail: None },
        Err(error) => result_from_torrent_error(error),
    }
}

static WRITE_PROBE_COUNTER: AtomicU64 = AtomicU64::new(0);

fn prepare_builtin_download_root(download_root: &Path) -> Result<(), TorrentError> {
    std::fs::create_dir_all(download_root).map_err(|err| {
        TorrentError::InvalidConfig(format!("could not create torrent download folder: {err}"))
    })?;
    let probe = download_root.join(format!(
        ".nexo-write-test-{}-{}",
        std::process::id(),
        WRITE_PROBE_COUNTER.fetch_add(1, Ordering::Relaxed)
    ));
    std::fs::write(&probe, b"").map_err(|err| {
        TorrentError::InvalidConfig(format!("torrent download folder is not writable: {err}"))
    })?;
    let _ = std::fs::remove_file(&probe);
    Ok(())
}

/// Builtin engine connection test: verify the download folder is creatable and
/// writable, then reuse/probe the running `EmbeddedEngineManager` slot if its
/// `EmbeddedEngineKey` matches (avoiding a listen-port collision). Otherwise
/// start a temporary embedded engine with the current settings, run its
/// operational check and stop it again. Never downloads or deletes anything.
pub async fn test_builtin_connection_with_manager(
    manager: Option<&EmbeddedEngineManager>,
    settings: &TorrentSettingsRecord,
    app_data_dir: &Path,
) -> TorrentConnectionResultDto {
    let download_root = effective_builtin_download_dir(settings, app_data_dir);
    if let Err(error) = prepare_builtin_download_root(&download_root) {
        return result_from_torrent_error(error);
    }
    if let Some(manager) = manager {
        if let Some(running) = manager.snapshot_if_matches(settings, app_data_dir).await {
            return match <EmbeddedTorrentClient as TorrentClient>::test_connection(&running).await {
                Ok(()) => {
                    TorrentConnectionResultDto { status: TorrentConnectionStatus::Ok, detail: None }
                }
                Err(error) => result_from_torrent_error(error),
            };
        }
    }
    let engine_settings = embedded_settings_for(settings, app_data_dir);
    match EmbeddedTorrentClient::start(engine_settings).await {
        Ok(client) => {
            let result = match <EmbeddedTorrentClient as TorrentClient>::test_connection(&client)
                .await
            {
                Ok(()) => {
                    TorrentConnectionResultDto { status: TorrentConnectionStatus::Ok, detail: None }
                }
                Err(error) => result_from_torrent_error(error),
            };
            client.shutdown().await;
            result
        }
        Err(error) => result_from_torrent_error(error),
    }
}

pub async fn test_builtin_connection_with_settings(
    settings: &TorrentSettingsRecord,
    app_data_dir: &Path,
) -> TorrentConnectionResultDto {
    test_builtin_connection_with_manager(None, settings, app_data_dir).await
}

pub async fn test_torrent_connection_for_settings(
    settings: &TorrentSettingsRecord,
    store: &dyn CredentialStore,
    app_data_dir: &Path,
) -> TorrentConnectionResultDto {
    match settings.engine {
        TorrentEngine::Builtin => {
            test_builtin_connection_with_settings(settings, app_data_dir).await
        }
        TorrentEngine::UTorrent => match prepare_utorrent_client_from_settings(settings, store) {
            Ok(client) => run_torrent_connection_test(&client).await,
            Err(error) => result_from_setup_error(error),
        },
    }
}

pub async fn test_torrent_connection_with(
    repo: &LibraryRepository,
    store: &dyn CredentialStore,
    app_data_dir: &Path,
) -> TorrentConnectionResultDto {
    match load_torrent_settings(repo) {
        Ok(settings) => test_torrent_connection_for_settings(&settings, store, app_data_dir).await,
        Err(error) => result_from_torrent_error(TorrentError::InvalidConfig(error.to_string())),
    }
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn getTorrentSettings(state: State<'_, AppState>) -> Result<TorrentSettingsDto, String> {
    let repository = state.repository.lock().map_err(|error| error.to_string())?;
    let store = credential_store_for(&state.app_data_dir);
    if !repository.has_desktop_parity_schema().unwrap_or(false) {
        return Ok(torrent_settings_dto(
            &TorrentSettingsRecord::default(),
            &store,
            &state.app_data_dir,
        ));
    }
    get_torrent_settings_with(&repository, &store, &state.app_data_dir)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn saveTorrentSettings(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    input: TorrentSettingsInput,
) -> Result<TorrentSettingsDto, String> {
    let (previous, saved, store) = {
        let repository = state.repository.lock().map_err(|error| error.to_string())?;
        if !repository.has_desktop_parity_schema().unwrap_or(false) {
            return Err("settings store is not ready".to_string());
        }
        let previous = load_torrent_settings(&repository).map_err(|error| error.to_string())?;
        let default_dir = default_builtin_download_dir(&state.app_data_dir);
        let saved =
            save_torrent_settings_with_default_dir(&repository, &input, Some(&default_dir))?;
        let store = credential_store_for(&state.app_data_dir);
        (previous, saved, store)
    };
    if previous.engine != saved.engine {
        crate::commands::torrent_engine::handle_engine_switch(&app, &previous, &saved).await;
    } else if saved.engine == TorrentEngine::Builtin {
        let prev_key = EmbeddedEngineKey::from_settings(&previous, &state.app_data_dir);
        let next_key = EmbeddedEngineKey::from_settings(&saved, &state.app_data_dir);
        if prev_key != next_key && state.torrent_engine.is_running().await {
            if let Err(err) = state.torrent_engine.acquire(&saved, &state.app_data_dir).await {
                eprintln!(
                    "[nexo] embedded torrent engine restart after settings save failed: {err}"
                );
            }
        }
    }
    Ok(torrent_settings_dto(&saved, &store, &state.app_data_dir))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn saveTorrentCredentials(
    state: State<'_, AppState>,
    input: TorrentCredentialsInput,
) -> Result<TorrentCredentialsStatusDto, String> {
    let store = credential_store_for(&state.app_data_dir);
    save_torrent_credentials_with(&store, &input)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn clearTorrentCredentials(
    state: State<'_, AppState>,
) -> Result<TorrentCredentialsStatusDto, String> {
    let store = credential_store_for(&state.app_data_dir);
    clear_torrent_credentials_with(&store)
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn testTorrentConnection(
    state: State<'_, AppState>,
) -> Result<TorrentConnectionResultDto, String> {
    enum ConnectionPlan {
        Builtin { settings: TorrentSettingsRecord, app_data_dir: PathBuf },
        UTorrent(Result<UTorrentClient, ClientSetupError>),
    }
    let plan = {
        let repository = state.repository.lock().map_err(|error| error.to_string())?;
        if !repository.has_desktop_parity_schema().unwrap_or(false) {
            return Ok(TorrentConnectionResultDto {
                status: TorrentConnectionStatus::InvalidConfig,
                detail: Some("settings store is not ready".to_string()),
            });
        }
        let store = credential_store_for(&state.app_data_dir);
        let settings = match load_torrent_settings(&repository) {
            Ok(settings) => settings,
            Err(error) => {
                return Ok(TorrentConnectionResultDto {
                    status: TorrentConnectionStatus::InvalidConfig,
                    detail: Some(sanitize_detail(error.to_string())),
                });
            }
        };
        match settings.engine {
            TorrentEngine::Builtin => {
                ConnectionPlan::Builtin { settings, app_data_dir: state.app_data_dir.clone() }
            }
            TorrentEngine::UTorrent => {
                ConnectionPlan::UTorrent(prepare_utorrent_client_from_settings(&settings, &store))
            }
        }
    };
    match plan {
        ConnectionPlan::Builtin { settings, app_data_dir } => {
            Ok(test_builtin_connection_with_manager(
                Some(&state.torrent_engine),
                &settings,
                &app_data_dir,
            )
            .await)
        }
        ConnectionPlan::UTorrent(Ok(client)) => Ok(run_torrent_connection_test(&client).await),
        ConnectionPlan::UTorrent(Err(error)) => Ok(result_from_setup_error(error)),
    }
}

/// Recursively compute total bytes of regular files under `root`, without
/// following symlinks. Returns `0` if `root` does not exist.
pub fn compute_dir_size(root: &Path) -> u64 {
    if !root.exists() {
        return 0;
    }
    let mut total: u64 = 0;
    let mut stack = vec![root.to_path_buf()];
    while let Some(dir) = stack.pop() {
        let Ok(entries) = std::fs::read_dir(&dir) else {
            continue;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            let Ok(meta) = std::fs::symlink_metadata(&path) else {
                continue;
            };
            if meta.file_type().is_symlink() {
                continue;
            }
            if meta.is_dir() {
                stack.push(path);
            } else if meta.is_file() {
                total = total.saturating_add(meta.len());
            }
        }
    }
    total
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn getTorrentDownloadDirSize(state: State<'_, AppState>) -> Result<u64, String> {
    let dir = {
        let repository = state.repository.lock().map_err(|error| error.to_string())?;
        let settings = if repository.has_desktop_parity_schema().unwrap_or(false) {
            load_torrent_settings(&repository).map_err(|error| error.to_string())?
        } else {
            TorrentSettingsRecord::default()
        };
        effective_builtin_download_dir(&settings, &state.app_data_dir)
    };
    tauri::async_runtime::spawn_blocking(move || compute_dir_size(&dir))
        .await
        .map_err(|error| format!("failed to compute torrent download directory size: {error}"))
}

#[cfg(test)]
mod torrent_settings_tests {
    use super::*;
    use std::collections::HashMap;
    use std::future::Future;
    use std::io::{BufRead, BufReader, Write};
    use std::net::{SocketAddr, TcpListener, TcpStream};
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::{Arc, Mutex};
    use std::thread::{self, JoinHandle};
    use std::time::Duration;

    use crate::models::AppSettingDto;
    use crate::torrent::{CredentialError, DEFAULT_UTORRENT_ENDPOINT};

    const BASIC_ADMIN_SECRET: &str = "Basic YWRtaW46c2VjcmV0";

    fn new_repository() -> LibraryRepository {
        let connection = rusqlite::Connection::open_in_memory().unwrap();
        connection.execute_batch(include_str!("../../migrations/0001_init.sql")).unwrap();
        connection.execute_batch(include_str!("../../migrations/0002_books.sql")).unwrap();
        connection
            .execute_batch(include_str!("../../migrations/0004_desktop_feature_parity.sql"))
            .unwrap();
        LibraryRepository::new(connection)
    }

    fn run<T>(future: impl Future<Output = T>) -> T {
        tauri::async_runtime::block_on(future)
    }

    #[derive(Default)]
    struct MemoryCredentialStore {
        values: Mutex<HashMap<(String, String), String>>,
    }

    impl MemoryCredentialStore {
        fn get(&self, account: &str) -> Option<String> {
            self.values
                .lock()
                .unwrap()
                .get(&(UTORRENT_SERVICE.to_string(), account.to_string()))
                .cloned()
        }
    }

    impl CredentialStore for MemoryCredentialStore {
        fn save_password(
            &self,
            service: &str,
            account: &str,
            password: &str,
        ) -> Result<(), CredentialError> {
            self.values
                .lock()
                .unwrap()
                .insert((service.to_string(), account.to_string()), password.to_string());
            Ok(())
        }

        fn load_password(
            &self,
            service: &str,
            account: &str,
        ) -> Result<Option<String>, CredentialError> {
            Ok(self
                .values
                .lock()
                .unwrap()
                .get(&(service.to_string(), account.to_string()))
                .cloned())
        }

        fn delete_password(&self, service: &str, account: &str) -> Result<(), CredentialError> {
            self.values.lock().unwrap().remove(&(service.to_string(), account.to_string()));
            Ok(())
        }
    }

    fn input(host: &str, port: u16) -> TorrentSettingsInput {
        TorrentSettingsInput {
            enabled: true,
            scheme: None,
            endpoint_host: host.to_string(),
            endpoint_port: port,
            endpoint_base_path: "/gui/".to_string(),
            allow_lan: false,
            consent_acknowledged: true,
            engine: TorrentEngine::UTorrent,
            builtin_download_dir: String::new(),
            builtin_listen_port: 0,
            builtin_dht: true,
            builtin_lsd: false,
            builtin_upnp: false,
            builtin_seed_policy: TorrentSeedPolicy::StopAfterImport,
            builtin_download_rate_cap_bps: 0,
            builtin_upload_rate_cap_bps: 0,
            seed_ratio_limit: None,
            seed_time_limit_minutes: None,
            builtin_socks_proxy_url: None,
            builtin_bind_ip: None,
        }
    }

    fn builtin_input(download_dir: &str) -> TorrentSettingsInput {
        TorrentSettingsInput {
            engine: TorrentEngine::Builtin,
            builtin_download_dir: download_dir.to_string(),
            builtin_dht: false,
            ..input("127.0.0.1", DEFAULT_TORRENT_PORT)
        }
    }

    fn test_app_data() -> tempfile::TempDir {
        tempfile::tempdir().unwrap()
    }

    fn stored_credentials(store: &MemoryCredentialStore) {
        store.save_password(UTORRENT_SERVICE, UTORRENT_USERNAME_ACCOUNT, "admin").unwrap();
        store.save_password(UTORRENT_SERVICE, UTORRENT_PASSWORD_ACCOUNT, "secret").unwrap();
    }

    #[test]
    fn defaults_are_off_and_point_at_loopback() {
        let repo = new_repository();
        let settings = load_torrent_settings(&repo).unwrap();
        assert_eq!(settings, TorrentSettingsRecord::default());
        assert!(!settings.enabled);
        assert_eq!(settings.endpoint_host, "127.0.0.1");
        assert_eq!(settings.endpoint_port, 8080);
        assert_eq!(settings.endpoint_base_path, "/gui/");
        assert!(!settings.allow_lan);
        assert!(!settings.consent_acknowledged);
        assert_eq!(
            build_endpoint_url(
                &settings.endpoint_host,
                settings.endpoint_port,
                &settings.endpoint_base_path
            )
            .unwrap(),
            DEFAULT_UTORRENT_ENDPOINT
        );

        assert_eq!(settings.engine, TorrentEngine::Builtin);
        assert_eq!(settings.builtin_download_dir, None);
        assert_eq!(settings.builtin_listen_port, 0);
        assert!(settings.builtin_dht);
        assert!(!settings.builtin_lsd);
        assert!(!settings.builtin_upnp);
        assert_eq!(settings.builtin_seed_policy, TorrentSeedPolicy::StopAfterImport);
        assert_eq!(settings.builtin_download_rate_cap_bps, 0);
        assert_eq!(settings.builtin_upload_rate_cap_bps, 0);

        let store = MemoryCredentialStore::default();
        let app_data = test_app_data();
        let dto = get_torrent_settings_with(&repo, &store, app_data.path()).unwrap();
        assert!(!dto.enabled);
        assert!(!dto.has_stored_username);
        assert!(!dto.has_stored_password);
        assert_eq!(dto.engine, TorrentEngine::Builtin);
        assert_eq!(dto.builtin_download_dir, "");
        assert_eq!(
            PathBuf::from(&dto.builtin_default_download_dir),
            default_builtin_download_dir(app_data.path())
        );
        assert_eq!(dto.builtin_listen_port, 0);
        assert!(dto.builtin_dht);
        assert_eq!(dto.builtin_seed_policy, TorrentSeedPolicy::StopAfterImport);
    }

    #[test]
    fn settings_round_trip_persists_scalar_rows() {
        let repo = new_repository();
        let mut draft = input("localhost", 44822);
        draft.endpoint_base_path = "gui".to_string();
        let saved = save_torrent_settings(&repo, &draft).unwrap();
        assert_eq!(saved.endpoint_base_path, "/gui/");
        let reloaded = load_torrent_settings(&repo).unwrap();
        assert_eq!(reloaded, saved);
        assert!(reloaded.enabled);
        assert!(reloaded.consent_acknowledged);

        let rows = repo.get_settings().unwrap();
        let keys: Vec<&str> = rows.iter().map(|row| row.key.as_str()).collect();
        assert!(keys.contains(&TORRENT_ENABLED_SETTING_KEY));
        assert!(keys.contains(&TORRENT_ENDPOINT_HOST_SETTING_KEY));
        assert!(keys.contains(&TORRENT_ENDPOINT_PORT_SETTING_KEY));
        assert!(keys.contains(&TORRENT_ENDPOINT_BASE_PATH_SETTING_KEY));
        assert!(keys.contains(&TORRENT_ALLOW_LAN_SETTING_KEY));
        assert!(keys.contains(&TORRENT_CONSENT_ACKNOWLEDGED_SETTING_KEY));
        assert!(keys.contains(&TORRENT_ENGINE_SETTING_KEY));
        assert!(keys.contains(&TORRENT_BUILTIN_DOWNLOAD_DIR_SETTING_KEY));
        assert!(keys.contains(&TORRENT_BUILTIN_LISTEN_PORT_SETTING_KEY));
        assert!(keys.contains(&TORRENT_BUILTIN_DHT_SETTING_KEY));
        assert!(keys.contains(&TORRENT_BUILTIN_LSD_SETTING_KEY));
        assert!(keys.contains(&TORRENT_BUILTIN_UPNP_SETTING_KEY));
        assert!(keys.contains(&TORRENT_BUILTIN_SEED_POLICY_SETTING_KEY));
        assert!(keys.contains(&TORRENT_BUILTIN_DOWNLOAD_RATE_CAP_SETTING_KEY));
        assert!(keys.contains(&TORRENT_BUILTIN_UPLOAD_RATE_CAP_SETTING_KEY));
        for row in &rows {
            let parsed: serde_json::Value = serde_json::from_str(&row.value_json).unwrap();
            assert!(parsed.is_boolean() || parsed.is_string() || parsed.is_number());
        }

        let mut disabled = draft.clone();
        disabled.enabled = false;
        disabled.endpoint_port = 8081;
        save_torrent_settings(&repo, &disabled).unwrap();
        let reloaded = load_torrent_settings(&repo).unwrap();
        assert!(!reloaded.enabled);
        assert_eq!(reloaded.endpoint_port, 8081);
    }

    #[test]
    fn master_switch_requires_consent_acknowledgement() {
        let repo = new_repository();
        let mut draft = input("127.0.0.1", 8080);
        draft.consent_acknowledged = false;
        let result = save_torrent_settings(&repo, &draft);
        assert!(result.is_err());
        assert!(!load_torrent_settings(&repo).unwrap().enabled);

        draft.enabled = false;
        save_torrent_settings(&repo, &draft).unwrap();
        assert!(!load_torrent_settings(&repo).unwrap().enabled);
    }

    #[test]
    fn endpoint_guard_rejects_public_and_unopted_lan_hosts() {
        let repo = new_repository();
        for host in ["8.8.8.8", "example.com", "evil.example", "169.254.169.254"] {
            let result = save_torrent_settings(&repo, &input(host, 8080));
            assert!(result.is_err(), "public/metadata host {host} must be rejected");
        }
        let lan = save_torrent_settings(&repo, &input("192.168.1.40", 8080));
        assert!(lan.is_err(), "LAN host requires explicit opt-in");
        let mut lan_opt_in = input("192.168.1.40", 8080);
        lan_opt_in.allow_lan = true;
        save_torrent_settings(&repo, &lan_opt_in).unwrap();
        assert_eq!(load_torrent_settings(&repo).unwrap().endpoint_host, "192.168.1.40");
        assert!(load_torrent_settings(&repo).unwrap().allow_lan);

        let loopback = save_torrent_settings(&repo, &input("127.0.0.1", 8080));
        assert!(loopback.is_ok());
        assert!(save_torrent_settings(&repo, &input("localhost", 8080)).is_ok());
    }

    #[test]
    fn endpoint_fields_reject_injection_and_invalid_values() {
        let repo = new_repository();
        for host in ["", "127.0.0.1/evil", "user@127.0.0.1", "127.0.0.1?x=1", "127.0.0.1 #x"] {
            assert!(validate_endpoint_fields(host, 8080, "/gui/", false).is_err(), "host {host}");
        }
        assert!(validate_endpoint_fields("127.0.0.1", 0, "/gui/", false).is_err());
        assert!(validate_endpoint_fields("127.0.0.1", 8080, "/gui/?x=1", false).is_err());
        assert!(validate_endpoint_fields("127.0.0.1", 8080, "/../x", false).is_err());
        assert_eq!(
            validate_endpoint_fields("127.0.0.1", 8080, "", false).unwrap(),
            DEFAULT_UTORRENT_ENDPOINT
        );
        let mut bad = input("127.0.0.1", 8080);
        bad.endpoint_base_path = "/gui/".to_string();
        bad.endpoint_host = "127.0.0.1/evil".to_string();
        assert!(save_torrent_settings(&repo, &bad).is_err());
    }

    #[test]
    fn generic_settings_upsert_cannot_write_torrent_keys() {
        let mut repo = new_repository();
        let dto = AppSettingDto {
            key: TORRENT_ENABLED_SETTING_KEY.to_string(),
            value_json: "true".to_string(),
            updated_at: "2026-01-01T00:00:00Z".to_string(),
        };
        let result = repo.upsert_settings(vec![dto]);
        assert!(matches!(result, Err(crate::error::AppError::InvalidInput(_))));
        let rows = repo.get_settings().unwrap();
        assert!(!rows.iter().any(|row| row.key == TORRENT_ENABLED_SETTING_KEY));
    }

    #[test]
    fn credentials_stay_out_of_app_settings_and_dtos() {
        let repo = new_repository();
        let store = MemoryCredentialStore::default();
        let username = "reader-admin";
        let password = "super-secret-password-42";
        let status = save_torrent_credentials_with(
            &store,
            &TorrentCredentialsInput {
                username: username.to_string(),
                password: Some(password.to_string()),
            },
        )
        .unwrap();
        assert!(status.has_stored_username);
        assert!(status.has_stored_password);
        assert_eq!(store.get(UTORRENT_USERNAME_ACCOUNT).as_deref(), Some(username));
        assert_eq!(store.get(UTORRENT_PASSWORD_ACCOUNT).as_deref(), Some(password));

        let settings_rows = serde_json::to_string(&repo.get_settings().unwrap()).unwrap();
        assert!(!settings_rows.contains(username));
        assert!(!settings_rows.contains(password));
        assert!(!settings_rows.contains("password"));
        let app_data = test_app_data();
        let dto = get_torrent_settings_with(&repo, &store, app_data.path()).unwrap();
        let dto_json = serde_json::to_string(&dto).unwrap();
        assert!(!dto_json.contains(username));
        assert!(!dto_json.contains(password));
        assert!(dto.has_stored_username);
        assert!(dto.has_stored_password);

        let cleared = clear_torrent_credentials_with(&store).unwrap();
        assert!(!cleared.has_stored_username);
        assert!(!cleared.has_stored_password);
        assert_eq!(store.get(UTORRENT_USERNAME_ACCOUNT), None);
        assert_eq!(store.get(UTORRENT_PASSWORD_ACCOUNT), None);
    }

    #[test]
    fn credentials_validation_allows_blank_password_but_requires_username() {
        let store = MemoryCredentialStore::default();
        let blank_password = save_torrent_credentials_with(
            &store,
            &TorrentCredentialsInput {
                username: "guest".to_string(),
                password: Some(String::new()),
            },
        )
        .unwrap();
        assert!(blank_password.has_stored_username);
        assert!(blank_password.has_stored_password);
        assert_eq!(store.get(UTORRENT_PASSWORD_ACCOUNT).as_deref(), Some(""));

        let missing_username = save_torrent_credentials_with(
            &store,
            &TorrentCredentialsInput { username: "   ".to_string(), password: None },
        );
        assert!(missing_username.is_err());
        assert_eq!(store.get(UTORRENT_USERNAME_ACCOUNT).as_deref(), Some("guest"));

        let keep_password = save_torrent_credentials_with(
            &store,
            &TorrentCredentialsInput { username: "admin".to_string(), password: None },
        )
        .unwrap();
        assert!(keep_password.has_stored_password);
        assert_eq!(store.get(UTORRENT_PASSWORD_ACCOUNT).as_deref(), Some(""));
    }

    #[test]
    fn credential_store_path_uses_layout_secrets_dir() {
        let root = Path::new("C:/nexo-test-root");
        let path = credentials_path(root);
        assert!(path.ends_with("secrets/utorrent-credentials.bin"), "path was {path:?}");
    }

    #[test]
    fn torrent_errors_map_to_typed_statuses() {
        let cases: Vec<(TorrentError, TorrentConnectionStatus)> = vec![
            (
                TorrentError::EndpointNotAllowed("blocked".into()),
                TorrentConnectionStatus::EndpointRejected,
            ),
            (TorrentError::AuthFailed, TorrentConnectionStatus::AuthFailed),
            (TorrentError::Unreachable("down".into()), TorrentConnectionStatus::Unreachable),
            (
                TorrentError::ConnectionRefused("refused".into()),
                TorrentConnectionStatus::ConnectionRefused,
            ),
            (TorrentError::Timeout, TorrentConnectionStatus::Timeout),
            (TorrentError::WrongPort("html".into()), TorrentConnectionStatus::WrongPort),
            (TorrentError::TokenFailed("bad".into()), TorrentConnectionStatus::BadToken),
            (TorrentError::UnexpectedStatus(500), TorrentConnectionStatus::UnexpectedStatus),
            (TorrentError::ParseError("json".into()), TorrentConnectionStatus::ParseError),
            (TorrentError::ResponseTooLarge, TorrentConnectionStatus::ResponseTooLarge),
            (TorrentError::ApiError("error".into()), TorrentConnectionStatus::ApiError),
            (
                TorrentError::InvalidConfig("bad endpoint".into()),
                TorrentConnectionStatus::InvalidConfig,
            ),
            (TorrentError::InvalidInput("bad".into()), TorrentConnectionStatus::InvalidInput),
        ];
        for (error, expected) in cases {
            let result = result_from_torrent_error(error);
            assert_eq!(result.status, expected);
            assert!(result.detail.is_some());
        }
    }

    #[test]
    fn connection_status_serializes_camel_case() {
        let result = TorrentConnectionResultDto {
            status: TorrentConnectionStatus::EndpointRejected,
            detail: None,
        };
        let json = serde_json::to_string(&result).unwrap();
        assert_eq!(json, r#"{"status":"endpointRejected","detail":null}"#);
    }

    #[derive(Clone)]
    struct MockResponse {
        status: u16,
        headers: Vec<(String, String)>,
        body: String,
    }

    impl MockResponse {
        fn html(body: &str) -> Self {
            Self {
                status: 200,
                headers: vec![("Content-Type".to_string(), "text/html".to_string())],
                body: body.to_string(),
            }
        }

        fn json(body: &str) -> Self {
            Self {
                status: 200,
                headers: vec![("Content-Type".to_string(), "application/json".to_string())],
                body: body.to_string(),
            }
        }

        fn status(status: u16) -> Self {
            Self { status, headers: Vec::new(), body: String::new() }
        }

        fn header(mut self, name: &str, value: &str) -> Self {
            self.headers.push((name.to_string(), value.to_string()));
            self
        }
    }

    struct MockUTorrent {
        addr: SocketAddr,
        requests: Arc<Mutex<Vec<(String, String)>>>,
        shutdown: Arc<AtomicBool>,
        handle: Option<JoinHandle<()>>,
    }

    impl MockUTorrent {
        fn start(
            handler: impl Fn(&str, &str, usize) -> MockResponse + Send + Sync + 'static,
        ) -> Self {
            let listener = TcpListener::bind("127.0.0.1:0").unwrap();
            listener.set_nonblocking(true).unwrap();
            let addr = listener.local_addr().unwrap();
            let requests = Arc::new(Mutex::new(Vec::new()));
            let shutdown = Arc::new(AtomicBool::new(false));
            let recorded = Arc::clone(&requests);
            let stop = Arc::clone(&shutdown);
            let handler = Arc::new(handler);
            let handle = thread::spawn(move || {
                let mut index = 0usize;
                while !stop.load(Ordering::Relaxed) {
                    match listener.accept() {
                        Ok((mut stream, _)) => {
                            let _ = stream.set_nonblocking(false);
                            let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
                            if let Some((target, authorization)) = read_request(&stream) {
                                let request_index = index;
                                index += 1;
                                recorded
                                    .lock()
                                    .unwrap()
                                    .push((target.clone(), authorization.clone()));
                                let reply = handler(&target, &authorization, request_index);
                                write_response(&mut stream, &reply);
                            }
                        }
                        Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                            thread::sleep(Duration::from_millis(2));
                        }
                        Err(_) => break,
                    }
                }
            });
            Self { addr, requests, shutdown, handle: Some(handle) }
        }

        fn port(&self) -> u16 {
            self.addr.port()
        }

        fn targets(&self) -> Vec<String> {
            self.requests.lock().unwrap().iter().map(|(target, _)| target.clone()).collect()
        }

        fn authorizations(&self) -> Vec<String> {
            self.requests
                .lock()
                .unwrap()
                .iter()
                .map(|(_, authorization)| authorization.clone())
                .collect()
        }
    }

    impl Drop for MockUTorrent {
        fn drop(&mut self) {
            self.shutdown.store(true, Ordering::Relaxed);
            if let Some(handle) = self.handle.take() {
                let _ = handle.join();
            }
        }
    }

    fn read_request(stream: &TcpStream) -> Option<(String, String)> {
        let mut reader = BufReader::new(stream.try_clone().ok()?);
        let mut line = String::new();
        if reader.read_line(&mut line).ok()? == 0 {
            return None;
        }
        let target = line.split_whitespace().nth(1)?.to_string();
        let mut authorization = String::new();
        loop {
            let mut header = String::new();
            if reader.read_line(&mut header).ok()? == 0 {
                break;
            }
            let trimmed = header.trim_end_matches(['\r', '\n']);
            if trimmed.is_empty() {
                break;
            }
            if let Some((name, value)) = trimmed.split_once(':') {
                if name.trim().eq_ignore_ascii_case("authorization") {
                    authorization = value.trim().to_string();
                }
            }
        }
        Some((target, authorization))
    }

    fn write_response(stream: &mut TcpStream, reply: &MockResponse) {
        let reason = match reply.status {
            200 => "OK",
            401 => "Unauthorized",
            404 => "Not Found",
            _ => "Status",
        };
        let mut out = format!(
            "HTTP/1.1 {} {}\r\nContent-Length: {}\r\nConnection: close\r\n",
            reply.status,
            reason,
            reply.body.len()
        )
        .into_bytes();
        for (name, value) in &reply.headers {
            out.extend_from_slice(format!("{name}: {value}\r\n").as_bytes());
        }
        out.extend_from_slice(b"\r\n");
        out.extend_from_slice(reply.body.as_bytes());
        let _ = stream.write_all(&out);
        let _ = stream.flush();
    }

    #[test]
    fn test_connection_ok_against_loopback_mock_server() {
        let server = MockUTorrent::start(|target, authorization, index| {
            if index == 0 && target == "/gui/token.html" && authorization == BASIC_ADMIN_SECRET {
                return MockResponse::html("<div id='token'>tok-1</div>")
                    .header("Set-Cookie", "GUID=guid-1; path=/");
            }
            if index == 1
                && target.starts_with("/gui/?token=tok-1&list=1")
                && authorization == BASIC_ADMIN_SECRET
            {
                return MockResponse::json(r#"{"build":44170,"torrents":[]}"#);
            }
            MockResponse::status(401)
        });
        let repo = new_repository();
        save_torrent_settings(&repo, &input("127.0.0.1", server.port())).unwrap();
        let store = MemoryCredentialStore::default();
        stored_credentials(&store);

        let app_data = test_app_data();
        let result = run(test_torrent_connection_with(&repo, &store, app_data.path()));
        assert_eq!(result.status, TorrentConnectionStatus::Ok, "detail: {:?}", result.detail);
        assert!(result.detail.is_none());
        let targets = server.targets();
        assert_eq!(targets.len(), 2);
        assert_eq!(targets[0], "/gui/token.html");
        assert!(targets[1].starts_with("/gui/?token=tok-1&list=1"));
        assert_eq!(server.authorizations(), vec![BASIC_ADMIN_SECRET, BASIC_ADMIN_SECRET]);
    }

    #[test]
    fn test_connection_reports_auth_failure_without_retry() {
        let server = MockUTorrent::start(|_, _, _| MockResponse::status(401));
        let repo = new_repository();
        save_torrent_settings(&repo, &input("127.0.0.1", server.port())).unwrap();
        let store = MemoryCredentialStore::default();
        stored_credentials(&store);

        let app_data = test_app_data();
        let result = run(test_torrent_connection_with(&repo, &store, app_data.path()));
        assert_eq!(result.status, TorrentConnectionStatus::AuthFailed);
        assert_eq!(server.targets().len(), 1);
    }

    #[test]
    fn test_connection_reports_connection_refused() {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        drop(listener);
        let repo = new_repository();
        save_torrent_settings(&repo, &input("127.0.0.1", port)).unwrap();
        let store = MemoryCredentialStore::default();
        stored_credentials(&store);

        let app_data = test_app_data();
        let result = run(test_torrent_connection_with(&repo, &store, app_data.path()));
        assert_eq!(result.status, TorrentConnectionStatus::ConnectionRefused);
    }

    #[test]
    fn test_connection_enforces_endpoint_guard_on_stored_settings() {
        let repo = new_repository();
        // Simulate tampered persisted settings: the guard must refuse before I/O.
        repo.connection()
            .execute(
                "INSERT INTO app_settings (key, value_json, updated_at) VALUES (?1, ?2, ?3)
                 ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json",
                rusqlite::params![
                    TORRENT_ENDPOINT_HOST_SETTING_KEY,
                    "\"8.8.8.8\"",
                    chrono::Utc::now().to_rfc3339()
                ],
            )
            .unwrap();
        repo.connection()
            .execute(
                "INSERT INTO app_settings (key, value_json, updated_at) VALUES (?1, ?2, ?3)
                 ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json",
                rusqlite::params![
                    TORRENT_ENGINE_SETTING_KEY,
                    "\"utorrent\"",
                    chrono::Utc::now().to_rfc3339()
                ],
            )
            .unwrap();
        let store = MemoryCredentialStore::default();
        stored_credentials(&store);

        let app_data = test_app_data();
        let result = run(test_torrent_connection_with(&repo, &store, app_data.path()));
        assert_eq!(result.status, TorrentConnectionStatus::EndpointRejected);
        assert!(result.detail.is_some());
    }

    #[test]
    fn test_connection_reports_missing_credentials() {
        let repo = new_repository();
        save_torrent_settings(&repo, &input("127.0.0.1", 8080)).unwrap();
        let store = MemoryCredentialStore::default();
        let app_data = test_app_data();
        let result = run(test_torrent_connection_with(&repo, &store, app_data.path()));
        assert_eq!(result.status, TorrentConnectionStatus::MissingCredentials);
    }

    #[test]
    fn test_connection_maps_malformed_http_to_bad_token() {
        let server = MockUTorrent::start(|target, _, _| {
            if target == "/gui/token.html" {
                MockResponse::html("<html><div id='token'>tok-1</div></html>")
            } else {
                MockResponse::json("not json")
            }
        });
        let repo = new_repository();
        save_torrent_settings(&repo, &input("127.0.0.1", server.port())).unwrap();
        let store = MemoryCredentialStore::default();
        stored_credentials(&store);
        let app_data = test_app_data();
        let result = run(test_torrent_connection_with(&repo, &store, app_data.path()));
        assert_eq!(result.status, TorrentConnectionStatus::BadToken);
    }

    #[test]
    fn build_utorrent_client_rejects_missing_credentials() {
        let repo = new_repository();
        save_torrent_settings(&repo, &input("127.0.0.1", 8080)).unwrap();
        let store = MemoryCredentialStore::default();
        let result = build_utorrent_client(&repo, &store);
        assert!(matches!(result, Err(TorrentError::InvalidConfig(_))));
    }

    #[cfg(windows)]
    #[test]
    fn dpapi_backed_store_round_trips_without_leaking_secret_to_settings() {
        let dir = tempfile::tempdir().unwrap();
        let store = DpapiFileCredentialStore::new(credentials_path(dir.path()));
        let repo = new_repository();
        let status = save_torrent_credentials_with(
            &store,
            &TorrentCredentialsInput {
                username: "admin".to_string(),
                password: Some("dpapi-secret-123".to_string()),
            },
        )
        .unwrap();
        assert!(status.has_stored_username);
        assert!(status.has_stored_password);
        let raw = std::fs::read(credentials_path(dir.path())).unwrap();
        assert!(!raw.windows("dpapi-secret-123".len()).any(|part| part == b"dpapi-secret-123"));
        let rows = serde_json::to_string(&repo.get_settings().unwrap()).unwrap();
        assert!(!rows.contains("dpapi-secret-123"));
        let cleared = clear_torrent_credentials_with(&store).unwrap();
        assert!(!cleared.has_stored_username);
        assert!(!cleared.has_stored_password);
    }

    #[test]
    fn builtin_settings_round_trip_persists_scalar_rows() {
        let repo = new_repository();
        let app_data = test_app_data();
        let custom_root = tempfile::tempdir().unwrap();
        let custom_dir = custom_root.path().join("library-downloads");
        let mut draft = builtin_input(&custom_dir.to_string_lossy());
        draft.builtin_listen_port = 51413;
        draft.builtin_dht = false;
        draft.builtin_lsd = true;
        draft.builtin_upnp = true;
        draft.builtin_seed_policy = TorrentSeedPolicy::KeepSeeding;
        draft.builtin_download_rate_cap_bps = 250_000;
        draft.builtin_upload_rate_cap_bps = 50_000;

        let saved = save_torrent_settings(&repo, &draft).unwrap();
        assert_eq!(saved.engine, TorrentEngine::Builtin);
        assert_eq!(
            saved.builtin_download_dir.as_deref(),
            Some(draft.builtin_download_dir.as_str())
        );
        assert_eq!(saved.builtin_listen_port, 51413);
        assert!(!saved.builtin_dht);
        assert!(saved.builtin_lsd);
        assert!(saved.builtin_upnp);
        assert_eq!(saved.builtin_seed_policy, TorrentSeedPolicy::KeepSeeding);
        assert_eq!(saved.builtin_download_rate_cap_bps, 250_000);
        assert_eq!(saved.builtin_upload_rate_cap_bps, 50_000);

        let reloaded = load_torrent_settings(&repo).unwrap();
        assert_eq!(reloaded, saved);
        let store = MemoryCredentialStore::default();
        let dto = get_torrent_settings_with(&repo, &store, app_data.path()).unwrap();
        assert_eq!(dto.engine, TorrentEngine::Builtin);
        assert_eq!(dto.builtin_download_dir, draft.builtin_download_dir);
        assert_eq!(
            dto.builtin_default_download_dir,
            default_builtin_download_dir(app_data.path()).to_string_lossy().into_owned()
        );
        assert_eq!(dto.builtin_seed_policy, TorrentSeedPolicy::KeepSeeding);
        assert_eq!(dto.builtin_download_rate_cap_bps, 250_000);
        assert_eq!(dto.builtin_upload_rate_cap_bps, 50_000);

        let mut default_draft = draft.clone();
        default_draft.builtin_download_dir = "   ".to_string();
        let saved_default = save_torrent_settings(&repo, &default_draft).unwrap();
        assert_eq!(saved_default.builtin_download_dir, None);
        let reloaded = load_torrent_settings(&repo).unwrap();
        assert_eq!(
            effective_builtin_download_dir(&reloaded, app_data.path()),
            default_builtin_download_dir(app_data.path())
        );
    }

    #[test]
    fn builtin_settings_default_dir_collapses_and_legacy_payloads_stay_valid() {
        let repo = new_repository();
        let app_data = test_app_data();
        let default_dir = default_builtin_download_dir(app_data.path());
        let draft = builtin_input("");
        let saved =
            save_torrent_settings_with_default_dir(&repo, &draft, Some(&default_dir)).unwrap();
        assert_eq!(saved.builtin_download_dir, None);

        let mut explicit = draft.clone();
        explicit.builtin_download_dir = default_dir.to_string_lossy().into_owned();
        let saved =
            save_torrent_settings_with_default_dir(&repo, &explicit, Some(&default_dir)).unwrap();
        assert_eq!(saved.builtin_download_dir, None);

        let legacy: TorrentSettingsInput = serde_json::from_value(serde_json::json!({
            "enabled": false,
            "endpointHost": "127.0.0.1",
            "endpointPort": 8080,
            "endpointBasePath": "/gui/",
            "allowLan": false,
            "consentAcknowledged": false
        }))
        .unwrap();
        assert_eq!(legacy.engine, TorrentEngine::Builtin);
        assert_eq!(legacy.builtin_download_dir, "");
        assert_eq!(legacy.builtin_listen_port, 0);
        assert!(legacy.builtin_dht);
        assert!(!legacy.builtin_lsd);
        assert!(!legacy.builtin_upnp);
        assert_eq!(legacy.builtin_seed_policy, TorrentSeedPolicy::StopAfterImport);
        assert_eq!(legacy.builtin_download_rate_cap_bps, 0);
        assert_eq!(legacy.builtin_upload_rate_cap_bps, 0);

        assert_eq!(serde_json::to_string(&TorrentEngine::Builtin).unwrap(), "\"builtin\"");
        assert_eq!(serde_json::to_string(&TorrentEngine::UTorrent).unwrap(), "\"utorrent\"");
        assert_eq!(
            serde_json::to_string(&TorrentSeedPolicy::StopAfterImport).unwrap(),
            "\"stop-after-import\""
        );
        assert_eq!(
            serde_json::to_string(&TorrentSeedPolicy::KeepSeeding).unwrap(),
            "\"keep-seeding\""
        );
    }

    #[test]
    fn builtin_settings_validation_rejects_unsafe_and_unbounded_values() {
        let repo = new_repository();
        let base = tempfile::tempdir().unwrap();
        let valid_dir = base.path().join("downloads").to_string_lossy().into_owned();
        assert_eq!(
            validate_builtin_download_dir(&valid_dir).unwrap().as_deref(),
            Some(valid_dir.as_str())
        );
        assert_eq!(validate_builtin_download_dir("").unwrap(), None);
        assert_eq!(validate_builtin_download_dir("   ").unwrap(), None);

        let root = base.path().ancestors().last().unwrap().to_string_lossy().into_owned();
        let bad_dirs = vec![
            "relative/downloads".to_string(),
            "../escape".to_string(),
            format!("{valid_dir}/../escape"),
            format!("{valid_dir}\u{0007}"),
            r"\\?\C:\device\path".to_string(),
            root,
            "x".repeat(MAX_BUILTIN_DOWNLOAD_DIR_CHARS + 1),
        ];
        for bad in bad_dirs {
            assert!(
                matches!(validate_builtin_download_dir(&bad), Err(TorrentError::InvalidConfig(_))),
                "expected InvalidConfig for {bad:?}"
            );
        }

        assert!(validate_builtin_rate_cap(0).is_ok());
        assert!(validate_builtin_rate_cap(MAX_BUILTIN_RATE_CAP_BPS).is_ok());
        assert!(validate_builtin_rate_cap(MAX_BUILTIN_RATE_CAP_BPS + 1).is_err());

        for (draft, label) in [
            (builtin_input("relative/downloads"), "relative dir"),
            (builtin_input("../escape"), "parent dir"),
            (builtin_input(&format!("{valid_dir}/../escape")), "nested parent"),
            (builtin_input(&format!("{valid_dir}\u{0001}")), "control char"),
            (builtin_input(r"\\?\C:\device\path"), "device path"),
        ] {
            assert!(save_torrent_settings(&repo, &draft).is_err(), "{label}");
        }
        let mut too_fast = builtin_input(&valid_dir);
        too_fast.builtin_download_rate_cap_bps = MAX_BUILTIN_RATE_CAP_BPS + 1;
        assert!(save_torrent_settings(&repo, &too_fast).is_err());
        too_fast.builtin_download_rate_cap_bps = 0;
        too_fast.builtin_upload_rate_cap_bps = MAX_BUILTIN_RATE_CAP_BPS + 1;
        assert!(save_torrent_settings(&repo, &too_fast).is_err());
        // Validation failures never persist partial state.
        assert_eq!(load_torrent_settings(&repo).unwrap(), TorrentSettingsRecord::default());

        // The uTorrent endpoint guard still applies to stored fields regardless of engine.
        let mut bad_endpoint = builtin_input(&valid_dir);
        bad_endpoint.endpoint_host = "8.8.8.8".to_string();
        assert!(save_torrent_settings(&repo, &bad_endpoint).is_err());

        // Persisted garbage engine values fall back to the default engine.
        repo.connection()
            .execute(
                "INSERT INTO app_settings (key, value_json, updated_at) VALUES (?1, ?2, ?3)
                 ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json",
                rusqlite::params![
                    TORRENT_ENGINE_SETTING_KEY,
                    "\"bogus\"",
                    chrono::Utc::now().to_rfc3339()
                ],
            )
            .unwrap();
        assert_eq!(load_torrent_settings(&repo).unwrap().engine, TorrentEngine::Builtin);
    }

    #[test]
    fn test_connection_builtin_starts_engine_and_creates_default_download_dir() {
        let repo = new_repository();
        let app_data = test_app_data();
        let draft = builtin_input("");
        save_torrent_settings(&repo, &draft).unwrap();
        let store = MemoryCredentialStore::default();

        let result = run(test_torrent_connection_with(&repo, &store, app_data.path()));
        assert_eq!(result.status, TorrentConnectionStatus::Ok, "detail: {:?}", result.detail);
        assert!(result.detail.is_none());
        assert!(default_builtin_download_dir(app_data.path()).is_dir());
        // Builtin never asks for uTorrent credentials.
        assert_eq!(store.get(UTORRENT_USERNAME_ACCOUNT), None);
    }

    #[test]
    fn test_connection_builtin_uses_custom_download_dir() {
        let repo = new_repository();
        let app_data = test_app_data();
        let custom_root = tempfile::tempdir().unwrap();
        let custom_dir = custom_root.path().join("custom-torrents");
        let draft = builtin_input(&custom_dir.to_string_lossy());
        save_torrent_settings(&repo, &draft).unwrap();
        let store = MemoryCredentialStore::default();

        let result = run(test_torrent_connection_with(&repo, &store, app_data.path()));
        assert_eq!(result.status, TorrentConnectionStatus::Ok, "detail: {:?}", result.detail);
        assert!(custom_dir.is_dir());
        assert!(!default_builtin_download_dir(app_data.path()).exists());
    }

    #[test]
    fn test_connection_builtin_reports_invalid_config_when_download_folder_is_a_file() {
        let repo = new_repository();
        let app_data = test_app_data();
        let blocker = tempfile::NamedTempFile::new().unwrap();
        let draft = builtin_input(&blocker.path().to_string_lossy());
        save_torrent_settings(&repo, &draft).unwrap();
        let store = MemoryCredentialStore::default();

        let result = run(test_torrent_connection_with(&repo, &store, app_data.path()));
        assert_eq!(result.status, TorrentConnectionStatus::InvalidConfig);
        let detail = result.detail.unwrap_or_default();
        assert!(detail.contains("download folder"), "detail was {detail}");
    }

    #[test]
    fn test_connection_builtin_reuses_running_engine_without_port_collision() {
        let app_data = test_app_data();
        let manager = EmbeddedEngineManager::new();
        // Pick an ephemeral free port and bind the running engine to it explicitly.
        let free_port = {
            let listener = TcpListener::bind("127.0.0.1:0").unwrap();
            listener.local_addr().unwrap().port()
        };
        let settings = TorrentSettingsRecord {
            engine: TorrentEngine::Builtin,
            enabled: true,
            consent_acknowledged: true,
            builtin_listen_port: free_port,
            builtin_bind_ip: Some("127.0.0.1".to_string()),
            builtin_dht: false,
            ..TorrentSettingsRecord::default()
        };
        run(async {
            let _running = manager.acquire(&settings, app_data.path()).await.expect("start engine");
            let result =
                test_builtin_connection_with_manager(Some(&manager), &settings, app_data.path())
                    .await;
            assert_eq!(result.status, TorrentConnectionStatus::Ok, "detail: {:?}", result.detail);
            assert!(manager.is_running().await, "connection test must not stop the live engine");
            manager.shutdown().await;
        });
    }

    #[test]
    fn saves_and_validates_scheme_seed_limits_proxy_and_bind_ip() {
        let repo = new_repository();
        let mut draft = builtin_input("");
        draft.scheme = Some("https".to_string());
        draft.builtin_seed_policy = TorrentSeedPolicy::RemoveAndDeleteAfterImport;
        draft.seed_ratio_limit = Some(1.5);
        draft.seed_time_limit_minutes = Some(90);
        draft.builtin_socks_proxy_url = Some("socks5h://127.0.0.1:1080".to_string());
        draft.builtin_bind_ip = Some("127.0.0.1".to_string());

        let saved = save_torrent_settings(&repo, &draft).unwrap();
        assert_eq!(saved.endpoint_scheme, "https");
        assert_eq!(saved.builtin_seed_policy, TorrentSeedPolicy::RemoveAndDeleteAfterImport);
        assert_eq!(saved.seed_ratio_limit, Some(1.5));
        assert_eq!(saved.seed_time_limit_minutes, Some(90));
        assert_eq!(saved.builtin_socks_proxy_url.as_deref(), Some("socks5h://127.0.0.1:1080"));
        assert_eq!(saved.builtin_bind_ip.as_deref(), Some("127.0.0.1"));

        let loaded = load_torrent_settings(&repo).unwrap();
        assert_eq!(loaded, saved);

        // Invalid scheme, proxy, bind IP, and seed limits are rejected.
        let mut bad_scheme = draft.clone();
        bad_scheme.scheme = Some("ftp".to_string());
        assert!(save_torrent_settings(&repo, &bad_scheme).is_err());

        let mut bad_proxy = draft.clone();
        bad_proxy.builtin_socks_proxy_url = Some("http://127.0.0.1:8080".to_string());
        assert!(save_torrent_settings(&repo, &bad_proxy).is_err());

        let mut bad_bind = draft.clone();
        bad_bind.builtin_bind_ip = Some("not-an-ip".to_string());
        assert!(save_torrent_settings(&repo, &bad_bind).is_err());

        let mut bad_ratio = draft.clone();
        bad_ratio.seed_ratio_limit = Some(-1.0);
        assert!(save_torrent_settings(&repo, &bad_ratio).is_err());
    }

    #[test]
    fn compute_dir_size_sums_nested_files_and_handles_missing_dir() {
        let temp = tempfile::tempdir().unwrap();
        assert_eq!(compute_dir_size(&temp.path().join("nonexistent")), 0);
        let nested = temp.path().join("a").join("b");
        std::fs::create_dir_all(&nested).unwrap();
        std::fs::write(temp.path().join("one.bin"), vec![0u8; 100]).unwrap();
        std::fs::write(nested.join("two.bin"), vec![0u8; 250]).unwrap();
        assert_eq!(compute_dir_size(temp.path()), 350);
    }
}
