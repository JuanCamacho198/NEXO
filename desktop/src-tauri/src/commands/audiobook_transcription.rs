//! On-demand local audiobook transcription models and pluggable engines.
//!
//! Models download into `<app_data_dir>/models/transcription/<model_id>/` with
//! progress events and `.part` cleanup on cancel/error. Transcription invokes
//! whichever local runtime binary the user installed (`whisper-cli`/`whisper`
//! or `sherpa-onnx-offline`); no heavy native compilation dependency ships in
//! the desktop build.

use std::collections::HashSet;
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Component, Path, PathBuf};
use std::process::{Command, Output, Stdio};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use futures_util::StreamExt;
use serde::Serialize;
use tauri::{Emitter, State};

use crate::repository::LibraryRepository;
use crate::services::tinyasr_engine::{self, TinyAsrError, TinyAsrErrorKind, TinyAsrPackFile};
use crate::state::AppState;

use super::download::{
    cancel_transfer, download_client, finish_transfer, register_transfer, should_emit,
};
use super::CommandError;

pub const AUDIOBOOK_TRANSCRIPTION_PROGRESS_EVENT: &str = "audiobook-transcription-progress";
pub const AUDIOBOOK_TRANSCRIPTION_RUNTIME_PROGRESS_EVENT: &str =
    "audiobook-transcription-runtime-progress";
pub const TRANSCRIPTION_MODELS_SUBDIR: &str = "models/transcription";
pub const TRANSCRIPTION_RUNTIME_SUBDIR: &str = "bin/whisper";
pub const WHISPER_RUNTIME_TRANSFER_ID: &str = "transcription:whisper-cli-runtime";
pub const WHISPER_RUNTIME_ID: &str = "whisper-cli-runtime";
pub const WHISPER_RUNTIME_APPROX_BYTES: u64 = 5_000_000;
pub const MAX_TRANSCRIPTION_RUNTIME_BYTES: u64 = 250_000_000;
pub const MAX_TRANSCRIPTION_MODEL_BYTES: u64 = 1_000_000_000;
pub const ERR_RUNTIME_UNSUPPORTED: &str = "AUDIOBOOK_TRANSCRIPTION_RUNTIME_UNSUPPORTED";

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
pub const ERR_CHECKSUM_MISMATCH: &str = "AUDIOBOOK_TRANSCRIPTION_CHECKSUM_MISMATCH";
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
    pub fallback_urls: &'static [&'static str],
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
        download_url: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin",
        fallback_urls: &[
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin",
        ],
        download_file: "ggml-base-q5_1.bin",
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
        fallback_urls: &[],
        download_file: "sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2",
        is_default: false,
        archive: true,
    },
    TranscriptionModelSpec {
        id: tinyasr_engine::TINYASR_MODEL_ID,
        engine: tinyasr_engine::TINYASR_ENGINE_NAME,
        label: "TinyASR (ES/EN/IT/PT)",
        approx_size_bytes: tinyasr_engine::TINYASR_PACK_APPROX_BYTES,
        languages: &["en", "es", "it", "pt"],
        download_url: "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-es-it-pt.tzf.gz",
        fallback_urls: &[],
        download_file: tinyasr_engine::TINYASR_ASR_FILENAME,
        is_default: false,
        archive: false,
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

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TranscriptionRuntimeStatus {
    pub installed: bool,
    pub binary_path: Option<String>,
    pub platform: String,
    pub arch: String,
    pub asset_name: String,
    pub approx_size_bytes: u64,
    pub download_url: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TranscriptionRuntimeProgress {
    pub transfer_id: String,
    pub bytes_downloaded: u64,
    pub total_bytes: u64,
    pub fraction: f64,
    pub phase: &'static str,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WhisperRuntimeAsset {
    pub platform: &'static str,
    pub arch: &'static str,
    pub asset_name: String,
    pub download_url: String,
    pub binary_name: &'static str,
    pub archive: &'static str,
    pub approx_size_bytes: u64,
}

const WHISPER_RELEASE_TAG: &str = "v1.9.2";
const WHISPER_RELEASE_BASE: &str = "https://github.com/ggml-org/whisper.cpp/releases/download";
const WHISPER_GITHUB_RELEASES_API: &str =
    "https://api.github.com/repos/ggml-org/whisper.cpp/releases?per_page=5";

fn normalize_target_os(os: &str) -> Option<&'static str> {
    match os.trim().to_ascii_lowercase().as_str() {
        "windows" | "win32" | "windows_nt" => Some("windows"),
        "macos" | "darwin" | "mac" | "macosx" => Some("macos"),
        "linux" | "linux-gnu" => Some("linux"),
        _ => None,
    }
}

fn normalize_target_arch(arch: &str) -> Option<&'static str> {
    match arch.trim().to_ascii_lowercase().as_str() {
        "x86_64" | "amd64" | "x64" => Some("x64"),
        "aarch64" | "arm64" => Some("arm64"),
        _ => None,
    }
}

fn archive_type_for_asset_name(name: &str) -> Option<&'static str> {
    let lower = name.trim().to_ascii_lowercase();
    if lower.ends_with(".zip") {
        Some("zip")
    } else if lower.ends_with(".tar.gz") || lower.ends_with(".tgz") {
        Some("tar.gz")
    } else {
        None
    }
}

fn has_x64_marker(lower: &str) -> bool {
    lower.contains("x64") || lower.contains("x86_64") || lower.contains("amd64")
}

fn has_arm64_marker(lower: &str) -> bool {
    lower.contains("arm64") || lower.contains("aarch64")
}

fn is_specialized_gpu_asset(lower: &str) -> bool {
    lower.contains("cuda")
        || lower.contains("opencl")
        || lower.contains("hipblas")
        || lower.contains("sycl")
        || lower.contains("vulkan")
}

fn score_whisper_runtime_asset(name: &str, os: &str, arch: &str) -> Option<u8> {
    let lower = name.trim().to_ascii_lowercase();
    if !lower.contains("whisper") || is_specialized_gpu_asset(&lower) {
        return None;
    }
    match (os, arch) {
        ("windows", "x64") => {
            if has_arm64_marker(&lower)
                || lower.contains("win32")
                || lower.contains("ubuntu")
                || lower.contains("linux")
                || lower.contains("macos")
                || lower.contains("darwin")
                || lower.contains("xcframework")
            {
                return None;
            }
            if lower == "whisper-bin-x64.zip" {
                Some(0)
            } else if lower.contains("win") && has_x64_marker(&lower) && !lower.contains("blas") {
                Some(1)
            } else if lower.contains("bin") && has_x64_marker(&lower) && !lower.contains("blas") {
                Some(2)
            } else if has_x64_marker(&lower) && lower.contains("blas") {
                Some(3)
            } else {
                None
            }
        }
        ("windows", "arm64") => {
            if has_x64_marker(&lower)
                || lower.contains("win32")
                || lower.contains("ubuntu")
                || lower.contains("linux")
                || lower.contains("macos")
                || lower.contains("darwin")
                || lower.contains("xcframework")
            {
                return None;
            }
            if lower.contains("win") && has_arm64_marker(&lower) && lower.contains("cpu") {
                Some(0)
            } else if lower.contains("win") && has_arm64_marker(&lower) {
                Some(1)
            } else {
                None
            }
        }
        ("linux", "x64") => {
            if has_arm64_marker(&lower)
                || lower.contains("win")
                || lower.contains("macos")
                || lower.contains("darwin")
                || lower.contains("xcframework")
            {
                return None;
            }
            if lower.contains("ubuntu") && has_x64_marker(&lower) {
                Some(0)
            } else if lower.contains("linux") && has_x64_marker(&lower) {
                Some(1)
            } else {
                None
            }
        }
        ("linux", "arm64") => {
            if has_x64_marker(&lower)
                || lower.contains("win")
                || lower.contains("macos")
                || lower.contains("darwin")
                || lower.contains("xcframework")
            {
                return None;
            }
            if lower.contains("ubuntu") && has_arm64_marker(&lower) {
                Some(0)
            } else if lower.contains("linux") && has_arm64_marker(&lower) {
                Some(1)
            } else {
                None
            }
        }
        ("macos", "arm64") | ("macos", "x64") => {
            if lower.contains("win") || lower.contains("ubuntu") || lower.contains("linux") {
                return None;
            }
            let arch_matches = (arch == "arm64" && has_arm64_marker(&lower))
                || (arch == "x64" && has_x64_marker(&lower));
            if (lower.contains("macos") || lower.contains("darwin")) && arch_matches {
                Some(0)
            } else if lower.contains("xcframework") {
                Some(1)
            } else {
                None
            }
        }
        _ => None,
    }
}

/// Scans a GitHub Releases API JSON array (ordered newest-first) and picks the
/// first non-draft release containing a compatible whisper.cpp runtime asset
/// for the requested `(os, arch)`.
pub fn pick_whisper_runtime_asset_from_releases(
    releases_json: &serde_json::Value,
    os: &str,
    arch: &str,
) -> Option<WhisperRuntimeAsset> {
    let os = normalize_target_os(os)?;
    let arch = normalize_target_arch(arch)?;
    let binary_name = if os == "windows" { "whisper-cli.exe" } else { "whisper-cli" };
    let releases = releases_json.as_array()?;
    for release in releases {
        if release.get("draft").and_then(serde_json::Value::as_bool) == Some(true) {
            continue;
        }
        let Some(assets) = release.get("assets").and_then(serde_json::Value::as_array) else {
            continue;
        };
        let mut best: Option<(u8, WhisperRuntimeAsset)> = None;
        for asset in assets {
            let Some(name) = asset.get("name").and_then(serde_json::Value::as_str) else {
                continue;
            };
            let Some(download_url) =
                asset.get("browser_download_url").and_then(serde_json::Value::as_str)
            else {
                continue;
            };
            if !download_url.starts_with("https://") && !download_url.starts_with("http://") {
                continue;
            }
            let Some(archive) = archive_type_for_asset_name(name) else {
                continue;
            };
            let Some(score) = score_whisper_runtime_asset(name, os, arch) else {
                continue;
            };
            let size = asset
                .get("size")
                .and_then(serde_json::Value::as_u64)
                .filter(|value| *value > 0)
                .unwrap_or(WHISPER_RUNTIME_APPROX_BYTES);
            let candidate = WhisperRuntimeAsset {
                platform: os,
                arch,
                asset_name: name.to_string(),
                download_url: download_url.to_string(),
                binary_name,
                archive,
                approx_size_bytes: size,
            };
            if best.as_ref().is_none_or(|(best_score, _)| score < *best_score) {
                best = Some((score, candidate));
            }
        }
        if let Some((_, chosen)) = best {
            return Some(chosen);
        }
    }
    None
}

async fn resolve_latest_whisper_runtime_asset(
    client: &reqwest::Client,
    releases_api_url: &str,
    os: &str,
    arch: &str,
) -> Option<WhisperRuntimeAsset> {
    let response = client
        .get(releases_api_url)
        .header(reqwest::header::USER_AGENT, super::download::DOWNLOAD_USER_AGENT)
        .header(reqwest::header::ACCEPT, "application/vnd.github+json")
        .send()
        .await
        .ok()?;
    if !response.status().is_success() {
        return None;
    }
    let body = response.text().await.ok()?;
    let json: serde_json::Value = serde_json::from_str(&body).ok()?;
    pick_whisper_runtime_asset_from_releases(&json, os, arch)
}

/// Picks the official whisper.cpp release asset for an OS/arch pair. Windows
/// x64 uses the `whisper-bin-x64.zip` prebuilt bundle; Linux uses the official
/// Ubuntu tarballs; macOS uses the published xcframework archive.
pub fn whisper_runtime_asset_for(os: &str, arch: &str) -> Option<WhisperRuntimeAsset> {
    let os = normalize_target_os(os)?;
    let arch = normalize_target_arch(arch)?;
    let (tag, asset_name, binary_name, archive) = match (os, arch) {
        ("windows", "x64") => ("v1.9.2", "whisper-bin-x64.zip", "whisper-cli.exe", "zip"),
        ("windows", "arm64") => {
            ("b5907", "whisper-bin-win-cpu-arm64.zip", "whisper-cli.exe", "zip")
        }
        ("linux", "x64") => {
            (WHISPER_RELEASE_TAG, "whisper-bin-ubuntu-x64.tar.gz", "whisper-cli", "tar.gz")
        }
        ("linux", "arm64") => {
            (WHISPER_RELEASE_TAG, "whisper-bin-ubuntu-arm64.tar.gz", "whisper-cli", "tar.gz")
        }
        ("macos", "arm64") | ("macos", "x64") => {
            (WHISPER_RELEASE_TAG, "whisper-v1.9.2-xcframework.zip", "whisper-cli", "zip")
        }
        _ => return None,
    };
    let tag = if tag.is_empty() { WHISPER_RELEASE_TAG } else { tag };
    let download_url = format!("{WHISPER_RELEASE_BASE}/{tag}/{asset_name}");
    Some(WhisperRuntimeAsset {
        platform: os,
        arch,
        asset_name: asset_name.to_string(),
        download_url,
        binary_name,
        archive,
        approx_size_bytes: WHISPER_RUNTIME_APPROX_BYTES,
    })
}

pub fn runtime_dir(app_data_dir: &Path) -> PathBuf {
    app_data_dir.join(TRANSCRIPTION_RUNTIME_SUBDIR)
}

pub fn runtime_binary_name() -> &'static str {
    if cfg!(windows) {
        "whisper-cli.exe"
    } else {
        "whisper-cli"
    }
}

pub fn runtime_binary_path(app_data_dir: &Path) -> PathBuf {
    runtime_dir(app_data_dir).join(runtime_binary_name())
}

fn managed_runtime_binary(app_data_dir: &Path) -> Option<PathBuf> {
    let path = runtime_binary_path(app_data_dir);
    if path.is_file() {
        Some(path)
    } else {
        None
    }
}

pub fn is_engine_runtime_installed(app_data_dir: &Path, engine: &str) -> bool {
    match engine.trim() {
        tinyasr_engine::TINYASR_ENGINE_NAME => true,
        "whisper" => transcription_runtime_status_for(app_data_dir).installed,
        "parakeet" => find_runtime_binary("NEXO_PARAKEET_BIN", &["sherpa-onnx-offline"]).is_some(),
        _ => false,
    }
}

pub fn transcription_runtime_status_for(app_data_dir: &Path) -> TranscriptionRuntimeStatus {
    let os = std::env::consts::OS;
    let arch = std::env::consts::ARCH;
    let asset = whisper_runtime_asset_for(os, arch);
    let binary_path = managed_runtime_binary(app_data_dir).or_else(|| {
        find_runtime_binary_with_managed("NEXO_WHISPER_BIN", &["whisper-cli", "whisper"], None)
    });
    TranscriptionRuntimeStatus {
        installed: binary_path.is_some(),
        binary_path: binary_path.map(|path| path.to_string_lossy().to_string()),
        platform: asset
            .as_ref()
            .map(|value| value.platform.to_string())
            .unwrap_or_else(|| normalize_target_os(os).unwrap_or(os).to_string()),
        arch: asset
            .as_ref()
            .map(|value| value.arch.to_string())
            .unwrap_or_else(|| normalize_target_arch(arch).unwrap_or(arch).to_string()),
        asset_name: asset.as_ref().map(|value| value.asset_name.to_string()).unwrap_or_default(),
        approx_size_bytes: WHISPER_RUNTIME_APPROX_BYTES,
        download_url: asset.as_ref().map(|value| value.download_url.clone()).unwrap_or_default(),
    }
}

/// Selects the executable entry from an archive's entry list, preferring the
/// shallowest non-metadata path so a bundled DLL directory does not win over
/// the real binary.
pub fn select_runtime_binary_entry(entries: &[String], binary_names: &[&str]) -> Option<String> {
    entries
        .iter()
        .filter_map(|raw| {
            let normalized = raw.replace('\\', "/");
            let trimmed = normalized.trim_start_matches("./");
            if trimmed.is_empty() || trimmed.ends_with('/') {
                return None;
            }
            let segments: Vec<&str> = trimmed.split('/').collect();
            if segments
                .iter()
                .any(|segment| *segment == ".." || *segment == "." || segment.is_empty())
            {
                return None;
            }
            if segments.first().is_some_and(|first| first.eq_ignore_ascii_case("__MACOSX")) {
                return None;
            }
            let base = *segments.last().unwrap_or(&"");
            if !binary_names.iter().any(|name| base.eq_ignore_ascii_case(name)) {
                return None;
            }
            let depth = segments.len();
            Some((depth, trimmed.len(), raw.clone()))
        })
        .min_by_key(|(depth, len, _)| (*depth, *len))
        .map(|(_, _, name)| name)
}

fn runtime_binary_aliases(binary_name: &str) -> Vec<&'static str> {
    if binary_name.eq_ignore_ascii_case("whisper-cli.exe") {
        vec!["whisper-cli.exe", "whisper-cli"]
    } else {
        vec!["whisper-cli", "whisper"]
    }
}

fn validate_archive_relative_path(
    path: &Path,
    display: &str,
) -> Result<PathBuf, TranscriptionError> {
    let mut clean = PathBuf::new();
    for component in path.components() {
        match component {
            Component::Normal(segment) => clean.push(segment),
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(TranscriptionError::new(
                    ERR_RUNTIME_FAILED,
                    format!("Unsafe archive entry path: {display}"),
                ));
            }
        }
    }
    Ok(clean)
}

fn extract_runtime_tar_gz_safely(
    archive_path: &Path,
    dest_dir: &Path,
) -> Result<(), TranscriptionError> {
    let file = File::open(archive_path)
        .map_err(|err| TranscriptionError::io(format!("Failed to open runtime archive: {err}")))?;
    let decoder = flate2::read::GzDecoder::new(file);
    let mut archive = tar::Archive::new(decoder);
    let entries = archive
        .entries()
        .map_err(|err| TranscriptionError::io(format!("Failed to read runtime archive: {err}")))?;
    for entry_result in entries {
        let mut entry = entry_result
            .map_err(|err| TranscriptionError::io(format!("Invalid runtime entry: {err}")))?;
        let entry_type = entry.header().entry_type();
        if entry_type.is_symlink() || entry_type.is_hard_link() {
            return Err(TranscriptionError::new(
                ERR_RUNTIME_FAILED,
                "Refused symlink or hardlink in runtime archive",
            ));
        }
        let raw_path = entry
            .path()
            .map_err(|err| TranscriptionError::io(format!("Invalid runtime path: {err}")))?
            .into_owned();
        let display = raw_path.to_string_lossy().into_owned();
        let rel_path = validate_archive_relative_path(&raw_path, &display)?;
        if rel_path.as_os_str().is_empty() {
            continue;
        }
        let out_path = dest_dir.join(&rel_path);
        if entry_type.is_dir() {
            fs::create_dir_all(&out_path).map_err(|err| {
                TranscriptionError::io(format!("Failed to create runtime directory: {err}"))
            })?;
        } else if entry_type.is_file() {
            if let Some(parent) = out_path.parent() {
                fs::create_dir_all(parent).map_err(|err| {
                    TranscriptionError::io(format!("Failed to create runtime directory: {err}"))
                })?;
            }
            let mut outfile = File::create(&out_path).map_err(|err| {
                TranscriptionError::io(format!("Failed to write runtime file: {err}"))
            })?;
            io::copy(&mut entry, &mut outfile).map_err(|err| {
                TranscriptionError::io(format!("Failed to extract runtime file: {err}"))
            })?;
        }
    }
    Ok(())
}

fn zip_entry_names(archive_path: &Path) -> Result<Vec<String>, TranscriptionError> {
    let file = File::open(archive_path)
        .map_err(|err| TranscriptionError::io(format!("Failed to open runtime archive: {err}")))?;
    let archive = zip::ZipArchive::new(file)
        .map_err(|err| TranscriptionError::io(format!("Invalid runtime zip archive: {err}")))?;
    Ok((0..archive.len())
        .filter_map(|index| archive.name_for_index(index).map(str::to_string))
        .collect())
}

fn extract_runtime_archive(
    archive_path: &Path,
    dest_dir: &Path,
    asset: &WhisperRuntimeAsset,
) -> Result<(), TranscriptionError> {
    fs::create_dir_all(dest_dir)
        .map_err(|err| TranscriptionError::io(format!("Failed to prepare runtime dir: {err}")))?;
    match asset.archive {
        "zip" => {
            let entries = zip_entry_names(archive_path)?;
            let aliases = runtime_binary_aliases(asset.binary_name);
            if select_runtime_binary_entry(&entries, &aliases).is_none() {
                return Err(TranscriptionError::new(
                    ERR_RUNTIME_FAILED,
                    format!("Runtime archive does not contain {}", asset.binary_name),
                ));
            }
            crate::services::tts_models::extract_zip_safely(archive_path, dest_dir).map_err(
                |_| {
                    TranscriptionError::new(
                        ERR_RUNTIME_FAILED,
                        "Failed to extract the whisper runtime archive safely",
                    )
                },
            )?;
        }
        "tar.gz" => extract_runtime_tar_gz_safely(archive_path, dest_dir)?,
        _ => {
            return Err(TranscriptionError::new(
                ERR_RUNTIME_FAILED,
                "Unsupported whisper runtime archive format",
            ));
        }
    }
    crate::services::tts_models::normalize_single_root_dir(dest_dir)
        .map_err(|_| TranscriptionError::io("Failed to normalize the whisper runtime archive"))?;
    Ok(())
}

fn find_file_recursive(dir: &Path, file_name: &str) -> Option<PathBuf> {
    let mut matches = Vec::new();
    fn walk(dir: &Path, file_name: &str, matches: &mut Vec<PathBuf>) {
        let Ok(entries) = fs::read_dir(dir) else {
            return;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if path.is_dir() {
                walk(&path, file_name, matches);
            } else if path
                .file_name()
                .and_then(|value| value.to_str())
                .is_some_and(|name| name.eq_ignore_ascii_case(file_name))
            {
                matches.push(path);
            }
        }
    }
    walk(dir, file_name, &mut matches);
    matches.sort_by_key(|path| (path.components().count(), path.to_string_lossy().len()));
    matches.into_iter().next()
}

fn promote_runtime_binary_parent(
    staging: &Path,
    binary_path: &Path,
) -> Result<(), TranscriptionError> {
    let Some(parent) = binary_path.parent() else {
        return Ok(());
    };
    if parent == staging {
        return Ok(());
    }
    let entries = fs::read_dir(parent).map_err(|err| {
        TranscriptionError::io(format!("Failed to read extracted runtime dir: {err}"))
    })?;
    for entry in entries.flatten() {
        let source = entry.path();
        let target = staging.join(entry.file_name());
        if target.is_dir() {
            let _ = fs::remove_dir_all(&target);
        } else if target.exists() {
            let _ = fs::remove_file(&target);
        }
        fs::rename(&source, &target).map_err(|err| {
            TranscriptionError::io(format!("Failed to promote whisper runtime file: {err}"))
        })?;
    }
    Ok(())
}

struct RuntimeStagingGuard {
    staging_dir: PathBuf,
    part_path: PathBuf,
    keep: bool,
}

impl Drop for RuntimeStagingGuard {
    fn drop(&mut self) {
        if self.keep {
            return;
        }
        let _ = fs::remove_file(&self.part_path);
        let _ = fs::remove_dir_all(&self.staging_dir);
    }
}

fn is_missing_asset_status(status: u16) -> bool {
    status == 404 || status == 410
}

fn is_recoverable_model_status(status: u16) -> bool {
    status == 404 || status == 410 || status >= 500
}

async fn perform_runtime_download(
    client: &reqwest::Client,
    app_data_dir: &Path,
    asset: &WhisperRuntimeAsset,
    transfer_id: &str,
    cancel_flag: Arc<AtomicBool>,
    emit: &mut impl FnMut(TranscriptionRuntimeProgress),
) -> Result<(), TranscriptionError> {
    perform_runtime_download_with_releases_api(
        client,
        app_data_dir,
        asset,
        WHISPER_GITHUB_RELEASES_API,
        transfer_id,
        cancel_flag,
        emit,
    )
    .await
}

async fn perform_runtime_download_with_releases_api(
    client: &reqwest::Client,
    app_data_dir: &Path,
    asset: &WhisperRuntimeAsset,
    releases_api_url: &str,
    transfer_id: &str,
    cancel_flag: Arc<AtomicBool>,
    emit: &mut impl FnMut(TranscriptionRuntimeProgress),
) -> Result<(), TranscriptionError> {
    let final_dir = runtime_dir(app_data_dir);
    let bin_dir = app_data_dir.join("bin");
    fs::create_dir_all(&bin_dir).map_err(|err| {
        TranscriptionError::io(format!("Failed to prepare runtime directory: {err}"))
    })?;
    let staging_dir = bin_dir.join(format!(".whisper-runtime-{}", uuid::Uuid::new_v4()));
    let part_path = bin_dir.join(format!("whisper-runtime-{}.part", uuid::Uuid::new_v4()));
    fs::create_dir_all(&staging_dir).map_err(|err| {
        TranscriptionError::io(format!("Failed to prepare runtime staging dir: {err}"))
    })?;
    let mut guard = RuntimeStagingGuard {
        staging_dir: staging_dir.clone(),
        part_path: part_path.clone(),
        keep: false,
    };

    let emit_event = |emit: &mut dyn FnMut(TranscriptionRuntimeProgress),
                      downloaded: u64,
                      total: u64,
                      phase: &'static str| {
        let fraction =
            if total > 0 { (downloaded as f64 / total as f64).clamp(0.0, 1.0) } else { 0.0 };
        emit(TranscriptionRuntimeProgress {
            transfer_id: transfer_id.to_string(),
            bytes_downloaded: downloaded,
            total_bytes: total,
            fraction,
            phase,
        });
    };

    let mut active_asset = asset.clone();
    let mut response = match client.get(active_asset.download_url.as_str()).send().await {
        Ok(response) => response,
        Err(err) => {
            let error = TranscriptionError::new(
                ERR_TRANSCRIPTION_NETWORK,
                format!("Whisper runtime download request failed: {err}"),
            );
            emit_event(emit, 0, active_asset.approx_size_bytes, PHASE_FAILED);
            return Err(error);
        }
    };
    if is_missing_asset_status(response.status().as_u16()) {
        if let Some(resolved) = resolve_latest_whisper_runtime_asset(
            client,
            releases_api_url,
            active_asset.platform,
            active_asset.arch,
        )
        .await
        {
            if resolved.download_url != active_asset.download_url {
                active_asset = resolved;
                response = match client.get(active_asset.download_url.as_str()).send().await {
                    Ok(response) => response,
                    Err(err) => {
                        let error = TranscriptionError::new(
                            ERR_TRANSCRIPTION_NETWORK,
                            format!("Whisper runtime fallback download request failed: {err}"),
                        );
                        emit_event(emit, 0, active_asset.approx_size_bytes, PHASE_FAILED);
                        return Err(error);
                    }
                };
            }
        }
    }
    if !response.status().is_success() {
        let status = response.status().as_u16();
        emit_event(emit, 0, active_asset.approx_size_bytes, PHASE_FAILED);
        return Err(TranscriptionError::new(
            &format!("{ERR_HTTP_PREFIX}{status}"),
            format!("Whisper runtime download failed with HTTP {status}"),
        ));
    }
    let mut total_bytes = response.content_length().unwrap_or(active_asset.approx_size_bytes);
    if total_bytes == 0 {
        total_bytes = active_asset.approx_size_bytes;
    }
    if total_bytes > MAX_TRANSCRIPTION_RUNTIME_BYTES {
        emit_event(emit, 0, total_bytes, PHASE_FAILED);
        return Err(TranscriptionError::new(
            ERR_TRANSCRIPTION_TOO_LARGE,
            format!("Whisper runtime exceeds the {MAX_TRANSCRIPTION_RUNTIME_BYTES} byte cap"),
        ));
    }
    let mut file = match File::create(&part_path) {
        Ok(file) => file,
        Err(err) => {
            emit_event(emit, 0, total_bytes, PHASE_FAILED);
            return Err(TranscriptionError::io(format!(
                "Failed to create runtime download file: {err}"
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
            emit_event(emit, downloaded, total_bytes, PHASE_CANCELLED);
            return Err(TranscriptionError::cancelled());
        }
        let bytes = match chunk {
            Ok(chunk) => chunk,
            Err(err) => {
                drop(file);
                emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
                return Err(TranscriptionError::new(
                    ERR_TRANSCRIPTION_NETWORK,
                    format!("Whisper runtime download stream failed: {err}"),
                ));
            }
        };
        if downloaded.saturating_add(bytes.len() as u64) > MAX_TRANSCRIPTION_RUNTIME_BYTES {
            drop(file);
            emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
            return Err(TranscriptionError::new(
                ERR_TRANSCRIPTION_TOO_LARGE,
                format!("Whisper runtime exceeds the {MAX_TRANSCRIPTION_RUNTIME_BYTES} byte cap"),
            ));
        }
        if let Err(err) = file.write_all(&bytes) {
            drop(file);
            emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
            return Err(TranscriptionError::io(format!("Failed to write runtime file: {err}")));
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
        emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
        return Err(TranscriptionError::io(format!("Failed to flush runtime file: {err}")));
    }
    drop(file);

    if cancel_flag.load(Ordering::SeqCst) {
        emit_event(emit, downloaded, total_bytes, PHASE_CANCELLED);
        return Err(TranscriptionError::cancelled());
    }

    if let Err(err) = extract_runtime_archive(&part_path, &staging_dir, &active_asset) {
        emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
        return Err(err);
    }
    let _ = fs::remove_file(&part_path);
    let binary_path = staging_dir.join(active_asset.binary_name);
    let binary_path = if binary_path.is_file() {
        binary_path
    } else {
        find_file_recursive(&staging_dir, active_asset.binary_name).ok_or_else(|| {
            let error = TranscriptionError::new(
                ERR_RUNTIME_FAILED,
                format!("Extracted whisper runtime is missing {}", active_asset.binary_name),
            );
            emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
            error
        })?
    };
    if let Err(err) = promote_runtime_binary_parent(&staging_dir, &binary_path) {
        emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
        return Err(err);
    }
    let promoted_binary = staging_dir.join(active_asset.binary_name);
    if !promoted_binary.is_file()
        && find_file_recursive(&staging_dir, active_asset.binary_name).is_none()
    {
        emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
        return Err(TranscriptionError::new(
            ERR_RUNTIME_FAILED,
            format!("Extracted whisper runtime is missing {}", active_asset.binary_name),
        ));
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        if let Ok(metadata) = fs::metadata(&promoted_binary) {
            let mut permissions = metadata.permissions();
            permissions.set_mode(0o755);
            let _ = fs::set_permissions(&promoted_binary, permissions);
        }
    }
    if final_dir.exists() {
        fs::remove_dir_all(&final_dir).map_err(|err| {
            emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
            TranscriptionError::io(format!("Failed to replace whisper runtime: {err}"))
        })?;
    }
    if let Err(err) = fs::rename(&staging_dir, &final_dir) {
        emit_event(emit, downloaded, total_bytes, PHASE_FAILED);
        return Err(TranscriptionError::io(format!("Failed to install whisper runtime: {err}")));
    }
    guard.keep = true;
    emit_event(emit, downloaded, total_bytes, PHASE_COMPLETED);
    Ok(())
}

#[tauri::command(rename_all = "camelCase")]
pub fn get_transcription_runtime_status(
    state: State<'_, AppState>,
) -> Result<TranscriptionRuntimeStatus, CommandError> {
    Ok(transcription_runtime_status_for(&state.app_data_dir))
}

#[tauri::command(rename_all = "camelCase")]
pub async fn download_transcription_runtime(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
) -> Result<TranscriptionRuntimeStatus, CommandError> {
    let app_data_dir = state.app_data_dir.clone();
    let asset = whisper_runtime_asset_for(std::env::consts::OS, std::env::consts::ARCH)
        .ok_or_else(|| {
            CommandError::coded(
                ERR_RUNTIME_UNSUPPORTED,
                "Automatic whisper-cli download is not available for this platform.",
            )
        })?;
    if managed_runtime_binary(&app_data_dir).is_some() {
        return Ok(transcription_runtime_status_for(&app_data_dir));
    }
    if !begin_model_download(WHISPER_RUNTIME_ID) {
        return Err(CommandError::coded(
            ERR_INVALID_INPUT,
            "The whisper-cli runtime is already downloading",
        ));
    }
    let transfer_id = WHISPER_RUNTIME_TRANSFER_ID.to_string();
    let cancel_flag = register_transfer(&transfer_id);
    let _guard = ModelTransferGuard {
        model_id: WHISPER_RUNTIME_ID.to_string(),
        transfer_id: transfer_id.clone(),
    };
    let client = download_client();
    let result = perform_runtime_download(
        &client,
        &app_data_dir,
        &asset,
        &transfer_id,
        cancel_flag,
        &mut |event| {
            let _ = app.emit(AUDIOBOOK_TRANSCRIPTION_RUNTIME_PROGRESS_EVENT, event);
        },
    )
    .await;
    match result {
        Ok(()) => Ok(transcription_runtime_status_for(&app_data_dir)),
        Err(err) => {
            let _ = app.emit(
                AUDIOBOOK_TRANSCRIPTION_RUNTIME_PROGRESS_EVENT,
                TranscriptionRuntimeProgress {
                    transfer_id,
                    bytes_downloaded: 0,
                    total_bytes: asset.approx_size_bytes,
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
pub fn cancel_transcription_runtime_download() -> Result<bool, CommandError> {
    Ok(cancel_transfer(WHISPER_RUNTIME_TRANSFER_ID))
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
    if spec.engine == tinyasr_engine::TINYASR_ENGINE_NAME {
        let dir = model_dir(app_data_dir, spec);
        tinyasr_engine::is_tinyasr_pack_installed(&dir)
    } else if spec.archive {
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
    if spec.engine == tinyasr_engine::TINYASR_ENGINE_NAME || spec.archive {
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

fn map_tinyasr_error(err: TinyAsrError) -> TranscriptionError {
    let code = match err.kind {
        TinyAsrErrorKind::InvalidInput => ERR_INVALID_INPUT,
        TinyAsrErrorKind::ChecksumMismatch => ERR_CHECKSUM_MISMATCH,
        TinyAsrErrorKind::TooLarge => ERR_TRANSCRIPTION_TOO_LARGE,
        TinyAsrErrorKind::AudioDecode | TinyAsrErrorKind::RuntimeFailed => ERR_RUNTIME_FAILED,
        TinyAsrErrorKind::OutputMissing => ERR_OUTPUT_MISSING,
        TinyAsrErrorKind::Cancelled => ERR_TRANSCRIPTION_CANCELLED,
        TinyAsrErrorKind::Io => ERR_IO,
    };
    TranscriptionError::new(code, err.detail)
}

async fn perform_tinyasr_pack_download(
    client: &reqwest::Client,
    app_data_dir: &Path,
    spec: &TranscriptionModelSpec,
    pack_files: &[TinyAsrPackFile],
    transfer_id: &str,
    cancel_flag: Arc<AtomicBool>,
    emit: &mut impl FnMut(TranscriptionDownloadProgress),
) -> Result<(), TranscriptionError> {
    let dir = model_dir(app_data_dir, spec);
    fs::create_dir_all(&dir).map_err(|err| {
        TranscriptionError::io(format!("Failed to prepare transcription model directory: {err}"))
    })?;

    let mut total_bytes: u64 =
        pack_files.iter().map(|file| file.approx_bytes).sum::<u64>().max(spec.approx_size_bytes);
    let mut downloaded_total = 0_u64;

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

    emit_event(emit, 0, total_bytes, PHASE_PROGRESS);

    let mut last_emit = Instant::now();
    let mut last_emitted_bytes = 0_u64;

    for pack_file in pack_files {
        if cancel_flag.load(Ordering::SeqCst) {
            emit_event(emit, downloaded_total, total_bytes, PHASE_CANCELLED);
            return Err(TranscriptionError::cancelled());
        }

        let response = match client.get(pack_file.url).send().await {
            Ok(response) => response,
            Err(err) => {
                if !pack_file.required {
                    continue;
                }
                emit_event(emit, downloaded_total, total_bytes, PHASE_FAILED);
                return Err(TranscriptionError::new(
                    ERR_TRANSCRIPTION_NETWORK,
                    format!("TinyASR download failed for {}: {err}", pack_file.compressed_name),
                ));
            }
        };

        if !response.status().is_success() {
            let status = response.status().as_u16();
            if !pack_file.required && is_missing_asset_status(status) {
                total_bytes = total_bytes.saturating_sub(pack_file.approx_bytes);
                continue;
            }
            emit_event(emit, downloaded_total, total_bytes, PHASE_FAILED);
            return Err(TranscriptionError::new(
                &format!("{ERR_HTTP_PREFIX}{status}"),
                format!(
                    "TinyASR download failed for {} with HTTP {status}",
                    pack_file.compressed_name
                ),
            ));
        }

        if let Some(content_length) = response.content_length().filter(|len| *len > 0) {
            if content_length > pack_file.approx_bytes {
                total_bytes = total_bytes.saturating_add(content_length - pack_file.approx_bytes);
            }
        }
        if total_bytes > MAX_TRANSCRIPTION_MODEL_BYTES {
            emit_event(emit, downloaded_total, total_bytes, PHASE_FAILED);
            return Err(TranscriptionError::new(
                ERR_TRANSCRIPTION_TOO_LARGE,
                format!("Transcription model exceeds the {MAX_TRANSCRIPTION_MODEL_BYTES} byte cap"),
            ));
        }

        let part_path = dir.join(format!("{}.part", pack_file.compressed_name));
        let _ = fs::remove_file(&part_path);
        let mut file = match File::create(&part_path) {
            Ok(file) => file,
            Err(err) => {
                emit_event(emit, downloaded_total, total_bytes, PHASE_FAILED);
                return Err(TranscriptionError::io(format!(
                    "Failed to create model download file: {err}"
                )));
            }
        };

        let mut stream = response.bytes_stream();
        let mut file_downloaded = 0_u64;
        while let Some(chunk) = stream.next().await {
            if cancel_flag.load(Ordering::SeqCst) {
                drop(file);
                let _ = fs::remove_file(&part_path);
                emit_event(emit, downloaded_total, total_bytes, PHASE_CANCELLED);
                return Err(TranscriptionError::cancelled());
            }
            let bytes = match chunk {
                Ok(chunk) => chunk,
                Err(err) => {
                    drop(file);
                    let _ = fs::remove_file(&part_path);
                    emit_event(emit, downloaded_total, total_bytes, PHASE_FAILED);
                    return Err(TranscriptionError::new(
                        ERR_TRANSCRIPTION_NETWORK,
                        format!("TinyASR download stream failed: {err}"),
                    ));
                }
            };
            let next_total = downloaded_total.saturating_add(bytes.len() as u64);
            if next_total > MAX_TRANSCRIPTION_MODEL_BYTES {
                drop(file);
                let _ = fs::remove_file(&part_path);
                emit_event(emit, downloaded_total, total_bytes, PHASE_FAILED);
                return Err(TranscriptionError::new(
                    ERR_TRANSCRIPTION_TOO_LARGE,
                    format!(
                        "Transcription model exceeds the {MAX_TRANSCRIPTION_MODEL_BYTES} byte cap"
                    ),
                ));
            }
            if let Err(err) = file.write_all(&bytes) {
                drop(file);
                let _ = fs::remove_file(&part_path);
                emit_event(emit, downloaded_total, total_bytes, PHASE_FAILED);
                return Err(TranscriptionError::io(format!("Failed to write model file: {err}")));
            }
            file_downloaded = file_downloaded.saturating_add(bytes.len() as u64);
            downloaded_total = next_total;
            if total_bytes < downloaded_total {
                total_bytes = downloaded_total;
            }
            if should_emit(
                last_emit.elapsed().as_millis(),
                downloaded_total.saturating_sub(last_emitted_bytes),
            ) {
                last_emit = Instant::now();
                last_emitted_bytes = downloaded_total;
                emit_event(emit, downloaded_total, total_bytes, PHASE_PROGRESS);
            }
        }
        if let Err(err) = file.flush() {
            drop(file);
            let _ = fs::remove_file(&part_path);
            emit_event(emit, downloaded_total, total_bytes, PHASE_FAILED);
            return Err(TranscriptionError::io(format!("Failed to flush model file: {err}")));
        }
        drop(file);

        if cancel_flag.load(Ordering::SeqCst) {
            let _ = fs::remove_file(&part_path);
            emit_event(emit, downloaded_total, total_bytes, PHASE_CANCELLED);
            return Err(TranscriptionError::cancelled());
        }

        let dest_path = dir.join(pack_file.output_name);
        let verify_result = tinyasr_engine::verify_and_decompress_gz(
            &part_path,
            pack_file.sha256,
            &dest_path,
            tinyasr_engine::MAX_TINYASR_DECOMPRESSED_BYTES,
        );
        let _ = fs::remove_file(&part_path);
        if let Err(err) = verify_result {
            emit_event(emit, downloaded_total, total_bytes, PHASE_FAILED);
            return Err(map_tinyasr_error(err));
        }
        let _ = file_downloaded;
    }

    emit_event(emit, downloaded_total, total_bytes.max(downloaded_total), PHASE_COMPLETED);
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
    if let Some(pack_files) = tinyasr_engine::tinyasr_pack_files(spec.id) {
        return perform_tinyasr_pack_download(
            client,
            app_data_dir,
            spec,
            pack_files,
            transfer_id,
            cancel_flag,
            emit,
        )
        .await;
    }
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

    let candidate_urls: Vec<&str> =
        std::iter::once(spec.download_url).chain(spec.fallback_urls.iter().copied()).collect();
    let mut selected_response: Option<reqwest::Response> = None;
    let mut last_error: Option<TranscriptionError> = None;
    for (index, url) in candidate_urls.iter().enumerate() {
        if cancel_flag.load(Ordering::SeqCst) {
            emit_event(emit, 0, spec.approx_size_bytes, PHASE_CANCELLED);
            return Err(TranscriptionError::cancelled());
        }
        let has_more = index + 1 < candidate_urls.len();
        match client.get(*url).send().await {
            Ok(response) => {
                if response.status().is_success() {
                    selected_response = Some(response);
                    break;
                }
                let status = response.status().as_u16();
                last_error = Some(TranscriptionError::new(
                    &format!("{ERR_HTTP_PREFIX}{status}"),
                    format!("Model download failed with HTTP {status}"),
                ));
                if !has_more || !is_recoverable_model_status(status) {
                    break;
                }
            }
            Err(err) => {
                last_error = Some(TranscriptionError::new(
                    ERR_TRANSCRIPTION_NETWORK,
                    format!("Model download request failed: {err}"),
                ));
                if !has_more {
                    break;
                }
            }
        }
    }
    let response = match selected_response {
        Some(response) => response,
        None => {
            let error = last_error.unwrap_or_else(|| {
                TranscriptionError::new(
                    ERR_TRANSCRIPTION_NETWORK,
                    "Model download failed with no available URLs",
                )
            });
            emit_event(emit, 0, spec.approx_size_bytes, PHASE_FAILED);
            return Err(error);
        }
    };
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
    fn transcribe_cancellable(
        &self,
        request: &TranscriptionRequest,
        cancel: &AtomicBool,
    ) -> Result<String, TranscriptionError> {
        if cancel.load(Ordering::Relaxed) {
            return Err(TranscriptionError::new(
                ERR_TRANSCRIPTION_CANCELLED,
                "Audiobook transcription cancelled",
            ));
        }
        self.transcribe(request)
    }
}

fn active_transcription_slot() -> &'static Mutex<Option<Arc<AtomicBool>>> {
    static SLOT: OnceLock<Mutex<Option<Arc<AtomicBool>>>> = OnceLock::new();
    SLOT.get_or_init(|| Mutex::new(None))
}

struct ActiveTranscriptionGuard {
    cancel: Arc<AtomicBool>,
}

impl ActiveTranscriptionGuard {
    fn register() -> Self {
        let cancel = Arc::new(AtomicBool::new(false));
        if let Ok(mut guard) = active_transcription_slot().lock() {
            if let Some(prev) = guard.replace(Arc::clone(&cancel)) {
                prev.store(true, Ordering::Relaxed);
            }
        }
        Self { cancel }
    }

    fn cancel_flag(&self) -> Arc<AtomicBool> {
        Arc::clone(&self.cancel)
    }
}

impl Drop for ActiveTranscriptionGuard {
    fn drop(&mut self) {
        if let Ok(mut guard) = active_transcription_slot().lock() {
            if guard.as_ref().is_some_and(|current| Arc::ptr_eq(current, &self.cancel)) {
                *guard = None;
            }
        }
    }
}

/// Signals any in-flight audiobook chapter transcription to abort immediately.
pub fn cancel_active_transcription() -> bool {
    if let Ok(guard) = active_transcription_slot().lock() {
        if let Some(flag) = guard.as_ref() {
            flag.store(true, Ordering::Relaxed);
            return true;
        }
    }
    false
}

fn run_command_cancellable(
    binary: &Path,
    args: &[String],
    cancel: &AtomicBool,
    engine_label: &str,
) -> Result<Output, TranscriptionError> {
    if cancel.load(Ordering::Relaxed) {
        return Err(TranscriptionError::new(
            ERR_TRANSCRIPTION_CANCELLED,
            "Audiobook transcription cancelled",
        ));
    }
    let mut child = Command::new(binary)
        .args(args)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .map_err(|err| {
            TranscriptionError::new(
                ERR_RUNTIME_FAILED,
                format!("Failed to run {engine_label}: {err}"),
            )
        })?;

    let stdout_handle = child.stdout.take().map(|mut pipe| {
        std::thread::spawn(move || {
            let mut buf = Vec::new();
            let _ = pipe.read_to_end(&mut buf);
            buf
        })
    });
    let stderr_handle = child.stderr.take().map(|mut pipe| {
        std::thread::spawn(move || {
            let mut buf = Vec::new();
            let _ = pipe.read_to_end(&mut buf);
            buf
        })
    });

    let status = loop {
        if cancel.load(Ordering::Relaxed) {
            let _ = child.kill();
            let _ = child.wait();
            if let Some(h) = stdout_handle {
                let _ = h.join();
            }
            if let Some(h) = stderr_handle {
                let _ = h.join();
            }
            return Err(TranscriptionError::new(
                ERR_TRANSCRIPTION_CANCELLED,
                "Audiobook transcription cancelled",
            ));
        }
        match child.try_wait() {
            Ok(Some(exit_status)) => break exit_status,
            Ok(None) => std::thread::sleep(Duration::from_millis(50)),
            Err(err) => {
                let _ = child.kill();
                let _ = child.wait();
                return Err(TranscriptionError::new(
                    ERR_RUNTIME_FAILED,
                    format!("Failed while waiting for {engine_label}: {err}"),
                ));
            }
        }
    };

    let stdout = stdout_handle.and_then(|h| h.join().ok()).unwrap_or_default();
    let stderr = stderr_handle.and_then(|h| h.join().ok()).unwrap_or_default();
    Ok(Output { status, stdout, stderr })
}

pub struct WhisperEngine {
    managed_runtime: Option<PathBuf>,
}
pub struct ParakeetEngine;
pub struct TinyAsrEngine;

fn executable_candidates(name: &str) -> Vec<String> {
    if cfg!(windows) {
        vec![format!("{name}.exe"), name.to_string()]
    } else {
        vec![name.to_string()]
    }
}

fn find_runtime_binary_with_managed(
    env_key: &str,
    names: &[&str],
    managed: Option<&Path>,
) -> Option<PathBuf> {
    if let Some(override_path) = std::env::var_os(env_key) {
        let path = PathBuf::from(override_path);
        if path.is_file() {
            return Some(path);
        }
    }
    if let Some(path) = managed.filter(|path| path.is_file()) {
        return Some(path.to_path_buf());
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

fn find_runtime_binary(env_key: &str, names: &[&str]) -> Option<PathBuf> {
    find_runtime_binary_with_managed(env_key, names, None)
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

fn parse_vtt_timestamp_ms(raw: &str) -> Option<i64> {
    let value = raw.trim().replace(',', ".");
    let parts: Vec<&str> = value.split(':').collect();
    if parts.len() < 2 || parts.len() > 3 {
        return None;
    }
    let seconds: f64 = parts.last()?.trim().parse().ok()?;
    let minutes: i64 = parts.get(parts.len() - 2)?.trim().parse().ok()?;
    let hours: i64 = if parts.len() == 3 { parts.first()?.trim().parse().ok()? } else { 0 };
    if !seconds.is_finite() || seconds < 0.0 || minutes < 0 || hours < 0 {
        return None;
    }
    Some(((hours * 3600 + minutes * 60) as f64 * 1000.0 + seconds * 1000.0).round() as i64)
}

fn json_value_i64(value: &serde_json::Value) -> Option<i64> {
    if let Some(number) = value.as_i64() {
        return Some(number);
    }
    if let Some(number) = value.as_u64() {
        return i64::try_from(number).ok();
    }
    if let Some(number) = value.as_f64() {
        if number.is_finite() {
            return Some(number.round() as i64);
        }
    }
    value.as_str().and_then(|text| {
        let trimmed = text.trim();
        trimmed.parse::<i64>().ok().or_else(|| parse_vtt_timestamp_ms(trimmed))
    })
}

fn whisper_token_timing(token: &serde_json::Value) -> Option<(i64, i64)> {
    if let Some(offsets) = token.get("offsets").and_then(serde_json::Value::as_object) {
        let from = offsets.get("from").and_then(json_value_i64)?;
        let to = offsets.get("to").and_then(json_value_i64)?;
        return Some((from, to));
    }
    if let Some(timestamps) = token.get("timestamps").and_then(serde_json::Value::as_object) {
        let from = timestamps.get("from").and_then(json_value_i64)?;
        let to = timestamps.get("to").and_then(json_value_i64)?;
        return Some((from, to));
    }
    for (from_key, to_key) in [("start_ms", "end_ms"), ("startMs", "endMs"), ("from", "to")] {
        if let (Some(from), Some(to)) = (
            token.get(from_key).and_then(json_value_i64),
            token.get(to_key).and_then(json_value_i64),
        ) {
            return Some((from, to));
        }
    }
    let t0 = token.get("t0").and_then(json_value_i64)?;
    let t1 = token.get("t1").and_then(json_value_i64)?;
    Some((t0.saturating_mul(10), t1.saturating_mul(10)))
}

#[derive(Debug, Clone)]
struct WhisperWordToken {
    text: String,
    start_ms: i64,
    end_ms: i64,
}

fn is_special_whisper_token(text: &str) -> bool {
    let trimmed = text.trim();
    trimmed.is_empty()
        || trimmed.starts_with("<|")
        || trimmed.starts_with("[_")
        || (trimmed.starts_with('[') && trimmed.ends_with(']'))
}

fn is_punctuation_only(text: &str) -> bool {
    !text.is_empty() && text.chars().all(|ch| !ch.is_alphanumeric())
}

fn escape_vtt_text(text: &str) -> String {
    text.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

fn raw_whisper_token_entries(root: &serde_json::Value) -> Vec<(String, Option<(i64, i64)>)> {
    let mut entries = Vec::new();
    for key in ["transcription", "segments"] {
        let Some(segments) = root.get(key).and_then(serde_json::Value::as_array) else {
            continue;
        };
        for segment in segments {
            let segment_timing = whisper_token_timing(segment);
            if let Some(tokens) = segment.get("tokens").and_then(serde_json::Value::as_array) {
                if !tokens.is_empty() {
                    for token in tokens {
                        let text = token
                            .get("text")
                            .or_else(|| token.get("token"))
                            .and_then(serde_json::Value::as_str)
                            .unwrap_or("");
                        entries.push((
                            text.to_string(),
                            whisper_token_timing(token).or(segment_timing),
                        ));
                    }
                    continue;
                }
            }
            let text = segment.get("text").and_then(serde_json::Value::as_str).unwrap_or("");
            entries.push((text.to_string(), segment_timing));
        }
        break;
    }
    if entries.is_empty() {
        if let Some(tokens) = root.get("tokens").and_then(serde_json::Value::as_array) {
            for token in tokens {
                let text = token
                    .get("text")
                    .or_else(|| token.get("token"))
                    .and_then(serde_json::Value::as_str)
                    .unwrap_or("");
                entries.push((text.to_string(), whisper_token_timing(token)));
            }
        }
    }
    entries
}

fn whisper_words_from_json(root: &serde_json::Value) -> Vec<WhisperWordToken> {
    let mut words: Vec<WhisperWordToken> = Vec::new();
    let mut last_end = 0_i64;
    for (raw_text, timing) in raw_whisper_token_entries(root) {
        if is_special_whisper_token(&raw_text) {
            continue;
        }
        let trimmed = raw_text.trim();
        if trimmed.is_empty() {
            continue;
        }
        let had_leading_space = raw_text.chars().next().map(char::is_whitespace).unwrap_or(false);
        let (start, end) = timing.unwrap_or((last_end, last_end));
        let start = start.max(0);
        let end = end.max(start);
        let pieces: Vec<&str> = trimmed.split_whitespace().collect();
        let total_chars: usize =
            pieces.iter().map(|piece| piece.chars().count()).sum::<usize>().max(1);
        let duration = end - start;
        let mut consumed_chars = 0_usize;
        for (piece_index, piece) in pieces.iter().enumerate() {
            let piece_chars = piece.chars().count();
            let from_offset = consumed_chars;
            let to_offset = consumed_chars + piece_chars;
            consumed_chars = to_offset;
            let piece_start = if pieces.len() == 1 {
                start
            } else {
                start + (duration as f64 * from_offset as f64 / total_chars as f64).round() as i64
            };
            let piece_end = if piece_index + 1 == pieces.len() {
                end
            } else {
                start + (duration as f64 * to_offset as f64 / total_chars as f64).round() as i64
            };
            let attach_to_previous =
                !words.is_empty() && (!had_leading_space || is_punctuation_only(piece));
            if attach_to_previous {
                let previous = words.last_mut().unwrap();
                previous.text.push_str(piece);
                previous.end_ms = previous.end_ms.max(piece_end);
                last_end = previous.end_ms;
                continue;
            }
            let min_start = previous_end(&words);
            words.push(WhisperWordToken {
                text: (*piece).to_string(),
                start_ms: piece_start.max(min_start),
                end_ms: piece_end.max(piece_start),
            });
            last_end = words.last().map(|word| word.end_ms).unwrap_or(0);
        }
    }
    words
}

fn previous_end(words: &[WhisperWordToken]) -> i64 {
    words.last().map(|word| word.end_ms).unwrap_or(0)
}

fn whisper_word_tokens_to_vtt(json: &str, duration_ms: i64) -> Option<String> {
    let root: serde_json::Value = serde_json::from_str(json).ok()?;
    let mut words = whisper_words_from_json(&root);
    if words.is_empty() {
        return None;
    }
    if words.iter().all(|word| word.start_ms == 0 && word.end_ms == 0) && duration_ms > 0 {
        let total_chars: i64 = words
            .iter()
            .map(|word| i64::try_from(word.text.chars().count()).unwrap_or(1).max(1))
            .sum::<i64>()
            .max(1);
        let mut accumulated = 0_i64;
        let mut cursor = 0_i64;
        for word in &mut words {
            let weight = i64::try_from(word.text.chars().count()).unwrap_or(1).max(1);
            accumulated += weight;
            let end = if accumulated >= total_chars {
                duration_ms
            } else {
                (duration_ms as f64 * accumulated as f64 / total_chars as f64).round() as i64
            };
            word.start_ms = cursor;
            word.end_ms = end.max(cursor + 1);
            cursor = word.end_ms;
        }
    }
    let mut groups: Vec<Vec<WhisperWordToken>> = Vec::new();
    let mut current: Vec<WhisperWordToken> = Vec::new();
    for (index, word) in words.iter().enumerate() {
        current.push(word.clone());
        let next = words.get(index + 1);
        let ends_sentence = word
            .text
            .trim_end()
            .chars()
            .last()
            .map(|ch| matches!(ch, '.' | '!' | '?' | '…'))
            .unwrap_or(false);
        let pause_break = next
            .map(|following| following.start_ms.saturating_sub(word.end_ms) > 1200)
            .unwrap_or(true);
        let too_long = current.len() >= 16;
        if (ends_sentence || pause_break || too_long) && !current.is_empty() {
            groups.push(std::mem::take(&mut current));
        }
    }
    if !current.is_empty() {
        groups.push(current);
    }
    if groups.is_empty() {
        return None;
    }
    let mut out = String::from("WEBVTT\n\n");
    for group in groups {
        let first = group.first()?;
        let last = group.last()?;
        let start = first.start_ms.max(0);
        let end = last.end_ms.max(start + 1);
        let mut text = String::new();
        for (index, word) in group.iter().enumerate() {
            if index > 0 {
                text.push(' ');
            }
            text.push_str(&format!(
                "<{}>{}",
                format_vtt_timestamp(word.start_ms.max(0)),
                escape_vtt_text(&word.text)
            ));
        }
        out.push_str(&format!(
            "{} --> {}\n{}\n\n",
            format_vtt_timestamp(start),
            format_vtt_timestamp(end),
            text
        ));
    }
    Some(out)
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
        "-ojf".to_string(),
    ]
}

impl TranscriptionEngine for WhisperEngine {
    fn engine_name(&self) -> &'static str {
        "whisper"
    }

    fn transcribe(&self, request: &TranscriptionRequest) -> Result<String, TranscriptionError> {
        let never = AtomicBool::new(false);
        self.transcribe_cancellable(request, &never)
    }

    fn transcribe_cancellable(
        &self,
        request: &TranscriptionRequest,
        cancel: &AtomicBool,
    ) -> Result<String, TranscriptionError> {
        let binary = find_runtime_binary_with_managed(
            "NEXO_WHISPER_BIN",
            &["whisper-cli", "whisper"],
            self.managed_runtime.as_deref(),
        )
        .ok_or_else(|| {
            TranscriptionError::new(
                ERR_RUNTIME_MISSING,
                "Whisper runtime is not installed. Download the runtime in Settings or install whisper.cpp and make whisper-cli (or whisper) available on PATH or beside the app.",
            )
        })?;
        let output_base =
            std::env::temp_dir().join(format!("nexo-whisper-{}", uuid::Uuid::new_v4()));
        let vtt_path = PathBuf::from(format!("{}.vtt", output_base.to_string_lossy()));
        let json_path = PathBuf::from(format!("{}.json", output_base.to_string_lossy()));
        let args = whisper_args(request, &output_base);
        let mut output = match run_command_cancellable(&binary, &args, cancel, "Whisper") {
            Ok(out) => out,
            Err(err) => {
                let _ = fs::remove_file(&vtt_path);
                let _ = fs::remove_file(&json_path);
                return Err(err);
            }
        };
        if !output.status.success() && args.iter().any(|arg| arg == "-ojf") {
            let fallback_args: Vec<String> =
                args.iter().filter(|arg| arg.as_str() != "-ojf").cloned().collect();
            match run_command_cancellable(&binary, &fallback_args, cancel, "Whisper") {
                Ok(fallback) if fallback.status.success() => {
                    output = fallback;
                }
                Err(err) if err.code == ERR_TRANSCRIPTION_CANCELLED => {
                    let _ = fs::remove_file(&vtt_path);
                    let _ = fs::remove_file(&json_path);
                    return Err(err);
                }
                _ => {}
            }
        }
        let file_content = fs::read_to_string(&vtt_path).ok();
        let json_content = fs::read_to_string(&json_path).ok();
        let _ = fs::remove_file(&vtt_path);
        let _ = fs::remove_file(&json_path);
        if !output.status.success() {
            return Err(TranscriptionError::new(
                ERR_RUNTIME_FAILED,
                format!("Whisper exited with an error: {}", stderr_summary(&output)),
            ));
        }
        if let Some(json) = json_content.filter(|content| !content.trim().is_empty()) {
            if let Some(vtt) = whisper_word_tokens_to_vtt(&json, request.duration_ms) {
                return ensure_webvtt_output(&vtt, request.duration_ms);
            }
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
        let never = AtomicBool::new(false);
        self.transcribe_cancellable(request, &never)
    }

    fn transcribe_cancellable(
        &self,
        request: &TranscriptionRequest,
        cancel: &AtomicBool,
    ) -> Result<String, TranscriptionError> {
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
        let output = run_command_cancellable(&binary, &args, cancel, "Parakeet")?;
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

impl TranscriptionEngine for TinyAsrEngine {
    fn engine_name(&self) -> &'static str {
        tinyasr_engine::TINYASR_ENGINE_NAME
    }

    fn transcribe(&self, request: &TranscriptionRequest) -> Result<String, TranscriptionError> {
        let never = AtomicBool::new(false);
        self.transcribe_cancellable(request, &never)
    }

    fn transcribe_cancellable(
        &self,
        request: &TranscriptionRequest,
        cancel: &AtomicBool,
    ) -> Result<String, TranscriptionError> {
        tinyasr_engine::transcribe_audio_file_cancellable(
            &request.model_path,
            &request.audio_path,
            request.language.as_deref(),
            request.duration_ms,
            cancel,
        )
        .map_err(map_tinyasr_error)
    }
}

pub fn resolve_engine(engine_name: &str) -> Option<Box<dyn TranscriptionEngine>> {
    resolve_engine_for(engine_name, None)
}

pub fn resolve_engine_for(
    engine_name: &str,
    app_data_dir: Option<&Path>,
) -> Option<Box<dyn TranscriptionEngine>> {
    match engine_name {
        "whisper" => {
            Some(Box::new(WhisperEngine { managed_runtime: app_data_dir.map(runtime_binary_path) }))
        }
        "parakeet" => Some(Box::new(ParakeetEngine)),
        tinyasr_engine::TINYASR_ENGINE_NAME => Some(Box::new(TinyAsrEngine)),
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
    let engine = resolve_engine_for(spec.engine, Some(&app_data_dir)).ok_or_else(|| {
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
    let guard = ActiveTranscriptionGuard::register();
    let cancel_flag = guard.cancel_flag();
    let worker_cancel = Arc::clone(&cancel_flag);
    let raw_vtt = tokio::task::spawn_blocking(move || {
        engine.transcribe_cancellable(&request, &worker_cancel)
    })
    .await
    .map_err(|err| {
        CommandError::coded(ERR_RUNTIME_FAILED, format!("Transcription worker failed: {err}"))
    })?
    .map_err(|err| CommandError::coded(&err.code, err.to_string()))?;
    if cancel_flag.load(Ordering::Relaxed) {
        return Err(CommandError::coded(
            ERR_TRANSCRIPTION_CANCELLED,
            "Audiobook transcription cancelled",
        ));
    }
    let vtt_content = ensure_webvtt_output(&raw_vtt, duration_ms)
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))?;
    let transcript_path = transcript_path_for_audio(&audio_path);
    write_transcript_atomic(&transcript_path, &vtt_content)
        .map_err(|err| CommandError::coded(&err.code, err.to_string()))?;
    Ok(vtt_content)
}

#[tauri::command(rename_all = "camelCase")]
pub fn cancel_audiobook_transcription() -> Result<bool, CommandError> {
    Ok(cancel_active_transcription())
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
                start_ms: 0,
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

    #[test]
    fn runtime_path_resolution_uses_app_data_bin_whisper() {
        let root = temp_dir("runtime-path");
        let path = runtime_binary_path(&root);
        assert_eq!(path, root.join("bin").join("whisper").join(runtime_binary_name()));
        assert!(!path.exists());
        assert_eq!(managed_runtime_binary(&root), None);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, b"binary").unwrap();
        assert_eq!(managed_runtime_binary(&root), Some(path.clone()));
        assert_eq!(runtime_dir(&root), root.join("bin").join("whisper"));
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn runtime_asset_detection_maps_windows_macos_and_linux() {
        let windows = whisper_runtime_asset_for("windows", "x86_64").unwrap();
        assert_eq!(windows.platform, "windows");
        assert_eq!(windows.arch, "x64");
        assert_eq!(windows.asset_name, "whisper-bin-x64.zip");
        assert_eq!(windows.binary_name, "whisper-cli.exe");
        assert_eq!(windows.archive, "zip");
        assert!(windows.download_url.contains("github.com/ggml-org/whisper.cpp/releases/download"));
        assert!(windows.download_url.ends_with("/whisper-bin-x64.zip"));

        let linux = whisper_runtime_asset_for("linux", "x64").unwrap();
        assert_eq!(linux.platform, "linux");
        assert_eq!(linux.asset_name, "whisper-bin-ubuntu-x64.tar.gz");
        assert_eq!(linux.binary_name, "whisper-cli");
        assert_eq!(linux.archive, "tar.gz");

        let macos = whisper_runtime_asset_for("darwin", "aarch64").unwrap();
        assert_eq!(macos.platform, "macos");
        assert_eq!(macos.arch, "arm64");
        assert_eq!(macos.archive, "zip");

        assert!(whisper_runtime_asset_for("windows", "sparc").is_none());
        assert!(whisper_runtime_asset_for("unknown-os", "x64").is_none());
    }

    #[test]
    fn zip_entry_selection_prefers_shallow_real_binary() {
        let entries: Vec<String> = vec![
            "__MACOSX/whisper-bin/whisper-cli.exe".to_string(),
            "../whisper-cli.exe".to_string(),
            "whisper-bin/Release/whisper-cli.exe".to_string(),
            "whisper-bin/whisper-cli.exe".to_string(),
            "whisper-bin/ggml.dll".to_string(),
        ];
        assert_eq!(
            select_runtime_binary_entry(&entries, &["whisper-cli.exe", "whisper-cli"]),
            Some("whisper-bin/whisper-cli.exe".to_string())
        );
        let nested: Vec<String> = vec![
            "deep/nested/whisper-cli".to_string(),
            "release/whisper-cli".to_string(),
            "release/lib/libwhisper.so".to_string(),
        ];
        assert_eq!(
            select_runtime_binary_entry(&nested, &["whisper-cli"]),
            Some("release/whisper-cli".to_string())
        );
        assert_eq!(select_runtime_binary_entry(&nested, &["other-bin"]), None);
    }

    #[test]
    fn runtime_zip_extraction_rejects_path_traversal() {
        let root = temp_dir("runtime-zip-traversal");
        let zip_path = root.join("runtime.zip");
        let file = File::create(&zip_path).unwrap();
        let mut writer = zip::ZipWriter::new(file);
        let options = zip::write::SimpleFileOptions::default();
        writer.start_file("whisper-cli.exe", options).unwrap();
        writer.write_all(b"binary").unwrap();
        writer.start_file("../escape.txt", options).unwrap();
        writer.write_all(b"escaped").unwrap();
        writer.finish().unwrap();
        let asset = whisper_runtime_asset_for("windows", "x64").unwrap();
        let dest = root.join("staging");
        let err = extract_runtime_archive(&zip_path, &dest, &asset).unwrap_err();
        assert_eq!(err.code(), ERR_RUNTIME_FAILED);
        assert!(!root.join("escape.txt").exists());
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn runtime_status_reports_managed_binary_once_installed() {
        let root = temp_dir("runtime-status");
        let status = transcription_runtime_status_for(&root);
        assert!(status.approx_size_bytes > 0);
        assert!(!status.platform.is_empty());
        let path = runtime_binary_path(&root);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(&path, b"binary").unwrap();
        let installed = transcription_runtime_status_for(&root);
        assert!(installed.installed);
        assert_eq!(installed.binary_path.as_deref(), Some(path.to_string_lossy().as_ref()));
        let _ = fs::remove_dir_all(root);
    }
    #[test]
    fn whisper_word_json_tokens_convert_to_inline_timestamped_webvtt() {
        let json = r#"{
          "transcription": [
            {
              "offsets": { "from": 200, "to": 1050 },
              "text": " Hello world.",
              "tokens": [
                { "text": " Hello", "offsets": { "from": 200, "to": 600 } },
                { "text": " world", "offsets": { "from": 600, "to": 1000 } },
                { "text": ".", "offsets": { "from": 1000, "to": 1050 } }
              ]
            },
            {
              "offsets": { "from": 1200, "to": 2300 },
              "text": " Next sentence!",
              "tokens": [
                { "text": " Next", "offsets": { "from": 1200, "to": 1500 } },
                { "text": " sentence", "offsets": { "from": 1500, "to": 2200 } },
                { "text": "!", "offsets": { "from": 2200, "to": 2300 } }
              ]
            }
          ]
        }"#;
        let vtt = whisper_word_tokens_to_vtt(json, 5000).expect("expected word-level WebVTT");
        assert!(vtt.starts_with("WEBVTT\n"));
        assert!(vtt.contains("00:00:00.200 --> 00:00:01.050"));
        assert!(vtt.contains("<00:00:00.200>Hello <00:00:00.600>world."));
        assert!(vtt.contains("00:00:01.200 --> 00:00:02.300"));
        assert!(vtt.contains("<00:00:01.200>Next <00:00:01.500>sentence!"));
        assert_eq!(vtt.matches("-->").count(), 2);
        assert!(whisper_word_tokens_to_vtt("not json", 5000).is_none());
        assert!(whisper_word_tokens_to_vtt("{\"transcription\":[]}", 5000).is_none());
    }
    #[test]
    fn whisper_args_request_word_level_json_output_without_breaking_vtt_output() {
        let request = TranscriptionRequest {
            book_id: "b".to_string(),
            track_index: 0,
            audio_path: PathBuf::from("/books/001.mp3"),
            model_id: "whisper-base-q5_0".to_string(),
            model_path: PathBuf::from("/models/ggml-base-q5_0.bin"),
            language: None,
            duration_ms: 0,
        };
        let args = whisper_args(&request, Path::new("/tmp/out"));
        assert!(args.contains(&"-ovtt".to_string()));
        assert!(args.contains(&"-ojf".to_string()));
        assert_eq!(args.last().map(String::as_str), Some("-ojf"));
    }

    #[test]
    fn pick_whisper_runtime_asset_from_releases_skips_assetless_future_release() {
        let releases = serde_json::json!([
            {
                "tag_name": "v2.1.0",
                "draft": false,
                "assets": [
                    {
                        "name": "whisper-v2.1.0-xcframework.zip",
                        "browser_download_url": "https://github.com/ggml-org/whisper.cpp/releases/download/v2.1.0/whisper-v2.1.0-xcframework.zip",
                        "size": 12345678
                    }
                ]
            },
            {
                "tag_name": "v2.0.9-draft",
                "draft": true,
                "assets": [
                    {
                        "name": "whisper-bin-x64.zip",
                        "browser_download_url": "https://github.com/ggml-org/whisper.cpp/releases/download/v2.0.9-draft/whisper-bin-x64.zip",
                        "size": 9999999
                    }
                ]
            },
            {
                "tag_name": "v2.0.8",
                "draft": false,
                "assets": [
                    {
                        "name": "whisper-bin-win-cuda-12.4.0-x64.zip",
                        "browser_download_url": "https://github.com/ggml-org/whisper.cpp/releases/download/v2.0.8/whisper-bin-win-cuda-12.4.0-x64.zip",
                        "size": 80000000
                    },
                    {
                        "name": "whisper-blas-bin-x64.zip",
                        "browser_download_url": "https://github.com/ggml-org/whisper.cpp/releases/download/v2.0.8/whisper-blas-bin-x64.zip",
                        "size": 6000000
                    },
                    {
                        "name": "whisper-bin-x64.zip",
                        "browser_download_url": "https://github.com/ggml-org/whisper.cpp/releases/download/v2.0.8/whisper-bin-x64.zip",
                        "size": 5432100
                    },
                    {
                        "name": "whisper-bin-win-cpu-arm64.zip",
                        "browser_download_url": "https://github.com/ggml-org/whisper.cpp/releases/download/v2.0.8/whisper-bin-win-cpu-arm64.zip",
                        "size": 5100000
                    },
                    {
                        "name": "whisper-bin-ubuntu-x64.tar.gz",
                        "browser_download_url": "https://github.com/ggml-org/whisper.cpp/releases/download/v2.0.8/whisper-bin-ubuntu-x64.tar.gz",
                        "size": 4200000
                    }
                ]
            }
        ]);

        let win_x64 = pick_whisper_runtime_asset_from_releases(&releases, "windows", "x86_64")
            .expect("expected Windows x64 fallback from v2.0.8");
        assert_eq!(win_x64.asset_name, "whisper-bin-x64.zip");
        assert_eq!(
            win_x64.download_url,
            "https://github.com/ggml-org/whisper.cpp/releases/download/v2.0.8/whisper-bin-x64.zip"
        );
        assert_eq!(win_x64.binary_name, "whisper-cli.exe");
        assert_eq!(win_x64.archive, "zip");
        assert_eq!(win_x64.approx_size_bytes, 5_432_100);

        let win_arm64 = pick_whisper_runtime_asset_from_releases(&releases, "windows", "aarch64")
            .expect("expected Windows arm64 fallback");
        assert_eq!(win_arm64.asset_name, "whisper-bin-win-cpu-arm64.zip");
        assert_eq!(win_arm64.archive, "zip");

        let linux_x64 = pick_whisper_runtime_asset_from_releases(&releases, "linux", "x64")
            .expect("expected Linux x64 fallback");
        assert_eq!(linux_x64.asset_name, "whisper-bin-ubuntu-x64.tar.gz");
        assert_eq!(linux_x64.archive, "tar.gz");
        assert_eq!(linux_x64.binary_name, "whisper-cli");

        let macos = pick_whisper_runtime_asset_from_releases(&releases, "macos", "arm64")
            .expect("expected macOS asset from newest release v2.1.0");
        assert_eq!(macos.asset_name, "whisper-v2.1.0-xcframework.zip");
        assert_eq!(macos.archive, "zip");

        let renamed = serde_json::json!([
            {
                "tag_name": "v2.2.0",
                "draft": false,
                "assets": [
                    {
                        "name": "whisper-v2.2.0-win-x64.zip",
                        "browser_download_url": "https://example.com/whisper-v2.2.0-win-x64.zip",
                        "size": 6000000
                    },
                    {
                        "name": "whisper-v2.2.0-linux-x64.tar.gz",
                        "browser_download_url": "https://example.com/whisper-v2.2.0-linux-x64.tar.gz",
                        "size": 5000000
                    }
                ]
            }
        ]);
        let win_renamed = pick_whisper_runtime_asset_from_releases(&renamed, "windows", "x64")
            .expect("expected flexible Windows x64 match");
        assert_eq!(win_renamed.asset_name, "whisper-v2.2.0-win-x64.zip");
        let linux_renamed = pick_whisper_runtime_asset_from_releases(&renamed, "linux", "x64")
            .expect("expected flexible Linux x64 match");
        assert_eq!(linux_renamed.asset_name, "whisper-v2.2.0-linux-x64.tar.gz");
    }

    async fn spawn_ephemeral_http_server(
        routes: Vec<(String, u16, &'static str, Vec<u8>)>,
    ) -> (String, tokio::task::JoinHandle<()>) {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let base_url = format!("http://{addr}");
        let handle = tokio::spawn(async move {
            let max_requests = routes.len() + 2;
            for _ in 0..max_requests {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let mut buf = [0_u8; 2048];
                let n = socket.read(&mut buf).await.unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]);
                let path = req
                    .lines()
                    .next()
                    .and_then(|line| line.split_whitespace().nth(1))
                    .unwrap_or("/");
                let matched = routes.iter().find(|(route, _, _, _)| route == path);
                let (status, content_type, body) = match matched {
                    Some((_, status, content_type, body)) => {
                        (*status, *content_type, body.as_slice())
                    }
                    None => (404, "text/plain", b"Not Found".as_slice()),
                };
                let reason = match status {
                    200 => "OK",
                    404 => "Not Found",
                    _ => "Error",
                };
                let header = format!(
                    "HTTP/1.1 {status} {reason}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                let _ = socket.write_all(header.as_bytes()).await;
                let _ = socket.write_all(body).await;
                let _ = socket.shutdown().await;
            }
        });
        (base_url, handle)
    }

    #[tokio::test]
    async fn model_download_falls_back_to_secondary_url_on_404() {
        let payload = b"ggml-fallback-model-bytes".to_vec();
        let (base_url, server) = spawn_ephemeral_http_server(vec![
            ("/primary.bin".to_string(), 404, "text/plain", b"missing".to_vec()),
            ("/fallback.bin".to_string(), 200, "application/octet-stream", payload.clone()),
        ])
        .await;
        let primary_url: &'static str =
            Box::leak(format!("{base_url}/primary.bin").into_boxed_str());
        let fallback_url: &'static str =
            Box::leak(format!("{base_url}/fallback.bin").into_boxed_str());
        let fallback_slice: &'static [&'static str] = Box::leak(Box::new([fallback_url]));
        let spec = TranscriptionModelSpec {
            id: "test-whisper-fallback",
            engine: "whisper",
            label: "Test Whisper Fallback",
            approx_size_bytes: payload.len() as u64,
            languages: &["en"],
            download_url: primary_url,
            fallback_urls: fallback_slice,
            download_file: "ggml-base-q5_1.bin",
            is_default: false,
            archive: false,
        };
        let root = temp_dir("model-fallback");
        let client = reqwest::Client::new();
        let cancel_flag = Arc::new(AtomicBool::new(false));
        let mut phases = Vec::new();
        perform_model_download(
            &client,
            &root,
            &spec,
            "transcription:test-whisper-fallback",
            cancel_flag,
            &mut |event| phases.push(event.phase),
        )
        .await
        .expect("expected secondary URL fallback to succeed");

        let installed_path = model_download_file(&root, &spec);
        assert!(is_model_installed(&root, &spec));
        assert_eq!(model_local_path(&root, &spec), Some(installed_path.clone()));
        assert_eq!(fs::read(&installed_path).unwrap(), payload);
        assert_eq!(phases.last().copied(), Some(PHASE_COMPLETED));
        assert!(!phases.contains(&PHASE_FAILED));

        server.abort();
        let _ = fs::remove_dir_all(root);
    }

    #[tokio::test]
    async fn runtime_download_falls_back_to_github_releases_api_on_404() {
        let mut zip_bytes = Vec::new();
        {
            let cursor = std::io::Cursor::new(&mut zip_bytes);
            let mut writer = zip::ZipWriter::new(cursor);
            let options = zip::write::SimpleFileOptions::default();
            writer.start_file("whisper-bin/whisper-cli.exe", options).unwrap();
            writer.write_all(b"fake-whisper-cli-exe").unwrap();
            writer.finish().unwrap();
        }
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let base_url = format!("http://{addr}");
        let releases_json = serde_json::json!([
            {
                "tag_name": "v2.1.0",
                "draft": false,
                "assets": []
            },
            {
                "tag_name": "v2.0.8",
                "draft": false,
                "assets": [
                    {
                        "name": "whisper-bin-x64.zip",
                        "browser_download_url": format!("{base_url}/resolved/whisper-bin-x64.zip"),
                        "size": zip_bytes.len()
                    }
                ]
            }
        ])
        .to_string()
        .into_bytes();

        let routes = vec![
            ("/pinned/whisper-bin-x64.zip".to_string(), 404, "text/plain", b"missing".to_vec()),
            ("/releases".to_string(), 200, "application/json", releases_json),
            ("/resolved/whisper-bin-x64.zip".to_string(), 200, "application/zip", zip_bytes),
        ];
        let server = tokio::spawn(async move {
            use tokio::io::{AsyncReadExt, AsyncWriteExt};
            for _ in 0..5 {
                let Ok((mut socket, _)) = listener.accept().await else {
                    break;
                };
                let mut buf = [0_u8; 2048];
                let n = socket.read(&mut buf).await.unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]);
                let path = req
                    .lines()
                    .next()
                    .and_then(|line| line.split_whitespace().nth(1))
                    .unwrap_or("/");
                let matched = routes.iter().find(|(route, _, _, _)| route == path);
                let (status, content_type, body) = match matched {
                    Some((_, status, content_type, body)) => {
                        (*status, *content_type, body.as_slice())
                    }
                    None => (404, "text/plain", b"Not Found".as_slice()),
                };
                let reason = if status == 200 { "OK" } else { "Not Found" };
                let header = format!(
                    "HTTP/1.1 {status} {reason}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                let _ = socket.write_all(header.as_bytes()).await;
                let _ = socket.write_all(body).await;
                let _ = socket.shutdown().await;
            }
        });

        let root = temp_dir("runtime-api-fallback");
        let asset = WhisperRuntimeAsset {
            platform: "windows",
            arch: "x64",
            asset_name: "whisper-bin-x64.zip".to_string(),
            download_url: format!("{base_url}/pinned/whisper-bin-x64.zip"),
            binary_name: "whisper-cli.exe",
            archive: "zip",
            approx_size_bytes: WHISPER_RUNTIME_APPROX_BYTES,
        };
        let client = reqwest::Client::new();
        let cancel_flag = Arc::new(AtomicBool::new(false));
        let mut phases = Vec::new();
        perform_runtime_download_with_releases_api(
            &client,
            &root,
            &asset,
            &format!("{base_url}/releases"),
            WHISPER_RUNTIME_TRANSFER_ID,
            cancel_flag,
            &mut |event| phases.push(event.phase),
        )
        .await
        .expect("expected GitHub Releases API fallback to succeed");

        let installed = runtime_dir(&root).join("whisper-cli.exe");
        assert!(installed.is_file());
        assert_eq!(fs::read(&installed).unwrap(), b"fake-whisper-cli-exe");
        assert_eq!(phases.last().copied(), Some(PHASE_COMPLETED));
        assert!(!phases.contains(&PHASE_FAILED));

        server.abort();
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn tinyasr_runtime_is_always_installed_without_external_binaries() {
        let root = temp_dir("tinyasr-runtime");
        assert!(is_engine_runtime_installed(&root, tinyasr_engine::TINYASR_ENGINE_NAME));
        assert!(resolve_engine_for(tinyasr_engine::TINYASR_ENGINE_NAME, Some(&root)).is_some());
        let _ = fs::remove_dir_all(root);
    }

    fn gzip_bytes(raw: &[u8]) -> (Vec<u8>, String) {
        let mut encoder = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
        encoder.write_all(raw).unwrap();
        let gz = encoder.finish().unwrap();
        let sha = tinyasr_engine::sha256_hex_digest(&gz);
        (gz, sha)
    }

    #[tokio::test]
    async fn tinyasr_pack_download_verifies_sha256_decompresses_gz_and_marks_installed() {
        let (asr_gz, asr_sha) = gzip_bytes(b"fake-tinyasr-tzf-payload");
        let (vad_gz, vad_sha) = gzip_bytes(b"fake-silero-vad-onnx");
        let (par_gz, par_sha) = gzip_bytes(b"fake-tinypar-tpar");
        let (lid_gz, lid_sha) = gzip_bytes(b"fake-tinylid-bin");

        let (base_url, server) = spawn_ephemeral_http_server(vec![
            ("/en-es-it-pt.tzf.gz".to_string(), 200, "application/gzip", asr_gz.clone()),
            ("/silero_vad.onnx.gz".to_string(), 200, "application/gzip", vad_gz.clone()),
            ("/tinypar.tpar.gz".to_string(), 200, "application/gzip", par_gz.clone()),
            ("/tinylid.bin.gz".to_string(), 200, "application/gzip", lid_gz.clone()),
        ])
        .await;

        let leak = |s: String| -> &'static str { Box::leak(s.into_boxed_str()) };
        let pack = vec![
            TinyAsrPackFile {
                url: leak(format!("{base_url}/en-es-it-pt.tzf.gz")),
                compressed_name: "en-es-it-pt.tzf.gz",
                output_name: tinyasr_engine::TINYASR_ASR_FILENAME,
                approx_bytes: asr_gz.len() as u64,
                sha256: leak(asr_sha),
                required: true,
            },
            TinyAsrPackFile {
                url: leak(format!("{base_url}/silero_vad.onnx.gz")),
                compressed_name: "silero_vad.onnx.gz",
                output_name: tinyasr_engine::TINYASR_VAD_FILENAME,
                approx_bytes: vad_gz.len() as u64,
                sha256: leak(vad_sha),
                required: true,
            },
            TinyAsrPackFile {
                url: leak(format!("{base_url}/tinypar.tpar.gz")),
                compressed_name: "tinypar.tpar.gz",
                output_name: tinyasr_engine::TINYASR_PARA_FILENAME,
                approx_bytes: par_gz.len() as u64,
                sha256: leak(par_sha),
                required: false,
            },
            TinyAsrPackFile {
                url: leak(format!("{base_url}/tinylid.bin.gz")),
                compressed_name: "tinylid.bin.gz",
                output_name: tinyasr_engine::TINYASR_LID_FILENAME,
                approx_bytes: lid_gz.len() as u64,
                sha256: leak(lid_sha),
                required: false,
            },
        ];

        let spec = transcription_model_spec(tinyasr_engine::TINYASR_MODEL_ID).unwrap();
        let root = temp_dir("tinyasr-pack-ok");
        assert!(!is_model_installed(&root, spec));

        let client = reqwest::Client::new();
        let cancel_flag = Arc::new(AtomicBool::new(false));
        let mut phases = Vec::new();
        perform_tinyasr_pack_download(
            &client,
            &root,
            spec,
            &pack,
            "transcription:tinyasr-en-es-it-pt",
            cancel_flag,
            &mut |event| phases.push(event.phase),
        )
        .await
        .expect("tinyasr pack download should succeed");

        let dir = model_dir(&root, spec);
        assert!(is_model_installed(&root, spec));
        assert_eq!(model_local_path(&root, spec), Some(dir.clone()));
        assert_eq!(
            fs::read(dir.join(tinyasr_engine::TINYASR_ASR_FILENAME)).unwrap(),
            b"fake-tinyasr-tzf-payload"
        );
        assert_eq!(
            fs::read(dir.join(tinyasr_engine::TINYASR_VAD_FILENAME)).unwrap(),
            b"fake-silero-vad-onnx"
        );
        assert_eq!(
            fs::read(dir.join(tinyasr_engine::TINYASR_PARA_FILENAME)).unwrap(),
            b"fake-tinypar-tpar"
        );
        assert_eq!(
            fs::read(dir.join(tinyasr_engine::TINYASR_LID_FILENAME)).unwrap(),
            b"fake-tinylid-bin"
        );
        let info = model_info(&root, spec);
        assert!(info.installed);
        assert!(info.installed_bytes > 0);
        assert_eq!(phases.last().copied(), Some(PHASE_COMPLETED));
        assert!(!phases.contains(&PHASE_FAILED));

        server.abort();
        let _ = fs::remove_dir_all(root);
    }

    #[tokio::test]
    async fn tinyasr_pack_download_rejects_bad_sha256_and_leaves_model_uninstalled() {
        let (asr_gz, _) = gzip_bytes(b"corrupted-tinyasr-payload");
        let (base_url, server) = spawn_ephemeral_http_server(vec![(
            "/en-es-it-pt.tzf.gz".to_string(),
            200,
            "application/gzip",
            asr_gz.clone(),
        )])
        .await;
        let leak = |s: String| -> &'static str { Box::leak(s.into_boxed_str()) };
        let pack = vec![TinyAsrPackFile {
            url: leak(format!("{base_url}/en-es-it-pt.tzf.gz")),
            compressed_name: "en-es-it-pt.tzf.gz",
            output_name: tinyasr_engine::TINYASR_ASR_FILENAME,
            approx_bytes: asr_gz.len() as u64,
            sha256: "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
            required: true,
        }];

        let spec = transcription_model_spec(tinyasr_engine::TINYASR_MODEL_ID).unwrap();
        let root = temp_dir("tinyasr-pack-bad-sha");
        let client = reqwest::Client::new();
        let cancel_flag = Arc::new(AtomicBool::new(false));
        let mut phases = Vec::new();
        let err = perform_tinyasr_pack_download(
            &client,
            &root,
            spec,
            &pack,
            "transcription:tinyasr-en-es-it-pt",
            cancel_flag,
            &mut |event| phases.push(event.phase),
        )
        .await
        .unwrap_err();

        assert_eq!(err.code(), ERR_CHECKSUM_MISMATCH);
        assert!(!is_model_installed(&root, spec));
        assert_eq!(phases.last().copied(), Some(PHASE_FAILED));

        server.abort();
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn cancel_active_transcription_signals_registered_guard_and_clears_on_drop() {
        assert!(!cancel_active_transcription());
        {
            let guard = ActiveTranscriptionGuard::register();
            let flag = guard.cancel_flag();
            assert!(!flag.load(Ordering::Relaxed));
            assert!(cancel_active_transcription());
            assert!(flag.load(Ordering::Relaxed));
        }
        assert!(!cancel_active_transcription());
    }
}
