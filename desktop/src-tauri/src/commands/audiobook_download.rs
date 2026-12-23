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
//! in-flight stream, and ANY failure or cancel removes the whole partial
//! `<books_dir>/audiobooks/<book_id>/` directory so a retry starts clean.

use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering;
use std::time::Instant;

use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use tauri::Manager;

use crate::filename::{book_path_segment, normalize_segment};
use crate::layout::resolved_books_dir;

use super::download::{download_client, should_emit};
use super::CommandError;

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
struct AudiobookDownloadError {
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
    /// True for a library player filling in missing offline tracks: keep
    /// existing files in the book directory and only write the requested ones.
    #[serde(default)]
    pub preserve_existing: bool,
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

fn cleanup_dir(dir: &Path) {
    if dir.exists() {
        let _ = std::fs::remove_dir_all(dir);
    }
}

fn cleanup_transfer_dir(dir: &Path, preserve_existing: bool) {
    if !preserve_existing {
        cleanup_dir(dir);
    }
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

/// The transfer itself, after the HTTPS gate: register, create the book dir,
/// stream each chapter sequentially, fetch the optional cover, emit terminal
/// event exactly once. Split out so tests can drive it against loopback HTTP.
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
    for track in &input.tracks {
        require_https(&track.remote_url)?;
    }
    if let Some(cover) = input.cover_url.as_deref().map(str::trim).filter(|value| !value.is_empty())
    {
        if !cover.starts_with("https://") {
            return Err(AudiobookDownloadError::invalid("cover URL must be https"));
        }
    }

    let transfer_id = normalize_transfer_id(&input.transfer_id);
    let book_id = input.book_id.trim().to_string();
    let dir = audiobook_download_dir(app_data_dir, &book_id);
    let preserve_existing = input.preserve_existing;
    let cancel_flag = super::download::register_transfer(&input.transfer_id);
    let _guard = TransferGuard { transfer_id: input.transfer_id.clone() };

    let total_chapters = input.tracks.len() as u32;
    let mut total_bytes: u64 = input.tracks.iter().map(|track| track.byte_size).sum::<u64>();
    let mut bytes_downloaded: u64 = 0;
    let mut chapters_completed: u32 = 0;

    // Retry safety: a fresh Discover download replaces any previous dir; a
    // library top-up keeps the already-offline tracks beside the new ones.
    cleanup_transfer_dir(&dir, preserve_existing);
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

    emit_progress(
        progress,
        &transfer_id,
        &book_id,
        0,
        total_chapters,
        0,
        total_bytes,
        PHASE_PROGRESS,
    );

    let mut downloaded_tracks: Vec<DownloadedAudiobookTrack> =
        Vec::with_capacity(input.tracks.len());
    for track in &input.tracks {
        if cancel_flag.load(Ordering::SeqCst) {
            cleanup_transfer_dir(&dir, preserve_existing);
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
        let part_path = final_path.with_extension("mp3.part");

        let response = match client.get(&track.remote_url).send().await {
            Ok(response) => response,
            Err(err) => {
                cleanup_transfer_dir(&dir, preserve_existing);
                emit_progress(
                    progress,
                    &transfer_id,
                    &book_id,
                    chapters_completed,
                    total_chapters,
                    bytes_downloaded,
                    total_bytes,
                    PHASE_FAILED,
                );
                return Err(AudiobookDownloadError::network(format!(
                    "chapter request failed: {err}"
                )));
            }
        };
        if !response.status().is_success() {
            cleanup_transfer_dir(&dir, preserve_existing);
            emit_progress(
                progress,
                &transfer_id,
                &book_id,
                chapters_completed,
                total_chapters,
                bytes_downloaded,
                total_bytes,
                PHASE_FAILED,
            );
            return Err(AudiobookDownloadError::http(response.status().as_u16()));
        }
        if response.content_length().is_some_and(|len| len > MAX_AUDIOBOOK_TRACK_BYTES) {
            cleanup_transfer_dir(&dir, preserve_existing);
            emit_progress(
                progress,
                &transfer_id,
                &book_id,
                chapters_completed,
                total_chapters,
                bytes_downloaded,
                total_bytes,
                PHASE_FAILED,
            );
            return Err(AudiobookDownloadError::too_large(MAX_AUDIOBOOK_TRACK_BYTES));
        }

        let mut file = match std::fs::File::create(&part_path) {
            Ok(file) => file,
            Err(err) => {
                cleanup_transfer_dir(&dir, preserve_existing);
                emit_progress(
                    progress,
                    &transfer_id,
                    &book_id,
                    chapters_completed,
                    total_chapters,
                    bytes_downloaded,
                    total_bytes,
                    PHASE_FAILED,
                );
                return Err(AudiobookDownloadError::bad_path(format!(
                    "failed to create chapter file: {err}"
                )));
            }
        };

        let mut stream = response.bytes_stream();
        let mut chapter_bytes: u64 = 0;
        let mut last_emit = Instant::now();
        let mut last_emitted_bytes: u64 = 0;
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
            if let Err(err) = std::io::Write::write_all(&mut file, bytes) {
                failed = Some(AudiobookDownloadError::bad_path(format!(
                    "failed to write chapter: {err}"
                )));
                break;
            }
            chapter_bytes = chapter_bytes.saturating_add(bytes.len() as u64);
            bytes_downloaded = bytes_downloaded.saturating_add(bytes.len() as u64);
            if bytes_downloaded > total_bytes {
                total_bytes = bytes_downloaded;
            }
            if should_emit(last_emit.elapsed().as_millis(), bytes_downloaded - last_emitted_bytes) {
                last_emit = Instant::now();
                last_emitted_bytes = bytes_downloaded;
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
        }

        if let Err(err) = std::io::Write::flush(&mut file) {
            if failed.is_none() && !was_cancelled {
                failed = Some(AudiobookDownloadError::bad_path(format!(
                    "failed to flush chapter: {err}"
                )));
            }
        }
        drop(file); // Windows: close handle before rename/cleanup

        if was_cancelled {
            cleanup_transfer_dir(&dir, preserve_existing);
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
        if let Some(err) = failed {
            cleanup_transfer_dir(&dir, preserve_existing);
            emit_progress(
                progress,
                &transfer_id,
                &book_id,
                chapters_completed,
                total_chapters,
                bytes_downloaded,
                total_bytes,
                PHASE_FAILED,
            );
            return Err(err);
        }
        if let Err(err) = std::fs::rename(&part_path, &final_path) {
            cleanup_transfer_dir(&dir, preserve_existing);
            emit_progress(
                progress,
                &transfer_id,
                &book_id,
                chapters_completed,
                total_chapters,
                bytes_downloaded,
                total_bytes,
                PHASE_FAILED,
            );
            return Err(AudiobookDownloadError::bad_path(format!(
                "failed to finalize chapter: {err}"
            )));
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
    for track in &input.tracks {
        require_https(&track.remote_url)?;
    }
    perform_audiobook_transfer(client, app_data_dir, input, progress).await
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
}
