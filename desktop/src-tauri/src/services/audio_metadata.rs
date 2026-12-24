//! Lightweight ID3v2 / MP4 metadata reader for local audiobook imports.
//! Reads a bounded prefix so importing a multi-GB `.m4b` stays instant.

use std::fs::File;
use std::io::Read;
use std::path::Path;

const METADATA_READ_CAP_BYTES: u64 = 2 * 1024 * 1024;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct BasicAudioMetadata {
    pub title: Option<String>,
    pub author: Option<String>,
}

fn clean(value: String) -> Option<String> {
    let trimmed = value.trim_matches(|c: char| c == '\0' || c.is_whitespace()).trim();
    (!trimmed.is_empty()).then(|| trimmed.to_string())
}

fn syncsafe(bytes: &[u8]) -> Option<usize> {
    if bytes.len() < 4 || bytes[..4].iter().any(|byte| byte & 0x80 != 0) {
        return None;
    }
    Some(
        ((bytes[0] as usize & 0x7f) << 21)
            | ((bytes[1] as usize & 0x7f) << 14)
            | ((bytes[2] as usize & 0x7f) << 7)
            | (bytes[3] as usize & 0x7f),
    )
}

fn decode_utf16(bytes: &[u8], default_little_endian: bool) -> String {
    if bytes.len() < 2 {
        return String::new();
    }
    let (little_endian, start) = if bytes[0] == 0xff && bytes[1] == 0xfe {
        (true, 2)
    } else if bytes[0] == 0xfe && bytes[1] == 0xff {
        (false, 2)
    } else {
        (default_little_endian, 0)
    };
    let units: Vec<u16> = bytes[start..]
        .chunks_exact(2)
        .map(|chunk| {
            if little_endian {
                u16::from_le_bytes([chunk[0], chunk[1]])
            } else {
                u16::from_be_bytes([chunk[0], chunk[1]])
            }
        })
        .collect();
    String::from_utf16_lossy(&units)
}

fn decode_id3_text(content: &[u8]) -> Option<String> {
    if content.is_empty() {
        return None;
    }
    let text = match content[0] {
        0 => content[1..].iter().map(|byte| *byte as char).collect::<String>(),
        1 => decode_utf16(&content[1..], false),
        2 => decode_utf16(&content[1..], false),
        3 => String::from_utf8_lossy(&content[1..]).into_owned(),
        _ => String::from_utf8_lossy(content).into_owned(),
    };
    clean(text)
}

fn parse_id3v2(bytes: &[u8]) -> Option<BasicAudioMetadata> {
    if bytes.len() < 10 || &bytes[..3] != b"ID3" {
        return None;
    }
    let version = bytes[3];
    if version != 2 && version != 3 && version != 4 {
        return None;
    }
    let flags = bytes[5];
    let tag_size = syncsafe(&bytes[6..10])?;
    let end = (10 + tag_size).min(bytes.len());
    let mut offset = 10usize;
    if flags & 0x40 != 0 && offset + 4 <= end {
        if version == 3 {
            let extended = u32::from_be_bytes([
                bytes[offset],
                bytes[offset + 1],
                bytes[offset + 2],
                bytes[offset + 3],
            ]) as usize;
            offset = offset.saturating_add(4 + extended).min(end);
        } else if version == 4 {
            let extended = syncsafe(&bytes[offset..offset + 4]).unwrap_or(0);
            offset = offset.saturating_add(extended).min(end);
        }
    }
    let mut metadata = BasicAudioMetadata::default();
    while offset < end {
        let (id_bytes, size, header_len) = if version == 2 {
            if offset + 6 > end {
                break;
            }
            let id = &bytes[offset..offset + 3];
            if id[0] == 0 {
                break;
            }
            let frame_size = ((bytes[offset + 3] as usize) << 16)
                | ((bytes[offset + 4] as usize) << 8)
                | bytes[offset + 5] as usize;
            (id, frame_size, 6)
        } else {
            if offset + 10 > end {
                break;
            }
            let id = &bytes[offset..offset + 4];
            if id[0] == 0 {
                break;
            }
            let frame_size = if version == 4 {
                match syncsafe(&bytes[offset + 4..offset + 8]) {
                    Some(size) => size,
                    None => break,
                }
            } else {
                u32::from_be_bytes([
                    bytes[offset + 4],
                    bytes[offset + 5],
                    bytes[offset + 6],
                    bytes[offset + 7],
                ]) as usize
            };
            (id, frame_size, 10)
        };
        let frame_start = offset + header_len;
        if frame_start >= end || size == 0 {
            if size == 0 {
                offset = frame_start;
                continue;
            }
            break;
        }
        let frame_end = frame_start.saturating_add(size).min(end);
        let content = &bytes[frame_start..frame_end];
        match id_bytes {
            b"TIT2" | b"TT2" if metadata.title.is_none() => {
                metadata.title = decode_id3_text(content);
            }
            b"TPE1" | b"TP1" if metadata.author.is_none() => {
                metadata.author = decode_id3_text(content);
            }
            _ => {}
        }
        offset = frame_end;
    }
    (metadata.title.is_some() || metadata.author.is_some()).then_some(metadata)
}

fn find_mp4_text_atom(bytes: &[u8], tag: &[u8; 4]) -> Option<String> {
    if bytes.len() < tag.len() + 16 {
        return None;
    }
    for index in 0..=bytes.len() - tag.len() - 16 {
        if &bytes[index..index + 4] != tag {
            continue;
        }
        let atom_size_offset = index + 4;
        let atom_size = u32::from_be_bytes([
            bytes[atom_size_offset],
            bytes[atom_size_offset + 1],
            bytes[atom_size_offset + 2],
            bytes[atom_size_offset + 3],
        ]) as usize;
        if atom_size < 16 || &bytes[atom_size_offset + 4..atom_size_offset + 8] != b"data" {
            continue;
        }
        let payload_start = atom_size_offset + 16;
        let payload_end = payload_start.saturating_add(atom_size - 16).min(bytes.len());
        if payload_start >= payload_end {
            continue;
        }
        if let Ok(text) = std::str::from_utf8(&bytes[payload_start..payload_end]) {
            if let Some(cleaned) = clean(text.to_string()) {
                return Some(cleaned);
            }
        }
    }
    None
}

fn parse_mp4_tags(bytes: &[u8]) -> Option<BasicAudioMetadata> {
    let title = find_mp4_text_atom(bytes, b"\xa9nam");
    let author = find_mp4_text_atom(bytes, b"\xa9ART");
    (title.is_some() || author.is_some()).then_some(BasicAudioMetadata { title, author })
}

pub fn extract_audio_metadata(path: &Path) -> BasicAudioMetadata {
    let mut buffer = Vec::new();
    if let Ok(file) = File::open(path) {
        let _ = file.take(METADATA_READ_CAP_BYTES).read_to_end(&mut buffer);
    }
    let extension =
        path.extension().and_then(|value| value.to_str()).unwrap_or_default().to_ascii_lowercase();
    match extension.as_str() {
        "m4b" | "m4a" | "mp4" => parse_mp4_tags(&buffer).unwrap_or_default(),
        "mp3" => parse_id3v2(&buffer).unwrap_or_default(),
        _ => parse_id3v2(&buffer).or_else(|| parse_mp4_tags(&buffer)).unwrap_or_default(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn id3v23_frame(id: &[u8; 4], payload: &[u8]) -> Vec<u8> {
        let mut frame = Vec::new();
        frame.extend_from_slice(id);
        frame.extend_from_slice(&(payload.len() as u32).to_be_bytes());
        frame.extend_from_slice(&[0, 0]);
        frame.extend_from_slice(payload);
        frame
    }

    fn id3_tag(frames: &[u8]) -> Vec<u8> {
        let mut tag = Vec::new();
        tag.extend_from_slice(b"ID3");
        tag.extend_from_slice(&[3, 0, 0]);
        let size = frames.len();
        tag.extend_from_slice(&[
            ((size >> 21) & 0x7f) as u8,
            ((size >> 14) & 0x7f) as u8,
            ((size >> 7) & 0x7f) as u8,
            (size & 0x7f) as u8,
        ]);
        tag.extend_from_slice(frames);
        tag
    }

    #[test]
    fn parses_id3v23_title_and_artist() {
        let mut frames = Vec::new();
        let mut title = vec![3];
        title.extend_from_slice("La Odisea".as_bytes());
        frames.extend_from_slice(&id3v23_frame(b"TIT2", &title));
        let mut artist = vec![3];
        artist.extend_from_slice("Homero".as_bytes());
        frames.extend_from_slice(&id3v23_frame(b"TPE1", &artist));
        let tag = id3_tag(&frames);
        let parsed = parse_id3v2(&tag).unwrap();
        assert_eq!(parsed.title.as_deref(), Some("La Odisea"));
        assert_eq!(parsed.author.as_deref(), Some("Homero"));
    }

    #[test]
    fn parses_mp4_named_and_artist_atoms() {
        let mut bytes = Vec::new();
        bytes.extend_from_slice(
            b"\x00\x00\x00\x1c\xa9nam\x00\x00\x00\x14data\x00\x00\x00\x01\x00\x00\x00\x00Dune",
        );
        bytes.extend_from_slice(
            b"\x00\x00\x00\x1f\xa9ART\x00\x00\x00\x17data\x00\x00\x00\x01\x00\x00\x00\x00Herbert",
        );
        let parsed = parse_mp4_tags(&bytes).unwrap();
        assert_eq!(parsed.title.as_deref(), Some("Dune"));
        assert_eq!(parsed.author.as_deref(), Some("Herbert"));
    }
}
