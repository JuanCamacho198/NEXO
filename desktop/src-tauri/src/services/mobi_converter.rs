//! Pure-Rust MOBI / AZW3 / KF8 / PalmDOC (`.mobi`, `.azw3`, `.prc`) → canonical EPUB 3 converter.
//!
//! Supports DRM-free books only:
//! - PalmDB (`.pdb`/`.prc`/`.mobi`/`.azw3`) container parsing.
//! - Strict DRM detection: `encryption_type != 0` in either the primary header
//!   or the KF8 boundary header immediately returns [`AppError::DrmProtected`].
//! - Text decompression:
//!   - `1` (Uncompressed)
//!   - `2` (PalmDOC LZ77)
//!   - `17480` (`"DH"`, HuffCDIC recursive Huffman dictionary decompression)
//! - Trailing data entry stripping (`extra_data_flags` bits 1..15 + multibyte bit 0).
//! - MOBI header + EXTH metadata (`100` author, `101` publisher, `103` description,
//!   `104` ISBN, `121` KF8 boundary, `201` CoverOffset, `202` ThumbnailOffset,
//!   `503` UpdatedTitle, `524` Language).
//! - Combo MOBI6 + KF8 (via EXTH `121`) and standalone KF8 (`.azw3`) with FDST flow slicing.
//! - Embedded image extraction + `<img recindex="...">` and `kindle:embed:...` rewriting.
//! - Chapter splitting on `<mbp:pagebreak/>` (with H1 / plain-text fallbacks) and
//!   strict XHTML sanitization via `ammonia`.

use std::collections::HashMap;
use std::sync::OnceLock;

use encoding_rs::Encoding;
use regex::Regex;

use crate::error::{AppError, AppResult};
use crate::services::book_metadata::{
    clean_html_description, decode_html_xml_entities, normalize_author_name, normalize_series_index,
};
use crate::services::epub_packager::{
    clean_html_with_ammonia, convert_txt_body_to_chapters, detect_image_media_type, escape_xml,
    find_top_level_h1_offsets, find_top_level_heading_offsets, normalize_html_fragment_to_xhtml,
    strip_tags_to_plain_text, Chapter, ConvertedDocument, CoverAsset, EmbeddedAsset,
    PackagedMetadata, TocEntry, MAX_EMBEDDED_IMAGE_BYTES,
};
use crate::services::isbn::{extract_isbn_from_text, normalize_isbn_candidate};

const MAX_MOBI_UNCOMPRESSED_BYTES: usize = 100 * 1024 * 1024;
const MAX_HUFF_RECURSION_DEPTH: usize = 64;

const COMPRESSION_NONE: u16 = 1;
const COMPRESSION_PALMDOC: u16 = 2;
const COMPRESSION_HUFFCDIC: u16 = 17480;

const NO_INDEX: u32 = 0xFFFF_FFFF;

// ─── PalmDB Container ────────────────────────────────────────────────────────

struct PalmDb<'a> {
    name: String,
    records: Vec<&'a [u8]>,
}

fn read_be_u16(bytes: &[u8], offset: usize) -> Option<u16> {
    let slice = bytes.get(offset..offset + 2)?;
    Some(u16::from_be_bytes([slice[0], slice[1]]))
}

fn read_be_u32(bytes: &[u8], offset: usize) -> Option<u32> {
    let slice = bytes.get(offset..offset + 4)?;
    Some(u32::from_be_bytes([slice[0], slice[1], slice[2], slice[3]]))
}

fn parse_palmdb(bytes: &[u8]) -> AppResult<PalmDb<'_>> {
    if bytes.len() < 78 {
        return Err(AppError::ImportError(
            "File is too small to be a valid MOBI/AZW3/PRC book".to_string(),
        ));
    }

    let db_type = &bytes[60..64];
    let db_creator = &bytes[64..68];
    let is_mobi = db_type == b"BOOK" && db_creator == b"MOBI";
    let is_palmdoc = db_type == b"TEXt" && db_creator == b"REAd";
    if !is_mobi && !is_palmdoc {
        return Err(AppError::ImportError(
            "Unsupported PalmDB type/creator header (expected BOOK/MOBI or TEXt/REAd)".to_string(),
        ));
    }

    let raw_name = &bytes[0..32];
    let nul_pos = raw_name.iter().position(|&b| b == 0).unwrap_or(raw_name.len());
    let (name_cow, _, _) = encoding_rs::WINDOWS_1252.decode(&raw_name[..nul_pos]);
    let name = name_cow.trim().replace('_', " ");

    let num_records = read_be_u16(bytes, 76).unwrap_or(0) as usize;
    if num_records < 2 {
        return Err(AppError::ImportError("PalmDB container has fewer than 2 records".to_string()));
    }

    let table_end = 78usize
        .checked_add(num_records.checked_mul(8).ok_or_else(|| {
            AppError::ImportError("PalmDB record table size overflow".to_string())
        })?)
        .ok_or_else(|| AppError::ImportError("PalmDB record table offset overflow".to_string()))?;
    if table_end > bytes.len() {
        return Err(AppError::ImportError("Truncated PalmDB record table".to_string()));
    }

    let mut offsets = Vec::with_capacity(num_records);
    for i in 0..num_records {
        let entry_off = 78 + i * 8;
        let rec_off = read_be_u32(bytes, entry_off).unwrap() as usize;
        if rec_off > bytes.len() {
            return Err(AppError::ImportError("PalmDB record offset out of bounds".to_string()));
        }
        offsets.push(rec_off);
    }

    let mut records = Vec::with_capacity(num_records);
    for i in 0..num_records {
        let start = offsets[i];
        let end = if i + 1 < num_records { offsets[i + 1] } else { bytes.len() };
        if end < start {
            return Err(AppError::ImportError(
                "PalmDB record offsets are not monotonic".to_string(),
            ));
        }
        records.push(&bytes[start..end]);
    }

    Ok(PalmDb { name, records })
}

// ─── PalmDOC + MOBI + EXTH Headers ───────────────────────────────────────────

#[derive(Debug, Default)]
struct ExthData {
    authors: Vec<String>,
    publisher: Option<String>,
    description: Option<String>,
    isbn13: Option<String>,
    series: Option<String>,
    series_index: Option<String>,
    kf8_boundary: Option<u32>,
    cover_offset: Option<u32>,
    thumbnail_offset: Option<u32>,
    updated_title: Option<String>,
    language: Option<String>,
}

#[derive(Debug)]
struct MobiSectionHeader {
    compression: u16,
    text_length: usize,
    text_record_count: usize,
    text_encoding: u32,
    file_version: u32,
    full_name: Option<String>,
    locale_language: Option<String>,
    first_image_index: Option<usize>,
    huff_record_offset: Option<usize>,
    huff_record_count: usize,
    extra_data_flags: u32,
    fdst_index: Option<usize>,
    frag_index: Option<usize>,
    exth: ExthData,
}

fn parse_mobi_section_header(rec0: &[u8]) -> AppResult<MobiSectionHeader> {
    if rec0.len() < 16 {
        return Err(AppError::ImportError("Truncated PalmDOC header in record 0".to_string()));
    }

    let compression = read_be_u16(rec0, 0).unwrap();
    let text_length = read_be_u32(rec0, 4).unwrap() as usize;
    let text_record_count = read_be_u16(rec0, 8).unwrap() as usize;
    let encryption_type = read_be_u16(rec0, 12).unwrap();

    if encryption_type != 0 {
        return Err(AppError::DrmProtected(
            "This book is protected by DRM and cannot be imported.".to_string(),
        ));
    }

    let mut header = MobiSectionHeader {
        compression,
        text_length,
        text_record_count,
        text_encoding: 1252,
        file_version: 0,
        full_name: None,
        locale_language: None,
        first_image_index: None,
        huff_record_offset: None,
        huff_record_count: 0,
        extra_data_flags: 0,
        fdst_index: None,
        frag_index: None,
        exth: ExthData::default(),
    };

    if rec0.len() < 24 || &rec0[16..20] != b"MOBI" {
        // Plain PalmDOC (.prc) without MOBI header.
        return Ok(header);
    }

    let mobi_header_len = read_be_u32(rec0, 20).unwrap_or(0) as usize;
    header.text_encoding = read_be_u32(rec0, 28).unwrap_or(1252);
    header.file_version = read_be_u32(rec0, 36).unwrap_or(6);

    let full_name_off = read_be_u32(rec0, 84).unwrap_or(0) as usize;
    let full_name_len = read_be_u32(rec0, 88).unwrap_or(0) as usize;
    if full_name_len > 0 {
        if let Some(end) = full_name_off.checked_add(full_name_len) {
            if let Some(slice) = rec0.get(full_name_off..end) {
                let decoded = decode_mobi_string(slice, header.text_encoding);
                let trimmed = decoded.trim().to_string();
                if !trimmed.is_empty() {
                    header.full_name = Some(trimmed);
                }
            }
        }
    }

    if let Some(locale_val) = read_be_u32(rec0, 92) {
        header.locale_language = mobi_locale_to_iso639(locale_val).map(str::to_string);
    }

    if let Some(img_idx) = read_be_u32(rec0, 108) {
        if img_idx != NO_INDEX {
            header.first_image_index = Some(img_idx as usize);
        }
    }

    if let Some(huff_off) = read_be_u32(rec0, 112) {
        if huff_off != NO_INDEX {
            header.huff_record_offset = Some(huff_off as usize);
        }
    }
    if let Some(huff_cnt) = read_be_u32(rec0, 116) {
        if huff_cnt != NO_INDEX {
            header.huff_record_count = huff_cnt as usize;
        }
    }

    let exth_flags = read_be_u32(rec0, 128).unwrap_or(0);

    // KF8 FDST index lives at offset 192 inside record 0 when file_version >= 8 and header is large enough.
    if header.file_version >= 8 && mobi_header_len >= 184 {
        if let Some(fdst) = read_be_u32(rec0, 192) {
            if fdst != NO_INDEX && fdst > 0 {
                header.fdst_index = Some(fdst as usize);
            }
        }
    }

    // Extra record data flags (trailing entries) live at offset 240 when MOBI header >= 228 bytes.
    if mobi_header_len >= 228 {
        if let Some(flags) = read_be_u32(rec0, 240) {
            header.extra_data_flags = flags;
        }
    }

    // KF8 FRAG/DIV INDX table index lives at offset 248 inside record 0 when file_version >= 8.
    if header.file_version >= 8 && mobi_header_len >= 236 {
        if let Some(frag) = read_be_u32(rec0, 248) {
            if frag != NO_INDEX && frag > 0 {
                header.frag_index = Some(frag as usize);
            }
        }
    }

    if (exth_flags & 0x40) != 0 {
        if let Some(exth_start) = 16usize.checked_add(mobi_header_len) {
            if exth_start + 12 <= rec0.len() && &rec0[exth_start..exth_start + 4] == b"EXTH" {
                header.exth = parse_exth(&rec0[exth_start..], header.text_encoding);
            }
        }
    }

    Ok(header)
}

fn parse_exth(slice: &[u8], text_encoding: u32) -> ExthData {
    let mut exth = ExthData::default();
    let count = read_be_u32(slice, 8).unwrap_or(0) as usize;
    let mut pos = 12usize;

    for _ in 0..count {
        if pos + 8 > slice.len() {
            break;
        }
        let rec_type = read_be_u32(slice, pos).unwrap();
        let rec_len = read_be_u32(slice, pos + 4).unwrap() as usize;
        if rec_len < 8 || pos + rec_len > slice.len() {
            break;
        }
        let data = &slice[pos + 8..pos + rec_len];
        match rec_type {
            100 => {
                let raw = decode_mobi_string(data, text_encoding);
                if let Some(norm) = normalize_author_name(&raw) {
                    if !exth.authors.iter().any(|a| a.eq_ignore_ascii_case(&norm)) {
                        exth.authors.push(norm);
                    }
                }
            }
            101 if exth.publisher.is_none() => {
                let raw = decode_mobi_string(data, text_encoding).trim().to_string();
                if !raw.is_empty() {
                    exth.publisher = Some(raw);
                }
            }
            103 if exth.description.is_none() => {
                let raw = decode_mobi_string(data, text_encoding);
                exth.description = clean_html_description(&raw);
            }
            104 if exth.isbn13.is_none() => {
                let raw = decode_mobi_string(data, text_encoding);
                exth.isbn13 = normalize_isbn_candidate(&raw);
            }
            105 if exth.series.is_none() => {
                let raw = decode_mobi_string(data, text_encoding);
                if let Some((series_name, series_idx)) = parse_explicit_series_tag(&raw) {
                    exth.series = Some(series_name);
                    exth.series_index = series_idx;
                }
            }
            121 if data.len() >= 4 => {
                let val = read_be_u32(data, 0).unwrap();
                if val != NO_INDEX {
                    exth.kf8_boundary = Some(val);
                }
            }
            201 if data.len() >= 4 => {
                let val = read_be_u32(data, 0).unwrap();
                if val != NO_INDEX {
                    exth.cover_offset = Some(val);
                }
            }
            202 if data.len() >= 4 => {
                let val = read_be_u32(data, 0).unwrap();
                if val != NO_INDEX {
                    exth.thumbnail_offset = Some(val);
                }
            }
            503 => {
                let raw = decode_mobi_string(data, text_encoding).trim().to_string();
                if !raw.is_empty() {
                    exth.updated_title = Some(raw);
                }
            }
            524 if exth.language.is_none() => {
                let raw = decode_mobi_string(data, text_encoding).trim().to_string();
                if !raw.is_empty() {
                    exth.language = Some(raw);
                }
            }
            _ => {}
        }
        pos += rec_len;
    }

    exth
}

fn encoding_for_mobi(text_encoding: u32) -> &'static Encoding {
    match text_encoding {
        65001 => encoding_rs::UTF_8,
        1252 => encoding_rs::WINDOWS_1252,
        1251 => encoding_rs::WINDOWS_1251,
        _ => encoding_rs::WINDOWS_1252,
    }
}

fn decode_mobi_string(bytes: &[u8], text_encoding: u32) -> String {
    let enc = encoding_for_mobi(text_encoding);
    let (cow, _, _) = enc.decode(bytes);
    cow.into_owned()
}

fn mobi_locale_to_iso639(locale: u32) -> Option<&'static str> {
    match locale & 0xFF {
        0x01 => Some("ar"),
        0x02 => Some("bg"),
        0x03 => Some("ca"),
        0x04 => Some("zh"),
        0x05 => Some("cs"),
        0x06 => Some("da"),
        0x07 => Some("de"),
        0x08 => Some("el"),
        0x09 => Some("en"),
        0x0A => Some("es"),
        0x0B => Some("fi"),
        0x0C => Some("fr"),
        0x0D => Some("he"),
        0x0E => Some("hu"),
        0x0F => Some("is"),
        0x10 => Some("it"),
        0x11 => Some("ja"),
        0x12 => Some("ko"),
        0x13 => Some("nl"),
        0x14 => Some("no"),
        0x15 => Some("pl"),
        0x16 => Some("pt"),
        0x18 => Some("ro"),
        0x19 => Some("ru"),
        0x1D => Some("sv"),
        0x1F => Some("tr"),
        0x22 => Some("uk"),
        _ => None,
    }
}

// ─── Trailing Data Entry Stripping ───────────────────────────────────────────

fn strip_trailing_entries(mut data: &[u8], extra_data_flags: u32) -> &[u8] {
    if extra_data_flags == 0 || data.is_empty() {
        return data;
    }
    // Strip high-to-low trailing entries for bits 1..=15.
    for bit in (1..16).rev() {
        if (extra_data_flags & (1 << bit)) != 0 {
            let size = read_backward_vwi(data);
            if size > 0 && size <= data.len() {
                data = &data[..data.len() - size];
            }
        }
    }
    // Bit 0: multibyte character overlap (last byte's lower 2 bits + 1).
    if (extra_data_flags & 1) != 0 && !data.is_empty() {
        let size = ((data[data.len() - 1] & 0x03) as usize) + 1;
        if size <= data.len() {
            data = &data[..data.len() - size];
        }
    }
    data
}

fn read_backward_vwi(data: &[u8]) -> usize {
    let mut size: usize = 0;
    let mut bitpos: u32 = 0;
    let mut idx = data.len();
    while idx > 0 {
        idx -= 1;
        let b = data[idx];
        size |= ((b & 0x7F) as usize) << bitpos;
        bitpos += 7;
        if (b & 0x80) != 0 || bitpos >= 28 {
            break;
        }
    }
    size
}

// ─── Decompression: PalmDOC LZ77 & HuffCDIC ──────────────────────────────────

pub(crate) fn decompress_palmdoc_lz77(input: &[u8], out: &mut Vec<u8>) -> AppResult<()> {
    let mut i = 0usize;
    while i < input.len() {
        let b = input[i];
        i += 1;
        match b {
            0x00 => out.push(0x00),
            0x01..=0x08 => {
                let count = b as usize;
                let end = (i + count).min(input.len());
                out.extend_from_slice(&input[i..end]);
                i = end;
            }
            0x09..=0x7F => out.push(b),
            0x80..=0xBF => {
                if i >= input.len() {
                    break;
                }
                let b2 = input[i];
                i += 1;
                let pair = ((b as usize) << 8) | (b2 as usize);
                let distance = (pair >> 3) & 0x07FF;
                let length = (pair & 0x07) + 3;
                if distance == 0 || distance > out.len() {
                    return Err(AppError::ImportError(
                        "Invalid PalmDOC LZ77 back-reference distance".to_string(),
                    ));
                }
                for _ in 0..length {
                    let src = out.len() - distance;
                    let byte = out[src];
                    out.push(byte);
                }
            }
            0xC0..=0xFF => {
                out.push(b' ');
                out.push(b ^ 0x80);
            }
        }
        if out.len() > MAX_MOBI_UNCOMPRESSED_BYTES {
            return Err(AppError::ImportError(
                "MOBI uncompressed text exceeds maximum allowed size".to_string(),
            ));
        }
    }
    Ok(())
}

pub(crate) struct HuffCdicDecoder {
    /// 256-entry lookup cache: `(codelen, is_terminal, shifted_maxcode)`.
    dict1: Vec<(u8, bool, u64)>,
    /// 1-indexed `mincode[1..=32]` (length 33).
    mincode: [u64; 33],
    /// 1-indexed `maxcode[1..=32]` (length 33).
    maxcode: [u64; 33],
    /// Dictionary phrases: `(bytes, is_terminal)`.
    dictionary: Vec<(Vec<u8>, bool)>,
}

impl HuffCdicDecoder {
    pub(crate) fn from_records(huff_rec: &[u8], cdic_recs: &[&[u8]]) -> AppResult<Self> {
        if huff_rec.len() < 24 || &huff_rec[0..4] != b"HUFF" {
            return Err(AppError::ImportError("Invalid or missing HUFF record".to_string()));
        }
        let cache_offset = read_be_u32(huff_rec, 8).unwrap_or(0) as usize;
        let base_offset = read_be_u32(huff_rec, 12).unwrap_or(0) as usize;

        if cache_offset + 256 * 4 > huff_rec.len() || base_offset + 64 * 4 > huff_rec.len() {
            return Err(AppError::ImportError("Truncated HUFF lookup tables".to_string()));
        }

        let mut dict1 = Vec::with_capacity(256);
        for i in 0..256 {
            let v = read_be_u32(huff_rec, cache_offset + i * 4).unwrap();
            let codelen = (v & 0x1F) as u8;
            let term = (v & 0x80) != 0;
            let raw_max = (v >> 8) as u64;
            let shifted_max = if codelen > 0 && codelen <= 32 {
                ((raw_max + 1) << (32 - codelen as u32)).saturating_sub(1)
            } else {
                0
            };
            dict1.push((codelen, term, shifted_max));
        }

        let mut mincode = [0u64; 33];
        let mut maxcode = [0u64; 33];
        for len in 1..=32usize {
            let idx = (len - 1) * 2;
            let min_raw = read_be_u32(huff_rec, base_offset + idx * 4).unwrap() as u64;
            let max_raw = read_be_u32(huff_rec, base_offset + (idx + 1) * 4).unwrap() as u64;
            let shift = (32 - len) as u32;
            mincode[len] = min_raw << shift;
            maxcode[len] = ((max_raw + 1) << shift).saturating_sub(1);
        }

        let mut dictionary: Vec<(Vec<u8>, bool)> = Vec::new();
        for cdic in cdic_recs {
            if cdic.len() < 16 || &cdic[0..4] != b"CDIC" {
                return Err(AppError::ImportError("Invalid CDIC record".to_string()));
            }
            let header_len = read_be_u32(cdic, 4).unwrap_or(16) as usize;
            let phrases = read_be_u32(cdic, 8).unwrap_or(0) as usize;
            let bits = read_be_u32(cdic, 12).unwrap_or(0);
            if bits > 24 {
                return Err(AppError::ImportError("Invalid CDIC entry_bits value".to_string()));
            }
            let max_entries = 1usize << bits;
            let remaining = phrases.saturating_sub(dictionary.len());
            let count = remaining.min(max_entries);

            if header_len + count * 2 > cdic.len() {
                return Err(AppError::ImportError("Truncated CDIC offset table".to_string()));
            }

            for i in 0..count {
                let rel_off = read_be_u16(cdic, header_len + i * 2).unwrap() as usize;
                let entry_pos = header_len + rel_off;
                if entry_pos + 2 > cdic.len() {
                    return Err(AppError::ImportError(
                        "CDIC phrase offset out of bounds".to_string(),
                    ));
                }
                let blen = read_be_u16(cdic, entry_pos).unwrap();
                let is_terminal = (blen & 0x8000) != 0;
                let slice_len = (blen & 0x7FFF) as usize;
                if entry_pos + 2 + slice_len > cdic.len() {
                    return Err(AppError::ImportError(
                        "CDIC phrase length out of bounds".to_string(),
                    ));
                }
                let phrase = cdic[entry_pos + 2..entry_pos + 2 + slice_len].to_vec();
                dictionary.push((phrase, is_terminal));
            }
        }

        Ok(Self { dict1, mincode, maxcode, dictionary })
    }

    pub(crate) fn decompress(&self, data: &[u8], out: &mut Vec<u8>) -> AppResult<()> {
        self.unpack_slice(data, out, 0)
    }

    fn unpack_slice(&self, data: &[u8], out: &mut Vec<u8>, depth: usize) -> AppResult<()> {
        if depth > MAX_HUFF_RECURSION_DEPTH {
            return Err(AppError::ImportError(
                "HuffCDIC recursion depth limit exceeded".to_string(),
            ));
        }
        let mut bits_left: isize = (data.len() * 8) as isize;
        let mut pos: usize = 0;
        let mut x: u64 = read_be_u64_padded(data, 0);
        let mut n: i32 = 32;

        loop {
            if n <= 0 {
                pos += 4;
                x = read_be_u64_padded(data, pos);
                n += 32;
            }
            let code: u64 = (x >> (n as u32)) & 0xFFFF_FFFF;
            let (mut codelen, term, mut maxcode) = self.dict1[(code >> 24) as usize];
            if !term {
                if codelen == 0 {
                    codelen = 9;
                }
                while (codelen as usize) < 32 && code < self.mincode[codelen as usize] {
                    codelen += 1;
                }
                maxcode = self.maxcode[codelen as usize];
            }
            if codelen == 0 || codelen > 32 {
                return Err(AppError::ImportError(
                    "Invalid HuffCDIC Huffman code length".to_string(),
                ));
            }
            n -= codelen as i32;
            bits_left -= codelen as isize;
            if bits_left < 0 {
                break;
            }
            let diff = maxcode
                .checked_sub(code)
                .ok_or_else(|| AppError::ImportError("Invalid HuffCDIC code range".to_string()))?;
            let r = (diff >> (32 - codelen as u32)) as usize;
            let (slice, is_terminal) = self.dictionary.get(r).ok_or_else(|| {
                AppError::ImportError("HuffCDIC dictionary index out of bounds".to_string())
            })?;
            if *is_terminal {
                out.extend_from_slice(slice);
            } else {
                self.unpack_slice(slice, out, depth + 1)?;
            }
            if out.len() > MAX_MOBI_UNCOMPRESSED_BYTES {
                return Err(AppError::ImportError(
                    "MOBI uncompressed text exceeds maximum allowed size".to_string(),
                ));
            }
        }

        Ok(())
    }
}

fn read_be_u64_padded(data: &[u8], offset: usize) -> u64 {
    let mut buf = [0u8; 8];
    if offset < data.len() {
        let avail = (data.len() - offset).min(8);
        buf[..avail].copy_from_slice(&data[offset..offset + avail]);
    }
    u64::from_be_bytes(buf)
}

fn decompress_section_text(
    records: &[&[u8]],
    header_record_idx: usize,
    header: &MobiSectionHeader,
) -> AppResult<Vec<u8>> {
    let huff_decoder = if header.compression == COMPRESSION_HUFFCDIC {
        let huff_rel = header.huff_record_offset.ok_or_else(|| {
            AppError::ImportError("HuffCDIC compression declared without HUFF offset".to_string())
        })?;
        if header.huff_record_count < 2 {
            return Err(AppError::ImportError(
                "HuffCDIC compression requires at least 1 HUFF and 1 CDIC record".to_string(),
            ));
        }
        let huff_abs = header_record_idx + huff_rel;
        let cdic_end = huff_abs + header.huff_record_count;
        if cdic_end > records.len() {
            return Err(AppError::ImportError(
                "HUFF/CDIC record range exceeds PalmDB record count".to_string(),
            ));
        }
        Some(HuffCdicDecoder::from_records(records[huff_abs], &records[huff_abs + 1..cdic_end])?)
    } else {
        None
    };

    let mut out = Vec::with_capacity(header.text_length.min(4 * 1024 * 1024));
    let first_text = header_record_idx + 1;
    let last_text = (first_text + header.text_record_count).min(records.len());

    for rec in &records[first_text..last_text] {
        let trimmed = strip_trailing_entries(rec, header.extra_data_flags);
        match header.compression {
            COMPRESSION_NONE => {
                out.extend_from_slice(trimmed);
                if out.len() > MAX_MOBI_UNCOMPRESSED_BYTES {
                    return Err(AppError::ImportError(
                        "MOBI uncompressed text exceeds maximum allowed size".to_string(),
                    ));
                }
            }
            COMPRESSION_PALMDOC => decompress_palmdoc_lz77(trimmed, &mut out)?,
            COMPRESSION_HUFFCDIC => {
                huff_decoder
                    .as_ref()
                    .expect("huff decoder initialized")
                    .decompress(trimmed, &mut out)?;
            }
            other => {
                return Err(AppError::ImportError(format!(
                    "Unsupported MOBI compression scheme: {other}"
                )));
            }
        }
    }

    if header.text_length > 0 && out.len() > header.text_length {
        out.truncate(header.text_length);
    }

    // For KF8 (file_version >= 8), slice flow 0 from the FDST table when present
    // so trailing CSS/SVG/font flows aren't appended to the HTML body.
    if header.file_version >= 8 {
        if let Some(fdst_rel) = header.fdst_index {
            if let Some(fdst_rec) = records.get(header_record_idx + fdst_rel) {
                if let Some((start, end)) = parse_fdst_flow0_range(fdst_rec) {
                    if start < end && end <= out.len() {
                        return Ok(out[start..end].to_vec());
                    }
                }
            }
        }
    }

    Ok(out)
}

fn parse_fdst_flow0_range(rec: &[u8]) -> Option<(usize, usize)> {
    if rec.len() < 20 || &rec[0..4] != b"FDST" {
        return None;
    }
    let table_offset = read_be_u32(rec, 4)? as usize;
    let num_flows = read_be_u32(rec, 8)?;
    if num_flows == 0 || table_offset + 8 > rec.len() {
        return None;
    }
    let start = read_be_u32(rec, table_offset)? as usize;
    let end = read_be_u32(rec, table_offset + 4)? as usize;
    Some((start, end))
}

// ─── Image Extraction & Rewriting ────────────────────────────────────────────

struct MobiImageStore<'a> {
    records: &'a [&'a [u8]],
    first_image_index: Option<usize>,
    assigned: HashMap<usize, String>,
    assets: Vec<EmbeddedAsset>,
}

impl<'a> MobiImageStore<'a> {
    fn new(records: &'a [&'a [u8]], first_image_index: Option<usize>) -> Self {
        Self { records, first_image_index, assigned: HashMap::new(), assets: Vec::new() }
    }

    fn resolve_cover(
        &self,
        cover_offset: Option<u32>,
        thumbnail_offset: Option<u32>,
    ) -> Option<CoverAsset> {
        let base = self.first_image_index?;
        for candidate in [cover_offset, thumbnail_offset].into_iter().flatten() {
            let rec_idx = base.checked_add(candidate as usize)?;
            let data = self.records.get(rec_idx)?;
            if data.is_empty() || data.len() > MAX_EMBEDDED_IMAGE_BYTES {
                continue;
            }
            if let Some((media_type, ext)) = detect_image_media_type(data) {
                return Some(CoverAsset {
                    href: format!("images/cover.{ext}"),
                    media_type: media_type.to_string(),
                    data: data.to_vec(),
                });
            }
        }
        None
    }

    /// Register a 1-based MOBI image index (`recindex` or `kindle:embed`) and
    /// return its EPUB-relative href (`images/img-NNN.ext`).
    fn register_one_based(&mut self, one_based_index: usize) -> Option<String> {
        if one_based_index == 0 {
            return None;
        }
        let base = self.first_image_index?;
        let rec_idx = base.checked_add(one_based_index - 1)?;
        if let Some(existing) = self.assigned.get(&rec_idx) {
            return Some(existing.clone());
        }
        let data = *self.records.get(rec_idx)?;
        if data.is_empty() || data.len() > MAX_EMBEDDED_IMAGE_BYTES {
            return None;
        }
        let (media_type, ext) = detect_image_media_type(data)?;
        let asset_num = self.assets.len() + 1;
        let id = format!("img-{asset_num:03}");
        let href = format!("images/{id}.{ext}");
        self.assets.push(EmbeddedAsset {
            id,
            href: href.clone(),
            media_type: media_type.to_string(),
            data: data.to_vec(),
        });
        self.assigned.insert(rec_idx, href.clone());
        Some(href)
    }
}

/// Rewrite MOBI `<img recindex="00001">` and KF8 `src="kindle:embed:0001..."`
/// references into `src="images/img-NNN.ext"` BEFORE HTML sanitization.
fn rewrite_mobi_image_tags(html: &str, images: &mut MobiImageStore<'_>) -> String {
    static IMG_TAG_RE: OnceLock<Regex> = OnceLock::new();
    static RECINDEX_RE: OnceLock<Regex> = OnceLock::new();
    static KINDLE_EMBED_RE: OnceLock<Regex> = OnceLock::new();
    static ALT_RE: OnceLock<Regex> = OnceLock::new();

    let img_re = IMG_TAG_RE.get_or_init(|| Regex::new(r"(?is)<img\b[^>]*>").unwrap());
    let recindex_re = RECINDEX_RE.get_or_init(|| {
        Regex::new(r#"(?i)\b(?:media)?recindex\s*=\s*(?:"(\d+)"|'(\d+)'|(\d+))"#).unwrap()
    });
    let kindle_re =
        KINDLE_EMBED_RE.get_or_init(|| Regex::new(r#"(?i)kindle:embed:([0-9a-v]+)"#).unwrap());
    let alt_re =
        ALT_RE.get_or_init(|| Regex::new(r#"(?i)\balt\s*=\s*(?:"([^"]*)"|'([^']*)')"#).unwrap());

    img_re
        .replace_all(html, |caps: &regex::Captures<'_>| {
            let tag = &caps[0];
            let one_based = recindex_re
                .captures(tag)
                .and_then(|c| c.get(1).or_else(|| c.get(2)).or_else(|| c.get(3)))
                .and_then(|m| m.as_str().parse::<usize>().ok())
                .or_else(|| {
                    kindle_re
                        .captures(tag)
                        .and_then(|c| c.get(1))
                        .and_then(|m| usize::from_str_radix(m.as_str(), 32).ok())
                });

            if let Some(idx) = one_based {
                if let Some(href) = images.register_one_based(idx) {
                    let alt = alt_re
                        .captures(tag)
                        .and_then(|c| c.get(1).or_else(|| c.get(2)))
                        .map(|m| decode_html_xml_entities(m.as_str()))
                        .unwrap_or_default();
                    return format!(
                        "<img src=\"{}\" alt=\"{}\"/>",
                        escape_xml(&href),
                        escape_xml(&alt)
                    );
                }
            }
            tag.to_string()
        })
        .into_owned()
}

// ─── Main Converter Entry Point ──────────────────────────────────────────────

/// Convert raw `.mobi`, `.azw3`, or `.prc` bytes into a [`ConvertedDocument`].
pub(crate) fn convert_mobi_bytes(
    bytes: &[u8],
    fallback_title: &str,
) -> AppResult<ConvertedDocument> {
    let pdb = parse_palmdb(bytes)?;
    let primary = parse_mobi_section_header(pdb.records[0])?;

    // Inspect optional KF8 boundary in combo MOBI6+KF8 files.
    let mut kf8_section: Option<(usize, MobiSectionHeader)> = None;
    if let Some(boundary_idx) = primary.exth.kf8_boundary {
        let b_idx = boundary_idx as usize;
        if b_idx < pdb.records.len() {
            let kf8_header_idx =
                if pdb.records[b_idx].starts_with(b"BOUNDARY") { b_idx + 1 } else { b_idx };
            if let Some(kf8_rec0) = pdb.records.get(kf8_header_idx) {
                // Must check DRM on the KF8 header as well!
                let kf8_header = parse_mobi_section_header(kf8_rec0)?;
                kf8_section = Some((kf8_header_idx, kf8_header));
            }
        }
    }

    // Prefer KF8 when present and decodable, falling back to primary MOBI6 section.
    let (active_header_idx, active_header, raw_text_bytes) =
        if let Some((kf8_idx, ref kf8_hdr)) = kf8_section {
            match decompress_section_text(&pdb.records, kf8_idx, kf8_hdr) {
                Ok(kf8_bytes) if !kf8_bytes.is_empty() => (kf8_idx, kf8_hdr, kf8_bytes),
                _ => {
                    let primary_bytes = decompress_section_text(&pdb.records, 0, &primary)?;
                    (0, &primary, primary_bytes)
                }
            }
        } else {
            let primary_bytes = decompress_section_text(&pdb.records, 0, &primary)?;
            (0, &primary, primary_bytes)
        };

    let frag_offsets = if active_header.file_version >= 8 {
        active_header
            .frag_index
            .map(|frag_rel| parse_kf8_frag_offsets(&pdb.records, active_header_idx, frag_rel))
            .unwrap_or_default()
    } else {
        Vec::new()
    };

    // Merge metadata (prefer EXTH 503 > full_name > PDB name > fallback).
    let kf8_hdr_opt = kf8_section.as_ref().map(|(_, h)| h);
    let title = primary
        .exth
        .updated_title
        .clone()
        .or_else(|| kf8_hdr_opt.and_then(|h| h.exth.updated_title.clone()))
        .or_else(|| primary.full_name.clone())
        .or_else(|| kf8_hdr_opt.and_then(|h| h.full_name.clone()))
        .or_else(|| (!pdb.name.trim().is_empty()).then(|| pdb.name.clone()))
        .unwrap_or_else(|| fallback_title.to_string());

    let authors = if !primary.exth.authors.is_empty() {
        Some(primary.exth.authors.join(", "))
    } else {
        kf8_hdr_opt.filter(|h| !h.exth.authors.is_empty()).map(|h| h.exth.authors.join(", "))
    };

    let description = primary
        .exth
        .description
        .clone()
        .or_else(|| kf8_hdr_opt.and_then(|h| h.exth.description.clone()));

    let language = primary
        .exth
        .language
        .clone()
        .or_else(|| kf8_hdr_opt.and_then(|h| h.exth.language.clone()))
        .or_else(|| primary.locale_language.clone())
        .or_else(|| kf8_hdr_opt.and_then(|h| h.locale_language.clone()))
        .unwrap_or_else(|| "en".to_string());

    let isbn13 =
        primary.exth.isbn13.clone().or_else(|| kf8_hdr_opt.and_then(|h| h.exth.isbn13.clone()));

    let first_image_index = primary.first_image_index.or_else(|| {
        kf8_section.as_ref().and_then(|(kf8_idx, h)| h.first_image_index.map(|rel| kf8_idx + rel))
    });
    let cover_offset =
        primary.exth.cover_offset.or_else(|| kf8_hdr_opt.and_then(|h| h.exth.cover_offset));
    let thumb_offset =
        primary.exth.thumbnail_offset.or_else(|| kf8_hdr_opt.and_then(|h| h.exth.thumbnail_offset));

    let mut image_store = MobiImageStore::new(&pdb.records, first_image_index);
    let cover = image_store.resolve_cover(cover_offset, thumb_offset);

    let decoded_raw = decode_mobi_string(&raw_text_bytes, active_header.text_encoding);

    // Extract series from EXTH 105, HTML <head> meta tags, or title/subtitle patterns.
    let (series, series_index) = primary
        .exth
        .series
        .clone()
        .map(|s| (s, primary.exth.series_index.clone()))
        .or_else(|| {
            kf8_hdr_opt
                .and_then(|h| h.exth.series.clone().map(|s| (s, h.exth.series_index.clone())))
        })
        .or_else(|| extract_series_from_html_head(&decoded_raw))
        .or_else(|| extract_series_from_title(&title))
        .map(|(s, idx)| (Some(s), idx))
        .unwrap_or((None, None));

    let (chapters, toc) =
        build_mobi_chapters(&decoded_raw, &title, &mut image_store, &frag_offsets);

    let final_isbn = isbn13.or_else(|| {
        let plain = strip_tags_to_plain_text(&decoded_raw);
        let head: String = plain.chars().take(15_000).collect();
        extract_isbn_from_text(&head)
    });

    let metadata = PackagedMetadata {
        title,
        author: authors,
        language,
        description,
        isbn13: final_isbn,
        source_url: None,
        series,
        series_index,
    };

    Ok(ConvertedDocument { metadata, chapters, toc, assets: image_store.assets, cover })
}

// ─── Series Extraction (EXTH / HTML <head> / Title Patterns) ─────────────────

fn parse_explicit_series_tag(raw: &str) -> Option<(String, Option<String>)> {
    let trimmed = raw.trim();
    let rest = trimmed
        .strip_prefix("series:")
        .or_else(|| trimmed.strip_prefix("Series:"))
        .or_else(|| trimmed.strip_prefix("SERIES:"))
        .or_else(|| trimmed.strip_prefix("serie:"))
        .or_else(|| trimmed.strip_prefix("Serie:"))
        .or_else(|| trimmed.strip_prefix("SERIE:"))?
        .trim();
    if rest.is_empty() {
        return None;
    }
    split_series_name_and_index(rest)
}

fn split_series_name_and_index(raw: &str) -> Option<(String, Option<String>)> {
    static SERIES_NUM_RE: OnceLock<Regex> = OnceLock::new();
    let re = SERIES_NUM_RE.get_or_init(|| {
        Regex::new(
            r"(?i)^(.+?)(?:,?\s*(?:#|book|vol\.?|volume|libro|tomo|parte|part|no\.?|n[úu]m\.?|n°)\s*|\s+)(\d+(?:\.\d+)?)$",
        )
        .unwrap()
    });
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    if let Some(caps) = re.captures(trimmed) {
        let name = caps[1].trim().trim_end_matches([',', '-', '–', '—', ':']).trim();
        let idx = normalize_series_index(&caps[2]);
        if !name.is_empty() {
            return Some((name.to_string(), (!idx.is_empty()).then_some(idx)));
        }
    }
    Some((trimmed.to_string(), None))
}

fn extract_series_from_html_head(raw_html: &str) -> Option<(String, Option<String>)> {
    static HEAD_RE: OnceLock<Regex> = OnceLock::new();
    static META_RE: OnceLock<Regex> = OnceLock::new();
    static NAME_RE: OnceLock<Regex> = OnceLock::new();
    static CONTENT_RE: OnceLock<Regex> = OnceLock::new();

    let head_re = HEAD_RE.get_or_init(|| Regex::new(r"(?is)<head\b[^>]*>(.*?)</head>").unwrap());
    let meta_re = META_RE.get_or_init(|| Regex::new(r"(?is)<meta\b[^>]*>").unwrap());
    let name_re =
        NAME_RE.get_or_init(|| Regex::new(r#"(?i)\bname\s*=\s*(?:"([^"]*)"|'([^']*)')"#).unwrap());
    let content_re = CONTENT_RE
        .get_or_init(|| Regex::new(r#"(?i)\bcontent\s*=\s*(?:"([^"]*)"|'([^']*)')"#).unwrap());

    let head = head_re.captures(raw_html).and_then(|c| c.get(1))?.as_str();
    let mut series: Option<String> = None;
    let mut series_index: Option<String> = None;

    for m in meta_re.find_iter(head) {
        let tag = m.as_str();
        let name = name_re
            .captures(tag)
            .and_then(|c| c.get(1).or_else(|| c.get(2)))
            .map(|v| v.as_str().trim().to_ascii_lowercase());
        let content = content_re
            .captures(tag)
            .and_then(|c| c.get(1).or_else(|| c.get(2)))
            .map(|v| decode_html_xml_entities(v.as_str()).trim().to_string())
            .filter(|v| !v.is_empty());

        match (name.as_deref(), content) {
            (Some("calibre:series") | Some("series"), Some(v)) if series.is_none() => {
                series = Some(v);
            }
            (Some("calibre:series_index") | Some("series_index"), Some(v))
                if series_index.is_none() =>
            {
                let norm = normalize_series_index(&v);
                if !norm.is_empty() {
                    series_index = Some(norm);
                }
            }
            _ => {}
        }
    }

    series.map(|s| (s, series_index))
}

fn extract_series_from_title(title: &str) -> Option<(String, Option<String>)> {
    static PAREN_SERIES_RE: OnceLock<Regex> = OnceLock::new();
    static BRACKET_PREFIX_RE: OnceLock<Regex> = OnceLock::new();
    static SUBTITLE_SERIES_RE: OnceLock<Regex> = OnceLock::new();
    static SUBTITLE_OF_RE: OnceLock<Regex> = OnceLock::new();

    // e.g. "Dune Messiah (Dune Chronicles, Book 2)" or "Foundation (Foundation #1)"
    let paren_re = PAREN_SERIES_RE.get_or_init(|| {
        Regex::new(
            r"(?i)[\(\[]\s*([^\(\)\[\]]+?)(?:,\s*|\s+)(?:#|book|vol\.?|volume|libro|tomo|parte|part|no\.?|n[úu]m\.?|n°)\s*(\d+(?:\.\d+)?)\s*[\)\]]\s*$",
        )
        .unwrap()
    });
    // e.g. "[Foundation 01] Foundation" or "Foundation [Foundation 01]"
    let bracket_re = BRACKET_PREFIX_RE.get_or_init(|| {
        Regex::new(r"(?i)\[\s*([^\[\]]+?)\s+(?:#\s*)?(\d+(?:\.\d+)?)\s*\]").unwrap()
    });
    // e.g. "Dune Messiah: Dune Chronicles, Book 2"
    let subtitle_re = SUBTITLE_SERIES_RE.get_or_init(|| {
        Regex::new(
            r"(?i):\s*([^:]+?)(?:,\s*|\s+)(?:#|book|vol\.?|volume|libro|tomo|parte|part)\s*(\d+(?:\.\d+)?)\s*$",
        )
        .unwrap()
    });
    // e.g. "The Eye of the World: Book 1 of The Wheel of Time" / "Libro 1 de ..."
    let subtitle_of_re = SUBTITLE_OF_RE.get_or_init(|| {
        Regex::new(
            r"(?i)(?::|\()\s*(?:book|vol\.?|volume|libro|tomo)\s+(\d+(?:\.\d+)?)\s+(?:of|de)\s+([^\)\(:]+?)\s*\)?\s*$",
        )
        .unwrap()
    });

    let trimmed = title.trim();

    if let Some(caps) = paren_re.captures(trimmed) {
        let name = caps[1].trim().trim_end_matches([',', '-', '–', '—', ':']).trim();
        let idx = normalize_series_index(&caps[2]);
        if is_valid_series_name(name) {
            return Some((name.to_string(), (!idx.is_empty()).then_some(idx)));
        }
    }

    if let Some(caps) = subtitle_of_re.captures(trimmed) {
        let idx = normalize_series_index(&caps[1]);
        let name = caps[2].trim().trim_end_matches([',', '-', '–', '—', ':']).trim();
        if is_valid_series_name(name) {
            return Some((name.to_string(), (!idx.is_empty()).then_some(idx)));
        }
    }

    if let Some(caps) = subtitle_re.captures(trimmed) {
        let name = caps[1].trim().trim_end_matches([',', '-', '–', '—', ':']).trim();
        let idx = normalize_series_index(&caps[2]);
        if is_valid_series_name(name) {
            return Some((name.to_string(), (!idx.is_empty()).then_some(idx)));
        }
    }

    if let Some(caps) = bracket_re.captures(trimmed) {
        let name = caps[1].trim().trim_end_matches([',', '-', '–', '—', ':']).trim();
        let idx = normalize_series_index(&caps[2]);
        if is_valid_series_name(name) {
            return Some((name.to_string(), (!idx.is_empty()).then_some(idx)));
        }
    }

    None
}

fn is_valid_series_name(name: &str) -> bool {
    if name.len() < 2 || name.len() > 80 {
        return false;
    }
    let lower = name.to_ascii_lowercase();
    if lower.contains("edition")
        || lower.contains("edición")
        || lower.contains("edicion")
        || lower.starts_with("v") && name[1..].chars().all(|c| c.is_ascii_digit() || c == '.')
        || name.chars().all(|c| c.is_ascii_digit())
    {
        return false;
    }
    name.chars().any(|c| c.is_alphabetic())
}

// ─── KF8 FRAG Table & Internal Link / Footnote Resolution ───────────────────

/// Parse the KF8 FRAG/DIV `INDX` table to obtain the 0-based byte offset in
/// flow 0 for each fragment (`fid`), used to resolve `kindle:pos:fid:XXXX:off:YYYY`.
fn parse_kf8_frag_offsets(
    records: &[&[u8]],
    header_record_idx: usize,
    frag_rel: usize,
) -> Vec<usize> {
    let Some(primary_idx) = header_record_idx.checked_add(frag_rel) else {
        return Vec::new();
    };
    let Some(primary_rec) = records.get(primary_idx) else {
        return Vec::new();
    };
    if primary_rec.len() < 28 || &primary_rec[0..4] != b"INDX" {
        return Vec::new();
    }
    let index_count = read_be_u32(primary_rec, 24).unwrap_or(0) as usize;
    let mut offsets = Vec::new();

    for sec_i in 1..=index_count {
        let Some(sec_rec) = records.get(primary_idx + sec_i) else {
            break;
        };
        if sec_rec.len() < 28 || &sec_rec[0..4] != b"INDX" {
            continue;
        }
        let idxt_start = read_be_u32(sec_rec, 20).unwrap_or(0) as usize;
        let entry_count = read_be_u32(sec_rec, 24).unwrap_or(0) as usize;
        let Some(table_end) =
            idxt_start.checked_add(4).and_then(|v| v.checked_add(entry_count.saturating_mul(2)))
        else {
            continue;
        };
        if table_end > sec_rec.len() || &sec_rec[idxt_start..idxt_start + 4] != b"IDXT" {
            continue;
        }
        for i in 0..entry_count {
            let Some(entry_off) = read_be_u16(sec_rec, idxt_start + 4 + i * 2) else {
                break;
            };
            let pos = entry_off as usize;
            if pos >= sec_rec.len() {
                continue;
            }
            let key_len = sec_rec[pos] as usize;
            let key_end = pos + 1 + key_len;
            if key_end > sec_rec.len() {
                continue;
            }
            if let Ok(key_str) = std::str::from_utf8(&sec_rec[pos + 1..key_end]) {
                if let Ok(byte_offset) = key_str.trim().parse::<usize>() {
                    offsets.push(byte_offset);
                }
            }
        }
    }

    offsets
}

/// Find a safe UTF-8 byte insertion point in `html` at or just after `offset`
/// that does not land inside an HTML `<...>` tag.
fn snap_to_safe_html_offset(html: &str, offset: usize, min_offset: usize) -> usize {
    let mut pos = offset.max(min_offset).min(html.len());
    while pos < html.len() && !html.is_char_boundary(pos) {
        pos += 1;
    }
    // Check if `pos` is inside an open `<...>` tag by scanning backward to the nearest `<` or `>`.
    let prefix = &html[..pos];
    let last_lt = prefix.rfind('<');
    let last_gt = prefix.rfind('>');
    if let Some(lt) = last_lt {
        if last_gt.is_none_or(|gt| lt > gt) {
            if let Some(rel_gt) = html[pos..].find('>') {
                pos += rel_gt + 1;
            } else {
                pos = lt;
            }
        }
    }
    pos
}

fn find_body_inner_start(html: &str) -> usize {
    static BODY_OPEN_RE: OnceLock<Regex> = OnceLock::new();
    let re = BODY_OPEN_RE.get_or_init(|| Regex::new(r"(?is)<body\b[^>]*>").unwrap());
    re.find(html).map(|m| m.end()).unwrap_or(0)
}

fn sanitize_anchor_token(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        if ch.is_ascii_alphanumeric() || matches!(ch, '-' | '_' | '.') {
            out.push(ch);
        } else {
            out.push('_');
        }
    }
    if out.is_empty() {
        "anchor".to_string()
    } else {
        out
    }
}

/// Pre-split pass on raw MOBI/KF8 HTML (before `<head>`/`<body>` stripping and
/// `ammonia`):
/// 1. Inserts `<span id="kpos-N"></span>` at byte offsets referenced by MOBI6
///    `filepos="N"` and FRAG-resolved `kindle:pos:fid:XXXX:off:YYYY`.
/// 2. Promotes `aid="..."` and `<a name="...">` to HTML `id="..."` (recording
///    `aid` → canonical `id` aliases so links survive `ammonia`).
/// 3. Rewrites `<a filepos="N">` and `<a href="kindle:pos:fid:XXXX:off:YYYY">`
///    to safe `#kpos-N` or `#kfid-XXXX` fragment hrefs so `ammonia` keeps them.
fn prepare_mobi_internal_links(
    raw_html: &str,
    frag_offsets: &[usize],
) -> (String, HashMap<String, String>) {
    static A_TAG_RE: OnceLock<Regex> = OnceLock::new();
    static FILEPOS_ATTR_RE: OnceLock<Regex> = OnceLock::new();
    static KINDLE_POS_RE: OnceLock<Regex> = OnceLock::new();
    static ANY_OPEN_TAG_RE: OnceLock<Regex> = OnceLock::new();
    static AID_ATTR_RE: OnceLock<Regex> = OnceLock::new();
    static ID_ATTR_RE: OnceLock<Regex> = OnceLock::new();
    static NAME_ATTR_RE: OnceLock<Regex> = OnceLock::new();
    static HREF_ATTR_RE: OnceLock<Regex> = OnceLock::new();

    let a_tag_re = A_TAG_RE.get_or_init(|| Regex::new(r"(?is)<a\b[^>]*>").unwrap());
    let filepos_re = FILEPOS_ATTR_RE
        .get_or_init(|| Regex::new(r#"(?i)\bfilepos\s*=\s*(?:"(\d+)"|'(\d+)'|(\d+))"#).unwrap());
    let kindle_pos_re = KINDLE_POS_RE.get_or_init(|| {
        Regex::new(r#"(?i)kindle:pos:fid:([0-9a-v]+)(?::off:([0-9a-v]+))?"#).unwrap()
    });
    let any_tag_re =
        ANY_OPEN_TAG_RE.get_or_init(|| Regex::new(r"(?is)<[a-z][a-z0-9:-]*\b[^>]*>").unwrap());
    let aid_re = AID_ATTR_RE.get_or_init(|| {
        Regex::new(r#"(?i)\baid\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))"#).unwrap()
    });
    let id_re = ID_ATTR_RE
        .get_or_init(|| Regex::new(r#"(?i)\bid\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))"#).unwrap());
    let name_re = NAME_ATTR_RE.get_or_init(|| {
        Regex::new(r#"(?i)\bname\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))"#).unwrap()
    });
    let href_re = HREF_ATTR_RE.get_or_init(|| {
        Regex::new(r#"(?i)\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))"#).unwrap()
    });

    // 1. Collect byte offsets that need synthetic `<span id="kpos-N"></span>` markers.
    let mut target_offsets: Vec<usize> = Vec::new();
    for m in a_tag_re.find_iter(raw_html) {
        let tag = m.as_str();
        if let Some(caps) = kindle_pos_re.captures(tag) {
            if let Ok(fid) = usize::from_str_radix(&caps[1], 32) {
                let off = caps
                    .get(2)
                    .and_then(|o| usize::from_str_radix(o.as_str(), 32).ok())
                    .unwrap_or(0);
                if let Some(&base) = frag_offsets.get(fid) {
                    target_offsets.push(base.saturating_add(off));
                }
            }
        } else if let Some(caps) = filepos_re.captures(tag) {
            if let Some(pos) = caps
                .get(1)
                .or_else(|| caps.get(2))
                .or_else(|| caps.get(3))
                .and_then(|m| m.as_str().parse::<usize>().ok())
            {
                target_offsets.push(pos);
            }
        }
    }

    target_offsets.sort_unstable();
    target_offsets.dedup();

    let with_markers = if target_offsets.is_empty() {
        raw_html.to_string()
    } else {
        let body_min = find_body_inner_start(raw_html);
        let mut insertions: Vec<(usize, String)> = target_offsets
            .into_iter()
            .map(|raw_pos| {
                let safe_pos = snap_to_safe_html_offset(raw_html, raw_pos, body_min);
                (safe_pos, format!("<span id=\"kpos-{raw_pos}\"></span>"))
            })
            .collect();
        insertions.sort_by_key(|entry| std::cmp::Reverse(entry.0));
        let mut buf = raw_html.to_string();
        for (pos, marker) in insertions {
            buf.insert_str(pos, &marker);
        }
        buf
    };

    // 2. Promote `aid="..."` and `<a name="...">` to `id="..."`, recording aliases.
    let mut aid_aliases: HashMap<String, String> = HashMap::new();
    let with_anchors = any_tag_re
        .replace_all(&with_markers, |caps: &regex::Captures<'_>| {
            let tag = &caps[0];
            let has_aid = aid_re.captures(tag);
            let is_a_tag = tag.as_bytes().get(1).is_some_and(|&b| b == b'a' || b == b'A')
                && tag.as_bytes().get(2).is_some_and(|&b| b.is_ascii_whitespace());

            if has_aid.is_none() && !is_a_tag {
                return tag.to_string();
            }

            let existing_id = id_re
                .captures(tag)
                .and_then(|c| c.get(1).or_else(|| c.get(2)).or_else(|| c.get(3)))
                .map(|m| decode_html_xml_entities(m.as_str()).trim().to_string())
                .filter(|v| !v.is_empty());

            if let Some(aid_caps) = has_aid {
                let raw_aid = aid_caps
                    .get(1)
                    .or_else(|| aid_caps.get(2))
                    .or_else(|| aid_caps.get(3))
                    .map(|m| decode_html_xml_entities(m.as_str()).trim().to_string())
                    .unwrap_or_default();
                if !raw_aid.is_empty() {
                    let canonical_id = existing_id
                        .clone()
                        .unwrap_or_else(|| format!("aid-{}", sanitize_anchor_token(&raw_aid)));
                    let lower_aid = raw_aid.to_ascii_lowercase();
                    aid_aliases.entry(lower_aid).or_insert_with(|| canonical_id.clone());
                    if let Ok(b32) = usize::from_str_radix(&raw_aid, 32) {
                        aid_aliases
                            .entry(format!("b32:{b32}"))
                            .or_insert_with(|| canonical_id.clone());
                    }
                    if existing_id.is_none() {
                        return inject_id_into_tag(tag, &canonical_id);
                    }
                }
                return tag.to_string();
            }

            if is_a_tag && existing_id.is_none() {
                if let Some(name_val) = name_re
                    .captures(tag)
                    .and_then(|c| c.get(1).or_else(|| c.get(2)).or_else(|| c.get(3)))
                    .map(|m| decode_html_xml_entities(m.as_str()).trim().to_string())
                    .filter(|v| !v.is_empty())
                {
                    return inject_id_into_tag(tag, &name_val);
                }
            }

            tag.to_string()
        })
        .into_owned();

    // 3. Rewrite `<a filepos="N">` and `<a href="kindle:pos:fid:XXXX:off:YYYY">` to `#kpos-N` / `#kfid-XXXX`.
    let rewritten = a_tag_re
        .replace_all(&with_anchors, |caps: &regex::Captures<'_>| {
            let tag = &caps[0];
            if let Some(kcaps) = kindle_pos_re.captures(tag) {
                let raw_fid = &kcaps[1];
                let replacement_href = if let Ok(fid) = usize::from_str_radix(raw_fid, 32) {
                    let off = kcaps
                        .get(2)
                        .and_then(|o| usize::from_str_radix(o.as_str(), 32).ok())
                        .unwrap_or(0);
                    if let Some(&base) = frag_offsets.get(fid) {
                        format!("#kpos-{}", base.saturating_add(off))
                    } else {
                        format!("#kfid-{}", raw_fid.to_ascii_lowercase())
                    }
                } else {
                    format!("#kfid-{}", raw_fid.to_ascii_lowercase())
                };
                return set_or_replace_href(tag, &replacement_href, href_re, filepos_re);
            }
            if let Some(fcaps) = filepos_re.captures(tag) {
                if let Some(pos) = fcaps
                    .get(1)
                    .or_else(|| fcaps.get(2))
                    .or_else(|| fcaps.get(3))
                    .and_then(|m| m.as_str().parse::<usize>().ok())
                {
                    let replacement_href = format!("#kpos-{pos}");
                    return set_or_replace_href(tag, &replacement_href, href_re, filepos_re);
                }
            }
            tag.to_string()
        })
        .into_owned();

    (rewritten, aid_aliases)
}

fn inject_id_into_tag(tag: &str, id_val: &str) -> String {
    let escaped = escape_xml(id_val);
    if let Some(prefix) = tag.strip_suffix("/>") {
        format!("{prefix} id=\"{escaped}\"/>")
    } else if let Some(prefix) = tag.strip_suffix('>') {
        format!("{prefix} id=\"{escaped}\">")
    } else {
        tag.to_string()
    }
}

fn set_or_replace_href(tag: &str, new_href: &str, href_re: &Regex, filepos_re: &Regex) -> String {
    let without_filepos = filepos_re.replace_all(tag, "");
    let escaped = escape_xml(new_href);
    if href_re.is_match(&without_filepos) {
        href_re.replace(&without_filepos, format!("href=\"{escaped}\"")).into_owned()
    } else if let Some(prefix) = without_filepos.strip_suffix("/>") {
        format!("{prefix} href=\"{escaped}\"/>")
    } else if let Some(prefix) = without_filepos.strip_suffix('>') {
        format!("{prefix} href=\"{escaped}\">")
    } else {
        without_filepos.into_owned()
    }
}

/// Post-split pass: resolves `#anchor`, `#kpos-N`, and `#kfid-XXXX` hrefs across
/// split EPUB chapters so internal TOC entries and footnotes navigate directly
/// to `chNNN.xhtml#id` (or `#id` when within the same chapter).
fn resolve_cross_chapter_links(chapters: &mut [Chapter], aid_aliases: &HashMap<String, String>) {
    static ID_VAL_RE: OnceLock<Regex> = OnceLock::new();
    static FRAG_HREF_RE: OnceLock<Regex> = OnceLock::new();

    let id_re = ID_VAL_RE.get_or_init(|| Regex::new(r#"\bid="([^"]+)""#).unwrap());
    let href_re = FRAG_HREF_RE.get_or_init(|| Regex::new(r##"\bhref="#([^"]+)""##).unwrap());

    let mut exact_owners: HashMap<String, String> = HashMap::new();
    let mut lower_owners: HashMap<String, (String, String)> = HashMap::new();
    let chapter_hrefs: Vec<String> = chapters.iter().map(|c| c.href.clone()).collect();

    for ch in chapters.iter() {
        for caps in id_re.captures_iter(&ch.body_xhtml) {
            let id = decode_html_xml_entities(&caps[1]);
            if id.is_empty() {
                continue;
            }
            exact_owners.entry(id.clone()).or_insert_with(|| ch.href.clone());
            lower_owners.entry(id.to_ascii_lowercase()).or_insert_with(|| (ch.href.clone(), id));
        }
    }

    for ch in chapters.iter_mut() {
        let current_href = ch.href.clone();
        let rewritten = href_re
            .replace_all(&ch.body_xhtml, |caps: &regex::Captures<'_>| {
                let raw_frag = decode_html_xml_entities(&caps[1]);

                if let Some(fid_token) = raw_frag.strip_prefix("kfid-") {
                    let fid_lower = fid_token.to_ascii_lowercase();
                    let b32_num = usize::from_str_radix(fid_token, 32).ok();

                    // 1. Resolve via recorded `aid` alias map.
                    let aliased_id = aid_aliases
                        .get(&fid_lower)
                        .or_else(|| b32_num.and_then(|n| aid_aliases.get(&format!("b32:{n}"))));
                    if let Some(canonical_id) = aliased_id {
                        if let Some(owner) = exact_owners.get(canonical_id) {
                            return format_resolved_href(&current_href, owner, canonical_id);
                        }
                    }

                    // 2. Direct id match (`id="0001"` or `id="aid-0001"`).
                    if let Some((owner, canonical_id)) = lower_owners
                        .get(&fid_lower)
                        .or_else(|| lower_owners.get(&format!("aid-{fid_lower}")))
                    {
                        return format_resolved_href(&current_href, owner, canonical_id);
                    }

                    // 3. Fallback: map numeric fid to chapter index when in range.
                    if let Some(idx) = b32_num {
                        let target_ch = chapter_hrefs
                            .get(idx)
                            .or_else(|| idx.checked_sub(1).and_then(|i| chapter_hrefs.get(i)));
                        if let Some(target_href) = target_ch {
                            return format!("href=\"{}\"", escape_xml(target_href));
                        }
                    }
                    return caps[0].to_string();
                }

                if let Some(owner) = exact_owners.get(&raw_frag) {
                    return format_resolved_href(&current_href, owner, &raw_frag);
                }
                if let Some((owner, canonical_id)) =
                    lower_owners.get(&raw_frag.to_ascii_lowercase())
                {
                    return format_resolved_href(&current_href, owner, canonical_id);
                }

                caps[0].to_string()
            })
            .into_owned();
        ch.body_xhtml = rewritten;
    }
}

fn format_resolved_href(current_href: &str, target_href: &str, anchor_id: &str) -> String {
    if current_href == target_href {
        format!("href=\"#{}\"", escape_xml(anchor_id))
    } else {
        format!("href=\"{}#{}\"", escape_xml(target_href), escape_xml(anchor_id))
    }
}

fn looks_like_html(text: &str) -> bool {
    let lower = text.chars().take(4096).collect::<String>().to_ascii_lowercase();
    lower.contains("<html")
        || lower.contains("<body")
        || lower.contains("<p")
        || lower.contains("<div")
        || lower.contains("<br")
        || lower.contains("<h1")
        || lower.contains("<h2")
        || lower.contains("<mbp:pagebreak")
        || lower.contains("<img")
}

fn has_img_with_src(html: &str) -> bool {
    static IMG_SRC_RE: OnceLock<Regex> = OnceLock::new();
    let re = IMG_SRC_RE.get_or_init(|| {
        Regex::new(r#"(?is)<img\b[^>]*\bsrc\s*=\s*(?:"[^"]+"|'[^']+'|[^\s>]+)"#).unwrap()
    });
    re.is_match(html)
}

fn strip_mobi_wrapper_tags(raw: &str) -> String {
    static XML_DECL_RE: OnceLock<Regex> = OnceLock::new();
    static DOCTYPE_RE: OnceLock<Regex> = OnceLock::new();
    static HEAD_RE: OnceLock<Regex> = OnceLock::new();
    static GUIDE_RE: OnceLock<Regex> = OnceLock::new();
    static HTML_TAG_RE: OnceLock<Regex> = OnceLock::new();
    static BODY_OPEN_RE: OnceLock<Regex> = OnceLock::new();
    static BODY_CLOSE_RE: OnceLock<Regex> = OnceLock::new();
    static ID_ATTR_RE: OnceLock<Regex> = OnceLock::new();
    static KPOS_SPAN_RE: OnceLock<Regex> = OnceLock::new();
    static MBP_WRAPPER_RE: OnceLock<Regex> = OnceLock::new();

    let xml_decl_re = XML_DECL_RE.get_or_init(|| Regex::new(r"(?is)<\?xml\b[^>]*\?>").unwrap());
    let doctype_re = DOCTYPE_RE.get_or_init(|| Regex::new(r"(?is)<!DOCTYPE[^>]*>").unwrap());
    let head_re = HEAD_RE.get_or_init(|| Regex::new(r"(?is)<head\b[^>]*>.*?</head>").unwrap());
    let guide_re = GUIDE_RE.get_or_init(|| Regex::new(r"(?is)<guide\b[^>]*>.*?</guide>").unwrap());
    let html_tag_re = HTML_TAG_RE.get_or_init(|| Regex::new(r"(?is)</?html\b[^>]*>").unwrap());
    let body_open_re = BODY_OPEN_RE.get_or_init(|| Regex::new(r"(?is)<body\b[^>]*>").unwrap());
    let body_close_re = BODY_CLOSE_RE.get_or_init(|| Regex::new(r"(?is)</body\s*>").unwrap());
    let id_attr_re = ID_ATTR_RE
        .get_or_init(|| Regex::new(r#"(?i)\bid\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))"#).unwrap());
    let kpos_span_re =
        KPOS_SPAN_RE.get_or_init(|| Regex::new(r#"(?is)<span\s+id="kpos-\d+"></span>"#).unwrap());
    let mbp_re = MBP_WRAPPER_RE.get_or_init(|| {
        Regex::new(r"(?is)</?mbp:(?:nu|frameset|section|slave-frame|master-frame)\b[^>]*>").unwrap()
    });

    // Strip document-level wrappers (`<?xml?>`, `<!DOCTYPE>`, `<head>`, `<guide>`, `<html>`,
    // `<body>`) WITHOUT discarding sibling documents or KF8 fragment HTML that follows
    // `</body></html>` in SKEL+FRAG `flow[0]` streams. Any synthetic `<span id="kpos-...">`
    // inside stripped `<head>`/`<guide>` blocks and any `id="..."` on `<body>` (including
    // `aid`-promoted anchors) are preserved intact.
    let no_xml = xml_decl_re.replace_all(raw, "");
    let no_doctype = doctype_re.replace_all(&no_xml, "");
    let no_head = head_re.replace_all(&no_doctype, |caps: &regex::Captures<'_>| {
        let mut preserved = String::new();
        for m in kpos_span_re.find_iter(&caps[0]) {
            preserved.push_str(m.as_str());
        }
        preserved
    });
    let no_guide = guide_re.replace_all(&no_head, |caps: &regex::Captures<'_>| {
        let mut preserved = String::new();
        for m in kpos_span_re.find_iter(&caps[0]) {
            preserved.push_str(m.as_str());
        }
        preserved
    });
    let no_html = html_tag_re.replace_all(&no_guide, "");

    let mut body_index = 0usize;
    let no_body_open = body_open_re.replace_all(&no_html, |caps: &regex::Captures<'_>| {
        let tag = &caps[0];
        let mut replacement = String::new();
        if body_index > 0 {
            replacement.push_str("<mbp:pagebreak/>");
        }
        body_index += 1;
        if let Some(id_val) = id_attr_re
            .captures(tag)
            .and_then(|c| c.get(1).or_else(|| c.get(2)).or_else(|| c.get(3)))
            .map(|m| decode_html_xml_entities(m.as_str()).trim().to_string())
            .filter(|v| !v.is_empty())
        {
            replacement.push_str(&format!("<span id=\"{}\"></span>", escape_xml(&id_val)));
        }
        replacement
    });
    let no_body = body_close_re.replace_all(&no_body_open, "");

    mbp_re.replace_all(&no_body, "").into_owned()
}

fn build_mobi_chapters(
    raw_text: &str,
    book_title: &str,
    image_store: &mut MobiImageStore<'_>,
    frag_offsets: &[usize],
) -> (Vec<Chapter>, Vec<TocEntry>) {
    if !looks_like_html(raw_text) {
        let normalized = raw_text.replace("\r\n", "\n").replace('\r', "\n");
        return convert_txt_body_to_chapters(&normalized, book_title);
    }

    static PAGEBREAK_RE: OnceLock<Regex> = OnceLock::new();
    let pb_re = PAGEBREAK_RE.get_or_init(|| {
        Regex::new(r"(?is)<mbp:pagebreak\b[^>]*(?:/>|>(?:\s*</mbp:pagebreak>)?)").unwrap()
    });

    let (prepared_html, aid_aliases) = prepare_mobi_internal_links(raw_text, frag_offsets);
    let normalized_html = prepared_html.replace("\r\n", "\n").replace('\r', "\n");
    let body_only = strip_mobi_wrapper_tags(&normalized_html);

    let mut cleaned_segments: Vec<String> = Vec::new();
    for segment in pb_re.split(&body_only) {
        let rewritten = rewrite_mobi_image_tags(segment, image_store);
        let cleaned = clean_html_with_ammonia(&rewritten);
        let has_text = !strip_tags_to_plain_text(&cleaned).is_empty();
        if has_text || has_img_with_src(&cleaned) {
            cleaned_segments.push(cleaned);
        }
    }

    let mut chapters: Vec<Chapter> = Vec::new();
    let mut toc: Vec<TocEntry> = Vec::new();
    let mut heading_counter = 0usize;

    if cleaned_segments.len() >= 2 {
        for (idx, cleaned) in cleaned_segments.iter().enumerate() {
            let chapter_num = idx + 1;
            let id = format!("ch{chapter_num:03}");
            let href = format!("{id}.xhtml");
            let mut ch_toc = Vec::new();
            let body_xhtml = normalize_html_fragment_to_xhtml(
                cleaned,
                &href,
                &mut ch_toc,
                &mut heading_counter,
                true,
            );
            let ch_title = ch_toc
                .first()
                .map(|t| t.title.clone())
                .unwrap_or_else(|| format!("Chapter {chapter_num}"));
            if ch_toc.is_empty() {
                toc.push(TocEntry { level: 1, title: ch_title.clone(), href: href.clone() });
            } else {
                toc.extend(ch_toc);
            }
            chapters.push(Chapter {
                id,
                href,
                title: ch_title,
                body_xhtml: if body_xhtml.trim().is_empty() {
                    "<p></p>\n".to_string()
                } else {
                    body_xhtml
                },
            });
        }
    } else if let Some(cleaned) = cleaned_segments.first() {
        let h1_offsets = find_top_level_h1_offsets(cleaned);
        let heading_offsets = if h1_offsets.len() >= 2 {
            h1_offsets
        } else {
            find_top_level_heading_offsets(cleaned, "h2")
        };

        if heading_offsets.len() >= 2 {
            let mut chapter_num = 0usize;
            let preamble = &cleaned[..heading_offsets[0]];
            if !strip_tags_to_plain_text(preamble).is_empty() || has_img_with_src(preamble) {
                chapter_num += 1;
                let id = format!("ch{chapter_num:03}");
                let href = format!("{id}.xhtml");
                let mut intro_toc = Vec::new();
                let body_xhtml = normalize_html_fragment_to_xhtml(
                    preamble,
                    &href,
                    &mut intro_toc,
                    &mut heading_counter,
                    false,
                );
                if intro_toc.is_empty() {
                    toc.push(TocEntry {
                        level: 1,
                        title: book_title.to_string(),
                        href: href.clone(),
                    });
                } else {
                    toc.extend(intro_toc);
                }
                chapters.push(Chapter { id, href, title: book_title.to_string(), body_xhtml });
            }

            for (idx, &start) in heading_offsets.iter().enumerate() {
                let end = heading_offsets.get(idx + 1).copied().unwrap_or(cleaned.len());
                let slice = &cleaned[start..end];
                chapter_num += 1;
                let id = format!("ch{chapter_num:03}");
                let href = format!("{id}.xhtml");
                let mut ch_toc = Vec::new();
                let body_xhtml = normalize_html_fragment_to_xhtml(
                    slice,
                    &href,
                    &mut ch_toc,
                    &mut heading_counter,
                    true,
                );
                let ch_title = ch_toc
                    .first()
                    .map(|t| t.title.clone())
                    .unwrap_or_else(|| format!("Chapter {chapter_num}"));
                if ch_toc.is_empty() {
                    toc.push(TocEntry { level: 1, title: ch_title.clone(), href: href.clone() });
                } else {
                    toc.extend(ch_toc);
                }
                chapters.push(Chapter { id, href, title: ch_title, body_xhtml });
            }
        } else {
            let mut ch_toc = Vec::new();
            let body_xhtml = normalize_html_fragment_to_xhtml(
                cleaned,
                "ch001.xhtml",
                &mut ch_toc,
                &mut heading_counter,
                false,
            );
            if ch_toc.is_empty() {
                toc.push(TocEntry {
                    level: 1,
                    title: book_title.to_string(),
                    href: "ch001.xhtml".to_string(),
                });
            } else {
                toc.extend(ch_toc);
            }
            chapters.push(Chapter {
                id: "ch001".to_string(),
                href: "ch001.xhtml".to_string(),
                title: book_title.to_string(),
                body_xhtml: if body_xhtml.trim().is_empty() {
                    "<p></p>\n".to_string()
                } else {
                    body_xhtml
                },
            });
        }
    }

    if chapters.is_empty() {
        chapters.push(Chapter {
            id: "ch001".to_string(),
            href: "ch001.xhtml".to_string(),
            title: book_title.to_string(),
            body_xhtml: format!("<h1>{}</h1>\n<p></p>\n", escape_xml(book_title)),
        });
        toc.push(TocEntry {
            level: 1,
            title: book_title.to_string(),
            href: "ch001.xhtml".to_string(),
        });
    }

    resolve_cross_chapter_links(&mut chapters, &aid_aliases);

    (chapters, toc)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::ImportableFormat;
    use crate::services::epub_packager::{decode_base64, package_bytes_to_epub_bytes};
    use epub::doc::EpubDoc;
    use std::io::Cursor;

    const TINY_PNG_B64: &str =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

    fn build_pdb(
        name: &str,
        db_type: &[u8; 4],
        db_creator: &[u8; 4],
        records: &[Vec<u8>],
    ) -> Vec<u8> {
        let mut header = vec![0u8; 78];
        let name_bytes = name.as_bytes();
        let copy_len = name_bytes.len().min(31);
        header[..copy_len].copy_from_slice(&name_bytes[..copy_len]);
        header[60..64].copy_from_slice(db_type);
        header[64..68].copy_from_slice(db_creator);
        header[76..78].copy_from_slice(&(records.len() as u16).to_be_bytes());

        let data_start = 78 + records.len() * 8;
        let mut offset = data_start;
        for (idx, rec) in records.iter().enumerate() {
            header.extend_from_slice(&(offset as u32).to_be_bytes());
            header.push(0); // attributes
            header.extend_from_slice(&[(idx >> 16) as u8, (idx >> 8) as u8, idx as u8]);
            offset += rec.len();
        }
        for rec in records {
            header.extend_from_slice(rec);
        }
        header
    }

    fn build_exth(entries: &[(u32, Vec<u8>)]) -> Vec<u8> {
        let mut body = Vec::new();
        for (rec_type, data) in entries {
            body.extend_from_slice(&rec_type.to_be_bytes());
            body.extend_from_slice(&((8 + data.len()) as u32).to_be_bytes());
            body.extend_from_slice(data);
        }
        let total_len = 12 + body.len();
        let mut out = Vec::with_capacity(total_len);
        out.extend_from_slice(b"EXTH");
        out.extend_from_slice(&(total_len as u32).to_be_bytes());
        out.extend_from_slice(&(entries.len() as u32).to_be_bytes());
        out.extend_from_slice(&body);
        out
    }

    #[allow(clippy::too_many_arguments)]
    fn build_mobi_rec0(
        compression: u16,
        encryption_type: u16,
        text_length: u32,
        text_record_count: u16,
        text_encoding: u32,
        file_version: u32,
        first_image_index: u32,
        huff_offset: u32,
        huff_count: u32,
        extra_data_flags: u32,
        full_name: &str,
        exth_entries: &[(u32, Vec<u8>)],
    ) -> Vec<u8> {
        let mobi_header_len: usize = 232;
        let mut rec0 = vec![0u8; 16 + mobi_header_len];

        // PalmDOC header (0..16)
        rec0[0..2].copy_from_slice(&compression.to_be_bytes());
        rec0[4..8].copy_from_slice(&text_length.to_be_bytes());
        rec0[8..10].copy_from_slice(&text_record_count.to_be_bytes());
        rec0[10..12].copy_from_slice(&4096u16.to_be_bytes());
        rec0[12..14].copy_from_slice(&encryption_type.to_be_bytes());

        // MOBI header (16..16+232)
        rec0[16..20].copy_from_slice(b"MOBI");
        rec0[20..24].copy_from_slice(&(mobi_header_len as u32).to_be_bytes());
        rec0[28..32].copy_from_slice(&text_encoding.to_be_bytes());
        rec0[36..40].copy_from_slice(&file_version.to_be_bytes());
        rec0[92..96].copy_from_slice(&0x0000_0009u32.to_be_bytes()); // en
        rec0[108..112].copy_from_slice(&first_image_index.to_be_bytes());
        rec0[112..116].copy_from_slice(&huff_offset.to_be_bytes());
        rec0[116..120].copy_from_slice(&huff_count.to_be_bytes());
        rec0[240..244].copy_from_slice(&extra_data_flags.to_be_bytes());

        if !exth_entries.is_empty() {
            rec0[128..132].copy_from_slice(&0x40u32.to_be_bytes());
            let exth = build_exth(exth_entries);
            rec0.extend_from_slice(&exth);
        }

        let name_offset = rec0.len() as u32;
        let name_bytes = full_name.as_bytes();
        rec0.extend_from_slice(name_bytes);
        rec0[84..88].copy_from_slice(&name_offset.to_be_bytes());
        rec0[88..92].copy_from_slice(&(name_bytes.len() as u32).to_be_bytes());

        rec0
    }

    #[test]
    fn rejects_drm_protected_mobi_with_typed_drm_error() {
        let rec0 = build_mobi_rec0(
            COMPRESSION_NONE,
            2, // Mobipocket DRM
            10,
            1,
            65001,
            6,
            NO_INDEX,
            NO_INDEX,
            0,
            0,
            "Locked Book",
            &[],
        );
        let pdb = build_pdb("Locked", b"BOOK", b"MOBI", &[rec0, b"encrypted!".to_vec()]);
        let err = convert_mobi_bytes(&pdb, "Locked").expect_err("must reject DRM");
        assert!(matches!(err, AppError::DrmProtected(_)), "expected DrmProtected, got {err:?}");
    }

    #[test]
    fn rejects_drm_protected_kf8_in_combo_mobi() {
        let kf8_rec0 = build_mobi_rec0(
            COMPRESSION_NONE,
            2, // Encrypted KF8 section
            10,
            1,
            65001,
            8,
            NO_INDEX,
            NO_INDEX,
            0,
            0,
            "Combo Book",
            &[],
        );
        let primary_rec0 = build_mobi_rec0(
            COMPRESSION_NONE,
            0,
            10,
            1,
            65001,
            6,
            NO_INDEX,
            NO_INDEX,
            0,
            0,
            "Combo Book",
            &[(121, 2u32.to_be_bytes().to_vec())],
        );
        let pdb = build_pdb(
            "Combo",
            b"BOOK",
            b"MOBI",
            &[
                primary_rec0,
                b"<p>hi</p>".to_vec(),
                b"BOUNDARY".to_vec(),
                kf8_rec0,
                b"<p>kf8</p>".to_vec(),
            ],
        );
        let err = convert_mobi_bytes(&pdb, "Combo").expect_err("must reject DRM in KF8");
        assert!(matches!(err, AppError::DrmProtected(_)), "expected DrmProtected, got {err:?}");
    }

    #[test]
    fn decompresses_palmdoc_lz77_literals_spaces_and_backreferences() {
        // Encodes: "hello hello world"
        // "hello" (5 literals), 0xC0 | ('h'^0x80) -> " h", back-ref dist=6 len=4 ("ello"),
        // 0xC0 | ('w'^0x80) -> " w", "orld"
        let mut encoded = Vec::new();
        encoded.extend_from_slice(b"hello");
        encoded.push(b'h' ^ 0x80); // " h"
        let pair: u16 = 0x8000 | (6 << 3) | (4 - 3);
        encoded.extend_from_slice(&pair.to_be_bytes()); // "ello"
        encoded.push(b'w' ^ 0x80); // " w"
        encoded.extend_from_slice(b"orld");

        let mut out = Vec::new();
        decompress_palmdoc_lz77(&encoded, &mut out).unwrap();
        assert_eq!(String::from_utf8(out).unwrap(), "hello hello world");
    }

    #[test]
    fn decompresses_huffcdic_including_short_long_and_recursive_entries() {
        // Construct a minimal valid HUFF + CDIC table with 3 phrases:
        // - dict[0] = terminal "AB" -> 1-bit code `1`
        // - dict[1] = terminal "CD" -> 2-bit code `01`
        // - dict[2] = non-terminal referencing dict[0] + dict[1] (bits `101`, len 3 -> byte 0xA0)
        //   Wait: non-terminal unpacks whole bytes (`bits_left = slice.len() * 8`), so make
        //   dict[2] = 1 byte of 8 bits: `1` (AB) + `1` (AB) + `01` (CD) + `01` (CD) + `1` (AB) + `1` (AB) = `11010111` = 0xD7 -> "ABABCDCDABAB"!
        //   Assign dict[2] a 9-bit code `000000001` (codelen = 9, term = false in dict1!)
        //   so we exercise BOTH `term == true`, `term == false` (>8 bits), AND recursive CDIC expansion!
        let mut huff = vec![0u8; 24 + 256 * 4 + 64 * 4];
        huff[0..4].copy_from_slice(b"HUFF");
        huff[4..8].copy_from_slice(&24u32.to_be_bytes());
        let cache_off: usize = 24;
        let base_off: usize = 24 + 256 * 4;
        huff[8..12].copy_from_slice(&(cache_off as u32).to_be_bytes());
        huff[12..16].copy_from_slice(&(base_off as u32).to_be_bytes());

        // dict1 entries:
        for i in 0..256usize {
            let val: u32 = if i >= 0x80 {
                // top bit `1`: codelen=1, term=0x80, maxcode_raw=1 (r = 1 - 1 = 0)
                (1u32 << 8) | 0x80 | 1
            } else if i >= 0x40 {
                // top bits `01`: codelen=2, term=0x80, maxcode_raw=2 (r = 2 - 1 = 1)
                (2u32 << 8) | 0x80 | 2
            } else {
                // top bits `00`: non-terminal in dict1, start probing at codelen=9
                9
            };
            huff[cache_off + i * 4..cache_off + (i + 1) * 4].copy_from_slice(&val.to_be_bytes());
        }

        // dict2 (mincode_raw, maxcode_raw) for len = 1..=32:
        // len 1: min=1, max=1
        // len 2: min=1, max=2
        // len 9: min=1 (code 0x001), max=3 (r = 3 - 1 = 2)
        let set_dict2 = |buf: &mut [u8], len: usize, min_raw: u32, max_raw: u32| {
            let idx = (len - 1) * 2;
            buf[base_off + idx * 4..base_off + idx * 4 + 4].copy_from_slice(&min_raw.to_be_bytes());
            buf[base_off + (idx + 1) * 4..base_off + (idx + 1) * 4 + 4]
                .copy_from_slice(&max_raw.to_be_bytes());
        };
        set_dict2(&mut huff, 1, 1, 1);
        set_dict2(&mut huff, 2, 1, 2);
        for l in 3..=8 {
            set_dict2(&mut huff, l, 1 << l, (1 << l) + 1);
        }
        set_dict2(&mut huff, 9, 1, 3);

        // Build CDIC record with 3 entries
        let phrases: &[(&[u8], bool)] = &[
            (b"AB", true),
            (b"CD", true),
            (&[0xD7u8], false), // 11 01 01 11 => AB AB CD CD AB AB
        ];
        let mut cdic = vec![0u8; 16 + phrases.len() * 2];
        cdic[0..4].copy_from_slice(b"CDIC");
        cdic[4..8].copy_from_slice(&16u32.to_be_bytes());
        cdic[8..12].copy_from_slice(&(phrases.len() as u32).to_be_bytes());
        cdic[12..16].copy_from_slice(&4u32.to_be_bytes()); // bits = 4 -> up to 16 entries
        for (i, (bytes, is_term)) in phrases.iter().enumerate() {
            let rel = (cdic.len() - 16) as u16;
            cdic[16 + i * 2..16 + i * 2 + 2].copy_from_slice(&rel.to_be_bytes());
            let blen: u16 = (bytes.len() as u16) | if *is_term { 0x8000 } else { 0 };
            cdic.extend_from_slice(&blen.to_be_bytes());
            cdic.extend_from_slice(bytes);
        }

        let decoder = HuffCdicDecoder::from_records(&huff, &[&cdic]).unwrap();
        // Bitstream:
        // dict[0] (`1`, 1b) + dict[1] (`01`, 2b) + dict[2] (`000000001`, 9b) + dict[0] (`1`, 1b) + dict[1] (`01`, 2b) + dict[0] (`1`, 1b)
        // Total = 16 bits: `1010_0000_0001_1011` = [0xA0, 0x1B]
        let mut out = Vec::new();
        decoder.decompress(&[0xA0, 0x1B], &mut out).unwrap();
        assert_eq!(String::from_utf8(out).unwrap(), "ABCDABABCDCDABABABCDAB");
    }

    #[test]
    fn converts_mobi_with_exth_cover_recindex_images_and_pagebreaks_to_epub3() {
        let html = concat!(
            "<html><body>",
            "<h1>Prologue</h1><p>Before the journey.</p>",
            "<img recindex=\"00001\" alt=\"Cover art\"/>",
            "<mbp:pagebreak/>",
            "<h1>Chapter One</h1><p>The road begins &amp; continues.</p>",
            "</body></html>"
        );
        let png_bytes = decode_base64(TINY_PNG_B64).unwrap();
        let exth = vec![
            (100, b"Frank Herbert".to_vec()),
            (103, b"<p>Desert planet saga.</p>".to_vec()),
            (104, b"978-0-441-17271-9".to_vec()),
            (201, 0u32.to_be_bytes().to_vec()), // cover at first_image_index + 0
            (503, b"Dune".to_vec()),
            (524, b"en".to_vec()),
        ];
        // Record 0 = header, Record 1 = HTML text, Record 2 = PNG image (first_image_index = 2)
        let rec0 = build_mobi_rec0(
            COMPRESSION_NONE,
            0,
            html.len() as u32,
            1,
            65001,
            6,
            2,
            NO_INDEX,
            0,
            0,
            "Dune Old Title",
            &exth,
        );
        let pdb = build_pdb("Dune", b"BOOK", b"MOBI", &[rec0, html.as_bytes().to_vec(), png_bytes]);

        let epub_bytes =
            package_bytes_to_epub_bytes(&pdb, ImportableFormat::Mobi, "fallback", None).unwrap();
        let mut doc = EpubDoc::from_reader(Cursor::new(epub_bytes)).expect("valid epub");

        assert_eq!(doc.mdata("title").unwrap().value, "Dune");
        assert_eq!(doc.mdata("creator").unwrap().value, "Frank Herbert");
        assert_eq!(doc.mdata("language").unwrap().value, "en");
        assert_eq!(doc.spine.len(), 2);
        assert_eq!(doc.toc[0].label, "Prologue");
        assert_eq!(doc.toc[1].label, "Chapter One");

        let (ch1, _) = doc.get_current_str().unwrap();
        assert!(ch1.contains("images/img-001.png"));
        assert!(ch1.contains("Before the journey."));

        doc.go_next();
        let (ch2, _) = doc.get_current_str().unwrap();
        assert!(ch2.contains("The road begins &amp; continues."));

        let (cover, mime) = doc.get_cover().expect("cover extracted from EXTH 201");
        assert_eq!(mime, "image/png");
        assert!(!cover.is_empty());
    }

    #[test]
    fn converts_kf8_azw3_with_kindle_embed_images_and_trailing_data_flags() {
        let html = "<html><body><h1>KF8 Start</h1><p>Graphic:</p><img src=\"kindle:embed:0001?mime=image/png\" alt=\"Icon\"/></body></html>";
        let png_bytes = decode_base64(TINY_PNG_B64).unwrap();

        // Append a multibyte trailing byte (extra_data_flags = 1 -> 0x00 means strip 1 byte)
        // plus a bit-1 trailing entry of length 3 (`[0xAA, 0xBB, 0x83]`, VWI 0x83 = 3 bytes).
        let mut text_rec = html.as_bytes().to_vec();
        text_rec.push(0x00); // bit 0: 0 overlap + 1 = 1 byte
        text_rec.extend_from_slice(&[0xAA, 0xBB, 0x83]); // bit 1: 3 bytes

        let rec0 = build_mobi_rec0(
            COMPRESSION_NONE,
            0,
            html.len() as u32,
            1,
            65001,
            8,
            2,
            NO_INDEX,
            0,
            0x03, // bits 0 and 1
            "AZW3 Sample",
            &[(524, b"es".to_vec())],
        );
        let pdb = build_pdb("AZW3", b"BOOK", b"MOBI", &[rec0, text_rec, png_bytes]);

        let converted = convert_mobi_bytes(&pdb, "fallback").unwrap();
        assert_eq!(converted.metadata.title, "AZW3 Sample");
        assert_eq!(converted.metadata.language, "es");
        assert!(converted.chapters[0].body_xhtml.contains("images/img-001.png"));
        assert!(!converted.chapters[0].body_xhtml.contains("kindle:embed"));
        assert_eq!(converted.assets.len(), 1);
    }

    fn build_kf8_frag_indx(offsets: &[usize]) -> (Vec<u8>, Vec<u8>) {
        // Primary INDX record pointing to 1 secondary INDX record.
        let mut primary = vec![0u8; 64];
        primary[0..4].copy_from_slice(b"INDX");
        primary[4..8].copy_from_slice(&64u32.to_be_bytes());
        primary[24..28].copy_from_slice(&1u32.to_be_bytes()); // index_count = 1
        primary[36..40].copy_from_slice(&(offsets.len() as u32).to_be_bytes());

        // Secondary INDX record with IDXT table of 10-digit ASCII byte offsets.
        let mut sec = vec![0u8; 64];
        sec[0..4].copy_from_slice(b"INDX");
        sec[4..8].copy_from_slice(&64u32.to_be_bytes());
        sec[24..28].copy_from_slice(&(offsets.len() as u32).to_be_bytes());

        let mut entry_positions = Vec::new();
        for &off in offsets {
            let entry_pos = sec.len() as u16;
            entry_positions.push(entry_pos);
            let label = format!("{off:010}");
            sec.push(label.len() as u8);
            sec.extend_from_slice(label.as_bytes());
        }
        let idxt_start = sec.len() as u32;
        sec[20..24].copy_from_slice(&idxt_start.to_be_bytes());
        sec.extend_from_slice(b"IDXT");
        for pos in entry_positions {
            sec.extend_from_slice(&pos.to_be_bytes());
        }
        (primary, sec)
    }

    #[test]
    fn resolves_mobi_filepos_toc_and_footnotes_across_chapters() {
        let prefix = "<html><body><h1>Contents</h1><p><a filepos=\"";
        let mid = "\">Go to Chapter 2</a> and <a filepos=\"";
        let after_links = "\">[1]</a></p><mbp:pagebreak/>";
        let ch2 = "<h1>Chapter Two</h1><p>Body text.</p><mbp:pagebreak/>";
        let ch3 = "<h1>Notes</h1><p>Footnote one explanation.</p></body></html>";

        // Compute exact byte offsets with 10-digit zero-padded filepos values.
        let ch2_offset = prefix.len() + 10 + mid.len() + 10 + after_links.len();
        let ch3_offset = ch2_offset + ch2.len();
        let html = format!("{prefix}{ch2_offset:010}{mid}{ch3_offset:010}{after_links}{ch2}{ch3}");

        let rec0 = build_mobi_rec0(
            COMPRESSION_NONE,
            0,
            html.len() as u32,
            1,
            65001,
            6,
            NO_INDEX,
            NO_INDEX,
            0,
            0,
            "Linked MOBI",
            &[],
        );
        let pdb = build_pdb("LinkedMOBI", b"BOOK", b"MOBI", &[rec0, html.as_bytes().to_vec()]);
        let converted = convert_mobi_bytes(&pdb, "fallback").unwrap();

        assert_eq!(converted.chapters.len(), 3);
        let ch1_html = &converted.chapters[0].body_xhtml;
        let ch2_html = &converted.chapters[1].body_xhtml;
        let ch3_html = &converted.chapters[2].body_xhtml;

        assert!(
            ch1_html.contains(&format!("href=\"ch002.xhtml#kpos-{ch2_offset}\"")),
            "expected cross-chapter ch2 link in ch1, got: {ch1_html}"
        );
        assert!(
            ch1_html.contains(&format!("href=\"ch003.xhtml#kpos-{ch3_offset}\"")),
            "expected cross-chapter footnote link in ch1, got: {ch1_html}"
        );
        assert!(ch2_html.contains(&format!("id=\"kpos-{ch2_offset}\"")));
        assert!(ch3_html.contains(&format!("id=\"kpos-{ch3_offset}\"")));
    }

    #[test]
    fn resolves_kf8_kindle_pos_fid_via_aid_and_via_frag_indx_table() {
        // Case A: Direct `aid` + `id` resolution across chapters without FRAG table.
        let html_aid = concat!(
            "<html><body>",
            "<h1>TOC</h1>",
            "<p><a href=\"kindle:pos:fid:0002:off:0000000000\">Chapter 2</a></p>",
            "<p><a href=\"kindle:pos:fid:000A:off:0000000000\">Note A</a></p>",
            "<mbp:pagebreak/>",
            "<h1 aid=\"0002\">Second Chapter</h1><p>Content here.</p>",
            "<mbp:pagebreak/>",
            "<h1>Endnotes</h1><p id=\"fn-alpha\" aid=\"000A\">Detailed footnote.</p>",
            "</body></html>"
        );
        let rec0_aid = build_mobi_rec0(
            COMPRESSION_NONE,
            0,
            html_aid.len() as u32,
            1,
            65001,
            8,
            NO_INDEX,
            NO_INDEX,
            0,
            0,
            "KF8 AID Links",
            &[],
        );
        let pdb_aid =
            build_pdb("KF8AID", b"BOOK", b"MOBI", &[rec0_aid, html_aid.as_bytes().to_vec()]);
        let conv_aid = convert_mobi_bytes(&pdb_aid, "fallback").unwrap();

        assert_eq!(conv_aid.chapters.len(), 3);
        assert!(
            conv_aid.chapters[0].body_xhtml.contains("href=\"ch002.xhtml#aid-0002\""),
            "ch1 must link to ch2 aid anchor: {}",
            conv_aid.chapters[0].body_xhtml
        );
        assert!(
            conv_aid.chapters[0].body_xhtml.contains("href=\"ch003.xhtml#fn-alpha\""),
            "ch1 must link to ch3 existing id via aid alias: {}",
            conv_aid.chapters[0].body_xhtml
        );
        assert!(conv_aid.chapters[1].body_xhtml.contains("id=\"aid-0002\""));
        assert!(conv_aid.chapters[2].body_xhtml.contains("id=\"fn-alpha\""));

        // Case B: Binary KF8 FRAG INDX table with non-zero `:off:` offset.
        let ch1_part = "<html><body><h1>Index</h1><p><a href=\"kindle:pos:fid:0001:off:0000000005\">Jump</a></p><mbp:pagebreak/>";
        let ch2_part = "<h1>Target</h1><p>Landed here.</p></body></html>";
        let html_frag = format!("{ch1_part}{ch2_part}");
        let frag0 = 0usize;
        let frag1 = ch1_part.len() - 5; // frag1 + off(5) == ch1_part.len() (start of ch2)
        let (frag_primary, frag_sec) = build_kf8_frag_indx(&[frag0, frag1]);

        let mut rec0_frag = vec![0u8; 16 + 248];
        rec0_frag[0..2].copy_from_slice(&COMPRESSION_NONE.to_be_bytes());
        rec0_frag[4..8].copy_from_slice(&(html_frag.len() as u32).to_be_bytes());
        rec0_frag[8..10].copy_from_slice(&1u16.to_be_bytes());
        rec0_frag[16..20].copy_from_slice(b"MOBI");
        rec0_frag[20..24].copy_from_slice(&248u32.to_be_bytes());
        rec0_frag[28..32].copy_from_slice(&65001u32.to_be_bytes());
        rec0_frag[36..40].copy_from_slice(&8u32.to_be_bytes());
        rec0_frag[108..112].copy_from_slice(&NO_INDEX.to_be_bytes());
        rec0_frag[112..116].copy_from_slice(&NO_INDEX.to_be_bytes());
        rec0_frag[192..196].copy_from_slice(&NO_INDEX.to_be_bytes());
        rec0_frag[248..252].copy_from_slice(&2u32.to_be_bytes()); // frag_index = record 2

        let pdb_frag = build_pdb(
            "KF8FRAG",
            b"BOOK",
            b"MOBI",
            &[rec0_frag, html_frag.as_bytes().to_vec(), frag_primary, frag_sec],
        );
        let conv_frag = convert_mobi_bytes(&pdb_frag, "fallback").unwrap();
        let expected_pos = frag1 + 5;
        assert_eq!(conv_frag.chapters.len(), 2);
        assert!(
            conv_frag.chapters[0]
                .body_xhtml
                .contains(&format!("href=\"ch002.xhtml#kpos-{expected_pos}\"")),
            "FRAG link must resolve to ch002.xhtml#kpos-{expected_pos}: {}",
            conv_frag.chapters[0].body_xhtml
        );
        assert!(conv_frag.chapters[1].body_xhtml.contains(&format!("id=\"kpos-{expected_pos}\"")));
    }

    #[test]
    fn extracts_series_from_mobi_exth_and_title_patterns_into_epub3_opf() {
        // 1. Series from title pattern: "Dune Messiah (Dune Chronicles, Book 2)"
        let html = "<html><body><h1>One</h1><p>Desert winds.</p></body></html>";
        let rec0 = build_mobi_rec0(
            COMPRESSION_NONE,
            0,
            html.len() as u32,
            1,
            65001,
            6,
            NO_INDEX,
            NO_INDEX,
            0,
            0,
            "Dune Messiah (Dune Chronicles, Book 2)",
            &[(100, b"Frank Herbert".to_vec())],
        );
        let pdb = build_pdb("DuneMessiah", b"BOOK", b"MOBI", &[rec0, html.as_bytes().to_vec()]);
        let epub_bytes =
            package_bytes_to_epub_bytes(&pdb, ImportableFormat::Mobi, "fallback", None).unwrap();
        let meta = crate::services::book_metadata::extract_epub_metadata_from_bytes(&epub_bytes)
            .expect("extract epub meta");
        assert_eq!(meta.series.as_deref(), Some("Dune Chronicles"));
        assert_eq!(meta.series_index.as_deref(), Some("2"));
        assert!(meta.tags.iter().any(|t| t == "Dune Chronicles #2"));

        // 2. Series from EXTH 105 explicit `series:` tag
        let rec0_exth = build_mobi_rec0(
            COMPRESSION_NONE,
            0,
            html.len() as u32,
            1,
            65001,
            6,
            NO_INDEX,
            NO_INDEX,
            0,
            0,
            "Foundation",
            &[(105, b"series: Foundation Cycle #01".to_vec())],
        );
        let pdb_exth =
            build_pdb("Foundation", b"BOOK", b"MOBI", &[rec0_exth, html.as_bytes().to_vec()]);
        let conv_exth = convert_mobi_bytes(&pdb_exth, "fallback").unwrap();
        assert_eq!(conv_exth.metadata.series.as_deref(), Some("Foundation Cycle"));
        assert_eq!(conv_exth.metadata.series_index.as_deref(), Some("1"));
    }

    #[test]
    fn converts_kf8_multi_body_with_empty_cover_and_skel_frag_preserving_links() {
        // Case A: Concatenated multi-<body> KF8 starting with an empty coverpage <body>,
        // followed by chapter <body> blocks and cross-chapter `aid` links.
        let html_concat = concat!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
            "<html><head><title>Cover</title></head>",
            "<body class=\"x-ebookmaker-coverpage\" aid=\"0\">\n  </body></html>",
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
            "<html><head><title>TOC</title></head>",
            "<body aid=\"0001\"><h2>Contents</h2>",
            "<p><a href=\"kindle:pos:fid:0002:off:0000000000\">Chapter I</a></p>",
            "<p><a href=\"kindle:pos:fid:0003:off:0000000000\">Chapter II</a></p>",
            "</body></html>",
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
            "<html><head><title>Ch 1</title></head>",
            "<body aid=\"0002\"><h2>Chapter I</h2><p>It is a truth universally acknowledged.</p></body></html>",
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
            "<html><head><title>Ch 2</title></head>",
            "<body aid=\"0003\"><h2>Chapter II</h2><p>Mr. Bennet was among the earliest.</p></body></html>"
        );
        let rec0_concat = build_mobi_rec0(
            COMPRESSION_NONE,
            0,
            html_concat.len() as u32,
            1,
            65001,
            8,
            NO_INDEX,
            NO_INDEX,
            0,
            0,
            "Multi Body Concat",
            &[],
        );
        let pdb_concat = build_pdb(
            "MultiBody",
            b"BOOK",
            b"MOBI",
            &[rec0_concat, html_concat.as_bytes().to_vec()],
        );
        let conv_concat = convert_mobi_bytes(&pdb_concat, "fallback").unwrap();

        assert_eq!(conv_concat.chapters.len(), 3, "empty cover skipped, 3 real chapters kept");
        assert_eq!(conv_concat.chapters[0].title, "Contents");
        assert_eq!(conv_concat.chapters[1].title, "Chapter I");
        assert_eq!(conv_concat.chapters[2].title, "Chapter II");
        assert!(conv_concat.chapters[1].body_xhtml.contains("universally acknowledged"));
        assert!(conv_concat.chapters[2].body_xhtml.contains("Mr. Bennet"));
        assert!(
            conv_concat.chapters[0].body_xhtml.contains("href=\"ch002.xhtml#aid-0002\""),
            "link to ch2 body aid must resolve: {}",
            conv_concat.chapters[0].body_xhtml
        );
        assert!(
            conv_concat.chapters[0].body_xhtml.contains("href=\"ch003.xhtml#aid-0003\""),
            "link to ch3 body aid must resolve: {}",
            conv_concat.chapters[0].body_xhtml
        );
        assert!(conv_concat.chapters.iter().all(|c| !c.body_xhtml.contains("kindle:pos")));

        // Case B: Real Calibre/Gutenberg KF8 SKEL+FRAG layout where each <body></body></html>
        // skeleton is empty and chapter HTML follows immediately after </html>, with FRAG INDX offsets.
        let cover_skel = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html><head><title>Cover</title></head><body class=\"x-ebookmaker-coverpage\" aid=\"0\">\n  </body></html>\n<div><img src=\"kindle:flow:0004?mime=image/svg+xml\"/></div>\n";
        let toc_skel = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html><head><title>TOC</title></head><body aid=\"10\">\n</body></html>\n<h2>Table of Contents</h2><p><a href=\"kindle:pos:fid:0001:off:0000000004\">Chapter I</a></p>\n";
        let ch1_skel = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html><head><title>Ch1</title></head><body aid=\"20\">\n</body></html>\n";
        let ch1_frag = "<h2>Chapter I.</h2><p>Opening paragraph of chapter one.</p>\n";
        let ch2_skel = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><html><head><title>Ch2</title></head><body aid=\"30\">\n</body></html>\n";
        let ch2_frag = "<h2>Chapter II.</h2><p>Opening paragraph of chapter two.</p>\n";

        let html_skel = format!("{cover_skel}{toc_skel}{ch1_skel}{ch1_frag}{ch2_skel}{ch2_frag}");
        let frag0 = cover_skel.len();
        let frag1 = cover_skel.len() + toc_skel.len() + ch1_skel.len() - 4; // frag1 + 4 == start of ch1_frag
        let (frag_primary, frag_sec) = build_kf8_frag_indx(&[frag0, frag1]);

        let mut rec0_skel = vec![0u8; 16 + 248];
        rec0_skel[0..2].copy_from_slice(&COMPRESSION_NONE.to_be_bytes());
        rec0_skel[4..8].copy_from_slice(&(html_skel.len() as u32).to_be_bytes());
        rec0_skel[8..10].copy_from_slice(&1u16.to_be_bytes());
        rec0_skel[16..20].copy_from_slice(b"MOBI");
        rec0_skel[20..24].copy_from_slice(&248u32.to_be_bytes());
        rec0_skel[28..32].copy_from_slice(&65001u32.to_be_bytes());
        rec0_skel[36..40].copy_from_slice(&8u32.to_be_bytes());
        rec0_skel[108..112].copy_from_slice(&NO_INDEX.to_be_bytes());
        rec0_skel[112..116].copy_from_slice(&NO_INDEX.to_be_bytes());
        rec0_skel[192..196].copy_from_slice(&NO_INDEX.to_be_bytes());
        rec0_skel[248..252].copy_from_slice(&2u32.to_be_bytes());

        let pdb_skel = build_pdb(
            "KF8SkelFrag",
            b"BOOK",
            b"MOBI",
            &[rec0_skel, html_skel.as_bytes().to_vec(), frag_primary, frag_sec],
        );
        let conv_skel = convert_mobi_bytes(&pdb_skel, "fallback").unwrap();

        assert_eq!(conv_skel.chapters.len(), 3);
        assert_eq!(conv_skel.chapters[0].title, "Table of Contents");
        assert_eq!(conv_skel.chapters[1].title, "Chapter I.");
        assert_eq!(conv_skel.chapters[2].title, "Chapter II.");
        let expected_pos = frag1 + 4;
        assert!(
            conv_skel.chapters[0]
                .body_xhtml
                .contains(&format!("href=\"ch002.xhtml#kpos-{expected_pos}\"")),
            "expected resolved FRAG link to ch002, got: {}",
            conv_skel.chapters[0].body_xhtml
        );
        assert!(conv_skel.chapters[1].body_xhtml.contains(&format!("id=\"kpos-{expected_pos}\"")));
        assert!(conv_skel.chapters[2].body_xhtml.contains("Opening paragraph of chapter two."));
        assert!(conv_skel.chapters.iter().all(|c| !c.body_xhtml.contains("kindle:pos")));
    }

    #[test]
    fn splits_single_body_kf8_on_h2_when_no_pagebreaks_and_single_h1() {
        let html = concat!(
            "<html><head><title>Cover</title></head><body class=\"cover\"></body></html>",
            "<html><head><title>Novel</title></head><body>",
            "<h1>Pride and Prejudice</h1><p>By Jane Austen</p>",
            "<h2>Chapter I</h2><p>First chapter text.</p>",
            "<h2>Chapter II</h2><p>Second chapter text.</p>",
            "<h2>Chapter III</h2><p>Third chapter text.</p>",
            "</body></html>"
        );
        let rec0 = build_mobi_rec0(
            COMPRESSION_NONE,
            0,
            html.len() as u32,
            1,
            65001,
            8,
            NO_INDEX,
            NO_INDEX,
            0,
            0,
            "H2 Split Novel",
            &[],
        );
        let pdb = build_pdb("H2Split", b"BOOK", b"MOBI", &[rec0, html.as_bytes().to_vec()]);
        let conv = convert_mobi_bytes(&pdb, "fallback").unwrap();

        assert_eq!(conv.chapters.len(), 4, "preamble + 3 h2 chapters");
        assert_eq!(conv.chapters[1].title, "Chapter I");
        assert_eq!(conv.chapters[2].title, "Chapter II");
        assert_eq!(conv.chapters[3].title, "Chapter III");
        assert!(conv.chapters[3].body_xhtml.contains("Third chapter text."));
    }
}
