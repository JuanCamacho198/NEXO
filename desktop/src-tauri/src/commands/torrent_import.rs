//! Finished torrent import handoff (T12).
//!
//! Locates the finished book file from the torrent client's save path (or an
//! optional configured `torrent.downloadDir` fallback), resolves it under the
//! save root with strict path safety, and feeds its bytes through the same
//! `save_book_file` pipeline HTTP downloads use. The user's torrented file is
//! only read: nothing is deleted, moved or modified. Idempotency is keyed by
//! `(info_hash, file_path)` in `torrent_imports` and by the transfer row's
//! `import_status`. Failures leave the registry row in a typed `not_found` or
//! `error` import state for the transfers panel and T13 per-addon health.
use std::fs::{self, File};
use std::io::Read;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use chrono::Utc;
use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};
use tauri::State;

use crate::commands::addon_health::{publish_addon_health, record_addon_health_failure};
use crate::commands::torrent_engine::client_for_app_state;
use crate::commands::torrent_settings::{load_torrent_settings, TorrentSeedPolicy};
use crate::commands::torrent_transfers::{
    apply_pause, emit_snapshot, load_transfer_row, load_transfer_rows, normalize_info_hash,
    snapshot_from_state, sync_addon_health_from_rows, torrent_client_error_code,
    TorrentTransferDto, TorrentTransferError, TorrentTransferRow, TorrentTransferStatus,
};
use crate::repository::LibraryRepository;
use crate::state::AppState;
use crate::torrent::{Torrent, TorrentClient, TorrentError, TorrentFile};

pub const MAX_TORRENT_IMPORT_BYTES: u64 = 512 * 1024 * 1024;
pub const TORRENT_DOWNLOAD_DIR_SETTING_KEY: &str = "torrent.downloadDir";

pub const ERROR_CODE_FILE_NOT_FOUND: &str = "TORRENT_IMPORT_FILE_NOT_FOUND";
pub const ERROR_CODE_UNREADABLE: &str = "TORRENT_IMPORT_UNREADABLE";
pub const ERROR_CODE_TOO_LARGE: &str = "TORRENT_IMPORT_TOO_LARGE";
pub const ERROR_CODE_UNSAFE_PATH: &str = "TORRENT_IMPORT_UNSAFE_PATH";
pub const ERROR_CODE_UNSUPPORTED_FORMAT: &str = "TORRENT_IMPORT_UNSUPPORTED_FORMAT";
pub const ERROR_CODE_PIPELINE_FAILED: &str = "TORRENT_IMPORT_PIPELINE_FAILED";
pub const ERROR_CODE_NOT_READY: &str = "TORRENT_IMPORT_NOT_READY";

const MAX_RELATIVE_PATH_BYTES: usize = 4096;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TorrentImportStatus {
    Pending,
    Imported,
    NotFound,
    Error,
}

impl TorrentImportStatus {
    pub fn as_db_str(self) -> &'static str {
        match self {
            TorrentImportStatus::Pending => "pending",
            TorrentImportStatus::Imported => "imported",
            TorrentImportStatus::NotFound => "not_found",
            TorrentImportStatus::Error => "error",
        }
    }

    pub fn from_db_str(value: &str) -> Option<Self> {
        match value {
            "pending" => Some(TorrentImportStatus::Pending),
            "imported" => Some(TorrentImportStatus::Imported),
            "not_found" => Some(TorrentImportStatus::NotFound),
            "error" => Some(TorrentImportStatus::Error),
            _ => None,
        }
    }
}

/// Stable typed failure surfaced on the transfer row and by the retry command.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentImportError {
    pub code: String,
    pub message: String,
    pub recoverable: bool,
}

impl TorrentImportError {
    fn new(code: &str, message: impl Into<String>, recoverable: bool) -> Self {
        Self { code: code.to_string(), message: message.into(), recoverable }
    }

    fn file_not_found(message: impl Into<String>) -> Self {
        Self::new(ERROR_CODE_FILE_NOT_FOUND, message, true)
    }

    fn unreadable(message: impl Into<String>) -> Self {
        Self::new(ERROR_CODE_UNREADABLE, message, true)
    }

    fn too_large(cap: u64) -> Self {
        Self::new(
            ERROR_CODE_TOO_LARGE,
            format!("finished file exceeds the {cap} byte import cap"),
            false,
        )
    }

    fn unsafe_path(message: impl Into<String>) -> Self {
        Self::new(ERROR_CODE_UNSAFE_PATH, message, false)
    }

    fn unsupported_format(message: impl Into<String>) -> Self {
        Self::new(ERROR_CODE_UNSUPPORTED_FORMAT, message, false)
    }

    fn pipeline_failed(message: impl Into<String>) -> Self {
        Self::new(ERROR_CODE_PIPELINE_FAILED, message, true)
    }

    fn from_client(error: &TorrentError) -> Self {
        let (code, recoverable) = torrent_client_error_code(error);
        Self::new(code, error.to_string(), recoverable)
    }

    pub fn is_not_found(&self) -> bool {
        self.code == ERROR_CODE_FILE_NOT_FOUND
    }
}

impl std::fmt::Display for TorrentImportError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.message)
    }
}

impl std::error::Error for TorrentImportError {}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LocatedTorrentFile {
    /// Normalized relative path reported by the torrent client (`get_files`).
    pub relative_name: String,
    /// Basename of the verified file on disk.
    pub file_name: String,
    /// Canonical absolute path verified inside the save root.
    pub path: PathBuf,
    pub format: String,
    pub size_bytes: u64,
}

/// Seeding means the download is complete and uTorrent is still sharing it;
/// both terminal-complete states are eligible for import.
pub fn transfer_is_complete_for_import(status: TorrentTransferStatus) -> bool {
    matches!(status, TorrentTransferStatus::Done | TorrentTransferStatus::Seeding)
}

/// Row-level eligibility. The embedded engine never synthesizes `Done`
/// (pause == stop), so a finished transfer paused by the seed policy or the
/// engine reports `Paused` at 100% and is still eligible while its import is
/// pending.
pub fn row_is_complete_for_import(row: &TorrentTransferRow) -> bool {
    transfer_is_complete_for_import(row.last_status)
        || (row.last_status == TorrentTransferStatus::Paused && row.progress_percent >= 100.0)
}

pub fn load_torrent_download_dir(repo: &LibraryRepository) -> Option<PathBuf> {
    let settings = repo.get_settings().ok()?;
    let entry = settings.iter().find(|setting| setting.key == TORRENT_DOWNLOAD_DIR_SETTING_KEY)?;
    let raw: String = serde_json::from_str(&entry.value_json).ok()?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    Some(PathBuf::from(trimmed))
}

pub fn is_readable_book_filename(name: &str) -> bool {
    extension_of(name).is_some()
}

fn extension_of(name: &str) -> Option<String> {
    let normalized = name.replace('\\', "/");
    let base = normalized.rsplit('/').next()?;
    let (_, ext) = base.rsplit_once('.')?;
    let lower = ext.to_ascii_lowercase();
    if matches!(lower.as_str(), "epub" | "pdf" | "cbz") {
        Some(lower)
    } else {
        None
    }
}

fn extension_rank(ext: &str) -> u8 {
    match ext {
        "epub" => 0,
        "pdf" => 1,
        _ => 2,
    }
}

/// Pick the finished book among the torrent's files: `fileIdx` wins, then
/// `fileMustInclude` matches, else all files; ties prefer epub > pdf > cbz.
pub fn select_torrent_file(
    files: &[TorrentFile],
    file_idx: Option<u32>,
    file_must_include: Option<&str>,
) -> Result<usize, TorrentImportError> {
    if files.is_empty() {
        return Err(TorrentImportError::file_not_found("torrent reports no files"));
    }
    if let Some(index) = file_idx {
        let index = index as usize;
        if index >= files.len() {
            return Err(TorrentImportError::file_not_found(format!(
                "fileIdx {index} is out of range for {} files",
                files.len()
            )));
        }
        if extension_of(&files[index].name).is_none() {
            return Err(TorrentImportError::unsupported_format(format!(
                "selected file is not an EPUB, PDF, or CBZ: {}",
                files[index].name
            )));
        }
        return Ok(index);
    }
    let matched: Vec<usize> = match file_must_include.map(str::trim).filter(|v| !v.is_empty()) {
        Some(needle) => {
            let needle = needle.to_lowercase();
            let matches: Vec<usize> = files
                .iter()
                .enumerate()
                .filter(|(_, file)| file.name.to_lowercase().contains(&needle))
                .map(|(index, _)| index)
                .collect();
            if matches.is_empty() {
                return Err(TorrentImportError::file_not_found(format!(
                    "fileMustInclude did not match any file: {needle}"
                )));
            }
            matches
        }
        None => (0..files.len()).collect(),
    };
    let mut ranked: Vec<(u8, usize)> = matched
        .into_iter()
        .filter_map(|index| {
            extension_of(&files[index].name).map(|ext| (extension_rank(&ext), index))
        })
        .collect();
    ranked.sort_unstable();
    ranked.first().map(|(_, index)| *index).ok_or_else(|| {
        TorrentImportError::unsupported_format("torrent has no EPUB, PDF, or CBZ file")
    })
}

/// Validate and normalize a torrent-reported relative path. Absolute paths,
/// drive/ADS colons, NUL/control bytes and any `..` segment are rejected.
pub fn safe_relative_path(raw: &str) -> Result<PathBuf, TorrentImportError> {
    if raw.is_empty() || raw.len() > MAX_RELATIVE_PATH_BYTES {
        return Err(TorrentImportError::unsafe_path("torrent file path is empty or too long"));
    }
    if raw.contains('\0') {
        return Err(TorrentImportError::unsafe_path("torrent file path contains a NUL byte"));
    }
    if raw.starts_with('/') || raw.starts_with('\\') {
        return Err(TorrentImportError::unsafe_path("torrent file path is absolute"));
    }
    let mut relative = PathBuf::new();
    for segment in raw.split(['/', '\\']) {
        if segment.is_empty() || segment == "." {
            continue;
        }
        if segment == ".." {
            return Err(TorrentImportError::unsafe_path(
                "torrent file path traverses parent directories",
            ));
        }
        if segment.contains(':') {
            return Err(TorrentImportError::unsafe_path(
                "torrent file path contains a drive or alternate-stream separator",
            ));
        }
        if segment.chars().any(char::is_control) {
            return Err(TorrentImportError::unsafe_path(
                "torrent file path contains control characters",
            ));
        }
        relative.push(segment);
    }
    if relative.as_os_str().is_empty() {
        return Err(TorrentImportError::unsafe_path("torrent file path has no file component"));
    }
    Ok(relative)
}

fn candidate_variants(relative: &Path, torrent_name: Option<&str>) -> Vec<PathBuf> {
    let mut variants = vec![relative.to_path_buf()];
    if let Some(name) = torrent_name {
        if let Ok(name_relative) = safe_relative_path(name) {
            let nested = name_relative.join(relative);
            if !variants.contains(&nested) {
                variants.push(nested);
            }
        }
    }
    variants
}

pub fn validate_torrent_import_size(size_bytes: u64) -> Result<(), TorrentImportError> {
    if size_bytes > MAX_TORRENT_IMPORT_BYTES {
        return Err(TorrentImportError::too_large(MAX_TORRENT_IMPORT_BYTES));
    }
    Ok(())
}

fn verify_candidate(
    canonical_root: &Path,
    candidate: &Path,
) -> Result<Option<(PathBuf, u64)>, TorrentImportError> {
    let metadata = match fs::symlink_metadata(candidate) {
        Ok(metadata) => metadata,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
        Err(error) => {
            return Err(TorrentImportError::unreadable(format!(
                "could not inspect finished file: {error}"
            )));
        }
    };
    let canonical = match fs::canonicalize(candidate) {
        Ok(path) => path,
        Err(_) if metadata.file_type().is_symlink() => {
            return Err(TorrentImportError::unsafe_path(
                "finished file is a symlink whose target cannot be resolved",
            ));
        }
        Err(_) => return Ok(None),
    };
    if !canonical.starts_with(canonical_root) {
        return Err(TorrentImportError::unsafe_path(
            "finished file resolves outside the torrent save directory",
        ));
    }
    let final_metadata = fs::metadata(&canonical).map_err(|error| {
        TorrentImportError::unreadable(format!("could not inspect finished file: {error}"))
    })?;
    if !final_metadata.is_file() {
        return Ok(None);
    }
    let size_bytes = final_metadata.len();
    validate_torrent_import_size(size_bytes)?;
    Ok(Some((canonical, size_bytes)))
}

fn find_under_root(
    root: &Path,
    relative: &Path,
    torrent_name: Option<&str>,
) -> Result<Option<(PathBuf, u64)>, TorrentImportError> {
    let canonical_root = match fs::canonicalize(root) {
        Ok(path) => path,
        Err(_) => return Ok(None),
    };
    if !canonical_root.is_dir() {
        return Ok(None);
    }
    for variant in candidate_variants(relative, torrent_name) {
        let candidate = canonical_root.join(&variant);
        if let Some(found) = verify_candidate(&canonical_root, &candidate)? {
            return Ok(Some(found));
        }
    }
    Ok(None)
}

/// Resolve the selected finished file under the torrent client save path first
/// and the optional configured download directory second.
#[allow(clippy::too_many_arguments)]
pub fn locate_finished_file(
    files: &[TorrentFile],
    file_idx: Option<u32>,
    file_must_include: Option<&str>,
    save_path: Option<&str>,
    download_dir: Option<&Path>,
    torrent_name: Option<&str>,
) -> Result<LocatedTorrentFile, TorrentImportError> {
    let index = select_torrent_file(files, file_idx, file_must_include)?;
    let raw_name = &files[index].name;
    let relative = safe_relative_path(raw_name)?;
    let format = extension_of(raw_name).ok_or_else(|| {
        TorrentImportError::unsupported_format(format!(
            "selected file is not an EPUB, PDF, or CBZ: {raw_name}"
        ))
    })?;
    let mut roots: Vec<PathBuf> = Vec::new();
    if let Some(save_path) = save_path.map(str::trim).filter(|value| !value.is_empty()) {
        roots.push(PathBuf::from(save_path));
    }
    if let Some(download_dir) = download_dir.filter(|path| !path.as_os_str().is_empty()) {
        if !roots.iter().any(|root| root == download_dir) {
            roots.push(download_dir.to_path_buf());
        }
    }
    if roots.is_empty() {
        return Err(TorrentImportError::file_not_found(
            "no torrent save path or configured download directory is available",
        ));
    }
    for root in &roots {
        if let Some((path, size_bytes)) = find_under_root(root, &relative, torrent_name)? {
            let file_name = path
                .file_name()
                .and_then(|value| value.to_str())
                .map(|value| value.to_string())
                .unwrap_or_else(|| raw_name.clone());
            return Ok(LocatedTorrentFile {
                relative_name: raw_name.clone(),
                file_name,
                path,
                format,
                size_bytes,
            });
        }
    }
    Err(TorrentImportError::file_not_found(format!(
        "finished file was not found under the torrent save path: {raw_name}"
    )))
}

/// Read the located file with a hard byte cap. Read-only: the user's torrent
/// data is never deleted, moved or modified.
pub fn read_located_file(located: &LocatedTorrentFile) -> Result<Vec<u8>, TorrentImportError> {
    let file = File::open(&located.path).map_err(|error| {
        TorrentImportError::unreadable(format!("could not open finished file: {error}"))
    })?;
    let metadata = file.metadata().map_err(|error| {
        TorrentImportError::unreadable(format!("could not inspect finished file: {error}"))
    })?;
    if !metadata.is_file() {
        return Err(TorrentImportError::file_not_found("finished path is not a regular file"));
    }
    validate_torrent_import_size(metadata.len())?;
    let mut bytes = Vec::new();
    file.take(MAX_TORRENT_IMPORT_BYTES + 1).read_to_end(&mut bytes).map_err(|error| {
        TorrentImportError::unreadable(format!("could not read finished file: {error}"))
    })?;
    if bytes.len() as u64 > MAX_TORRENT_IMPORT_BYTES {
        return Err(TorrentImportError::too_large(MAX_TORRENT_IMPORT_BYTES));
    }
    Ok(bytes)
}

fn resolve_book_metadata(
    row: &TorrentTransferRow,
    located: &LocatedTorrentFile,
) -> (String, String) {
    let mut title = row.title.clone().unwrap_or_default();
    let mut author = String::new();
    let title_is_fallback = title.trim().is_empty()
        || row.book_id.as_deref().is_some_and(|id| id.trim() == title.trim());
    if located.format == "epub" && (title_is_fallback || author.trim().is_empty()) {
        if let Ok(doc) = epub::doc::EpubDoc::new(&located.path) {
            if let Some(real_title) = doc
                .get_title()
                .map(|value| value.trim().to_string())
                .filter(|value| !value.is_empty() && value != "Unknown")
            {
                title = real_title;
            }
            if let Some(creator) = doc.mdata("creator") {
                let trimmed = creator.value.trim();
                if !trimmed.is_empty() {
                    author = trimmed.to_string();
                }
            }
        }
    }
    if title.trim().is_empty() {
        title = Path::new(&located.file_name)
            .file_stem()
            .and_then(|value| value.to_str())
            .unwrap_or(&located.file_name)
            .to_string();
    }
    (title.trim().to_string(), author.trim().to_string())
}

pub fn persist_import_status(
    conn: &rusqlite::Connection,
    info_hash: &str,
    status: TorrentImportStatus,
    error_code: Option<&str>,
    book_id: Option<&str>,
    file_name: Option<&str>,
    now: i64,
) -> rusqlite::Result<()> {
    conn.execute(
        "UPDATE torrent_transfers
         SET import_status = ?1, import_error_code = ?2,
             import_book_id = COALESCE(?3, import_book_id),
             import_file_name = COALESCE(?4, import_file_name),
             import_attempted_at = ?5,
             imported_at = CASE WHEN ?1 = 'imported' THEN ?5 ELSE imported_at END
         WHERE info_hash = ?6",
        params![status.as_db_str(), error_code, book_id, file_name, now, info_hash,],
    )?;
    Ok(())
}

pub fn persist_import_failure(
    conn: &rusqlite::Connection,
    info_hash: &str,
    error: &TorrentImportError,
    now: i64,
) -> rusqlite::Result<()> {
    let status = if error.is_not_found() {
        TorrentImportStatus::NotFound
    } else {
        TorrentImportStatus::Error
    };
    persist_import_status(conn, info_hash, status, Some(&error.code), None, None, now)
}

fn record_import_failure(
    repo: &Mutex<LibraryRepository>,
    info_hash: &str,
    error: &TorrentImportError,
    now: i64,
) {
    if let Ok(guard) = repo.lock() {
        let _ = persist_import_failure(guard.connection(), info_hash, error, now);
    }
}

fn find_existing_import(
    conn: &rusqlite::Connection,
    info_hash: &str,
    file_path: &str,
) -> rusqlite::Result<Option<String>> {
    conn.query_row(
        "SELECT book_id FROM torrent_imports WHERE info_hash = ?1 AND file_path = ?2",
        params![info_hash, file_path],
        |row| row.get(0),
    )
    .optional()
}

#[allow(clippy::too_many_arguments)]
fn try_import_locked(
    repo: &LibraryRepository,
    app: Option<&tauri::AppHandle>,
    books_dir: &Path,
    stale_row: &TorrentTransferRow,
    matched: Option<&Torrent>,
    located: &LocatedTorrentFile,
    bytes: &[u8],
    title: &str,
    author: &str,
    now: i64,
) -> Result<(), TorrentImportError> {
    let conn = repo.connection();
    let row = load_transfer_row(conn, &stale_row.info_hash)
        .map_err(|error| TorrentImportError::pipeline_failed(error.to_string()))?
        .ok_or_else(|| TorrentImportError::pipeline_failed("transfer row disappeared"))?;
    if row.import_status == TorrentImportStatus::Imported && row.import_book_id.is_some() {
        return Ok(());
    }
    let file_path = located.path.to_string_lossy().to_string();
    if let Some(book_id) = find_existing_import(conn, &row.info_hash, &file_path)
        .map_err(|error| TorrentImportError::pipeline_failed(error.to_string()))?
    {
        persist_import_status(
            conn,
            &row.info_hash,
            TorrentImportStatus::Imported,
            None,
            Some(&book_id),
            Some(&located.file_name),
            now,
        )
        .map_err(|error| TorrentImportError::pipeline_failed(error.to_string()))?;
        return Ok(());
    }
    let option_book_id = row.book_id.as_deref().map(str::trim).filter(|value| !value.is_empty());
    let source_identifier = format!("torrent://{}", row.info_hash);
    let source_item_id =
        option_book_id.map(str::to_string).unwrap_or_else(|| source_identifier.clone());
    // Same rule as a direct download: the row already holding this item (older
    // imports used the catalog id or `torrent:<hash>` as the row id and keep
    // it), or the same bytes, else a new UUID.
    let book_id =
        crate::repository::files::find_reusable_book(conn, &source_item_id, Some(&located.path))
            .map_err(|error| TorrentImportError::pipeline_failed(error.to_string()))?
            .unwrap_or_else(|| uuid::Uuid::new_v4().to_string());
    crate::repository::files::save_book_file_with_provenance_under(
        repo,
        books_dir,
        &book_id,
        bytes,
        Some(title),
        Some(author),
        Some(&located.format),
        Some(&row.addon_id),
        Some(&source_item_id),
    )
    .map_err(|error| {
        TorrentImportError::pipeline_failed(format!("library import failed: {error}"))
    })?;
    let torrent_name = matched.map(|torrent| torrent.name.clone());
    let transaction = conn
        .unchecked_transaction()
        .map_err(|error| TorrentImportError::pipeline_failed(error.to_string()))?;
    transaction
        .execute(
            "INSERT INTO torrent_imports (
                info_hash, file_path, addon_id, book_id, option_book_id, torrent_name,
                option_name, option_title, file_name, format, file_size_bytes,
                source_identifier, imported_at
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
             ON CONFLICT(info_hash, file_path) DO UPDATE SET
                addon_id = excluded.addon_id,
                book_id = excluded.book_id,
                option_book_id = excluded.option_book_id,
                torrent_name = excluded.torrent_name,
                option_name = excluded.option_name,
                option_title = excluded.option_title,
                file_name = excluded.file_name,
                format = excluded.format,
                file_size_bytes = excluded.file_size_bytes,
                source_identifier = excluded.source_identifier,
                imported_at = excluded.imported_at",
            params![
                row.info_hash,
                file_path,
                row.addon_id,
                book_id,
                option_book_id,
                torrent_name,
                row.name,
                row.title,
                located.file_name,
                located.format,
                located.size_bytes as i64,
                source_identifier,
                now,
            ],
        )
        .map_err(|error| TorrentImportError::pipeline_failed(error.to_string()))?;
    transaction
        .execute(
            "UPDATE torrent_transfers
             SET import_status = 'imported', import_error_code = NULL,
                 import_book_id = ?1, import_file_name = ?2,
                 import_attempted_at = ?3, imported_at = ?3
             WHERE info_hash = ?4",
            params![book_id, located.file_name, now, row.info_hash],
        )
        .map_err(|error| TorrentImportError::pipeline_failed(error.to_string()))?;
    transaction.commit().map_err(|error| TorrentImportError::pipeline_failed(error.to_string()))?;
    if let Some(app) = app {
        if located.format == "epub" {
            let _ = repo.extract_epub_cover(app, &located.path, &book_id);
        } else if located.format == "cbz" {
            let _ = repo.extract_cbz_cover(app, &located.path, &book_id);
        }
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn perform_import_locked(
    repo: &LibraryRepository,
    app: Option<&tauri::AppHandle>,
    books_dir: &Path,
    row: &TorrentTransferRow,
    matched: Option<&Torrent>,
    located: &LocatedTorrentFile,
    bytes: &[u8],
    title: &str,
    author: &str,
    now: i64,
) -> Result<(), TorrentImportError> {
    let result =
        try_import_locked(repo, app, books_dir, row, matched, located, bytes, title, author, now);
    if let Err(error) = &result {
        let _ = persist_import_failure(repo.connection(), &row.info_hash, error, now);
    }
    result
}

/// Apply the persisted seed policy after a successful import:
/// - `stop-after-import`: pauses the NEXO-started torrent (data kept).
/// - `keep-seeding`: leaves it seeding (subject to ratio/time limits in the poller).
/// - `remove-and-delete-after-import`: removes the torrent from the client,
///   deletes its downloaded files on disk, and marks the registry row `done`.
pub async fn apply_seed_policy_after_import(
    repo: &Mutex<LibraryRepository>,
    client: &dyn TorrentClient,
    info_hash: &str,
    policy: TorrentSeedPolicy,
    now: i64,
) -> bool {
    match policy {
        TorrentSeedPolicy::KeepSeeding => false,
        TorrentSeedPolicy::StopAfterImport => {
            let hashes = [info_hash.to_string()];
            if client.pause_torrents(&hashes).await.is_err() {
                return false;
            }
            if let Ok(guard) = repo.lock() {
                let _ = apply_pause(guard.connection(), info_hash, now);
            }
            true
        }
        TorrentSeedPolicy::RemoveAndDeleteAfterImport => {
            let hashes = [info_hash.to_string()];
            if client.remove_torrents_and_data(&hashes).await.is_err() {
                return false;
            }
            if let Ok(guard) = repo.lock() {
                let _ = crate::commands::torrent_transfers::apply_done_after_remove(
                    guard.connection(),
                    info_hash,
                    now,
                );
            }
            true
        }
    }
}
/// A finished download whose import failed is not a book in the library, so
/// it must not keep sharing data: pause it, whatever the seed policy says. A
/// paused finished row stays eligible for a manual retry.
async fn stop_seeding_failed_import(
    repo: &Mutex<LibraryRepository>,
    client: &dyn TorrentClient,
    info_hash: &str,
    now: i64,
) {
    let hashes = [info_hash.to_string()];
    if client.pause_torrents(&hashes).await.is_err() {
        return;
    }
    if let Ok(guard) = repo.lock() {
        let _ = apply_pause(guard.connection(), info_hash, now);
    }
}

/// Attempt imports for the supplied rows. Per-row failures are persisted on the
/// registry row and never abort the remaining rows.
#[allow(clippy::too_many_arguments)]
pub async fn attempt_transfer_imports(
    repo: &Mutex<LibraryRepository>,
    books_dir: &Path,
    app: Option<&tauri::AppHandle>,
    client: &dyn TorrentClient,
    rows: &[TorrentTransferRow],
    torrents: &[Torrent],
    download_dir: Option<&Path>,
    seed_policy: TorrentSeedPolicy,
    now: i64,
) -> Result<(), TorrentTransferError> {
    for row in rows {
        if !row_is_complete_for_import(row) {
            continue;
        }
        let matched =
            torrents.iter().find(|torrent| torrent.hash.eq_ignore_ascii_case(&row.info_hash));
        let files = match client.get_files(&row.info_hash).await {
            Ok(files) => files,
            Err(error) => {
                record_import_failure(
                    repo,
                    &row.info_hash,
                    &TorrentImportError::from_client(&error),
                    now,
                );
                stop_seeding_failed_import(repo, client, &row.info_hash, now).await;
                continue;
            }
        };
        let save_path = matched.and_then(|torrent| torrent.save_path.as_deref());
        let torrent_name = matched.map(|torrent| torrent.name.as_str());
        let located = match locate_finished_file(
            &files,
            row.file_idx,
            row.file_must_include.as_deref(),
            save_path,
            download_dir,
            torrent_name,
        ) {
            Ok(located) => located,
            Err(error) => {
                record_import_failure(repo, &row.info_hash, &error, now);
                stop_seeding_failed_import(repo, client, &row.info_hash, now).await;
                continue;
            }
        };
        let bytes = match read_located_file(&located) {
            Ok(bytes) => bytes,
            Err(error) => {
                record_import_failure(repo, &row.info_hash, &error, now);
                stop_seeding_failed_import(repo, client, &row.info_hash, now).await;
                continue;
            }
        };
        let (title, author) = resolve_book_metadata(row, &located);
        let outcome = {
            let guard = repo
                .lock()
                .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
            perform_import_locked(
                &guard, app, books_dir, row, matched, &located, &bytes, &title, &author, now,
            )
        };
        match outcome {
            Ok(()) => {
                apply_seed_policy_after_import(repo, client, &row.info_hash, seed_policy, now)
                    .await;
            }
            Err(error) => {
                eprintln!("[nexo] torrent import failed for {}: {}", row.info_hash, error.code);
                stop_seeding_failed_import(repo, client, &row.info_hash, now).await;
            }
        }
    }
    Ok(())
}

/// Manual retry for a finished transfer (for example after the file appeared
/// later). Idempotent: an already imported transfer returns without client I/O.
#[allow(clippy::too_many_arguments)]
pub async fn retry_finished_transfer_import(
    repo: &Mutex<LibraryRepository>,
    books_dir: &Path,
    app: Option<&tauri::AppHandle>,
    client: &dyn TorrentClient,
    info_hash: &str,
    download_dir: Option<&Path>,
    seed_policy: TorrentSeedPolicy,
    now: i64,
) -> Result<(), TorrentTransferError> {
    let hash = normalize_info_hash(info_hash)?;
    let row = {
        let guard = repo
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        load_transfer_row(guard.connection(), &hash)
            .map_err(|error| TorrentTransferError::store_error(error.to_string()))?
            .ok_or_else(|| {
                TorrentTransferError::new(
                    "TORRENT_TRANSFER_NOT_FOUND",
                    format!("transfer {hash} is not managed by NEXO"),
                    false,
                )
            })?
    };
    // Imported is idempotent regardless of the later state (stop-after-import
    // pauses the embedded transfer, which reports `Paused` at 100%).
    if row.import_status == TorrentImportStatus::Imported {
        return Ok(());
    }
    if !row_is_complete_for_import(&row) {
        return Err(TorrentTransferError::new(
            ERROR_CODE_NOT_READY,
            "the torrent transfer has not finished downloading",
            true,
        ));
    }
    let torrents = client.list_torrents().await.map_err(TorrentTransferError::from)?;
    attempt_transfer_imports(
        repo,
        books_dir,
        app,
        client,
        &[row],
        &torrents,
        download_dir,
        seed_policy,
        now,
    )
    .await
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn importFinishedTorrentTransfer(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    info_hash: String,
) -> Result<Vec<TorrentTransferDto>, TorrentTransferError> {
    let hash = normalize_info_hash(&info_hash)?;
    let addon_id = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        load_transfer_row(repo.connection(), &hash).ok().flatten().map(|row| row.addon_id)
    };
    let (seed_policy, download_dir) = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let seed_policy = load_torrent_settings(&repo)
            .map(|settings| settings.builtin_seed_policy)
            .unwrap_or_default();
        let download_dir = load_torrent_download_dir(&repo);
        (seed_policy, download_dir)
    };
    let client = match client_for_app_state(&state).await {
        Ok(client) => client,
        Err(error) => {
            let mapped = TorrentTransferError::from(error);
            let now = Utc::now().timestamp();
            let changed = {
                let repo = state.repository.lock().map_err(|_| {
                    TorrentTransferError::store_error("repository lock is poisoned")
                })?;
                addon_id.as_deref().is_some_and(|id| {
                    record_addon_health_failure(repo.connection(), id, &mapped.code, now)
                        .unwrap_or(false)
                })
            };
            if changed {
                publish_addon_health(&app);
            }
            return Err(mapped);
        }
    };
    let books_dir = crate::layout::resolved_books_dir(&state.app_data_dir);
    let now = Utc::now().timestamp();
    let result = retry_finished_transfer_import(
        state.repository.as_ref(),
        &books_dir,
        Some(&app),
        client.as_client(),
        &hash,
        download_dir.as_deref(),
        seed_policy,
        now,
    )
    .await;
    let health_changed = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentTransferError::store_error("repository lock is poisoned"))?;
        let conn = repo.connection();
        match &result {
            Ok(()) => {
                let rows = load_transfer_rows(conn)
                    .map_err(|error| TorrentTransferError::store_error(error.to_string()))?;
                let subset: Vec<TorrentTransferRow> = rows
                    .into_iter()
                    .filter(|row| addon_id.as_deref().is_none_or(|id| row.addon_id == id))
                    .collect();
                sync_addon_health_from_rows(conn, &subset, now).unwrap_or(false)
            }
            Err(error) => match addon_id.as_deref() {
                Some(id) => {
                    record_addon_health_failure(conn, id, &error.code, now).unwrap_or(false)
                }
                None => false,
            },
        }
    };
    if health_changed {
        publish_addon_health(&app);
    }
    result?;
    let dtos = snapshot_from_state(&state)?;
    emit_snapshot(&app, &dtos);
    Ok(dtos)
}

#[cfg(test)]
#[path = "torrent_import_tests.rs"]
mod torrent_import_tests;
