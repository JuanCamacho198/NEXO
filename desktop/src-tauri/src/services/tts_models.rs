//! Read Aloud (TTS) voice pack catalog, on-disk storage, streaming download,
//! SHA-256 verification, archive extraction, and storage accounting.
//!
//! Layout on disk (contract §3.4):
//!   `<app_data_dir>/tts-models/<pack_id>/`
//!     - `<pack_id>.part`   temporary download file (removed on cancel/error/success)
//!     - extracted model files
//!     - `manifest.json`    written atomically last; absence means not installed.

use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant};

use chrono::Utc;
use futures_util::StreamExt;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use super::tts_runtime::{platform_runtime_estimated_bytes, TtsRuntimeError, TtsRuntimeManager};

pub const TTS_DOWNLOAD_PROGRESS_EVENT: &str = "tts://download-progress";
const TTS_MODELS_DIR: &str = "tts-models";
const MANIFEST_FILENAME: &str = "manifest.json";
const MANIFEST_TMP_FILENAME: &str = "manifest.json.tmp";
const USER_AGENT: &str = "Nexo/Desktop (ReadAloud)";
const CONNECT_TIMEOUT_SECS: u64 = 15;
const READ_TIMEOUT_SECS: u64 = 60;
const PROGRESS_THROTTLE_MS: u128 = 150;
const PROGRESS_MIN_BYTES: u64 = 131_072; // 128 KiB
const MAX_PACK_DOWNLOAD_BYTES: u64 = 512 * 1024 * 1024; // 512 MiB safety cap

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct VoiceSpeaker {
    pub id: String,
    pub speaker_index: u32,
    pub label: String,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(tag = "status", rename_all = "snake_case")]
pub enum VoicePackStatus {
    NotInstalled,
    Downloading {
        #[serde(rename = "bytesDownloaded")]
        bytes_downloaded: u64,
        #[serde(rename = "totalBytes")]
        total_bytes: u64,
    },
    Verifying,
    Installed {
        #[serde(rename = "installedBytes")]
        installed_bytes: u64,
    },
    Error {
        message: String,
    },
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct VoicePackDto {
    pub id: String,
    pub engine: String,
    pub tier: String,
    pub title_es: String,
    pub title_en: String,
    pub subtitle_es: String,
    pub subtitle_en: String,
    pub badge_es: String,
    pub badge_en: String,
    pub language: String,
    pub region: String,
    pub size_bytes: u64,
    pub sha256: String,
    pub download_url: String,
    pub license: String,
    pub speakers: Vec<VoiceSpeaker>,
    pub status: VoicePackStatus,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct TtsDownloadProgressEvent {
    pub pack_id: String,
    pub phase: String,
    pub bytes_downloaded: u64,
    pub total_bytes: u64,
    pub message: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PackStorageDto {
    pub pack_id: String,
    pub bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct TtsStorageUsageDto {
    pub total_bytes: u64,
    pub installed_count: usize,
    pub packs: Vec<PackStorageDto>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct PackManifest {
    id: String,
    version: u32,
    sha256: String,
    installed_bytes: u64,
    installed_at: String,
}

#[derive(Debug, Clone)]
pub struct CatalogEntry {
    pub id: &'static str,
    pub engine: &'static str,
    pub tier: &'static str,
    pub title_es: &'static str,
    pub title_en: &'static str,
    pub subtitle_es: &'static str,
    pub subtitle_en: &'static str,
    pub badge_es: &'static str,
    pub badge_en: &'static str,
    pub language: &'static str,
    pub region: &'static str,
    pub size_bytes: u64,
    pub sha256: &'static str,
    pub download_url: &'static str,
    pub license: &'static str,
    pub speakers: &'static [(&'static str, u32, &'static str)],
}

const KOKORO_SPEAKERS: &[(&str, u32, &str)] = &[
    ("ef_dora", 28, "Dora · ES"),
    ("em_alex", 29, "Alex · ES"),
    ("af_bella", 2, "Bella · EN"),
    ("af_heart", 3, "Heart · EN"),
];

const PIPER_MX_SPEAKERS: &[(&str, u32, &str)] = &[("claude", 0, "Claude · MX")];
const PIPER_ES_SPEAKERS: &[(&str, u32, &str)] = &[("davefx", 0, "Dave · ES")];
const PIPER_AR_SPEAKERS: &[(&str, u32, &str)] = &[("daniela", 0, "Daniela · AR")];

/// Canonical voice pack catalog matching `docs/READ-ALOUD-CONTRACT.md` §3.1 & §3.3.
pub fn catalog_entries() -> Vec<CatalogEntry> {
    vec![
        CatalogEntry {
            id: "device",
            engine: "device",
            tier: "device",
            title_es: "Voz del dispositivo",
            title_en: "Device voice",
            subtitle_es: "Lista para usar sin descargar nada. Usa las voces instaladas en tu sistema.",
            subtitle_en: "Ready to use with zero downloads. Uses the voices installed on your system.",
            badge_es: "Integrada",
            badge_en: "Built-in",
            language: "multi",
            region: "system",
            size_bytes: 0,
            sha256: "",
            download_url: "",
            license: "System",
            speakers: &[],
        },
        CatalogEntry {
            id: "kokoro-hd",
            engine: "sherpa-kokoro",
            tier: "hd",
            title_es: "Natural HD",
            title_en: "Natural HD",
            subtitle_es: "Entonación natural estilo audiolibro. Ideal para sesiones largas.",
            subtitle_en: "Natural audiobook-style narration. Ideal for long sessions.",
            badge_es: "Recomendada",
            badge_en: "Recommended",
            language: "es",
            region: "neutral",
            size_bytes: 349_886_476,
            sha256: "",
            download_url: "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-multi-lang-v1_0.tar.bz2",
            license: "Apache-2.0",
            speakers: KOKORO_SPEAKERS,
        },
        CatalogEntry {
            id: "piper-es-mx",
            engine: "sherpa-piper",
            tier: "light",
            title_es: "Ligera · Español (México)",
            title_en: "Light · Spanish (Mexico)",
            subtitle_es: "Respuesta instantánea, mínimo consumo de batería y acento mexicano.",
            subtitle_en: "Instant response, minimal battery usage, and Mexican Spanish accent.",
            badge_es: "Acento MX",
            badge_en: "MX Accent",
            language: "es",
            region: "mx",
            size_bytes: 67_207_890,
            sha256: "",
            download_url: "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-es_MX-claude-high.tar.bz2",
            license: "MIT",
            speakers: PIPER_MX_SPEAKERS,
        },
        CatalogEntry {
            id: "piper-es-es",
            engine: "sherpa-piper",
            tier: "light",
            title_es: "Ligera · Español (España)",
            title_en: "Light · Spanish (Spain)",
            subtitle_es: "Respuesta instantánea, mínimo consumo de batería y acento peninsular.",
            subtitle_en: "Instant response, minimal battery usage, and Peninsular Spanish accent.",
            badge_es: "Acento ES",
            badge_en: "ES Accent",
            language: "es",
            region: "es",
            size_bytes: 67_184_952,
            sha256: "",
            download_url: "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-es_ES-davefx-medium.tar.bz2",
            license: "MIT",
            speakers: PIPER_ES_SPEAKERS,
        },
        CatalogEntry {
            id: "piper-es-ar",
            engine: "sherpa-piper",
            tier: "light",
            title_es: "Ligera · Español (Argentina)",
            title_en: "Light · Spanish (Argentina)",
            subtitle_es: "Respuesta instantánea, mínimo consumo de batería y acento rioplatense.",
            subtitle_en: "Instant response, minimal battery usage, and Rioplatense Spanish accent.",
            badge_es: "Acento AR",
            badge_en: "AR Accent",
            language: "es",
            region: "ar",
            size_bytes: 115_562_134,
            sha256: "",
            download_url: "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-es_AR-daniela-high.tar.bz2",
            license: "MIT",
            speakers: PIPER_AR_SPEAKERS,
        },
    ]
}

#[derive(Debug, thiserror::Error)]
pub enum TtsModelError {
    #[error("Unknown voice pack: {0}")]
    UnknownPack(String),
    #[error("Built-in voice pack '{0}' cannot be downloaded or deleted")]
    BuiltInPack(String),
    #[error("Download already in progress for '{0}'")]
    AlreadyDownloading(String),
    #[error("Download cancelled")]
    Cancelled,
    #[error("Checksum mismatch: expected {expected}, got {actual}")]
    ChecksumMismatch { expected: String, actual: String },
    #[error("Download failed with HTTP status {0}")]
    HttpStatus(u16),
    #[error("Download exceeds maximum allowed size ({0} bytes)")]
    TooLarge(u64),
    #[error("Network error: {0}")]
    Network(String),
    #[error("Archive extraction error: {0}")]
    Archive(String),
    #[error("I/O error: {0}")]
    Io(String),
}

impl TtsModelError {
    pub fn code(&self) -> &'static str {
        match self {
            Self::UnknownPack(_) => "TTS_UNKNOWN_PACK",
            Self::BuiltInPack(_) => "TTS_BUILTIN_PACK",
            Self::AlreadyDownloading(_) => "TTS_ALREADY_DOWNLOADING",
            Self::Cancelled => "TTS_DOWNLOAD_CANCELLED",
            Self::ChecksumMismatch { .. } => "TTS_CHECKSUM_MISMATCH",
            Self::HttpStatus(_) => "TTS_DOWNLOAD_HTTP_ERROR",
            Self::TooLarge(_) => "TTS_DOWNLOAD_TOO_LARGE",
            Self::Network(_) => "TTS_DOWNLOAD_NETWORK",
            Self::Archive(_) => "TTS_ARCHIVE_ERROR",
            Self::Io(_) => "TTS_IO_ERROR",
        }
    }
}

struct ActiveDownload {
    cancel: Arc<AtomicBool>,
    bytes_downloaded: u64,
    total_bytes: u64,
    verifying: bool,
}

pub struct TtsModelManager {
    active: Mutex<HashMap<String, ActiveDownload>>,
}

impl Default for TtsModelManager {
    fn default() -> Self {
        Self::new()
    }
}

impl TtsModelManager {
    pub fn new() -> Self {
        Self { active: Mutex::new(HashMap::new()) }
    }

    pub fn models_root(app_data_dir: &Path) -> PathBuf {
        app_data_dir.join(TTS_MODELS_DIR)
    }

    pub fn pack_dir(app_data_dir: &Path, pack_id: &str) -> Result<PathBuf, TtsModelError> {
        if find_catalog_entry(pack_id).is_none() {
            return Err(TtsModelError::UnknownPack(pack_id.to_string()));
        }
        Ok(Self::models_root(app_data_dir).join(pack_id))
    }

    pub fn list_voice_packs(&self, app_data_dir: &Path) -> Vec<VoicePackDto> {
        let active_guard = self.active.lock().unwrap_or_else(|e| e.into_inner());
        catalog_entries()
            .into_iter()
            .map(|entry| {
                let status = if entry.id == "device" {
                    VoicePackStatus::Installed { installed_bytes: 0 }
                } else if let Some(dl) = active_guard.get(entry.id) {
                    if dl.verifying {
                        VoicePackStatus::Verifying
                    } else {
                        VoicePackStatus::Downloading {
                            bytes_downloaded: dl.bytes_downloaded,
                            total_bytes: dl.total_bytes,
                        }
                    }
                } else {
                    inspect_installed_status(app_data_dir, entry.id)
                };
                catalog_to_dto(&entry, status)
            })
            .collect()
    }

    pub fn cancel_download(&self, pack_id: &str) -> bool {
        let guard = self.active.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(dl) = guard.get(pack_id) {
            dl.cancel.store(true, Ordering::SeqCst);
            true
        } else {
            false
        }
    }

    pub fn delete_voice_pack(
        &self,
        app_data_dir: &Path,
        pack_id: &str,
    ) -> Result<u64, TtsModelError> {
        let entry = find_catalog_entry(pack_id)
            .ok_or_else(|| TtsModelError::UnknownPack(pack_id.to_string()))?;
        if entry.id == "device" {
            return Err(TtsModelError::BuiltInPack(pack_id.to_string()));
        }
        // Cancel any active download first.
        self.cancel_download(pack_id);
        let dir = Self::models_root(app_data_dir).join(pack_id);
        if !dir.exists() {
            return Ok(0);
        }
        let freed = dir_size_bytes(&dir);
        fs::remove_dir_all(&dir).map_err(|e| TtsModelError::Io(e.to_string()))?;
        Ok(freed)
    }

    pub fn get_storage_usage(&self, app_data_dir: &Path) -> TtsStorageUsageDto {
        let mut packs = Vec::new();
        let mut total_bytes = 0u64;
        for entry in catalog_entries() {
            if entry.id == "device" {
                continue;
            }
            if let VoicePackStatus::Installed { installed_bytes } =
                inspect_installed_status(app_data_dir, entry.id)
            {
                total_bytes = total_bytes.saturating_add(installed_bytes);
                packs
                    .push(PackStorageDto { pack_id: entry.id.to_string(), bytes: installed_bytes });
            }
        }
        TtsStorageUsageDto { total_bytes, installed_count: packs.len(), packs }
    }

    pub async fn download_voice_pack<F>(
        &self,
        app_data_dir: &Path,
        pack_id: &str,
        emit: F,
    ) -> Result<VoicePackDto, TtsModelError>
    where
        F: FnMut(TtsDownloadProgressEvent),
    {
        self.download_voice_pack_with_runtime(app_data_dir, pack_id, None, emit).await
    }

    /// Download a voice pack, automatically installing the `sherpa-onnx` TTS runtime first
    /// when `runtime` is provided and the runtime library is not yet installed.
    pub async fn download_voice_pack_with_runtime<F>(
        &self,
        app_data_dir: &Path,
        pack_id: &str,
        runtime: Option<&TtsRuntimeManager>,
        mut emit: F,
    ) -> Result<VoicePackDto, TtsModelError>
    where
        F: FnMut(TtsDownloadProgressEvent),
    {
        let entry = find_catalog_entry(pack_id)
            .ok_or_else(|| TtsModelError::UnknownPack(pack_id.to_string()))?;
        if entry.id == "device" {
            return Err(TtsModelError::BuiltInPack(pack_id.to_string()));
        }
        if entry.download_url.is_empty() {
            return Err(TtsModelError::Network("Missing download URL for voice pack".to_string()));
        }

        let cancel = self.register_active_download(pack_id, entry.size_bytes)?;

        if let Some(rt) = runtime {
            if !rt.runtime_status(app_data_dir).available {
                let runtime_est = platform_runtime_estimated_bytes();
                self.update_active_progress(pack_id, 0, runtime_est, false);
                emit(TtsDownloadProgressEvent {
                    pack_id: pack_id.to_string(),
                    phase: "downloading_runtime".to_string(),
                    bytes_downloaded: 0,
                    total_bytes: runtime_est,
                    message: None,
                });

                let rt_res = rt
                    .ensure_runtime_with_progress(
                        app_data_dir,
                        Some(cancel.clone()),
                        |downloaded, total, stage| {
                            let is_extracting = stage == "extracting";
                            self.update_active_progress(pack_id, downloaded, total, is_extracting);
                            emit(TtsDownloadProgressEvent {
                                pack_id: pack_id.to_string(),
                                phase: if is_extracting {
                                    "verifying_runtime".to_string()
                                } else {
                                    "downloading_runtime".to_string()
                                },
                                bytes_downloaded: downloaded,
                                total_bytes: total,
                                message: None,
                            });
                        },
                    )
                    .await;

                if let Err(rt_err) = rt_res {
                    self.unregister_active_download(pack_id);
                    let mapped = match rt_err {
                        TtsRuntimeError::Cancelled => TtsModelError::Cancelled,
                        other => TtsModelError::Network(other.to_string()),
                    };
                    let phase = if matches!(mapped, TtsModelError::Cancelled) {
                        "cancelled"
                    } else {
                        "error"
                    };
                    emit(TtsDownloadProgressEvent {
                        pack_id: pack_id.to_string(),
                        phase: phase.to_string(),
                        bytes_downloaded: 0,
                        total_bytes: entry.size_bytes,
                        message: Some(mapped.to_string()),
                    });
                    return Err(mapped);
                }
            }
        }

        if cancel.load(Ordering::SeqCst) {
            self.unregister_active_download(pack_id);
            emit(TtsDownloadProgressEvent {
                pack_id: pack_id.to_string(),
                phase: "cancelled".to_string(),
                bytes_downloaded: 0,
                total_bytes: entry.size_bytes,
                message: Some(TtsModelError::Cancelled.to_string()),
            });
            return Err(TtsModelError::Cancelled);
        }

        let result = self.run_download(app_data_dir, &entry, cancel, &mut emit).await;
        self.unregister_active_download(pack_id);

        match result {
            Ok(installed_bytes) => {
                emit(TtsDownloadProgressEvent {
                    pack_id: pack_id.to_string(),
                    phase: "installed".to_string(),
                    bytes_downloaded: installed_bytes,
                    total_bytes: installed_bytes,
                    message: None,
                });
                Ok(catalog_to_dto(&entry, VoicePackStatus::Installed { installed_bytes }))
            }
            Err(err) => {
                let phase =
                    if matches!(err, TtsModelError::Cancelled) { "cancelled" } else { "error" };
                emit(TtsDownloadProgressEvent {
                    pack_id: pack_id.to_string(),
                    phase: phase.to_string(),
                    bytes_downloaded: 0,
                    total_bytes: entry.size_bytes,
                    message: Some(err.to_string()),
                });
                Err(err)
            }
        }
    }

    fn register_active_download(
        &self,
        pack_id: &str,
        expected_bytes: u64,
    ) -> Result<Arc<AtomicBool>, TtsModelError> {
        let mut guard = self.active.lock().unwrap_or_else(|e| e.into_inner());
        if guard.contains_key(pack_id) {
            return Err(TtsModelError::AlreadyDownloading(pack_id.to_string()));
        }
        let cancel = Arc::new(AtomicBool::new(false));
        guard.insert(
            pack_id.to_string(),
            ActiveDownload {
                cancel: cancel.clone(),
                bytes_downloaded: 0,
                total_bytes: expected_bytes,
                verifying: false,
            },
        );
        Ok(cancel)
    }

    fn update_active_progress(&self, pack_id: &str, downloaded: u64, total: u64, verifying: bool) {
        let mut guard = self.active.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(dl) = guard.get_mut(pack_id) {
            dl.bytes_downloaded = downloaded;
            dl.total_bytes = total;
            dl.verifying = verifying;
        }
    }

    fn unregister_active_download(&self, pack_id: &str) {
        let mut guard = self.active.lock().unwrap_or_else(|e| e.into_inner());
        guard.remove(pack_id);
    }

    async fn run_download<F>(
        &self,
        app_data_dir: &Path,
        entry: &CatalogEntry,
        cancel: Arc<AtomicBool>,
        emit: &mut F,
    ) -> Result<u64, TtsModelError>
    where
        F: FnMut(TtsDownloadProgressEvent),
    {
        let pack_dir = Self::models_root(app_data_dir).join(entry.id);
        fs::create_dir_all(&pack_dir).map_err(|e| TtsModelError::Io(e.to_string()))?;
        let part_path = pack_dir.join(format!("{}.part", entry.id));

        // Remove any stale manifest or .part file from a previous failed attempt.
        let _ = fs::remove_file(pack_dir.join(MANIFEST_FILENAME));
        let _ = fs::remove_file(&part_path);

        let client = http_client()?;
        let response = client
            .get(entry.download_url)
            .send()
            .await
            .map_err(|e| TtsModelError::Network(e.to_string()))?;

        let status = response.status();
        if !status.is_success() {
            return Err(TtsModelError::HttpStatus(status.as_u16()));
        }

        let total_bytes = response.content_length().unwrap_or(entry.size_bytes);
        if total_bytes > MAX_PACK_DOWNLOAD_BYTES {
            return Err(TtsModelError::TooLarge(MAX_PACK_DOWNLOAD_BYTES));
        }

        let mut file = File::create(&part_path).map_err(|e| TtsModelError::Io(e.to_string()))?;
        let mut hasher = Sha256::new();
        let mut downloaded: u64 = 0;
        let mut last_emit = Instant::now();
        let mut last_emitted_bytes: u64 = 0;

        emit(TtsDownloadProgressEvent {
            pack_id: entry.id.to_string(),
            phase: "downloading".to_string(),
            bytes_downloaded: 0,
            total_bytes,
            message: None,
        });

        let mut stream = response.bytes_stream();
        while let Some(chunk_res) = stream.next().await {
            if cancel.load(Ordering::SeqCst) {
                drop(file);
                let _ = fs::remove_file(&part_path);
                return Err(TtsModelError::Cancelled);
            }
            let chunk = match chunk_res {
                Ok(c) => c,
                Err(e) => {
                    drop(file);
                    let _ = fs::remove_file(&part_path);
                    return Err(TtsModelError::Network(e.to_string()));
                }
            };
            downloaded = downloaded.saturating_add(chunk.len() as u64);
            if downloaded > MAX_PACK_DOWNLOAD_BYTES {
                drop(file);
                let _ = fs::remove_file(&part_path);
                return Err(TtsModelError::TooLarge(MAX_PACK_DOWNLOAD_BYTES));
            }
            if let Err(e) = file.write_all(&chunk) {
                drop(file);
                let _ = fs::remove_file(&part_path);
                return Err(TtsModelError::Io(e.to_string()));
            }
            hasher.update(&chunk);

            let bytes_delta = downloaded.saturating_sub(last_emitted_bytes);
            if last_emit.elapsed().as_millis() >= PROGRESS_THROTTLE_MS
                || bytes_delta >= PROGRESS_MIN_BYTES
            {
                self.update_active_progress(entry.id, downloaded, total_bytes, false);
                emit(TtsDownloadProgressEvent {
                    pack_id: entry.id.to_string(),
                    phase: "downloading".to_string(),
                    bytes_downloaded: downloaded,
                    total_bytes,
                    message: None,
                });
                last_emit = Instant::now();
                last_emitted_bytes = downloaded;
            }
        }

        if cancel.load(Ordering::SeqCst) {
            drop(file);
            let _ = fs::remove_file(&part_path);
            return Err(TtsModelError::Cancelled);
        }

        file.flush().map_err(|e| TtsModelError::Io(e.to_string()))?;
        drop(file);

        // Verification & finalization phase.
        self.update_active_progress(entry.id, downloaded, total_bytes, true);
        emit(TtsDownloadProgressEvent {
            pack_id: entry.id.to_string(),
            phase: "verifying".to_string(),
            bytes_downloaded: downloaded,
            total_bytes,
            message: None,
        });

        let actual_sha256 = hex_encode(&hasher.finalize());
        if let Err(err) = verify_sha256(entry.sha256, &actual_sha256) {
            let _ = fs::remove_file(&part_path);
            return Err(err);
        }

        let installed_bytes = finalize_downloaded_artifact(
            &part_path,
            &pack_dir,
            entry.id,
            entry.download_url,
            &actual_sha256,
        )?;
        Ok(installed_bytes)
    }
}

fn http_client() -> Result<&'static reqwest::Client, TtsModelError> {
    static CLIENT: OnceLock<Result<reqwest::Client, String>> = OnceLock::new();
    let res = CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .user_agent(USER_AGENT)
            .connect_timeout(Duration::from_secs(CONNECT_TIMEOUT_SECS))
            .read_timeout(Duration::from_secs(READ_TIMEOUT_SECS))
            .redirect(reqwest::redirect::Policy::limited(10))
            .build()
            .map_err(|e| e.to_string())
    });
    res.as_ref().map_err(|e| TtsModelError::Network(e.clone()))
}

pub fn find_catalog_entry(pack_id: &str) -> Option<CatalogEntry> {
    catalog_entries().into_iter().find(|entry| entry.id == pack_id)
}

fn catalog_to_dto(entry: &CatalogEntry, status: VoicePackStatus) -> VoicePackDto {
    VoicePackDto {
        id: entry.id.to_string(),
        engine: entry.engine.to_string(),
        tier: entry.tier.to_string(),
        title_es: entry.title_es.to_string(),
        title_en: entry.title_en.to_string(),
        subtitle_es: entry.subtitle_es.to_string(),
        subtitle_en: entry.subtitle_en.to_string(),
        badge_es: entry.badge_es.to_string(),
        badge_en: entry.badge_en.to_string(),
        language: entry.language.to_string(),
        region: entry.region.to_string(),
        size_bytes: entry.size_bytes,
        sha256: entry.sha256.to_string(),
        download_url: entry.download_url.to_string(),
        license: entry.license.to_string(),
        speakers: entry
            .speakers
            .iter()
            .map(|(id, idx, label)| VoiceSpeaker {
                id: (*id).to_string(),
                speaker_index: *idx,
                label: (*label).to_string(),
            })
            .collect(),
        status,
    }
}

pub fn inspect_installed_status(app_data_dir: &Path, pack_id: &str) -> VoicePackStatus {
    if pack_id == "device" {
        return VoicePackStatus::Installed { installed_bytes: 0 };
    }
    let dir = TtsModelManager::models_root(app_data_dir).join(pack_id);
    let manifest_path = dir.join(MANIFEST_FILENAME);
    let raw = match fs::read_to_string(&manifest_path) {
        Ok(content) => content,
        Err(_) => return VoicePackStatus::NotInstalled,
    };
    let manifest: PackManifest = match serde_json::from_str(&raw) {
        Ok(m) => m,
        Err(_) => return VoicePackStatus::NotInstalled,
    };
    if manifest.id != pack_id {
        return VoicePackStatus::NotInstalled;
    }
    let bytes = dir_size_bytes(&dir);
    VoicePackStatus::Installed { installed_bytes: bytes }
}

pub fn verify_sha256(expected: &str, actual: &str) -> Result<(), TtsModelError> {
    let trimmed = expected.trim();
    if trimmed.is_empty() {
        return Ok(());
    }
    if !trimmed.eq_ignore_ascii_case(actual) {
        return Err(TtsModelError::ChecksumMismatch {
            expected: trimmed.to_ascii_lowercase(),
            actual: actual.to_ascii_lowercase(),
        });
    }
    Ok(())
}

pub fn sha256_file(path: &Path) -> Result<String, TtsModelError> {
    let mut file = File::open(path).map_err(|e| TtsModelError::Io(e.to_string()))?;
    let mut hasher = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = file.read(&mut buf).map_err(|e| TtsModelError::Io(e.to_string()))?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hex_encode(&hasher.finalize()))
}

fn hex_encode(bytes: &[u8]) -> String {
    let mut out = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        use std::fmt::Write as _;
        let _ = write!(&mut out, "{b:02x}");
    }
    out
}

/// Resolved on-disk model files for an installed neural voice pack.
/// All paths use forward slashes (`/`) for `sherpa-onnx` C-API compatibility on Windows.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResolvedPackFiles {
    pub pack_id: String,
    pub engine: String,
    pub model_path: String,
    pub tokens_path: String,
    pub voices_path: Option<String>,
    pub data_dir: Option<String>,
    pub lexicon_path: Option<String>,
}

/// Normalize a filesystem path to forward slashes (`/`) for `sherpa-onnx` C-API compatibility.
pub fn normalize_c_api_path(path: &Path) -> String {
    path.to_string_lossy().replace('\\', "/")
}

/// Locate the exact model files for an installed `sherpa-kokoro` or `sherpa-piper` pack.
pub fn resolve_installed_pack_files(
    app_data_dir: &Path,
    pack_id: &str,
) -> Result<ResolvedPackFiles, TtsModelError> {
    let entry = find_catalog_entry(pack_id)
        .ok_or_else(|| TtsModelError::UnknownPack(pack_id.to_string()))?;
    if entry.id == "device" {
        return Err(TtsModelError::BuiltInPack(pack_id.to_string()));
    }
    if !matches!(inspect_installed_status(app_data_dir, pack_id), VoicePackStatus::Installed { .. })
    {
        return Err(TtsModelError::Io(format!("Voice pack '{pack_id}' is not installed")));
    }

    let pack_dir = TtsModelManager::models_root(app_data_dir).join(pack_id);
    let search_root = locate_model_root(&pack_dir);

    let tokens = find_file_named(&search_root, "tokens.txt").ok_or_else(|| {
        TtsModelError::Archive(format!("Voice pack '{pack_id}' is missing tokens.txt"))
    })?;

    let data_dir = find_dir_named(&search_root, "espeak-ng-data").map(|p| normalize_c_api_path(&p));
    let lexicon_path = find_lexicon_files(&search_root);

    match entry.engine {
        "sherpa-kokoro" => {
            let model = find_file_named(&search_root, "model.int8.onnx")
                .or_else(|| find_file_named(&search_root, "model.onnx"))
                .or_else(|| find_first_onnx(&search_root))
                .ok_or_else(|| {
                    TtsModelError::Archive(format!(
                        "Kokoro voice pack '{pack_id}' is missing model.int8.onnx / model.onnx"
                    ))
                })?;
            let voices = find_file_named(&search_root, "voices.bin").ok_or_else(|| {
                TtsModelError::Archive(format!(
                    "Kokoro voice pack '{pack_id}' is missing voices.bin"
                ))
            })?;
            Ok(ResolvedPackFiles {
                pack_id: pack_id.to_string(),
                engine: entry.engine.to_string(),
                model_path: normalize_c_api_path(&model),
                tokens_path: normalize_c_api_path(&tokens),
                voices_path: Some(normalize_c_api_path(&voices)),
                data_dir,
                lexicon_path,
            })
        }
        "sherpa-piper" => {
            let model = find_first_onnx(&search_root).ok_or_else(|| {
                TtsModelError::Archive(format!(
                    "Piper voice pack '{pack_id}' is missing a .onnx model file"
                ))
            })?;
            Ok(ResolvedPackFiles {
                pack_id: pack_id.to_string(),
                engine: entry.engine.to_string(),
                model_path: normalize_c_api_path(&model),
                tokens_path: normalize_c_api_path(&tokens),
                voices_path: None,
                data_dir,
                lexicon_path,
            })
        }
        other => Err(TtsModelError::Archive(format!(
            "Unsupported neural engine '{other}' for pack '{pack_id}'"
        ))),
    }
}

fn locate_model_root(pack_dir: &Path) -> PathBuf {
    if pack_dir.join("tokens.txt").is_file() {
        return pack_dir.to_path_buf();
    }
    if let Ok(entries) = fs::read_dir(pack_dir) {
        for entry in entries.flatten() {
            let p = entry.path();
            if p.is_dir() && p.join("tokens.txt").is_file() {
                return p;
            }
        }
    }
    pack_dir.to_path_buf()
}

fn find_file_named(root: &Path, filename: &str) -> Option<PathBuf> {
    let direct = root.join(filename);
    if direct.is_file() {
        return Some(direct);
    }
    let entries = fs::read_dir(root).ok()?;
    for entry in entries.flatten() {
        let p = entry.path();
        if p.is_dir() {
            let nested = p.join(filename);
            if nested.is_file() {
                return Some(nested);
            }
        }
    }
    None
}

fn find_dir_named(root: &Path, dirname: &str) -> Option<PathBuf> {
    let direct = root.join(dirname);
    if direct.is_dir() {
        return Some(direct);
    }
    let entries = fs::read_dir(root).ok()?;
    for entry in entries.flatten() {
        let p = entry.path();
        if p.is_dir() {
            let nested = p.join(dirname);
            if nested.is_dir() {
                return Some(nested);
            }
        }
    }
    None
}

fn find_first_onnx(root: &Path) -> Option<PathBuf> {
    let mut candidates = Vec::new();
    if let Ok(entries) = fs::read_dir(root) {
        for entry in entries.flatten() {
            let p = entry.path();
            if p.is_file() {
                if let Some(name) = p.file_name().and_then(|n| n.to_str()) {
                    if name.ends_with(".onnx") {
                        candidates.push(p);
                    }
                }
            }
        }
    }
    candidates.sort();
    if !candidates.is_empty() {
        return candidates.into_iter().next();
    }
    if let Ok(entries) = fs::read_dir(root) {
        for entry in entries.flatten() {
            let p = entry.path();
            if p.is_dir() {
                if let Some(found) = find_first_onnx(&p) {
                    return Some(found);
                }
            }
        }
    }
    None
}

fn find_lexicon_files(root: &Path) -> Option<String> {
    let mut lexicons = Vec::new();
    if let Ok(entries) = fs::read_dir(root) {
        for entry in entries.flatten() {
            let p = entry.path();
            if p.is_file() {
                if let Some(name) = p.file_name().and_then(|n| n.to_str()) {
                    if name.starts_with("lexicon") && name.ends_with(".txt") {
                        lexicons.push(normalize_c_api_path(&p));
                    }
                }
            }
        }
    }
    if lexicons.is_empty() {
        None
    } else {
        lexicons.sort();
        Some(lexicons.join(","))
    }
}

/// Finalize a verified `.part` artifact: extract `.tar.bz2` or `.zip` archives
/// (with path-traversal protection and top-level directory normalization),
/// then atomically commit `manifest.json`.
pub fn finalize_downloaded_artifact(
    part_path: &Path,
    pack_dir: &Path,
    pack_id: &str,
    download_url: &str,
    sha256_hex: &str,
) -> Result<u64, TtsModelError> {
    let lower_url = download_url.to_ascii_lowercase();
    let is_zip = lower_url.ends_with(".zip") || has_zip_magic(part_path).unwrap_or(false);
    let is_tar_bz2 = lower_url.ends_with(".tar.bz2")
        || lower_url.ends_with(".tbz2")
        || has_bzip2_magic(part_path).unwrap_or(false);

    if is_zip {
        extract_zip_safely(part_path, pack_dir)?;
        let _ = fs::remove_file(part_path);
        normalize_single_root_dir(pack_dir)?;
    } else if is_tar_bz2 {
        extract_tar_bz2_safely(part_path, pack_dir)?;
        let _ = fs::remove_file(part_path);
        normalize_single_root_dir(pack_dir)?;
    } else {
        let target_path = pack_dir.join("model.bin");
        if target_path.exists() {
            let _ = fs::remove_file(&target_path);
        }
        fs::rename(part_path, &target_path).map_err(|e| TtsModelError::Io(e.to_string()))?;
    }

    let installed_bytes = dir_size_bytes(pack_dir);
    let manifest = PackManifest {
        id: pack_id.to_string(),
        version: 1,
        sha256: sha256_hex.to_string(),
        installed_bytes,
        installed_at: Utc::now().to_rfc3339(),
    };
    let manifest_json =
        serde_json::to_string_pretty(&manifest).map_err(|e| TtsModelError::Io(e.to_string()))?;
    let tmp_manifest = pack_dir.join(MANIFEST_TMP_FILENAME);
    let final_manifest = pack_dir.join(MANIFEST_FILENAME);
    fs::write(&tmp_manifest, manifest_json).map_err(|e| TtsModelError::Io(e.to_string()))?;
    fs::rename(&tmp_manifest, &final_manifest).map_err(|e| TtsModelError::Io(e.to_string()))?;

    Ok(dir_size_bytes(pack_dir))
}

fn has_zip_magic(path: &Path) -> io::Result<bool> {
    let mut f = File::open(path)?;
    let mut magic = [0u8; 4];
    let n = f.read(&mut magic)?;
    Ok(n >= 4 && magic == [0x50, 0x4B, 0x03, 0x04])
}

fn has_bzip2_magic(path: &Path) -> io::Result<bool> {
    let mut f = File::open(path)?;
    let mut magic = [0u8; 3];
    let n = f.read(&mut magic)?;
    Ok(n >= 3 && magic == [0x42, 0x5A, 0x68]) // "BZh"
}

fn validate_safe_relative_path(path: &Path, raw_display: &str) -> Result<PathBuf, TtsModelError> {
    let mut clean = PathBuf::new();
    for comp in path.components() {
        match comp {
            Component::Normal(part) => clean.push(part),
            Component::CurDir => {}
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(TtsModelError::Archive(format!(
                    "Refused path traversal entry: {raw_display}"
                )));
            }
        }
    }
    Ok(clean)
}

/// Extract a `.tar.bz2` archive into `dest_dir` with strict path-traversal and
/// symlink rejection guards.
pub fn extract_tar_bz2_safely(archive_path: &Path, dest_dir: &Path) -> Result<(), TtsModelError> {
    let file = File::open(archive_path).map_err(|e| TtsModelError::Io(e.to_string()))?;
    let decoder = bzip2::read::BzDecoder::new(file);
    let mut archive = tar::Archive::new(decoder);

    let entries = archive.entries().map_err(|e| TtsModelError::Archive(e.to_string()))?;

    for entry_res in entries {
        let mut entry = entry_res.map_err(|e| TtsModelError::Archive(e.to_string()))?;
        let entry_type = entry.header().entry_type();
        if entry_type.is_symlink() || entry_type.is_hard_link() {
            let raw = entry
                .path()
                .map(|p| p.to_string_lossy().into_owned())
                .unwrap_or_else(|_| "<link>".to_string());
            return Err(TtsModelError::Archive(format!(
                "Refused symlink/hardlink entry in archive: {raw}"
            )));
        }

        let raw_path =
            entry.path().map_err(|e| TtsModelError::Archive(e.to_string()))?.into_owned();
        let raw_display = raw_path.to_string_lossy().into_owned();
        let rel_path = validate_safe_relative_path(&raw_path, &raw_display)?;
        if rel_path.as_os_str().is_empty() {
            continue;
        }

        let out_path = dest_dir.join(&rel_path);
        if entry_type.is_dir() {
            fs::create_dir_all(&out_path).map_err(|e| TtsModelError::Io(e.to_string()))?;
        } else if entry_type.is_file() {
            if let Some(parent) = out_path.parent() {
                fs::create_dir_all(parent).map_err(|e| TtsModelError::Io(e.to_string()))?;
            }
            let mut outfile =
                File::create(&out_path).map_err(|e| TtsModelError::Io(e.to_string()))?;
            io::copy(&mut entry, &mut outfile).map_err(|e| TtsModelError::Io(e.to_string()))?;
        }
    }

    Ok(())
}

/// If `dest_dir` contains only a single extracted top-level directory (typical for
/// `k2-fsa/sherpa-onnx` release tarballs), hoist its children directly into `dest_dir`
/// so model files are predictably discoverable.
pub fn normalize_single_root_dir(dest_dir: &Path) -> Result<(), TtsModelError> {
    let mut top_entries = Vec::new();
    for entry in fs::read_dir(dest_dir).map_err(|e| TtsModelError::Io(e.to_string()))? {
        let entry = entry.map_err(|e| TtsModelError::Io(e.to_string()))?;
        let name = entry.file_name();
        let name_str = name.to_string_lossy();
        if name_str == MANIFEST_FILENAME
            || name_str == MANIFEST_TMP_FILENAME
            || name_str.ends_with(".part")
        {
            continue;
        }
        top_entries.push(entry.path());
    }

    if top_entries.len() != 1 || !top_entries[0].is_dir() {
        return Ok(());
    }

    let root_subdir = &top_entries[0];
    // Never hoist if the single directory itself is `espeak-ng-data` (not a wrapper folder).
    if root_subdir.file_name().and_then(|n| n.to_str()) == Some("espeak-ng-data") {
        return Ok(());
    }

    let children: Vec<PathBuf> = fs::read_dir(root_subdir)
        .map_err(|e| TtsModelError::Io(e.to_string()))?
        .filter_map(|e| e.ok().map(|x| x.path()))
        .collect();

    for child in children {
        let Some(file_name) = child.file_name() else {
            continue;
        };
        let target = dest_dir.join(file_name);
        if target.exists() {
            if target.is_dir() {
                let _ = fs::remove_dir_all(&target);
            } else {
                let _ = fs::remove_file(&target);
            }
        }
        fs::rename(&child, &target).map_err(|e| TtsModelError::Io(e.to_string()))?;
    }

    let _ = fs::remove_dir(root_subdir);
    Ok(())
}

pub fn extract_zip_safely(zip_path: &Path, dest_dir: &Path) -> Result<(), TtsModelError> {
    let file = File::open(zip_path).map_err(|e| TtsModelError::Io(e.to_string()))?;
    let mut archive =
        zip::ZipArchive::new(file).map_err(|e| TtsModelError::Archive(e.to_string()))?;

    for i in 0..archive.len() {
        let mut entry = archive.by_index(i).map_err(|e| TtsModelError::Archive(e.to_string()))?;
        let rel_path = match entry.enclosed_name() {
            Some(path) => path.to_path_buf(),
            None => {
                return Err(TtsModelError::Archive(format!(
                    "Unsafe path in archive: {}",
                    entry.name()
                )));
            }
        };

        // Double-check no parent traversal or root components remain.
        for comp in rel_path.components() {
            if matches!(comp, Component::ParentDir | Component::RootDir | Component::Prefix(_)) {
                return Err(TtsModelError::Archive(format!(
                    "Refused path traversal entry: {}",
                    entry.name()
                )));
            }
        }

        let out_path = dest_dir.join(&rel_path);
        if entry.is_dir() {
            fs::create_dir_all(&out_path).map_err(|e| TtsModelError::Io(e.to_string()))?;
        } else {
            if let Some(parent) = out_path.parent() {
                fs::create_dir_all(parent).map_err(|e| TtsModelError::Io(e.to_string()))?;
            }
            let mut outfile =
                File::create(&out_path).map_err(|e| TtsModelError::Io(e.to_string()))?;
            io::copy(&mut entry, &mut outfile).map_err(|e| TtsModelError::Io(e.to_string()))?;
        }
    }
    Ok(())
}

pub fn dir_size_bytes(path: &Path) -> u64 {
    let mut total = 0u64;
    let Ok(entries) = fs::read_dir(path) else {
        return 0;
    };
    for entry in entries.flatten() {
        let p = entry.path();
        if let Ok(meta) = entry.metadata() {
            if meta.is_dir() {
                total = total.saturating_add(dir_size_bytes(&p));
            } else {
                total = total.saturating_add(meta.len());
            }
        }
    }
    total
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;
    use zip::write::SimpleFileOptions;

    #[test]
    fn catalog_contains_all_contract_tiers() {
        let entries = catalog_entries();
        let ids: Vec<&str> = entries.iter().map(|e| e.id).collect();
        assert_eq!(ids, vec!["device", "kokoro-hd", "piper-es-mx", "piper-es-es", "piper-es-ar"]);
        let kokoro = entries.iter().find(|e| e.id == "kokoro-hd").unwrap();
        assert_eq!(kokoro.engine, "sherpa-kokoro");
        assert!(kokoro.speakers.len() >= 4);
        // Real measured HTTP Content-Length sizes, comfortably under MAX_PACK_DOWNLOAD_BYTES.
        assert_eq!(kokoro.size_bytes, 349_886_476);
        assert!(kokoro.size_bytes < MAX_PACK_DOWNLOAD_BYTES);
        assert_eq!(entries.iter().find(|e| e.id == "piper-es-mx").unwrap().size_bytes, 67_207_890);
        assert_eq!(entries.iter().find(|e| e.id == "piper-es-es").unwrap().size_bytes, 67_184_952);
        assert_eq!(entries.iter().find(|e| e.id == "piper-es-ar").unwrap().size_bytes, 115_562_134);
    }

    #[test]
    fn list_voice_packs_marks_device_installed_and_others_not_installed() {
        let dir = tempdir().unwrap();
        let mgr = TtsModelManager::new();
        let packs = mgr.list_voice_packs(dir.path());
        assert_eq!(packs.len(), 5);
        assert_eq!(packs[0].id, "device");
        assert_eq!(packs[0].status, VoicePackStatus::Installed { installed_bytes: 0 });
        for p in &packs[1..] {
            assert_eq!(p.status, VoicePackStatus::NotInstalled);
        }
    }

    #[test]
    fn partial_directory_without_manifest_is_not_installed() {
        let dir = tempdir().unwrap();
        let pack_dir = TtsModelManager::models_root(dir.path()).join("piper-es-mx");
        fs::create_dir_all(&pack_dir).unwrap();
        fs::write(pack_dir.join("piper-es-mx.part"), b"partial data").unwrap();

        assert_eq!(
            inspect_installed_status(dir.path(), "piper-es-mx"),
            VoicePackStatus::NotInstalled
        );
    }

    #[test]
    fn sha256_verification_accepts_match_and_rejects_mismatch() {
        let dir = tempdir().unwrap();
        let file_path = dir.path().join("sample.bin");
        fs::write(&file_path, b"hello nexo tts").unwrap();
        let digest = sha256_file(&file_path).unwrap();
        assert_eq!(digest.len(), 64);

        assert!(verify_sha256(&digest, &digest).is_ok());
        assert!(verify_sha256(&digest.to_uppercase(), &digest).is_ok());
        assert!(verify_sha256("", &digest).is_ok());
        let err = verify_sha256(
            "0000000000000000000000000000000000000000000000000000000000000000",
            &digest,
        );
        assert!(matches!(err, Err(TtsModelError::ChecksumMismatch { .. })));
    }

    #[test]
    fn finalize_zip_extracts_commits_manifest_and_reports_storage_and_delete() {
        let dir = tempdir().unwrap();
        let pack_dir = TtsModelManager::models_root(dir.path()).join("piper-es-es");
        fs::create_dir_all(&pack_dir).unwrap();
        let part_path = pack_dir.join("piper-es-es.part");

        // Build a valid zip archive in `.part`.
        {
            let f = File::create(&part_path).unwrap();
            let mut zw = zip::ZipWriter::new(f);
            zw.start_file("voice/model.onnx", SimpleFileOptions::default()).unwrap();
            zw.write_all(b"onnx-weights-payload-1234567890").unwrap();
            zw.finish().unwrap();
        }

        let digest = sha256_file(&part_path).unwrap();
        let installed_bytes = finalize_downloaded_artifact(
            &part_path,
            &pack_dir,
            "piper-es-es",
            "https://example.com/piper-es-es.zip",
            &digest,
        )
        .unwrap();

        assert!(installed_bytes > 0);
        assert!(!part_path.exists());
        assert!(pack_dir.join("model.onnx").exists());
        assert!(pack_dir.join(MANIFEST_FILENAME).exists());

        let mgr = TtsModelManager::new();
        assert!(matches!(
            inspect_installed_status(dir.path(), "piper-es-es"),
            VoicePackStatus::Installed { installed_bytes: b } if b == installed_bytes
        ));

        let usage = mgr.get_storage_usage(dir.path());
        assert_eq!(usage.installed_count, 1);
        assert_eq!(usage.total_bytes, installed_bytes);

        let freed = mgr.delete_voice_pack(dir.path(), "piper-es-es").unwrap();
        assert_eq!(freed, installed_bytes);
        assert_eq!(
            inspect_installed_status(dir.path(), "piper-es-es"),
            VoicePackStatus::NotInstalled
        );
        assert_eq!(mgr.get_storage_usage(dir.path()).total_bytes, 0);
    }

    #[test]
    fn extract_zip_rejects_path_traversal() {
        let dir = tempdir().unwrap();
        let zip_path = dir.path().join("evil.zip");
        {
            let f = File::create(&zip_path).unwrap();
            let mut zw = zip::ZipWriter::new(f);
            zw.start_file("../escape.txt", SimpleFileOptions::default()).unwrap();
            zw.write_all(b"evil").unwrap();
            zw.finish().unwrap();
        }
        let dest = dir.path().join("dest");
        fs::create_dir_all(&dest).unwrap();
        let err = extract_zip_safely(&zip_path, &dest);
        assert!(matches!(err, Err(TtsModelError::Archive(_))));
        assert!(!dir.path().join("escape.txt").exists());
    }

    #[test]
    fn cannot_delete_builtin_device_pack() {
        let dir = tempdir().unwrap();
        let mgr = TtsModelManager::new();
        let err = mgr.delete_voice_pack(dir.path(), "device");
        assert!(matches!(err, Err(TtsModelError::BuiltInPack(_))));
    }

    #[test]
    fn cancel_download_sets_flag_for_active_pack() {
        let mgr = TtsModelManager::new();
        assert!(!mgr.cancel_download("kokoro-hd"));
        let token = mgr.register_active_download("kokoro-hd", 1000).unwrap();
        assert!(!token.load(Ordering::SeqCst));
        assert!(mgr.cancel_download("kokoro-hd"));
        assert!(token.load(Ordering::SeqCst));
        mgr.unregister_active_download("kokoro-hd");
    }

    fn write_tar_bz2(archive_path: &Path, files: &[(&str, &[u8])]) {
        let file = File::create(archive_path).unwrap();
        let encoder = bzip2::write::BzEncoder::new(file, bzip2::Compression::fast());
        let mut builder = tar::Builder::new(encoder);
        for (rel_path, content) in files {
            let mut header = tar::Header::new_gnu();
            header.set_size(content.len() as u64);
            header.set_mode(0o644);
            header.set_cksum();
            builder.append_data(&mut header, *rel_path, *content).unwrap();
        }
        let encoder = builder.into_inner().unwrap();
        encoder.finish().unwrap();
    }

    #[test]
    fn finalize_tar_bz2_extracts_normalizes_root_and_resolves_kokoro_files() {
        let dir = tempdir().unwrap();
        let pack_dir = TtsModelManager::models_root(dir.path()).join("kokoro-hd");
        fs::create_dir_all(&pack_dir).unwrap();
        let part_path = pack_dir.join("kokoro-hd.part");

        write_tar_bz2(
            &part_path,
            &[
                ("kokoro-multi-lang-v1_0/model.onnx", b"fp32-model"),
                ("kokoro-multi-lang-v1_0/model.int8.onnx", b"int8-model"),
                ("kokoro-multi-lang-v1_0/voices.bin", b"voices-binary"),
                ("kokoro-multi-lang-v1_0/tokens.txt", b"a 1\nb 2\n"),
                ("kokoro-multi-lang-v1_0/espeak-ng-data/phontab", b"phon"),
            ],
        );

        let digest = sha256_file(&part_path).unwrap();
        let installed_bytes = finalize_downloaded_artifact(
            &part_path,
            &pack_dir,
            "kokoro-hd",
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-multi-lang-v1_0.tar.bz2",
            &digest,
        )
        .unwrap();

        assert!(installed_bytes > 0);
        assert!(!part_path.exists());
        // Single top-level folder should be hoisted directly into `pack_dir`.
        assert!(pack_dir.join("model.int8.onnx").is_file());
        assert!(pack_dir.join("voices.bin").is_file());
        assert!(pack_dir.join("tokens.txt").is_file());
        assert!(pack_dir.join("espeak-ng-data/phontab").is_file());

        let resolved = resolve_installed_pack_files(dir.path(), "kokoro-hd").unwrap();
        assert_eq!(resolved.pack_id, "kokoro-hd");
        assert_eq!(resolved.engine, "sherpa-kokoro");
        // Prefers int8 model over fp32 model when both are present.
        assert!(resolved.model_path.ends_with("/kokoro-hd/model.int8.onnx"));
        assert!(!resolved.model_path.contains('\\'));
        assert!(resolved.tokens_path.ends_with("/kokoro-hd/tokens.txt"));
        assert!(resolved.voices_path.as_deref().unwrap().ends_with("/kokoro-hd/voices.bin"));
        assert!(resolved.data_dir.as_deref().unwrap().ends_with("/kokoro-hd/espeak-ng-data"));
    }

    #[test]
    fn resolve_installed_pack_files_discovers_piper_and_normalizes_slashes() {
        let dir = tempdir().unwrap();
        let pack_dir = TtsModelManager::models_root(dir.path()).join("piper-es-mx");
        fs::create_dir_all(&pack_dir).unwrap();
        let part_path = pack_dir.join("piper-es-mx.part");

        write_tar_bz2(
            &part_path,
            &[
                ("vits-piper-es_MX-claude-high/es_MX-claude-high.onnx", b"piper-onnx"),
                ("vits-piper-es_MX-claude-high/es_MX-claude-high.onnx.json", b"{}"),
                ("vits-piper-es_MX-claude-high/tokens.txt", b"a 1\n"),
                ("vits-piper-es_MX-claude-high/espeak-ng-data/phontab", b"ph"),
            ],
        );

        let digest = sha256_file(&part_path).unwrap();
        finalize_downloaded_artifact(
            &part_path,
            &pack_dir,
            "piper-es-mx",
            "https://example.com/vits-piper-es_MX-claude-high.tar.bz2",
            &digest,
        )
        .unwrap();

        let resolved = resolve_installed_pack_files(dir.path(), "piper-es-mx").unwrap();
        assert_eq!(resolved.engine, "sherpa-piper");
        assert!(resolved.model_path.ends_with("/piper-es-mx/es_MX-claude-high.onnx"));
        assert!(!resolved.model_path.contains('\\'));
        assert!(resolved.voices_path.is_none());
        assert!(resolved.tokens_path.ends_with("/piper-es-mx/tokens.txt"));
        assert!(resolved.data_dir.as_deref().unwrap().ends_with("/piper-es-mx/espeak-ng-data"));
    }

    #[test]
    fn extract_tar_bz2_rejects_path_traversal() {
        let dir = tempdir().unwrap();
        let archive_path = dir.path().join("evil.tar.bz2");
        {
            let file = File::create(&archive_path).unwrap();
            let encoder = bzip2::write::BzEncoder::new(file, bzip2::Compression::fast());
            let mut builder = tar::Builder::new(encoder);
            // Manually craft a tar header with `../escape.txt` by writing raw header bytes
            // because `tar::Builder::append_data` itself rejects `..`.
            let mut header = tar::Header::new_gnu();
            let raw_name = b"../escape.txt";
            header.as_gnu_mut().unwrap().name[..raw_name.len()].copy_from_slice(raw_name);
            header.set_size(4);
            header.set_mode(0o644);
            header.set_cksum();
            builder.append(&header, &b"evil"[..]).unwrap();
            let encoder = builder.into_inner().unwrap();
            encoder.finish().unwrap();
        }
        let dest = dir.path().join("dest");
        fs::create_dir_all(&dest).unwrap();
        let err = extract_tar_bz2_safely(&archive_path, &dest);
        assert!(matches!(err, Err(TtsModelError::Archive(_))));
        assert!(!dir.path().join("escape.txt").exists());
    }
}
