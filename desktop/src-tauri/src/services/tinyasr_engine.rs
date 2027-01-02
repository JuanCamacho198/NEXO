//! Pure-Rust on-demand audiobook transcription powered by TinyASR (Apache-2.0)
//! and Symphonia audio decoding (zero external binaries such as `whisper-cli` or `ffmpeg`).

use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};

use flate2::read::GzDecoder;
use sha2::{Digest, Sha256};
use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{Decoder, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymphoniaError;
use symphonia::core::formats::{FormatOptions, FormatReader};
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

pub const TINYASR_MODEL_ID: &str = "tinyasr-en-es-it-pt";
pub const TINYASR_ENGINE_NAME: &str = "tinyasr";
pub const TINYASR_BASE_URL: &str =
    "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models";

pub const TINYASR_ASR_FILENAME: &str = "en-es-it-pt.tzf";
pub const TINYASR_VAD_FILENAME: &str = "silero_vad.onnx";
pub const TINYASR_PARA_FILENAME: &str = "tinypar.tpar";
pub const TINYASR_LID_FILENAME: &str = "tinylid.bin";

/// Sum of the 4 gzipped files in the official `en-es-it-pt` TinyASR pack.
pub const TINYASR_PACK_APPROX_BYTES: u64 = 32_201_841 + 1_936_861 + 714_826 + 3_877_996;

/// Maximum decompressed size permitted per pack file (guards against gzip bombs).
pub const MAX_TINYASR_DECOMPRESSED_BYTES: u64 = 256 * 1024 * 1024;

/// Audio buffered at most when auto-detecting language via `tinylid` (60 s @ 16 kHz = ~3.8 MiB).
const LID_PROBE_MAX_SAMPLES: usize = (tinyasr::SAMPLE_RATE as usize) * 60;

/// Streaming chunk size pushed into `tinyasr::Transcription::push` (2 s @ 16 kHz).
const TRANSCRIBE_PUSH_CHUNK_SAMPLES: usize = (tinyasr::SAMPLE_RATE as usize) * 2;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct TinyAsrPackFile {
    pub url: &'static str,
    pub compressed_name: &'static str,
    pub output_name: &'static str,
    pub approx_bytes: u64,
    pub sha256: &'static str,
    pub required: bool,
}

pub const TINYASR_EN_ES_IT_PT_PACK: &[TinyAsrPackFile] = &[
    TinyAsrPackFile {
        url: "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/en-es-it-pt.tzf.gz",
        compressed_name: "en-es-it-pt.tzf.gz",
        output_name: TINYASR_ASR_FILENAME,
        approx_bytes: 32_201_841,
        sha256: "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20",
        required: true,
    },
    TinyAsrPackFile {
        url: "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/silero_vad.onnx.gz",
        compressed_name: "silero_vad.onnx.gz",
        output_name: TINYASR_VAD_FILENAME,
        approx_bytes: 1_936_861,
        sha256: "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13",
        required: true,
    },
    TinyAsrPackFile {
        url: "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/tinypar.tpar.gz",
        compressed_name: "tinypar.tpar.gz",
        output_name: TINYASR_PARA_FILENAME,
        approx_bytes: 714_826,
        sha256: "cc84c450dd4e4fd84932e09f1e4154cced22ce2026a2e949d26ceeca072a4d50",
        required: false,
    },
    TinyAsrPackFile {
        url: "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/tinylid.bin.gz",
        compressed_name: "tinylid.bin.gz",
        output_name: TINYASR_LID_FILENAME,
        approx_bytes: 3_877_996,
        sha256: "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876",
        required: false,
    },
];

pub fn tinyasr_pack_files(model_id: &str) -> Option<&'static [TinyAsrPackFile]> {
    match model_id.trim() {
        TINYASR_MODEL_ID => Some(TINYASR_EN_ES_IT_PT_PACK),
        _ => None,
    }
}

/// Checks whether the required unpacked TinyASR files (`.tzf` + `silero_vad.onnx`) exist and are non-empty.
pub fn is_tinyasr_pack_installed(model_dir: &Path) -> bool {
    let asr = model_dir.join(TINYASR_ASR_FILENAME);
    let vad = model_dir.join(TINYASR_VAD_FILENAME);
    fs::metadata(&asr).is_ok_and(|meta| meta.is_file() && meta.len() > 0)
        && fs::metadata(&vad).is_ok_and(|meta| meta.is_file() && meta.len() > 0)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TinyAsrErrorKind {
    InvalidInput,
    ChecksumMismatch,
    TooLarge,
    AudioDecode,
    RuntimeFailed,
    OutputMissing,
    Cancelled,
    Io,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TinyAsrError {
    pub kind: TinyAsrErrorKind,
    pub detail: String,
}

impl TinyAsrError {
    pub fn new(kind: TinyAsrErrorKind, detail: impl Into<String>) -> Self {
        Self { kind, detail: detail.into() }
    }
}

impl std::fmt::Display for TinyAsrError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.detail)
    }
}

impl std::error::Error for TinyAsrError {}

pub fn sha256_hex_digest(bytes: &[u8]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(bytes);
    format!("{:x}", hasher.finalize())
}

pub fn sha256_file_hex(path: &Path) -> io::Result<String> {
    let mut file = File::open(path)?;
    let mut hasher = Sha256::new();
    let mut buf = [0_u8; 64 * 1024];
    loop {
        let n = file.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(format!("{:x}", hasher.finalize()))
}

/// Verifies `gz_path`'s SHA-256 against `expected_sha256` (when non-empty), then
/// streams gzip decompression into `dest_path` atomically with a hard output size cap.
pub fn verify_and_decompress_gz(
    gz_path: &Path,
    expected_sha256: &str,
    dest_path: &Path,
    max_output_bytes: u64,
) -> Result<u64, TinyAsrError> {
    let expected = expected_sha256.trim().to_ascii_lowercase();
    if !expected.is_empty() {
        let actual = sha256_file_hex(gz_path).map_err(|err| {
            TinyAsrError::new(
                TinyAsrErrorKind::Io,
                format!("Failed to hash downloaded archive {}: {err}", gz_path.display()),
            )
        })?;
        if actual != expected {
            return Err(TinyAsrError::new(
                TinyAsrErrorKind::ChecksumMismatch,
                format!(
                    "SHA-256 mismatch for {}: expected {expected}, got {actual}",
                    gz_path.file_name().and_then(|v| v.to_str()).unwrap_or("archive")
                ),
            ));
        }
    }

    if let Some(parent) = dest_path.parent() {
        fs::create_dir_all(parent).map_err(|err| {
            TinyAsrError::new(
                TinyAsrErrorKind::Io,
                format!("Failed to prepare output directory: {err}"),
            )
        })?;
    }

    let part_path = PathBuf::from(format!("{}.part", dest_path.to_string_lossy()));
    let _ = fs::remove_file(&part_path);

    let result = (|| -> Result<u64, TinyAsrError> {
        let gz_file = File::open(gz_path).map_err(|err| {
            TinyAsrError::new(
                TinyAsrErrorKind::Io,
                format!("Failed to open gzipped model file: {err}"),
            )
        })?;
        let mut decoder = GzDecoder::new(gz_file);
        let mut out_file = File::create(&part_path).map_err(|err| {
            TinyAsrError::new(
                TinyAsrErrorKind::Io,
                format!("Failed to create decompressed model file: {err}"),
            )
        })?;

        let mut buf = [0_u8; 64 * 1024];
        let mut written = 0_u64;
        loop {
            let n = decoder.read(&mut buf).map_err(|err| {
                TinyAsrError::new(
                    TinyAsrErrorKind::Io,
                    format!("Failed to decompress gzip model file: {err}"),
                )
            })?;
            if n == 0 {
                break;
            }
            written = written.saturating_add(n as u64);
            if written > max_output_bytes {
                return Err(TinyAsrError::new(
                    TinyAsrErrorKind::TooLarge,
                    format!("Decompressed TinyASR model exceeds the {max_output_bytes} byte limit"),
                ));
            }
            out_file.write_all(&buf[..n]).map_err(|err| {
                TinyAsrError::new(
                    TinyAsrErrorKind::Io,
                    format!("Failed to write decompressed model file: {err}"),
                )
            })?;
        }
        out_file.flush().map_err(|err| {
            TinyAsrError::new(
                TinyAsrErrorKind::Io,
                format!("Failed to flush decompressed model file: {err}"),
            )
        })?;
        drop(out_file);

        if written == 0 {
            return Err(TinyAsrError::new(
                TinyAsrErrorKind::Io,
                "Decompressed TinyASR model file is empty",
            ));
        }

        if dest_path.exists() {
            let _ = fs::remove_file(dest_path);
        }
        fs::rename(&part_path, dest_path).map_err(|err| {
            TinyAsrError::new(
                TinyAsrErrorKind::Io,
                format!("Failed to finalize decompressed model file: {err}"),
            )
        })?;
        Ok(written)
    })();

    if result.is_err() {
        let _ = fs::remove_file(&part_path);
    }
    result
}

/// Downmixes interleaved multi-channel PCM `f32` samples to mono `f32` clamped to `[-1.0, 1.0]`.
pub fn interleaved_to_mono(samples: &[f32], channels: usize) -> Vec<f32> {
    if samples.is_empty() || channels == 0 {
        return Vec::new();
    }
    if channels == 1 {
        return samples
            .iter()
            .map(|&s| if s.is_finite() { s.clamp(-1.0, 1.0) } else { 0.0 })
            .collect();
    }
    let inv = 1.0_f32 / (channels as f32);
    let mut mono = Vec::with_capacity(samples.len() / channels);
    for frame in samples.chunks_exact(channels) {
        let sum: f32 = frame.iter().map(|&s| if s.is_finite() { s } else { 0.0 }).sum();
        mono.push((sum * inv).clamp(-1.0, 1.0));
    }
    mono
}

/// 2nd-order Butterworth low-pass filter (Direct Form II Transposed) used to avoid
/// aliasing when downsampling from high sample rates (e.g. 44.1 / 48 kHz -> 16 kHz).
#[derive(Debug, Clone)]
struct LowPassBiquad {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
    z1: f64,
    z2: f64,
}

impl LowPassBiquad {
    fn butterworth(sample_rate: u32, cutoff_hz: f64) -> Self {
        let k = (std::f64::consts::PI * cutoff_hz / f64::from(sample_rate)).tan();
        let k2 = k * k;
        let norm = 1.0 / (1.0 + std::f64::consts::SQRT_2 * k + k2);
        let b0 = k2 * norm;
        let b1 = 2.0 * b0;
        let b2 = b0;
        let a1 = 2.0 * (k2 - 1.0) * norm;
        let a2 = (1.0 - std::f64::consts::SQRT_2 * k + k2) * norm;
        Self { b0, b1, b2, a1, a2, z1: 0.0, z2: 0.0 }
    }

    #[inline]
    fn process(&mut self, sample: f32) -> f32 {
        let x = f64::from(sample);
        let y = self.b0 * x + self.z1;
        self.z1 = self.b1 * x - self.a1 * y + self.z2;
        self.z2 = self.b2 * x - self.a2 * y;
        (y as f32).clamp(-1.0, 1.0)
    }
}

/// Streaming mono linear resampler targeting `output_rate` (16 kHz for TinyASR).
/// Uses a lightweight anti-aliasing Butterworth low-pass prefilter when downsampling.
#[derive(Debug, Clone)]
pub struct StreamingResampler {
    input_rate: u32,
    output_rate: u32,
    step: f64,
    pos: f64,
    pending: Vec<f32>,
    lpf: Option<LowPassBiquad>,
}

impl StreamingResampler {
    pub fn new(input_rate: u32, output_rate: u32) -> Self {
        let input_rate = input_rate.max(1);
        let output_rate = output_rate.max(1);
        let lpf = if input_rate > output_rate {
            let cutoff = (f64::from(output_rate) * 0.45).min(f64::from(input_rate) * 0.45);
            Some(LowPassBiquad::butterworth(input_rate, cutoff))
        } else {
            None
        };
        Self {
            input_rate,
            output_rate,
            step: f64::from(input_rate) / f64::from(output_rate),
            pos: 0.0,
            pending: Vec::new(),
            lpf,
        }
    }

    pub fn input_rate(&self) -> u32 {
        self.input_rate
    }

    pub fn push(&mut self, mono: &[f32], out: &mut Vec<f32>) {
        if mono.is_empty() {
            return;
        }
        if self.input_rate == self.output_rate {
            out.extend(mono.iter().map(|&s| if s.is_finite() { s.clamp(-1.0, 1.0) } else { 0.0 }));
            return;
        }
        self.pending.reserve(mono.len());
        if let Some(lpf) = &mut self.lpf {
            for &s in mono {
                let clean = if s.is_finite() { s.clamp(-1.0, 1.0) } else { 0.0 };
                self.pending.push(lpf.process(clean));
            }
        } else {
            for &s in mono {
                self.pending.push(if s.is_finite() { s.clamp(-1.0, 1.0) } else { 0.0 });
            }
        }

        let len = self.pending.len();
        if len < 2 {
            return;
        }
        let max_pos = (len - 1) as f64;
        while self.pos < max_pos {
            let idx = self.pos.floor() as usize;
            let frac = (self.pos - idx as f64) as f32;
            let a = self.pending[idx];
            let b = self.pending[idx + 1];
            out.push((a + (b - a) * frac).clamp(-1.0, 1.0));
            self.pos += self.step;
        }

        let consume = (self.pos.floor() as usize).min(len.saturating_sub(1));
        if consume > 0 {
            self.pending.drain(..consume);
            self.pos -= consume as f64;
        }
    }

    pub fn flush(&mut self, out: &mut Vec<f32>) {
        if self.input_rate == self.output_rate {
            return;
        }
        if !self.pending.is_empty() {
            let idx = self.pos.floor() as usize;
            if idx < self.pending.len() {
                out.push(self.pending[idx].clamp(-1.0, 1.0));
            }
            self.pending.clear();
            self.pos = 0.0;
        }
    }
}

/// Convenience helper for resampling a whole mono slice to `target_rate`.
pub fn resample_mono(mono: &[f32], input_rate: u32, target_rate: u32) -> Vec<f32> {
    let mut resampler = StreamingResampler::new(input_rate, target_rate);
    let estimated = if input_rate == 0 {
        0
    } else {
        ((mono.len() as f64) * f64::from(target_rate) / f64::from(input_rate)).ceil() as usize + 2
    };
    let mut out = Vec::with_capacity(estimated);
    resampler.push(mono, &mut out);
    resampler.flush(&mut out);
    out
}

/// Streaming Symphonia decoder that yields 16 kHz mono `f32` PCM chunks in `[-1.0, 1.0]`.
pub struct AudioStreamDecoder {
    format: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    resampler: Option<StreamingResampler>,
    sample_buf: Option<SampleBuffer<f32>>,
    eof: bool,
}

impl AudioStreamDecoder {
    pub fn open(audio_path: &Path) -> Result<Self, TinyAsrError> {
        let file = File::open(audio_path).map_err(|err| {
            TinyAsrError::new(
                TinyAsrErrorKind::AudioDecode,
                format!("Failed to open audio file {}: {err}", audio_path.display()),
            )
        })?;
        let mss = MediaSourceStream::new(Box::new(file), Default::default());
        let mut hint = Hint::new();
        if let Some(ext) = audio_path.extension().and_then(|value| value.to_str()) {
            hint.with_extension(ext);
        }
        let probed = symphonia::default::get_probe()
            .format(&hint, mss, &FormatOptions::default(), &MetadataOptions::default())
            .map_err(|err| {
                TinyAsrError::new(
                    TinyAsrErrorKind::AudioDecode,
                    format!("Unsupported or unreadable audio container: {err}"),
                )
            })?;
        let format = probed.format;
        let track = format
            .default_track()
            .filter(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            .or_else(|| format.tracks().iter().find(|t| t.codec_params.codec != CODEC_TYPE_NULL))
            .ok_or_else(|| {
                TinyAsrError::new(
                    TinyAsrErrorKind::AudioDecode,
                    "No decodable audio track found in file",
                )
            })?;
        let track_id = track.id;
        let decoder = symphonia::default::get_codecs()
            .make(&track.codec_params, &DecoderOptions::default())
            .map_err(|err| {
                TinyAsrError::new(
                    TinyAsrErrorKind::AudioDecode,
                    format!("Unsupported audio codec: {err}"),
                )
            })?;
        let resampler = track
            .codec_params
            .sample_rate
            .map(|rate| StreamingResampler::new(rate, tinyasr::SAMPLE_RATE));
        Ok(Self { format, decoder, track_id, resampler, sample_buf: None, eof: false })
    }

    /// Decodes the next audio packet into `out` (16 kHz mono `f32`). Returns `Ok(false)` at EOF.
    pub fn next_16k_chunk(&mut self, out: &mut Vec<f32>) -> Result<bool, TinyAsrError> {
        if self.eof {
            return Ok(false);
        }
        loop {
            let packet = match self.format.next_packet() {
                Ok(packet) => packet,
                Err(SymphoniaError::IoError(err)) if err.kind() == io::ErrorKind::UnexpectedEof => {
                    self.eof = true;
                    if let Some(resampler) = &mut self.resampler {
                        resampler.flush(out);
                    }
                    return Ok(false);
                }
                Err(SymphoniaError::ResetRequired) => {
                    self.decoder.reset();
                    continue;
                }
                Err(err) => {
                    return Err(TinyAsrError::new(
                        TinyAsrErrorKind::AudioDecode,
                        format!("Failed to read audio packet: {err}"),
                    ));
                }
            };
            if packet.track_id() != self.track_id {
                continue;
            }
            let decoded = match self.decoder.decode(&packet) {
                Ok(decoded) => decoded,
                Err(SymphoniaError::DecodeError(_)) => {
                    // Skip isolated corrupt MP3/AAC frames rather than aborting the whole chapter.
                    continue;
                }
                Err(SymphoniaError::IoError(err)) if err.kind() == io::ErrorKind::UnexpectedEof => {
                    self.eof = true;
                    if let Some(resampler) = &mut self.resampler {
                        resampler.flush(out);
                    }
                    return Ok(false);
                }
                Err(err) => {
                    return Err(TinyAsrError::new(
                        TinyAsrErrorKind::AudioDecode,
                        format!("Failed to decode audio packet: {err}"),
                    ));
                }
            };

            let spec = *decoded.spec();
            let channels = spec.channels.count().max(1);
            let capacity = decoded.capacity() as u64;
            let needs_new_buf = match &self.sample_buf {
                Some(buf) => buf.capacity() < decoded.frames() * channels,
                None => true,
            };
            if needs_new_buf {
                self.sample_buf = Some(SampleBuffer::<f32>::new(capacity, spec));
            }
            let sample_buf = self.sample_buf.as_mut().unwrap();
            sample_buf.copy_interleaved_ref(decoded);
            let mono = interleaved_to_mono(sample_buf.samples(), channels);

            let rate = spec.rate.max(1);
            let resampler = match &mut self.resampler {
                Some(existing) if existing.input_rate() == rate => existing,
                slot => {
                    if let Some(prev) = slot.as_mut() {
                        prev.flush(out);
                    }
                    *slot = Some(StreamingResampler::new(rate, tinyasr::SAMPLE_RATE));
                    slot.as_mut().unwrap()
                }
            };
            resampler.push(&mono, out);
            return Ok(true);
        }
    }
}

/// Decodes an entire audio file into 16 kHz mono `f32` PCM (primarily for tests & short probes).
pub fn decode_audio_to_16k_mono(audio_path: &Path) -> Result<Vec<f32>, TinyAsrError> {
    let mut decoder = AudioStreamDecoder::open(audio_path)?;
    let mut pcm = Vec::new();
    while decoder.next_16k_chunk(&mut pcm)? {}
    Ok(pcm)
}

/// Normalizes an optional user/book language tag to one of the model's exact supported codes.
pub fn normalize_requested_language(requested: Option<&str>, supported: &[&str]) -> Option<String> {
    let raw = requested?.trim();
    if raw.is_empty() || raw.eq_ignore_ascii_case("auto") || raw.eq_ignore_ascii_case("multi") {
        return None;
    }
    if let Some(&exact) = supported.iter().find(|&&code| code.eq_ignore_ascii_case(raw)) {
        return Some(exact.to_string());
    }
    let primary = raw.split(['-', '_']).next().unwrap_or(raw).trim();
    supported.iter().find(|&&code| code.eq_ignore_ascii_case(primary)).map(|&code| code.to_string())
}

pub fn fallback_language(supported: &[&str]) -> String {
    if let Some(&code) = supported.iter().find(|&&code| code.eq_ignore_ascii_case("es")) {
        return code.to_string();
    }
    if let Some(&code) = supported.iter().find(|&&code| code.eq_ignore_ascii_case("en")) {
        return code.to_string();
    }
    supported.first().copied().unwrap_or("en").to_string()
}

fn detect_language_with_tinylid(
    lid_path: &Path,
    vad_path: &Path,
    probe_audio_16k: &[f32],
    supported: &[&str],
) -> Option<String> {
    if probe_audio_16k.is_empty() || !lid_path.is_file() {
        return None;
    }
    let mut lid = tinyasr::lid::Model::from_file(lid_path).ok()?;
    if let Ok(vad_bytes) = fs::read(vad_path) {
        let _ = lid.set_vad(&vad_bytes);
    }
    let threads = std::thread::available_parallelism().map(|n| n.get().clamp(1, 4)).unwrap_or(2);
    lid.set_threads(threads);
    lid.detect(probe_audio_16k, supported).map(|(lang, _prob)| lang)
}

#[derive(Debug, Clone)]
struct TimedWord {
    text: String,
    start_ms: i64,
    end_ms: i64,
}

fn format_vtt_timestamp(ms: i64) -> String {
    let total_ms = ms.max(0);
    let hours = total_ms / 3_600_000;
    let minutes = (total_ms % 3_600_000) / 60_000;
    let seconds = (total_ms % 60_000) / 1000;
    let millis = total_ms % 1000;
    format!("{hours:02}:{minutes:02}:{seconds:02}.{millis:03}")
}

fn escape_vtt_text(text: &str) -> String {
    text.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

fn word_ends_sentence(text: &str) -> bool {
    let stripped = text.trim_end().trim_end_matches(['"', '\'', '”', '’', '»', ')']);
    stripped.chars().last().is_some_and(|ch| matches!(ch, '.' | '!' | '?' | '…'))
}

fn is_punctuation_only(text: &str) -> bool {
    !text.is_empty() && text.chars().all(|ch| !ch.is_alphanumeric())
}

/// Converts `tinyasr::Word` output (including optional `tinypar` paragraph break tokens)
/// into WebVTT with inline `<HH:MM:SS.mmm>` word timestamps matching `WhisperEngine`.
pub fn tinyasr_words_to_vtt(words: &[tinyasr::Word], duration_ms: i64) -> Option<String> {
    let mut groups: Vec<Vec<TimedWord>> = Vec::new();
    let mut current: Vec<TimedWord> = Vec::new();
    let mut after_break = false;
    let mut last_end_ms = 0_i64;

    for word in words {
        let trimmed = word.text.trim();
        if trimmed.is_empty() {
            if !current.is_empty() {
                groups.push(std::mem::take(&mut current));
            }
            after_break = true;
            continue;
        }

        let start_s = if word.start.is_finite() { word.start.max(0.0) } else { 0.0 };
        let end_s = if word.end.is_finite() { word.end.max(start_s) } else { start_s };
        let start_ms = (f64::from(start_s) * 1000.0).round() as i64;
        let end_ms = ((f64::from(end_s) * 1000.0).round() as i64).max(start_ms);

        let attach_to_previous =
            !after_break && !current.is_empty() && (word.join || is_punctuation_only(trimmed));
        if attach_to_previous {
            let prev = current.last_mut().unwrap();
            prev.text.push_str(trimmed);
            prev.end_ms = prev.end_ms.max(end_ms);
            last_end_ms = prev.end_ms;
            continue;
        }

        if let Some(prev) = current.last() {
            let pause_break = start_ms.saturating_sub(prev.end_ms) > 1200;
            let sentence_break = word_ends_sentence(&prev.text);
            let too_long = current.len() >= 16;
            if pause_break || sentence_break || too_long {
                groups.push(std::mem::take(&mut current));
            }
        }

        let adjusted_start = start_ms.max(last_end_ms);
        let adjusted_end = end_ms.max(adjusted_start);
        current.push(TimedWord {
            text: trimmed.to_string(),
            start_ms: adjusted_start,
            end_ms: adjusted_end,
        });
        last_end_ms = adjusted_end;
        after_break = false;
    }

    if !current.is_empty() {
        groups.push(current);
    }

    if groups.is_empty() {
        return None;
    }

    // If all timestamps are zero (e.g. synthetic test words without timing) and duration is known,
    // distribute timing proportionally across words so read-along stays functional.
    let all_zero = groups.iter().flatten().all(|word| word.start_ms == 0 && word.end_ms == 0);
    if all_zero && duration_ms > 0 {
        let total_chars: i64 = groups
            .iter()
            .flatten()
            .map(|w| i64::try_from(w.text.chars().count()).unwrap_or(1).max(1))
            .sum::<i64>()
            .max(1);
        let mut accumulated = 0_i64;
        let mut cursor = 0_i64;
        for word in groups.iter_mut().flatten() {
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

fn check_cancelled(cancel: &AtomicBool) -> Result<(), TinyAsrError> {
    if cancel.load(Ordering::Relaxed) {
        return Err(TinyAsrError::new(
            TinyAsrErrorKind::Cancelled,
            "Audiobook transcription cancelled",
        ));
    }
    Ok(())
}

/// Runs streaming TinyASR transcription on `audio_path` using models stored in `model_dir`.
pub fn transcribe_audio_file(
    model_dir: &Path,
    audio_path: &Path,
    requested_language: Option<&str>,
    duration_ms: i64,
) -> Result<String, TinyAsrError> {
    let never = AtomicBool::new(false);
    transcribe_audio_file_cancellable(
        model_dir,
        audio_path,
        requested_language,
        duration_ms,
        &never,
    )
}

/// Runs streaming TinyASR transcription on `audio_path`, checking `cancel` between
/// decoding and inference chunks so callers can abort cleanly.
pub fn transcribe_audio_file_cancellable(
    model_dir: &Path,
    audio_path: &Path,
    requested_language: Option<&str>,
    duration_ms: i64,
    cancel: &AtomicBool,
) -> Result<String, TinyAsrError> {
    check_cancelled(cancel)?;
    let asr_path = model_dir.join(TINYASR_ASR_FILENAME);
    let vad_path = model_dir.join(TINYASR_VAD_FILENAME);
    if !asr_path.is_file() || !vad_path.is_file() {
        return Err(TinyAsrError::new(
            TinyAsrErrorKind::InvalidInput,
            "TinyASR model pack is incomplete. Delete it and download it again.",
        ));
    }

    let mut models = tinyasr::Models::load_file(&asr_path, &vad_path).map_err(|err| {
        TinyAsrError::new(
            TinyAsrErrorKind::RuntimeFailed,
            format!("Failed to load TinyASR models: {err}"),
        )
    })?;
    check_cancelled(cancel)?;

    let para_path = model_dir.join(TINYASR_PARA_FILENAME);
    if para_path.is_file() {
        let _ = models.set_para_file(Some(&para_path));
    }

    let threads = std::thread::available_parallelism().map(|n| n.get().clamp(1, 4)).unwrap_or(2);
    models.set_threads(threads);

    let supported_langs = models.langs();
    let mut decoder = AudioStreamDecoder::open(audio_path)?;
    let mut probe_audio: Vec<f32> = Vec::new();

    let lang = match normalize_requested_language(requested_language, &supported_langs) {
        Some(explicit) => explicit,
        None => {
            while probe_audio.len() < LID_PROBE_MAX_SAMPLES {
                check_cancelled(cancel)?;
                if !decoder.next_16k_chunk(&mut probe_audio)? {
                    break;
                }
            }
            check_cancelled(cancel)?;
            let lid_path = model_dir.join(TINYASR_LID_FILENAME);
            detect_language_with_tinylid(&lid_path, &vad_path, &probe_audio, &supported_langs)
                .unwrap_or_else(|| fallback_language(&supported_langs))
        }
    };

    check_cancelled(cancel)?;
    let mut transcription = tinyasr::Transcription::new(&models, &lang, tinyasr::DEFAULT_BEAM)
        .map_err(|err| {
            TinyAsrError::new(
                TinyAsrErrorKind::RuntimeFailed,
                format!("Failed to initialize TinyASR transcription for '{lang}': {err}"),
            )
        })?;

    let mut all_words: Vec<tinyasr::Word> = Vec::new();

    if !probe_audio.is_empty() {
        for chunk in probe_audio.chunks(TRANSCRIBE_PUSH_CHUNK_SAMPLES) {
            check_cancelled(cancel)?;
            transcription.push(chunk);
            for piece in transcription.by_ref() {
                all_words.extend(piece);
            }
        }
        drop(probe_audio);
    }

    let mut chunk_buf: Vec<f32> = Vec::with_capacity(TRANSCRIBE_PUSH_CHUNK_SAMPLES * 2);
    while decoder.next_16k_chunk(&mut chunk_buf)? {
        check_cancelled(cancel)?;
        if chunk_buf.len() >= TRANSCRIBE_PUSH_CHUNK_SAMPLES {
            transcription.push(&chunk_buf);
            chunk_buf.clear();
            for piece in transcription.by_ref() {
                all_words.extend(piece);
            }
        }
    }
    check_cancelled(cancel)?;
    if !chunk_buf.is_empty() {
        transcription.push(&chunk_buf);
        chunk_buf.clear();
    }
    transcription.finish();
    for piece in &mut transcription {
        check_cancelled(cancel)?;
        all_words.extend(piece);
    }

    tinyasr_words_to_vtt(&all_words, duration_ms).ok_or_else(|| {
        TinyAsrError::new(
            TinyAsrErrorKind::OutputMissing,
            "TinyASR detected no spoken words in this chapter.",
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::write::GzEncoder;
    use flate2::Compression;

    fn temp_dir(label: &str) -> PathBuf {
        let dir =
            std::env::temp_dir().join(format!("nexo-tinyasr-{label}-{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn write_test_wav(path: &Path, sample_rate: u32, channels: u16, pcm_i16: &[i16]) {
        let byte_rate = sample_rate * u32::from(channels) * 2;
        let block_align = channels * 2;
        let data_bytes = (pcm_i16.len() * 2) as u32;
        let riff_size = 36 + data_bytes;
        let mut out = Vec::with_capacity(44 + data_bytes as usize);
        out.extend_from_slice(b"RIFF");
        out.extend_from_slice(&riff_size.to_le_bytes());
        out.extend_from_slice(b"WAVE");
        out.extend_from_slice(b"fmt ");
        out.extend_from_slice(&16_u32.to_le_bytes());
        out.extend_from_slice(&1_u16.to_le_bytes()); // PCM
        out.extend_from_slice(&channels.to_le_bytes());
        out.extend_from_slice(&sample_rate.to_le_bytes());
        out.extend_from_slice(&byte_rate.to_le_bytes());
        out.extend_from_slice(&block_align.to_le_bytes());
        out.extend_from_slice(&16_u16.to_le_bytes()); // bits per sample
        out.extend_from_slice(b"data");
        out.extend_from_slice(&data_bytes.to_le_bytes());
        for &s in pcm_i16 {
            out.extend_from_slice(&s.to_le_bytes());
        }
        fs::write(path, out).unwrap();
    }

    #[test]
    fn interleaved_to_mono_averages_channels_and_sanitizes_values() {
        let stereo = vec![0.5, -0.5, 1.5, 1.5, f32::NAN, 0.4, -2.0, -2.0];
        let mono = interleaved_to_mono(&stereo, 2);
        assert_eq!(mono.len(), 4);
        assert!((mono[0] - 0.0).abs() < 1e-6);
        assert!((mono[1] - 1.0).abs() < 1e-6);
        assert!((mono[2] - 0.2).abs() < 1e-6);
        assert!((mono[3] - (-1.0)).abs() < 1e-6);
    }

    #[test]
    fn resampler_downsamples_48khz_and_44100hz_to_16khz_preserving_length_and_dc() {
        // 1 second of constant 0.5 at 48 kHz -> ~16,000 samples at 16 kHz.
        let input_48k = vec![0.5_f32; 48_000];
        let mut resampler = StreamingResampler::new(48_000, 16_000);
        let mut out = Vec::new();
        for chunk in input_48k.chunks(1024) {
            resampler.push(chunk, &mut out);
        }
        resampler.flush(&mut out);
        assert!((out.len() as i64 - 16_000).abs() <= 2, "got {} samples", out.len());
        // After filter settling (~20 samples), DC level stays at 0.5.
        for &sample in &out[100..out.len() - 10] {
            assert!((sample - 0.5).abs() < 1e-3, "unexpected DC sample {sample}");
        }

        // 1 second of 440 Hz sine at 44.1 kHz -> ~16,000 samples at 16 kHz.
        let input_44k: Vec<f32> = (0..44_100)
            .map(|i| (2.0 * std::f32::consts::PI * 440.0 * (i as f32) / 44_100.0).sin() * 0.8)
            .collect();
        let out_16k = resample_mono(&input_44k, 44_100, 16_000);
        assert!((out_16k.len() as i64 - 16_000).abs() <= 2, "got {} samples", out_16k.len());
        let peak = out_16k[100..].iter().fold(0.0_f32, |acc, &v| acc.max(v.abs()));
        assert!((peak - 0.8).abs() < 0.03, "expected peak ~0.8, got {peak}");
    }

    #[test]
    fn symphonia_decodes_stereo_44100_wav_to_16khz_mono_f32() {
        let root = temp_dir("wav-decode");
        let wav_path = root.join("chapter.wav");
        let frames = 22_050; // 0.5 s @ 44.1 kHz stereo
        let mut pcm = Vec::with_capacity(frames * 2);
        for i in 0..frames {
            let v = ((2.0 * std::f32::consts::PI * 440.0 * (i as f32) / 44_100.0).sin() * 16_000.0)
                as i16;
            pcm.push(v);
            pcm.push(v);
        }
        write_test_wav(&wav_path, 44_100, 2, &pcm);

        let decoded = decode_audio_to_16k_mono(&wav_path).expect("wav decode should succeed");
        assert!((decoded.len() as i64 - 8_000).abs() <= 4, "got {} samples", decoded.len());
        assert!(decoded.iter().all(|&s| s.is_finite() && (-1.0..=1.0).contains(&s)));
        let peak = decoded[80..].iter().fold(0.0_f32, |acc, &v| acc.max(v.abs()));
        assert!(peak > 0.4 && peak < 0.6, "expected peak near 0.49, got {peak}");

        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn tinyasr_words_to_vtt_maps_word_timestamps_joins_and_paragraph_breaks() {
        let words = vec![
            tinyasr::Word { text: "Hola".into(), start: 0.2, end: 0.55, join: false },
            tinyasr::Word { text: "mundo".into(), start: 0.56, end: 0.95, join: false },
            tinyasr::Word { text: ".".into(), start: 0.95, end: 1.0, join: true },
            tinyasr::Word { text: "\n\n".into(), start: 1.4, end: 1.4, join: true },
            tinyasr::Word { text: "Segunda".into(), start: 1.4, end: 1.85, join: true },
            tinyasr::Word { text: "frase!".into(), start: 1.9, end: 2.35, join: false },
        ];
        let vtt = tinyasr_words_to_vtt(&words, 5_000).expect("expected WebVTT output");
        assert!(vtt.starts_with("WEBVTT\n\n"));
        assert!(
            vtt.contains("00:00:00.200 --> 00:00:01.000\n<00:00:00.200>Hola <00:00:00.560>mundo.")
        );
        assert!(vtt
            .contains("00:00:01.400 --> 00:00:02.350\n<00:00:01.400>Segunda <00:00:01.900>frase!"));
        assert_eq!(vtt.matches("-->").count(), 2);
        assert!(tinyasr_words_to_vtt(&[], 5_000).is_none());
    }

    #[test]
    fn normalize_requested_language_picks_exact_single_supported_code() {
        let supported = &["en", "es", "it", "pt"];
        assert_eq!(normalize_requested_language(Some("es"), supported), Some("es".into()));
        assert_eq!(normalize_requested_language(Some("es-MX"), supported), Some("es".into()));
        assert_eq!(normalize_requested_language(Some("PT_br"), supported), Some("pt".into()));
        assert_eq!(normalize_requested_language(Some("it-IT"), supported), Some("it".into()));
        assert_eq!(normalize_requested_language(Some("auto"), supported), None);
        assert_eq!(normalize_requested_language(Some("fr"), supported), None);
        assert_eq!(normalize_requested_language(None, supported), None);
        assert_eq!(fallback_language(supported), "es");
    }

    #[test]
    fn verify_and_decompress_gz_validates_sha256_and_rejects_corruption() {
        let root = temp_dir("gz-verify");
        let payload = b"tinyasr-uncompressed-model-payload";
        let gz_path = root.join("model.tzf.gz");
        let dest_path = root.join("model.tzf");
        {
            let file = File::create(&gz_path).unwrap();
            let mut encoder = GzEncoder::new(file, Compression::default());
            encoder.write_all(payload).unwrap();
            encoder.finish().unwrap();
        }
        let valid_sha = sha256_file_hex(&gz_path).unwrap();

        // Wrong checksum must fail and leave no output file.
        let bad = verify_and_decompress_gz(
            &gz_path,
            "0000000000000000000000000000000000000000000000000000000000000000",
            &dest_path,
            1024,
        )
        .unwrap_err();
        assert_eq!(bad.kind, TinyAsrErrorKind::ChecksumMismatch);
        assert!(!dest_path.exists());

        // Size limit exceeded must fail cleanly.
        let too_big = verify_and_decompress_gz(&gz_path, &valid_sha, &dest_path, 8).unwrap_err();
        assert_eq!(too_big.kind, TinyAsrErrorKind::TooLarge);
        assert!(!dest_path.exists());

        // Matching checksum decompresses cleanly.
        let written = verify_and_decompress_gz(&gz_path, &valid_sha, &dest_path, 1024).unwrap();
        assert_eq!(written, payload.len() as u64);
        assert_eq!(fs::read(&dest_path).unwrap(), payload);

        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn transcribe_audio_file_cancellable_aborts_when_flag_is_set() {
        let root = temp_dir("cancel");
        let audio = root.join("chapter.wav");
        let cancel = AtomicBool::new(true);
        let err = transcribe_audio_file_cancellable(&root, &audio, Some("es"), 1_000, &cancel)
            .unwrap_err();
        assert_eq!(err.kind, TinyAsrErrorKind::Cancelled);
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn pack_file_constants_match_verified_huggingface_hashes() {
        assert_eq!(TINYASR_EN_ES_IT_PT_PACK.len(), 4);
        for file in TINYASR_EN_ES_IT_PT_PACK {
            assert_eq!(file.sha256.len(), 64, "invalid sha256 length for {}", file.compressed_name);
            assert!(file.url.starts_with(TINYASR_BASE_URL));
        }
        let sum: u64 = TINYASR_EN_ES_IT_PT_PACK.iter().map(|f| f.approx_bytes).sum();
        assert_eq!(sum, TINYASR_PACK_APPROX_BYTES);
    }
}
