//! Offline multi-track audiobook download — native Rust pipeline.
//!
//! The webview never fetches chapter audio: every MP3 is streamed by this
//! module into `<books_dir>/audiobooks/<book_id>/<001>.mp3` ... and progress is
//! emitted on the `audiobook-download-progress` event with the chapter-aware
//! fields the Discover UI renders (`chaptersCompleted`, `totalChapters`,
//! `bytesDownloaded`, `totalBytes`, `fraction`).
//!
//! Policy mirrors `commands::download`: HTTPS is enforced before any I/O,
//! responses are capped per track, non-2xx becomes a deterministic
//! `AUDIOBOOK_DOWNLOAD_HTTP_{status}` code, per-transfer cancellation aborts the
//! in-flight stream, completed chapters and `.part` files are preserved on
//! failure so retries skip finished chapters and resume partial ones via HTTP
//! Range (`206 Partial Content` / `200 OK` fallback / `416` clean retry).

use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Instant;

use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use tauri::Manager;

use crate::filename::{book_path_segment, normalize_segment};
use crate::layout::resolved_books_dir;
use crate::models::AudiobookTrackInput;
use crate::repository::LibraryRepository;

use super::download::{download_client, should_emit};
use super::{lock_repository, CommandError};

pub const AUDIOBOOK_DOWNLOAD_EVENT: &str = "audiobook-download-progress";
pub const MAX_AUDIOBOOK_TRACK_BYTES: u64 = 268_435_456;
pub const MAX_AUDIOBOOK_COVER_BYTES: u64 = 8_388_608;

const ERR_CANCELLED: &str = "AUDIOBOOK_DOWNLOAD_CANCELLED";
const ERR_BAD_PATH: &str = "AUDIOBOOK_DOWNLOAD_BAD_PATH";
const ERR_NETWORK: &str = "AUDIOBOOK_DOWNLOAD_NETWORK";
const ERR_TOO_LARGE: &str = "AUDIOBOOK_DOWNLOAD_TOO_LARGE";
const ERR_HTTP_PREFIX: &str = "AUDIOBOOK_DOWNLOAD_HTTP_";
const ERR_INVALID_INPUT: &str = "AUDIOBOOK_DOWNLOAD_INVALID_INPUT";

const PHASE_PROGRESS: &str = "progress";
const PHASE_COMPLETED: &str = "completed";
const PHASE_FAILED: &str = "failed";
const PHASE_CANCELLED: &str = "cancelled";

const MAX_ID_CHARS: usize = 64;
const FALLBACK_ID: &str = "audiobook";

#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct AudiobookDownloadError {
    code: String,
    detail: String,
}

impl AudiobookDownloadError {
    fn new(code: &str, detail: impl Into<String>) -> Self {
        Self { code: code.to_string(), detail: detail.into() }
    }

    fn invalid(message: impl Into<String>) -> Self {
        Self::new(ERR_INVALID_INPUT, message)
    }

    fn bad_path(message: impl Into<String>) -> Self {
        Self::new(ERR_BAD_PATH, message)
    }

    fn network(message: impl Into<String>) -> Self {
        Self::new(ERR_NETWORK, message)
    }

    fn http(status: u16) -> Self {
        Self::new(
            &format!("{ERR_HTTP_PREFIX}{status}"),
            format!("chapter download failed with status {status}"),
        )
    }

    fn too_large(cap: u64) -> Self {
        Self::new(ERR_TOO_LARGE, format!("chapter exceeds the {cap} byte cap"))
    }

    fn cancelled() -> Self {
        Self::new(ERR_CANCELLED, "audiobook download cancelled")
    }
}

impl std::fmt::Display for AudiobookDownloadError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.detail)
    }
}

impl std::error::Error for AudiobookDownloadError {}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AudiobookTrackDownloadInput {
    pub index: u32,
    pub remote_url: String,
    #[serde(default)]
    pub byte_size: u64,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadAudiobookInput {
    pub transfer_id: String,
    pub book_id: String,
    pub tracks: Vec<AudiobookTrackDownloadInput>,
    #[serde(default)]
    pub cover_url: Option<String>,
    /// Retained for IPC backwards compatibility; completed chapters and `.part`
    /// files are always preserved for resumable transfers.
    #[serde(default)]
    pub preserve_existing: bool,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadAudiobookChapterInput {
    pub transfer_id: String,
    pub book_id: String,
    pub track: AudiobookTrackDownloadInput,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoveOfflineAudioResult {
    pub book_id: String,
    pub removed_files: u32,
    pub bytes_freed: u64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadedAudiobookTrack {
    pub index: u32,
    pub local_path: String,
    pub bytes: u64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadAudiobookResult {
    pub book_id: String,
    pub directory: String,
    pub chapters_completed: u32,
    pub total_chapters: u32,
    pub bytes_downloaded: u64,
    pub total_bytes: u64,
    pub tracks: Vec<DownloadedAudiobookTrack>,
    pub cover_path: Option<String>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AudiobookDownloadProgressPayload {
    pub transfer_id: String,
    pub book_id: String,
    pub chapters_completed: u32,
    pub total_chapters: u32,
    pub bytes_downloaded: u64,
    pub total_bytes: u64,
    pub fraction: f64,
    pub phase: &'static str,
}

trait AudiobookProgressSink {
    fn emit(&mut self, payload: AudiobookDownloadProgressPayload);
}

struct TauriAudiobookProgressSink {
    app: tauri::AppHandle,
    transfer_id: String,
    book_id: String,
}

impl TauriAudiobookProgressSink {
    fn new(
        app: tauri::AppHandle,
        transfer_id: impl Into<String>,
        book_id: impl Into<String>,
    ) -> Self {
        Self { app, transfer_id: transfer_id.into(), book_id: book_id.into() }
    }
}

impl AudiobookProgressSink for TauriAudiobookProgressSink {
    fn emit(&mut self, mut payload: AudiobookDownloadProgressPayload) {
        use tauri::Emitter;
        payload.transfer_id = self.transfer_id.clone();
        payload.book_id = self.book_id.clone();
        let _ = self.app.emit(AUDIOBOOK_DOWNLOAD_EVENT, payload);
    }
}

fn require_https(url: &str) -> Result<url::Url, AudiobookDownloadError> {
    let parsed = url::Url::parse(url)
        .map_err(|_| AudiobookDownloadError::invalid(format!("invalid chapter URL: {url}")))?;
    if parsed.scheme() != "https" {
        return Err(AudiobookDownloadError::invalid(format!("chapter URL must be https: {url}")));
    }
    Ok(parsed)
}

pub(crate) fn audiobook_download_dir(app_data_dir: &Path, book_id: &str) -> PathBuf {
    resolved_books_dir(app_data_dir).join("audiobooks").join(book_path_segment(book_id.trim()))
}

/// Contiguous 1-based three-digit file name (`001.mp3`, `002.mp3`, ...).
fn track_file_name(position: usize) -> String {
    format!("{:03}.mp3", position + 1)
}

fn track_part_path(final_path: &Path) -> PathBuf {
    final_path.with_extension("mp3.part")
}

/// Parses the total byte length from an HTTP `Content-Range` header such as
/// `bytes 512-1023/1024`. Returns `None` for `*` or malformed values.
fn parse_content_range_total(header_value: &str) -> Option<u64> {
    let (_, total_part) = header_value.rsplit_once('/')?;
    let total = total_part.trim().parse::<u64>().ok()?;
    (total > 0).then_some(total)
}

fn normalize_transfer_id(raw: &str) -> String {
    normalize_segment(raw, MAX_ID_CHARS, FALLBACK_ID)
}

/// Unregisters the transfer however it ends, so cancelling a finished id stays
/// a harmless no-op. Reuses the shared download registry so one cancellation
/// map covers every native transfer kind.
struct TransferGuard {
    transfer_id: String,
}

impl Drop for TransferGuard {
    fn drop(&mut self) {
        super::download::finish_transfer(&self.transfer_id);
    }
}

fn fraction_of(bytes_downloaded: u64, total_bytes: u64, completed: u32, total: u32) -> f64 {
    if total_bytes > 0 {
        (bytes_downloaded as f64 / total_bytes as f64).clamp(0.0, 1.0)
    } else if total > 0 {
        (completed as f64 / total as f64).clamp(0.0, 1.0)
    } else {
        0.0
    }
}

#[allow(clippy::too_many_arguments)]
fn emit_progress(
    sink: &mut impl AudiobookProgressSink,
    transfer_id: &str,
    book_id: &str,
    chapters_completed: u32,
    total_chapters: u32,
    bytes_downloaded: u64,
    total_bytes: u64,
    phase: &'static str,
) {
    sink.emit(AudiobookDownloadProgressPayload {
        transfer_id: transfer_id.to_string(),
        book_id: book_id.to_string(),
        chapters_completed,
        total_chapters,
        bytes_downloaded,
        total_bytes,
        fraction: fraction_of(bytes_downloaded, total_bytes, chapters_completed, total_chapters),
        phase,
    });
}

async fn download_cover(client: &reqwest::Client, dir: &Path, cover_url: &str) -> Option<String> {
    let parsed = url::Url::parse(cover_url).ok()?;
    if parsed.scheme() != "https" {
        return None;
    }
    let response = client.get(cover_url).send().await.ok()?;
    if !response.status().is_success() {
        return None;
    }
    if response.content_length().is_some_and(|len| len > MAX_AUDIOBOOK_COVER_BYTES) {
        return None;
    }
    let extension = response
        .headers()
        .get(reqwest::header::CONTENT_TYPE)
        .and_then(|value| value.to_str().ok())
        .map(|mime| match mime.to_ascii_lowercase().as_str() {
            "image/png" => "png",
            "image/webp" => "webp",
            _ => "jpg",
        })
        .unwrap_or("jpg");
    let mut stream = response.bytes_stream();
    let mut bytes: Vec<u8> = Vec::new();
    while let Some(chunk) = stream.next().await {
        let chunk = chunk.ok()?;
        if bytes.len().saturating_add(chunk.len()) as u64 > MAX_AUDIOBOOK_COVER_BYTES {
            return None;
        }
        bytes.extend_from_slice(chunk.as_ref());
    }
    if bytes.is_empty() {
        return None;
    }
    let path = dir.join(format!("cover.{extension}"));
    std::fs::write(&path, &bytes).ok()?;
    Some(path.to_string_lossy().to_string())
}

/// Downloads a single chapter into `part_path` with HTTP Range resume support
/// and atomically renames it to `final_path` on completion.
///
/// - If `part_path` exists and is non-empty, sends `Range: bytes=<existingLen>-`.
/// - `206 Partial Content`: opens `part_path` in append mode and reports
///   cumulative progress starting from `existingLen`.
/// - `200 OK`: truncates and overwrites `part_path` cleanly from byte 0.
/// - `416 Range Not Satisfiable`: removes the corrupt `part_path` and retries
///   once from byte 0.
/// - Never deletes `final_path` or `part_path` on error/cancel so a subsequent
///   retry can resume cleanly.
#[allow(clippy::too_many_arguments)]
async fn download_single_track(
    client: &reqwest::Client,
    track: &AudiobookTrackDownloadInput,
    final_path: &Path,
    part_path: &Path,
    cancel_flag: &AtomicBool,
    transfer_id: &str,
    book_id: &str,
    chapters_completed: u32,
    total_chapters: u32,
    base_bytes_downloaded: u64,
    total_bytes: &mut u64,
    progress: &mut impl AudiobookProgressSink,
) -> Result<u64, AudiobookDownloadError> {
    let mut existing_len = std::fs::metadata(part_path).ok().map(|meta| meta.len()).unwrap_or(0);
    let mut retried_after_416 = false;

    let (response, is_partial, start_offset) = loop {
        if cancel_flag.load(Ordering::SeqCst) {
            return Err(AudiobookDownloadError::cancelled());
        }

        let mut request = client.get(&track.remote_url);
        if existing_len > 0 {
            request = request.header(reqwest::header::RANGE, format!("bytes={existing_len}-"));
        }

        let response = request
            .send()
            .await
            .map_err(|err| AudiobookDownloadError::network(format!("chapter request failed: {err}")))?;

        let status = response.status();
        if status == reqwest::StatusCode::RANGE_NOT_SATISFIABLE
            && existing_len > 0
            && !retried_after_416
        {
            let _ = std::fs::remove_file(part_path);
            existing_len = 0;
            retried_after_416 = true;
            continue;
        }

        if !status.is_success() {
            return Err(AudiobookDownloadError::http(status.as_u16()));
        }

        let is_partial = existing_len > 0 && status == reqwest::StatusCode::PARTIAL_CONTENT;
        let start_offset = if is_partial { existing_len } else { 0 };
        let declared_chapter_total = if is_partial {
            response
                .headers()
                .get(reqwest::header::CONTENT_RANGE)
                .and_then(|val| val.to_str().ok())
                .and_then(parse_content_range_total)
                .or_else(|| {
                    response.content_length().map(|len| start_offset.saturating_add(len))
                })
        } else {
            response.content_length()
        };

        if declared_chapter_total.is_some_and(|len| len > MAX_AUDIOBOOK_TRACK_BYTES) {
            return Err(AudiobookDownloadError::too_large(MAX_AUDIOBOOK_TRACK_BYTES));
        }
        if let Some(chapter_total) = declared_chapter_total {
            let projected_total = base_bytes_downloaded.saturating_add(chapter_total);
            if projected_total > *total_bytes {
                *total_bytes = projected_total;
            }
        }

        break (response, is_partial, start_offset);
    };

    let mut file = if is_partial {
        std::fs::OpenOptions::new().create(true).append(true).open(part_path)
    } else {
        std::fs::File::create(part_path)
    }
    .map_err(|err| AudiobookDownloadError::bad_path(format!("failed to open chapter file: {err}")))?;

    let mut stream = response.bytes_stream();
    let mut chapter_bytes: u64 = start_offset;
    let mut last_emit = Instant::now();
    let mut last_emitted_bytes: u64 = base_bytes_downloaded.saturating_add(chapter_bytes);
    let mut failed: Option<AudiobookDownloadError> = None;
    let mut was_cancelled = false;

    while let Some(chunk) = stream.next().await {
        if cancel_flag.load(Ordering::SeqCst) {
            was_cancelled = true;
            break;
        }
        let chunk = match chunk {
            Ok(chunk) => chunk,
            Err(err) => {
                failed = Some(AudiobookDownloadError::network(format!(
                    "chapter stream failed: {err}"
                )));
                break;
            }
        };
        let bytes = chunk.as_ref();
        if chapter_bytes.saturating_add(bytes.len() as u64) > MAX_AUDIOBOOK_TRACK_BYTES {
            failed = Some(AudiobookDownloadError::too_large(MAX_AUDIOBOOK_TRACK_BYTES));
            break;
        }
        if let Err(err) = file.write_all(bytes) {
            failed =
                Some(AudiobookDownloadError::bad_path(format!("failed to write chapter: {err}")));
            break;
        }
        chapter_bytes = chapter_bytes.saturating_add(bytes.len() as u64);
        let current_downloaded = base_bytes_downloaded.saturating_add(chapter_bytes);
        if current_downloaded > *total_bytes {
            *total_bytes = current_downloaded;
        }
        if should_emit(
            last_emit.elapsed().as_millis(),
            current_downloaded.saturating_sub(last_emitted_bytes),
        ) {
            last_emit = Instant::now();
            last_emitted_bytes = current_downloaded;
            emit_progress(
                progress,
                transfer_id,
                book_id,
                chapters_completed,
                total_chapters,
                current_downloaded,
                *total_bytes,
                PHASE_PROGRESS,
            );
        }
    }

    if let Err(err) = file.flush() {
        if failed.is_none() && !was_cancelled {
            failed =
                Some(AudiobookDownloadError::bad_path(format!("failed to flush chapter: {err}")));
        }
    }
    drop(file); // Windows: close handle before rename

    if was_cancelled {
        return Err(AudiobookDownloadError::cancelled());
    }
    if let Some(err) = failed {
        return Err(err);
    }

    if final_path.exists() {
        let _ = std::fs::remove_file(final_path);
    }
    std::fs::rename(part_path, final_path)
        .map_err(|err| AudiobookDownloadError::bad_path(format!("failed to finalize chapter: {err}")))?;

    Ok(chapter_bytes)
}

/// The transfer itself, after the HTTPS gate: register, create the book dir,
/// skip already-completed chapters, stream each remaining chapter sequentially
/// with HTTP Range resume, fetch the optional cover, emit terminal event
/// exactly once. Split out so tests can drive it against loopback HTTP.
async fn perform_audiobook_transfer(
    client: &reqwest::Client,
    app_data_dir: &Path,
    input: &DownloadAudiobookInput,
    progress: &mut impl AudiobookProgressSink,
) -> Result<DownloadAudiobookResult, AudiobookDownloadError> {
    if input.book_id.trim().is_empty() {
        return Err(AudiobookDownloadError::invalid("bookId must not be empty"));
    }
    if input.tracks.is_empty() {
        return Err(AudiobookDownloadError::invalid("audiobook has no tracks to download"));
    }

    let transfer_id = normalize_transfer_id(&input.transfer_id);
    let book_id = input.book_id.trim().to_string();
    let dir = audiobook_download_dir(app_data_dir, &book_id);
    let cancel_flag = super::download::register_transfer(&input.transfer_id);
    let _guard = TransferGuard { transfer_id: input.transfer_id.clone() };

    let total_chapters = input.tracks.len() as u32;
    let mut total_bytes: u64 = input.tracks.iter().map(|track| track.byte_size).sum::<u64>();

    if let Err(err) = std::fs::create_dir_all(&dir) {
        emit_progress(
            progress,
            &transfer_id,
            &book_id,
            0,
            total_chapters,
            0,
            total_bytes,
            PHASE_FAILED,
        );
        return Err(AudiobookDownloadError::bad_path(format!(
            "failed to prepare the audiobook directory: {err}"
        )));
    }

    // Pre-scan already-completed chapters so retries preserve finished files
    // and report accurate initial progress.
    let mut bytes_downloaded: u64 = 0;
    let mut chapters_completed: u32 = 0;
    for track in &input.tracks {
        let final_path = dir.join(track_file_name(track.index as usize));
        if let Ok(meta) = std::fs::metadata(&final_path) {
            if meta.is_file() && meta.len() > 0 {
                chapters_completed += 1;
                bytes_downloaded = bytes_downloaded.saturating_add(meta.len());
                if track.byte_size == 0 {
                    total_bytes = total_bytes.saturating_add(meta.len());
                }
            }
        }
    }
    if bytes_downloaded > total_bytes {
        total_bytes = bytes_downloaded;
    }

    emit_progress(
        progress,
        &transfer_id,
        &book_id,
        chapters_completed,
        total_chapters,
        bytes_downloaded,
        total_bytes,
        PHASE_PROGRESS,
    );

    let mut downloaded_tracks: Vec<DownloadedAudiobookTrack> =
        Vec::with_capacity(input.tracks.len());
    for track in &input.tracks {
        if cancel_flag.load(Ordering::SeqCst) {
            emit_progress(
                progress,
                &transfer_id,
                &book_id,
                chapters_completed,
                total_chapters,
                bytes_downloaded,
                total_bytes,
                PHASE_CANCELLED,
            );
            return Err(AudiobookDownloadError::cancelled());
        }

        let final_path = dir.join(track_file_name(track.index as usize));
        if let Ok(meta) = std::fs::metadata(&final_path) {
            if meta.is_file() && meta.len() > 0 {
                downloaded_tracks.push(DownloadedAudiobookTrack {
                    index: track.index,
                    local_path: final_path.to_string_lossy().to_string(),
                    bytes: meta.len(),
                });
                continue;
            }
        }

        let part_path = track_part_path(&final_path);
        match download_single_track(
            client,
            track,
            &final_path,
            &part_path,
            &cancel_flag,
            &transfer_id,
            &book_id,
            chapters_completed,
            total_chapters,
            bytes_downloaded,
            &mut total_bytes,
            progress,
        )
        .await
        {
            Ok(chapter_bytes) => {
                bytes_downloaded = bytes_downloaded.saturating_add(chapter_bytes);
                if bytes_downloaded > total_bytes {
                    total_bytes = bytes_downloaded;
                }
                chapters_completed += 1;
                downloaded_tracks.push(DownloadedAudiobookTrack {
                    index: track.index,
                    local_path: final_path.to_string_lossy().to_string(),
                    bytes: chapter_bytes,
                });
                emit_progress(
                    progress,
                    &transfer_id,
                    &book_id,
                    chapters_completed,
                    total_chapters,
                    bytes_downloaded,
                    total_bytes,
                    PHASE_PROGRESS,
                );
            }
            Err(err) => {
                let phase =
                    if err.code == ERR_CANCELLED { PHASE_CANCELLED } else { PHASE_FAILED };
                emit_progress(
                    progress,
                    &transfer_id,
                    &book_id,
                    chapters_completed,
                    total_chapters,
                    bytes_downloaded,
                    total_bytes,
                    phase,
                );
                return Err(err);
            }
        }
    }

    let cover_path =
        match input.cover_url.as_deref().map(str::trim).filter(|value| !value.is_empty()) {
            Some(cover_url) => download_cover(client, &dir, cover_url).await,
            None => None,
        };

    emit_progress(
        progress,
        &transfer_id,
        &book_id,
        chapters_completed,
        total_chapters,
        bytes_downloaded,
        total_bytes,
        PHASE_COMPLETED,
    );

    Ok(DownloadAudiobookResult {
        book_id,
        directory: dir.to_string_lossy().to_string(),
        chapters_completed,
        total_chapters,
        bytes_downloaded,
        total_bytes,
        tracks: downloaded_tracks,
        cover_path,
    })
}

async fn perform_audiobook_download(
    client: &reqwest::Client,
    app_data_dir: &Path,
    input: &DownloadAudiobookInput,
    progress: &mut impl AudiobookProgressSink,
) -> Result<DownloadAudiobookResult, AudiobookDownloadError> {
    if input.book_id.trim().is_empty() {
        return Err(AudiobookDownloadError::invalid("bookId must not be empty"));
    }
    if input.tracks.is_empty() {
        return Err(AudiobookDownloadError::invalid("audiobook has no tracks to download"));
    }
    for track in &input.tracks {
        require_https(&track.remote_url)?;
    }
    if let Some(cover) = input.cover_url.as_deref().map(str::trim).filter(|value| !value.is_empty())
    {
        if !cover.starts_with("https://") {
            return Err(AudiobookDownloadError::invalid("cover URL must be https"));
        }
    }
    perform_audiobook_transfer(client, app_data_dir, input, progress).await
}

async fn perform_chapter_transfer(
    client: &reqwest::Client,
    app_data_dir: &Path,
    input: &DownloadAudiobookChapterInput,
    progress: &mut impl AudiobookProgressSink,
) -> Result<DownloadedAudiobookTrack, AudiobookDownloadError> {
    if input.book_id.trim().is_empty() {
        return Err(AudiobookDownloadError::invalid("bookId must not be empty"));
    }
    let transfer_id = normalize_transfer_id(&input.transfer_id);
    let book_id = input.book_id.trim().to_string();
    let dir = audiobook_download_dir(app_data_dir, &book_id);
    let cancel_flag = super::download::register_transfer(&input.transfer_id);
    let _guard = TransferGuard { transfer_id: input.transfer_id.clone() };

    let mut total_bytes = input.track.byte_size;
    if let Err(err) = std::fs::create_dir_all(&dir) {
        emit_progress(progress, &transfer_id, &book_id, 0, 1, 0, total_bytes, PHASE_FAILED);
        return Err(AudiobookDownloadError::bad_path(format!(
            "failed to prepare the audiobook directory: {err}"
        )));
    }

    let final_path = dir.join(track_file_name(input.track.index as usize));
    if let Ok(meta) = std::fs::metadata(&final_path) {
        if meta.is_file() && meta.len() > 0 {
            let bytes = meta.len();
            let final_total = total_bytes.max(bytes);
            emit_progress(progress, &transfer_id, &book_id, 1, 1, bytes, final_total, PHASE_COMPLETED);
            return Ok(DownloadedAudiobookTrack {
                index: input.track.index,
                local_path: final_path.to_string_lossy().to_string(),
                bytes,
            });
        }
    }

    emit_progress(progress, &transfer_id, &book_id, 0, 1, 0, total_bytes, PHASE_PROGRESS);

    let part_path = track_part_path(&final_path);
    match download_single_track(
        client,
        &input.track,
        &final_path,
        &part_path,
        &cancel_flag,
        &transfer_id,
        &book_id,
        0,
        1,
        0,
        &mut total_bytes,
        progress,
    )
    .await
    {
        Ok(chapter_bytes) => {
            if chapter_bytes > total_bytes {
                total_bytes = chapter_bytes;
            }
            emit_progress(
                progress,
                &transfer_id,
                &book_id,
                1,
                1,
                chapter_bytes,
                total_bytes,
                PHASE_COMPLETED,
            );
            Ok(DownloadedAudiobookTrack {
                index: input.track.index,
                local_path: final_path.to_string_lossy().to_string(),
                bytes: chapter_bytes,
            })
        }
        Err(err) => {
            let phase = if err.code == ERR_CANCELLED { PHASE_CANCELLED } else { PHASE_FAILED };
            emit_progress(progress, &transfer_id, &book_id, 0, 1, 0, total_bytes, phase);
            Err(err)
        }
    }
}

async fn perform_chapter_download(
    client: &reqwest::Client,
    app_data_dir: &Path,
    input: &DownloadAudiobookChapterInput,
    progress: &mut impl AudiobookProgressSink,
) -> Result<DownloadedAudiobookTrack, AudiobookDownloadError> {
    if input.book_id.trim().is_empty() {
        return Err(AudiobookDownloadError::invalid("bookId must not be empty"));
    }
    require_https(&input.track.remote_url)?;
    perform_chapter_transfer(client, app_data_dir, input, progress).await
}

fn remove_file_if_present(path: &Path) -> (u32, u64) {
    match std::fs::metadata(path) {
        Ok(meta) if meta.is_file() => {
            let len = meta.len();
            if std::fs::remove_file(path).is_ok() {
                (1, len)
            } else {
                (0, 0)
            }
        }
        _ => (0, 0),
    }
}

fn remove_track_files(dir: &Path, track_index: usize, local_path: &str) -> (u32, u64) {
    let mut removed = 0u32;
    let mut freed = 0u64;

    if !local_path.trim().is_empty() {
        let stored = PathBuf::from(local_path);
        let (r, f) = remove_file_if_present(&stored);
        removed += r;
        freed = freed.saturating_add(f);
        let stored_part = PathBuf::from(format!("{local_path}.part"));
        let (r, f) = remove_file_if_present(&stored_part);
        removed += r;
        freed = freed.saturating_add(f);
    }

    let expected = dir.join(track_file_name(track_index));
    let (r, f) = remove_file_if_present(&expected);
    removed += r;
    freed = freed.saturating_add(f);
    let expected_part = track_part_path(&expected);
    let (r, f) = remove_file_if_present(&expected_part);
    removed += r;
    freed = freed.saturating_add(f);

    (removed, freed)
}

/// Removes all local audio files (and `.part` files) for a streaming-capable
/// audiobook while keeping the book in the library and preserving `remoteUrl`
/// on every track.
pub(crate) fn remove_offline_audio_internal(
    app_data_dir: &Path,
    repository: &mut LibraryRepository,
    book_id: &str,
) -> Result<RemoveOfflineAudioResult, AudiobookDownloadError> {
    let book_id = book_id.trim();
    if book_id.is_empty() {
        return Err(AudiobookDownloadError::invalid("bookId must not be empty"));
    }
    let dir = audiobook_download_dir(app_data_dir, book_id);
    let tracks = repository
        .get_audiobook_tracks(book_id)
        .map_err(|err| AudiobookDownloadError::bad_path(format!("failed to load tracks: {err}")))?;

    let mut removed_files = 0u32;
    let mut bytes_freed = 0u64;
    let mut updated_tracks = Vec::with_capacity(tracks.len());
    let mut any_track_cleared = false;

    for track in tracks {
        let has_remote = track
            .remote_url
            .as_deref()
            .map(str::trim)
            .is_some_and(|url| !url.is_empty());
        if has_remote {
            let (r, f) = remove_track_files(&dir, track.track_index.max(0) as usize, &track.local_path);
            removed_files += r;
            bytes_freed = bytes_freed.saturating_add(f);
            if !track.local_path.is_empty() {
                any_track_cleared = true;
            }
            updated_tracks.push(AudiobookTrackInput {
                track_index: track.track_index,
                title: track.title,
                local_path: String::new(),
                remote_url: track.remote_url,
                start_ms: track.start_ms,
                duration_ms: track.duration_ms,
                byte_size: track.byte_size,
            });
        } else {
            updated_tracks.push(AudiobookTrackInput {
                track_index: track.track_index,
                title: track.title,
                local_path: track.local_path,
                remote_url: track.remote_url,
                start_ms: track.start_ms,
                duration_ms: track.duration_ms,
                byte_size: track.byte_size,
            });
        }
    }

    if any_track_cleared {
        repository
            .save_audiobook_tracks(book_id, updated_tracks)
            .map_err(|err| AudiobookDownloadError::bad_path(format!("failed to update tracks: {err}")))?;
    }

    if dir.exists() {
        if let Ok(mut entries) = std::fs::read_dir(&dir) {
            if entries.next().is_none() {
                let _ = std::fs::remove_dir(&dir);
            }
        }
    }

    Ok(RemoveOfflineAudioResult {
        book_id: book_id.to_string(),
        removed_files,
        bytes_freed,
    })
}

/// Removes the local audio file (and any `.part` file) for a single chapter
/// while keeping the book in the library and preserving `remoteUrl`.
pub(crate) fn delete_chapter_download_internal(
    app_data_dir: &Path,
    repository: &mut LibraryRepository,
    book_id: &str,
    track_index: u32,
) -> Result<RemoveOfflineAudioResult, AudiobookDownloadError> {
    let book_id = book_id.trim();
    if book_id.is_empty() {
        return Err(AudiobookDownloadError::invalid("bookId must not be empty"));
    }
    let dir = audiobook_download_dir(app_data_dir, book_id);
    let tracks = repository
        .get_audiobook_tracks(book_id)
        .map_err(|err| AudiobookDownloadError::bad_path(format!("failed to load tracks: {err}")))?;

    let mut removed_files = 0u32;
    let mut bytes_freed = 0u64;
    let mut updated_tracks = Vec::with_capacity(tracks.len());
    let mut any_track_cleared = false;

    for track in tracks {
        let is_target = track.track_index == track_index as i64;
        let has_remote = track
            .remote_url
            .as_deref()
            .map(str::trim)
            .is_some_and(|url| !url.is_empty());
        if is_target && has_remote {
            let (r, f) = remove_track_files(&dir, track_index as usize, &track.local_path);
            removed_files += r;
            bytes_freed = bytes_freed.saturating_add(f);
            if !track.local_path.is_empty() {
                any_track_cleared = true;
            }
            updated_tracks.push(AudiobookTrackInput {
                track_index: track.track_index,
                title: track.title,
                local_path: String::new(),
                remote_url: track.remote_url,
                start_ms: track.start_ms,
                duration_ms: track.duration_ms,
                byte_size: track.byte_size,
            });
        } else {
            updated_tracks.push(AudiobookTrackInput {
                track_index: track.track_index,
                title: track.title,
                local_path: track.local_path,
                remote_url: track.remote_url,
                start_ms: track.start_ms,
                duration_ms: track.duration_ms,
                byte_size: track.byte_size,
            });
        }
    }

    if any_track_cleared {
        repository
            .save_audiobook_tracks(book_id, updated_tracks)
            .map_err(|err| AudiobookDownloadError::bad_path(format!("failed to update tracks: {err}")))?;
    }

    if dir.exists() {
        if let Ok(mut entries) = std::fs::read_dir(&dir) {
            if entries.next().is_none() {
                let _ = std::fs::remove_dir(&dir);
            }
        }
    }

    Ok(RemoveOfflineAudioResult {
        book_id: book_id.to_string(),
        removed_files,
        bytes_freed,
    })
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn downloadAudiobook(
    app: tauri::AppHandle,
    payload: DownloadAudiobookInput,
) -> Result<DownloadAudiobookResult, CommandError> {
    let app_data_dir = app
        .path()
        .app_data_dir()
        .map_err(|err| CommandError::coded(ERR_BAD_PATH, format!("no app data dir: {err}")))?;
    let mut progress =
        TauriAudiobookProgressSink::new(app, payload.transfer_id.clone(), payload.book_id.clone());
    perform_audiobook_download(&download_client(), &app_data_dir, &payload, &mut progress)
        .await
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn downloadAudiobookChapter(
    app: tauri::AppHandle,
    payload: DownloadAudiobookChapterInput,
) -> Result<DownloadedAudiobookTrack, CommandError> {
    let app_data_dir = app
        .path()
        .app_data_dir()
        .map_err(|err| CommandError::coded(ERR_BAD_PATH, format!("no app data dir: {err}")))?;
    let mut progress =
        TauriAudiobookProgressSink::new(app, payload.transfer_id.clone(), payload.book_id.clone());
    perform_chapter_download(&download_client(), &app_data_dir, &payload, &mut progress)
        .await
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn removeOfflineAudio(
    app: tauri::AppHandle,
    state: tauri::State<'_, crate::state::AppState>,
    book_id: String,
) -> Result<RemoveOfflineAudioResult, CommandError> {
    let app_data_dir = app
        .path()
        .app_data_dir()
        .map_err(|err| CommandError::coded(ERR_BAD_PATH, format!("no app data dir: {err}")))?;
    let mut repository = lock_repository(&state)?;
    remove_offline_audio_internal(&app_data_dir, &mut repository, &book_id)
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn deleteChapterDownload(
    app: tauri::AppHandle,
    state: tauri::State<'_, crate::state::AppState>,
    book_id: String,
    track_index: u32,
) -> Result<RemoveOfflineAudioResult, CommandError> {
    let app_data_dir = app
        .path()
        .app_data_dir()
        .map_err(|err| CommandError::coded(ERR_BAD_PATH, format!("no app data dir: {err}")))?;
    let mut repository = lock_repository(&state)?;
    delete_chapter_download_internal(&app_data_dir, &mut repository, &book_id, track_index)
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))
}

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub fn cancelAudiobookDownload(transfer_id: String) -> Result<bool, CommandError> {
    Ok(super::download::cancel_transfer(&transfer_id))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn track_file_names_are_contiguous_three_digit_mp3s() {
        assert_eq!(track_file_name(0), "001.mp3");
        assert_eq!(track_file_name(1), "002.mp3");
        assert_eq!(track_file_name(9), "010.mp3");
        assert_eq!(track_file_name(999), "1000.mp3");
    }

    #[test]
    fn audiobook_dir_is_sanitized_under_books_dir() {
        let root = std::env::temp_dir().join("nexo-audiobook-dir-test");
        let dir = audiobook_download_dir(&root, "librivox:../123");
        assert!(dir.starts_with(resolved_books_dir(&root).join("audiobooks")));
        let leaf = dir.file_name().and_then(|name| name.to_str()).unwrap_or("");
        assert!(!leaf.contains(':') && !leaf.contains(".."));
    }

    #[test]
    fn rejects_non_https_before_any_io() {
        let input = DownloadAudiobookInput {
            transfer_id: "t1".to_string(),
            book_id: "book-1".to_string(),
            tracks: vec![AudiobookTrackDownloadInput {
                index: 0,
                remote_url: "http://example.org/001.mp3".to_string(),
                byte_size: 10,
            }],
            cover_url: None,
            preserve_existing: false,
        };
        let root = std::env::temp_dir().join("nexo-audiobook-https-test");
        let err = tauri::async_runtime::block_on(async {
            perform_audiobook_download(&download_client(), &root, &input, &mut NoopSink)
                .await
                .expect_err("http must be rejected")
        });
        assert_eq!(err.code, ERR_INVALID_INPUT);
        assert!(!root.join("audiobooks").exists());
    }

    #[test]
    fn fraction_prefers_bytes_and_falls_back_to_chapters() {
        assert!((fraction_of(50, 100, 1, 4) - 0.5).abs() < f64::EPSILON);
        assert!((fraction_of(50, 0, 1, 4) - 0.25).abs() < f64::EPSILON);
        assert_eq!(fraction_of(0, 0, 0, 0), 0.0);
    }

    struct NoopSink;

    impl AudiobookProgressSink for NoopSink {
        fn emit(&mut self, _payload: AudiobookDownloadProgressPayload) {}
    }

    #[derive(Default)]
    struct RecordingSink {
        events: Vec<AudiobookDownloadProgressPayload>,
    }

    impl AudiobookProgressSink for RecordingSink {
        fn emit(&mut self, payload: AudiobookDownloadProgressPayload) {
            self.events.push(payload);
        }
    }

    struct CannedResponse {
        raw: Vec<u8>,
        /// If true, abruptly closes the socket right after sending `raw`
        /// (used to simulate mid-stream network drops with a larger Content-Length).
        truncate: bool,
    }

    struct LoopbackServer {
        port: u16,
        requests: std::sync::Arc<std::sync::Mutex<Vec<String>>>,
        stop: std::sync::Arc<AtomicBool>,
        handle: Option<std::thread::JoinHandle<()>>,
    }

    impl LoopbackServer {
        fn start(responses: Vec<CannedResponse>) -> Self {
            use std::io::Read;
            use std::net::TcpListener;
            use std::sync::{Arc, Mutex};
            use std::time::Duration;

            let listener = TcpListener::bind("127.0.0.1:0").expect("bind loopback");
            listener.set_nonblocking(true).expect("nonblocking");
            let port = listener.local_addr().expect("local_addr").port();
            let requests = Arc::new(Mutex::new(Vec::new()));
            let stop = Arc::new(AtomicBool::new(false));

            let reqs_bg = Arc::clone(&requests);
            let stop_bg = Arc::clone(&stop);
            let handle = std::thread::spawn(move || {
                let mut queue = std::collections::VecDeque::from(responses);
                let deadline = Instant::now() + Duration::from_secs(10);
                while !stop_bg.load(Ordering::SeqCst) && Instant::now() < deadline {
                    if queue.is_empty() {
                        break;
                    }
                    match listener.accept() {
                        Ok((mut stream, _)) => {
                            let _ = stream.set_nonblocking(false);
                            let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
                            let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));

                            let mut head = Vec::new();
                            let mut buf = [0u8; 1024];
                            while let Ok(n) = stream.read(&mut buf) {
                                if n == 0 {
                                    break;
                                }
                                head.extend_from_slice(&buf[..n]);
                                if head.windows(4).any(|w| w == b"\r\n\r\n") || head.len() >= 8192
                                {
                                    break;
                                }
                            }
                            if let Ok(mut guard) = reqs_bg.lock() {
                                guard.push(String::from_utf8_lossy(&head).to_string());
                            }
                            if let Some(resp) = queue.pop_front() {
                                let _ = stream.write_all(&resp.raw);
                                let _ = stream.flush();
                                if !resp.truncate {
                                    let _ = stream.shutdown(std::net::Shutdown::Both);
                                }
                            }
                        }
                        Err(err) if err.kind() == std::io::ErrorKind::WouldBlock => {
                            std::thread::sleep(Duration::from_millis(5));
                        }
                        Err(_) => break,
                    }
                }
            });

            Self { port, requests, stop, handle: Some(handle) }
        }

        fn url(&self, path: &str) -> String {
            format!("http://127.0.0.1:{}{path}", self.port)
        }

        fn recorded_requests(&self) -> Vec<String> {
            self.requests.lock().unwrap_or_else(|p| p.into_inner()).clone()
        }
    }

    impl Drop for LoopbackServer {
        fn drop(&mut self) {
            self.stop.store(true, Ordering::SeqCst);
            if let Some(handle) = self.handle.take() {
                let _ = handle.join();
            }
        }
    }

    fn http_response(status_line: &str, headers: &[(&str, String)], body: &[u8]) -> CannedResponse {
        let mut raw = format!("HTTP/1.1 {status_line}\r\nConnection: close\r\n");
        for (k, v) in headers {
            raw.push_str(&format!("{k}: {v}\r\n"));
        }
        raw.push_str("\r\n");
        let mut bytes = raw.into_bytes();
        bytes.extend_from_slice(body);
        CannedResponse { raw: bytes, truncate: false }
    }

    fn loopback_client() -> reqwest::Client {
        reqwest::Client::builder()
            .connect_timeout(std::time::Duration::from_secs(5))
            .read_timeout(std::time::Duration::from_secs(5))
            .build()
            .expect("client")
    }

    #[test]
    fn resume_206_partial_content_appends_to_part_and_reports_total() {
        let temp = tempfile::tempdir().expect("tempdir");
        let book_id = "book-resume-206";
        let dir = audiobook_download_dir(temp.path(), book_id);
        std::fs::create_dir_all(&dir).expect("mkdir");
        let part1 = b"HEAD";
        let part2 = b"_TAIL_BYTES";
        let full: Vec<u8> = [part1.as_slice(), part2.as_slice()].concat();
        std::fs::write(dir.join("001.mp3.part"), part1).expect("seed part");

        let server = LoopbackServer::start(vec![http_response(
            "206 Partial Content",
            &[
                ("Content-Length", part2.len().to_string()),
                ("Content-Range", format!("bytes {}-{}/{}", part1.len(), full.len() - 1, full.len())),
            ],
            part2,
        )]);

        let input = DownloadAudiobookChapterInput {
            transfer_id: "t-206".to_string(),
            book_id: book_id.to_string(),
            track: AudiobookTrackDownloadInput {
                index: 0,
                remote_url: server.url("/001.mp3"),
                byte_size: full.len() as u64,
            },
        };
        let mut sink = RecordingSink::default();
        let result = tauri::async_runtime::block_on(perform_chapter_transfer(
            &loopback_client(),
            temp.path(),
            &input,
            &mut sink,
        ))
        .expect("206 resume should succeed");

        assert_eq!(result.bytes, full.len() as u64);
        assert_eq!(std::fs::read(dir.join("001.mp3")).expect("read final"), full);
        assert!(!dir.join("001.mp3.part").exists());

        let reqs = server.recorded_requests();
        assert_eq!(reqs.len(), 1);
        assert!(
            reqs[0].to_ascii_lowercase().contains("range: bytes=4-"),
            "expected Range header, got: {}",
            reqs[0]
        );
        let last = sink.events.last().expect("progress event");
        assert_eq!(last.phase, PHASE_COMPLETED);
        assert_eq!(last.bytes_downloaded, full.len() as u64);
        assert_eq!(last.total_bytes, full.len() as u64);
    }

    #[test]
    fn resume_200_ok_fallback_overwrites_part_from_zero() {
        let temp = tempfile::tempdir().expect("tempdir");
        let book_id = "book-fallback-200";
        let dir = audiobook_download_dir(temp.path(), book_id);
        std::fs::create_dir_all(&dir).expect("mkdir");
        std::fs::write(dir.join("001.mp3.part"), b"STALE_PART_DATA").expect("seed part");

        let full = b"FRESH_FULL_BODY";
        let server = LoopbackServer::start(vec![http_response(
            "200 OK",
            &[("Content-Length", full.len().to_string())],
            full,
        )]);

        let input = DownloadAudiobookChapterInput {
            transfer_id: "t-200".to_string(),
            book_id: book_id.to_string(),
            track: AudiobookTrackDownloadInput {
                index: 0,
                remote_url: server.url("/001.mp3"),
                byte_size: full.len() as u64,
            },
        };
        let result = tauri::async_runtime::block_on(perform_chapter_transfer(
            &loopback_client(),
            temp.path(),
            &input,
            &mut NoopSink,
        ))
        .expect("200 fallback should succeed");

        assert_eq!(result.bytes, full.len() as u64);
        assert_eq!(std::fs::read(dir.join("001.mp3")).expect("read final"), full);
    }

    #[test]
    fn resume_416_range_not_satisfiable_deletes_part_and_retries_once() {
        let temp = tempfile::tempdir().expect("tempdir");
        let book_id = "book-retry-416";
        let dir = audiobook_download_dir(temp.path(), book_id);
        std::fs::create_dir_all(&dir).expect("mkdir");
        std::fs::write(dir.join("001.mp3.part"), b"CORRUPT_OVERSIZED_PART_DATA").expect("seed part");

        let full = b"CLEAN_BODY";
        let server = LoopbackServer::start(vec![
            http_response("416 Range Not Satisfiable", &[("Content-Length", "0".to_string())], b""),
            http_response("200 OK", &[("Content-Length", full.len().to_string())], full),
        ]);

        let input = DownloadAudiobookChapterInput {
            transfer_id: "t-416".to_string(),
            book_id: book_id.to_string(),
            track: AudiobookTrackDownloadInput {
                index: 0,
                remote_url: server.url("/001.mp3"),
                byte_size: full.len() as u64,
            },
        };
        let result = tauri::async_runtime::block_on(perform_chapter_transfer(
            &loopback_client(),
            temp.path(),
            &input,
            &mut NoopSink,
        ))
        .expect("416 retry should succeed");

        assert_eq!(result.bytes, full.len() as u64);
        assert_eq!(std::fs::read(dir.join("001.mp3")).expect("read final"), full);

        let reqs = server.recorded_requests();
        assert_eq!(reqs.len(), 2);
        assert!(reqs[0].to_ascii_lowercase().contains("range: bytes=27-"));
        assert!(!reqs[1].to_ascii_lowercase().contains("range:"));
    }

    #[test]
    fn multi_chapter_resume_after_chapter_2_failure_skips_chapter_1_and_resumes_chapter_2() {
        let temp = tempfile::tempdir().expect("tempdir");
        let book_id = "book-multi-resume";
        let ch1 = b"CHAPTER_ONE_AUDIO";
        let ch2_part1 = b"CH2_FIRST";
        let ch2_part2 = b"_SECOND";
        let ch2_full: Vec<u8> = [ch2_part1.as_slice(), ch2_part2.as_slice()].concat();

        // Attempt 1: chapter 1 succeeds (200 OK), chapter 2 sends partial bytes then drops socket.
        let mut ch2_truncated = http_response(
            "200 OK",
            &[("Content-Length", ch2_full.len().to_string())],
            ch2_part1,
        );
        ch2_truncated.truncate = true;

        let server1 = LoopbackServer::start(vec![
            http_response("200 OK", &[("Content-Length", ch1.len().to_string())], ch1),
            ch2_truncated,
        ]);

        let input1 = DownloadAudiobookInput {
            transfer_id: "t-multi-1".to_string(),
            book_id: book_id.to_string(),
            tracks: vec![
                AudiobookTrackDownloadInput {
                    index: 0,
                    remote_url: server1.url("/001.mp3"),
                    byte_size: ch1.len() as u64,
                },
                AudiobookTrackDownloadInput {
                    index: 1,
                    remote_url: server1.url("/002.mp3"),
                    byte_size: ch2_full.len() as u64,
                },
            ],
            cover_url: None,
            preserve_existing: false,
        };

        let first_err = tauri::async_runtime::block_on(perform_audiobook_transfer(
            &loopback_client(),
            temp.path(),
            &input1,
            &mut NoopSink,
        ))
        .expect_err("truncated chapter 2 must fail");
        assert_eq!(first_err.code, ERR_NETWORK);

        let dir = audiobook_download_dir(temp.path(), book_id);
        assert_eq!(std::fs::read(dir.join("001.mp3")).expect("ch1 preserved"), ch1);
        assert_eq!(std::fs::read(dir.join("002.mp3.part")).expect("ch2 part preserved"), ch2_part1);
        assert!(!dir.join("002.mp3").exists());

        // Attempt 2: server ONLY expects 1 request (for chapter 2 with Range)!
        let server2 = LoopbackServer::start(vec![http_response(
            "206 Partial Content",
            &[
                ("Content-Length", ch2_part2.len().to_string()),
                (
                    "Content-Range",
                    format!(
                        "bytes {}-{}/{}",
                        ch2_part1.len(),
                        ch2_full.len() - 1,
                        ch2_full.len()
                    ),
                ),
            ],
            ch2_part2,
        )]);

        let input2 = DownloadAudiobookInput {
            transfer_id: "t-multi-2".to_string(),
            book_id: book_id.to_string(),
            tracks: vec![
                AudiobookTrackDownloadInput {
                    index: 0,
                    remote_url: server2.url("/001.mp3"),
                    byte_size: ch1.len() as u64,
                },
                AudiobookTrackDownloadInput {
                    index: 1,
                    remote_url: server2.url("/002.mp3"),
                    byte_size: ch2_full.len() as u64,
                },
            ],
            cover_url: None,
            preserve_existing: false,
        };

        let result = tauri::async_runtime::block_on(perform_audiobook_transfer(
            &loopback_client(),
            temp.path(),
            &input2,
            &mut NoopSink,
        ))
        .expect("retry should complete");

        assert_eq!(result.chapters_completed, 2);
        assert_eq!(std::fs::read(dir.join("001.mp3")).expect("ch1 intact"), ch1);
        assert_eq!(std::fs::read(dir.join("002.mp3")).expect("ch2 assembled"), ch2_full);
        assert!(!dir.join("002.mp3.part").exists());

        let reqs2 = server2.recorded_requests();
        assert_eq!(reqs2.len(), 1, "chapter 1 must NOT be re-downloaded");
        assert!(reqs2[0].starts_with("GET /002.mp3 "));
        assert!(reqs2[0].to_ascii_lowercase().contains("range: bytes=9-"));
    }

    #[test]
    fn remove_offline_audio_and_delete_chapter_download_preserve_book_and_remote_url() {
        let temp = tempfile::tempdir().expect("tempdir");
        let book_id = "book-stream-keep";
        let dir = audiobook_download_dir(temp.path(), book_id);
        std::fs::create_dir_all(&dir).expect("mkdir");
        let p0 = dir.join("001.mp3");
        let p1 = dir.join("002.mp3");
        std::fs::write(&p0, b"AUDIO_ZERO").expect("write 001");
        std::fs::write(&p1, b"AUDIO_ONE_LONGER").expect("write 002");

        let mut repo = crate::repository::tests::new_repository();
        let _ = repo.connection().execute(
            "ALTER TABLE audiobook_tracks ADD COLUMN start_ms INTEGER NOT NULL DEFAULT 0",
            [],
        );
        crate::repository::tests::insert_book(&repo, book_id, &dir.to_string_lossy());
        repo.save_audiobook_tracks(
            book_id,
            vec![
                AudiobookTrackInput {
                    track_index: 0,
                    title: "Chapter 1".to_string(),
                    local_path: p0.to_string_lossy().to_string(),
                    remote_url: Some("https://cdn.example/001.mp3".to_string()),
                    start_ms: 0,
                    duration_ms: 1000,
                    byte_size: 10,
                },
                AudiobookTrackInput {
                    track_index: 1,
                    title: "Chapter 2".to_string(),
                    local_path: p1.to_string_lossy().to_string(),
                    remote_url: Some("https://cdn.example/002.mp3".to_string()),
                    start_ms: 0,
                    duration_ms: 2000,
                    byte_size: 16,
                },
            ],
        )
        .expect("save tracks");

        // Delete only chapter 0 first.
        let ch0_res = delete_chapter_download_internal(temp.path(), &mut repo, book_id, 0)
            .expect("delete chapter 0");
        assert_eq!(ch0_res.removed_files, 1);
        assert_eq!(ch0_res.bytes_freed, 10);
        assert!(!p0.exists());
        assert!(p1.exists());

        let tracks_mid = repo.get_audiobook_tracks(book_id).expect("tracks mid");
        assert_eq!(tracks_mid[0].local_path, "");
        assert_eq!(tracks_mid[0].remote_url.as_deref(), Some("https://cdn.example/001.mp3"));
        assert_eq!(tracks_mid[1].local_path, p1.to_string_lossy());

        // Now free all offline audio for the book.
        let all_res = remove_offline_audio_internal(temp.path(), &mut repo, book_id)
            .expect("remove offline audio");
        assert_eq!(all_res.removed_files, 1);
        assert_eq!(all_res.bytes_freed, 16);
        assert!(!p1.exists());

        // Book and remote URLs remain intact for streaming.
        let tracks_after = repo.get_audiobook_tracks(book_id).expect("tracks after");
        assert_eq!(tracks_after.len(), 2);
        assert!(tracks_after.iter().all(|t| t.local_path.is_empty()));
        assert_eq!(tracks_after[0].remote_url.as_deref(), Some("https://cdn.example/001.mp3"));
        assert_eq!(tracks_after[1].remote_url.as_deref(), Some("https://cdn.example/002.mp3"));
    }
}
