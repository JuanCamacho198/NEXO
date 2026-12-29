//! On-demand CBZ (Comic Book ZIP) reader and metadata inspector.
//!
//! Reads pages directly from the `.cbz` archive without extracting the comic
//! to disk:
//! - Anti Zip-Slip entry validation (rejects `..`, absolute paths, NUL bytes,
//!   and Windows drive/ADS colons).
//! - Per-image decompression cap (`MAX_CBZ_PAGE_BYTES = 50 MiB`) checked both
//!   on ZIP header metadata and while streaming bytes (`Read::take`).
//! - Natural sorting (`2.jpg` before `10.jpg`), ignoring `__MACOSX/` and
//!   AppleDouble `._*` resource fork entries.
//! - Safe `ComicInfo.xml` parsing (no external entity expansion; strips DTDs
//!   and comments; `Manga="Yes"` / `"YesAndRightToLeft"` auto-enables RTL).
//! - EPUB vs CBZ ZIP disambiguation (`META-INF/container.xml` / `mimetype` vs
//!   image-bearing archive).
//! - Bounded LRU index cache (`CbzIndexCache`) stored in `AppState`.

use std::cmp::Ordering;
use std::collections::VecDeque;
use std::fs::File;
use std::io::{Cursor, Read, Seek, SeekFrom};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};

use regex::Regex;
use serde::{Deserialize, Serialize};
use sevenz_rust2::{
    Archive as SevenZArchive, BlockDecoder as SevenZBlockDecoder, Password as SevenZPassword,
};
use zip::ZipArchive;

use crate::error::{AppError, AppResult};
use crate::services::book_metadata::{clean_text, decode_html_xml_entities};

/// Stable error code surfaced when a `.cbr` file is a proprietary RAR archive
/// (rather than a ZIP-renamed `.cbr`). The frontend maps this code to a
/// localized suggestion to convert to `.cbz` or `.cb7`.
pub const ERR_CBR_RAR_UNSUPPORTED: &str = "CBR_RAR_UNSUPPORTED";

/// Underlying container format for an indexed comic archive.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ComicContainer {
    Zip,
    SevenZip,
}

/// Disambiguated comic/ebook archive container type.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ComicArchiveKind {
    Epub,
    Cbz,
    Cb7,
    RarUnsupported,
    Unknown,
}

/// Maximum uncompressed size allowed for a single CBZ page image (50 MiB).
pub const MAX_CBZ_PAGE_BYTES: u64 = 50 * 1024 * 1024;

/// Maximum uncompressed size allowed when reading `ComicInfo.xml` (2 MiB).
const MAX_COMIC_INFO_BYTES: u64 = 2 * 1024 * 1024;

/// Maximum number of open CBZ archive indices retained in memory.
pub const CBZ_INDEX_CACHE_CAPACITY: usize = 8;

/// Disambiguated ZIP-backed book container type.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ZipBookKind {
    Epub,
    Cbz,
    Unknown,
}

/// Parsed fields from an embedded `ComicInfo.xml` descriptor.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ComicInfoMetadata {
    pub title: Option<String>,
    pub series: Option<String>,
    pub number: Option<String>,
    pub writer: Option<String>,
    pub penciller: Option<String>,
    pub summary: Option<String>,
    pub manga: bool,
    pub genre: Option<String>,
    pub language: Option<String>,
    pub publisher: Option<String>,
    pub year: Option<String>,
}

/// Internal index entry for one image page inside a CBZ archive.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CbzPageEntry {
    pub index: usize,
    pub entry_name: String,
    pub mime_type: &'static str,
    pub byte_size: u64,
}

/// Wire-safe page descriptor returned by `openCbz`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CbzPageInfo {
    pub index: usize,
    pub mime_type: String,
    pub byte_size: u64,
}

/// Wire-safe archive summary returned by `openCbz`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CbzOpenResult {
    pub book_id: String,
    pub page_count: usize,
    pub pages: Vec<CbzPageInfo>,
    pub comic_info: Option<ComicInfoMetadata>,
    pub is_manga: bool,
}

/// Cached archive index kept in `AppState` so per-page reads avoid re-scanning
/// and re-sorting the archive directory.
#[derive(Debug, Clone)]
pub struct CbzArchiveIndex {
    pub file_path: PathBuf,
    pub container: ComicContainer,
    pub pages: Vec<CbzPageEntry>,
    pub comic_info: Option<ComicInfoMetadata>,
}

impl CbzArchiveIndex {
    pub fn to_open_result(&self, book_id: &str) -> CbzOpenResult {
        let is_manga = self.comic_info.as_ref().is_some_and(|info| info.manga);
        CbzOpenResult {
            book_id: book_id.to_string(),
            page_count: self.pages.len(),
            pages: self
                .pages
                .iter()
                .map(|page| CbzPageInfo {
                    index: page.index,
                    mime_type: page.mime_type.to_string(),
                    byte_size: page.byte_size,
                })
                .collect(),
            comic_info: self.comic_info.clone(),
            is_manga,
        }
    }
}

/// Bounded LRU cache mapping `book_id` to its parsed [`CbzArchiveIndex`].
#[derive(Debug)]
pub struct CbzIndexCache {
    capacity: usize,
    entries: Mutex<VecDeque<(String, Arc<CbzArchiveIndex>)>>,
}

impl CbzIndexCache {
    pub fn new(capacity: usize) -> Self {
        Self { capacity: capacity.max(1), entries: Mutex::new(VecDeque::new()) }
    }

    pub fn get(&self, book_id: &str) -> Option<Arc<CbzArchiveIndex>> {
        let mut guard = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        let pos = guard.iter().position(|(id, _)| id == book_id)?;
        let entry = guard.remove(pos)?;
        let index = entry.1.clone();
        guard.push_back(entry);
        Some(index)
    }

    pub fn insert(&self, book_id: String, index: Arc<CbzArchiveIndex>) {
        let mut guard = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(pos) = guard.iter().position(|(id, _)| id == &book_id) {
            guard.remove(pos);
        }
        guard.push_back((book_id, index));
        while guard.len() > self.capacity {
            guard.pop_front();
        }
    }

    pub fn remove(&self, book_id: &str) {
        let mut guard = self.entries.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(pos) = guard.iter().position(|(id, _)| id == book_id) {
            guard.remove(pos);
        }
    }

    #[cfg(test)]
    pub fn len(&self) -> usize {
        self.entries.lock().unwrap_or_else(|e| e.into_inner()).len()
    }
}

impl Default for CbzIndexCache {
    fn default() -> Self {
        Self::new(CBZ_INDEX_CACHE_CAPACITY)
    }
}

// ─── Path Security & Natural Sorting ─────────────────────────────────────────

/// Validates a ZIP entry path against Zip-Slip traversal and malformed paths.
pub fn is_safe_zip_entry_name(name: &str) -> bool {
    if name.is_empty() || name.contains('\0') {
        return false;
    }
    if name.starts_with('/') || name.starts_with('\\') {
        return false;
    }
    for segment in name.split(['/', '\\']) {
        if segment == ".." {
            return false;
        }
        if segment.contains(':') {
            return false;
        }
    }
    true
}

/// True for macOS metadata artifacts (`__MACOSX/...`, `._*` AppleDouble files).
pub fn is_macos_metadata_entry(name: &str) -> bool {
    let normalized = name.replace('\\', "/");
    let segments: Vec<&str> = normalized.split('/').filter(|s| !s.is_empty()).collect();
    if segments.iter().any(|seg| seg.eq_ignore_ascii_case("__MACOSX")) {
        return true;
    }
    segments.last().is_some_and(|base| base.starts_with("._"))
}

/// Maps supported comic image extensions to their canonical MIME type.
pub fn comic_image_mime_type(entry_name: &str) -> Option<&'static str> {
    let normalized = entry_name.replace('\\', "/");
    if normalized.ends_with('/') {
        return None;
    }
    let file_name = normalized.rsplit('/').next()?;
    let (_, ext) = file_name.rsplit_once('.')?;
    match ext.to_ascii_lowercase().as_str() {
        "jpg" | "jpeg" => Some("image/jpeg"),
        "png" => Some("image/png"),
        "webp" => Some("image/webp"),
        "avif" => Some("image/avif"),
        _ => None,
    }
}

fn natural_sort_tokens(value: &str) -> Vec<(bool, u128, String)> {
    let normalized = value.replace('\\', "/").to_lowercase();
    let chars: Vec<char> = normalized.chars().collect();
    let mut tokens = Vec::new();
    let mut index = 0usize;
    while index < chars.len() {
        if chars[index].is_ascii_digit() {
            let start = index;
            while index < chars.len() && chars[index].is_ascii_digit() {
                index += 1;
            }
            let text: String = chars[start..index].iter().collect();
            let numeric = text.parse::<u128>().unwrap_or(u128::MAX);
            tokens.push((true, numeric, text));
        } else {
            let start = index;
            while index < chars.len() && !chars[index].is_ascii_digit() {
                index += 1;
            }
            let text: String = chars[start..index].iter().collect();
            tokens.push((false, 0, text));
        }
    }
    tokens
}

/// Case-insensitive natural ordering (`2.jpg` before `10.jpg`, `ch1/p2.png`
/// before `ch1/p10.png`), with deterministic raw-path tie breaking.
pub fn natural_cmp(a: &str, b: &str) -> Ordering {
    natural_sort_tokens(a).cmp(&natural_sort_tokens(b)).then_with(|| a.cmp(b))
}

// ─── ZIP Disambiguation (EPUB vs CBZ) ────────────────────────────────────────

fn has_zip_magic(bytes: &[u8]) -> bool {
    bytes.len() >= 4
        && bytes[0] == b'P'
        && bytes[1] == b'K'
        && matches!((bytes[2], bytes[3]), (0x03, 0x04) | (0x05, 0x06) | (0x07, 0x08))
}

fn has_7z_magic(bytes: &[u8]) -> bool {
    bytes.len() >= 6 && bytes[..6] == [0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C]
}

fn has_rar_magic(bytes: &[u8]) -> bool {
    // RAR 1.5–4.x: `Rar!\x1A\x07\x00`; RAR 5.0+: `Rar!\x1A\x07\x01\x00`
    bytes.len() >= 7
        && bytes[..6] == [0x52, 0x61, 0x72, 0x21, 0x1A, 0x07]
        && (bytes[6] == 0x00 || (bytes.len() >= 8 && bytes[6] == 0x01 && bytes[7] == 0x00))
}

fn rar_unsupported_error() -> AppError {
    AppError::InvalidInput(format!(
        "{ERR_CBR_RAR_UNSUPPORTED}: RAR-compressed .cbr archives are not supported. Convert to .cbz or .cb7."
    ))
}

fn read_magic_header<R: Read + Seek>(reader: &mut R) -> [u8; 8] {
    let mut header = [0u8; 8];
    let mut total = 0usize;
    while total < header.len() {
        match reader.read(&mut header[total..]) {
            Ok(0) | Err(_) => break,
            Ok(n) => total += n,
        }
    }
    let _ = reader.seek(SeekFrom::Start(0));
    header
}

fn detect_7z_has_comic_images<R: Read + Seek>(mut reader: R) -> bool {
    let Ok(archive) = SevenZArchive::read(&mut reader, &SevenZPassword::empty()) else {
        return false;
    };
    let mut has_comic_image = false;
    for entry in &archive.files {
        let name = entry.name();
        if !is_safe_zip_entry_name(name) {
            return false;
        }
        if !entry.is_directory()
            && !is_macos_metadata_entry(name)
            && comic_image_mime_type(name).is_some()
        {
            has_comic_image = true;
        }
    }
    has_comic_image
}

/// Disambiguates a comic/ebook container by inspecting magic bytes and internal
/// entries (ZIP-backed EPUB/CBZ/ZIP-renamed CBR, 7z-backed CB7, or unsupported
/// proprietary RAR CBR).
pub fn detect_comic_archive_kind_from_reader<R: Read + Seek>(mut reader: R) -> ComicArchiveKind {
    let header = read_magic_header(&mut reader);
    if has_zip_magic(&header) {
        return match detect_zip_book_kind_from_reader(reader) {
            ZipBookKind::Epub => ComicArchiveKind::Epub,
            ZipBookKind::Cbz => ComicArchiveKind::Cbz,
            ZipBookKind::Unknown => ComicArchiveKind::Unknown,
        };
    }
    if has_7z_magic(&header) {
        return if detect_7z_has_comic_images(reader) {
            ComicArchiveKind::Cb7
        } else {
            ComicArchiveKind::Unknown
        };
    }
    if has_rar_magic(&header) {
        return ComicArchiveKind::RarUnsupported;
    }
    ComicArchiveKind::Unknown
}

pub fn detect_comic_archive_kind_from_bytes(bytes: &[u8]) -> ComicArchiveKind {
    detect_comic_archive_kind_from_reader(Cursor::new(bytes))
}

pub fn detect_comic_archive_kind(path: &Path) -> ComicArchiveKind {
    let Ok(file) = File::open(path) else {
        return ComicArchiveKind::Unknown;
    };
    detect_comic_archive_kind_from_reader(file)
}

/// Disambiguates a ZIP archive between EPUB and CBZ without trusting the file
/// extension alone:
/// - `META-INF/container.xml` or `mimetype` containing `application/epub+zip` → `Epub`
/// - Otherwise ≥1 safe comic image (ignoring `__MACOSX/` and `._*`) → `Cbz`
/// - Anything else → `Unknown`
pub fn detect_zip_book_kind_from_reader<R: Read + Seek>(reader: R) -> ZipBookKind {
    let Ok(mut archive) = ZipArchive::new(reader) else {
        return ZipBookKind::Unknown;
    };

    let mut has_comic_image = false;
    let mut mimetype_idx: Option<usize> = None;

    for i in 0..archive.len() {
        let Ok(entry) = archive.by_index_raw(i) else {
            continue;
        };
        let name = entry.name();
        if !is_safe_zip_entry_name(name) {
            return ZipBookKind::Unknown;
        }
        let normalized = name.replace('\\', "/");
        if normalized.eq_ignore_ascii_case("META-INF/container.xml") {
            return ZipBookKind::Epub;
        }
        if normalized.eq_ignore_ascii_case("mimetype") {
            mimetype_idx = Some(i);
            continue;
        }
        if !entry.is_dir()
            && !is_macos_metadata_entry(&normalized)
            && comic_image_mime_type(&normalized).is_some()
        {
            has_comic_image = true;
        }
    }

    if let Some(idx) = mimetype_idx {
        if let Ok(entry) = archive.by_index(idx) {
            let mut buf = Vec::new();
            if entry.take(256).read_to_end(&mut buf).is_ok() {
                if let Ok(text) = std::str::from_utf8(&buf) {
                    if text.trim().eq_ignore_ascii_case("application/epub+zip") {
                        return ZipBookKind::Epub;
                    }
                }
            }
        }
    }

    if has_comic_image {
        ZipBookKind::Cbz
    } else {
        ZipBookKind::Unknown
    }
}

pub fn detect_zip_book_kind_from_bytes(bytes: &[u8]) -> ZipBookKind {
    if !has_zip_magic(bytes) {
        return ZipBookKind::Unknown;
    }
    detect_zip_book_kind_from_reader(Cursor::new(bytes))
}

pub fn detect_zip_book_kind(path: &Path) -> ZipBookKind {
    let Ok(mut file) = File::open(path) else {
        return ZipBookKind::Unknown;
    };
    let mut header = [0u8; 4];
    if file.read_exact(&mut header).is_err() || !has_zip_magic(&header) {
        return ZipBookKind::Unknown;
    }
    let Ok(file) = File::open(path) else {
        return ZipBookKind::Unknown;
    };
    detect_zip_book_kind_from_reader(file)
}

// ─── Safe ComicInfo.xml Parsing ──────────────────────────────────────────────

fn decode_xml_bytes(bytes: &[u8]) -> String {
    if bytes.len() >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE {
        let utf16: Vec<u16> =
            bytes[2..].chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
        return String::from_utf16_lossy(&utf16);
    }
    if bytes.len() >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF {
        let utf16: Vec<u16> =
            bytes[2..].chunks_exact(2).map(|c| u16::from_be_bytes([c[0], c[1]])).collect();
        return String::from_utf16_lossy(&utf16);
    }
    let slice = bytes.strip_prefix(&[0xEF, 0xBB, 0xBF]).unwrap_or(bytes);
    match std::str::from_utf8(slice) {
        Ok(utf8) => utf8.to_string(),
        Err(_) => slice.iter().map(|&b| b as char).collect(),
    }
}

fn extract_comic_info_tag(xml: &str, tag: &str) -> Option<String> {
    let pattern =
        format!(r"(?is)<(?:[a-zA-Z0-9_-]+:)?{tag}\b[^>]*>(.*?)</(?:[a-zA-Z0-9_-]+:)?{tag}>");
    let re = Regex::new(&pattern).ok()?;
    let caps = re.captures(xml)?;
    let raw = caps.get(1)?.as_str();
    let decoded = decode_html_xml_entities(raw);
    clean_text(&decoded)
}

/// Parses `ComicInfo.xml` safely without resolving DTDs or external entities.
pub fn parse_comic_info_xml(raw_xml: &str) -> ComicInfoMetadata {
    static COMMENT_RE: OnceLock<Regex> = OnceLock::new();
    static DOCTYPE_RE: OnceLock<Regex> = OnceLock::new();

    let comment_re =
        COMMENT_RE.get_or_init(|| Regex::new(r"(?is)<!--.*?-->").expect("valid comment regex"));
    let doctype_re = DOCTYPE_RE
        .get_or_init(|| Regex::new(r"(?is)<!DOCTYPE\b[^>]*?(?:\[.*?\])?\s*>").expect("valid dtd"));

    let stripped = doctype_re.replace_all(raw_xml, "");
    let cleaned = comment_re.replace_all(&stripped, "");

    let manga = extract_comic_info_tag(&cleaned, "Manga").is_some_and(|value| {
        matches!(value.trim().to_ascii_lowercase().as_str(), "yes" | "yesandrighttoleft")
    });

    ComicInfoMetadata {
        title: extract_comic_info_tag(&cleaned, "Title"),
        series: extract_comic_info_tag(&cleaned, "Series"),
        number: extract_comic_info_tag(&cleaned, "Number"),
        writer: extract_comic_info_tag(&cleaned, "Writer"),
        penciller: extract_comic_info_tag(&cleaned, "Penciller"),
        summary: extract_comic_info_tag(&cleaned, "Summary"),
        manga,
        genre: extract_comic_info_tag(&cleaned, "Genre"),
        language: extract_comic_info_tag(&cleaned, "LanguageISO"),
        publisher: extract_comic_info_tag(&cleaned, "Publisher"),
        year: extract_comic_info_tag(&cleaned, "Year"),
    }
}

fn is_comic_info_entry(name: &str) -> bool {
    let normalized = name.replace('\\', "/");
    if normalized.ends_with('/') || is_macos_metadata_entry(&normalized) {
        return false;
    }
    normalized
        .rsplit('/')
        .next()
        .is_some_and(|file_name| file_name.eq_ignore_ascii_case("ComicInfo.xml"))
}

fn read_bounded_entry<R: Read>(entry: R, max_bytes: u64, label: &str) -> AppResult<Vec<u8>> {
    let mut bytes = Vec::new();
    entry
        .take(max_bytes + 1)
        .read_to_end(&mut bytes)
        .map_err(|err| AppError::InvalidInput(format!("Failed to read {label}: {err}")))?;
    if bytes.len() as u64 > max_bytes {
        return Err(AppError::InvalidInput(format!(
            "CBZ entry {label} exceeds the {} MiB safety limit",
            max_bytes / (1024 * 1024)
        )));
    }
    Ok(bytes)
}

/// Reads a single entry from a parsed 7-Zip archive while enforcing `max_bytes`.
///
/// Targets only the compression block containing `target_name` and drains any
/// preceding entries in that block into `std::io::sink()` so solid archives
/// (`Solid = +`, 7-Zip's default) keep the shared sequential block decoder and
/// CRC verification in sync without buffering skipped entries in memory.
fn read_cb7_entry_bounded<R: Read + Seek>(
    archive: &SevenZArchive,
    source: &mut R,
    target_name: &str,
    max_bytes: u64,
    label: &str,
) -> AppResult<Vec<u8>> {
    let (file_index, file) = archive
        .files
        .iter()
        .enumerate()
        .find(|(_, entry)| entry.name() == target_name)
        .ok_or_else(|| AppError::NotFound(format!("CB7 entry not found ({target_name})")))?;

    if file.size > max_bytes {
        return Err(AppError::InvalidInput(format!(
            "CB7 entry {label} exceeds the {} MiB safety limit",
            max_bytes / (1024 * 1024)
        )));
    }

    if !file.has_stream || file.size == 0 {
        return Ok(Vec::new());
    }

    let Some(block_index) = archive.stream_map.file_block_index.get(file_index).copied().flatten()
    else {
        return Ok(Vec::new());
    };

    let password = SevenZPassword::empty();
    let thread_count =
        std::thread::available_parallelism().map(|n| n.get().clamp(1, 256) as u32).unwrap_or(1);
    let target_ptr = file as *const _;
    let mut extracted: Option<Vec<u8>> = None;

    SevenZBlockDecoder::new(thread_count, block_index, archive, &password, source)
        .for_each_entries(&mut |entry, reader| {
            if std::ptr::eq(entry, target_ptr) {
                if entry.size() > max_bytes {
                    return Err(sevenz_rust2::Error::Other(
                        format!("{label} exceeds {} MiB limit", max_bytes / (1024 * 1024)).into(),
                    ));
                }
                let mut buf = Vec::new();
                reader.take(max_bytes + 1).read_to_end(&mut buf)?;
                if buf.len() as u64 > max_bytes {
                    return Err(sevenz_rust2::Error::Other(
                        format!("{label} exceeds {} MiB limit", max_bytes / (1024 * 1024)).into(),
                    ));
                }
                extracted = Some(buf);
                return Ok(false);
            }
            // Solid 7z blocks share one sequential decoder across all entries in the
            // block; draining skipped entries advances the stream and verifies CRCs.
            std::io::copy(reader, &mut std::io::sink())?;
            Ok(true)
        })
        .map_err(|err| {
            AppError::InvalidInput(format!("Failed to read CB7 entry ({label}): {err}"))
        })?;

    extracted.ok_or_else(|| AppError::NotFound(format!("CB7 entry not found ({target_name})")))
}

// ─── Archive Inspection & On-Demand Page Reading ─────────────────────────────

/// Inspects a `.cb7` (7-Zip) reader, validates every entry path against
/// Zip-Slip, enforces the 50 MiB per-image limit, naturally sorts image
/// entries, and parses `ComicInfo.xml` when present.
pub fn inspect_cb7_reader<R: Read + Seek>(
    mut reader: R,
    file_path: PathBuf,
) -> AppResult<CbzArchiveIndex> {
    let archive = SevenZArchive::read(&mut reader, &SevenZPassword::empty())
        .map_err(|err| AppError::InvalidInput(format!("Invalid CB7 archive: {err}")))?;

    let mut raw_pages: Vec<(String, &'static str, u64)> = Vec::new();
    let mut comic_info_candidates: Vec<(usize, String, u64)> = Vec::new();

    for entry in &archive.files {
        let name = entry.name().to_string();
        if !is_safe_zip_entry_name(&name) {
            return Err(AppError::InvalidInput(format!(
                "Unsafe path in CB7 archive (Zip-Slip rejected): {name}"
            )));
        }
        if entry.is_directory() || is_macos_metadata_entry(&name) {
            continue;
        }
        if is_comic_info_entry(&name) {
            let depth = name.replace('\\', "/").matches('/').count();
            comic_info_candidates.push((depth, name, entry.size()));
            continue;
        }
        if let Some(mime_type) = comic_image_mime_type(&name) {
            let size = entry.size();
            if size > MAX_CBZ_PAGE_BYTES {
                return Err(AppError::InvalidInput(format!(
                    "CB7 page {name} exceeds the 50 MiB limit ({size} bytes)"
                )));
            }
            raw_pages.push((name, mime_type, size));
        }
    }

    if raw_pages.is_empty() {
        return Err(AppError::InvalidInput("CB7 archive contains no supported images".to_string()));
    }

    raw_pages.sort_by(|a, b| natural_cmp(&a.0, &b.0));

    let pages: Vec<CbzPageEntry> = raw_pages
        .into_iter()
        .enumerate()
        .map(|(index, (entry_name, mime_type, byte_size))| CbzPageEntry {
            index,
            entry_name,
            mime_type,
            byte_size,
        })
        .collect();

    comic_info_candidates.sort_by(|a, b| a.0.cmp(&b.0).then_with(|| natural_cmp(&a.1, &b.1)));
    let comic_info = comic_info_candidates.first().and_then(|(_, entry_name, size)| {
        if *size > MAX_COMIC_INFO_BYTES {
            return None;
        }
        let bytes = read_cb7_entry_bounded(
            &archive,
            &mut reader,
            entry_name,
            MAX_COMIC_INFO_BYTES,
            "ComicInfo.xml",
        )
        .ok()?;
        let xml = decode_xml_bytes(&bytes);
        Some(parse_comic_info_xml(&xml))
    });

    Ok(CbzArchiveIndex { file_path, container: ComicContainer::SevenZip, pages, comic_info })
}

/// Inspects a CBZ / CB7 / ZIP-renamed CBR reader, validates every entry path
/// against Zip-Slip, enforces the 50 MiB per-image limit, naturally sorts
/// image entries, and parses `ComicInfo.xml` when present.
pub fn inspect_cbz_reader<R: Read + Seek>(
    mut reader: R,
    file_path: PathBuf,
) -> AppResult<CbzArchiveIndex> {
    let header = read_magic_header(&mut reader);
    if has_7z_magic(&header) {
        return inspect_cb7_reader(reader, file_path);
    }
    if has_rar_magic(&header) {
        return Err(rar_unsupported_error());
    }

    let mut archive = ZipArchive::new(reader)
        .map_err(|err| AppError::InvalidInput(format!("Invalid CBZ archive: {err}")))?;

    let mut raw_pages: Vec<(String, &'static str, u64)> = Vec::new();
    let mut comic_info_candidates: Vec<(usize, String)> = Vec::new();

    for i in 0..archive.len() {
        let entry = archive
            .by_index_raw(i)
            .map_err(|err| AppError::InvalidInput(format!("Unreadable CBZ entry: {err}")))?;
        let name = entry.name().to_string();
        if !is_safe_zip_entry_name(&name) {
            return Err(AppError::InvalidInput(format!(
                "Unsafe path in CBZ archive (Zip-Slip rejected): {name}"
            )));
        }
        if entry.is_dir() || is_macos_metadata_entry(&name) {
            continue;
        }
        if is_comic_info_entry(&name) {
            let depth = name.replace('\\', "/").matches('/').count();
            comic_info_candidates.push((depth, name));
            continue;
        }
        if let Some(mime_type) = comic_image_mime_type(&name) {
            let size = entry.size();
            if size > MAX_CBZ_PAGE_BYTES {
                return Err(AppError::InvalidInput(format!(
                    "CBZ page {name} exceeds the 50 MiB limit ({size} bytes)"
                )));
            }
            raw_pages.push((name, mime_type, size));
        }
    }

    if raw_pages.is_empty() {
        return Err(AppError::InvalidInput("CBZ archive contains no supported images".to_string()));
    }

    raw_pages.sort_by(|a, b| natural_cmp(&a.0, &b.0));

    let pages: Vec<CbzPageEntry> = raw_pages
        .into_iter()
        .enumerate()
        .map(|(index, (entry_name, mime_type, byte_size))| CbzPageEntry {
            index,
            entry_name,
            mime_type,
            byte_size,
        })
        .collect();

    // Prefer root `ComicInfo.xml` (depth 0), else shallowest safe candidate.
    comic_info_candidates.sort_by(|a, b| a.0.cmp(&b.0).then_with(|| natural_cmp(&a.1, &b.1)));
    let comic_info = comic_info_candidates.first().and_then(|(_, entry_name)| {
        let entry = archive.by_name(entry_name).ok()?;
        if entry.size() > MAX_COMIC_INFO_BYTES {
            return None;
        }
        let bytes = read_bounded_entry(entry, MAX_COMIC_INFO_BYTES, "ComicInfo.xml").ok()?;
        let xml = decode_xml_bytes(&bytes);
        Some(parse_comic_info_xml(&xml))
    });

    Ok(CbzArchiveIndex { file_path, container: ComicContainer::Zip, pages, comic_info })
}

pub fn inspect_cbz_path(path: &Path) -> AppResult<CbzArchiveIndex> {
    if !path.is_file() {
        return Err(AppError::NotFound(format!("CBZ file not found: {}", path.display())));
    }
    let file = File::open(path)
        .map_err(|err| AppError::InvalidInput(format!("Failed to open CBZ archive: {err}")))?;
    inspect_cbz_reader(file, path.to_path_buf())
}

/// Reads a single page on demand from an already-indexed CBZ or CB7 archive.
pub fn read_cbz_page_from_index(
    index: &CbzArchiveIndex,
    page_index: usize,
) -> AppResult<(Vec<u8>, &'static str)> {
    let page = index.pages.get(page_index).ok_or_else(|| {
        AppError::NotFound(format!(
            "CBZ page index {page_index} out of range (total {})",
            index.pages.len()
        ))
    })?;
    if !is_safe_zip_entry_name(&page.entry_name) {
        return Err(AppError::InvalidInput(format!(
            "Unsafe path in CBZ archive: {}",
            page.entry_name
        )));
    }
    if page.byte_size > MAX_CBZ_PAGE_BYTES {
        return Err(AppError::InvalidInput(format!(
            "CBZ page {} exceeds the 50 MiB limit",
            page.entry_name
        )));
    }
    let mut file = File::open(&index.file_path)
        .map_err(|err| AppError::NotFound(format!("Failed to open comic archive: {err}")))?;
    match index.container {
        ComicContainer::Zip => {
            let mut archive = ZipArchive::new(file)
                .map_err(|err| AppError::InvalidInput(format!("Invalid CBZ archive: {err}")))?;
            let entry = archive.by_name(&page.entry_name).map_err(|err| {
                AppError::NotFound(format!("CBZ page entry not found ({}): {err}", page.entry_name))
            })?;
            if entry.size() > MAX_CBZ_PAGE_BYTES {
                return Err(AppError::InvalidInput(format!(
                    "CBZ page {} exceeds the 50 MiB limit",
                    page.entry_name
                )));
            }
            let bytes = read_bounded_entry(entry, MAX_CBZ_PAGE_BYTES, &page.entry_name)?;
            Ok((bytes, page.mime_type))
        }
        ComicContainer::SevenZip => {
            let archive = SevenZArchive::read(&mut file, &SevenZPassword::empty())
                .map_err(|err| AppError::InvalidInput(format!("Invalid CB7 archive: {err}")))?;
            let bytes = read_cb7_entry_bounded(
                &archive,
                &mut file,
                &page.entry_name,
                MAX_CBZ_PAGE_BYTES,
                &page.entry_name,
            )?;
            Ok((bytes, page.mime_type))
        }
    }
}

/// Extracts page 0 (first naturally sorted image) as the book's cover.
pub fn extract_cbz_cover_bytes(path: &Path) -> Option<(Vec<u8>, &'static str)> {
    let index = inspect_cbz_path(path).ok()?;
    let (bytes, mime_type) = read_cbz_page_from_index(&index, 0).ok()?;
    if bytes.is_empty() {
        None
    } else {
        Some((bytes, mime_type))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use zip::write::SimpleFileOptions;
    use zip::{CompressionMethod, ZipWriter};

    fn build_zip(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut zip = ZipWriter::new(&mut cursor);
            let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
            for (name, data) in entries {
                zip.start_file(*name, opts).unwrap();
                zip.write_all(data).unwrap();
            }
            zip.finish().unwrap();
        }
        cursor.into_inner()
    }

    #[test]
    fn natural_sorting_orders_pages_and_filters_macos_artifacts() {
        let bytes = build_zip(&[
            ("__MACOSX/._001.jpg", b"junk"),
            ("._cover.jpg", b"junk"),
            ("chapter1/10.jpg", b"p10"),
            ("chapter1/2.jpg", b"p2"),
            ("chapter1/1.png", b"p1"),
            ("chapter1/readme.txt", b"ignored"),
            ("chapter1/3.webp", b"p3"),
            ("chapter1/11.avif", b"p11"),
        ]);

        let index = inspect_cbz_reader(Cursor::new(bytes), PathBuf::from("comic.cbz")).unwrap();
        let names: Vec<&str> = index.pages.iter().map(|p| p.entry_name.as_str()).collect();
        assert_eq!(
            names,
            vec![
                "chapter1/1.png",
                "chapter1/2.jpg",
                "chapter1/3.webp",
                "chapter1/10.jpg",
                "chapter1/11.avif",
            ]
        );
        assert_eq!(index.pages[0].mime_type, "image/png");
        assert_eq!(index.pages[1].mime_type, "image/jpeg");
        assert_eq!(index.pages[2].mime_type, "image/webp");
        assert_eq!(index.pages[4].mime_type, "image/avif");
    }

    #[test]
    fn parses_comic_info_xml_with_manga_rtl_auto_detection() {
        let comic_info_xml = br#"<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE ComicInfo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
<ComicInfo>
  <Title>Volume 1: Awakening &amp; Dawn</Title>
  <Series>Blade of Wind</Series>
  <Number>1</Number>
  <Writer>Aoi Tanaka</Writer>
  <Penciller>Kenji Sato</Penciller>
  <Summary>A young traveler &lt;begins&gt; the journey.</Summary>
  <Manga>Yes</Manga>
  <Genre>Action, Fantasy</Genre>
  <LanguageISO>ja</LanguageISO>
  <Publisher>Shonen Press</Publisher>
  <Year>2024</Year>
</ComicInfo>"#;

        let bytes = build_zip(&[
            ("ComicInfo.xml", comic_info_xml),
            ("001.jpg", b"cover-bytes"),
            ("002.jpg", b"page2-bytes"),
        ]);

        let index = inspect_cbz_reader(Cursor::new(bytes), PathBuf::from("manga.cbz")).unwrap();
        let info = index.comic_info.as_ref().expect("ComicInfo must be parsed");
        assert_eq!(info.title.as_deref(), Some("Volume 1: Awakening & Dawn"));
        assert_eq!(info.series.as_deref(), Some("Blade of Wind"));
        assert_eq!(info.number.as_deref(), Some("1"));
        assert_eq!(info.writer.as_deref(), Some("Aoi Tanaka"));
        assert_eq!(info.penciller.as_deref(), Some("Kenji Sato"));
        assert_eq!(info.summary.as_deref(), Some("A young traveler <begins> the journey."));
        assert!(info.manga);
        assert_eq!(info.genre.as_deref(), Some("Action, Fantasy"));
        assert_eq!(info.language.as_deref(), Some("ja"));
        assert_eq!(info.publisher.as_deref(), Some("Shonen Press"));
        assert_eq!(info.year.as_deref(), Some("2024"));

        let open_result = index.to_open_result("book-1");
        assert!(open_result.is_manga);
        assert_eq!(open_result.page_count, 2);
    }

    #[test]
    fn comic_info_manga_yes_and_right_to_left_and_no_variants() {
        let rtl = parse_comic_info_xml("<ComicInfo><Manga>YesAndRightToLeft</Manga></ComicInfo>");
        assert!(rtl.manga);

        let ltr = parse_comic_info_xml("<ComicInfo><Manga>No</Manga></ComicInfo>");
        assert!(!ltr.manga);

        let missing = parse_comic_info_xml("<ComicInfo><Title>Western</Title></ComicInfo>");
        assert!(!missing.manga);
    }

    #[test]
    fn rejects_zip_slip_traversal_and_absolute_entries() {
        assert!(!is_safe_zip_entry_name("../evil.jpg"));
        assert!(!is_safe_zip_entry_name("pages/../../evil.jpg"));
        assert!(!is_safe_zip_entry_name("/etc/passwd"));
        assert!(!is_safe_zip_entry_name("C:\\Windows\\system.ini"));
        assert!(!is_safe_zip_entry_name("page\0.jpg"));
        assert!(is_safe_zip_entry_name("vol1/001.jpg"));

        let traversal_zip = build_zip(&[("001.jpg", b"ok"), ("../escape.jpg", b"evil")]);
        let err = inspect_cbz_reader(Cursor::new(traversal_zip), PathBuf::from("bad.cbz"))
            .expect_err("Zip-Slip must be rejected");
        assert!(err.to_string().contains("Zip-Slip"), "{err}");
    }

    #[test]
    fn disambiguates_zip_epub_vs_cbz() {
        let epub_bytes = build_zip(&[
            ("mimetype", b"application/epub+zip"),
            ("META-INF/container.xml", b"<container/>"),
            ("OEBPS/cover.jpg", b"img"),
        ]);
        assert_eq!(detect_zip_book_kind_from_bytes(&epub_bytes), ZipBookKind::Epub);

        let epub_mimetype_only =
            build_zip(&[("mimetype", b"application/epub+zip"), ("images/01.jpg", b"img")]);
        assert_eq!(detect_zip_book_kind_from_bytes(&epub_mimetype_only), ZipBookKind::Epub);

        let cbz_bytes = build_zip(&[("001.jpg", b"img1"), ("002.png", b"img2")]);
        assert_eq!(detect_zip_book_kind_from_bytes(&cbz_bytes), ZipBookKind::Cbz);

        let empty_zip = build_zip(&[("notes.txt", b"hello")]);
        assert_eq!(detect_zip_book_kind_from_bytes(&empty_zip), ZipBookKind::Unknown);

        assert_eq!(detect_zip_book_kind_from_bytes(b"%PDF-1.7"), ZipBookKind::Unknown);
    }

    #[test]
    fn extracts_page_zero_cover_and_reads_pages_on_demand() {
        let dir = tempfile::tempdir().unwrap();
        let cbz_path = dir.path().join("issue.cbz");
        let bytes = build_zip(&[("10.jpg", b"page-ten"), ("2.png", b"page-two-cover")]);
        std::fs::write(&cbz_path, bytes).unwrap();

        let (cover_bytes, cover_mime) =
            extract_cbz_cover_bytes(&cbz_path).expect("page 0 cover must be extracted");
        assert_eq!(cover_bytes, b"page-two-cover");
        assert_eq!(cover_mime, "image/png");

        let index = inspect_cbz_path(&cbz_path).unwrap();
        let (p1_bytes, p1_mime) = read_cbz_page_from_index(&index, 1).unwrap();
        assert_eq!(p1_bytes, b"page-ten");
        assert_eq!(p1_mime, "image/jpeg");

        assert!(read_cbz_page_from_index(&index, 2).is_err());
    }

    #[test]
    fn lru_cache_evicts_oldest_entry_when_capacity_exceeded() {
        let cache = CbzIndexCache::new(2);
        let mk = |name: &str| {
            Arc::new(CbzArchiveIndex {
                file_path: PathBuf::from(name),
                container: ComicContainer::Zip,
                pages: Vec::new(),
                comic_info: None,
            })
        };

        cache.insert("a".to_string(), mk("a.cbz"));
        cache.insert("b".to_string(), mk("b.cbz"));
        // Touch "a" so "b" becomes least recently used.
        assert!(cache.get("a").is_some());
        cache.insert("c".to_string(), mk("c.cbz"));

        assert_eq!(cache.len(), 2);
        assert!(cache.get("a").is_some());
        assert!(cache.get("b").is_none());
        assert!(cache.get("c").is_some());

        cache.remove("a");
        assert!(cache.get("a").is_none());
        assert_eq!(cache.len(), 1);
    }

    fn build_7z(entries: &[(&str, &[u8])]) -> Vec<u8> {
        use sevenz_rust2::{ArchiveEntry, ArchiveWriter};
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut writer = ArchiveWriter::new(&mut cursor).unwrap();
            for (name, data) in entries {
                let entry = ArchiveEntry::new_file(name);
                writer.push_archive_entry(entry, Some(Cursor::new(*data))).unwrap();
            }
            writer.finish().unwrap();
        }
        cursor.into_inner()
    }

    fn build_solid_7z(entries: &[(&str, &[u8])]) -> Vec<u8> {
        use sevenz_rust2::{ArchiveEntry, ArchiveWriter, SourceReader};
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut writer = ArchiveWriter::new(&mut cursor).unwrap();
            let archive_entries: Vec<ArchiveEntry> =
                entries.iter().map(|(name, _)| ArchiveEntry::new_file(name)).collect();
            let readers: Vec<SourceReader<Cursor<&[u8]>>> =
                entries.iter().map(|(_, data)| SourceReader::new(Cursor::new(*data))).collect();
            writer.push_archive_entries(archive_entries, readers).unwrap();
            writer.finish().unwrap();
        }
        cursor.into_inner()
    }

    #[test]
    fn cb7_solid_archive_reads_all_pages_comic_info_and_cover() {
        let comic_info = br#"<ComicInfo>
          <Title>Solid Volume</Title>
          <Series>Chronicle</Series>
          <Number>3</Number>
          <Manga>Yes</Manga>
        </ComicInfo>"#;
        let bytes = build_solid_7z(&[
            ("010_page.jpg", b"solid-page-ten-payload"),
            ("001_page.png", b"solid-page-one-payload"),
            ("002_page.png", b"solid-page-two-payload"),
            ("003_page.webp", b"solid-page-three-payload"),
            ("ComicInfo.xml", comic_info),
        ]);

        // Verify the fixture truly uses a single solid compression block.
        let parsed =
            SevenZArchive::read(&mut Cursor::new(&bytes), &SevenZPassword::empty()).unwrap();
        assert!(parsed.is_solid, "test fixture must be a solid 7z archive");
        assert_eq!(parsed.blocks.len(), 1);

        let dir = tempfile::tempdir().unwrap();
        let cb7_path = dir.path().join("solid_comic.cb7");
        std::fs::write(&cb7_path, &bytes).unwrap();

        let index = inspect_cbz_path(&cb7_path).unwrap();
        assert_eq!(index.container, ComicContainer::SevenZip);
        assert_eq!(index.pages.len(), 4);

        let info = index.comic_info.as_ref().expect("ComicInfo in solid CB7 must be parsed");
        assert_eq!(info.title.as_deref(), Some("Solid Volume"));
        assert_eq!(info.series.as_deref(), Some("Chronicle"));
        assert!(info.manga);

        let expected: &[(&str, &[u8], &str)] = &[
            ("001_page.png", b"solid-page-one-payload", "image/png"),
            ("002_page.png", b"solid-page-two-payload", "image/png"),
            ("003_page.webp", b"solid-page-three-payload", "image/webp"),
            ("010_page.jpg", b"solid-page-ten-payload", "image/jpeg"),
        ];
        for (page_idx, (expected_name, expected_bytes, expected_mime)) in
            expected.iter().enumerate()
        {
            assert_eq!(index.pages[page_idx].entry_name, *expected_name);
            let (data, mime) = read_cbz_page_from_index(&index, page_idx)
                .unwrap_or_else(|err| panic!("failed reading solid CB7 page {page_idx}: {err}"));
            assert_eq!(data.as_slice(), *expected_bytes);
            assert_eq!(mime, *expected_mime);
        }

        // Cover extraction reads natural page 0 even when it is not the first entry in the solid block.
        let (cover, cover_mime) = extract_cbz_cover_bytes(&cb7_path).expect("solid CB7 cover");
        assert_eq!(cover, b"solid-page-one-payload");
        assert_eq!(cover_mime, "image/png");
    }

    #[test]
    fn cb7_archive_reads_pages_comic_info_and_cover() {
        let comic_info = br#"<ComicInfo>
          <Title>Vol 2</Title>
          <Series>Starlight</Series>
          <Number>2</Number>
          <Manga>Yes</Manga>
        </ComicInfo>"#;
        let bytes = build_7z(&[
            ("ComicInfo.xml", comic_info),
            ("ch1/10.jpg", b"cb7-page-ten"),
            ("ch1/2.png", b"cb7-page-two"),
            ("__MACOSX/._2.png", b"junk"),
        ]);

        assert_eq!(detect_comic_archive_kind_from_bytes(&bytes), ComicArchiveKind::Cb7);

        let dir = tempfile::tempdir().unwrap();
        let cb7_path = dir.path().join("starlight_v2.cb7");
        std::fs::write(&cb7_path, &bytes).unwrap();

        let index = inspect_cbz_path(&cb7_path).unwrap();
        assert_eq!(index.container, ComicContainer::SevenZip);
        assert_eq!(index.pages.len(), 2);
        assert_eq!(index.pages[0].entry_name, "ch1/2.png");
        assert_eq!(index.pages[1].entry_name, "ch1/10.jpg");
        let info = index.comic_info.as_ref().expect("ComicInfo in CB7 must be parsed");
        assert_eq!(info.series.as_deref(), Some("Starlight"));
        assert_eq!(info.number.as_deref(), Some("2"));
        assert!(info.manga);

        let (cover, mime) = extract_cbz_cover_bytes(&cb7_path).expect("CB7 cover");
        assert_eq!(cover, b"cb7-page-two");
        assert_eq!(mime, "image/png");

        let (p1, p1_mime) = read_cbz_page_from_index(&index, 1).unwrap();
        assert_eq!(p1, b"cb7-page-ten");
        assert_eq!(p1_mime, "image/jpeg");
    }

    #[test]
    fn cb7_rejects_zip_slip_paths() {
        let bytes = build_7z(&[("001.jpg", b"ok"), ("../escape.jpg", b"evil")]);
        assert_eq!(detect_comic_archive_kind_from_bytes(&bytes), ComicArchiveKind::Unknown);
        let err = inspect_cbz_reader(Cursor::new(bytes), PathBuf::from("bad.cb7"))
            .expect_err("Zip-Slip in CB7 must be rejected");
        assert!(err.to_string().contains("Zip-Slip"), "{err}");
    }

    #[test]
    fn cbr_zip_renamed_is_accepted_and_proprietary_rar_returns_clear_error() {
        // Common real-world case: a ZIP archive renamed with `.cbr` extension.
        let zip_renamed_cbr = build_zip(&[("001.jpg", b"page-one"), ("002.jpg", b"page-two")]);
        assert_eq!(detect_comic_archive_kind_from_bytes(&zip_renamed_cbr), ComicArchiveKind::Cbz);
        let index =
            inspect_cbz_reader(Cursor::new(zip_renamed_cbr), PathBuf::from("renamed.cbr")).unwrap();
        assert_eq!(index.container, ComicContainer::Zip);
        assert_eq!(index.pages.len(), 2);

        // RAR4 header
        let rar4 = b"Rar!\x1a\x07\x00some-rar4-body";
        assert_eq!(detect_comic_archive_kind_from_bytes(rar4), ComicArchiveKind::RarUnsupported);
        let err4 = inspect_cbz_reader(Cursor::new(rar4.as_slice()), PathBuf::from("comic.cbr"))
            .expect_err("RAR4 must return clear unsupported error");
        assert!(err4.to_string().contains(ERR_CBR_RAR_UNSUPPORTED), "{err4}");

        // RAR5 header
        let rar5 = b"Rar!\x1a\x07\x01\x00some-rar5-body";
        assert_eq!(detect_comic_archive_kind_from_bytes(rar5), ComicArchiveKind::RarUnsupported);
        let err5 = inspect_cbz_reader(Cursor::new(rar5.as_slice()), PathBuf::from("comic5.cbr"))
            .expect_err("RAR5 must return clear unsupported error");
        assert!(err5.to_string().contains(ERR_CBR_RAR_UNSUPPORTED), "{err5}");
    }
}
