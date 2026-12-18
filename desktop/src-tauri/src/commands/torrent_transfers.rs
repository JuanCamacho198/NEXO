//! Torrent transfer registry, NEXO-initiated add/progress/cancel flow (T11).
//!
//! Security model:
//! - Every command gates server-side on persisted `torrent.enabled` +
//!   `torrent.consentAcknowledged` + `has_addon_torrent_consent(addonId)`.
//!   Renderer flags are never trusted.
//! - Inputs are re-validated: info hash must be 40 hex chars, sources are
//!   bounded http(s) trackers, and the magnet is rebuilt from the validated
//!   hash + trackers only. A raw addon magnet string is never accepted.
//! - The registry only ever contains hashes NEXO started. Reconcile, pause,
//!   resume, cancel and withdrawal all filter through registry rows; a
//!   user-added torrent is never adopted, paused or removed.
//! - Polling runs only while a registry transfer is active (queued,
//!   downloading, checking or seeding), stops when idle, and uses the
//!   bounded 4–6 s client adapter timeouts.
//!
//! T12 seam: [`finished_transfers_for_import`] exposes finished registry
//! transfers with their validated option snapshot (book id, title, file
//! selection, format hint) so the existing local-file import pipeline can be
//! extended without re-reading torrent client state here.
//! T13 seam: every command returns [`TorrentTransferError`] with a stable
//! `code`; [`TorrentError`] maps onto stable client error codes that a later
//! health surface can refine.
use crate::commands::addon_consent::has_addon_torrent_consent;
use crate::commands::addon_health::{
    clear_addon_health, publish_addon_health, record_addon_health_failure,
};
use crate::commands::torrent_engine::{client_for_app_state, resolve_torrent_client};
use crate::commands::torrent_import::{
    attempt_transfer_imports, is_readable_book_filename, load_torrent_download_dir,
    row_is_complete_for_import, select_torrent_file, TorrentImportStatus,
};
use crate::commands::torrent_settings::{
    credential_store_for, load_torrent_settings, TorrentSeedPolicy, TorrentSettingsRecord,
};
use crate::error::AppResult;
use crate::state::AppState;
use crate::torrent::{
    FilePriority, Torrent, TorrentClient, TorrentError, TorrentFile, TorrentStatus,
};
use chrono::Utc;
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager, State};
use url::Url;
pub const TORRENT_TRANSFER_EVENT: &str = "torrent-transfer://update";
pub const TORRENT_POLL_INTERVAL: Duration = Duration::from_secs(4);
const TORRENT_POLL_SLEEP_STEP: Duration = Duration::from_millis(250);
pub const MAX_TRACKER_SOURCES: usize = 32;
pub const MAX_TRACKER_CHARS: usize = 2048;
pub const MAX_TEXT_CHARS: usize = 2048;
pub const MAX_FILE_MUST_INCLUDE_CHARS: usize = 256;
pub const MAX_FORMAT_HINT_CHARS: usize = 64;
pub const MAX_TORRENT_FILE_IDX: i64 = 10_000;
pub const MAX_MAGNET_BYTES: usize = 8192;
pub const MAX_REGISTRY_TRANSFERS: usize = 200;
pub const ERROR_CODE_NOT_IN_CLIENT: &str = "TORRENT_TRANSFER_NOT_IN_CLIENT";
pub const ERROR_CODE_CLIENT_ERROR: &str = "TORRENT_TRANSFER_CLIENT_ERROR";
pub const ERROR_CODE_DISK_FULL: &str = "TORRENT_CLIENT_DISK_FULL";
pub const WARNING_CODE_STALLED: &str = "TORRENT_TRANSFER_STALLED";
/// No-progress window after which an active download is flagged as stalled.
pub const TORRENT_STALL_WINDOW_SECONDS: i64 = 120;
/// Slow backoff poll interval when only stalled transfers remain active.
pub const TORRENT_STALLED_POLL_INTERVAL: Duration = Duration::from_secs(60);
/// Upper bound for the capped exponential poll backoff.
pub const TORRENT_POLL_BACKOFF_CAP: Duration = Duration::from_secs(60);
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TorrentTransferStatus {
    ResolvingMetadata,
    Queued,
    Downloading,
    Seeding,
    Error,
    Paused,
    Checking,
    Done,
}
impl TorrentTransferStatus {
    pub fn as_db_str(self) -> &'static str {
        match self {
            TorrentTransferStatus::ResolvingMetadata => "resolving_metadata",
            TorrentTransferStatus::Queued => "queued",
            TorrentTransferStatus::Downloading => "downloading",
            TorrentTransferStatus::Seeding => "seeding",
            TorrentTransferStatus::Error => "error",
            TorrentTransferStatus::Paused => "paused",
            TorrentTransferStatus::Checking => "checking",
            TorrentTransferStatus::Done => "done",
        }
    }
    pub fn from_db_str(value: &str) -> Option<Self> {
        match value {
            "resolving_metadata" => Some(TorrentTransferStatus::ResolvingMetadata),
            "queued" => Some(TorrentTransferStatus::Queued),
            "downloading" => Some(TorrentTransferStatus::Downloading),
            "seeding" => Some(TorrentTransferStatus::Seeding),
            "error" => Some(TorrentTransferStatus::Error),
            "paused" => Some(TorrentTransferStatus::Paused),
            "checking" => Some(TorrentTransferStatus::Checking),
            "done" => Some(TorrentTransferStatus::Done),
            _ => None,
        }
    }
    pub fn is_terminal(self) -> bool {
        matches!(self, TorrentTransferStatus::Done | TorrentTransferStatus::Error)
    }
    /// Polling only runs while a transfer is actively moving; paused and
    /// terminal transfers do not keep the poller alive.
    pub fn is_poll_active(self) -> bool {
        matches!(
            self,
            TorrentTransferStatus::Queued
                | TorrentTransferStatus::Downloading
                | TorrentTransferStatus::Checking
                | TorrentTransferStatus::Seeding
        )
    }
    pub fn from_client_status(status: TorrentStatus) -> Self {
        match status {
            TorrentStatus::Queued => TorrentTransferStatus::Queued,
            TorrentStatus::Downloading => TorrentTransferStatus::Downloading,
            TorrentStatus::Seeding => TorrentTransferStatus::Seeding,
            TorrentStatus::Error => TorrentTransferStatus::Error,
            TorrentStatus::Paused => TorrentTransferStatus::Paused,
            TorrentStatus::Done => TorrentTransferStatus::Done,
            TorrentStatus::Checking => TorrentTransferStatus::Checking,
        }
    }
}
/// Stable typed error returned by every torrent transfer command.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentTransferError {
    pub code: String,
    pub message: String,
    pub recoverable: bool,
}
impl TorrentTransferError {
    pub(crate) fn new(code: &str, message: impl Into<String>, recoverable: bool) -> Self {
        Self { code: code.to_string(), message: message.into(), recoverable }
    }
    fn invalid_input(message: impl Into<String>) -> Self {
        Self::new("TORRENT_INVALID_INPUT", message, false)
    }
    fn not_found(hash: &str) -> Self {
        Self::new(
            "TORRENT_TRANSFER_NOT_FOUND",
            format!("transfer {hash} is not managed by NEXO"),
            false,
        )
    }
    pub(crate) fn store_error(message: impl Into<String>) -> Self {
        Self::new("TORRENT_STORE_ERROR", message, true)
    }
    fn store_not_ready() -> Self {
        Self::new("TORRENT_STORE_NOT_READY", "torrent store is not ready", true)
    }
    fn disabled() -> Self {
        Self::new("TORRENT_DISABLED", "torrent support is disabled", false)
    }
    fn consent_ack_required() -> Self {
        Self::new(
            "TORRENT_CONSENT_ACKNOWLEDGEMENT_REQUIRED",
            "torrent support requires the legal responsibility acknowledgement",
            false,
        )
    }
    fn addon_consent_required() -> Self {
        Self::new(
            "TORRENT_ADDON_CONSENT_REQUIRED",
            "this addon does not have torrent consent",
            false,
        )
    }
    fn registry_full() -> Self {
        Self::new(
            "TORRENT_REGISTRY_FULL",
            "the torrent transfer registry is full of active transfers",
            true,
        )
    }
}
impl std::fmt::Display for TorrentTransferError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.message)
    }
}
impl std::error::Error for TorrentTransferError {}
/// Stable error-code mapping for the typed `TorrentError` port (T13 extends
/// the user-facing diagnostics/health on top of these codes).
pub fn torrent_client_error_code(error: &TorrentError) -> (&'static str, bool) {
    match error {
        TorrentError::ConnectionRefused(_) => ("TORRENT_CLIENT_CONNECTION_REFUSED", true),
        TorrentError::Unreachable(_) => ("TORRENT_CLIENT_UNREACHABLE", true),
        TorrentError::WrongPort(_) => ("TORRENT_CLIENT_WRONG_PORT", true),
        TorrentError::AuthFailed => ("TORRENT_CLIENT_AUTH_FAILED", true),
        TorrentError::TokenFailed(_) => ("TORRENT_CLIENT_TOKEN_FAILED", true),
        TorrentError::UnexpectedStatus(_) => ("TORRENT_CLIENT_UNEXPECTED_STATUS", true),
        TorrentError::ParseError(_) => ("TORRENT_CLIENT_PARSE_ERROR", true),
        TorrentError::Timeout => ("TORRENT_CLIENT_TIMEOUT", true),
        TorrentError::MetadataTimeout => ("TORRENT_NO_PEERS", true),
        TorrentError::ResponseTooLarge => ("TORRENT_CLIENT_RESPONSE_TOO_LARGE", true),
        TorrentError::ApiError(message) => {
            // Engine-level failures (add, start, stats) surface as API errors;
            // the same disk-full text heuristic used for torrent status
            // messages promotes them to the stable disk-full code.
            if crate::torrent::status_message_indicates_disk_full(message) {
                (ERROR_CODE_DISK_FULL, true)
            } else {
                ("TORRENT_CLIENT_API_ERROR", true)
            }
        }
        TorrentError::InvalidConfig(_) => ("TORRENT_CLIENT_INVALID_CONFIG", false),
        TorrentError::InvalidInput(_) => ("TORRENT_INVALID_INPUT", false),
        TorrentError::EndpointNotAllowed(_) => ("TORRENT_CLIENT_ENDPOINT_NOT_ALLOWED", false),
    }
}
impl From<TorrentError> for TorrentTransferError {
    fn from(error: TorrentError) -> Self {
        let (code, recoverable) = torrent_client_error_code(&error);
        Self::new(code, error.to_string(), recoverable)
    }
}
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct StartTorrentTransferInput {
    pub addon_id: String,
    #[serde(default)]
    pub book_id: Option<String>,
    pub info_hash: String,
    #[serde(default)]
    pub name: Option<String>,
    #[serde(default)]
    pub title: Option<String>,
    #[serde(default)]
    pub format_hint: Option<String>,
    #[serde(default)]
    pub file_idx: Option<i64>,
    #[serde(default)]
    pub file_must_include: Option<String>,
    #[serde(default)]
    pub sources: Vec<String>,
}
/// Live transfer snapshot (camelCase IPC DTO).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentTransferDto {
    pub info_hash: String,
    pub addon_id: String,
    pub book_id: Option<String>,
    pub name: Option<String>,
    pub title: Option<String>,
    pub format_hint: Option<String>,
    pub file_idx: Option<u32>,
    pub file_must_include: Option<String>,
    pub sources: Vec<String>,
    pub status: TorrentTransferStatus,
    pub progress_percent: f64,
    pub downloaded_bytes: u64,
    pub total_bytes: u64,
    pub download_speed_bps: u64,
    pub upload_speed_bps: u64,
    pub eta_seconds: u64,
    #[serde(default)]
    pub peers_connected: Option<u32>,
    #[serde(default)]
    pub peers_seen: Option<u32>,
    pub error_code: Option<String>,
    #[serde(default)]
    pub error_message: Option<String>,
    /// Derived warning for a transfer that is still alive but not moving.
    pub warning_code: Option<String>,
    pub import_status: TorrentImportStatus,
    pub import_error_code: Option<String>,
    pub import_book_id: Option<String>,
    pub import_file_name: Option<String>,
    pub import_attempted_at: Option<i64>,
    pub imported_at: Option<i64>,
    pub added_at: i64,
    pub updated_at: i64,
}

/// One file inside a managed torrent (camelCase IPC DTO).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentFileDto {
    pub index: usize,
    pub name: String,
    pub size_bytes: u64,
    pub downloaded_bytes: u64,
    pub selected: bool,
    pub is_readable_book: bool,
}
/// Validated, sanitized start request. Only built through
/// [`validate_start_request`]; its fields feed the rebuilt magnet and the
/// persisted option snapshot.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ValidatedStartRequest {
    pub addon_id: String,
    pub book_id: Option<String>,
    pub info_hash: String,
    pub name: Option<String>,
    pub title: Option<String>,
    pub format_hint: Option<String>,
    pub file_idx: Option<u32>,
    pub file_must_include: Option<String>,
    pub sources: Vec<String>,
}
#[derive(Debug, Clone, PartialEq)]
pub struct TorrentTransferRow {
    pub info_hash: String,
    pub addon_id: String,
    pub book_id: Option<String>,
    pub name: Option<String>,
    pub title: Option<String>,
    pub format_hint: Option<String>,
    pub file_idx: Option<u32>,
    pub file_must_include: Option<String>,
    pub sources: Vec<String>,
    pub added_at: i64,
    pub last_status: TorrentTransferStatus,
    pub error_code: Option<String>,
    pub error_message: Option<String>,
    pub progress_percent: f64,
    pub downloaded_bytes: u64,
    pub total_bytes: u64,
    pub download_speed_bps: u64,
    pub upload_speed_bps: u64,
    pub eta_seconds: u64,
    pub peers_connected: Option<u32>,
    pub peers_seen: Option<u32>,
    pub seeding_started_at: Option<i64>,
    pub updated_at: i64,
    pub last_progress_at: Option<i64>,
    pub stalled: bool,
    pub import_status: TorrentImportStatus,
    pub import_error_code: Option<String>,
    pub import_book_id: Option<String>,
    pub import_file_name: Option<String>,
    pub import_attempted_at: Option<i64>,
    pub imported_at: Option<i64>,
}
fn utf16_len(value: &str) -> usize {
    value.encode_utf16().count()
}
fn normalize_addon_id(raw: &str) -> Result<String, TorrentTransferError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.len() > 256 {
        return Err(TorrentTransferError::invalid_input("addonId is empty or too long"));
    }
    if trimmed.bytes().any(|byte| byte.is_ascii_control() || byte.is_ascii_whitespace()) {
        return Err(TorrentTransferError::invalid_input(
            "addonId contains whitespace or control characters",
        ));
    }
    Ok(trimmed.to_string())
}
pub fn normalize_info_hash(raw: &str) -> Result<String, TorrentTransferError> {
    let trimmed = raw.trim();
    if trimmed.len() == 40 && trimmed.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        return Ok(trimmed.to_ascii_lowercase());
    }
    Err(TorrentTransferError::invalid_input("infoHash must be exactly 40 hexadecimal characters"))
}
fn normalize_optional_text(
    raw: Option<String>,
    max_chars: usize,
    field: &str,
) -> Result<Option<String>, TorrentTransferError> {
    let Some(raw) = raw else {
        return Ok(None);
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Ok(None);
    }
    if utf16_len(trimmed) > max_chars {
        return Err(TorrentTransferError::invalid_input(format!("{field} is too long")));
    }
    if trimmed.chars().any(|character| character.is_control()) {
        return Err(TorrentTransferError::invalid_input(format!(
            "{field} contains control characters"
        )));
    }
    Ok(Some(trimmed.to_string()))
}
fn normalize_format_hint(raw: Option<String>) -> Result<Option<String>, TorrentTransferError> {
    let Some(raw) = raw else {
        return Ok(None);
    };
    let normalized = raw.trim().to_ascii_lowercase();
    if normalized.is_empty() {
        return Ok(None);
    }
    if utf16_len(&normalized) > MAX_FORMAT_HINT_CHARS
        || !normalized.bytes().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(byte, b'.' | b'_' | b'|' | b'+' | b'-')
        })
    {
        return Err(TorrentTransferError::invalid_input("formatHint is invalid"));
    }
    Ok(Some(normalized))
}
fn contains_space_or_control(value: &str) -> bool {
    value.bytes().any(|byte| byte.is_ascii_control() || byte == b' ')
}
/// Strictly validate one addon-provided source tracker: validated http(s) or
/// `udp://host:port` announce URLs only (aligned with `is_valid_magnet_tracker`).
pub fn validate_tracker_source(raw: &str) -> Result<String, TorrentTransferError> {
    if raw.is_empty() || raw.len() > MAX_TRACKER_CHARS || contains_space_or_control(raw) {
        return Err(TorrentTransferError::invalid_input(
            "tracker source is empty, too long or contains whitespace",
        ));
    }
    let parsed =
        Url::parse(raw).map_err(|_| TorrentTransferError::invalid_input("tracker is not a URL"))?;
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return Err(TorrentTransferError::invalid_input(
            "tracker source must not embed credentials",
        ));
    }
    if parsed.fragment().is_some() {
        return Err(TorrentTransferError::invalid_input("tracker source must not have a fragment"));
    }
    match parsed.scheme() {
        "http" | "https" if parsed.host_str().is_some() => Ok(raw.to_string()),
        "udp" if parsed.host_str().is_some() && parsed.port().is_some() => Ok(raw.to_string()),
        "udp" => Err(TorrentTransferError::invalid_input(
            "udp tracker source must include a host and port",
        )),
        _ => {
            Err(TorrentTransferError::invalid_input("tracker source must be an http(s) or udp URL"))
        }
    }
}
/// Trackers accepted inside a rebuilt magnet: validated http(s) or udp
/// announce URLs only. Anything else (magnet:, file:, javascript:, ...) is
/// rejected so an addon string can never smuggle another URI scheme.
pub fn is_valid_magnet_tracker(raw: &str) -> bool {
    if raw.is_empty() || raw.len() > MAX_TRACKER_CHARS || contains_space_or_control(raw) {
        return false;
    }
    let Ok(parsed) = Url::parse(raw) else {
        return false;
    };
    if !parsed.username().is_empty() || parsed.password().is_some() || parsed.fragment().is_some() {
        return false;
    }
    match parsed.scheme() {
        "http" | "https" => parsed.host_str().is_some(),
        "udp" => parsed.host_str().is_some() && parsed.port().is_some(),
        _ => false,
    }
}
/// Rebuild a magnet URI from a validated lowercase-hex info hash and
/// validated trackers only. No addon strings are copied verbatim into the
/// query except validated tracker URLs (percent-encoded).
pub fn build_magnet(info_hash: &str, trackers: &[String]) -> Result<String, TorrentTransferError> {
    let hash = normalize_info_hash(info_hash)?;
    if trackers.len() > MAX_TRACKER_SOURCES {
        return Err(TorrentTransferError::invalid_input("too many tracker sources"));
    }
    let mut magnet = format!("magnet:?xt=urn:btih:{hash}");
    let mut seen = HashSet::new();
    for tracker in trackers {
        if !seen.insert(tracker.as_str()) {
            continue;
        }
        if !is_valid_magnet_tracker(tracker) {
            return Err(TorrentTransferError::invalid_input(
                "tracker source must be a validated http(s) or udp URL",
            ));
        }
        let encoded: String = url::form_urlencoded::byte_serialize(tracker.as_bytes()).collect();
        magnet.push_str("&tr=");
        magnet.push_str(&encoded);
    }
    if magnet.len() > MAX_MAGNET_BYTES {
        return Err(TorrentTransferError::invalid_input("rebuilt magnet is too long"));
    }
    Ok(magnet)
}
pub fn validate_start_request(
    input: StartTorrentTransferInput,
) -> Result<ValidatedStartRequest, TorrentTransferError> {
    let addon_id = normalize_addon_id(&input.addon_id)?;
    let info_hash = normalize_info_hash(&input.info_hash)?;
    let book_id = normalize_optional_text(input.book_id, 256, "bookId")?;
    let name = normalize_optional_text(input.name, MAX_TEXT_CHARS, "name")?;
    let title = normalize_optional_text(input.title, MAX_TEXT_CHARS, "title")?;
    let format_hint = normalize_format_hint(input.format_hint)?;
    let file_idx = match input.file_idx {
        None => None,
        Some(value) if (0..=MAX_TORRENT_FILE_IDX).contains(&value) => Some(value as u32),
        Some(_) => {
            return Err(TorrentTransferError::invalid_input("fileIdx must be between 0 and 10000"));
        }
    };
    let file_must_include = normalize_optional_text(
        input.file_must_include,
        MAX_FILE_MUST_INCLUDE_CHARS,
        "fileMustInclude",
    )?;
    if input.sources.len() > MAX_TRACKER_SOURCES {
        return Err(TorrentTransferError::invalid_input("too many tracker sources"));
    }
    let mut sources = Vec::with_capacity(input.sources.len());
    let mut seen = HashSet::new();
    for source in input.sources {
        let validated = validate_tracker_source(&source)?;
        if seen.insert(validated.clone()) {
            sources.push(validated);
        }
    }
    let request = ValidatedStartRequest {
        addon_id,
        book_id,
        info_hash,
        name,
        title,
        format_hint,
        file_idx,
        file_must_include,
        sources,
    };
    // Validate the rebuilt magnet length/trackers up front so a bad request is
    // rejected before any client I/O.
    build_magnet(&request.info_hash, &request.sources)?;
    Ok(request)
}
/// Server-side gate for starting a torrent transfer. Never trusts renderer
/// state: persisted master switch, consent acknowledgement and per-addon
/// torrent consent are checked here.
pub fn check_torrent_start_gates(
    repo: &crate::repository::LibraryRepository,
    addon_id: &str,
) -> Result<(), TorrentTransferError> {
    let settings = load_torrent_settings(repo)
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    if !settings.enabled {
        return Err(TorrentTransferError::disabled());
    }
    if !settings.consent_acknowledged {
        return Err(TorrentTransferError::consent_ack_required());
    }
    let granted = has_addon_torrent_consent(repo.connection(), addon_id).map_err(|error| {
        TorrentTransferError::store_error(format!("consent check failed: {error}"))
    })?;
    if !granted {
        return Err(TorrentTransferError::addon_consent_required());
    }
    Ok(())
}
#[derive(Debug, Clone)]
pub enum PreparedStart {
    Existing(Box<TorrentTransferDto>),
    New(ValidatedStartRequest),
}
/// Gate + validate + idempotency precheck run inside one repository lock.
pub fn prepare_start(
    repo: &crate::repository::LibraryRepository,
    input: StartTorrentTransferInput,
) -> Result<PreparedStart, TorrentTransferError> {
    if !repo.has_desktop_parity_schema().unwrap_or(false) {
        return Err(TorrentTransferError::store_not_ready());
    }
    let addon_id = normalize_addon_id(&input.addon_id)?;
    check_torrent_start_gates(repo, &addon_id)?;
    let request = validate_start_request(input)?;
    if let Some(existing) = load_transfer_row(repo.connection(), &request.info_hash)
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
    {
        return Ok(PreparedStart::Existing(Box::new(row_to_dto(existing))));
    }
    Ok(PreparedStart::New(request))
}
pub fn compute_wanted_indices(
    files: &[TorrentFile],
    file_idx: Option<u32>,
    file_must_include: Option<&str>,
) -> Result<Vec<usize>, TorrentTransferError> {
    if let Some(index) = file_idx {
        let index = index as usize;
        if index >= files.len() {
            return Err(TorrentTransferError::invalid_input(format!(
                "fileIdx {index} is out of range for {} files",
                files.len()
            )));
        }
        return Ok(vec![index]);
    }
    if let Some(needle) = file_must_include {
        let needle = needle.to_lowercase();
        let wanted: Vec<usize> = files
            .iter()
            .enumerate()
            .filter(|(_, file)| file.name.to_lowercase().contains(&needle))
            .map(|(index, _)| index)
            .collect();
        if wanted.is_empty() {
            return Err(TorrentTransferError::invalid_input(
                "fileMustInclude did not match any file in the torrent",
            ));
        }
        return Ok(wanted);
    }
    Ok(Vec::new())
}
/// Network-only start step: add the rebuilt magnet paused, pick the one book
/// file as soon as the file list is known, and only then let it download. A
/// torrent with no EPUB, PDF or CBZ fails here, before any data arrives, and is
/// removed with whatever it created. If the hints fail to match, the
/// just-added torrent is removed keeping its data (reversible) so no orphan
/// exists without a registry row.
pub async fn add_transfer_to_client(
    client: &dyn TorrentClient,
    request: &ValidatedStartRequest,
) -> Result<(), TorrentTransferError> {
    let magnet = build_magnet(&request.info_hash, &request.sources)?;
    let returned = client.add_url_paused(&magnet).await.map_err(TorrentTransferError::from)?;
    if let Some(returned) = returned {
        let normalized = normalize_info_hash(&returned).map_err(|_| {
            TorrentTransferError::new(
                "TORRENT_CLIENT_PARSE_ERROR",
                "torrent client returned an invalid info hash",
                true,
            )
        })?;
        if normalized != request.info_hash {
            let _ = client.remove_torrents(std::slice::from_ref(&request.info_hash)).await;
            return Err(TorrentTransferError::new(
                "TORRENT_CLIENT_PARSE_ERROR",
                "torrent client returned a different info hash",
                true,
            ));
        }
    }
    let hashes = std::slice::from_ref(&request.info_hash);
    match select_transfer_files(client, request).await {
        Ok(()) => client.unpause_torrents(hashes).await.map_err(TorrentTransferError::from),
        Err(SelectionFailure::NoBook(error)) => {
            let _ = client.remove_torrents_and_data(hashes).await;
            Err(error)
        }
        Err(SelectionFailure::Other(error)) => {
            let _ = client.remove_torrents(hashes).await;
            Err(error)
        }
    }
}
enum SelectionFailure {
    NoBook(TorrentTransferError),
    Other(TorrentTransferError),
}
/// Selects only the file the import will read (`select_torrent_file`, the same
/// choice the import makes once the download finishes).
async fn select_transfer_files(
    client: &dyn TorrentClient,
    request: &ValidatedStartRequest,
) -> Result<(), SelectionFailure> {
    let files = client
        .get_files(&request.info_hash)
        .await
        .map_err(|error| SelectionFailure::Other(error.into()))?;
    if files.is_empty() {
        return Err(SelectionFailure::Other(TorrentTransferError::invalid_input(
            "torrent has no files to select",
        )));
    }
    compute_wanted_indices(&files, request.file_idx, request.file_must_include.as_deref())
        .map_err(SelectionFailure::Other)?;
    let book = select_torrent_file(&files, request.file_idx, request.file_must_include.as_deref())
        .map_err(|error| {
            SelectionFailure::NoBook(TorrentTransferError::new(
                &error.code,
                error.message,
                error.recoverable,
            ))
        })?;
    client
        .select_files(&request.info_hash, files.len(), &[book])
        .await
        .map_err(|error| SelectionFailure::Other(error.into()))
}
fn row_from_db(row: &rusqlite::Row<'_>) -> rusqlite::Result<TorrentTransferRow> {
    let status_text: String = row.get(10)?;
    let error_code: Option<String> = row.get(11)?;
    let mut last_status =
        TorrentTransferStatus::from_db_str(&status_text).unwrap_or(TorrentTransferStatus::Error);
    let mut error_code = error_code;
    if TorrentTransferStatus::from_db_str(&status_text).is_none() {
        error_code = Some("TORRENT_STORE_CORRUPT_STATUS".to_string());
        last_status = TorrentTransferStatus::Error;
    }
    let sources_json: String = row.get(8)?;
    let sources: Vec<String> = serde_json::from_str(&sources_json).unwrap_or_default();
    let import_status_text: String = row.get(19)?;
    let import_status = TorrentImportStatus::from_db_str(&import_status_text)
        .unwrap_or(TorrentImportStatus::Pending);
    Ok(TorrentTransferRow {
        info_hash: row.get(0)?,
        addon_id: row.get(1)?,
        book_id: row.get(2)?,
        name: row.get(3)?,
        title: row.get(4)?,
        format_hint: row.get(5)?,
        file_idx: row.get::<_, Option<i64>>(6)?.and_then(|value| u32::try_from(value).ok()),
        file_must_include: row.get(7)?,
        sources,
        added_at: row.get(9)?,
        last_status,
        error_code,
        error_message: row.get(30)?,
        progress_percent: row.get(12)?,
        downloaded_bytes: row.get(13)?,
        total_bytes: row.get(14)?,
        download_speed_bps: row.get(15)?,
        upload_speed_bps: row.get(16)?,
        eta_seconds: row.get(17)?,
        peers_connected: row.get::<_, Option<i64>>(27)?.and_then(|v| u32::try_from(v).ok()),
        peers_seen: row.get::<_, Option<i64>>(28)?.and_then(|v| u32::try_from(v).ok()),
        seeding_started_at: row.get(29)?,
        updated_at: row.get(18)?,
        last_progress_at: row.get(25)?,
        stalled: row.get::<_, i64>(26)? != 0,
        import_status,
        import_error_code: row.get(20)?,
        import_book_id: row.get(21)?,
        import_file_name: row.get(22)?,
        import_attempted_at: row.get(23)?,
        imported_at: row.get(24)?,
    })
}
pub fn load_transfer_rows(conn: &Connection) -> rusqlite::Result<Vec<TorrentTransferRow>> {
    let mut statement = conn.prepare(
        "SELECT info_hash, addon_id, book_id, name, title, format_hint, file_idx,
                file_must_include, sources_json, added_at, last_status, error_code,
                progress_percent, downloaded_bytes, total_bytes, download_speed_bps,
                upload_speed_bps, eta_seconds, updated_at, import_status, import_error_code,
                import_book_id, import_file_name, import_attempted_at, imported_at,
                last_progress_at, stalled, peers_connected, peers_seen,
                seeding_started_at, error_message
         FROM torrent_transfers
         ORDER BY added_at ASC, info_hash ASC",
    )?;
    let rows = statement.query_map([], row_from_db)?;
    rows.collect()
}
pub fn load_transfer_row(
    conn: &Connection,
    info_hash: &str,
) -> rusqlite::Result<Option<TorrentTransferRow>> {
    conn.query_row(
        "SELECT info_hash, addon_id, book_id, name, title, format_hint, file_idx,
                file_must_include, sources_json, added_at, last_status, error_code,
                progress_percent, downloaded_bytes, total_bytes, download_speed_bps,
                upload_speed_bps, eta_seconds, updated_at, import_status, import_error_code,
                import_book_id, import_file_name, import_attempted_at, imported_at,
                last_progress_at, stalled, peers_connected, peers_seen,
                seeding_started_at, error_message
         FROM torrent_transfers WHERE info_hash = ?1",
        params![info_hash],
        row_from_db,
    )
    .optional()
}
fn counts_as_registry_row(row: &TorrentTransferRow) -> bool {
    !row.info_hash.is_empty()
}
pub fn persist_started_transfer(
    conn: &Connection,
    request: &ValidatedStartRequest,
    now: i64,
) -> Result<TorrentTransferRow, TorrentTransferError> {
    persist_started_transfer_with_status(conn, request, TorrentTransferStatus::Queued, now)
}
pub fn persist_started_transfer_with_status(
    conn: &Connection,
    request: &ValidatedStartRequest,
    initial_status: TorrentTransferStatus,
    now: i64,
) -> Result<TorrentTransferRow, TorrentTransferError> {
    if let Some(existing) = load_transfer_row(conn, &request.info_hash)
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
    {
        return Ok(existing);
    }
    let count: i64 = conn
        .query_row("SELECT COUNT(*) FROM torrent_transfers", [], |row| row.get(0))
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    if count as usize >= MAX_REGISTRY_TRANSFERS {
        let oldest_terminal: Option<String> = conn
            .query_row(
                "SELECT info_hash FROM torrent_transfers
                 WHERE last_status IN ('done', 'error')
                 ORDER BY updated_at ASC, added_at ASC LIMIT 1",
                [],
                |row| row.get(0),
            )
            .optional()
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        let Some(evict_hash) = oldest_terminal else {
            return Err(TorrentTransferError::registry_full());
        };
        conn.execute("DELETE FROM torrent_transfers WHERE info_hash = ?1", params![evict_hash])
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    }
    let sources_json = serde_json::to_string(&request.sources)
        .map_err(|_| TorrentTransferError::store_error("could not encode tracker sources"))?;
    conn.execute(
        "INSERT INTO torrent_transfers (
            info_hash, addon_id, book_id, name, title, format_hint, file_idx,
            file_must_include, sources_json, added_at, last_status, error_code,
            progress_percent, downloaded_bytes, total_bytes, download_speed_bps,
            upload_speed_bps, eta_seconds, updated_at, last_progress_at, stalled,
            peers_connected, peers_seen, seeding_started_at, error_message
         ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, NULL,
                   0, 0, 0, 0, 0, 0, ?10, ?10, 0, NULL, NULL, NULL, NULL)",
        params![
            request.info_hash,
            request.addon_id,
            request.book_id,
            request.name,
            request.title,
            request.format_hint,
            request.file_idx.map(i64::from),
            request.file_must_include,
            sources_json,
            now,
            initial_status.as_db_str(),
        ],
    )
    .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    load_transfer_row(conn, &request.info_hash)
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
        .ok_or_else(|| TorrentTransferError::store_error("inserted transfer disappeared"))
}
pub fn persist_row_snapshot(conn: &Connection, row: &TorrentTransferRow) -> rusqlite::Result<()> {
    conn.execute(
        "UPDATE torrent_transfers
         SET last_status = ?1, error_code = ?2, progress_percent = ?3, downloaded_bytes = ?4,
             total_bytes = ?5, download_speed_bps = ?6, upload_speed_bps = ?7, eta_seconds = ?8,
             updated_at = ?9, last_progress_at = ?10, stalled = ?11,
             peers_connected = ?12, peers_seen = ?13, seeding_started_at = ?14,
             error_message = ?15
         WHERE info_hash = ?16",
        params![
            row.last_status.as_db_str(),
            row.error_code,
            row.progress_percent,
            row.downloaded_bytes,
            row.total_bytes,
            row.download_speed_bps,
            row.upload_speed_bps,
            row.eta_seconds,
            row.updated_at,
            row.last_progress_at,
            i64::from(row.stalled),
            row.peers_connected.map(i64::from),
            row.peers_seen.map(i64::from),
            row.seeding_started_at,
            row.error_message,
            row.info_hash,
        ],
    )?;
    Ok(())
}
fn row_to_dto(row: TorrentTransferRow) -> TorrentTransferDto {
    TorrentTransferDto {
        info_hash: row.info_hash,
        addon_id: row.addon_id,
        book_id: row.book_id,
        name: row.name,
        title: row.title,
        format_hint: row.format_hint,
        file_idx: row.file_idx,
        file_must_include: row.file_must_include,
        sources: row.sources,
        status: row.last_status,
        progress_percent: row.progress_percent,
        downloaded_bytes: row.downloaded_bytes,
        total_bytes: row.total_bytes,
        download_speed_bps: row.download_speed_bps,
        upload_speed_bps: row.upload_speed_bps,
        eta_seconds: row.eta_seconds,
        peers_connected: row.peers_connected,
        peers_seen: row.peers_seen,
        error_code: row.error_code,
        error_message: row.error_message,
        warning_code: if row.stalled { Some(WARNING_CODE_STALLED.to_string()) } else { None },
        import_status: row.import_status,
        import_error_code: row.import_error_code,
        import_book_id: row.import_book_id,
        import_file_name: row.import_file_name,
        import_attempted_at: row.import_attempted_at,
        imported_at: row.imported_at,
        added_at: row.added_at,
        updated_at: row.updated_at,
    }
}
fn rows_to_dtos(rows: Vec<TorrentTransferRow>) -> Vec<TorrentTransferDto> {
    rows.into_iter().map(row_to_dto).collect()
}
/// Apply one client torrent snapshot to a registry row. `None` means the
/// torrent is absent from the client list: active rows become typed errors;
/// terminal rows keep their last known terminal state.
pub fn apply_torrent_snapshot(row: &mut TorrentTransferRow, torrent: Option<&Torrent>, now: i64) {
    match torrent {
        Some(torrent) => {
            let previous_status = row.last_status;
            let previous_downloaded = row.downloaded_bytes;
            let previous_progress = row.progress_percent;
            let next = TorrentTransferStatus::from_client_status(torrent.status);
            row.error_code = if next == TorrentTransferStatus::Error {
                if torrent.indicates_disk_full() {
                    Some(ERROR_CODE_DISK_FULL.to_string())
                } else {
                    Some(ERROR_CODE_CLIENT_ERROR.to_string())
                }
            } else {
                None
            };
            row.error_message = if next == TorrentTransferStatus::Error {
                torrent.status_message.clone()
            } else {
                None
            };
            row.last_status = next;
            row.progress_percent = torrent.progress_percent.clamp(0.0, 100.0);
            row.downloaded_bytes = torrent.downloaded_bytes;
            row.total_bytes = torrent.size_bytes;
            row.download_speed_bps = torrent.download_speed_bps;
            row.upload_speed_bps = torrent.upload_speed_bps;
            row.eta_seconds = torrent.eta_seconds;
            row.peers_connected = torrent.peers_connected;
            row.peers_seen = torrent.peers_seen;
            if next == TorrentTransferStatus::Seeding {
                if row.seeding_started_at.is_none() {
                    row.seeding_started_at = torrent.completed_at.or(Some(now));
                }
            } else if next == TorrentTransferStatus::Downloading {
                row.seeding_started_at = None;
            }
            row.updated_at = now;
            update_stall_state(row, previous_status, previous_downloaded, previous_progress, now);
        }
        None => {
            if row.last_status.is_terminal()
                || row.last_status == TorrentTransferStatus::ResolvingMetadata
            {
                return;
            }
            row.last_status = TorrentTransferStatus::Error;
            row.error_code = Some(ERROR_CODE_NOT_IN_CLIENT.to_string());
            row.error_message =
                Some("transfer is no longer present in the torrent client".to_string());
            row.stalled = false;
            row.download_speed_bps = 0;
            row.upload_speed_bps = 0;
            row.eta_seconds = 0;
            row.peers_connected = None;
            row.updated_at = now;
        }
    }
}

fn update_stall_state(
    row: &mut TorrentTransferRow,
    previous_status: TorrentTransferStatus,
    previous_downloaded: u64,
    previous_progress: f64,
    now: i64,
) {
    if row.last_status != TorrentTransferStatus::Downloading {
        row.stalled = false;
        return;
    }
    let progress_changed = row.downloaded_bytes != previous_downloaded
        || (row.progress_percent - previous_progress).abs() > f64::EPSILON;
    let was_downloading = previous_status == TorrentTransferStatus::Downloading;
    if progress_changed || !was_downloading || row.last_progress_at.is_none() {
        row.last_progress_at = Some(now);
        row.stalled = false;
        return;
    }
    let last_progress = row.last_progress_at.unwrap_or(now);
    if now.saturating_sub(last_progress) >= TORRENT_STALL_WINDOW_SECONDS {
        row.stalled = true;
    }
}

/// Whether a registry row should keep the background poller alive. Stalled
/// transfers stay on a slow 60s backoff poll instead of permanently shutting
/// down the poller until a manual refresh.
pub fn row_keeps_poller_alive(row: &TorrentTransferRow) -> bool {
    row.last_status.is_poll_active() || import_pending_for_row(row)
}

/// Choose the next poll interval for the current registry snapshot:
/// - `None` when no transfer is active or awaiting import (poller stops).
/// - `TORRENT_POLL_INTERVAL` (4s) when any non-stalled active transfer or pending import exists.
/// - `TORRENT_STALLED_POLL_INTERVAL` (60s) when only stalled active transfers remain.
pub fn poller_interval_for_rows(rows: &[TorrentTransferRow]) -> Option<Duration> {
    if !rows.iter().any(row_keeps_poller_alive) {
        return None;
    }
    let has_fast_row = rows.iter().any(|row| {
        (row.last_status.is_poll_active() && !row.stalled) || import_pending_for_row(row)
    });
    if has_fast_row {
        Some(TORRENT_POLL_INTERVAL)
    } else {
        Some(TORRENT_STALLED_POLL_INTERVAL)
    }
}

/// Evaluate whether an imported seeding transfer has reached the configured
/// ratio or seeding time cap under `KeepSeeding`.
pub fn should_stop_seeding(
    row: &TorrentTransferRow,
    torrent: &Torrent,
    settings: &TorrentSettingsRecord,
    now: i64,
) -> bool {
    if settings.builtin_seed_policy != TorrentSeedPolicy::KeepSeeding {
        return false;
    }
    if row.last_status != TorrentTransferStatus::Seeding
        || row.import_status != TorrentImportStatus::Imported
    {
        return false;
    }
    if let Some(ratio_limit) = settings.seed_ratio_limit {
        let current_ratio = (torrent.ratio_permille as f64) / 1000.0;
        if current_ratio >= ratio_limit {
            return true;
        }
    }
    if let Some(minutes_limit) = settings.seed_time_limit_minutes {
        let started = row.seeding_started_at.or(torrent.completed_at).unwrap_or(row.updated_at);
        let elapsed_secs = now.saturating_sub(started);
        if elapsed_secs >= i64::from(minutes_limit) * 60 {
            return true;
        }
    }
    false
}
/// Reconcile registry rows against a client `list_torrents()` snapshot.
/// Matching is by case-insensitive hash and only registry rows are inspected;
/// torrents the user added outside NEXO are ignored untouched.
pub fn reconcile_rows_with_torrents(
    rows: &mut [TorrentTransferRow],
    torrents: &[Torrent],
    now: i64,
) {
    for row in rows.iter_mut() {
        let matched =
            torrents.iter().find(|torrent| torrent.hash.eq_ignore_ascii_case(&row.info_hash));
        apply_torrent_snapshot(row, matched, now);
    }
}
/// Fetch the client list and reconcile the registry snapshot, keeping the
/// client list so the import handoff can read each matched torrent's save path.
pub async fn fetch_and_reconcile_with_list(
    client: &dyn TorrentClient,
    mut rows: Vec<TorrentTransferRow>,
    now: i64,
) -> Result<(Vec<TorrentTransferRow>, Vec<Torrent>), TorrentTransferError> {
    let torrents = client.list_torrents().await.map_err(TorrentTransferError::from)?;
    reconcile_rows_with_torrents(&mut rows, &torrents, now);
    Ok((rows, torrents))
}
/// Fetch the client list and reconcile the registry snapshot.
pub async fn fetch_and_reconcile(
    client: &dyn TorrentClient,
    rows: Vec<TorrentTransferRow>,
    now: i64,
) -> Result<Vec<TorrentTransferRow>, TorrentTransferError> {
    Ok(fetch_and_reconcile_with_list(client, rows, now).await?.0)
}
#[derive(Debug)]
enum PauseDecision {
    NoOp,
    NeedsClient(String),
}
fn pause_decision(conn: &Connection, hash: &str) -> Result<PauseDecision, TorrentTransferError> {
    let row = load_transfer_row(conn, hash)
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
        .ok_or_else(|| TorrentTransferError::not_found(hash))?;
    if row.last_status == TorrentTransferStatus::Paused {
        return Ok(PauseDecision::NoOp);
    }
    Ok(PauseDecision::NeedsClient(row.info_hash))
}
pub(crate) fn apply_pause(
    conn: &Connection,
    hash: &str,
    now: i64,
) -> Result<(), TorrentTransferError> {
    conn.execute(
        "UPDATE torrent_transfers
         SET last_status = ?1, download_speed_bps = 0, upload_speed_bps = 0, eta_seconds = 0,
             stalled = 0, updated_at = ?2
         WHERE info_hash = ?3",
        params![TorrentTransferStatus::Paused.as_db_str(), now, hash],
    )
    .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    Ok(())
}
pub(crate) fn apply_done_after_remove(
    conn: &Connection,
    hash: &str,
    now: i64,
) -> Result<(), TorrentTransferError> {
    conn.execute(
        "UPDATE torrent_transfers
         SET last_status = ?1, download_speed_bps = 0, upload_speed_bps = 0, eta_seconds = 0,
             stalled = 0, peers_connected = NULL, updated_at = ?2
         WHERE info_hash = ?3",
        params![TorrentTransferStatus::Done.as_db_str(), now, hash],
    )
    .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    Ok(())
}
pub(crate) fn apply_metadata_resolved(
    conn: &Connection,
    hash: &str,
    now: i64,
) -> Result<(), TorrentTransferError> {
    conn.execute(
        "UPDATE torrent_transfers
         SET last_status = ?1, error_code = NULL, error_message = NULL,
             stalled = 0, last_progress_at = ?2, updated_at = ?2
         WHERE info_hash = ?3",
        params![TorrentTransferStatus::Queued.as_db_str(), now, hash],
    )
    .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    Ok(())
}
pub(crate) fn apply_metadata_error(
    conn: &Connection,
    hash: &str,
    error_code: &str,
    error_message: &str,
    now: i64,
) -> Result<(), TorrentTransferError> {
    conn.execute(
        "UPDATE torrent_transfers
         SET last_status = ?1, error_code = ?2, error_message = ?3,
             stalled = 0, download_speed_bps = 0, upload_speed_bps = 0, eta_seconds = 0,
             updated_at = ?4
         WHERE info_hash = ?5",
        params![TorrentTransferStatus::Error.as_db_str(), error_code, error_message, now, hash],
    )
    .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    Ok(())
}
#[derive(Debug)]
enum ResumeDecision {
    NoOp,
    NeedsClient(String),
}
fn resume_decision(conn: &Connection, hash: &str) -> Result<ResumeDecision, TorrentTransferError> {
    let row = load_transfer_row(conn, hash)
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
        .ok_or_else(|| TorrentTransferError::not_found(hash))?;
    if row.last_status != TorrentTransferStatus::Paused {
        return Ok(ResumeDecision::NoOp);
    }
    Ok(ResumeDecision::NeedsClient(row.info_hash))
}
fn apply_resume(conn: &Connection, hash: &str, now: i64) -> Result<(), TorrentTransferError> {
    conn.execute(
        "UPDATE torrent_transfers
         SET last_status = ?1, error_code = NULL, stalled = 0, last_progress_at = ?2,
             updated_at = ?2
         WHERE info_hash = ?3",
        params![TorrentTransferStatus::Queued.as_db_str(), now, hash],
    )
    .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    Ok(())
}
/// Active registry hashes that a stop/withdrawal should pause. Paused and
/// terminal rows are skipped so repeated calls are idempotent and never touch
/// non-registry torrents.
pub fn stop_target_hashes(
    conn: &Connection,
    addon_id: Option<&str>,
) -> Result<Vec<String>, TorrentTransferError> {
    let rows = load_transfer_rows(conn)
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    Ok(rows
        .into_iter()
        .filter(|row| addon_id.is_none_or(|id| row.addon_id == id))
        .filter(|row| {
            matches!(
                row.last_status,
                TorrentTransferStatus::Queued
                    | TorrentTransferStatus::Downloading
                    | TorrentTransferStatus::Checking
                    | TorrentTransferStatus::Seeding
            )
        })
        .map(|row| row.info_hash)
        .collect())
}
pub fn apply_stop(
    conn: &Connection,
    hashes: &[String],
    now: i64,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    for hash in hashes {
        apply_pause(conn, hash, now)?;
    }
    let rows = load_transfer_rows(conn)
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    Ok(rows_to_dtos(rows))
}
pub fn delete_transfer_row(
    conn: &Connection,
    info_hash: &str,
) -> Result<bool, TorrentTransferError> {
    let changed = conn
        .execute("DELETE FROM torrent_transfers WHERE info_hash = ?1", params![info_hash])
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    Ok(changed > 0)
}
/// T12 seam: finished (`done`) registry transfers, with their validated
/// option snapshot, ready for the import pipeline handoff. The existing
/// import path is intentionally not called here.
pub fn finished_transfers_for_import(conn: &Connection) -> AppResult<Vec<TorrentTransferDto>> {
    let rows = load_transfer_rows(conn).map_err(crate::error::AppError::Database)?;
    Ok(rows
        .into_iter()
        .filter(|row| row.last_status == TorrentTransferStatus::Done)
        .filter(counts_as_registry_row)
        .map(row_to_dto)
        .collect())
}
pub(crate) fn import_pending_for_row(row: &TorrentTransferRow) -> bool {
    row_is_complete_for_import(row)
        && row.import_status == TorrentImportStatus::Pending
        && counts_as_registry_row(row)
}
/// Reflect registry row failures in per-addon health: a failing row degrades
/// its owning addon, otherwise a healthy snapshot clears that addon's health.
pub fn sync_addon_health_from_rows(
    conn: &Connection,
    rows: &[TorrentTransferRow],
    now: i64,
) -> rusqlite::Result<bool> {
    let mut per_addon: BTreeMap<&str, Option<&str>> = BTreeMap::new();
    for row in rows {
        if row.addon_id.is_empty() {
            continue;
        }
        per_addon.entry(row.addon_id.as_str()).or_insert(None);
    }
    // Client/transfer errors take precedence over import errors for the same addon.
    for row in rows {
        if let Some(code) = row.error_code.as_deref() {
            if let Some(entry) = per_addon.get_mut(row.addon_id.as_str()) {
                if entry.is_none() {
                    *entry = Some(code);
                }
            }
        }
    }
    for row in rows {
        if !matches!(row.import_status, TorrentImportStatus::Error | TorrentImportStatus::NotFound)
        {
            continue;
        }
        if let Some(code) = row.import_error_code.as_deref() {
            if let Some(entry) = per_addon.get_mut(row.addon_id.as_str()) {
                if entry.is_none() {
                    *entry = Some(code);
                }
            }
        }
    }
    let mut changed = false;
    for (addon_id, failure) in per_addon {
        changed |= match failure {
            Some(code) => record_addon_health_failure(conn, addon_id, code, now)?,
            None => clear_addon_health(conn, addon_id)?,
        };
    }
    Ok(changed)
}

/// Addons that own a registry row targeted by a poll pass. Used to attribute
/// a client-level poll failure to the options that depend on it.
pub fn record_poll_failure_health(
    conn: &Connection,
    rows: &[TorrentTransferRow],
    reconcile_paused: bool,
    error_code: &str,
    now: i64,
) -> rusqlite::Result<bool> {
    let addons: BTreeSet<&str> = rows
        .iter()
        .filter(|row| row_is_poll_target(row, reconcile_paused))
        .map(|row| row.addon_id.as_str())
        .filter(|addon_id| !addon_id.is_empty())
        .collect();
    let mut changed = false;
    for addon_id in addons {
        changed |= record_addon_health_failure(conn, addon_id, error_code, now)?;
    }
    Ok(changed)
}

fn row_is_poll_target(row: &TorrentTransferRow, reconcile_paused: bool) -> bool {
    if reconcile_paused {
        !row.last_status.is_terminal() || import_pending_for_row(row)
    } else {
        row.last_status.is_poll_active() || import_pending_for_row(row)
    }
}

fn record_poll_failure_for_state(
    state: &AppState,
    rows: &[TorrentTransferRow],
    reconcile_paused: bool,
    code: &str,
    now: i64,
) -> bool {
    let Ok(repo) = state.repository.lock() else {
        return false;
    };
    record_poll_failure_health(repo.connection(), rows, reconcile_paused, code, now)
        .unwrap_or(false)
}

pub(crate) fn snapshot_from_state(
    state: &AppState,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let repo = state
        .repository
        .lock()
        .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
    let rows = load_transfer_rows(repo.connection())
        .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
    Ok(rows_to_dtos(rows))
}
pub(crate) fn emit_snapshot(app: &AppHandle, transfers: &[TorrentTransferDto]) {
    let _ = app.emit(TORRENT_TRANSFER_EVENT, transfers);
}
fn publish_snapshot(app: &AppHandle) {
    let state = app.state::<AppState>();
    if let Ok(transfers) = snapshot_from_state(&state) {
        emit_snapshot(app, &transfers);
    }
}
fn next_poll_interval(app: &AppHandle) -> Option<Duration> {
    let state = app.state::<AppState>();
    let Ok(repo) = state.repository.lock() else {
        return None;
    };
    let Ok(settings) = load_torrent_settings(&repo) else {
        return None;
    };
    if !settings.enabled || !settings.consent_acknowledged {
        return None;
    }
    let Ok(rows) = load_transfer_rows(repo.connection()) else {
        return None;
    };
    poller_interval_for_rows(&rows)
}
fn poller_should_continue(app: &AppHandle) -> bool {
    next_poll_interval(app).is_some()
}

/// Capped exponential poll backoff with once-per-distinct-code logging.
#[derive(Debug, Default)]
pub struct PollBackoff {
    consecutive_failures: u32,
    logged_codes: HashSet<String>,
}

impl PollBackoff {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn consecutive_failures(&self) -> u32 {
        self.consecutive_failures
    }

    pub fn record_success(&mut self) {
        self.consecutive_failures = 0;
        self.logged_codes.clear();
    }

    /// Returns the delay before the next poll and whether this failure code is
    /// new since the last success (callers log only when it is new).
    pub fn record_failure(&mut self, code: &str) -> (Duration, bool) {
        self.consecutive_failures = self.consecutive_failures.saturating_add(1);
        let should_log = self.logged_codes.insert(code.to_string());
        (poll_backoff_delay(self.consecutive_failures), should_log)
    }
}

pub fn poll_backoff_delay(failures: u32) -> Duration {
    let exponent = failures.saturating_sub(1).min(4);
    let delay = TORRENT_POLL_INTERVAL.saturating_mul(1u32 << exponent);
    delay.min(TORRENT_POLL_BACKOFF_CAP)
}
/// Ensure the bounded background poller is running (idempotent: one loop).
pub fn ensure_torrent_poller(app: &AppHandle) {
    let state = app.state::<AppState>();
    let Ok(mut slot) = state.torrent_poller.lock() else {
        return;
    };
    if let Some(flag) = slot.as_ref() {
        if flag.load(Ordering::SeqCst) {
            return;
        }
    }
    let flag = Arc::new(AtomicBool::new(true));
    *slot = Some(flag.clone());
    drop(slot);
    let handle = app.clone();
    tauri::async_runtime::spawn(async move {
        poller_loop(handle, flag).await;
    });
}
fn stop_poller_if_idle(app: &AppHandle) {
    if poller_should_continue(app) {
        return;
    }
    clear_poller_flag(app);
}
fn clear_poller_flag(app: &AppHandle) {
    let state = app.state::<AppState>();
    let manager = &state.torrent_poller;
    let Ok(mut slot) = manager.lock() else {
        return;
    };
    if let Some(flag) = slot.take() {
        flag.store(false, Ordering::SeqCst);
    }
    drop(slot);
}
async fn sleep_until_next_poll(flag: &AtomicBool, wait: Duration) -> bool {
    let mut waited = Duration::ZERO;
    while waited < wait {
        if !flag.load(Ordering::SeqCst) {
            return false;
        }
        tokio_sleep_step().await;
        waited += TORRENT_POLL_SLEEP_STEP;
    }
    flag.load(Ordering::SeqCst)
}
async fn tokio_sleep_step() {
    tokio::time::sleep(TORRENT_POLL_SLEEP_STEP).await;
}
async fn poller_loop(app: AppHandle, flag: Arc<AtomicBool>) {
    let mut backoff = PollBackoff::new();
    loop {
        if !flag.load(Ordering::SeqCst) {
            break;
        }
        let wait = match poll_once_inner(&app, false).await {
            Ok(_) => {
                backoff.record_success();
                match next_poll_interval(&app) {
                    Some(interval) => interval,
                    None => break,
                }
            }
            Err(error) => {
                let (delay, should_log) = backoff.record_failure(&error.code);
                if should_log {
                    eprintln!("[nexo] torrent transfer poll failed: {}", error.code);
                }
                if !poller_should_continue(&app) {
                    break;
                }
                delay
            }
        };
        if !sleep_until_next_poll(&flag, wait).await {
            break;
        }
    }
    flag.store(false, Ordering::SeqCst);
    let state = app.state::<AppState>();
    let manager = &state.torrent_poller;
    if let Ok(mut slot) = manager.lock() {
        if slot.as_ref().is_some_and(|current| Arc::ptr_eq(current, &flag)) {
            *slot = None;
        }
        drop(slot);
    };
}
async fn poll_once_inner(
    app: &AppHandle,
    reconcile_paused: bool,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let state = app.state::<AppState>();
    let (rows, settings) = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let rows = load_transfer_rows(repo.connection())
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        if rows.is_empty() {
            return Ok(Vec::new());
        }
        let settings = load_torrent_settings(&repo)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        let has_targets = rows.iter().any(|row| row_is_poll_target(row, reconcile_paused));
        if !settings.enabled || !settings.consent_acknowledged || !has_targets {
            return Ok(rows_to_dtos(rows));
        }
        (rows, settings)
    };
    let store = credential_store_for(&state.app_data_dir);
    let client =
        match resolve_torrent_client(&state.torrent_engine, &state.app_data_dir, &store, &settings)
            .await
        {
            Ok(client) => client,
            Err(error) => {
                let mapped = TorrentTransferError::from(error);
                let now = Utc::now().timestamp();
                if record_poll_failure_for_state(&state, &rows, reconcile_paused, &mapped.code, now)
                {
                    publish_addon_health(app);
                }
                return Err(mapped);
            }
        };
    let now = Utc::now().timestamp();
    let (updated, torrents) =
        match fetch_and_reconcile_with_list(client.as_client(), rows.clone(), now).await {
            Ok(result) => result,
            Err(error) => {
                if record_poll_failure_for_state(&state, &rows, reconcile_paused, &error.code, now)
                {
                    publish_addon_health(app);
                }
                return Err(error);
            }
        };
    let (dtos, pending_imports, download_dir, mut health_changed) = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let conn = repo.connection();
        for row in &updated {
            persist_row_snapshot(conn, row)
                .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        }
        let rows = load_transfer_rows(conn)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        let health_changed = sync_addon_health_from_rows(conn, &rows, now)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        let pending_imports: Vec<TorrentTransferRow> =
            rows.iter().filter(|row| import_pending_for_row(row)).cloned().collect();
        let download_dir = load_torrent_download_dir(&repo);
        (rows_to_dtos(rows), pending_imports, download_dir, health_changed)
    };
    if !pending_imports.is_empty() {
        let books_dir = crate::layout::resolved_books_dir(&state.app_data_dir);
        if let Err(error) = attempt_transfer_imports(
            state.repository.as_ref(),
            &books_dir,
            Some(app),
            client.as_client(),
            &pending_imports,
            &torrents,
            download_dir.as_deref(),
            settings.builtin_seed_policy,
            Utc::now().timestamp(),
        )
        .await
        {
            eprintln!("[nexo] torrent transfer import pass failed: {}", error.code);
        }
    }
    let now_after = Utc::now().timestamp();
    // Enforce optional seeding ratio / time caps when `keep-seeding` is active.
    let seed_cap_hashes: Vec<String> = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let current_rows = load_transfer_rows(repo.connection())
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        current_rows
            .iter()
            .filter_map(|row| {
                let matched = torrents
                    .iter()
                    .find(|torrent| torrent.hash.eq_ignore_ascii_case(&row.info_hash))?;
                should_stop_seeding(row, matched, &settings, now_after)
                    .then(|| row.info_hash.clone())
            })
            .collect()
    };
    if !seed_cap_hashes.is_empty()
        && client.as_client().pause_torrents(&seed_cap_hashes).await.is_ok()
    {
        if let Ok(repo) = state.repository.lock() {
            let conn = repo.connection();
            for hash in &seed_cap_hashes {
                let _ = apply_pause(conn, hash, now_after);
            }
        }
    }
    if pending_imports.is_empty() && seed_cap_hashes.is_empty() {
        if health_changed {
            publish_addon_health(app);
        }
        emit_snapshot(app, &dtos);
        return Ok(dtos);
    }
    let dtos = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let conn = repo.connection();
        let rows = load_transfer_rows(conn)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        let changed = sync_addon_health_from_rows(conn, &rows, now_after)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        health_changed |= changed;
        rows_to_dtos(rows)
    };
    if health_changed {
        publish_addon_health(app);
    }
    emit_snapshot(app, &dtos);
    Ok(dtos)
}
/// Startup/bind reconcile: one reconcile pass against the client when the
/// gates allow it, then start the bounded poller if anything is active.
pub async fn reconcile_torrent_transfers_on_startup(app: AppHandle) {
    if let Err(error) = poll_once_inner(&app, true).await {
        eprintln!("[nexo] torrent transfer startup reconcile skipped: {}", error.code);
    }
    if poller_should_continue(&app) {
        ensure_torrent_poller(&app);
    }
}
/// Background magnet metadata resolution + client add task. Updates the
/// persisted row to `queued` on success (and wakes the poller) or to `error`
/// with a clear code + message on failure/timeout.
async fn resolve_and_start_transfer_bg(app: AppHandle, request: ValidatedStartRequest) {
    let state = app.state::<AppState>();
    let client = match client_for_app_state(&state).await {
        Ok(client) => client,
        Err(error) => {
            let mapped = TorrentTransferError::from(error);
            finalize_bg_start_error(&app, &request, &mapped);
            return;
        }
    };
    if let Err(error) = add_transfer_to_client(client.as_client(), &request).await {
        finalize_bg_start_error(&app, &request, &error);
        return;
    }
    // Check if the user cancelled/removed the row while metadata was resolving.
    let still_exists = {
        let Ok(repo) = state.repository.lock() else {
            return;
        };
        load_transfer_row(repo.connection(), &request.info_hash).ok().flatten().is_some()
    };
    if !still_exists {
        let _ = client.as_client().remove_torrents(std::slice::from_ref(&request.info_hash)).await;
        return;
    }
    let now = Utc::now().timestamp();
    let health_changed = {
        let Ok(repo) = state.repository.lock() else {
            return;
        };
        let conn = repo.connection();
        let _ = apply_metadata_resolved(conn, &request.info_hash, now);
        clear_addon_health(conn, &request.addon_id).unwrap_or(false)
    };
    if health_changed {
        publish_addon_health(&app);
    }
    publish_snapshot(&app);
    ensure_torrent_poller(&app);
}

fn finalize_bg_start_error(
    app: &AppHandle,
    request: &ValidatedStartRequest,
    error: &TorrentTransferError,
) {
    let state = app.state::<AppState>();
    let now = Utc::now().timestamp();
    let health_changed = {
        let Ok(repo) = state.repository.lock() else {
            return;
        };
        let conn = repo.connection();
        if load_transfer_row(conn, &request.info_hash).ok().flatten().is_some() {
            let _ =
                apply_metadata_error(conn, &request.info_hash, &error.code, &error.message, now);
        }
        record_addon_health_failure(conn, &request.addon_id, &error.code, now).unwrap_or(false)
    };
    if health_changed {
        publish_addon_health(app);
    }
    publish_snapshot(app);
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn startTorrentTransfer(
    app: AppHandle,
    state: State<'_, AppState>,
    input: StartTorrentTransferInput,
) -> Result<TorrentTransferDto, TorrentTransferError> {
    let prepared = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        prepare_start(&repo, input)?
    };
    match prepared {
        PreparedStart::Existing(existing) => {
            ensure_torrent_poller(&app);
            Ok(*existing)
        }
        PreparedStart::New(request) => {
            let now = Utc::now().timestamp();
            let dto = {
                let repo = state.repository.lock().map_err(|_| {
                    TorrentTransferError::store_error("repository lock is poisoned")
                })?;
                let row = persist_started_transfer_with_status(
                    repo.connection(),
                    &request,
                    TorrentTransferStatus::ResolvingMetadata,
                    now,
                )?;
                row_to_dto(row)
            };
            publish_snapshot(&app);
            let bg_app = app.clone();
            tauri::async_runtime::spawn(async move {
                resolve_and_start_transfer_bg(bg_app, request).await;
            });
            Ok(dto)
        }
    }
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn getTorrentTransfers(
    app: AppHandle,
    state: State<'_, AppState>,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let dtos = snapshot_from_state(&state)?;
    if dtos.iter().any(|transfer| transfer.status.is_poll_active()) {
        ensure_torrent_poller(&app);
    }
    Ok(dtos)
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn pollTorrentTransfers(
    app: AppHandle,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let result = poll_once_inner(&app, false).await?;
    if poller_should_continue(&app) {
        ensure_torrent_poller(&app);
    }
    Ok(result)
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn pauseTorrentTransfer(
    app: AppHandle,
    state: State<'_, AppState>,
    info_hash: String,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let hash = normalize_info_hash(&info_hash)?;
    let decision = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        pause_decision(repo.connection(), &hash)?
    };
    let PauseDecision::NeedsClient(target) = decision else {
        return snapshot_from_state(&state);
    };
    let client = client_for_app_state(&state).await.map_err(TorrentTransferError::from)?;
    client.as_client().pause_torrents(&[target]).await.map_err(TorrentTransferError::from)?;
    let now = Utc::now().timestamp();
    let dtos = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let conn = repo.connection();
        apply_pause(conn, &hash, now)?;
        rows_to_dtos(
            load_transfer_rows(conn)
                .map_err(|error| TorrentTransferError::store_error(error.to_string()))?,
        )
    };
    emit_snapshot(&app, &dtos);
    stop_poller_if_idle(&app);
    Ok(dtos)
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn resumeTorrentTransfer(
    app: AppHandle,
    state: State<'_, AppState>,
    info_hash: String,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let hash = normalize_info_hash(&info_hash)?;
    let decision = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        resume_decision(repo.connection(), &hash)?
    };
    let ResumeDecision::NeedsClient(target) = decision else {
        return snapshot_from_state(&state);
    };
    let client = client_for_app_state(&state).await.map_err(TorrentTransferError::from)?;
    client.as_client().unpause_torrents(&[target]).await.map_err(TorrentTransferError::from)?;
    let now = Utc::now().timestamp();
    let dtos = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let conn = repo.connection();
        apply_resume(conn, &hash, now)?;
        rows_to_dtos(
            load_transfer_rows(conn)
                .map_err(|error| TorrentTransferError::store_error(error.to_string()))?,
        )
    };
    emit_snapshot(&app, &dtos);
    ensure_torrent_poller(&app);
    Ok(dtos)
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn cancelTorrentTransfer(
    app: AppHandle,
    state: State<'_, AppState>,
    info_hash: String,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let hash = normalize_info_hash(&info_hash)?;
    let row = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        load_transfer_row(repo.connection(), &hash)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
            .ok_or_else(|| TorrentTransferError::not_found(&hash))?
    };
    let client = client_for_app_state(&state).await.map_err(TorrentTransferError::from)?;
    // Cancel removes the torrent from the client while KEEPING downloaded data
    // (explicit, reversible; data deletion is never wired here).
    let remove_res = client.as_client().remove_torrents(std::slice::from_ref(&row.info_hash)).await;
    if let Err(error) = remove_res {
        if row.last_status != TorrentTransferStatus::ResolvingMetadata {
            return Err(TorrentTransferError::from(error));
        }
    }
    let dtos = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let conn = repo.connection();
        delete_transfer_row(conn, &hash)?;
        rows_to_dtos(
            load_transfer_rows(conn)
                .map_err(|error| TorrentTransferError::store_error(error.to_string()))?,
        )
    };
    emit_snapshot(&app, &dtos);
    stop_poller_if_idle(&app);
    Ok(dtos)
}

/// Remove a managed torrent from the client, delete its downloaded data on
/// disk, and remove its registry row.
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn removeTorrentTransferWithData(
    app: AppHandle,
    state: State<'_, AppState>,
    info_hash: String,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let hash = normalize_info_hash(&info_hash)?;
    let row = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        load_transfer_row(repo.connection(), &hash)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
            .ok_or_else(|| TorrentTransferError::not_found(&hash))?
    };
    let client = client_for_app_state(&state).await.map_err(TorrentTransferError::from)?;
    let remove_res =
        client.as_client().remove_torrents_and_data(std::slice::from_ref(&row.info_hash)).await;
    if let Err(error) = remove_res {
        if !matches!(
            row.last_status,
            TorrentTransferStatus::ResolvingMetadata | TorrentTransferStatus::Error
        ) {
            return Err(TorrentTransferError::from(error));
        }
    }
    let dtos = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let conn = repo.connection();
        delete_transfer_row(conn, &hash)?;
        rows_to_dtos(
            load_transfer_rows(conn)
                .map_err(|error| TorrentTransferError::store_error(error.to_string()))?,
        )
    };
    emit_snapshot(&app, &dtos);
    stop_poller_if_idle(&app);
    Ok(dtos)
}

/// Re-queue a failed (or interrupted) transfer from its saved registry row.
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn retryTorrentTransfer(
    app: AppHandle,
    state: State<'_, AppState>,
    info_hash: String,
) -> Result<TorrentTransferDto, TorrentTransferError> {
    let hash = normalize_info_hash(&info_hash)?;
    let now = Utc::now().timestamp();
    let (request, dto) = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let row = load_transfer_row(repo.connection(), &hash)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
            .ok_or_else(|| TorrentTransferError::not_found(&hash))?;
        check_torrent_start_gates(&repo, &row.addon_id)?;
        let request = ValidatedStartRequest {
            addon_id: row.addon_id.clone(),
            book_id: row.book_id.clone(),
            info_hash: row.info_hash.clone(),
            name: row.name.clone(),
            title: row.title.clone(),
            format_hint: row.format_hint.clone(),
            file_idx: row.file_idx,
            file_must_include: row.file_must_include.clone(),
            sources: row.sources.clone(),
        };
        repo.connection()
            .execute(
                "UPDATE torrent_transfers
                 SET last_status = ?1, error_code = NULL, error_message = NULL,
                     stalled = 0, last_progress_at = ?2, updated_at = ?2
                 WHERE info_hash = ?3",
                params![TorrentTransferStatus::ResolvingMetadata.as_db_str(), now, hash],
            )
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
        let updated = load_transfer_row(repo.connection(), &hash)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
            .ok_or_else(|| TorrentTransferError::not_found(&hash))?;
        (request, row_to_dto(updated))
    };
    publish_snapshot(&app);
    let bg_app = app.clone();
    tauri::async_runtime::spawn(async move {
        resolve_and_start_transfer_bg(bg_app, request).await;
    });
    Ok(dto)
}

pub fn map_torrent_files_to_dtos(files: &[TorrentFile]) -> Vec<TorrentFileDto> {
    files
        .iter()
        .enumerate()
        .map(|(index, file)| TorrentFileDto {
            index,
            name: file.name.clone(),
            size_bytes: file.size_bytes,
            downloaded_bytes: file.downloaded_bytes,
            selected: file.priority != FilePriority::Skip,
            is_readable_book: is_readable_book_filename(&file.name),
        })
        .collect()
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn getTorrentFiles(
    state: State<'_, AppState>,
    info_hash: String,
) -> Result<Vec<TorrentFileDto>, TorrentTransferError> {
    let hash = normalize_info_hash(&info_hash)?;
    {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        load_transfer_row(repo.connection(), &hash)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
            .ok_or_else(|| TorrentTransferError::not_found(&hash))?;
    }
    let client = client_for_app_state(&state).await.map_err(TorrentTransferError::from)?;
    let files = client.as_client().get_files(&hash).await.map_err(TorrentTransferError::from)?;
    Ok(map_torrent_files_to_dtos(&files))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn selectTorrentFiles(
    state: State<'_, AppState>,
    info_hash: String,
    file_indices: Vec<usize>,
) -> Result<Vec<TorrentFileDto>, TorrentTransferError> {
    let hash = normalize_info_hash(&info_hash)?;
    {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        load_transfer_row(repo.connection(), &hash)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
            .ok_or_else(|| TorrentTransferError::not_found(&hash))?;
    }
    let client = client_for_app_state(&state).await.map_err(TorrentTransferError::from)?;
    let files = client.as_client().get_files(&hash).await.map_err(TorrentTransferError::from)?;
    client
        .as_client()
        .select_files(&hash, files.len(), &file_indices)
        .await
        .map_err(TorrentTransferError::from)?;
    let updated = client.as_client().get_files(&hash).await.map_err(TorrentTransferError::from)?;
    Ok(map_torrent_files_to_dtos(&updated))
}
async fn stop_transfers_inner(
    app: &AppHandle,
    addon_id: Option<&str>,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let state = app.state::<AppState>();
    let targets = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        stop_target_hashes(repo.connection(), addon_id)?
    };
    if targets.is_empty() {
        return snapshot_from_state(&state);
    }
    let client = client_for_app_state(&state).await.map_err(TorrentTransferError::from)?;
    client.as_client().pause_torrents(&targets).await.map_err(TorrentTransferError::from)?;
    let now = Utc::now().timestamp();
    let dtos = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        apply_stop(repo.connection(), &targets, now)?
    };
    emit_snapshot(app, &dtos);
    stop_poller_if_idle(app);
    Ok(dtos)
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn stopAddonTorrentTransfers(
    app: AppHandle,
    addon_id: String,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let addon_id = normalize_addon_id(&addon_id)?;
    stop_transfers_inner(&app, Some(&addon_id)).await
}
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn stopAllTorrentTransfers(
    app: AppHandle,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    stop_transfers_inner(&app, None).await
}

#[cfg(test)]
#[path = "torrent_transfers_tests.rs"]
mod torrent_transfers_tests;
