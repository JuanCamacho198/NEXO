//! Lightweight pure-Rust MP4/M4B chapter parser supporting both Nero chapters
//! (`moov -> udta -> chpl`) and QuickTime chapter tracks (`tref -> chap`).
//!
//! Uses `Seek` over top-level and nested ISO BMFF boxes so multi-GB `.m4b` files
//! (even when `moov` sits after `mdat`) are parsed in O(boxes) without loading
//! audio payloads into memory. Corrupted, truncated, or chapterless files
//! degrade safely to an empty chapter list.

use std::fs::File;
use std::io::{BufReader, Cursor, Read, Seek, SeekFrom};
use std::path::Path;

const MAX_CHPL_BYTES: u64 = 4 * 1024 * 1024;
const MAX_MVHD_BYTES: u64 = 128;
const MAX_STBL_BOX_BYTES: u64 = 4 * 1024 * 1024;
const MAX_CHAPTER_SAMPLE_BYTES: usize = 64 * 1024;
const MAX_QT_CHAPTERS: usize = 10_000;
const MAX_CHILD_BOXES: usize = 256;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct M4bChapter {
    pub title: String,
    pub start_ms: u64,
    pub end_ms: u64,
}

impl M4bChapter {
    pub fn duration_ms(&self) -> u64 {
        self.end_ms.saturating_sub(self.start_ms)
    }
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Mp4ChapterInfo {
    pub chapters: Vec<M4bChapter>,
    pub total_duration_ms: Option<u64>,
}

#[derive(Debug, Clone, Copy)]
struct BoxHeader {
    box_type: [u8; 4],
    payload_start: u64,
    box_end: u64,
}

fn read_box_header<R: Read + Seek>(
    reader: &mut R,
    offset: u64,
    container_end: u64,
) -> Option<BoxHeader> {
    if offset.checked_add(8)? > container_end {
        return None;
    }
    reader.seek(SeekFrom::Start(offset)).ok()?;
    let mut header = [0u8; 8];
    reader.read_exact(&mut header).ok()?;

    let size32 = u32::from_be_bytes([header[0], header[1], header[2], header[3]]) as u64;
    let box_type = [header[4], header[5], header[6], header[7]];

    let (header_len, total_size) = match size32 {
        0 => (8u64, container_end.checked_sub(offset)?),
        1 => {
            if offset.checked_add(16)? > container_end {
                return None;
            }
            let mut ext = [0u8; 8];
            reader.read_exact(&mut ext).ok()?;
            let size64 = u64::from_be_bytes(ext);
            if size64 < 16 {
                return None;
            }
            (16u64, size64)
        }
        s if s >= 8 => (8u64, s),
        _ => return None,
    };

    let payload_start = offset.checked_add(header_len)?;
    let box_end = offset.checked_add(total_size)?.min(container_end);
    if box_end < payload_start {
        return None;
    }

    Some(BoxHeader { box_type, payload_start, box_end })
}

fn find_child_box<R: Read + Seek>(
    reader: &mut R,
    start: u64,
    end: u64,
    target: &[u8; 4],
) -> Option<BoxHeader> {
    let mut cursor = start;
    while cursor < end {
        let header = read_box_header(reader, cursor, end)?;
        if &header.box_type == target {
            return Some(header);
        }
        if header.box_end <= cursor {
            break;
        }
        cursor = header.box_end;
    }
    None
}

fn find_all_child_boxes<R: Read + Seek>(
    reader: &mut R,
    start: u64,
    end: u64,
    target: &[u8; 4],
) -> Vec<BoxHeader> {
    let mut results = Vec::new();
    let mut cursor = start;
    while cursor < end && results.len() < MAX_CHILD_BOXES {
        let Some(header) = read_box_header(reader, cursor, end) else {
            break;
        };
        if &header.box_type == target {
            results.push(header);
        }
        if header.box_end <= cursor {
            break;
        }
        cursor = header.box_end;
    }
    results
}

fn read_box_payload<R: Read + Seek>(
    reader: &mut R,
    header: BoxHeader,
    max_bytes: u64,
) -> Option<Vec<u8>> {
    let payload_len = header.box_end.saturating_sub(header.payload_start);
    let to_read = payload_len.min(max_bytes) as usize;
    reader.seek(SeekFrom::Start(header.payload_start)).ok()?;
    let mut buf = vec![0u8; to_read];
    reader.read_exact(&mut buf).ok()?;
    Some(buf)
}

fn parse_mvhd_duration_ms(payload: &[u8]) -> Option<u64> {
    if payload.len() < 4 {
        return None;
    }
    let version = payload[0];
    let (timescale, duration) = match version {
        0 => {
            if payload.len() < 20 {
                return None;
            }
            let timescale =
                u32::from_be_bytes([payload[12], payload[13], payload[14], payload[15]]) as u64;
            let duration =
                u32::from_be_bytes([payload[16], payload[17], payload[18], payload[19]]);
            if duration == u32::MAX {
                return None;
            }
            (timescale, duration as u64)
        }
        1 => {
            if payload.len() < 32 {
                return None;
            }
            let timescale =
                u32::from_be_bytes([payload[20], payload[21], payload[22], payload[23]]) as u64;
            let duration = u64::from_be_bytes([
                payload[24],
                payload[25],
                payload[26],
                payload[27],
                payload[28],
                payload[29],
                payload[30],
                payload[31],
            ]);
            if duration == u64::MAX {
                return None;
            }
            (timescale, duration)
        }
        _ => return None,
    };

    if timescale == 0 {
        return None;
    }
    let ms = (duration as u128).saturating_mul(1_000) / (timescale as u128);
    u64::try_from(ms).ok()
}

fn parse_tkhd_track_id(payload: &[u8]) -> Option<u32> {
    if payload.len() < 4 {
        return None;
    }
    match payload[0] {
        0 if payload.len() >= 16 => {
            Some(u32::from_be_bytes([payload[12], payload[13], payload[14], payload[15]]))
        }
        1 if payload.len() >= 24 => {
            Some(u32::from_be_bytes([payload[20], payload[21], payload[22], payload[23]]))
        }
        _ => None,
    }
}

fn parse_mdhd_timescale(payload: &[u8]) -> Option<u64> {
    if payload.len() < 4 {
        return None;
    }
    let timescale = match payload[0] {
        0 if payload.len() >= 16 => {
            u32::from_be_bytes([payload[12], payload[13], payload[14], payload[15]]) as u64
        }
        1 if payload.len() >= 24 => {
            u32::from_be_bytes([payload[20], payload[21], payload[22], payload[23]]) as u64
        }
        _ => return None,
    };
    (timescale > 0).then_some(timescale)
}

fn parse_stts(payload: &[u8]) -> Vec<u64> {
    if payload.len() < 8 {
        return Vec::new();
    }
    let entry_count = u32::from_be_bytes([payload[4], payload[5], payload[6], payload[7]]) as usize;
    let mut deltas = Vec::new();
    let mut offset = 8usize;
    for _ in 0..entry_count {
        if offset + 8 > payload.len() || deltas.len() >= MAX_QT_CHAPTERS {
            break;
        }
        let sample_count = u32::from_be_bytes([
            payload[offset],
            payload[offset + 1],
            payload[offset + 2],
            payload[offset + 3],
        ]) as usize;
        let sample_delta = u32::from_be_bytes([
            payload[offset + 4],
            payload[offset + 5],
            payload[offset + 6],
            payload[offset + 7],
        ]) as u64;
        offset += 8;
        let to_push = sample_count.min(MAX_QT_CHAPTERS.saturating_sub(deltas.len()));
        deltas.extend(std::iter::repeat(sample_delta).take(to_push));
    }
    deltas
}

fn parse_stsz(payload: &[u8]) -> Vec<u32> {
    if payload.len() < 12 {
        return Vec::new();
    }
    let default_size = u32::from_be_bytes([payload[4], payload[5], payload[6], payload[7]]);
    let sample_count =
        (u32::from_be_bytes([payload[8], payload[9], payload[10], payload[11]]) as usize)
            .min(MAX_QT_CHAPTERS);
    if default_size != 0 {
        return vec![default_size; sample_count];
    }
    let mut sizes = Vec::with_capacity(sample_count);
    let mut offset = 12usize;
    for _ in 0..sample_count {
        if offset + 4 > payload.len() {
            break;
        }
        sizes.push(u32::from_be_bytes([
            payload[offset],
            payload[offset + 1],
            payload[offset + 2],
            payload[offset + 3],
        ]));
        offset += 4;
    }
    sizes
}

fn parse_stsc(payload: &[u8]) -> Vec<(u32, u32)> {
    if payload.len() < 8 {
        return Vec::new();
    }
    let entry_count = u32::from_be_bytes([payload[4], payload[5], payload[6], payload[7]]) as usize;
    let mut entries = Vec::with_capacity(entry_count.min(MAX_QT_CHAPTERS));
    let mut offset = 8usize;
    for _ in 0..entry_count {
        if offset + 12 > payload.len() || entries.len() >= MAX_QT_CHAPTERS {
            break;
        }
        let first_chunk = u32::from_be_bytes([
            payload[offset],
            payload[offset + 1],
            payload[offset + 2],
            payload[offset + 3],
        ]);
        let samples_per_chunk = u32::from_be_bytes([
            payload[offset + 4],
            payload[offset + 5],
            payload[offset + 6],
            payload[offset + 7],
        ]);
        offset += 12;
        if first_chunk > 0 && samples_per_chunk > 0 {
            entries.push((first_chunk, samples_per_chunk));
        }
    }
    entries
}

fn parse_stco(payload: &[u8]) -> Vec<u64> {
    if payload.len() < 8 {
        return Vec::new();
    }
    let entry_count = u32::from_be_bytes([payload[4], payload[5], payload[6], payload[7]]) as usize;
    let mut offsets = Vec::with_capacity(entry_count.min(MAX_QT_CHAPTERS));
    let mut offset = 8usize;
    for _ in 0..entry_count {
        if offset + 4 > payload.len() || offsets.len() >= MAX_QT_CHAPTERS {
            break;
        }
        offsets.push(u32::from_be_bytes([
            payload[offset],
            payload[offset + 1],
            payload[offset + 2],
            payload[offset + 3],
        ]) as u64);
        offset += 4;
    }
    offsets
}

fn parse_co64(payload: &[u8]) -> Vec<u64> {
    if payload.len() < 8 {
        return Vec::new();
    }
    let entry_count = u32::from_be_bytes([payload[4], payload[5], payload[6], payload[7]]) as usize;
    let mut offsets = Vec::with_capacity(entry_count.min(MAX_QT_CHAPTERS));
    let mut offset = 8usize;
    for _ in 0..entry_count {
        if offset + 8 > payload.len() || offsets.len() >= MAX_QT_CHAPTERS {
            break;
        }
        offsets.push(u64::from_be_bytes([
            payload[offset],
            payload[offset + 1],
            payload[offset + 2],
            payload[offset + 3],
            payload[offset + 4],
            payload[offset + 5],
            payload[offset + 6],
            payload[offset + 7],
        ]));
        offset += 8;
    }
    offsets
}

fn decode_quicktime_text_sample(sample: &[u8]) -> String {
    if sample.len() < 2 {
        return String::new();
    }
    let text_len = u16::from_be_bytes([sample[0], sample[1]]) as usize;
    if text_len == 0 {
        return String::new();
    }
    let end = (2 + text_len).min(sample.len());
    let text_bytes = &sample[2..end];
    let decoded = if text_bytes.len() >= 2 && text_bytes[0] == 0xFE && text_bytes[1] == 0xFF {
        let units: Vec<u16> = text_bytes[2..]
            .chunks_exact(2)
            .map(|chunk| u16::from_be_bytes([chunk[0], chunk[1]]))
            .collect();
        String::from_utf16_lossy(&units)
    } else if text_bytes.len() >= 2 && text_bytes[0] == 0xFF && text_bytes[1] == 0xFE {
        let units: Vec<u16> = text_bytes[2..]
            .chunks_exact(2)
            .map(|chunk| u16::from_le_bytes([chunk[0], chunk[1]]))
            .collect();
        String::from_utf16_lossy(&units)
    } else {
        String::from_utf8_lossy(text_bytes).into_owned()
    };
    decoded.trim_matches(|c: char| c == '\0' || c.is_whitespace()).to_string()
}

fn parse_quicktime_chapters<R: Read + Seek>(
    reader: &mut R,
    moov: BoxHeader,
    total_len: u64,
    total_duration_ms: Option<u64>,
) -> Vec<M4bChapter> {
    let traks = find_all_child_boxes(reader, moov.payload_start, moov.box_end, b"trak");
    if traks.is_empty() {
        return Vec::new();
    }

    let Some(chapter_track_id) = traks.iter().find_map(|trak| {
        let tref = find_child_box(reader, trak.payload_start, trak.box_end, b"tref")?;
        let chap = find_child_box(reader, tref.payload_start, tref.box_end, b"chap")?;
        let payload = read_box_payload(reader, chap, 64)?;
        if payload.len() < 4 {
            return None;
        }
        Some(u32::from_be_bytes([payload[0], payload[1], payload[2], payload[3]]))
    }) else {
        return Vec::new();
    };

    let Some(chap_trak) = traks.into_iter().find(|trak| {
        find_child_box(reader, trak.payload_start, trak.box_end, b"tkhd")
            .and_then(|tkhd| read_box_payload(reader, tkhd, MAX_MVHD_BYTES))
            .and_then(|payload| parse_tkhd_track_id(&payload))
            == Some(chapter_track_id)
    }) else {
        return Vec::new();
    };

    let Some(mdia) = find_child_box(reader, chap_trak.payload_start, chap_trak.box_end, b"mdia")
    else {
        return Vec::new();
    };
    let Some(timescale) = find_child_box(reader, mdia.payload_start, mdia.box_end, b"mdhd")
        .and_then(|mdhd| read_box_payload(reader, mdhd, MAX_MVHD_BYTES))
        .and_then(|payload| parse_mdhd_timescale(&payload))
    else {
        return Vec::new();
    };

    let Some(minf) = find_child_box(reader, mdia.payload_start, mdia.box_end, b"minf") else {
        return Vec::new();
    };
    let Some(stbl) = find_child_box(reader, minf.payload_start, minf.box_end, b"stbl") else {
        return Vec::new();
    };

    let deltas = find_child_box(reader, stbl.payload_start, stbl.box_end, b"stts")
        .and_then(|box_hdr| read_box_payload(reader, box_hdr, MAX_STBL_BOX_BYTES))
        .map(|payload| parse_stts(&payload))
        .unwrap_or_default();
    let sample_sizes = find_child_box(reader, stbl.payload_start, stbl.box_end, b"stsz")
        .and_then(|box_hdr| read_box_payload(reader, box_hdr, MAX_STBL_BOX_BYTES))
        .map(|payload| parse_stsz(&payload))
        .unwrap_or_default();
    let stsc_entries = find_child_box(reader, stbl.payload_start, stbl.box_end, b"stsc")
        .and_then(|box_hdr| read_box_payload(reader, box_hdr, MAX_STBL_BOX_BYTES))
        .map(|payload| parse_stsc(&payload))
        .unwrap_or_default();
    let chunk_offsets = find_child_box(reader, stbl.payload_start, stbl.box_end, b"stco")
        .and_then(|box_hdr| read_box_payload(reader, box_hdr, MAX_STBL_BOX_BYTES))
        .map(|payload| parse_stco(&payload))
        .or_else(|| {
            find_child_box(reader, stbl.payload_start, stbl.box_end, b"co64")
                .and_then(|box_hdr| read_box_payload(reader, box_hdr, MAX_STBL_BOX_BYTES))
                .map(|payload| parse_co64(&payload))
        })
        .unwrap_or_default();

    if deltas.is_empty()
        || sample_sizes.is_empty()
        || stsc_entries.is_empty()
        || chunk_offsets.is_empty()
    {
        return Vec::new();
    }

    let sample_count = sample_sizes.len().min(deltas.len());
    let mut sample_locations: Vec<(u64, u32)> = Vec::with_capacity(sample_count);
    let mut sample_idx = 0usize;

    for (chunk_zero_idx, &chunk_offset) in chunk_offsets.iter().enumerate() {
        if sample_idx >= sample_count {
            break;
        }
        let chunk_one_based = (chunk_zero_idx + 1) as u32;
        let samples_per_chunk = stsc_entries
            .iter()
            .rev()
            .find(|(first_chunk, _)| *first_chunk <= chunk_one_based)
            .map(|(_, count)| *count)
            .unwrap_or(0);
        if samples_per_chunk == 0 {
            continue;
        }
        let mut cursor = chunk_offset;
        for _ in 0..samples_per_chunk {
            if sample_idx >= sample_count {
                break;
            }
            let size = sample_sizes[sample_idx];
            sample_locations.push((cursor, size));
            cursor = cursor.saturating_add(size as u64);
            sample_idx += 1;
        }
    }

    if sample_locations.is_empty() {
        return Vec::new();
    }

    let mut raw: Vec<(u64, u64, String)> = Vec::with_capacity(sample_locations.len());
    let mut current_ticks = 0u64;

    for (idx, &(file_offset, sample_size)) in sample_locations.iter().enumerate() {
        let delta = deltas[idx];
        let start_ms = ((current_ticks as u128).saturating_mul(1_000) / timescale as u128) as u64;
        let next_ticks = current_ticks.saturating_add(delta);
        let end_ms = ((next_ticks as u128).saturating_mul(1_000) / timescale as u128) as u64;
        current_ticks = next_ticks;

        let title = if sample_size >= 2 && file_offset < total_len {
            let to_read = (sample_size as u64)
                .min(total_len.saturating_sub(file_offset))
                .min(MAX_CHAPTER_SAMPLE_BYTES as u64) as usize;
            let mut buf = vec![0u8; to_read];
            if reader.seek(SeekFrom::Start(file_offset)).is_ok()
                && reader.read_exact(&mut buf).is_ok()
            {
                decode_quicktime_text_sample(&buf)
            } else {
                String::new()
            }
        } else {
            String::new()
        };

        raw.push((start_ms, end_ms.max(start_ms), title));
    }

    raw.sort_by_key(|(start_ms, _, _)| *start_ms);

    let len = raw.len();
    let mut chapters = Vec::with_capacity(len);
    for (index, (start_ms, sample_end_ms, title)) in raw.iter().enumerate() {
        let end_ms = if index + 1 < len {
            let next_start = raw[index + 1].0;
            if *sample_end_ms > *start_ms {
                (*sample_end_ms).min(next_start.max(*start_ms))
            } else {
                next_start.max(*start_ms)
            }
        } else if *sample_end_ms > *start_ms {
            *sample_end_ms
        } else {
            total_duration_ms.unwrap_or(*start_ms).max(*start_ms)
        };
        let resolved_title =
            if title.is_empty() { format!("Chapter {}", index + 1) } else { title.clone() };
        chapters.push(M4bChapter { title: resolved_title, start_ms: *start_ms, end_ms });
    }

    chapters
}

fn parse_chpl_payload(payload: &[u8], total_duration_ms: Option<u64>) -> Vec<M4bChapter> {
    // FullBox: version (1) + flags (3) = 4 bytes.
    // Nero chpl v1 adds 4 reserved bytes before the 1-byte chapter count.
    if payload.len() < 5 {
        return Vec::new();
    }
    let version = payload[0];
    let count_offset = if version != 0 { 8usize } else { 4usize };
    if count_offset >= payload.len() {
        return Vec::new();
    }
    let count = payload[count_offset] as usize;
    if count == 0 {
        return Vec::new();
    }

    let mut offset = count_offset + 1;
    let mut raw: Vec<(u64, String)> = Vec::with_capacity(count);

    for _ in 0..count {
        if offset.saturating_add(9) > payload.len() {
            break;
        }
        let start_100ns = u64::from_be_bytes([
            payload[offset],
            payload[offset + 1],
            payload[offset + 2],
            payload[offset + 3],
            payload[offset + 4],
            payload[offset + 5],
            payload[offset + 6],
            payload[offset + 7],
        ]);
        offset += 8;
        let title_len = payload[offset] as usize;
        offset += 1;

        if offset.saturating_add(title_len) > payload.len() {
            break;
        }
        let title_bytes = &payload[offset..offset + title_len];
        offset += title_len;

        let cleaned = String::from_utf8_lossy(title_bytes)
            .trim_matches(|c: char| c == '\0' || c.is_whitespace())
            .to_string();
        let start_ms = start_100ns / 10_000;
        raw.push((start_ms, cleaned));
    }

    if raw.is_empty() {
        return Vec::new();
    }

    // Preserve relative order on equal timestamps while ordering chronologically.
    raw.sort_by_key(|(start_ms, _)| *start_ms);

    let len = raw.len();
    let mut chapters = Vec::with_capacity(len);
    for (index, (start_ms, title)) in raw.iter().enumerate() {
        let end_ms = if index + 1 < len {
            raw[index + 1].0.max(*start_ms)
        } else {
            total_duration_ms.unwrap_or(*start_ms).max(*start_ms)
        };
        let resolved_title =
            if title.is_empty() { format!("Chapter {}", index + 1) } else { title.clone() };
        chapters.push(M4bChapter { title: resolved_title, start_ms: *start_ms, end_ms });
    }

    chapters
}

/// Extract embedded Nero (`moov -> udta -> chpl`) or QuickTime (`tref -> chap`)
/// chapters and optional movie duration (`moov -> mvhd`) from any seekable
/// MP4/M4B stream.
pub fn parse_mp4_chapter_info_from_reader<R: Read + Seek>(
    reader: &mut R,
    total_len: u64,
) -> Mp4ChapterInfo {
    let Some(moov) = find_child_box(reader, 0, total_len, b"moov") else {
        return Mp4ChapterInfo::default();
    };

    let total_duration_ms =
        find_child_box(reader, moov.payload_start, moov.box_end, b"mvhd")
            .and_then(|mvhd| read_box_payload(reader, mvhd, MAX_MVHD_BYTES))
            .and_then(|bytes| parse_mvhd_duration_ms(&bytes));

    let nero_chapters = find_child_box(reader, moov.payload_start, moov.box_end, b"udta")
        .and_then(|udta| find_child_box(reader, udta.payload_start, udta.box_end, b"chpl"))
        .and_then(|chpl| read_box_payload(reader, chpl, MAX_CHPL_BYTES))
        .map(|bytes| parse_chpl_payload(&bytes, total_duration_ms))
        .unwrap_or_default();

    let chapters = if !nero_chapters.is_empty() {
        nero_chapters
    } else {
        parse_quicktime_chapters(reader, moov, total_len, total_duration_ms)
    };

    Mp4ChapterInfo { chapters, total_duration_ms }
}

/// Extract embedded chapters and optional movie duration from an in-memory buffer.
pub fn parse_mp4_chapter_info_from_bytes(bytes: &[u8]) -> Mp4ChapterInfo {
    let mut cursor = Cursor::new(bytes);
    parse_mp4_chapter_info_from_reader(&mut cursor, bytes.len() as u64)
}

/// Extract embedded chapters from an in-memory MP4/M4B buffer.
pub fn parse_m4b_chapters_from_bytes(bytes: &[u8]) -> Vec<M4bChapter> {
    parse_mp4_chapter_info_from_bytes(bytes).chapters
}

/// Extract embedded chapters and optional movie duration from a file on disk.
pub fn extract_mp4_chapter_info(path: &Path) -> Mp4ChapterInfo {
    let Ok(file) = File::open(path) else {
        return Mp4ChapterInfo::default();
    };
    let Ok(metadata) = file.metadata() else {
        return Mp4ChapterInfo::default();
    };
    let mut reader = BufReader::new(file);
    parse_mp4_chapter_info_from_reader(&mut reader, metadata.len())
}

/// Extract embedded chapters from a file on disk.
pub fn extract_m4b_chapters(path: &Path) -> Vec<M4bChapter> {
    extract_mp4_chapter_info(path).chapters
}

#[cfg(test)]
mod tests {
    use super::*;

    fn mp4_box(fourcc: &[u8; 4], payload: &[u8]) -> Vec<u8> {
        let size = (8 + payload.len()) as u32;
        let mut out = Vec::with_capacity(size as usize);
        out.extend_from_slice(&size.to_be_bytes());
        out.extend_from_slice(fourcc);
        out.extend_from_slice(payload);
        out
    }

    fn mvhd_v0(timescale: u32, duration: u32) -> Vec<u8> {
        let mut payload = vec![0u8; 20];
        payload[0] = 0; // version 0
        payload[12..16].copy_from_slice(&timescale.to_be_bytes());
        payload[16..20].copy_from_slice(&duration.to_be_bytes());
        mp4_box(b"mvhd", &payload)
    }

    fn chpl_v1(entries: &[(u64, &str)]) -> Vec<u8> {
        let mut payload = Vec::new();
        payload.push(1u8); // version 1
        payload.extend_from_slice(&[0u8; 3]); // flags
        payload.extend_from_slice(&0u32.to_be_bytes()); // reserved
        payload.push(entries.len() as u8);
        for (start_ms, title) in entries {
            let start_100ns = start_ms * 10_000;
            payload.extend_from_slice(&start_100ns.to_be_bytes());
            let title_bytes = title.as_bytes();
            payload.push(title_bytes.len() as u8);
            payload.extend_from_slice(title_bytes);
        }
        mp4_box(b"chpl", &payload)
    }

    fn synthetic_m4b(entries: &[(u64, &str)], total_duration_ms: Option<u32>) -> Vec<u8> {
        let ftyp = mp4_box(b"ftyp", b"M4B \x00\x00\x00\x00M4B mp42isom");
        let mdat = mp4_box(b"mdat", &[0xAAu8; 32]);
        let mut moov_payload = Vec::new();
        if let Some(dur_ms) = total_duration_ms {
            moov_payload.extend_from_slice(&mvhd_v0(1_000, dur_ms));
        }
        if !entries.is_empty() {
            let udta = mp4_box(b"udta", &chpl_v1(entries));
            moov_payload.extend_from_slice(&udta);
        }
        let moov = mp4_box(b"moov", &moov_payload);

        let mut file = Vec::new();
        file.extend_from_slice(&ftyp);
        file.extend_from_slice(&mdat);
        file.extend_from_slice(&moov);
        file
    }

    fn tkhd_v0(track_id: u32) -> Vec<u8> {
        let mut payload = vec![0u8; 24];
        payload[0] = 0; // version 0
        payload[12..16].copy_from_slice(&track_id.to_be_bytes());
        mp4_box(b"tkhd", &payload)
    }

    fn mdhd_v0(timescale: u32, duration: u32) -> Vec<u8> {
        let mut payload = vec![0u8; 20];
        payload[0] = 0;
        payload[12..16].copy_from_slice(&timescale.to_be_bytes());
        payload[16..20].copy_from_slice(&duration.to_be_bytes());
        mp4_box(b"mdhd", &payload)
    }

    fn synthetic_quicktime_m4b(chapters: &[(u32, &str)], timescale: u32) -> Vec<u8> {
        let ftyp = mp4_box(b"ftyp", b"M4B \x00\x00\x00\x00M4B mp42isom");

        // Build mdat containing the QuickTime text samples (2-byte BE length + UTF-8).
        let mut mdat_payload = Vec::new();
        let mut sample_sizes: Vec<u32> = Vec::new();
        let mut sample_rel_offsets: Vec<u32> = Vec::new();
        for &(_, title) in chapters {
            sample_rel_offsets.push(mdat_payload.len() as u32);
            let title_bytes = title.as_bytes();
            let mut sample = Vec::with_capacity(2 + title_bytes.len());
            sample.extend_from_slice(&(title_bytes.len() as u16).to_be_bytes());
            sample.extend_from_slice(title_bytes);
            sample_sizes.push(sample.len() as u32);
            mdat_payload.extend_from_slice(&sample);
        }
        let mdat_payload_file_offset = (ftyp.len() + 8) as u32;
        let mdat = mp4_box(b"mdat", &mdat_payload);

        // Audio track (id=1) referencing chapter track (id=2) via tref/chap.
        let mut audio_trak_payload = tkhd_v0(1);
        audio_trak_payload.extend_from_slice(&mp4_box(b"tref", &mp4_box(b"chap", &2u32.to_be_bytes())));
        let audio_trak = mp4_box(b"trak", &audio_trak_payload);

        // Chapter text track (id=2).
        let total_ticks: u32 = chapters.iter().map(|(dur, _)| *dur).sum();
        let mut stts_payload = vec![0u8; 4]; // version + flags
        stts_payload.extend_from_slice(&(chapters.len() as u32).to_be_bytes());
        for &(dur, _) in chapters {
            stts_payload.extend_from_slice(&1u32.to_be_bytes()); // sample_count
            stts_payload.extend_from_slice(&dur.to_be_bytes()); // sample_delta
        }

        let mut stsc_payload = vec![0u8; 4];
        stsc_payload.extend_from_slice(&1u32.to_be_bytes()); // 1 entry
        stsc_payload.extend_from_slice(&1u32.to_be_bytes()); // first_chunk = 1
        stsc_payload.extend_from_slice(&1u32.to_be_bytes()); // 1 sample per chunk
        stsc_payload.extend_from_slice(&1u32.to_be_bytes()); // sample_desc_index

        let mut stsz_payload = vec![0u8; 4];
        stsz_payload.extend_from_slice(&0u32.to_be_bytes()); // variable sizes
        stsz_payload.extend_from_slice(&(sample_sizes.len() as u32).to_be_bytes());
        for size in &sample_sizes {
            stsz_payload.extend_from_slice(&size.to_be_bytes());
        }

        let mut stco_payload = vec![0u8; 4];
        stco_payload.extend_from_slice(&(sample_rel_offsets.len() as u32).to_be_bytes());
        for rel in &sample_rel_offsets {
            stco_payload.extend_from_slice(&(mdat_payload_file_offset + rel).to_be_bytes());
        }

        let mut stbl_payload = Vec::new();
        stbl_payload.extend_from_slice(&mp4_box(b"stts", &stts_payload));
        stbl_payload.extend_from_slice(&mp4_box(b"stsc", &stsc_payload));
        stbl_payload.extend_from_slice(&mp4_box(b"stsz", &stsz_payload));
        stbl_payload.extend_from_slice(&mp4_box(b"stco", &stco_payload));

        let minf = mp4_box(b"minf", &mp4_box(b"stbl", &stbl_payload));
        let mut mdia_payload = mdhd_v0(timescale, total_ticks);
        mdia_payload.extend_from_slice(&minf);
        let mdia = mp4_box(b"mdia", &mdia_payload);

        let mut chap_trak_payload = tkhd_v0(2);
        chap_trak_payload.extend_from_slice(&mdia);
        let chap_trak = mp4_box(b"trak", &chap_trak_payload);

        let mut moov_payload = mvhd_v0(timescale, total_ticks);
        moov_payload.extend_from_slice(&audio_trak);
        moov_payload.extend_from_slice(&chap_trak);
        let moov = mp4_box(b"moov", &moov_payload);

        let mut file = Vec::new();
        file.extend_from_slice(&ftyp);
        file.extend_from_slice(&mdat);
        file.extend_from_slice(&moov);
        file
    }

    #[test]
    fn extracts_ordered_nero_chapters_with_mvhd_duration() {
        let bytes = synthetic_m4b(
            &[(0, "Prologue"), (60_000, "Chapter 1: Arrakis"), (180_000, "Chapter 2: Caladan")],
            Some(300_000),
        );
        let chapters = parse_m4b_chapters_from_bytes(&bytes);
        assert_eq!(
            chapters,
            vec![
                M4bChapter { title: "Prologue".to_string(), start_ms: 0, end_ms: 60_000 },
                M4bChapter {
                    title: "Chapter 1: Arrakis".to_string(),
                    start_ms: 60_000,
                    end_ms: 180_000,
                },
                M4bChapter {
                    title: "Chapter 2: Caladan".to_string(),
                    start_ms: 180_000,
                    end_ms: 300_000,
                },
            ]
        );
        assert_eq!(chapters[0].duration_ms(), 60_000);
        assert_eq!(chapters[1].duration_ms(), 120_000);
        assert_eq!(chapters[2].duration_ms(), 120_000);
    }

    #[test]
    fn extracts_quicktime_tref_chap_chapters_without_nero_chpl() {
        // timescale = 1000 -> durations are directly in milliseconds
        let bytes = synthetic_quicktime_m4b(
            &[(45_000, "Introducción"), (120_000, "Capítulo 1: El Viaje"), (95_000, "Epílogo")],
            1_000,
        );
        let info = parse_mp4_chapter_info_from_bytes(&bytes);
        assert_eq!(info.total_duration_ms, Some(260_000));
        assert_eq!(
            info.chapters,
            vec![
                M4bChapter { title: "Introducción".to_string(), start_ms: 0, end_ms: 45_000 },
                M4bChapter {
                    title: "Capítulo 1: El Viaje".to_string(),
                    start_ms: 45_000,
                    end_ms: 165_000,
                },
                M4bChapter { title: "Epílogo".to_string(), start_ms: 165_000, end_ms: 260_000 },
            ]
        );
    }

    #[test]
    fn sorts_out_of_order_chapters_and_fills_blank_titles() {
        let bytes = synthetic_m4b(&[(90_000, "Second"), (0, "   ")], Some(150_000));
        let chapters = parse_m4b_chapters_from_bytes(&bytes);
        assert_eq!(chapters.len(), 2);
        assert_eq!(chapters[0].title, "Chapter 1");
        assert_eq!(chapters[0].start_ms, 0);
        assert_eq!(chapters[0].end_ms, 90_000);
        assert_eq!(chapters[1].title, "Second");
        assert_eq!(chapters[1].start_ms, 90_000);
        assert_eq!(chapters[1].end_ms, 150_000);
    }

    #[test]
    fn returns_empty_for_chapterless_or_corrupted_buffers() {
        // Valid MP4 without chpl
        let no_chpl = synthetic_m4b(&[], Some(120_000));
        let info = parse_mp4_chapter_info_from_bytes(&no_chpl);
        assert!(info.chapters.is_empty());
        assert_eq!(info.total_duration_ms, Some(120_000));

        // Empty, garbage, and truncated buffers
        assert!(parse_m4b_chapters_from_bytes(&[]).is_empty());
        assert!(parse_m4b_chapters_from_bytes(b"not an mp4 file").is_empty());
        assert!(parse_m4b_chapters_from_bytes(&[0, 0, 0, 4, b'm', b'o', b'o', b'v']).is_empty());

        let valid = synthetic_m4b(&[(0, "One"), (10_000, "Two")], Some(20_000));
        // Truncate midway through chpl payload
        let truncated = &valid[..valid.len() - 6];
        let partial = parse_m4b_chapters_from_bytes(truncated);
        assert!(partial.len() <= 1);
    }

    #[test]
    fn supports_64bit_extended_box_sizes_before_moov() {
        // Construct an mdat box with 64-bit extended size (size32 == 1)
        let mut mdat_ext = Vec::new();
        mdat_ext.extend_from_slice(&1u32.to_be_bytes());
        mdat_ext.extend_from_slice(b"mdat");
        mdat_ext.extend_from_slice(&24u64.to_be_bytes()); // 16 header + 8 payload
        mdat_ext.extend_from_slice(&[0u8; 8]);

        let moov = mp4_box(b"moov", &mp4_box(b"udta", &chpl_v1(&[(0, "Intro"), (5_000, "Body")])));
        let mut bytes = Vec::new();
        bytes.extend_from_slice(&mdat_ext);
        bytes.extend_from_slice(&moov);

        let chapters = parse_m4b_chapters_from_bytes(&bytes);
        assert_eq!(chapters.len(), 2);
        assert_eq!(chapters[0].title, "Intro");
        assert_eq!(chapters[0].duration_ms(), 5_000);
        assert_eq!(chapters[1].title, "Body");
        assert_eq!(chapters[1].start_ms, 5_000);
    }
}
