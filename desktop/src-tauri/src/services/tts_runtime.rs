//! Native `sherpa-onnx` neural TTS runtime loaded dynamically via `libloading`.
//!
//! Zero build-time C++ / MSVC linking: `cargo check` and `cargo test` work
//! everywhere without pre-installed ONNX Runtime SDKs. At runtime, the shared
//! library (`sherpa-onnx-c-api.dll` / `.dylib` / `.so`) is discovered in
//! `<app_data_dir>/tts-runtime/`, next to the executable, or `SHERPA_ONNX_LIB_DIR`,
//! and can be downloaded on demand from official `k2-fsa/sherpa-onnx` releases.

use std::ffi::{c_char, c_void, CString};
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::ptr;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use futures_util::StreamExt;
use libloading::Library;
use serde::{Deserialize, Serialize};

use super::tts_models::{
    extract_tar_bz2_safely, normalize_single_root_dir, resolve_installed_pack_files,
    ResolvedPackFiles, TtsModelError,
};

const TTS_RUNTIME_DIR: &str = "tts-runtime";
const SHERPA_ONNX_VERSION: &str = "v1.11.5";
const RUNTIME_USER_AGENT: &str = "Nexo/Desktop (ReadAloudRuntime)";
const MAX_RUNTIME_DOWNLOAD_BYTES: u64 = 256 * 1024 * 1024; // 256 MiB safety cap
const RUNTIME_PROGRESS_THROTTLE_MS: u128 = 150;
const RUNTIME_PROGRESS_MIN_BYTES: u64 = 131_072; // 128 KiB

// ============================================================================
// Official `sherpa-onnx` v1.11.5 C-API FFI definitions (`sherpa-onnx/c-api/c-api.h`)
// ============================================================================

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct SherpaOnnxOfflineTtsVitsModelConfig {
    pub model: *const c_char,
    pub lexicon: *const c_char,
    pub tokens: *const c_char,
    pub data_dir: *const c_char,
    pub noise_scale: f32,
    pub noise_scale_w: f32,
    pub length_scale: f32,
    pub dict_dir: *const c_char,
}

impl Default for SherpaOnnxOfflineTtsVitsModelConfig {
    fn default() -> Self {
        Self {
            model: ptr::null(),
            lexicon: ptr::null(),
            tokens: ptr::null(),
            data_dir: ptr::null(),
            noise_scale: 0.667,
            noise_scale_w: 0.8,
            length_scale: 1.0,
            dict_dir: ptr::null(),
        }
    }
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct SherpaOnnxOfflineTtsMatchaModelConfig {
    pub acoustic_model: *const c_char,
    pub vocoder: *const c_char,
    pub lexicon: *const c_char,
    pub tokens: *const c_char,
    pub data_dir: *const c_char,
    pub noise_scale: f32,
    pub length_scale: f32,
    pub dict_dir: *const c_char,
}

impl Default for SherpaOnnxOfflineTtsMatchaModelConfig {
    fn default() -> Self {
        Self {
            acoustic_model: ptr::null(),
            vocoder: ptr::null(),
            lexicon: ptr::null(),
            tokens: ptr::null(),
            data_dir: ptr::null(),
            noise_scale: 0.667,
            length_scale: 1.0,
            dict_dir: ptr::null(),
        }
    }
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct SherpaOnnxOfflineTtsKokoroModelConfig {
    pub model: *const c_char,
    pub voices: *const c_char,
    pub tokens: *const c_char,
    pub data_dir: *const c_char,
    pub length_scale: f32,
    pub dict_dir: *const c_char,
    pub lexicon: *const c_char,
}

impl Default for SherpaOnnxOfflineTtsKokoroModelConfig {
    fn default() -> Self {
        Self {
            model: ptr::null(),
            voices: ptr::null(),
            tokens: ptr::null(),
            data_dir: ptr::null(),
            length_scale: 1.0,
            dict_dir: ptr::null(),
            lexicon: ptr::null(),
        }
    }
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct SherpaOnnxOfflineTtsModelConfig {
    pub vits: SherpaOnnxOfflineTtsVitsModelConfig,
    pub num_threads: i32,
    pub debug: i32,
    pub provider: *const c_char,
    pub matcha: SherpaOnnxOfflineTtsMatchaModelConfig,
    pub kokoro: SherpaOnnxOfflineTtsKokoroModelConfig,
}

impl Default for SherpaOnnxOfflineTtsModelConfig {
    fn default() -> Self {
        Self {
            vits: SherpaOnnxOfflineTtsVitsModelConfig::default(),
            num_threads: 2,
            debug: 0,
            provider: ptr::null(),
            matcha: SherpaOnnxOfflineTtsMatchaModelConfig::default(),
            kokoro: SherpaOnnxOfflineTtsKokoroModelConfig::default(),
        }
    }
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct SherpaOnnxOfflineTtsConfig {
    pub model: SherpaOnnxOfflineTtsModelConfig,
    pub rule_fsts: *const c_char,
    pub max_num_sentences: i32,
    pub rule_fars: *const c_char,
    pub silence_scale: f32,
}

impl Default for SherpaOnnxOfflineTtsConfig {
    fn default() -> Self {
        Self {
            model: SherpaOnnxOfflineTtsModelConfig::default(),
            rule_fsts: ptr::null(),
            max_num_sentences: 1,
            rule_fars: ptr::null(),
            silence_scale: 0.2,
        }
    }
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct SherpaOnnxGeneratedAudio {
    pub samples: *const f32,
    pub n: i32,
    pub sample_rate: i32,
}

#[repr(C)]
pub struct SherpaOnnxOfflineTts {
    _opaque: [u8; 0],
}

type FnCreateOfflineTts =
    unsafe extern "C" fn(*const SherpaOnnxOfflineTtsConfig) -> *const SherpaOnnxOfflineTts;
type FnDestroyOfflineTts = unsafe extern "C" fn(*const SherpaOnnxOfflineTts);
type FnOfflineTtsGenerate = unsafe extern "C" fn(
    *const SherpaOnnxOfflineTts,
    *const c_char,
    i32,
    f32,
) -> *const SherpaOnnxGeneratedAudio;
type FnDestroyGeneratedAudio = unsafe extern "C" fn(*const SherpaOnnxGeneratedAudio);

// ============================================================================
// DTOs & Errors
// ============================================================================

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct TtsRuntimeStatusDto {
    pub available: bool,
    pub runtime_dir: String,
    pub library_path: Option<String>,
    pub error: Option<String>,
    pub estimated_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct SynthesizedAudioDto {
    pub wav_base64: String,
    pub sample_rate: u32,
    pub duration_ms: u64,
}

#[derive(Debug, thiserror::Error)]
pub enum TtsRuntimeError {
    #[error("Neural TTS runtime not installed ({0})")]
    RuntimeNotInstalled(String),
    #[error("Failed to load sherpa-onnx shared library: {0}")]
    LibraryLoad(String),
    #[error("Failed to initialize sherpa-onnx TTS engine for '{0}'")]
    EngineInit(String),
    #[error("Neural TTS synthesis failed: {0}")]
    SynthesisFailed(String),
    #[error("Runtime download already in progress")]
    DownloadInProgress,
    #[error("Runtime download cancelled")]
    Cancelled,
    #[error("Unsupported platform for automatic runtime download: {0}")]
    UnsupportedPlatform(String),
    #[error("Runtime download failed: {0}")]
    DownloadFailed(String),
    #[error("Voice pack error: {0}")]
    Pack(#[from] TtsModelError),
    #[error("I/O error: {0}")]
    Io(String),
}

impl TtsRuntimeError {
    pub fn code(&self) -> &'static str {
        match self {
            Self::RuntimeNotInstalled(_) => "TTS_RUNTIME_NOT_INSTALLED",
            Self::LibraryLoad(_) => "TTS_RUNTIME_LOAD_ERROR",
            Self::EngineInit(_) => "TTS_ENGINE_INIT_ERROR",
            Self::SynthesisFailed(_) => "TTS_SYNTHESIS_ERROR",
            Self::DownloadInProgress => "TTS_RUNTIME_DOWNLOADING",
            Self::Cancelled => "TTS_DOWNLOAD_CANCELLED",
            Self::UnsupportedPlatform(_) => "TTS_RUNTIME_UNSUPPORTED_PLATFORM",
            Self::DownloadFailed(_) => "TTS_RUNTIME_DOWNLOAD_ERROR",
            Self::Pack(err) => err.code(),
            Self::Io(_) => "TTS_IO_ERROR",
        }
    }
}

// ============================================================================
// Dynamic Library Wrapper & Cached Engine
// ============================================================================

struct SherpaOnnxApi {
    _lib: Library,
    create_offline_tts: FnCreateOfflineTts,
    destroy_offline_tts: FnDestroyOfflineTts,
    offline_tts_generate: FnOfflineTtsGenerate,
    destroy_generated_audio: FnDestroyGeneratedAudio,
}

// SAFETY: The loaded `sherpa-onnx` C-API symbols are immutable function pointers
// valid for the lifetime of `_lib`. Access to `OfflineTts` instances is serialized
// behind `TtsRuntimeManager`'s mutex.
unsafe impl Send for SherpaOnnxApi {}
unsafe impl Sync for SherpaOnnxApi {}

impl SherpaOnnxApi {
    fn load(lib_path: &Path) -> Result<Self, TtsRuntimeError> {
        let lib = load_dynamic_library(lib_path)?;
        unsafe {
            let create_offline_tts = *lib
                .get::<FnCreateOfflineTts>(b"SherpaOnnxCreateOfflineTts\0")
                .map_err(|e| TtsRuntimeError::LibraryLoad(e.to_string()))?;
            let destroy_offline_tts = *lib
                .get::<FnDestroyOfflineTts>(b"SherpaOnnxDestroyOfflineTts\0")
                .map_err(|e| TtsRuntimeError::LibraryLoad(e.to_string()))?;
            let offline_tts_generate = *lib
                .get::<FnOfflineTtsGenerate>(b"SherpaOnnxOfflineTtsGenerate\0")
                .map_err(|e| TtsRuntimeError::LibraryLoad(e.to_string()))?;
            let destroy_generated_audio = *lib
                .get::<FnDestroyGeneratedAudio>(b"SherpaOnnxDestroyOfflineTtsGeneratedAudio\0")
                .map_err(|e| TtsRuntimeError::LibraryLoad(e.to_string()))?;

            Ok(Self {
                _lib: lib,
                create_offline_tts,
                destroy_offline_tts,
                offline_tts_generate,
                destroy_generated_audio,
            })
        }
    }
}

#[cfg(target_os = "windows")]
fn load_dynamic_library(path: &Path) -> Result<Library, TtsRuntimeError> {
    // LOAD_WITH_ALTERED_SEARCH_PATH (0x00000008) makes Windows search the DLL's
    // own directory first so sibling `onnxruntime.dll` resolves without PATH edits.
    const LOAD_WITH_ALTERED_SEARCH_PATH: u32 = 0x0000_0008;
    unsafe {
        libloading::os::windows::Library::load_with_flags(path, LOAD_WITH_ALTERED_SEARCH_PATH)
            .map(Library::from)
            .map_err(|e| TtsRuntimeError::LibraryLoad(format!("{}: {e}", path.display())))
    }
}

#[cfg(not(target_os = "windows"))]
fn load_dynamic_library(path: &Path) -> Result<Library, TtsRuntimeError> {
    unsafe {
        Library::new(path)
            .map_err(|e| TtsRuntimeError::LibraryLoad(format!("{}: {e}", path.display())))
    }
}

struct CachedTtsEngine {
    pack_id: String,
    api: Arc<SherpaOnnxApi>,
    ptr: *const SherpaOnnxOfflineTts,
}

// SAFETY: `CachedTtsEngine` is only accessed while holding `TtsRuntimeManager::inner` mutex.
unsafe impl Send for CachedTtsEngine {}

impl Drop for CachedTtsEngine {
    fn drop(&mut self) {
        if !self.ptr.is_null() {
            unsafe {
                (self.api.destroy_offline_tts)(self.ptr);
            }
            self.ptr = ptr::null();
        }
    }
}

#[derive(Default)]
struct RuntimeInner {
    api: Option<Arc<SherpaOnnxApi>>,
    cached: Option<CachedTtsEngine>,
}

pub struct TtsRuntimeManager {
    inner: Arc<Mutex<RuntimeInner>>,
    downloading: AtomicBool,
}

impl Default for TtsRuntimeManager {
    fn default() -> Self {
        Self::new()
    }
}

impl TtsRuntimeManager {
    pub fn new() -> Self {
        Self {
            inner: Arc::new(Mutex::new(RuntimeInner::default())),
            downloading: AtomicBool::new(false),
        }
    }

    pub fn runtime_dir(app_data_dir: &Path) -> PathBuf {
        app_data_dir.join(TTS_RUNTIME_DIR)
    }

    pub fn runtime_status(&self, app_data_dir: &Path) -> TtsRuntimeStatusDto {
        let dir = Self::runtime_dir(app_data_dir);
        let estimated_bytes = platform_runtime_estimated_bytes();
        match discover_library_path(app_data_dir) {
            Some(path) => TtsRuntimeStatusDto {
                available: true,
                runtime_dir: dir.to_string_lossy().into_owned(),
                library_path: Some(path.to_string_lossy().into_owned()),
                error: None,
                estimated_bytes,
            },
            None => TtsRuntimeStatusDto {
                available: false,
                runtime_dir: dir.to_string_lossy().into_owned(),
                library_path: None,
                error: Some(format!(
                    "Missing {} in {}",
                    platform_library_filename(),
                    dir.display()
                )),
                estimated_bytes,
            },
        }
    }

    /// Drop any cached ONNX engine for `pack_id` (e.g., before deleting pack files on Windows).
    pub fn invalidate_pack(&self, pack_id: &str) {
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        if guard.cached.as_ref().is_some_and(|c| c.pack_id == pack_id) {
            guard.cached = None;
        }
    }

    /// Download and extract the official platform `sherpa-onnx` shared runtime archive
    /// into `<app_data_dir>/tts-runtime/` if it is not already discoverable.
    pub async fn ensure_runtime(
        &self,
        app_data_dir: &Path,
    ) -> Result<TtsRuntimeStatusDto, TtsRuntimeError> {
        self.ensure_runtime_with_progress(app_data_dir, None, |_, _, _| {}).await
    }

    /// Download and extract the platform `sherpa-onnx` shared runtime archive with
    /// optional cancellation and throttled progress callbacks `(bytes_downloaded, total_bytes, stage)`.
    /// `stage` is `"downloading"` during HTTP transfer and `"extracting"` during archive extraction.
    pub async fn ensure_runtime_with_progress<F>(
        &self,
        app_data_dir: &Path,
        cancel: Option<Arc<AtomicBool>>,
        mut on_progress: F,
    ) -> Result<TtsRuntimeStatusDto, TtsRuntimeError>
    where
        F: FnMut(u64, u64, &str),
    {
        if discover_library_path(app_data_dir).is_some() {
            return Ok(self.runtime_status(app_data_dir));
        }

        if cancel.as_ref().is_some_and(|c| c.load(Ordering::SeqCst)) {
            return Err(TtsRuntimeError::Cancelled);
        }

        if self
            .downloading
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            return Err(TtsRuntimeError::DownloadInProgress);
        }

        let result = download_and_extract_runtime_with_progress(
            app_data_dir,
            cancel.as_deref(),
            &mut on_progress,
        )
        .await;
        self.downloading.store(false, Ordering::SeqCst);
        result?;

        let status = self.runtime_status(app_data_dir);
        if !status.available {
            return Err(TtsRuntimeError::RuntimeNotInstalled(format!(
                "Extracted runtime archive but {} was not found in {}",
                platform_library_filename(),
                status.runtime_dir
            )));
        }
        Ok(status)
    }

    /// Synthesize a single sentence using the installed neural voice pack on a blocking thread.
    pub async fn synthesize_sentence(
        &self,
        app_data_dir: PathBuf,
        pack_id: String,
        speaker_index: i32,
        text: String,
        speed: f32,
    ) -> Result<SynthesizedAudioDto, TtsRuntimeError> {
        let trimmed = text.trim().to_string();
        if trimmed.is_empty() {
            return Err(TtsRuntimeError::SynthesisFailed(
                "Cannot synthesize empty text".to_string(),
            ));
        }

        let clamped_speed = speed.clamp(0.5, 2.5);
        let inner = self.inner.clone();

        tokio::task::spawn_blocking(move || {
            synthesize_blocking(
                &inner,
                &app_data_dir,
                &pack_id,
                speaker_index,
                &trimmed,
                clamped_speed,
            )
        })
        .await
        .map_err(|e| TtsRuntimeError::SynthesisFailed(format!("Worker task failed: {e}")))?
    }
}

fn synthesize_blocking(
    inner: &Mutex<RuntimeInner>,
    app_data_dir: &Path,
    pack_id: &str,
    speaker_index: i32,
    text: &str,
    speed: f32,
) -> Result<SynthesizedAudioDto, TtsRuntimeError> {
    let resolved = resolve_installed_pack_files(app_data_dir, pack_id)?;
    let lib_path = discover_library_path(app_data_dir).ok_or_else(|| {
        TtsRuntimeError::RuntimeNotInstalled(format!(
            "{} not found in {}",
            platform_library_filename(),
            TtsRuntimeManager::runtime_dir(app_data_dir).display()
        ))
    })?;

    let mut guard = inner.lock().unwrap_or_else(|e| e.into_inner());
    let api = match &guard.api {
        Some(existing) => existing.clone(),
        None => {
            let loaded = Arc::new(SherpaOnnxApi::load(&lib_path)?);
            guard.api = Some(loaded.clone());
            loaded
        }
    };

    let needs_reload = guard.cached.as_ref().is_none_or(|c| c.pack_id != pack_id);
    if needs_reload {
        // Drop previous model first to free RAM before loading the next one.
        guard.cached = None;
        let ptr = create_offline_tts_instance(&api, &resolved)?;
        guard.cached =
            Some(CachedTtsEngine { pack_id: pack_id.to_string(), api: api.clone(), ptr });
    }

    let engine_ptr = guard.cached.as_ref().map(|c| c.ptr).unwrap_or(ptr::null());
    if engine_ptr.is_null() {
        return Err(TtsRuntimeError::EngineInit(pack_id.to_string()));
    }

    let c_text = CString::new(text).map_err(|_| {
        TtsRuntimeError::SynthesisFailed("Sentence contains interior NUL byte".to_string())
    })?;

    let (samples, sample_rate) = unsafe {
        let audio_ptr =
            (api.offline_tts_generate)(engine_ptr, c_text.as_ptr(), speaker_index, speed);
        if audio_ptr.is_null() {
            return Err(TtsRuntimeError::SynthesisFailed(
                "sherpa-onnx returned null audio buffer".to_string(),
            ));
        }
        let audio = &*audio_ptr;
        let n = audio.n.max(0) as usize;
        let sr = audio.sample_rate.max(8_000) as u32;
        let copied = if n > 0 && !audio.samples.is_null() {
            std::slice::from_raw_parts(audio.samples, n).to_vec()
        } else {
            Vec::new()
        };
        (api.destroy_generated_audio)(audio_ptr);
        (copied, sr)
    };

    if samples.is_empty() {
        return Err(TtsRuntimeError::SynthesisFailed(
            "sherpa-onnx produced zero audio samples".to_string(),
        ));
    }

    let duration_ms = ((samples.len() as u64) * 1000) / (sample_rate as u64);
    let wav_bytes = encode_wav_pcm16(&samples, sample_rate);
    let wav_base64 = base64_encode(&wav_bytes);

    Ok(SynthesizedAudioDto { wav_base64, sample_rate, duration_ms })
}

fn create_offline_tts_instance(
    api: &SherpaOnnxApi,
    files: &ResolvedPackFiles,
) -> Result<*const SherpaOnnxOfflineTts, TtsRuntimeError> {
    let c_model = to_cstring(&files.model_path)?;
    let c_tokens = to_cstring(&files.tokens_path)?;
    let c_voices = files.voices_path.as_deref().map(to_cstring).transpose()?;
    let c_data_dir = files.data_dir.as_deref().map(to_cstring).transpose()?;
    let c_lexicon = files.lexicon_path.as_deref().map(to_cstring).transpose()?;
    let c_provider = CString::new("cpu").unwrap();
    let c_empty = CString::new("").unwrap();

    let num_threads =
        std::thread::available_parallelism().map(|n| (n.get() / 2).clamp(1, 4) as i32).unwrap_or(2);

    let mut config = SherpaOnnxOfflineTtsConfig::default();
    config.model.num_threads = num_threads;
    config.model.debug = 0;
    config.model.provider = c_provider.as_ptr();
    config.rule_fsts = c_empty.as_ptr();
    config.rule_fars = c_empty.as_ptr();
    config.max_num_sentences = 1;
    config.silence_scale = 0.2;

    match files.engine.as_str() {
        "sherpa-kokoro" => {
            let voices_ptr = c_voices.as_ref().map(|s| s.as_ptr()).unwrap_or(c_empty.as_ptr());
            config.model.kokoro = SherpaOnnxOfflineTtsKokoroModelConfig {
                model: c_model.as_ptr(),
                voices: voices_ptr,
                tokens: c_tokens.as_ptr(),
                data_dir: c_data_dir.as_ref().map(|s| s.as_ptr()).unwrap_or(c_empty.as_ptr()),
                length_scale: 1.0,
                dict_dir: c_empty.as_ptr(),
                lexicon: c_lexicon.as_ref().map(|s| s.as_ptr()).unwrap_or(c_empty.as_ptr()),
            };
        }
        "sherpa-piper" => {
            config.model.vits = SherpaOnnxOfflineTtsVitsModelConfig {
                model: c_model.as_ptr(),
                lexicon: c_lexicon.as_ref().map(|s| s.as_ptr()).unwrap_or(c_empty.as_ptr()),
                tokens: c_tokens.as_ptr(),
                data_dir: c_data_dir.as_ref().map(|s| s.as_ptr()).unwrap_or(c_empty.as_ptr()),
                noise_scale: 0.667,
                noise_scale_w: 0.8,
                length_scale: 1.0,
                dict_dir: c_empty.as_ptr(),
            };
        }
        other => {
            return Err(TtsRuntimeError::EngineInit(format!("Unsupported engine '{other}'")));
        }
    }

    let ptr = unsafe { (api.create_offline_tts)(&config) };
    // Keep CStrings alive through the FFI call above.
    let _keep_alive: (
        &CString,
        &CString,
        &Option<CString>,
        &Option<CString>,
        &Option<CString>,
        &CString,
        &CString,
    ) = (&c_model, &c_tokens, &c_voices, &c_data_dir, &c_lexicon, &c_provider, &c_empty);

    if ptr.is_null() {
        return Err(TtsRuntimeError::EngineInit(files.pack_id.clone()));
    }
    Ok(ptr)
}

fn to_cstring(s: &str) -> Result<CString, TtsRuntimeError> {
    CString::new(s)
        .map_err(|_| TtsRuntimeError::EngineInit(format!("Path contains interior NUL byte: {s}")))
}

// ============================================================================
// Platform Library Discovery & On-Demand Runtime Download
// ============================================================================

pub fn platform_library_filename() -> &'static str {
    if cfg!(target_os = "windows") {
        "sherpa-onnx-c-api.dll"
    } else if cfg!(target_os = "macos") {
        "libsherpa-onnx-c-api.dylib"
    } else {
        "libsherpa-onnx-c-api.so"
    }
}

pub fn platform_runtime_estimated_bytes() -> u64 {
    #[cfg(all(target_os = "windows", target_arch = "x86_64"))]
    {
        22_927_777 // ~22 MB (sherpa-onnx-v1.11.5-win-x64-shared.tar.bz2)
    }
    #[cfg(target_os = "macos")]
    {
        36_082_364 // ~34 MB (sherpa-onnx-v1.11.5-osx-universal2-shared.tar.bz2)
    }
    #[cfg(all(target_os = "linux", target_arch = "x86_64"))]
    {
        23_413_973 // ~22 MB (sherpa-onnx-v1.11.5-linux-x64-shared.tar.bz2)
    }
    #[cfg(not(any(
        all(target_os = "windows", target_arch = "x86_64"),
        target_os = "macos",
        all(target_os = "linux", target_arch = "x86_64"),
    )))]
    {
        25_165_824 // ~24 MB fallback estimate
    }
}

pub fn platform_runtime_download_url() -> Result<&'static str, TtsRuntimeError> {
    #[cfg(all(target_os = "windows", target_arch = "x86_64"))]
    {
        Ok("https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.11.5/sherpa-onnx-v1.11.5-win-x64-shared.tar.bz2")
    }
    #[cfg(target_os = "macos")]
    {
        Ok("https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.11.5/sherpa-onnx-v1.11.5-osx-universal2-shared.tar.bz2")
    }
    #[cfg(all(target_os = "linux", target_arch = "x86_64"))]
    {
        Ok("https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.11.5/sherpa-onnx-v1.11.5-linux-x64-shared.tar.bz2")
    }
    #[cfg(all(target_os = "linux", target_arch = "aarch64"))]
    {
        Ok("https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.11.5/sherpa-onnx-v1.11.5-linux-aarch64-shared-cpu.tar.bz2")
    }
    #[cfg(not(any(
        all(target_os = "windows", target_arch = "x86_64"),
        target_os = "macos",
        all(target_os = "linux", target_arch = "x86_64"),
        all(target_os = "linux", target_arch = "aarch64"),
    )))]
    {
        Err(TtsRuntimeError::UnsupportedPlatform(format!(
            "{}-{} ({})",
            std::env::consts::OS,
            std::env::consts::ARCH,
            SHERPA_ONNX_VERSION
        )))
    }
}

pub fn discover_library_path(app_data_dir: &Path) -> Option<PathBuf> {
    let lib_name = platform_library_filename();
    let mut roots: Vec<PathBuf> = Vec::new();

    if let Ok(env_dir) = std::env::var("SHERPA_ONNX_LIB_DIR") {
        let trimmed = env_dir.trim();
        if !trimmed.is_empty() {
            roots.push(PathBuf::from(trimmed));
        }
    }

    roots.push(TtsRuntimeManager::runtime_dir(app_data_dir));

    if let Ok(exe) = std::env::current_exe() {
        if let Some(parent) = exe.parent() {
            roots.push(parent.to_path_buf());
        }
    }

    for root in roots {
        for candidate in
            [root.join(lib_name), root.join("lib").join(lib_name), root.join("bin").join(lib_name)]
        {
            if candidate.is_file() {
                return Some(candidate);
            }
        }
    }

    None
}

async fn download_and_extract_runtime_with_progress<F>(
    app_data_dir: &Path,
    cancel: Option<&AtomicBool>,
    on_progress: &mut F,
) -> Result<(), TtsRuntimeError>
where
    F: FnMut(u64, u64, &str),
{
    let url = platform_runtime_download_url()?;
    let runtime_dir = TtsRuntimeManager::runtime_dir(app_data_dir);
    fs::create_dir_all(&runtime_dir).map_err(|e| TtsRuntimeError::Io(e.to_string()))?;

    let part_path = runtime_dir.join(format!("sherpa-onnx-{SHERPA_ONNX_VERSION}.part"));
    let _ = fs::remove_file(&part_path);

    if cancel.is_some_and(|c| c.load(Ordering::SeqCst)) {
        return Err(TtsRuntimeError::Cancelled);
    }

    let client = reqwest::Client::builder()
        .user_agent(RUNTIME_USER_AGENT)
        .connect_timeout(Duration::from_secs(15))
        .read_timeout(Duration::from_secs(90))
        .redirect(reqwest::redirect::Policy::limited(10))
        .build()
        .map_err(|e| TtsRuntimeError::DownloadFailed(e.to_string()))?;

    let response =
        client.get(url).send().await.map_err(|e| TtsRuntimeError::DownloadFailed(e.to_string()))?;

    if !response.status().is_success() {
        return Err(TtsRuntimeError::DownloadFailed(format!(
            "HTTP {}",
            response.status().as_u16()
        )));
    }

    let total_bytes = response.content_length().unwrap_or_else(platform_runtime_estimated_bytes);
    if total_bytes > MAX_RUNTIME_DOWNLOAD_BYTES {
        return Err(TtsRuntimeError::DownloadFailed(
            "Runtime archive exceeded safety size limit".to_string(),
        ));
    }

    on_progress(0, total_bytes, "downloading");

    let mut file = File::create(&part_path).map_err(|e| TtsRuntimeError::Io(e.to_string()))?;
    let mut downloaded: u64 = 0;
    let mut last_emit = Instant::now();
    let mut last_emitted_bytes: u64 = 0;
    let mut stream = response.bytes_stream();
    while let Some(chunk_res) = stream.next().await {
        if cancel.is_some_and(|c| c.load(Ordering::SeqCst)) {
            drop(file);
            let _ = fs::remove_file(&part_path);
            return Err(TtsRuntimeError::Cancelled);
        }
        let chunk = match chunk_res {
            Ok(c) => c,
            Err(e) => {
                drop(file);
                let _ = fs::remove_file(&part_path);
                return Err(TtsRuntimeError::DownloadFailed(e.to_string()));
            }
        };
        downloaded = downloaded.saturating_add(chunk.len() as u64);
        if downloaded > MAX_RUNTIME_DOWNLOAD_BYTES {
            drop(file);
            let _ = fs::remove_file(&part_path);
            return Err(TtsRuntimeError::DownloadFailed(
                "Runtime archive exceeded safety size limit".to_string(),
            ));
        }
        if let Err(e) = file.write_all(&chunk) {
            drop(file);
            let _ = fs::remove_file(&part_path);
            return Err(TtsRuntimeError::Io(e.to_string()));
        }

        let bytes_delta = downloaded.saturating_sub(last_emitted_bytes);
        if last_emit.elapsed().as_millis() >= RUNTIME_PROGRESS_THROTTLE_MS
            || bytes_delta >= RUNTIME_PROGRESS_MIN_BYTES
        {
            on_progress(downloaded, total_bytes, "downloading");
            last_emit = Instant::now();
            last_emitted_bytes = downloaded;
        }
    }

    if cancel.is_some_and(|c| c.load(Ordering::SeqCst)) {
        drop(file);
        let _ = fs::remove_file(&part_path);
        return Err(TtsRuntimeError::Cancelled);
    }

    file.flush().map_err(|e| TtsRuntimeError::Io(e.to_string()))?;
    drop(file);

    on_progress(downloaded, total_bytes, "extracting");

    let extract_res = tokio::task::spawn_blocking({
        let part_path = part_path.clone();
        let runtime_dir = runtime_dir.clone();
        move || -> Result<(), TtsRuntimeError> {
            extract_tar_bz2_safely(&part_path, &runtime_dir)?;
            let _ = fs::remove_file(&part_path);
            normalize_single_root_dir(&runtime_dir)?;
            Ok(())
        }
    })
    .await
    .map_err(|e| TtsRuntimeError::DownloadFailed(format!("Extraction task failed: {e}")))?;

    if let Err(err) = extract_res {
        let _ = fs::remove_file(&part_path);
        return Err(err);
    }

    Ok(())
}

// ============================================================================
// PCM f32 -> 16-bit Mono WAV & Base64 Encoding
// ============================================================================

/// Encode normalized `f32` PCM samples (`[-1.0, 1.0]`) into a standard RIFF WAVE
/// 16-bit signed little-endian mono byte buffer.
pub fn encode_wav_pcm16(samples: &[f32], sample_rate: u32) -> Vec<u8> {
    let num_channels: u16 = 1;
    let bits_per_sample: u16 = 16;
    let byte_rate = sample_rate * u32::from(num_channels) * u32::from(bits_per_sample / 8);
    let block_align = num_channels * (bits_per_sample / 8);
    let data_size = (samples.len() as u32).saturating_mul(2);
    let riff_size = 36u32.saturating_add(data_size);

    let mut out = Vec::with_capacity(44 + data_size as usize);
    out.extend_from_slice(b"RIFF");
    out.extend_from_slice(&riff_size.to_le_bytes());
    out.extend_from_slice(b"WAVE");
    out.extend_from_slice(b"fmt ");
    out.extend_from_slice(&16u32.to_le_bytes()); // PCM fmt chunk size
    out.extend_from_slice(&1u16.to_le_bytes()); // PCM format = 1
    out.extend_from_slice(&num_channels.to_le_bytes());
    out.extend_from_slice(&sample_rate.to_le_bytes());
    out.extend_from_slice(&byte_rate.to_le_bytes());
    out.extend_from_slice(&block_align.to_le_bytes());
    out.extend_from_slice(&bits_per_sample.to_le_bytes());
    out.extend_from_slice(b"data");
    out.extend_from_slice(&data_size.to_le_bytes());

    for &sample in samples {
        let clamped = if sample.is_finite() { sample.clamp(-1.0, 1.0) } else { 0.0 };
        let pcm = (clamped * 32767.0).round() as i16;
        out.extend_from_slice(&pcm.to_le_bytes());
    }

    out
}

/// Pure-Rust standard Base64 encoder (RFC 4648) for compact IPC transport of WAV buffers.
pub fn base64_encode(input: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity(input.len().div_ceil(3) * 4);
    let mut i = 0;
    while i + 3 <= input.len() {
        let n = ((input[i] as u32) << 16) | ((input[i + 1] as u32) << 8) | (input[i + 2] as u32);
        out.push(TABLE[((n >> 18) & 0x3f) as usize] as char);
        out.push(TABLE[((n >> 12) & 0x3f) as usize] as char);
        out.push(TABLE[((n >> 6) & 0x3f) as usize] as char);
        out.push(TABLE[(n & 0x3f) as usize] as char);
        i += 3;
    }
    let rem = input.len() - i;
    if rem == 1 {
        let n = (input[i] as u32) << 16;
        out.push(TABLE[((n >> 18) & 0x3f) as usize] as char);
        out.push(TABLE[((n >> 12) & 0x3f) as usize] as char);
        out.push('=');
        out.push('=');
    } else if rem == 2 {
        let n = ((input[i] as u32) << 16) | ((input[i + 1] as u32) << 8);
        out.push(TABLE[((n >> 18) & 0x3f) as usize] as char);
        out.push(TABLE[((n >> 12) & 0x3f) as usize] as char);
        out.push(TABLE[((n >> 6) & 0x3f) as usize] as char);
        out.push('=');
    }
    out
}

// Keep `c_void` imported if needed for future callback extensions.
#[allow(dead_code)]
fn _assert_ffi_types(_: *mut c_void) {}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::tempdir;

    #[test]
    fn encode_wav_pcm16_produces_valid_riff_wave_header_and_clamped_samples() {
        let samples = [0.0f32, 0.5, -0.5, 1.5, -2.0, f32::NAN];
        let wav = encode_wav_pcm16(&samples, 24_000);

        assert_eq!(&wav[0..4], b"RIFF");
        assert_eq!(&wav[8..12], b"WAVE");
        assert_eq!(&wav[12..16], b"fmt ");
        assert_eq!(&wav[36..40], b"data");

        let data_len = u32::from_le_bytes(wav[40..44].try_into().unwrap());
        assert_eq!(data_len as usize, samples.len() * 2);
        assert_eq!(wav.len(), 44 + samples.len() * 2);

        let sr = u32::from_le_bytes(wav[24..28].try_into().unwrap());
        assert_eq!(sr, 24_000);

        let s0 = i16::from_le_bytes(wav[44..46].try_into().unwrap());
        let s3 = i16::from_le_bytes(wav[50..52].try_into().unwrap());
        let s4 = i16::from_le_bytes(wav[52..54].try_into().unwrap());
        let s5 = i16::from_le_bytes(wav[54..56].try_into().unwrap());
        assert_eq!(s0, 0);
        assert_eq!(s3, 32767);
        assert_eq!(s4, -32767);
        assert_eq!(s5, 0);
    }

    #[test]
    fn base64_encode_matches_standard_vectors() {
        assert_eq!(base64_encode(b""), "");
        assert_eq!(base64_encode(b"f"), "Zg==");
        assert_eq!(base64_encode(b"fo"), "Zm8=");
        assert_eq!(base64_encode(b"foo"), "Zm9v");
        assert_eq!(base64_encode(b"foobar"), "Zm9vYmFy");
        assert_eq!(base64_encode(b"RIFF"), "UklGRg==");
    }

    #[test]
    fn runtime_status_detects_missing_and_present_library() {
        let dir = tempdir().unwrap();
        let mgr = TtsRuntimeManager::new();

        // Only check when SHERPA_ONNX_LIB_DIR isn't set in the test host env.
        if std::env::var("SHERPA_ONNX_LIB_DIR").is_err() {
            let status_missing = mgr.runtime_status(dir.path());
            assert!(!status_missing.available);
            assert!(status_missing.error.is_some());
        }

        let lib_dir = TtsRuntimeManager::runtime_dir(dir.path()).join("lib");
        fs::create_dir_all(&lib_dir).unwrap();
        fs::write(lib_dir.join(platform_library_filename()), b"stub-lib").unwrap();

        let status_present = mgr.runtime_status(dir.path());
        assert!(status_present.available);
        assert!(status_present.error.is_none());
        assert!(status_present.library_path.is_some());
    }

    #[test]
    fn c_api_structs_have_valid_default_layout() {
        let cfg = SherpaOnnxOfflineTtsConfig::default();
        assert_eq!(cfg.max_num_sentences, 1);
        assert_eq!(cfg.model.num_threads, 2);
        assert!(std::mem::size_of::<SherpaOnnxOfflineTtsConfig>() > 0);
        assert!(std::mem::size_of::<SherpaOnnxGeneratedAudio>() > 0);
    }

    #[test]
    fn platform_runtime_estimated_bytes_is_positive_and_within_limit() {
        let estimated = platform_runtime_estimated_bytes();
        assert!(estimated >= 10 * 1024 * 1024);
        assert!(estimated < MAX_RUNTIME_DOWNLOAD_BYTES);
    }

    #[tokio::test]
    async fn ensure_runtime_with_progress_skips_download_when_library_present() {
        let dir = tempdir().unwrap();
        let lib_dir = TtsRuntimeManager::runtime_dir(dir.path()).join("lib");
        fs::create_dir_all(&lib_dir).unwrap();
        fs::write(lib_dir.join(platform_library_filename()), b"stub-lib").unwrap();

        let mgr = TtsRuntimeManager::new();
        let mut progress_calls = 0usize;
        let status = mgr
            .ensure_runtime_with_progress(dir.path(), None, |_, _, _| {
                progress_calls += 1;
            })
            .await
            .unwrap();
        assert!(status.available);
        assert_eq!(progress_calls, 0);
    }

    #[tokio::test]
    async fn ensure_runtime_with_progress_aborts_when_pre_cancelled() {
        if std::env::var("SHERPA_ONNX_LIB_DIR").is_ok() {
            return;
        }
        let dir = tempdir().unwrap();
        let mgr = TtsRuntimeManager::new();
        let cancel = Arc::new(AtomicBool::new(true));
        let err = mgr
            .ensure_runtime_with_progress(dir.path(), Some(cancel), |_, _, _| {})
            .await
            .unwrap_err();
        assert!(matches!(err, TtsRuntimeError::Cancelled));
        assert_eq!(err.code(), "TTS_DOWNLOAD_CANCELLED");
    }
}
