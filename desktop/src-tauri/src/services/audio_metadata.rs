//! Audio metadata reader powered by `lofty` for local audiobook imports.
//! Supports ID3v1/v2 (MP3), MP4/M4B/M4A (with `moov` at start or end),
//! Vorbis (OGG), Opus, and FLAC, degrading cleanly to defaults on unreadable
//! or truncated files.

use std::path::Path;

use lofty::file::{AudioFile, TaggedFileExt};
use lofty::picture::PictureType;
use lofty::prelude::{Accessor, ItemKey};
use lofty::tag::Tag;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct BasicAudioMetadata {
    pub title: Option<String>,
    pub album: Option<String>,
    pub author: Option<String>,
    pub narrator: Option<String>,
    pub description: Option<String>,
    pub year: Option<u32>,
    pub language: Option<String>,
    pub duration_ms: Option<u64>,
    pub cover_bytes: Option<Vec<u8>>,
    pub cover_mime: Option<String>,
}

fn clean(value: &str) -> Option<String> {
    let trimmed = value.trim_matches(|c: char| c == '\0' || c.is_whitespace()).trim();
    (!trimmed.is_empty()).then(|| trimmed.to_string())
}

fn parse_year_from_str(value: &str) -> Option<u32> {
    let digits: String = value.trim().chars().take_while(|c| c.is_ascii_digit()).collect();
    if digits.len() >= 4 {
        digits[..4].parse::<u32>().ok().filter(|&y| (1000..=9999).contains(&y))
    } else {
        None
    }
}

fn sniff_image_mime(bytes: &[u8]) -> Option<&'static str> {
    if bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF {
        return Some("image/jpeg");
    }
    if bytes.len() >= 8 && bytes[..8] == [0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A] {
        return Some("image/png");
    }
    if bytes.len() >= 4 && (&bytes[..4] == b"GIF8") {
        return Some("image/gif");
    }
    if bytes.len() >= 12 && &bytes[..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        return Some("image/webp");
    }
    None
}

fn extract_from_tag(tag: &Tag, out: &mut BasicAudioMetadata) {
    if out.title.is_none() {
        out.title = tag.title().as_deref().and_then(clean);
    }
    if out.album.is_none() {
        out.album = tag.album().as_deref().and_then(clean);
    }
    if out.author.is_none() {
        out.author = tag
            .artist()
            .as_deref()
            .and_then(clean)
            .or_else(|| tag.get_string(&ItemKey::AlbumArtist).and_then(clean));
    }
    if out.narrator.is_none() {
        out.narrator = tag
            .get_string(&ItemKey::Composer)
            .and_then(clean)
            .or_else(|| tag.get_string(&ItemKey::Performer).and_then(clean));
    }
    if out.description.is_none() {
        out.description = tag
            .get_string(&ItemKey::Description)
            .and_then(clean)
            .or_else(|| tag.comment().as_deref().and_then(clean))
            .or_else(|| tag.get_string(&ItemKey::Comment).and_then(clean));
    }
    if out.year.is_none() {
        out.year = tag
            .year()
            .or_else(|| tag.get_string(&ItemKey::RecordingDate).and_then(parse_year_from_str))
            .or_else(|| tag.get_string(&ItemKey::Year).and_then(parse_year_from_str));
    }
    if out.language.is_none() {
        out.language = tag.get_string(&ItemKey::Language).and_then(clean);
    }
    if out.cover_bytes.is_none() {
        let pictures = tag.pictures();
        let chosen = pictures
            .iter()
            .find(|pic| pic.pic_type() == PictureType::CoverFront && !pic.data().is_empty())
            .or_else(|| pictures.iter().find(|pic| !pic.data().is_empty()));
        if let Some(pic) = chosen {
            let data = pic.data();
            let mime = pic
                .mime_type()
                .map(|m| m.as_str().to_string())
                .or_else(|| sniff_image_mime(data).map(str::to_string));
            out.cover_bytes = Some(data.to_vec());
            out.cover_mime = mime;
        }
    }
}

pub fn extract_audio_metadata(path: &Path) -> BasicAudioMetadata {
    let Ok(tagged_file) = lofty::read_from_path(path) else {
        return BasicAudioMetadata::default();
    };

    let mut metadata = BasicAudioMetadata::default();
    let duration_ms = tagged_file.properties().duration().as_millis() as u64;
    if duration_ms > 0 {
        metadata.duration_ms = Some(duration_ms);
    }

    if let Some(primary) = tagged_file.primary_tag() {
        extract_from_tag(primary, &mut metadata);
    }
    for tag in tagged_file.tags() {
        extract_from_tag(tag, &mut metadata);
    }

    metadata
}

#[cfg(test)]
mod tests {
    use super::*;
    use lofty::config::WriteOptions;
    use lofty::picture::{MimeType, Picture};
    use lofty::tag::{TagExt, TagType};

    /// Minimal valid MPEG1 Layer3 128kbps 44.1kHz frame (417 bytes, ~26ms).
    fn minimal_mp3_frame() -> Vec<u8> {
        let mut frame = vec![0u8; 417];
        frame[0] = 0xFF;
        frame[1] = 0xFB;
        frame[2] = 0x90;
        frame[3] = 0x00;
        frame
    }

    #[test]
    fn extracts_full_id3v2_metadata_duration_and_cover_via_lofty() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("chapter01.mp3");

        // Write a couple of valid MP3 frames so lofty computes a real duration.
        let mut mp3_bytes = Vec::new();
        for _ in 0..4 {
            mp3_bytes.extend_from_slice(&minimal_mp3_frame());
        }
        std::fs::write(&path, &mp3_bytes).unwrap();

        let mut tag = Tag::new(TagType::Id3v2);
        tag.set_title("Capitulo 1: El Comienzo".to_string());
        tag.set_album("La Odisea".to_string());
        tag.set_artist("Homero".to_string());
        tag.set_comment("Una epopeya clasica".to_string());
        tag.set_year(2021);
        tag.insert_text(ItemKey::Composer, "Juan Narrador".to_string());
        tag.insert_text(ItemKey::Language, "es".to_string());
        let png_bytes = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4];
        let picture = Picture::new_unchecked(
            PictureType::CoverFront,
            Some(MimeType::Png),
            None,
            png_bytes.clone(),
        );
        tag.push_picture(picture);
        tag.save_to_path(&path, WriteOptions::default()).unwrap();

        let parsed = extract_audio_metadata(&path);
        assert_eq!(parsed.title.as_deref(), Some("Capitulo 1: El Comienzo"));
        assert_eq!(parsed.album.as_deref(), Some("La Odisea"));
        assert_eq!(parsed.author.as_deref(), Some("Homero"));
        assert_eq!(parsed.narrator.as_deref(), Some("Juan Narrador"));
        assert_eq!(parsed.description.as_deref(), Some("Una epopeya clasica"));
        assert_eq!(parsed.year, Some(2021));
        assert_eq!(parsed.language.as_deref(), Some("es"));
        assert!(parsed.duration_ms.unwrap_or(0) > 0);
        assert_eq!(parsed.cover_bytes.as_deref(), Some(png_bytes.as_slice()));
        assert_eq!(parsed.cover_mime.as_deref(), Some("image/png"));
    }

    #[test]
    fn degrades_cleanly_on_truncated_or_missing_files() {
        let dir = tempfile::tempdir().unwrap();
        let missing = dir.path().join("nope.mp3");
        assert_eq!(extract_audio_metadata(&missing), BasicAudioMetadata::default());

        let garbage = dir.path().join("broken.m4b");
        std::fs::write(&garbage, b"not a real audio file").unwrap();
        assert_eq!(extract_audio_metadata(&garbage), BasicAudioMetadata::default());
    }
}
