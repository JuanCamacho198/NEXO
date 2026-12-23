//! On-demand local audiobook transcription models and pluggable engines.
//!
//! Models download into `<app_data_dir>/models/transcription/<model_id>/` with
//! progress events and `.part` cleanup on cancel/error. Transcription invokes
//! whichever local runtime binary the user installed (`whisper-cli`/`whisper`
//! or `sherpa-onnx-offline`); no heavy native compilation dependency ships in
//! the desktop build.

use std::collections::HashSet;
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Instant;

use futures_util::StreamExt;
use serde::Serialize;
use tauri::{Emitter, State};

use crate::repository::LibraryRepository;
use crate::state::AppState;

use super::download::{
    cancel_transfer, download_client, finish_transfer, register_transfer, should_emit,
};
use super::CommandError;

pub const AUDIOBOOK_TRANSCRIPTION_PROGRESS_EVENT: &str = "audiobook-transcription-progress";
pub const TRANSCRIPTION_MODELS_SUBDIR: &str = "models/transcription";
pub const MAX_TRANSCRIPTION_MODEL_BYTES: u64 = 1_000_000_000;

pub const ERR_INVALID_INPUT: &str = "AUDIOBOOK_TRANSCRIPTION_INVALID_INPUT";
pub const ERR_UNKNOWN_MODEL: &str = "AUDIOBOOK_TRANSCRIPTION_UNKNOWN_MODEL";
pub const ERR_MODEL_NOT_INSTALLED: &str = "AUDIOBOOK_TRANSCRIPTION_MODEL_NOT_INSTALLED";
pub const ERR_RUNTIME_MISSING: &str = "AUDIOBOOK_TRANSCRIPTION_RUNTIME_MISSING";
pub const ERR_RUNTIME_FAILED: &str = "AUDIOBOOK_TRANSCRIPTION_RUNTIME_FAILED";
pub const ERR_OUTPUT_MISSING: &str = "AUDIOBOOK_TRANSCRIPTION_OUTPUT_MISSING";
pub const ERR_AUDIO_MISSING: &str = "AUDIOBOOK_TRANSCRIPTION_AUDIO_MISSING";
pub const ERR_TRANSCRIPTION_CANCELLED: &str = "AUDIOBOOK_TRANSCRIPTION_CANCELLED";
pub const ERR_TRANSCRIPTION_NETWORK: &str = "AUDIOBOOK_TRANSCRIPTION_NETWORK";
pub const ERR_TRANSCRIPTION_TOO_LARGE: &str = "AUDIOBOOK_TRANSCRIPTION_TOO_LARGE";
pub const ERR_IO: &str = "AUDIOBOOK_TRANSCRIPTION_IO";
const ERR_HTTP_PREFIX: &str = "AUDIOBOOK_TRANSCRIPTION_HTTP_";

const PHASE_PROGRESS: &str = "progress";
const PHASE_COMPLETED: &str = "completed";
const PHASE_FAILED: &str = "failed";
const PHASE_CANCELLED: &str = "cancelled";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TranscriptionError {
    code: String,
    detail: String,
}

impl TranscriptionError {
    fn new(code: &str, detail: impl Into<String>) -> Self {
        Self { code: code.to_string(), detail: detail.into() }
    }

    pub fn code(&self) -> &str {
        &self.code
    }

    pub fn detail(&self) -> &str {
        &self.detail
    }

    fn invalid(detail: impl Into<String>) -> Self {
        Self::new(ERR_INVALID_INPUT, detail)
    }

    fn io(detail: impl Into<String>) -> Self {
        Self::new(ERR_IO, detail)
    }

    fn cancelled() -> Self {
        Self::new(ERR_TRANSCRIPTION_CANCELLED, "transcription model download cancelled")
    }
}

impl std::fmt::Display for TranscriptionError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.detail)
    }
}

impl std::error::Error for TranscriptionError {}

#[derive(Debug, Clone, Copy)]
pub struct TranscriptionModelSpec {
    pub id: &'static str,
    pub engine: &'static str,
    pub label: &'static str,
    pub approx_size_bytes: u64,
    pub languages: &'static [&'static str],
    pub download_url: &'static str,
    pub download_file: &'static str,
    pub is_default: bool,
    pub archive: bool,
}

const MODEL_SPECS: &[TranscriptionModelSpec] = &[
    TranscriptionModelSpec {
        id: "whisper-base-q5_0",
        engine: "whisper",
        label: "Whisper Base (Fast)",
        approx_size_bytes: 59_768_832,
        languages: &["es", "en", "multi"],
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_0.bin",
        download_file: "ggml-base-q5_0.bin",
        is_default: true,
        archive: false,
    },
    TranscriptionModelSpec {
        id: "parakeet-tdt-0.6b-v3-int8",
        engine: "parakeet",
        label: "Parakeet TDT 0.6B v3 (High Accuracy)",
        approx_size_bytes: 640_000_000,
        languages: &["es", "en", "eu-25"],
        download_url: "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
        download_file: "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
        is_default: false,
        archive: true,
    },
];

pub fn transcription_model_specs() -> &'static [TranscriptionModelSpec] {
    MODEL_SPECS
}

pub fn transcription_model_spec(model_id: &str) -> Option<&'static TranscriptionModelSpec> {
    MODEL_SPECS.iter().find(|spec| spec.id == model_id.trim())
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TranscriptionModelInfo {
    pub id: String,
    pub engine: String,
    pub label: String,
    pub approx_size_bytes: u64,
    pub languages: Vec<String>,
    pub download_url: String,
    #[serde(rename = "default")]
    pub is_default: bool,
    pub installed: bool,
    pub local_path: Option<String>,
    pub installed_bytes: u64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TranscriptionDownloadProgress {
    pub model_id: String,
    pub transfer_id: String,
    pub bytes_downloaded: u64,
    pub total_bytes: u64,
    pub fraction: f64,
    pub phase: &'static str,
}

fn models_root(app_data_dir: &Path) -> PathBuf {
    app_data_dir.join("models").join("transcription")
}

fn model_dir(app_data_dir: &Path, spec: &TranscriptionModelSpec) -> PathBuf {
    models_root(app_data_dir).join(spec.id)
}

fn model_download_file(app_data_dir: &Path, spec: &TranscriptionModelSpec) -> PathBuf {
    model_dir(app_data_dir, spec).join(spec.download_file)
}

fn copy_files_recursive(dir: &Path, files: &mut Vec<PathBuf>) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        if path.is_dir() {
            copy_files_recursive(&path, files);
        } else if path.is_file() {
            files.push(path);
        }
    }
}

fn all_model_files(dir: &Path) -> Vec<PathBuf> {
    let mut files = Vec::new();
    if dir.is_dir() {
        copy_files_recursive(dir, &mut files);
    } else if dir.is_file() {
        files.push(dir.to_path_buf());
    }
    files
}

fn installed_bytes(dir: &Path) -> u64 {
    all_model_files(dir)
        .into_iter()
        .filter_map(|path| fs::metadata(path).ok())
        .map(|meta| meta.len())
        .sum()
}

fn find_parakeet_files(
    dir: &Path,
) -> Result<(PathBuf, PathBuf, PathBuf, PathBuf), TranscriptionError> {
    let mut files = all_model_files(dir);
    files.sort();
    let find = |prefix: &str, suffix: &str| -> Option<PathBuf> {
        let mut matches: Vec<PathBuf> = files
            .iter()
            .filter(|path| {
                let name = path.file_name().and_then(|value| value.to_str()).unwrap_or_default();
                let lower = name.to_ascii_lowercase();
                lower.starts_with(prefix) && lower.ends_with(suffix)
            })
            .cloned()
            .collect();
        matches.sort_by_key(|path| {
            let name = path
                .file_name()
                .and_then(|value| value.to_str())
                .unwrap_or_default()
                .to_ascii_lowercase();
            if name.contains("int8") {
                0
            } else {
                1
            }
        });
        matches.into_iter().next()
    };
    let tokens = files
        .iter()
        .find(|path| path.file_name().and_then(|value| value.to_str()) == Some("tokens.txt"))
        .cloned()
        .ok_or_else(|| {
            TranscriptionError::invalid(
                "The downloaded Parakeet model is missing tokens.txt. Delete it and download it again.",
            )
        })?;
    let encoder = find("encoder", ".onnx").ok_or_else(|| {
        TranscriptionError::invalid(
            "The downloaded Parakeet model is missing an encoder.onnx file. Delete it and download it again.",
        )
    })?;
    let decoder = find("decoder", ".onnx").ok_or_else(|| {
        TranscriptionError::invalid(
            "The downloaded Parakeet model is missing a decoder.onnx file. Delete it and download it again.",
        )
    })?;
    let joiner = find("joiner", ".onnx").ok_or_else(|| {
        TranscriptionError::invalid(
            "The downloaded Parakeet model is missing a joiner.onnx file. Delete it and download it again.",
        )
    })?;
    Ok((tokens, encoder, decoder, joiner))
}

fn is_model_installed(app_data_dir: &Path, spec: &TranscriptionModelSpec) -> bool {
    if spec.archive {
        let dir = model_dir(app_data_dir, spec);
        find_parakeet_files(&dir).is_ok()
    } else {
        let path = model_download_file(app_data_dir, spec);
        fs::metadata(path).is_ok_and(|meta| meta.is_file() && meta.len() > 0)
    }
}

fn model_local_path(app_data_dir: &Path, spec: &TranscriptionModelSpec) -> Option<PathBuf> {
    if !is_model_installed(app_data_dir, spec) {
        return None;
    }
    if spec.archive {
        Some(model_dir(app_data_dir, spec))
    } else {
        Some(model_download_file(app_data_dir, spec))
    }
}

fn model_info(app_data_dir: &Path, spec: &TranscriptionModelSpec) -> TranscriptionModelInfo {
    let installed = is_model_installed(app_data_dir, spec);
    let dir = model_dir(app_data_dir, spec);
    TranscriptionModelInfo {
        id: spec.id.to_string(),
        engine: spec.engine.to_string(),
        label: spec.label.to_string(),
        approx_size_bytes: spec.approx_size_bytes,
        languages: spec.languages.iter().map(|value| (*value).to_string()).collect(),
        download_url: spec.download_url.to_string(),
        is_default: spec.is_default,
        installed,
        local_path: model_local_path(app_data_dir, spec)
            .map(|path| path.to_string_lossy().to_string()),
        installed_bytes: if installed { installed_bytes(&dir) } else { 0 },
    }
}

pub fn list_transcription_models_for(app_data_dir: &Path) -> Vec<TranscriptionModelInfo> {
    MODEL_SPECS.iter().map(|spec| model_info(app_data_dir, spec)).collect()
}

fn active_model_downloads() -> &'static Mutex<HashSet<String>> {
    static ACTIVE: OnceLock<Mutex<HashSet<String>>> = OnceLock::new();
    ACTIVE.get_or_init(|| Mutex::new(HashSet::new()))
}

fn begin_model_download(model_id: &str) -> bool {
    match active_model_downloads().lock() {
        Ok(mut active) => active.insert(model_id.to_string()),
        Err(_) => false,
    }
}

fn end_model_download(model_id: &str) {
    if let Ok(mut active) = active_model_downloads().lock() {
        active.remove(model_id);
    }
}

fn is_model_downloading(model_id: &str) -> bool {
    active_model_downloads().lock().map(|active| active.contains(model_id)).unwrap_or(false)
}

struct ModelTransferGuard {
    model_id: String,
    transfer_id: String,
}

impl Drop for ModelTransferGuard {
    fn drop(&mut self) {
        finish_transfer(&self.transfer_id);
        end_model_download(&self.model_id);
    }
}

fn transfer_id_for(model_id: &str) -> String {
    format!("transcription:{model_id}")
}

fn extract_archive_safely(archive_path: &Path, dest_dir: &Path) -> Result<(), TranscriptionError> {
    crate::services::tts_models::extract_tar_bz2_safely(archive_path, dest_dir)
        .map_err(|_| TranscriptionError::io("Failed to extract the transcription model archive"))?;
    crate::services::tts_models::normalize_single_root_dir(dest_dir).map_err(|_| {
        TranscriptionError::io("Failed to normalize the transcription model archive")
    })?;
    Ok(())
}

async fn perform_model_download(
    client: &reqwest::Client,
    app_data_dir: &Path,
    spec: &TranscriptionModelSpec,
    transfer_id: &str,
    cancel_flag: Arc<AtomicBool>,
    emit: &mut impl FnMut(TranscriptionDownloadProgress),
) -> Result<(), TranscriptionError> {
    let dir = model_dir(app_data_dir, spec);
    fs::create_dir_all(&dir).map_err(|err| {
        TranscriptionError::io(format!("Failed to prepare transcription model directory: {err}"))
    })?;
    let part_path = dir.join(format!("{}.part", spec.download_file));
    let _ = fs::remove_file(&part_path);

    let emit_event = |emit: &mut dyn FnMut(TranscriptionDownloadProgress),
                      downloaded: u64,
                      total: u64,
                      phase: &'static str| {
        let fraction =
            if total > 0 { (downloaded as f64 / total as f64).clamp(0.0, 1.0) } else { 0.0 };
        emit(TranscriptionDownloadProgress {
            model_id: spec.id.to_string(),
            transfer_id: transfer_id.to_string(),
            bytes_downloaded: downloaded,
            total_bytes: total,
            fraction,
            phase,
        });
    };

    let response = match client.get(spec.download_url).send().await {
        Ok(response) => response,
        Err(err) => {
            let error = TranscriptionError::new(
                ERR_TRANSCRIPTION_NETWORK,
                format!("Model download request failed: {err}"),
            );
            emit_event(emit, 0, spec.approx_size_bytes, PHASE_FAILED);
            return Err(error);
        }
    };
    if !response.status().is_success() {
        let status = response.status().as_u16();
        let error = TranscriptionError::new(
            &format!("{ERR_HTTP_PREFIX}{status}"),
            format!("Model download failed with HTTP {status}"),
        );
        emit_event(emit, 0, spec.approx_size_bytes, PHASE_FAILED);
        return Err(error);
    }
    let mut total_bytes = response.content_length().unwrap_or(spec.approx_size_bytes);
    if total_bytes == 0 {
        total_bytes = spec.approx_size_bytes;
    }
    if total_bytes > MAX_TRANSCRIPTION_MODEL_BYTES {
        emit_event(emit, 0, total_bytes, PHASE_FAILED);
        return Err(TranscriptionError::new(
            ERR_TRANSCRIPTION_TOO_LARGE,
            format!("Transcription model exceeds the {MAX_TRANSCRIPTION_MODEL_BYTES} byte cap"),
        ));
    }

    let mut file = match File::create(&part_path) {
        Ok(file) => file,
        Err(err) => {
            emit_event(emit, 0, total_bytes, PHASE_FAILED);
            return Err(TranscriptionError::io(format!(
                "Failed to create model download file: {err}"
            )));
        }
    };
    emit_event(emit, 0, total_bytes, PHASE_PROGRESS);

    let mut stream = response.bytes_stream();
    let mut downloaded = 0_u64;
    let mut last_emit = Instant::now();
    let mut last_emitted_bytes = 0_u64;
    while let Some(chunk) = stream.next().await {
        if cancel_flag.load(Ordering::SeqCst) {
            drop(file);
            let _ = fs::remove_file(&part_path);
            emit_event(emit, downloaded, total_bytes, PHASE_CANCELLED);
            return Err(TranscriptionError::cancelled());
        }
        let bytes = match chunk {
            Ok(chunk) => chunk,
            Err(err) => {
                drop(file);
                let _ = fs::remove_file(&part_path);
                emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
                return Err(TranscriptionError::new(
                    ERR_TRANSCRIPTION_NETWORK,
                    format!("Model download stream failed: {err}"),
                ));
            }
        };
        if downloaded.saturating_add(bytes.len() as u64) > MAX_TRANSCRIPTION_MODEL_BYTES {
            drop(file);
            let _ = fs::remove_file(&part_path);
            emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
            return Err(TranscriptionError::new(
                ERR_TRANSCRIPTION_TOO_LARGE,
                format!("Transcription model exceeds the {MAX_TRANSCRIPTION_MODEL_BYTES} byte cap"),
            ));
        }
        if let Err(err) = file.write_all(&bytes) {
            drop(file);
            let _ = fs::remove_file(&part_path);
            emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
            return Err(TranscriptionError::io(format!("Failed to write model file: {err}")));
        }
        downloaded = downloaded.saturating_add(bytes.len() as u64);
        if total_bytes < downloaded {
            total_bytes = downloaded;
        }
        if should_emit(
            last_emit.elapsed().as_millis(),
            downloaded.saturating_sub(last_emitted_bytes),
        ) {
            last_emit = Instant::now();
            last_emitted_bytes = downloaded;
            emit_event(emit, downloaded, total_bytes, PHASE_PROGRESS);
        }
    }
    if let Err(err) = file.flush() {
        drop(file);
        let _ = fs::remove_file(&part_path);
        emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
        return Err(TranscriptionError::io(format!("Failed to flush model file: {err}")));
    }
    drop(file);

    if cancel_flag.load(Ordering::SeqCst) {
        let _ = fs::remove_file(&part_path);
        emit_event(emit, downloaded, total_bytes, PHASE_CANCELLED);
        return Err(TranscriptionError::cancelled());
    }

    let final_path = dir.join(spec.download_file);
    if final_path.exists() {
        let _ = fs::remove_file(&final_path);
    }
    if let Err(err) = fs::rename(&part_path, &final_path) {
        let _ = fs::remove_file(&part_path);
        emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
        return Err(TranscriptionError::io(format!("Failed to finalize model file: {err}")));
    }
    if spec.archive {
        if let Err(err) = extract_archive_safely(&final_path, &dir) {
            let _ = fs::remove_file(&final_path);
            let _ = fs::remove_dir_all(&dir);
            emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
            return Err(err);
        }
        let _ = fs::remove_file(&final_path);
    }
    emit_event(emit, downloaded, total_bytes, PHASE_COMPLETED);
    Ok(())
}

#[tauri::command(rename_all = "camelCase")]
pub fn list_transcription_models(
    state: State<'_, AppState>,
) -> Result<Vec<TranscriptionModelInfo>, CommandError> {
    Ok(list_transcription_models_for(&state.app_data_dir))
}

#[tauri::command(rename_all = "camelCase")]
pub async fn download_transcription_model(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    model_id: String,
) -> Result<TranscriptionModelInfo, CommandError> {
    let spec = transcription_model_spec(&model_id).ok_or_else(|| {
        CommandError::coded(
            ERR_UNKNOWN_MODEL,
            format!("Unknown transcription model: {}", model_id.trim()),
        )
    })?;
    if !begin_model_download(spec.id) {
        return Err(CommandError::coded(
            ERR_INVALID_INPUT,
            format!("Transcription model '{}' is already downloading", spec.id),
        ));
    }
    let transfer_id = transfer_id_for(spec.id);
    let cancel_flag = register_transfer(&transfer_id);
    let _guard =
        ModelTransferGuard { model_id: spec.id.to_string(), transfer_id: transfer_id.clone() };
    let client = download_client();
    let app_data_dir = state.app_data_dir.clone();
    let result = perform_model_download(
        &client,
        &app_data_dir,
        spec,
        &transfer_id,
        cancel_flag,
        &mut |event| {
            let _ = app.emit(AUDIOBOOK_TRANSCRIPTION_PROGRESS_EVENT, event);
        },
    )
    .await;
    match result {
        Ok(()) => Ok(model_info(&app_data_dir, spec)),
        Err(err) => {
            let _ = app.emit(
                AUDIOBOOK_TRANSCRIPTION_PROGRESS_EVENT,
                TranscriptionDownloadProgress {
                    model_id: spec.id.to_string(),
                    transfer_id,
                    bytes_downloaded: 0,
                    total_bytes: spec.approx_size_bytes,
                    fraction: 0.0,
                    phase: if err.code == ERR_TRANSCRIPTION_CANCELLED {
                        PHASE_CANCELLED
                    } else {
                        PHASE_FAILED
                    },
                },
            );
            Err(CommandError::coded(&err.code, err.to_string()))
        }
    }
}

#[tauri::command(rename_all = "camelCase")]
pub fn cancel_transcription_model_download(model_id: String) -> Result<bool, CommandError> {
    let spec = transcription_model_spec(&model_id).ok_or_else(|| {
        CommandError::coded(
            ERR_UNKNOWN_MODEL,
            format!("Unknown transcription model: {}", model_id.trim()),
        )
    })?;
    Ok(cancel_transfer(&transfer_id_for(spec.id)))
}

#[tauri::command(rename_all = "camelCase")]
pub fn delete_transcription_model(
    state: State<'_, AppState>,
    model_id: String,
) -> Result<TranscriptionModelInfo, CommandError> {
    let spec = transcription_model_spec(&model_id).ok_or_else(|| {
        CommandError::coded(
            ERR_UNKNOWN_MODEL,
            format!("Unknown transcription model: {}", model_id.trim()),
        )
    })?;
    if is_model_downloading(spec.id) {
        return Err(CommandError::coded(
            ERR_INVALID_INPUT,
            format!("Cannot delete '{}' while it is downloading", spec.id),
        ));
    }
    let dir = model_dir(&state.app_data_dir, spec);
    if dir.exists() {
        fs::remove_dir_all(&dir).map_err(|err| {
            CommandError::coded(ERR_IO, format!("Failed to delete transcription model: {err}"))
        })?;
    }
    Ok(model_info(&state.app_data_dir, spec))
}

pub struct TranscriptionRequest {
    pub book_id: String,
    pub track_index: i64,
    pub audio_path: PathBuf,
    pub model_id: String,
    pub model_path: PathBuf,
    pub language: Option<String>,
    pub duration_ms: i64,
}

pub trait TranscriptionEngine: Send + Sync {
    fn engine_name(&self) -> &'static str;
    fn transcribe(&self, request: &TranscriptionRequest) -> Result<String, TranscriptionError>;
}

pub struct WhisperEngine;
pub struct ParakeetEngine;

fn executable_candidates(name: &str) -> Vec<String> {
    if cfg!(windows) {
        vec![format!("{name}.exe"), name.to_string()]
    } else {
        vec![name.to_string()]
    }
}

fn find_runtime_binary(env_key: &str, names: &[&str]) -> Option<PathBuf> {
    if let Some(override_path) = std::env::var_os(env_key) {
        let path = PathBuf::from(override_path);
        if path.is_file() {
            return Some(path);
        }
    }
    let exe_dir =
        std::env::current_exe().ok().and_then(|path| path.parent().map(Path::to_path_buf));
    let path_dirs: Vec<PathBuf> = std::env::var_os("PATH")
        .map(|value| std::env::split_paths(&value).collect())
        .unwrap_or_default();
    for name in names {
        for candidate in executable_candidates(name) {
            if let Some(dir) = &exe_dir {
                let path = dir.join(&candidate);
                if path.is_file() {
                    return Some(path);
                }
            }
            for dir in &path_dirs {
                let path = dir.join(&candidate);
                if path.is_file() {
                    return Some(path);
                }
            }
        }
    }
    None
}

fn stderr_summary(output: &std::process::Output) -> String {
    let stderr = String::from_utf8_lossy(&output.stderr);
    let trimmed = stderr.trim();
    let excerpt: String = trimmed.chars().take(400).collect();
    if excerpt.is_empty() {
        format!("process exited with status {}", output.status)
    } else {
        excerpt
    }
}

fn format_vtt_timestamp(ms: i64) -> String {
    let total_ms = ms.max(0);
    let hours = total_ms / 3_600_000;
    let minutes = (total_ms % 3_600_000) / 60_000;
    let seconds = (total_ms % 60_000) / 1000;
    let millis = total_ms % 1000;
    format!("{hours:02}:{minutes:02}:{seconds:02}.{millis:03}")
}

pub fn plain_text_to_vtt(text: &str, duration_ms: i64) -> String {
    let lines: Vec<&str> = text
        .lines()
        .map(str::trim)
        .filter(|line| !line.is_empty() && !line.starts_with("--"))
        .collect();
    if lines.is_empty() {
        return String::new();
    }
    let total_duration = duration_ms.max(1000);
    let weights: Vec<i64> =
        lines.iter().map(|line| i64::try_from(line.chars().count()).unwrap_or(1).max(1)).collect();
    let total_weight: i64 = weights.iter().sum::<i64>().max(1);
    let mut cumulative = 0_i64;
    let mut cursor = 0_i64;
    let mut out = String::from("WEBVTT\n\n");
    for (index, line) in lines.iter().enumerate() {
        cumulative += weights[index];
        let end = if index + 1 == lines.len() {
            total_duration
        } else {
            ((cumulative as f64 / total_weight as f64) * total_duration as f64).round() as i64
        };
        let end = end.max(cursor + 1);
        out.push_str(&format!(
            "{} --> {}\n{}\n\n",
            format_vtt_timestamp(cursor),
            format_vtt_timestamp(end),
            line
        ));
        cursor = end;
    }
    out
}

fn ensure_webvtt_output(raw: &str, duration_ms: i64) -> Result<String, TranscriptionError> {
    let trimmed = raw.replace('\u{feff}', "");
    let trimmed = trimmed.trim();
    if trimmed.is_empty() {
        return Err(TranscriptionError::new(
            ERR_OUTPUT_MISSING,
            "The transcription engine returned no text.",
        ));
    }
    if let Some(index) = trimmed.find("WEBVTT") {
        return Ok(format!("{}\n", trimmed[index..].trim_end()));
    }
    let converted = plain_text_to_vtt(trimmed, duration_ms);
    if converted.trim().is_empty() {
        return Err(TranscriptionError::new(
            ERR_OUTPUT_MISSING,
            "The transcription engine returned no readable cues.",
        ));
    }
    Ok(converted)
}

fn whisper_args(request: &TranscriptionRequest, output_base: &Path) -> Vec<String> {
    let language = request
        .language
        .as_deref()
        .map(str::trim)
        .filter(|value| !value.is_empty())
        .unwrap_or("auto");
    vec![
        "-m".to_string(),
        request.model_path.to_string_lossy().to_string(),
        "-f".to_string(),
        request.audio_path.to_string_lossy().to_string(),
        "-l".to_string(),
        language.to_string(),
        "-ovtt".to_string(),
        "-of".to_string(),
        output_base.to_string_lossy().to_string(),
    ]
}

impl TranscriptionEngine for WhisperEngine {
    fn engine_name(&self) -> &'static str {
        "whisper"
    }

    fn transcribe(&self, request: &TranscriptionRequest) -> Result<String, TranscriptionError> {
        let binary = find_runtime_binary("NEXO_WHISPER_BIN", &["whisper-cli", "whisper"]).ok_or_else(
            || {
                TranscriptionError::new(
                    ERR_RUNTIME_MISSING,
                    "Whisper runtime is not installed. Install whisper.cpp and make whisper-cli (or whisper) available on PATH or beside the app.",
                )
            },
        )?;
        let output_base =
            std::env::temp_dir().join(format!("nexo-whisper-{}", uuid::Uuid::new_v4()));
        let args = whisper_args(request, &output_base);
        let output = Command::new(&binary).args(&args).output().map_err(|err| {
            TranscriptionError::new(ERR_RUNTIME_FAILED, format!("Failed to run Whisper: {err}"))
        })?;
        let vtt_path = PathBuf::from(format!("{}.vtt", output_base.to_string_lossy()));
        let file_content = fs::read_to_string(&vtt_path).ok();
        let _ = fs::remove_file(&vtt_path);
        if !output.status.success() {
            return Err(TranscriptionError::new(
                ERR_RUNTIME_FAILED,
                format!("Whisper exited with an error: {}", stderr_summary(&output)),
            ));
        }
        let raw = file_content
            .filter(|content| !content.trim().is_empty())
            .unwrap_or_else(|| String::from_utf8_lossy(&output.stdout).into_owned());
        ensure_webvtt_output(&raw, request.duration_ms)
    }
}

fn parakeet_args(
    tokens: &Path,
    encoder: &Path,
    decoder: &Path,
    joiner: &Path,
    audio_path: &Path,
) -> Vec<String> {
    vec![
        format!("--tokens={}", tokens.display()),
        format!("--encoder={}", encoder.display()),
        format!("--decoder={}", decoder.display()),
        format!("--joiner={}", joiner.display()),
        format!("--wav={}", audio_path.display()),
        "--num-threads=2".to_string(),
    ]
}

impl TranscriptionEngine for ParakeetEngine {
    fn engine_name(&self) -> &'static str {
        "parakeet"
    }

    fn transcribe(&self, request: &TranscriptionRequest) -> Result<String, TranscriptionError> {
        let binary = find_runtime_binary("NEXO_PARAKEET_BIN", &["sherpa-onnx-offline"]).ok_or_else(
            || {
                TranscriptionError::new(
                    ERR_RUNTIME_MISSING,
                    "Parakeet runtime is not installed. Install sherpa-onnx and make sherpa-onnx-offline available on PATH or beside the app, or set NEXO_PARAKEET_BIN.",
                )
            },
        )?;
        let (tokens, encoder, decoder, joiner) = find_parakeet_files(&request.model_path)?;
        let args = parakeet_args(&tokens, &encoder, &decoder, &joiner, &request.audio_path);
        let output = Command::new(&binary).args(&args).output().map_err(|err| {
            TranscriptionError::new(ERR_RUNTIME_FAILED, format!("Failed to run Parakeet: {err}"))
        })?;
        if !output.status.success() {
            return Err(TranscriptionError::new(
                ERR_RUNTIME_FAILED,
                format!("Parakeet exited with an error: {}", stderr_summary(&output)),
            ));
        }
        let stdout = String::from_utf8_lossy(&output.stdout);
        ensure_webvtt_output(&stdout, request.duration_ms)
    }
}

pub fn resolve_engine(engine_name: &str) -> Option<Box<dyn TranscriptionEngine>> {
    match engine_name {
        "whisper" => Some(Box::new(WhisperEngine)),
        "parakeet" => Some(Box::new(ParakeetEngine)),
        _ => None,
    }
}

fn resolve_track_local_audio(
    repo: &LibraryRepository,
    app_data_dir: &Path,
    book_id: &str,
    track_index: i64,
) -> Result<PathBuf, TranscriptionError> {
    let tracks = repo.get_audiobook_tracks(book_id).map_err(|err| {
        TranscriptionError::invalid(format!("Could not read audiobook tracks: {err}"))
    })?;
    let track = tracks.iter().find(|track| track.track_index == track_index).ok_or_else(|| {
        TranscriptionError::invalid("Track index does not exist in this audiobook")
    })?;
    let local = PathBuf::from(track.local_path.trim());
    if !local.as_os_str().is_empty() && local.is_file() {
        return Ok(local);
    }
    let audio_dir = super::audiobook_download::audiobook_download_dir(app_data_dir, book_id);
    for ext in ["mp3", "m4b", "m4a"] {
        let candidate = audio_dir.join(format!("{:03}.{ext}", track_index + 1));
        if candidate.is_file() {
            return Ok(candidate);
        }
    }
    Err(TranscriptionError::new(
        ERR_AUDIO_MISSING,
        "This chapter's audio is not downloaded locally. Use Download offline before generating a transcript.",
    ))
}

fn transcript_path_for_audio(audio_path: &Path) -> PathBuf {
    let stem = audio_path
        .file_stem()
        .and_then(|value| value.to_str())
        .filter(|value| !value.trim().is_empty())
        .unwrap_or("track");
    audio_path.parent().unwrap_or_else(|| Path::new("")).join(format!("{stem}.vtt"))
}

fn write_transcript_atomic(path: &Path, content: &str) -> Result<(), TranscriptionError> {
    if content.trim().is_empty() {
        return Err(TranscriptionError::invalid("Transcript content must not be empty"));
    }
    if let Some(parent) = path.parent() {
        fs::create_dir_all(parent).map_err(|err| {
            TranscriptionError::io(format!("Failed to create transcript directory: {err}"))
        })?;
    }
    let part_path = path.with_extension("vtt.part");
    fs::write(&part_path, content.as_bytes())
        .map_err(|err| TranscriptionError::io(format!("Failed to write transcript: {err}")))?;
    if path.exists() {
        let _ = fs::remove_file(path);
    }
    fs::rename(&part_path, path).map_err(|err| {
        let _ = fs::remove_file(&part_path);
        TranscriptionError::io(format!("Failed to finalize transcript: {err}"))
    })
}

fn save_transcript_sidecar(
    repo: &LibraryRepository,
    app_data_dir: &Path,
    book_id: &str,
    track_index: i64,
    vtt_content: &str,
) -> Result<String, TranscriptionError> {
    let book_id = book_id.trim();
    if book_id.is_empty() {
        return Err(TranscriptionError::invalid("bookId must not be empty"));
    }
    if track_index < 0 {
        return Err(TranscriptionError::invalid("trackIndex must be >= 0"));
    }
    let audio_path = resolve_track_local_audio(repo, app_data_dir, book_id, track_index)?;
    let transcript_path = transcript_path_for_audio(&audio_path);
    write_transcript_atomic(&transcript_path, vtt_content)?;
    Ok(transcript_path.to_string_lossy().to_string())
}

#[tauri::command(rename_all = "camelCase")]
pub async fn transcribe_audiobook_chapter(
    state: State<'_, AppState>,
    book_id: String,
    track_index: i64,
    model_id: String,
    language: Option<String>,
) -> Result<String, CommandError> {
    let spec = transcription_model_spec(&model_id).ok_or_else(|| {
        CommandError::coded(
            ERR_UNKNOWN_MODEL,
            format!("Unknown transcription model: {}", model_id.trim()),
        )
    })?;
    let app_data_dir = state.app_data_dir.clone();
    let model_path = model_local_path(&app_data_dir, spec).ok_or_else(|| {
        CommandError::coded(
            ERR_MODEL_NOT_INSTALLED,
            format!(
                "Transcription model '{}' is not downloaded. Open Settings > Storage and download it first.",
                spec.label
            ),
        )
    })?;
    let engine = resolve_engine(spec.engine).ok_or_else(|| {
        CommandError::coded(
            ERR_UNKNOWN_MODEL,
            format!("No transcription engine is available for '{}'", spec.engine),
        )
    })?;
    let (audio_path, duration_ms) = {
        let repo = super::lock_repository(&state)?;
        let audio = resolve_track_local_audio(&repo, &app_data_dir, &book_id, track_index)
            .map_err(|err| CommandError::coded(&err.code, err.to_string()))?;
        let duration = repo
            .get_audiobook_tracks(&book_id)
            .ok()
            .and_then(|tracks| {
                tracks
                    .into_iter()
                    .find(|track| track.track_index == track_index)
                    .map(|track| track.duration_ms)
            })
            .unwrap_or(0);
        (audio, duration)
    };
    let request = TranscriptionRequest {
        book_id: book_id.trim().to_string(),
        track_index,
        audio_path: audio_path.clone(),
        model_id: spec.id.to_string(),
        model_path,
        language,
        duration_ms,
    };
    let raw_vtt = engine
        .transcribe(&request)
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))?;
    let vtt_content = ensure_webvtt_output(&raw_vtt, duration_ms)
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))?;
    let transcript_path = transcript_path_for_audio(&audio_path);
    write_transcript_atomic(&transcript_path, &vtt_content)
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))?;
    Ok(vtt_content)
}

#[tauri::command(rename_all = "camelCase")]
pub fn save_audiobook_transcript(
    state: State<'_, AppState>,
    book_id: String,
    track_index: i64,
    vtt_content: String,
) -> Result<String, CommandError> {
    let repo = super::lock_repository(&state)?;
    save_transcript_sidecar(&repo, &state.app_data_dir, &book_id, track_index, &vtt_content)
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_dir(label: &str) -> PathBuf {
        let dir = std::env::temp_dir()
            .join(format!("nexo-transcription-{label}-{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn registry_matches_shared_fixture_models() {
        let fixture: serde_json::Value = serde_json::from_str(include_str!(
            "../../../../packages/sync-contract-fixtures/audiobook-transcript.json"
        ))
        .unwrap();
        let models = fixture["models"].as_array().unwrap();
        assert_eq!(models.len(), MODEL_SPECS.len());
        for (expected, actual) in models.iter().zip(MODEL_SPECS) {
            assert_eq!(expected["id"].as_str(), Some(actual.id));
            assert_eq!(expected["engine"].as_str(), Some(actual.engine));
            assert_eq!(expected["label"].as_str(), Some(actual.label));
            assert_eq!(expected["approxSizeBytes"].as_u64(), Some(actual.approx_size_bytes));
            assert_eq!(expected["downloadUrl"].as_str(), Some(actual.download_url));
            assert_eq!(expected["default"].as_bool(), Some(actual.is_default));
            let languages: Vec<&str> = expected["languages"]
                .as_array()
                .unwrap()
                .iter()
                .filter_map(|v| v.as_str())
                .collect();
            assert_eq!(languages, actual.languages);
        }
    }

    #[test]
    fn list_models_reports_installed_paths_and_bytes() {
        let root = temp_dir("models");
        let whisper = transcription_model_spec("whisper-base-q5_0").unwrap();
        let whisper_path = model_download_file(&root, whisper);
        fs::create_dir_all(whisper_path.parent().unwrap()).unwrap();
        fs::write(&whisper_path, b"12345").unwrap();
        let models = list_transcription_models_for(&root);
        let info = models.iter().find(|model| model.id == "whisper-base-q5_0").unwrap();
        assert!(info.installed);
        assert_eq!(info.installed_bytes, 5);
        assert_eq!(info.local_path.as_deref(), Some(whisper_path.to_string_lossy().as_ref()));
        let parakeet = models.iter().find(|model| model.id == "parakeet-tdt-0.6b-v3-int8").unwrap();
        assert!(!parakeet.installed);
        assert_eq!(parakeet.installed_bytes, 0);
        assert_eq!(parakeet.local_path, None);
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn parakeet_extraction_normalizes_single_root_and_counts_files() {
        let root = temp_dir("parakeet");
        let spec = transcription_model_spec("parakeet-tdt-0.6b-v3-int8").unwrap();
        let dir = model_dir(&root, spec);
        fs::create_dir_all(&dir).unwrap();
        let archive_temp = root.join("model.tar.bz2");
        {
            let file = File::create(&archive_temp).unwrap();
            let encoder = bzip2::write::BzEncoder::new(file, bzip2::Compression::default());
            let mut builder = tar::Builder::new(encoder);
            for (name, data) in [
                ("model/tokens.txt", b"tokens" as &[u8]),
                ("model/encoder.int8.onnx", b"encoder-bytes"),
                ("model/decoder.int8.onnx", b"decoder"),
                ("model/joiner.int8.onnx", b"joiner"),
            ] {
                let mut header = tar::Header::new_gnu();
                header.set_size(data.len() as u64);
                header.set_mode(0o644);
                header.set_cksum();
                builder.append_data(&mut header, name, &data[..]).unwrap();
            }
            builder.into_inner().unwrap().finish().unwrap();
        }
        extract_archive_safely(&archive_temp, &dir).unwrap();
        let info = model_info(&root, spec);
        assert!(info.installed);
        assert!(info.installed_bytes > 0);
        assert_eq!(info.local_path.as_deref(), Some(dir.to_string_lossy().as_ref()));
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn plain_text_to_vtt_emits_proportional_webvtt_cues() {
        let vtt = plain_text_to_vtt("First line\nSecond longer line", 6000);
        assert!(vtt.starts_with("WEBVTT\n"));
        assert!(vtt.contains("00:00:00.000 --> 00:00:02."));
        assert!(vtt.contains("Second longer line"));
        assert!(vtt.trim_end().ends_with("--> 00:00:06.000\nSecond longer line"));
    }

    #[test]
    fn save_sidecar_writes_next_to_audio_track_and_rejects_missing_audio() {
        let root = temp_dir("sidecar");
        let mut repo = crate::repository::tests::new_repository_for_tests();
        crate::repository::tests::insert_book(&repo, "book-1", "/tmp/book-1");
        let audio_dir = super::super::audiobook_download::audiobook_download_dir(&root, "book-1");
        fs::create_dir_all(&audio_dir).unwrap();
        let audio_path = audio_dir.join("001.mp3");
        fs::write(&audio_path, b"audio").unwrap();
        repo.save_audiobook_tracks(
            "book-1",
            vec![crate::models::AudiobookTrackInput {
                track_index: 0,
                title: "Chapter One".to_string(),
                local_path: audio_path.to_string_lossy().to_string(),
                remote_url: None,
                duration_ms: 60_000,
                byte_size: 5,
            }],
        )
        .unwrap();
        let saved = save_transcript_sidecar(
            &repo,
            &root,
            "book-1",
            0,
            "WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHi\n",
        )
        .unwrap();
        let saved_path = PathBuf::from(saved);
        assert_eq!(saved_path, audio_dir.join("001.vtt"));
        assert!(saved_path.is_file());
        assert!(!audio_dir.join("001.vtt.part").exists());
        let err = save_transcript_sidecar(&repo, &root, "book-1", 3, "WEBVTT\n").unwrap_err();
        assert_eq!(err.code, ERR_INVALID_INPUT);
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn whisper_args_encode_model_audio_language_and_vtt_output() {
        let request = TranscriptionRequest {
            book_id: "b".to_string(),
            track_index: 0,
            audio_path: PathBuf::from("/books/001.mp3"),
            model_id: "whisper-base-q5_0".to_string(),
            model_path: PathBuf::from("/models/ggml-base-q5_0.bin"),
            language: Some("es".to_string()),
            duration_ms: 0,
        };
        let args = whisper_args(&request, Path::new("/tmp/out"));
        assert_eq!(args[0], "-m");
        assert_eq!(args[1], "/models/ggml-base-q5_0.bin");
        assert_eq!(args[3], "/books/001.mp3");
        assert_eq!(args[5], "es");
        assert_eq!(args[6], "-ovtt");
        assert_eq!(args[7], "-of");
        assert_eq!(args[8], "/tmp/out");
    }
}
