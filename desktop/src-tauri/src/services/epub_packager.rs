//! Packages simple text and markup formats (`.txt`, `.md`, `.markdown`,
//! `.html`, `.htm`) into canonical EPUB 3 archives at import time so every
//! book stored in NEXO shares the full EPUB reader, sync, highlight, TOC,
//! search, dictionary, and TTS pipeline.

use std::collections::HashMap;
use std::fs::File;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;

use chrono::Utc;
use pulldown_cmark::{html as cmark_html, Options as CmarkOptions, Parser as CmarkParser};
use regex::Regex;
use sha2::{Digest, Sha256};
use uuid::Uuid;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

use crate::error::{AppError, AppResult};
use crate::models::ImportableFormat;
use crate::services::book_metadata::{normalize_author_name, parse_filename_metadata};
use crate::services::isbn::{extract_isbn_from_text, normalize_isbn_candidate};

const ISBN_SCAN_CHARS: usize = 15_000;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PackagedMetadata {
    pub title: String,
    pub author: Option<String>,
    pub language: String,
    pub description: Option<String>,
    pub isbn13: Option<String>,
    pub source_url: Option<String>,
    pub series: Option<String>,
    pub series_index: Option<String>,
}

#[derive(Debug, Clone)]
pub struct WebArticleImage {
    pub original_url: String,
    pub media_type: String,
    pub ext: String,
    pub data: Vec<u8>,
}

#[derive(Debug, Clone)]
pub struct WebArticleInput {
    pub source_url: String,
    pub title: String,
    pub author: Option<String>,
    pub site_name: Option<String>,
    pub language: Option<String>,
    pub description: Option<String>,
    pub published_time: Option<String>,
    pub body_html: String,
    pub images: Vec<WebArticleImage>,
    pub cover: Option<WebArticleImage>,
}

#[derive(Debug, Clone)]
pub struct PackagedEpubResult {
    pub metadata: PackagedMetadata,
}

#[derive(Debug, Clone)]
pub(crate) struct Chapter {
    pub(crate) id: String,
    pub(crate) href: String,
    pub(crate) title: String,
    pub(crate) body_xhtml: String,
}

#[derive(Debug, Clone)]
pub(crate) struct TocEntry {
    pub(crate) level: u8,
    pub(crate) title: String,
    pub(crate) href: String,
}

#[derive(Debug, Clone)]
pub(crate) struct EmbeddedAsset {
    pub(crate) id: String,
    pub(crate) href: String,
    pub(crate) media_type: String,
    pub(crate) data: Vec<u8>,
}

#[derive(Debug, Clone)]
pub(crate) struct CoverAsset {
    pub(crate) href: String,
    pub(crate) media_type: String,
    pub(crate) data: Vec<u8>,
}

#[derive(Debug)]
pub(crate) struct ConvertedDocument {
    pub(crate) metadata: PackagedMetadata,
    pub(crate) chapters: Vec<Chapter>,
    pub(crate) toc: Vec<TocEntry>,
    pub(crate) assets: Vec<EmbeddedAsset>,
    pub(crate) cover: Option<CoverAsset>,
}

pub(crate) const MAX_EMBEDDED_IMAGE_BYTES: usize = 20 * 1024 * 1024;

const TXT_LARGE_DOC_THRESHOLD_CHARS: usize = 50_000;
const TXT_CHUNK_TARGET_CHARS: usize = 45_000;

const DEFAULT_STYLE_CSS: &str = r#"body {
  line-height: 1.6;
}
pre {
  white-space: pre-wrap;
  overflow-x: auto;
  padding: 0.75em 1em;
  border: 1px solid currentColor;
  border-radius: 4px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 0.9em;
}
code {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 0.92em;
}
blockquote {
  margin: 1em 0;
  padding: 0.25em 0 0.25em 1em;
  border-left: 3px solid currentColor;
  opacity: 0.9;
}
table {
  border-collapse: collapse;
  width: 100%;
  margin: 1em 0;
}
th, td {
  border: 1px solid currentColor;
  padding: 0.4em 0.6em;
  text-align: left;
  vertical-align: top;
}
hr {
  border: 0;
  border-top: 1px solid currentColor;
  opacity: 0.35;
  margin: 1.5em 0;
}
hr.scene-break {
  border: 0;
  border-top: 1px solid currentColor;
  width: 30%;
  margin: 1.75em auto;
  opacity: 0.4;
}
img {
  max-width: 100%;
  height: auto;
}
.epigraph {
  font-style: italic;
  margin: 1em 0 1em 2em;
}
.text-author {
  text-align: right;
  font-style: italic;
}
.poem {
  margin: 1em 0 1em 1.5em;
}
.stanza {
  margin-bottom: 0.75em;
}
.verse {
  margin: 0.15em 0;
}
.footnote {
  margin: 0.75em 0;
  padding-top: 0.5em;
  border-top: 1px solid currentColor;
  font-size: 0.92em;
}
.noteref {
  font-size: 0.8em;
  vertical-align: super;
}
"#;

fn source_format_tag(format: ImportableFormat) -> &'static str {
    match format {
        ImportableFormat::Txt => "txt",
        ImportableFormat::Markdown => "md",
        ImportableFormat::Html => "html",
        ImportableFormat::Fb2 | ImportableFormat::Fb2Zip => "fb2",
        ImportableFormat::Mobi => "mobi",
        ImportableFormat::Azw3 => "azw3",
        ImportableFormat::Prc => "prc",
        ImportableFormat::Epub | ImportableFormat::Pdf => "epub",
        ImportableFormat::Cbz => "cbz",
        ImportableFormat::Cb7 => "cb7",
        ImportableFormat::Cbr => "cbr",
        ImportableFormat::M4b => "m4b",
        ImportableFormat::Mp3 => "mp3",
        ImportableFormat::M4a => "m4a",
        ImportableFormat::Opus => "opus",
        ImportableFormat::Ogg => "ogg",
        ImportableFormat::Flac => "flac",
        ImportableFormat::Aac => "aac",
    }
}

fn source_format_badge(format: ImportableFormat) -> &'static str {
    match format {
        ImportableFormat::Txt => "TXT",
        ImportableFormat::Markdown => "MD",
        ImportableFormat::Html => "HTML",
        ImportableFormat::Fb2 | ImportableFormat::Fb2Zip => "FB2",
        ImportableFormat::Mobi => "MOBI",
        ImportableFormat::Azw3 => "AZW3",
        ImportableFormat::Prc => "PRC",
        ImportableFormat::Epub | ImportableFormat::Pdf => "EPUB",
        ImportableFormat::Cbz => "CBZ",
        ImportableFormat::Cb7 => "CB7",
        ImportableFormat::Cbr => "CBR",
        ImportableFormat::M4b => "M4B",
        ImportableFormat::Mp3 => "MP3",
        ImportableFormat::M4a => "M4A",
        ImportableFormat::Opus => "OPUS",
        ImportableFormat::Ogg => "OGG",
        ImportableFormat::Flac => "FLAC",
        ImportableFormat::Aac => "AAC",
    }
}

/// Derive a deterministic RFC-4122 UUID (`urn:uuid:...`) from raw source bytes
/// via SHA-256 so re-packaging identical input produces the same `dc:identifier`.
fn deterministic_book_uuid(source_bytes: &[u8]) -> String {
    let hash = Sha256::digest(source_bytes);
    let mut uuid_bytes = [0u8; 16];
    uuid_bytes.copy_from_slice(&hash[..16]);
    // RFC-4122 version 5 (name-based) and variant 1 bits.
    uuid_bytes[6] = (uuid_bytes[6] & 0x0f) | 0x50;
    uuid_bytes[8] = (uuid_bytes[8] & 0x3f) | 0x80;
    format!("urn:uuid:{}", Uuid::from_bytes(uuid_bytes))
}

/// Package in-memory `.txt`, `.md`/`.markdown`, `.html`/`.htm`, `.fb2`,
/// `.fb2.zip`, `.mobi`, `.azw3`, or `.prc` bytes into a valid EPUB 3 archive
/// returned as bytes. Used by the Discover download import path
/// (`save_book_file`) so remote downloads land as canonical EPUB 3 books
/// without an extra temp file.
pub fn package_bytes_to_epub_bytes(
    bytes: &[u8],
    format: ImportableFormat,
    fallback_title: &str,
    fallback_author: Option<&str>,
) -> AppResult<Vec<u8>> {
    if !format.needs_epub_packaging() {
        return Err(AppError::InvalidInput(format!(
            "Format {:?} does not require EPUB packaging",
            format
        )));
    }

    let parsed_fallback = parse_filename_metadata(fallback_title);
    let safe_fallback = if !parsed_fallback.title.trim().is_empty() {
        parsed_fallback.title.clone()
    } else if fallback_title.trim().is_empty() {
        "Untitled".to_string()
    } else {
        fallback_title.trim().to_string()
    };

    let (mut metadata, chapters, toc, assets, extracted_cover) = match format {
        ImportableFormat::Txt => {
            let text = decode_text_bytes(bytes);
            let (meta, ch, t) = convert_txt(&text, &safe_fallback);
            (meta, ch, t, Vec::new(), None)
        }
        ImportableFormat::Markdown => {
            let text = decode_text_bytes(bytes);
            convert_markdown(&text, &safe_fallback, None)
        }
        ImportableFormat::Html => {
            let text = decode_text_bytes(bytes);
            convert_html(&text, &safe_fallback, None)
        }
        ImportableFormat::Fb2 => {
            let doc = crate::services::fb2_converter::convert_fb2_bytes(bytes, &safe_fallback)?;
            (doc.metadata, doc.chapters, doc.toc, doc.assets, doc.cover)
        }
        ImportableFormat::Fb2Zip => {
            let doc = crate::services::fb2_converter::convert_fb2_zip_bytes(bytes, &safe_fallback)?;
            (doc.metadata, doc.chapters, doc.toc, doc.assets, doc.cover)
        }
        ImportableFormat::Mobi | ImportableFormat::Azw3 | ImportableFormat::Prc => {
            let doc = crate::services::mobi_converter::convert_mobi_bytes(bytes, &safe_fallback)?;
            (doc.metadata, doc.chapters, doc.toc, doc.assets, doc.cover)
        }
        ImportableFormat::Epub
        | ImportableFormat::Pdf
        | ImportableFormat::Cbz
        | ImportableFormat::Cb7
        | ImportableFormat::Cbr
        | ImportableFormat::M4b
        | ImportableFormat::Mp3
        | ImportableFormat::M4a
        | ImportableFormat::Opus
        | ImportableFormat::Ogg
        | ImportableFormat::Flac
        | ImportableFormat::Aac => unreachable!(),
    };

    if metadata.author.is_none() {
        metadata.author =
            fallback_author.and_then(normalize_author_name).or(parsed_fallback.author);
    }

    let cover = extracted_cover.unwrap_or_else(|| {
        generate_typographic_svg_cover(&metadata.title, metadata.author.as_deref(), format)
    });
    let book_uuid = deterministic_book_uuid(bytes);

    let cursor = write_epub3_archive_to_writer(
        std::io::Cursor::new(Vec::new()),
        &book_uuid,
        source_format_tag(format),
        &metadata,
        &chapters,
        &toc,
        &assets,
        &cover,
    )?;
    Ok(cursor.into_inner())
}

/// Package a `.txt`, `.md`/`.markdown`, `.html`/`.htm`, `.fb2`, `.fb2.zip`,
/// `.mobi`, `.azw3`, or `.prc` file into a valid EPUB 3 archive at `dest_path`.
pub fn package_file_to_epub(
    source_path: &Path,
    dest_path: &Path,
    format: ImportableFormat,
    fallback_title: &str,
) -> AppResult<PackagedEpubResult> {
    if !format.needs_epub_packaging() {
        return Err(AppError::InvalidInput(format!(
            "Format {:?} does not require EPUB packaging",
            format
        )));
    }

    let bytes = std::fs::read(source_path).map_err(|err| {
        AppError::InvalidInput(format!(
            "Failed to read source file {}: {}",
            source_path.display(),
            err
        ))
    })?;

    let fallback_input = if !fallback_title.trim().is_empty() {
        fallback_title
    } else {
        source_path.file_name().and_then(|n| n.to_str()).unwrap_or_default()
    };
    let parsed_fallback = parse_filename_metadata(fallback_input);
    let safe_fallback = if !parsed_fallback.title.trim().is_empty() {
        parsed_fallback.title.clone()
    } else if fallback_title.trim().is_empty() {
        "Untitled".to_string()
    } else {
        fallback_title.trim().to_string()
    };
    let base_dir = source_path.parent();

    let (mut metadata, chapters, toc, assets, extracted_cover) = match format {
        ImportableFormat::Txt => {
            let text = decode_text_bytes(&bytes);
            let (meta, ch, t) = convert_txt(&text, &safe_fallback);
            (meta, ch, t, Vec::new(), None)
        }
        ImportableFormat::Markdown => {
            let text = decode_text_bytes(&bytes);
            convert_markdown(&text, &safe_fallback, base_dir)
        }
        ImportableFormat::Html => {
            let text = decode_text_bytes(&bytes);
            convert_html(&text, &safe_fallback, base_dir)
        }
        ImportableFormat::Fb2 => {
            let doc = crate::services::fb2_converter::convert_fb2_bytes(&bytes, &safe_fallback)?;
            (doc.metadata, doc.chapters, doc.toc, doc.assets, doc.cover)
        }
        ImportableFormat::Fb2Zip => {
            let doc =
                crate::services::fb2_converter::convert_fb2_zip_bytes(&bytes, &safe_fallback)?;
            (doc.metadata, doc.chapters, doc.toc, doc.assets, doc.cover)
        }
        ImportableFormat::Mobi | ImportableFormat::Azw3 | ImportableFormat::Prc => {
            let doc = crate::services::mobi_converter::convert_mobi_bytes(&bytes, &safe_fallback)?;
            (doc.metadata, doc.chapters, doc.toc, doc.assets, doc.cover)
        }
        ImportableFormat::Epub
        | ImportableFormat::Pdf
        | ImportableFormat::Cbz
        | ImportableFormat::Cb7
        | ImportableFormat::Cbr
        | ImportableFormat::M4b
        | ImportableFormat::Mp3
        | ImportableFormat::M4a
        | ImportableFormat::Opus
        | ImportableFormat::Ogg
        | ImportableFormat::Flac
        | ImportableFormat::Aac => unreachable!(),
    };

    if metadata.author.is_none() {
        metadata.author = parsed_fallback.author;
    }

    let cover = extracted_cover.unwrap_or_else(|| {
        generate_typographic_svg_cover(&metadata.title, metadata.author.as_deref(), format)
    });
    let book_uuid = deterministic_book_uuid(&bytes);

    write_epub3_archive(
        dest_path,
        &book_uuid,
        source_format_tag(format),
        &metadata,
        &chapters,
        &toc,
        &assets,
        &cover,
    )?;

    Ok(PackagedEpubResult { metadata })
}

fn prepare_web_article_package(
    input: &WebArticleInput,
) -> (String, PackagedMetadata, Vec<Chapter>, Vec<TocEntry>, Vec<EmbeddedAsset>, CoverAsset) {
    let resolved_title = {
        let trimmed = input.title.trim();
        if !trimmed.is_empty() {
            trimmed.to_string()
        } else {
            url::Url::parse(&input.source_url)
                .ok()
                .and_then(|u| u.host_str().map(str::to_string))
                .filter(|h| !h.is_empty())
                .unwrap_or_else(|| "Untitled Article".to_string())
        }
    };

    let author = input.author.as_deref().and_then(normalize_author_name).or_else(|| {
        input.site_name.as_deref().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string)
    });

    let language = input
        .language
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| "en".to_string());

    let description =
        input.description.as_deref().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string);

    let source_url = input.source_url.trim().to_string();

    let cleaned_body = clean_html_with_ammonia(&input.body_html);
    let mut toc: Vec<TocEntry> = Vec::new();
    let mut heading_counter = 0usize;
    let mut assets = AssetCollector::with_remote_images(&input.images);

    let mut body_xhtml = normalize_to_strict_xhtml_for_chapter(
        &cleaned_body,
        "ch001.xhtml",
        &mut toc,
        &mut heading_counter,
        &mut assets,
        false,
    );

    // Prepend a clean article header with title (when not already the leading H1)
    // and provenance meta (author, site, date, original link).
    let mut header_xhtml = String::new();
    let leading_h1 = extract_first_h1_text(&cleaned_body);
    let has_matching_h1 =
        leading_h1.as_deref().is_some_and(|h| h.trim().eq_ignore_ascii_case(resolved_title.trim()));
    if !has_matching_h1 {
        header_xhtml.push_str(&format!("<h1>{}</h1>\n", escape_xml(&resolved_title)));
    }
    let mut meta_parts: Vec<String> = Vec::new();
    if let Some(ref a) = author {
        meta_parts.push(escape_xml(a));
    }
    if let Some(site) = input.site_name.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        if author.as_deref().is_none_or(|a| !a.eq_ignore_ascii_case(site)) {
            meta_parts.push(escape_xml(site));
        }
    }
    if let Some(pub_date) = input.published_time.as_deref().map(str::trim).filter(|s| !s.is_empty())
    {
        let date_short = pub_date.split('T').next().unwrap_or(pub_date);
        meta_parts.push(escape_xml(date_short));
    }
    if !meta_parts.is_empty() || !source_url.is_empty() {
        header_xhtml.push_str("<p class=\"article-meta\">");
        if !meta_parts.is_empty() {
            header_xhtml.push_str(&meta_parts.join(" · "));
            if !source_url.is_empty() {
                header_xhtml.push_str("<br/>");
            }
        }
        if !source_url.is_empty() {
            let escaped_url = escape_xml(&source_url);
            header_xhtml.push_str(&format!("<a href=\"{escaped_url}\">{escaped_url}</a>"));
        }
        header_xhtml.push_str("</p>\n<hr/>\n");
    }

    if !header_xhtml.is_empty() {
        body_xhtml = format!("{header_xhtml}{body_xhtml}");
    }

    if toc.is_empty() {
        toc.push(TocEntry {
            level: 1,
            title: resolved_title.clone(),
            href: "ch001.xhtml".to_string(),
        });
    }

    let chapter = Chapter {
        id: "ch001".to_string(),
        href: "ch001.xhtml".to_string(),
        title: resolved_title.clone(),
        body_xhtml: if body_xhtml.trim().is_empty() { "<p></p>\n".to_string() } else { body_xhtml },
    };

    let cover = match &input.cover {
        Some(img) if !img.data.is_empty() => CoverAsset {
            href: format!("images/cover.{}", img.ext),
            media_type: img.media_type.clone(),
            data: img.data.clone(),
        },
        _ => generate_typographic_svg_cover_with_badge(&resolved_title, author.as_deref(), "WEB"),
    };

    let mut id_seed = Vec::with_capacity(source_url.len() + chapter.body_xhtml.len() + 1);
    id_seed.extend_from_slice(source_url.as_bytes());
    id_seed.push(b'\n');
    id_seed.extend_from_slice(chapter.body_xhtml.as_bytes());
    let book_uuid = deterministic_book_uuid(&id_seed);

    let metadata = PackagedMetadata {
        title: resolved_title,
        author,
        language,
        description,
        isbn13: None,
        source_url: if source_url.is_empty() { None } else { Some(source_url) },
        series: None,
        series_index: None,
    };

    (book_uuid, metadata, vec![chapter], toc, assets.into_assets(), cover)
}

/// Package an extracted web article into a canonical EPUB 3 archive at `dest_path`.
/// Sets `nexo:source-format="web"`, `<dc:source>`, and uses the downloaded `og:image`
/// cover when present or a typographic `"WEB"` SVG cover otherwise.
pub fn package_web_article_to_epub(
    input: &WebArticleInput,
    dest_path: &Path,
) -> AppResult<PackagedEpubResult> {
    let (book_uuid, metadata, chapters, toc, assets, cover) = prepare_web_article_package(input);
    write_epub3_archive(dest_path, &book_uuid, "web", &metadata, &chapters, &toc, &assets, &cover)?;
    Ok(PackagedEpubResult { metadata })
}

/// Package an extracted web article into an in-memory EPUB 3 archive.
pub fn package_web_article_to_epub_bytes(
    input: &WebArticleInput,
) -> AppResult<(Vec<u8>, PackagedMetadata)> {
    let (book_uuid, metadata, chapters, toc, assets, cover) = prepare_web_article_package(input);
    let cursor = write_epub3_archive_to_writer(
        std::io::Cursor::new(Vec::new()),
        &book_uuid,
        "web",
        &metadata,
        &chapters,
        &toc,
        &assets,
        &cover,
    )?;
    Ok((cursor.into_inner(), metadata))
}

/// Decode UTF-8 (stripping UTF-8 BOM) with Windows-1252 / ISO-8859-1 fallback,
/// and normalize `\r\n` / `\r` line endings to `\n`.
pub(crate) fn decode_text_bytes(bytes: &[u8]) -> String {
    let raw = if let Ok(utf8) = std::str::from_utf8(bytes) {
        utf8.strip_prefix('\u{FEFF}').unwrap_or(utf8).to_string()
    } else {
        // Windows-1252 (superset of ISO-8859-1) fallback.
        let slice = bytes.strip_prefix(&[0xEF, 0xBB, 0xBF]).unwrap_or(bytes);
        slice.iter().map(|&b| decode_win1252_byte(b)).collect()
    };
    raw.replace("\r\n", "\n").replace('\r', "\n")
}

fn decode_win1252_byte(b: u8) -> char {
    match b {
        0x80 => '\u{20AC}',
        0x82 => '\u{201A}',
        0x83 => '\u{0192}',
        0x84 => '\u{201E}',
        0x85 => '\u{2026}',
        0x86 => '\u{2020}',
        0x87 => '\u{2021}',
        0x88 => '\u{02C6}',
        0x89 => '\u{2030}',
        0x8A => '\u{0160}',
        0x8B => '\u{2039}',
        0x8C => '\u{0152}',
        0x8E => '\u{017D}',
        0x91 => '\u{2018}',
        0x92 => '\u{2019}',
        0x93 => '\u{201C}',
        0x94 => '\u{201D}',
        0x95 => '\u{2022}',
        0x96 => '\u{2013}',
        0x97 => '\u{2014}',
        0x98 => '\u{02DC}',
        0x99 => '\u{2122}',
        0x9A => '\u{0161}',
        0x9B => '\u{203A}',
        0x9C => '\u{0153}',
        0x9E => '\u{017E}',
        0x9F => '\u{0178}',
        other => other as char,
    }
}

pub(crate) fn escape_xml(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            // Strip illegal XML 1.0 control characters.
            '\u{0000}'..='\u{0008}' | '\u{000B}' | '\u{000C}' | '\u{000E}'..='\u{001F}' => {}
            other => out.push(other),
        }
    }
    out
}

fn strip_illegal_xml_chars(input: &str) -> String {
    input
        .chars()
        .filter(|&ch| {
            !matches!(
                ch,
                '\u{0000}'..='\u{0008}' | '\u{000B}' | '\u{000C}' | '\u{000E}'..='\u{001F}'
            )
        })
        .collect()
}

/// Replace named HTML entities with UTF-8 characters (keeping the 5 XML
/// predefined entities and numeric character references intact), and escape any
/// bare `&` so the output is strictly valid XML.
fn sanitize_entities_for_xml(input: &str) -> String {
    let cleaned = strip_illegal_xml_chars(input);
    let bytes = cleaned.as_bytes();
    let mut out = String::with_capacity(cleaned.len());
    let mut i = 0;

    while i < bytes.len() {
        if bytes[i] == b'&' {
            if let Some(rel_semi) = cleaned[i..].find(';') {
                let candidate = &cleaned[i + 1..i + rel_semi];
                if !candidate.is_empty() && candidate.len() <= 32 {
                    if let Some(replacement) = resolve_xml_or_html_entity(candidate) {
                        out.push_str(&replacement);
                        i += rel_semi + 1;
                        continue;
                    }
                }
            }
            out.push_str("&amp;");
            i += 1;
        } else {
            let ch = cleaned[i..].chars().next().unwrap();
            out.push(ch);
            i += ch.len_utf8();
        }
    }

    out
}

fn decode_entities_to_plain_text(input: &str) -> String {
    let xml_safe = sanitize_entities_for_xml(input);
    xml_safe
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
}

fn resolve_xml_or_html_entity(name: &str) -> Option<String> {
    match name {
        "amp" | "lt" | "gt" | "quot" | "apos" => return Some(format!("&{};", name)),
        _ => {}
    }

    if let Some(rest) = name.strip_prefix('#') {
        let code = if let Some(hex) = rest.strip_prefix('x').or_else(|| rest.strip_prefix('X')) {
            u32::from_str_radix(hex, 16).ok()
        } else {
            rest.parse::<u32>().ok()
        };
        if let Some(cp) = code.and_then(char::from_u32) {
            if !matches!(
                cp,
                '\u{0000}'..='\u{0008}' | '\u{000B}' | '\u{000C}' | '\u{000E}'..='\u{001F}'
            ) {
                return Some(match cp {
                    '&' => "&amp;".to_string(),
                    '<' => "&lt;".to_string(),
                    '>' => "&gt;".to_string(),
                    '"' => "&quot;".to_string(),
                    '\'' => "&#39;".to_string(),
                    other => other.to_string(),
                });
            }
        }
        return None;
    }

    let mapped: Option<&str> = match name {
        "nbsp" => Some("\u{00A0}"),
        "mdash" => Some("\u{2014}"),
        "ndash" => Some("\u{2013}"),
        "hellip" => Some("\u{2026}"),
        "ldquo" => Some("\u{201C}"),
        "rdquo" => Some("\u{201D}"),
        "lsquo" => Some("\u{2018}"),
        "rsquo" => Some("\u{2019}"),
        "sbquo" => Some("\u{201A}"),
        "bdquo" => Some("\u{201E}"),
        "laquo" => Some("\u{00AB}"),
        "raquo" => Some("\u{00BB}"),
        "lsaquo" => Some("\u{2039}"),
        "rsaquo" => Some("\u{203A}"),
        "copy" => Some("\u{00A9}"),
        "reg" => Some("\u{00AE}"),
        "trade" => Some("\u{2122}"),
        "bull" => Some("\u{2022}"),
        "middot" => Some("\u{00B7}"),
        "deg" => Some("\u{00B0}"),
        "times" => Some("\u{00D7}"),
        "divide" => Some("\u{00F7}"),
        "plusmn" => Some("\u{00B1}"),
        "sect" => Some("\u{00A7}"),
        "para" => Some("\u{00B6}"),
        "euro" => Some("\u{20AC}"),
        "pound" => Some("\u{00A3}"),
        "yen" => Some("\u{00A5}"),
        "cent" => Some("\u{00A2}"),
        "iquest" => Some("\u{00BF}"),
        "iexcl" => Some("\u{00A1}"),
        "shy" => Some("\u{00AD}"),
        "ensp" => Some("\u{2002}"),
        "emsp" => Some("\u{2003}"),
        "thinsp" => Some("\u{2009}"),
        "aacute" => Some("á"),
        "Aacute" => Some("Á"),
        "eacute" => Some("é"),
        "Eacute" => Some("É"),
        "iacute" => Some("í"),
        "Iacute" => Some("Í"),
        "oacute" => Some("ó"),
        "Oacute" => Some("Ó"),
        "uacute" => Some("ú"),
        "Uacute" => Some("Ú"),
        "ntilde" => Some("ñ"),
        "Ntilde" => Some("Ñ"),
        "uuml" => Some("ü"),
        "Uuml" => Some("Ü"),
        "agrave" => Some("à"),
        "Agrave" => Some("À"),
        "egrave" => Some("è"),
        "Egrave" => Some("È"),
        "igrave" => Some("ì"),
        "Igrave" => Some("Ì"),
        "ograve" => Some("ò"),
        "Ograve" => Some("Ò"),
        "ugrave" => Some("ù"),
        "Ugrave" => Some("Ù"),
        "acirc" => Some("â"),
        "ecirc" => Some("ê"),
        "icirc" => Some("î"),
        "ocirc" => Some("ô"),
        "ucirc" => Some("û"),
        "ccedil" => Some("ç"),
        "Ccedil" => Some("Ç"),
        "auml" => Some("ä"),
        "ouml" => Some("ö"),
        "Auml" => Some("Ä"),
        "Ouml" => Some("Ö"),
        "szlig" => Some("ß"),
        _ => None,
    };

    mapped.map(|s| s.to_string())
}

// ─── Plain text (.txt) — Language-agnostic structural chapter detection ─────

#[derive(Debug, Clone)]
struct DetectedTxtHeading {
    line_index: usize,
    body_start_index: usize,
    title: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
enum StructuralGroupKey {
    Prefix(String),
    Enclosed(char, char),
}

struct StructuralMatch {
    heading: DetectedTxtHeading,
    number: u32,
}

fn txt_prefix_numeral_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"^(\p{L}[\p{L}.]{0,20})\s+(\d+|[IVXLCDMivxlcdm]+)(?:\s*[:.\-\u{2014}\u{2013}]\s*.*)?$",
        )
        .expect("valid prefix numeral heading regex")
    })
}

fn txt_enclosed_numeral_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"^(\p{L})\s*(\d+|[零〇一二三四五六七八九十百千]+)\s*(\p{L})(?:\s*[:.\-\u{2014}\u{2013}：]?\s*.*)?$",
        )
        .expect("valid enclosed numeral heading regex")
    })
}

fn txt_bare_numeral_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^(?:[IVXLCDM]{1,7}|\d{1,4})\.?$").expect("valid bare numeral regex")
    })
}

fn to_canonical_roman(mut n: u32) -> String {
    const TABLE: &[(u32, &str)] = &[
        (1000, "M"),
        (900, "CM"),
        (500, "D"),
        (400, "CD"),
        (100, "C"),
        (90, "XC"),
        (50, "L"),
        (40, "XL"),
        (10, "X"),
        (9, "IX"),
        (5, "V"),
        (4, "IV"),
        (1, "I"),
    ];
    let mut out = String::new();
    for &(val, sym) in TABLE {
        while n >= val {
            out.push_str(sym);
            n -= val;
        }
    }
    out
}

fn parse_roman_numeral(s: &str) -> Option<u32> {
    if s.is_empty() {
        return None;
    }
    let upper = s.to_ascii_uppercase();
    let mut total: u32 = 0;
    let mut prev: u32 = 0;
    for ch in upper.chars().rev() {
        let val = match ch {
            'I' => 1,
            'V' => 5,
            'X' => 10,
            'L' => 50,
            'C' => 100,
            'D' => 500,
            'M' => 1000,
            _ => return None,
        };
        if val < prev {
            total = total.checked_sub(val)?;
        } else {
            total = total.checked_add(val)?;
            prev = val;
        }
    }
    if total == 0 || total > 3999 {
        return None;
    }
    if to_canonical_roman(total) == upper {
        Some(total)
    } else {
        None
    }
}

fn parse_roman_or_arabic(s: &str) -> Option<u32> {
    if s.chars().all(|c| c.is_ascii_digit()) {
        s.parse::<u32>().ok()
    } else {
        parse_roman_numeral(s)
    }
}

fn cjk_digit_value(ch: char) -> Option<u32> {
    match ch {
        '零' | '〇' => Some(0),
        '一' => Some(1),
        '二' => Some(2),
        '三' => Some(3),
        '四' => Some(4),
        '五' => Some(5),
        '六' => Some(6),
        '七' => Some(7),
        '八' => Some(8),
        '九' => Some(9),
        _ => None,
    }
}

fn parse_cjk_numeral(s: &str) -> Option<u32> {
    if s.is_empty() {
        return None;
    }
    let has_multiplier = s.chars().any(|c| matches!(c, '十' | '百' | '千'));
    if !has_multiplier {
        let mut val: u32 = 0;
        for ch in s.chars() {
            let d = cjk_digit_value(ch)?;
            val = val.checked_mul(10)?.checked_add(d)?;
        }
        return Some(val);
    }

    let mut total: u32 = 0;
    let mut current: u32 = 0;
    let mut has_digit = false;
    for ch in s.chars() {
        match ch {
            '零' | '〇' => {
                has_digit = false;
            }
            '十' => {
                let factor = if has_digit { current } else { 1 };
                total = total.checked_add(factor.checked_mul(10)?)?;
                current = 0;
                has_digit = false;
            }
            '百' => {
                let factor = if has_digit { current } else { 1 };
                total = total.checked_add(factor.checked_mul(100)?)?;
                current = 0;
                has_digit = false;
            }
            '千' => {
                let factor = if has_digit { current } else { 1 };
                total = total.checked_add(factor.checked_mul(1000)?)?;
                current = 0;
                has_digit = false;
            }
            other => {
                current = cjk_digit_value(other)?;
                has_digit = true;
            }
        }
    }
    if has_digit {
        total = total.checked_add(current)?;
    }
    Some(total)
}

fn parse_cjk_or_arabic(s: &str) -> Option<u32> {
    if s.chars().all(|c| c.is_ascii_digit()) {
        s.parse::<u32>().ok()
    } else {
        parse_cjk_numeral(s)
    }
}

fn average_body_chars(lines: &[&str], headings: &[DetectedTxtHeading]) -> usize {
    if headings.len() < 2 {
        return 0;
    }
    let mut total_body_chars = 0usize;
    let intervals = headings.len() - 1;
    for pair in headings.windows(2) {
        let start = pair[0].body_start_index;
        let end = pair[1].line_index;
        if start < end {
            let body_chars: usize =
                lines[start..end].iter().map(|line| line.trim().chars().count()).sum();
            total_body_chars += body_chars;
        }
    }
    total_body_chars / intervals
}

fn candidate_heading_text<'a>(
    lines: &[&'a str],
    idx: usize,
    require_next_blank: bool,
) -> Option<&'a str> {
    let trimmed = lines[idx].trim();
    if trimmed.is_empty() || trimmed.chars().count() > 100 {
        return None;
    }
    if trimmed.ends_with(',') || trimmed.ends_with(';') {
        return None;
    }
    let prev_is_blank = idx == 0 || lines[idx - 1].trim().is_empty();
    if !prev_is_blank {
        return None;
    }
    if require_next_blank {
        let next_is_blank = idx + 1 == lines.len() || lines[idx + 1].trim().is_empty();
        if !next_is_blank {
            return None;
        }
    }
    Some(trimmed)
}

fn is_setext_underline(line: &str) -> bool {
    let trimmed = line.trim();
    let count = trimmed.chars().count();
    if count < 3 {
        return false;
    }
    trimmed.chars().all(|c| c == '=') || trimmed.chars().all(|c| c == '-')
}

fn detect_txt_headings(lines: &[&str]) -> Vec<DetectedTxtHeading> {
    // Tier 1: Language-agnostic structural prefix-repetition + monotonic sequence mining.
    let prefix_re = txt_prefix_numeral_regex();
    let enclosed_re = txt_enclosed_numeral_regex();
    let mut groups: HashMap<StructuralGroupKey, Vec<StructuralMatch>> = HashMap::new();

    for idx in 0..lines.len() {
        let Some(trimmed) = candidate_heading_text(lines, idx, true) else {
            continue;
        };
        if let Some(caps) = prefix_re.captures(trimmed) {
            if let Some(number) = parse_roman_or_arabic(&caps[2]) {
                let key = StructuralGroupKey::Prefix(caps[1].to_lowercase());
                groups.entry(key).or_default().push(StructuralMatch {
                    heading: DetectedTxtHeading {
                        line_index: idx,
                        body_start_index: idx + 1,
                        title: trimmed.to_string(),
                    },
                    number,
                });
                continue;
            }
        }
        if let Some(caps) = enclosed_re.captures(trimmed) {
            if let (Some(prefix_ch), Some(number), Some(suffix_ch)) =
                (caps[1].chars().next(), parse_cjk_or_arabic(&caps[2]), caps[3].chars().next())
            {
                let key = StructuralGroupKey::Enclosed(prefix_ch, suffix_ch);
                groups.entry(key).or_default().push(StructuralMatch {
                    heading: DetectedTxtHeading {
                        line_index: idx,
                        body_start_index: idx + 1,
                        title: trimmed.to_string(),
                    },
                    number,
                });
            }
        }
    }

    let mut tier1: Vec<DetectedTxtHeading> = Vec::new();
    for matches in groups.into_values() {
        if matches.len() < 2 {
            continue;
        }
        let is_non_decreasing = matches.windows(2).all(|w| w[1].number >= w[0].number);
        let has_increase = matches
            .first()
            .zip(matches.last())
            .is_some_and(|(first, last)| first.number < last.number);
        if !is_non_decreasing || !has_increase {
            continue;
        }
        let headings: Vec<DetectedTxtHeading> = matches.into_iter().map(|m| m.heading).collect();
        if average_body_chars(lines, &headings) >= 100 {
            tier1.extend(headings);
        }
    }
    if tier1.len() >= 2 {
        tier1.sort_by_key(|h| h.line_index);
        return tier1;
    }

    // Tier 2: Setext underlined headings (`===+` or `---+`).
    let mut tier2: Vec<DetectedTxtHeading> = Vec::new();
    for idx in 0..lines.len().saturating_sub(1) {
        let Some(trimmed) = candidate_heading_text(lines, idx, false) else {
            continue;
        };
        if !is_setext_underline(lines[idx + 1]) {
            continue;
        }
        let after_underline_blank = idx + 2 >= lines.len() || lines[idx + 2].trim().is_empty();
        if after_underline_blank {
            tier2.push(DetectedTxtHeading {
                line_index: idx,
                body_start_index: idx + 2,
                title: trimmed.to_string(),
            });
        }
    }
    if tier2.len() >= 2 {
        return tier2;
    }

    // Tier 3: Bare Roman or Arabic numerals surrounded by blank lines,
    // strictly increasing and with average body >= 100 chars.
    let bare_re = txt_bare_numeral_regex();
    let mut roman_matches: Vec<StructuralMatch> = Vec::new();
    let mut arabic_matches: Vec<StructuralMatch> = Vec::new();
    for idx in 0..lines.len() {
        let Some(trimmed) = candidate_heading_text(lines, idx, true) else {
            continue;
        };
        if !bare_re.is_match(trimmed) {
            continue;
        }
        let token = trimmed.trim_end_matches('.');
        if token.chars().all(|c| c.is_ascii_digit()) {
            if let Ok(number) = token.parse::<u32>() {
                arabic_matches.push(StructuralMatch {
                    heading: DetectedTxtHeading {
                        line_index: idx,
                        body_start_index: idx + 1,
                        title: trimmed.to_string(),
                    },
                    number,
                });
            }
        } else if let Some(number) = parse_roman_numeral(token) {
            roman_matches.push(StructuralMatch {
                heading: DetectedTxtHeading {
                    line_index: idx,
                    body_start_index: idx + 1,
                    title: trimmed.to_string(),
                },
                number,
            });
        }
    }

    let validate_bare = |matches: Vec<StructuralMatch>| -> Option<Vec<DetectedTxtHeading>> {
        if matches.len() < 2 || !matches.windows(2).all(|w| w[1].number > w[0].number) {
            return None;
        }
        let headings: Vec<DetectedTxtHeading> = matches.into_iter().map(|m| m.heading).collect();
        if average_body_chars(lines, &headings) >= 100 {
            Some(headings)
        } else {
            None
        }
    };

    if let Some(headings) = validate_bare(roman_matches) {
        return headings;
    }
    if let Some(headings) = validate_bare(arabic_matches) {
        return headings;
    }

    Vec::new()
}

#[derive(Debug, Default)]
struct GutenbergExtracted<'a> {
    body: &'a str,
    title: Option<String>,
    author: Option<String>,
    language: Option<String>,
}

fn gutenberg_start_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)^\*{3}\s*START OF (?:THE|THIS) PROJECT GUTENBERG EBOOK[^*]*\*{3}$")
            .expect("valid gutenberg start regex")
    })
}

fn gutenberg_end_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)^\*{3}\s*END OF (?:THE|THIS) PROJECT GUTENBERG EBOOK[^*]*\*{3}$")
            .expect("valid gutenberg end regex")
    })
}

fn normalize_language_code(raw: &str) -> String {
    let trimmed = raw.trim();
    let lower = trimmed.to_ascii_lowercase();
    match lower.as_str() {
        "english" => "en".to_string(),
        "spanish" | "español" | "espanol" => "es".to_string(),
        "french" | "français" | "francais" => "fr".to_string(),
        "german" | "deutsch" => "de".to_string(),
        "italian" | "italiano" => "it".to_string(),
        "portuguese" | "português" | "portugues" => "pt".to_string(),
        "dutch" | "nederlands" => "nl".to_string(),
        "russian" => "ru".to_string(),
        "japanese" => "ja".to_string(),
        "chinese" => "zh".to_string(),
        "latin" => "la".to_string(),
        "greek" => "el".to_string(),
        _ => {
            if (2..=10).contains(&trimmed.len())
                && trimmed.chars().all(|c| c.is_ascii_alphanumeric() || c == '-')
            {
                lower
            } else {
                "en".to_string()
            }
        }
    }
}

fn strip_gutenberg_boilerplate(text: &str) -> GutenbergExtracted<'_> {
    let start_re = gutenberg_start_regex();
    let end_re = gutenberg_end_regex();

    let mut start_line_end: Option<usize> = None;
    let mut start_line_start: Option<usize> = None;
    let mut end_line_start: Option<usize> = None;

    let mut offset = 0usize;
    for segment in text.split_inclusive('\n') {
        let trimmed = segment.trim();
        if start_line_end.is_none() && start_re.is_match(trimmed) {
            start_line_start = Some(offset);
            start_line_end = Some(offset + segment.len());
        } else if end_re.is_match(trimmed) {
            // Only record an END marker if we either already saw START or no START exists.
            end_line_start = Some(offset);
            break;
        }
        offset += segment.len();
    }

    let mut extracted = GutenbergExtracted { body: text, ..Default::default() };

    if let Some(preamble_end) = start_line_start {
        let preamble = &text[..preamble_end];
        for line in preamble.lines() {
            let trimmed = line.trim();
            if let Some((raw_key, raw_val)) = trimmed.split_once(':') {
                let key = raw_key.trim().to_ascii_lowercase();
                let val = raw_val.trim();
                if val.is_empty() {
                    continue;
                }
                match key.as_str() {
                    "title" if extracted.title.is_none() => {
                        extracted.title = Some(val.to_string());
                    }
                    "author" if extracted.author.is_none() => {
                        extracted.author = Some(val.to_string());
                    }
                    "language" if extracted.language.is_none() => {
                        extracted.language = Some(normalize_language_code(val));
                    }
                    _ => {}
                }
            }
        }
    }

    let slice_start = start_line_end.unwrap_or(0);
    let slice_end = end_line_start.filter(|&e| e >= slice_start).unwrap_or(text.len());
    if start_line_end.is_some() || end_line_start.is_some() {
        let candidate = &text[slice_start..slice_end];
        if !candidate.trim().is_empty() {
            extracted.body = candidate.trim_matches('\n');
        }
    }

    extracted
}

fn is_scene_break(line: &str) -> bool {
    let trimmed = line.trim();
    if trimmed.is_empty() {
        return false;
    }
    let compact: Vec<char> = trimmed.chars().filter(|c| !c.is_whitespace()).collect();
    if compact.len() < 3 {
        return false;
    }
    let first = compact[0];
    matches!(first, '*' | '-' | '~' | '_' | '•' | '·') && compact.iter().all(|&c| c == first)
}

/// Heuristic to detect hard-wrapped plain text (e.g. Project Gutenberg 72-col):
/// returns `true` when >= 45% of non-final lines in multi-line paragraphs are
/// 50–85 characters long and do not end with sentence-ending punctuation.
fn is_hard_wrapped_txt(text: &str) -> bool {
    let mut total_non_final = 0usize;
    let mut wrapped_like = 0usize;
    let mut current: Vec<&str> = Vec::new();

    let inspect_para = |buf: &mut Vec<&str>, total: &mut usize, wrapped: &mut usize| {
        if buf.len() >= 2 {
            for line in &buf[..buf.len() - 1] {
                let trimmed = line.trim_end();
                let len = trimmed.chars().count();
                let last_char = trimmed.chars().last();
                let ends_sentence =
                    matches!(last_char, Some('.' | '?' | '!' | ':' | '»' | '\u{201D}' | '"'));
                *total += 1;
                if (50..=85).contains(&len) && !ends_sentence {
                    *wrapped += 1;
                }
            }
        }
        buf.clear();
    };

    for line in text.lines() {
        if line.trim().is_empty() || is_scene_break(line) {
            inspect_para(&mut current, &mut total_non_final, &mut wrapped_like);
        } else {
            current.push(line);
        }
    }
    inspect_para(&mut current, &mut total_non_final, &mut wrapped_like);

    total_non_final >= 2 && (wrapped_like * 100) >= (total_non_final * 45)
}

fn should_preserve_line_break_in_reflow(prev_line: &str, curr_line: &str) -> bool {
    // Preserve intentional indentation (poetry, verse, epigraphs, block quotes).
    let prev_indented = prev_line.starts_with(' ') || prev_line.starts_with('\t');
    let curr_indented = curr_line.starts_with(' ') || curr_line.starts_with('\t');
    if prev_indented || curr_indented {
        return true;
    }

    // Preserve dialogue lines starting with dashes or opening quotes.
    let curr_trimmed = curr_line.trim_start();
    if matches!(
        curr_trimmed.chars().next(),
        Some('\u{2014}' | '\u{2013}' | '-' | '"' | '\u{201C}' | '«')
    ) {
        return true;
    }

    // Preserve short intentional lines (< 45 chars).
    if prev_line.trim_end().chars().count() < 45 {
        return true;
    }

    false
}

fn convert_txt(
    text: &str,
    fallback_title: &str,
) -> (PackagedMetadata, Vec<Chapter>, Vec<TocEntry>) {
    let gutenberg = strip_gutenberg_boilerplate(text);
    let body = gutenberg.body;
    let resolved_title = gutenberg
        .title
        .filter(|t| !t.trim().is_empty())
        .unwrap_or_else(|| fallback_title.to_string());
    let resolved_language =
        gutenberg.language.filter(|l| !l.trim().is_empty()).unwrap_or_else(|| "en".to_string());
    let reflow = is_hard_wrapped_txt(body);

    let lines: Vec<&str> = body.lines().collect();
    let headings = detect_txt_headings(&lines);

    let mut chapters: Vec<Chapter> = Vec::new();
    let mut toc: Vec<TocEntry> = Vec::new();

    if headings.len() >= 2 {
        let mut chapter_num = 0usize;

        // Leading preamble before the first detected chapter heading, if any.
        let preamble = lines[..headings[0].line_index].join("\n");
        if !preamble.trim().is_empty() {
            chapter_num += 1;
            let id = format!("ch{:03}", chapter_num);
            let href = format!("{}.xhtml", id);
            let body_xhtml = format!(
                "<h1>{}</h1>\n{}",
                escape_xml(&resolved_title),
                render_txt_paragraphs(&preamble, reflow)
            );
            chapters.push(Chapter {
                id,
                href: href.clone(),
                title: resolved_title.clone(),
                body_xhtml,
            });
            toc.push(TocEntry { level: 1, title: resolved_title.clone(), href });
        }

        for (pos, heading) in headings.iter().enumerate() {
            let end_idx = headings.get(pos + 1).map(|h| h.line_index).unwrap_or(lines.len());
            let body_text = if heading.body_start_index < end_idx {
                lines[heading.body_start_index..end_idx].join("\n")
            } else {
                String::new()
            };

            chapter_num += 1;
            let id = format!("ch{:03}", chapter_num);
            let href = format!("{}.xhtml", id);
            let body_xhtml = format!(
                "<h1>{}</h1>\n{}",
                escape_xml(&heading.title),
                render_txt_paragraphs(&body_text, reflow)
            );
            chapters.push(Chapter {
                id,
                href: href.clone(),
                title: heading.title.clone(),
                body_xhtml,
            });
            toc.push(TocEntry { level: 1, title: heading.title.clone(), href });
        }
    } else if body.chars().count() > TXT_LARGE_DOC_THRESHOLD_CHARS {
        // Large chapterless .txt fallback: split cleanly on paragraph boundaries
        // into ~45,000-char chunks so pagination stays responsive.
        let chunks = split_txt_into_paragraph_chunks(body, TXT_CHUNK_TARGET_CHARS);
        for (idx, chunk) in chunks.into_iter().enumerate() {
            let num = idx + 1;
            let id = format!("ch{:03}", num);
            let href = format!("{}.xhtml", id);
            let chunk_title = format!("{} ({})", resolved_title, num);
            let body_xhtml = format!(
                "<h1>{}</h1>\n{}",
                escape_xml(&chunk_title),
                render_txt_paragraphs(&chunk, reflow)
            );
            chapters.push(Chapter {
                id,
                href: href.clone(),
                title: chunk_title.clone(),
                body_xhtml,
            });
            toc.push(TocEntry { level: 1, title: chunk_title, href });
        }
    } else {
        let id = "ch001".to_string();
        let href = "ch001.xhtml".to_string();
        let paragraphs = render_txt_paragraphs(body, reflow);
        let body_xhtml = format!("<h1>{}</h1>\n{}", escape_xml(&resolved_title), paragraphs);
        chapters.push(Chapter {
            id,
            href: href.clone(),
            title: resolved_title.clone(),
            body_xhtml,
        });
        toc.push(TocEntry { level: 1, title: resolved_title.clone(), href });
    }

    let isbn_scan_slice: String = text.chars().take(ISBN_SCAN_CHARS).collect();
    let isbn13 = extract_isbn_from_text(&isbn_scan_slice);

    let metadata = PackagedMetadata {
        title: resolved_title,
        author: gutenberg.author.as_deref().and_then(normalize_author_name),
        language: resolved_language,
        description: None,
        isbn13,
        source_url: None,
        series: None,
        series_index: None,
    };

    (metadata, chapters, toc)
}

pub(crate) fn convert_txt_body_to_chapters(
    text: &str,
    fallback_title: &str,
) -> (Vec<Chapter>, Vec<TocEntry>) {
    let (_, chapters, toc) = convert_txt(text, fallback_title);
    (chapters, toc)
}

fn split_txt_into_paragraph_chunks(text: &str, target_chars: usize) -> Vec<String> {
    let mut paragraphs: Vec<String> = Vec::new();
    let mut current_para: Vec<&str> = Vec::new();
    for line in text.lines() {
        if line.trim().is_empty() {
            if !current_para.is_empty() {
                paragraphs.push(current_para.join("\n"));
                current_para.clear();
            }
        } else {
            current_para.push(line);
        }
    }
    if !current_para.is_empty() {
        paragraphs.push(current_para.join("\n"));
    }

    let mut chunks: Vec<String> = Vec::new();
    let mut current_chunk = String::new();
    let mut current_len = 0usize;

    for para in paragraphs {
        let para_len = para.chars().count();
        if current_len > 0 && current_len + para_len + 2 > target_chars {
            chunks.push(std::mem::take(&mut current_chunk));
            current_len = 0;
        }
        if !current_chunk.is_empty() {
            current_chunk.push_str("\n\n");
            current_len += 2;
        }
        current_chunk.push_str(&para);
        current_len += para_len;
    }

    if !current_chunk.is_empty() {
        chunks.push(current_chunk);
    }

    if chunks.is_empty() {
        chunks.push(String::new());
    }

    chunks
}

fn render_txt_paragraphs(text: &str, reflow: bool) -> String {
    let mut out = String::new();
    let mut current: Vec<&str> = Vec::new();

    let flush = |buf: &mut Vec<&str>, target: &mut String| {
        if buf.is_empty() {
            return;
        }
        target.push_str("<p>");
        for (i, line) in buf.iter().enumerate() {
            if i == 0 {
                target.push_str(&escape_xml(line.trim_end()));
            } else if reflow && !should_preserve_line_break_in_reflow(buf[i - 1], line) {
                target.push(' ');
                target.push_str(&escape_xml(line.trim()));
            } else {
                target.push_str("<br/>");
                target.push_str(&escape_xml(line.trim_end()));
            }
        }
        target.push_str("</p>\n");
        buf.clear();
    };

    for line in text.lines() {
        if line.trim().is_empty() {
            flush(&mut current, &mut out);
        } else if is_scene_break(line) {
            flush(&mut current, &mut out);
            out.push_str("<hr class=\"scene-break\"/>\n");
        } else {
            current.push(line);
        }
    }
    flush(&mut current, &mut out);

    if out.is_empty() {
        out.push_str("<p></p>\n");
    }
    out
}

// ─── Markdown (.md / .markdown) via pulldown-cmark ───────────────────────────

#[derive(Default)]
struct Frontmatter {
    title: Option<String>,
    author: Option<String>,
    language: Option<String>,
    description: Option<String>,
    cover: Option<String>,
    isbn13: Option<String>,
}

fn parse_yaml_frontmatter(text: &str) -> (Frontmatter, &str) {
    let mut fm = Frontmatter::default();
    let Some(after_open) = text.strip_prefix("---\n") else {
        return (fm, text);
    };

    let mut close_offset: Option<usize> = None;
    let mut rest_start: Option<usize> = None;
    let mut cursor = 0usize;
    for line in after_open.split_inclusive('\n') {
        let trimmed = line.trim();
        if trimmed == "---" || trimmed == "..." {
            close_offset = Some(cursor);
            rest_start = Some(cursor + line.len());
            break;
        }
        cursor += line.len();
    }

    let (Some(end), Some(body_start)) = (close_offset, rest_start) else {
        return (fm, text);
    };

    let block = &after_open[..end];
    for line in block.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() || trimmed.starts_with('#') {
            continue;
        }
        if let Some((raw_key, raw_val)) = trimmed.split_once(':') {
            let key = raw_key.trim().to_ascii_lowercase();
            let val = unquote_yaml_scalar(raw_val.trim());
            if val.is_empty() {
                continue;
            }
            match key.as_str() {
                "title" => fm.title = Some(val),
                "author" | "creator" => fm.author = Some(val),
                "language" | "lang" => fm.language = Some(val),
                "description" | "summary" => fm.description = Some(val),
                "cover" | "cover-image" | "cover_image" => fm.cover = Some(val),
                "isbn" | "isbn13" | "isbn-13" | "isbn10" | "isbn-10" if fm.isbn13.is_none() => {
                    fm.isbn13 = normalize_isbn_candidate(&val);
                }
                _ => {}
            }
        }
    }

    (fm, &after_open[body_start..])
}

fn unquote_yaml_scalar(val: &str) -> String {
    if val.len() >= 2
        && ((val.starts_with('"') && val.ends_with('"'))
            || (val.starts_with('\'') && val.ends_with('\'')))
    {
        val[1..val.len() - 1].trim().to_string()
    } else {
        val.trim().to_string()
    }
}

/// Extract a leading image target from the very top of a Markdown body (ignoring
/// blank lines and an optional leading `# Title` line).
fn extract_leading_markdown_image(body: &str) -> Option<String> {
    static MD_IMG_RE: OnceLock<Regex> = OnceLock::new();
    static HTML_IMG_RE: OnceLock<Regex> = OnceLock::new();

    let md_img_re = MD_IMG_RE.get_or_init(|| {
        Regex::new(r#"^!\[[^\]]*\]\(\s*(?:<([^>]+)>|([^\s)]+))(?:\s+["'][^"']*["'])?\s*\)$"#)
            .expect("valid md image regex")
    });
    let html_img_re = HTML_IMG_RE
        .get_or_init(|| Regex::new(r"(?is)^<img\b[^>]*>$").expect("valid html img regex"));

    let mut skipped_title = false;
    for line in body.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if let Some(cap) = md_img_re.captures(trimmed) {
            let target = cap.get(1).or_else(|| cap.get(2)).map(|m| m.as_str().trim().to_string());
            return target.filter(|s| !s.is_empty());
        }
        if html_img_re.is_match(trimmed) {
            let attrs = parse_html_attributes(trimmed);
            if let Some((_, src)) = attrs.iter().find(|(k, _)| k.eq_ignore_ascii_case("src")) {
                let decoded = decode_entities_to_plain_text(src);
                if !decoded.trim().is_empty() {
                    return Some(decoded.trim().to_string());
                }
            }
            return None;
        }
        if !skipped_title && trimmed.starts_with("# ") {
            skipped_title = true;
            continue;
        }
        break;
    }
    None
}

/// Locate byte offsets of all top-level (`depth == 0`) `<h1>` opening tags in sanitized HTML.
pub(crate) fn find_top_level_h1_offsets(html: &str) -> Vec<usize> {
    find_top_level_heading_offsets(html, "h1")
}

/// Locate byte offsets of all top-level (`depth == 0`) `<{target_tag}>` opening tags in sanitized HTML.
pub(crate) fn find_top_level_heading_offsets(html: &str, target_tag: &str) -> Vec<usize> {
    let mut offsets = Vec::new();
    let bytes = html.as_bytes();
    let len = bytes.len();
    let mut i = 0usize;
    let mut depth = 0usize;

    while i < len {
        if bytes[i] == b'<' {
            if let Some(rel_end) = find_tag_end(&html[i..]) {
                let tag_start = i;
                let raw_tag = &html[i..=i + rel_end];
                i += rel_end + 1;

                let inner = raw_tag[1..raw_tag.len() - 1].trim();
                if inner.is_empty() || inner.starts_with('!') || inner.starts_with('?') {
                    continue;
                }
                if let Some(close_rest) = inner.strip_prefix('/') {
                    let tag_name =
                        close_rest.split_whitespace().next().unwrap_or("").to_ascii_lowercase();
                    if !tag_name.is_empty()
                        && !VOID_HTML_TAGS.contains(&tag_name.as_str())
                        && !DROPPED_HTML_TAGS.contains(&tag_name.as_str())
                    {
                        depth = depth.saturating_sub(1);
                    }
                    continue;
                }

                let explicit_self_close = inner.ends_with('/');
                let tag_body = inner.trim_end_matches('/').trim();
                let name_end = tag_body.find(|c: char| c.is_whitespace()).unwrap_or(tag_body.len());
                let tag_name = tag_body[..name_end].to_ascii_lowercase();

                if tag_name.is_empty() || DROPPED_HTML_TAGS.contains(&tag_name.as_str()) {
                    continue;
                }
                let is_void = VOID_HTML_TAGS.contains(&tag_name.as_str()) || explicit_self_close;
                if depth == 0 && tag_name == target_tag && !is_void {
                    offsets.push(tag_start);
                }
                if !is_void {
                    depth += 1;
                }
                continue;
            }
        }
        i += 1;
    }

    offsets
}

fn convert_markdown(
    text: &str,
    fallback_title: &str,
    base_dir: Option<&Path>,
) -> (PackagedMetadata, Vec<Chapter>, Vec<TocEntry>, Vec<EmbeddedAsset>, Option<CoverAsset>) {
    let (fm, body) = parse_yaml_frontmatter(text);

    // Try extracting cover from YAML frontmatter `cover:`, else leading image at top of doc.
    let extracted_cover =
        fm.cover.as_deref().and_then(|src| resolve_cover_asset(src, base_dir)).or_else(|| {
            extract_leading_markdown_image(body).and_then(|src| resolve_cover_asset(&src, base_dir))
        });

    let options = CmarkOptions::ENABLE_TABLES
        | CmarkOptions::ENABLE_STRIKETHROUGH
        | CmarkOptions::ENABLE_TASKLISTS
        | CmarkOptions::ENABLE_FOOTNOTES;
    let parser = CmarkParser::new_ext(body, options);
    let mut raw_html = String::with_capacity(body.len());
    cmark_html::push_html(&mut raw_html, parser);

    // Sanitize with ammonia (html5ever) so any inline HTML inside Markdown is safe
    // and normalized, then convert to strict XHTML with deterministic h1-h3 ids.
    let cleaned_html = clean_html_with_ammonia(&raw_html);
    let mut assets = AssetCollector::new(base_dir);
    let h1_offsets = find_top_level_h1_offsets(&cleaned_html);

    let mut chapters: Vec<Chapter> = Vec::new();
    let mut toc: Vec<TocEntry> = Vec::new();
    let mut heading_counter = 0usize;

    let language = fm.language.filter(|s| !s.is_empty()).unwrap_or_else(|| "en".to_string());

    let title = if h1_offsets.len() >= 2 {
        let mut chapter_num = 0usize;
        let preamble = &cleaned_html[..h1_offsets[0]];
        let has_preamble = !strip_tags_to_plain_text(preamble).is_empty()
            || preamble.to_ascii_lowercase().contains("<img");

        // Pre-compute first H1 title for fallback book title if frontmatter has none.
        let first_h1_slice = &cleaned_html[h1_offsets[0]..h1_offsets[1]];
        let first_h1_title = extract_first_h1_text(first_h1_slice);
        let resolved_title = fm
            .title
            .filter(|s| !s.is_empty())
            .or(first_h1_title)
            .unwrap_or_else(|| fallback_title.to_string());

        if has_preamble {
            chapter_num += 1;
            let id = format!("ch{:03}", chapter_num);
            let href = format!("{}.xhtml", id);
            let mut intro_toc = Vec::new();
            let body_xhtml = normalize_to_strict_xhtml_for_chapter(
                preamble,
                &href,
                &mut intro_toc,
                &mut heading_counter,
                &mut assets,
                false,
            );
            if intro_toc.is_empty() {
                toc.push(TocEntry { level: 1, title: resolved_title.clone(), href: href.clone() });
            } else {
                toc.extend(intro_toc);
            }
            chapters.push(Chapter {
                id,
                href,
                title: resolved_title.clone(),
                body_xhtml: if body_xhtml.trim().is_empty() {
                    "<p></p>\n".to_string()
                } else {
                    body_xhtml
                },
            });
        }

        for (idx, &start) in h1_offsets.iter().enumerate() {
            let end = h1_offsets.get(idx + 1).copied().unwrap_or(cleaned_html.len());
            let slice = &cleaned_html[start..end];
            chapter_num += 1;
            let id = format!("ch{:03}", chapter_num);
            let href = format!("{}.xhtml", id);
            let mut ch_toc = Vec::new();
            let body_xhtml = normalize_to_strict_xhtml_for_chapter(
                slice,
                &href,
                &mut ch_toc,
                &mut heading_counter,
                &mut assets,
                true,
            );
            let ch_title = ch_toc
                .iter()
                .find(|entry| entry.level == 1)
                .map(|entry| entry.title.clone())
                .unwrap_or_else(|| format!("Chapter {}", chapter_num));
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

        resolved_title
    } else {
        let html_body = normalize_to_strict_xhtml_for_chapter(
            &cleaned_html,
            "ch001.xhtml",
            &mut toc,
            &mut heading_counter,
            &mut assets,
            false,
        );

        let first_h1 = toc.iter().find(|entry| entry.level == 1).map(|entry| entry.title.clone());
        let resolved_title = fm
            .title
            .filter(|s| !s.is_empty())
            .or(first_h1)
            .unwrap_or_else(|| fallback_title.to_string());

        if toc.is_empty() {
            toc.push(TocEntry {
                level: 1,
                title: resolved_title.clone(),
                href: "ch001.xhtml".to_string(),
            });
        }

        chapters.push(Chapter {
            id: "ch001".to_string(),
            href: "ch001.xhtml".to_string(),
            title: resolved_title.clone(),
            body_xhtml: if html_body.trim().is_empty() {
                "<p></p>\n".to_string()
            } else {
                html_body
            },
        });

        resolved_title
    };

    let isbn13 = fm.isbn13.or_else(|| {
        let head: String = body.chars().take(ISBN_SCAN_CHARS).collect();
        extract_isbn_from_text(&head)
    });

    let metadata = PackagedMetadata {
        title,
        author: fm.author.as_deref().and_then(normalize_author_name),
        language,
        description: fm.description.filter(|s| !s.is_empty()),
        isbn13,
        source_url: None,
        series: None,
        series_index: None,
    };

    (metadata, chapters, toc, assets.into_assets(), extracted_cover)
}

fn extract_first_h1_text(html_slice: &str) -> Option<String> {
    static H1_RE: OnceLock<Regex> = OnceLock::new();
    let re = H1_RE.get_or_init(|| Regex::new(r"(?is)<h1\b[^>]*>(.*?)</h1>").expect("valid h1 re"));
    re.captures(html_slice)
        .and_then(|c| c.get(1))
        .map(|m| strip_tags_to_plain_text(m.as_str()))
        .filter(|s| !s.is_empty())
}

// ─── HTML (.html / .htm) via ammonia (html5ever) + strict XHTML serializer ───

pub(crate) fn clean_html_with_ammonia(raw_html: &str) -> String {
    ammonia::Builder::default()
        .add_generic_attributes(["id", "class"])
        .add_url_schemes(["data"])
        .clean(raw_html)
        .to_string()
}

pub(crate) fn strip_tags_to_plain_text(html: &str) -> String {
    static TAG_RE: OnceLock<Regex> = OnceLock::new();
    let re = TAG_RE.get_or_init(|| Regex::new(r"<[^>]*>").expect("valid tag regex"));
    let stripped = re.replace_all(html, "");
    decode_entities_to_plain_text(&stripped).split_whitespace().collect::<Vec<_>>().join(" ")
}

fn extract_html_cover_from_body(raw_body: &str, base_dir: Option<&Path>) -> Option<CoverAsset> {
    static IMG_RE: OnceLock<Regex> = OnceLock::new();
    let img_re = IMG_RE.get_or_init(|| Regex::new(r"(?is)<img\b[^>]*>").expect("valid img re"));

    for m in img_re.find_iter(raw_body) {
        let attrs = parse_html_attributes(m.as_str());
        let src = attrs
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case("src"))
            .map(|(_, v)| decode_entities_to_plain_text(v));
        let Some(src) = src.filter(|s| !s.trim().is_empty()) else {
            continue;
        };

        let is_cover_like = attrs.iter().any(|(k, v)| {
            if k.eq_ignore_ascii_case("alt")
                || k.eq_ignore_ascii_case("src")
                || k.eq_ignore_ascii_case("class")
                || k.eq_ignore_ascii_case("id")
            {
                let lower = v.to_ascii_lowercase();
                lower.contains("cover") || lower.contains("portada") || lower.contains("cubierta")
            } else {
                false
            }
        });
        if is_cover_like {
            if let Some(cover) = resolve_cover_asset(&src, base_dir) {
                return Some(cover);
            }
        }
    }
    None
}

fn clean_html_title(raw: &str) -> Option<String> {
    static PG_PREFIX_RE: OnceLock<Regex> = OnceLock::new();
    static PG_SUFFIX_RE: OnceLock<Regex> = OnceLock::new();

    let prefix_re = PG_PREFIX_RE.get_or_init(|| {
        Regex::new(r"(?i)^the\s+project\s+gutenberg\s+ebook\s+of\s+")
            .expect("valid pg title prefix regex")
    });
    let suffix_re = PG_SUFFIX_RE.get_or_init(|| {
        Regex::new(r"(?i)\s*(?:\||[-\u{2013}\u{2014}])\s*project\s+gutenberg\s*$")
            .expect("valid pg title suffix regex")
    });

    let trimmed = raw.trim();
    let without_suffix = suffix_re.replace(trimmed, "");
    let without_prefix = prefix_re.replace(without_suffix.trim(), "");
    let cleaned = without_prefix.trim();
    if cleaned.is_empty() {
        None
    } else {
        Some(cleaned.to_string())
    }
}

fn normalize_dc_creator(raw: &str) -> Option<String> {
    static LIFE_DATES_RE: OnceLock<Regex> = OnceLock::new();
    let dates_re = LIFE_DATES_RE.get_or_init(|| {
        Regex::new(
            r"(?i),\s*(?:(?:ca\.?|b\.?|d\.?|fl\.?)\s*)?\d{3,4}\??(?:\s*[-\u{2013}\u{2014}]\s*(?:\d{3,4}\??)?)?\s*$",
        )
        .expect("valid dc creator life dates regex")
    });
    let without_dates = dates_re.replace(raw.trim(), "");
    normalize_author_name(without_dates.trim())
}

fn extract_author_from_pg_html_fragment(fragment: &str) -> Option<String> {
    static BLOCK_BREAK_RE: OnceLock<Regex> = OnceLock::new();
    let break_re = BLOCK_BREAK_RE.get_or_init(|| {
        Regex::new(r"(?i)</?(?:br|p|div|li|tr|h[1-6])\b[^>]*>").expect("valid block break regex")
    });
    let broken = break_re.replace_all(fragment, "\n");
    for line in broken.lines() {
        let plain = strip_tags_to_plain_text(line);
        if let Some((raw_key, raw_val)) = plain.split_once(':') {
            if raw_key.trim().eq_ignore_ascii_case("author") {
                if let Some(norm) = normalize_author_name(raw_val.trim()) {
                    return Some(norm);
                }
            }
        }
    }
    None
}

fn is_pg_boilerplate_attrs(attrs: &[(String, String)]) -> bool {
    attrs.iter().any(|(k, v)| {
        if k.eq_ignore_ascii_case("id") {
            let trimmed = v.trim();
            trimmed.eq_ignore_ascii_case("pg-header") || trimmed.eq_ignore_ascii_case("pg-footer")
        } else if k.eq_ignore_ascii_case("class") {
            v.split_whitespace().any(|cls| cls.eq_ignore_ascii_case("pg-boilerplate"))
        } else {
            false
        }
    })
}

fn strip_pg_boilerplate_elements(html: &str) -> (String, Option<String>) {
    let bytes = html.as_bytes();
    let len = bytes.len();
    let mut out = String::with_capacity(len);
    let mut extracted_author: Option<String> = None;
    let mut i = 0usize;

    while i < len {
        if bytes[i] == b'<' {
            if let Some(rel_end) = find_tag_end(&html[i..]) {
                let raw_tag = &html[i..=i + rel_end];
                let inner = raw_tag[1..raw_tag.len() - 1].trim();
                let is_open = !inner.is_empty()
                    && !inner.starts_with('/')
                    && !inner.starts_with('!')
                    && !inner.starts_with('?')
                    && !inner.ends_with('/');

                if is_open {
                    let tag_name = inner
                        .split(|c: char| c.is_whitespace() || c == '/')
                        .next()
                        .unwrap_or("")
                        .to_ascii_lowercase();
                    if !tag_name.is_empty() && !VOID_HTML_TAGS.contains(&tag_name.as_str()) {
                        let attrs = parse_html_attributes(raw_tag);
                        if is_pg_boilerplate_attrs(&attrs) {
                            let block_start = i;
                            let mut j = i + rel_end + 1;
                            let mut depth = 1usize;

                            while j < len && depth > 0 {
                                let Some(rel_lt) = html[j..].find('<') else {
                                    j = len;
                                    break;
                                };
                                let next_lt = j + rel_lt;
                                let Some(sub_rel_end) = find_tag_end(&html[next_lt..]) else {
                                    j = len;
                                    break;
                                };
                                let sub_tag = &html[next_lt..=next_lt + sub_rel_end];
                                let sub_inner = sub_tag[1..sub_tag.len() - 1].trim();
                                if let Some(close_rest) = sub_inner.strip_prefix('/') {
                                    let close_name = close_rest
                                        .split_whitespace()
                                        .next()
                                        .unwrap_or("")
                                        .to_ascii_lowercase();
                                    if close_name == tag_name {
                                        depth -= 1;
                                    }
                                } else if !sub_inner.starts_with('!')
                                    && !sub_inner.starts_with('?')
                                    && !sub_inner.ends_with('/')
                                {
                                    let open_name = sub_inner
                                        .split(|c: char| c.is_whitespace() || c == '/')
                                        .next()
                                        .unwrap_or("")
                                        .to_ascii_lowercase();
                                    if open_name == tag_name {
                                        depth += 1;
                                    }
                                }
                                j = next_lt + sub_rel_end + 1;
                            }

                            if extracted_author.is_none() {
                                extracted_author =
                                    extract_author_from_pg_html_fragment(&html[block_start..j]);
                            }
                            i = j;
                            continue;
                        }
                    }
                }

                out.push_str(raw_tag);
                i += rel_end + 1;
                continue;
            }
            out.push('<');
            i += 1;
            continue;
        }

        let next_lt = html[i..].find('<').map(|p| i + p).unwrap_or(len);
        out.push_str(&html[i..next_lt]);
        i = next_lt;
    }

    (out, extracted_author)
}

fn strip_gutenberg_html_boilerplate(raw_body: &str) -> (String, Option<String>) {
    static HTML_PG_START_RE: OnceLock<Regex> = OnceLock::new();
    static HTML_PG_END_RE: OnceLock<Regex> = OnceLock::new();
    static TRAILING_CLOSE_WRAPPERS_RE: OnceLock<Regex> = OnceLock::new();
    static LEADING_OPEN_WRAPPERS_RE: OnceLock<Regex> = OnceLock::new();

    let start_re = HTML_PG_START_RE.get_or_init(|| {
        Regex::new(r"(?i)\*{3}\s*START OF (?:THE|THIS) PROJECT GUTENBERG EBOOK[^*]*\*{3}")
            .expect("valid html pg start regex")
    });
    let end_re = HTML_PG_END_RE.get_or_init(|| {
        Regex::new(r"(?i)\*{3}\s*END OF (?:THE|THIS) PROJECT GUTENBERG EBOOK[^*]*\*{3}")
            .expect("valid html pg end regex")
    });
    let trailing_close_re = TRAILING_CLOSE_WRAPPERS_RE.get_or_init(|| {
        Regex::new(
            r"(?i)^(?:\s|</(?:span|p|pre|div|section|header|h[1-6]|b|strong|i|em)>|<br\s*/?>|<hr\s*/?>)+",
        )
        .expect("valid trailing wrapper regex")
    });
    let leading_open_re = LEADING_OPEN_WRAPPERS_RE.get_or_init(|| {
        Regex::new(
            r"(?i)(?:\s|<(?:span|p|pre|div|section|footer|h[1-6]|b|strong|i|em|br|hr)\b[^>]*>)+$",
        )
        .expect("valid leading wrapper regex")
    });

    let (after_blocks, mut extracted_author) = strip_pg_boilerplate_elements(raw_body);

    let start_match = start_re.find(&after_blocks);
    let mut slice_start = 0usize;
    if let Some(m) = start_match {
        if extracted_author.is_none() {
            extracted_author = extract_author_from_pg_html_fragment(&after_blocks[..m.start()]);
        }
        let mut pos = m.end();
        if let Some(ws_and_close) = trailing_close_re.find(&after_blocks[pos..]) {
            pos += ws_and_close.end();
        }
        slice_start = pos;
    }

    let end_match = end_re.find(&after_blocks[slice_start..]);
    let mut slice_end = after_blocks.len();
    if let Some(m) = end_match {
        let mut pos = slice_start + m.start();
        if let Some(ws_and_open) = leading_open_re.find(&after_blocks[slice_start..pos]) {
            pos = slice_start + ws_and_open.start();
        }
        slice_end = pos;
    }

    if start_match.is_some() || end_match.is_some() {
        let candidate = &after_blocks[slice_start..slice_end];
        if !strip_tags_to_plain_text(candidate).is_empty() {
            return (candidate.to_string(), extracted_author);
        }
    }

    (after_blocks, extracted_author)
}

fn convert_html(
    text: &str,
    fallback_title: &str,
    base_dir: Option<&Path>,
) -> (PackagedMetadata, Vec<Chapter>, Vec<TocEntry>, Vec<EmbeddedAsset>, Option<CoverAsset>) {
    static LANG_RE: OnceLock<Regex> = OnceLock::new();
    static TITLE_RE: OnceLock<Regex> = OnceLock::new();
    static META_RE: OnceLock<Regex> = OnceLock::new();
    static BODY_RE: OnceLock<Regex> = OnceLock::new();
    static HEAD_RE: OnceLock<Regex> = OnceLock::new();
    static DOCTYPE_RE: OnceLock<Regex> = OnceLock::new();

    let lang_re = LANG_RE.get_or_init(|| {
        Regex::new(r#"(?is)<html\b[^>]*\blang\s*=\s*(?:"([^"]+)"|'([^']+)'|([^\s>]+))"#)
            .expect("valid lang regex")
    });
    let title_re = TITLE_RE.get_or_init(|| {
        Regex::new(r"(?is)<title\b[^>]*>(.*?)</title>").expect("valid title regex")
    });
    let meta_re = META_RE.get_or_init(|| Regex::new(r"(?is)<meta\b[^>]*>").expect("valid meta re"));
    let body_re = BODY_RE
        .get_or_init(|| Regex::new(r"(?is)<body\b[^>]*>(.*?)</body>").expect("valid body regex"));
    let head_re = HEAD_RE
        .get_or_init(|| Regex::new(r"(?is)<head\b[^>]*>.*?</head>").expect("valid head regex"));
    let doctype_re =
        DOCTYPE_RE.get_or_init(|| Regex::new(r"(?is)<!DOCTYPE[^>]*>").expect("valid doctype re"));

    let language = lang_re
        .captures(text)
        .and_then(|c| c.get(1).or_else(|| c.get(2)).or_else(|| c.get(3)))
        .map(|m| m.as_str().trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "en".to_string());

    let mut title = title_re
        .captures(text)
        .and_then(|c| c.get(1))
        .map(|m| strip_tags_to_plain_text(m.as_str()))
        .and_then(|t| clean_html_title(&t));

    let mut author: Option<String> = None;
    let mut dc_creator_author: Option<String> = None;
    let mut description: Option<String> = None;
    let mut meta_cover_candidate: Option<String> = None;
    let mut isbn13: Option<String> = None;
    for m in meta_re.find_iter(text) {
        let tag = m.as_str();
        let attrs = parse_html_attributes(tag);
        let name = attrs
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case("name"))
            .map(|(_, v)| v.to_ascii_lowercase());
        let property = attrs
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case("property"))
            .map(|(_, v)| v.to_ascii_lowercase());
        let content = attrs
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case("content"))
            .map(|(_, v)| decode_entities_to_plain_text(v).trim().to_string())
            .filter(|s| !s.is_empty());
        if let Some(content) = content {
            if let Some(name) = name.as_deref() {
                if name == "author" && author.is_none() {
                    author = normalize_author_name(&content);
                } else if name == "dc.creator" && dc_creator_author.is_none() {
                    dc_creator_author = normalize_dc_creator(&content);
                } else if name == "description" && description.is_none() {
                    description = Some(content.clone());
                } else if (name == "cover" || name == "og:image") && meta_cover_candidate.is_none()
                {
                    meta_cover_candidate = Some(content.clone());
                } else if matches!(name, "isbn" | "citation_isbn" | "dc.identifier" | "book:isbn")
                    && isbn13.is_none()
                {
                    isbn13 = normalize_isbn_candidate(&content);
                }
            }
            if let Some(prop) = property.as_deref() {
                if prop == "og:image" && meta_cover_candidate.is_none() {
                    meta_cover_candidate = Some(content.clone());
                } else if prop == "book:isbn" && isbn13.is_none() {
                    isbn13 = normalize_isbn_candidate(&content);
                }
            }
        }
    }

    let raw_body = if let Some(cap) = body_re.captures(text).and_then(|c| c.get(1)) {
        cap.as_str().to_string()
    } else {
        let no_head = head_re.replace_all(text, "");
        let no_doc = doctype_re.replace_all(&no_head, "");
        no_doc.into_owned()
    };

    let (stripped_body, pg_header_author) = strip_gutenberg_html_boilerplate(&raw_body);
    if author.is_none() {
        author = dc_creator_author.or(pg_header_author);
    }

    let extracted_cover = meta_cover_candidate
        .as_deref()
        .and_then(|src| resolve_cover_asset(src, base_dir))
        .or_else(|| extract_html_cover_from_body(&stripped_body, base_dir));

    // Parse & sanitize messy real-world HTML5 via ammonia (backed by html5ever),
    // which handles unclosed <p>/<li>, misnested tags, script/style/iframe/form
    // stripping, event handlers, and HTML5 entity decoding.
    let cleaned_html = clean_html_with_ammonia(&stripped_body);

    let mut toc: Vec<TocEntry> = Vec::new();
    let mut heading_counter = 0usize;
    let mut assets = AssetCollector::new(base_dir);
    let body_xhtml = normalize_to_strict_xhtml_for_chapter(
        &cleaned_html,
        "ch001.xhtml",
        &mut toc,
        &mut heading_counter,
        &mut assets,
        false,
    );

    if title.is_none() {
        title = toc.first().map(|t| t.title.clone());
    }
    let resolved_title = title.unwrap_or_else(|| fallback_title.to_string());

    if toc.is_empty() {
        toc.push(TocEntry {
            level: 1,
            title: resolved_title.clone(),
            href: "ch001.xhtml".to_string(),
        });
    }

    let chapter = Chapter {
        id: "ch001".to_string(),
        href: "ch001.xhtml".to_string(),
        title: resolved_title.clone(),
        body_xhtml: if body_xhtml.trim().is_empty() { "<p></p>\n".to_string() } else { body_xhtml },
    };

    let isbn13 = isbn13.or_else(|| {
        let plain = strip_tags_to_plain_text(&stripped_body);
        let head: String = plain.chars().take(ISBN_SCAN_CHARS).collect();
        extract_isbn_from_text(&head)
    });

    let metadata = PackagedMetadata {
        title: resolved_title,
        author,
        language,
        description,
        isbn13,
        source_url: None,
        series: None,
        series_index: None,
    };

    (metadata, vec![chapter], toc, assets.into_assets(), extracted_cover)
}

const VOID_HTML_TAGS: &[&str] = &[
    "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source",
    "track", "wbr",
];

const DROPPED_HTML_TAGS: &[&str] =
    &["script", "style", "iframe", "object", "embed", "noscript", "form", "html", "head", "body"];

fn is_unsafe_url(url: &str) -> bool {
    let lower = url.trim().to_ascii_lowercase();
    lower.starts_with("javascript:") || lower.starts_with("vbscript:")
}

// ─── Image Embedding & Cover Resolution / Generation ─────────────────────────

fn image_media_type_and_ext(ext_lower: &str) -> Option<(&'static str, &'static str)> {
    match ext_lower {
        "png" => Some(("image/png", "png")),
        "jpg" | "jpeg" => Some(("image/jpeg", "jpg")),
        "gif" => Some(("image/gif", "gif")),
        "webp" => Some(("image/webp", "webp")),
        "svg" => Some(("image/svg+xml", "svg")),
        _ => None,
    }
}

pub(crate) fn detect_image_media_type(bytes: &[u8]) -> Option<(&'static str, &'static str)> {
    if bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF {
        return Some(("image/jpeg", "jpg"));
    }
    if bytes.len() >= 8 && &bytes[0..8] == b"\x89PNG\r\n\x1A\n" {
        return Some(("image/png", "png"));
    }
    if bytes.len() >= 6 && (&bytes[0..6] == b"GIF87a" || &bytes[0..6] == b"GIF89a") {
        return Some(("image/gif", "gif"));
    }
    if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        return Some(("image/webp", "webp"));
    }
    if let Ok(head) = std::str::from_utf8(&bytes[..bytes.len().min(256)]) {
        let lower = head.trim_start().to_ascii_lowercase();
        if lower.starts_with("<svg") || (lower.starts_with("<?xml") && lower.contains("<svg")) {
            return Some(("image/svg+xml", "svg"));
        }
    }
    None
}

pub(crate) fn decode_base64(input: &str) -> Option<Vec<u8>> {
    let mut out = Vec::with_capacity(input.len() * 3 / 4);
    let mut buf = [0u8; 4];
    let mut count = 0usize;
    let mut padding = 0usize;

    for b in input.bytes() {
        if b.is_ascii_whitespace() {
            continue;
        }
        if padding > 0 && b != b'=' {
            return None;
        }
        let val = match b {
            b'A'..=b'Z' => b - b'A',
            b'a'..=b'z' => b - b'a' + 26,
            b'0'..=b'9' => b - b'0' + 52,
            b'+' => 62,
            b'/' => 63,
            b'=' => {
                padding += 1;
                if padding > 2 {
                    return None;
                }
                0
            }
            _ => return None,
        };
        buf[count] = val;
        count += 1;
        if count == 4 {
            out.push((buf[0] << 2) | (buf[1] >> 4));
            if padding < 2 {
                out.push((buf[1] << 4) | (buf[2] >> 2));
            }
            if padding < 1 {
                out.push((buf[2] << 6) | buf[3]);
            }
            count = 0;
            padding = 0;
        }
    }

    if count != 0 {
        return None;
    }
    Some(out)
}

/// Strip an ASCII case-insensitive `"data:"` prefix without slicing across UTF-8 boundaries.
fn strip_data_uri_prefix(s: &str) -> Option<&str> {
    if s.as_bytes().get(..5).is_some_and(|prefix| prefix.eq_ignore_ascii_case(b"data:")) {
        s.get(5..)
    } else {
        None
    }
}

/// Parse `data:image/(png|jpeg|jpg|gif|webp|svg+xml);base64,<payload>`.
fn parse_data_image_uri(uri: &str) -> Option<(&'static str, &'static str, Vec<u8>)> {
    let trimmed = uri.trim();
    let rest = strip_data_uri_prefix(trimmed)?;
    let (header, payload) = rest.split_once(',')?;
    let header_lower = header.to_ascii_lowercase();
    let parts: Vec<&str> = header_lower.split(';').map(str::trim).collect();
    if parts.is_empty() || !parts.contains(&"base64") {
        return None;
    }
    let (media_type, ext) = match parts[0] {
        "image/png" => ("image/png", "png"),
        "image/jpeg" | "image/jpg" => ("image/jpeg", "jpg"),
        "image/gif" => ("image/gif", "gif"),
        "image/webp" => ("image/webp", "webp"),
        "image/svg+xml" => ("image/svg+xml", "svg"),
        _ => return None,
    };
    let bytes = decode_base64(payload)?;
    if bytes.is_empty() || bytes.len() > MAX_EMBEDDED_IMAGE_BYTES {
        return None;
    }
    Some((media_type, ext, bytes))
}

fn percent_decode_path(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(hex) = std::str::from_utf8(&bytes[i + 1..i + 3]) {
                if let Ok(val) = u8::from_str_radix(hex, 16) {
                    out.push(val);
                    i += 3;
                    continue;
                }
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn lexically_escapes_base(rel_path: &str) -> bool {
    let mut depth: i32 = 0;
    for comp in Path::new(rel_path).components() {
        match comp {
            std::path::Component::ParentDir => {
                depth -= 1;
                if depth < 0 {
                    return true;
                }
            }
            std::path::Component::Normal(_) => depth += 1,
            std::path::Component::RootDir | std::path::Component::Prefix(_) => return true,
            std::path::Component::CurDir => {}
        }
    }
    false
}

enum LocalImageLookup {
    Found { canonical_key: String, media_type: &'static str, ext: &'static str, data: Vec<u8> },
    TraversalRejected,
    NotFound,
}

fn resolve_local_image(raw_src: &str, base_dir: &Path, canonical_base: &Path) -> LocalImageLookup {
    let trimmed = raw_src.trim();
    if trimmed.is_empty() {
        return LocalImageLookup::NotFound;
    }
    let lower = trimmed.to_ascii_lowercase();
    if lower.starts_with("http://")
        || lower.starts_with("https://")
        || lower.starts_with("//")
        || lower.starts_with("mailto:")
        || lower.starts_with("file://")
        || lower.starts_with("data:")
        || lower.starts_with("javascript:")
        || lower.starts_with("vbscript:")
    {
        return LocalImageLookup::NotFound;
    }

    let without_query = trimmed.split(&['?', '#'][..]).next().unwrap_or(trimmed);
    let decoded = percent_decode_path(without_query);
    if decoded.is_empty() {
        return LocalImageLookup::NotFound;
    }

    let rel_path = Path::new(&decoded);
    if rel_path.is_absolute() || decoded.starts_with('/') || decoded.starts_with('\\') {
        return LocalImageLookup::TraversalRejected;
    }

    let candidate = base_dir.join(rel_path);
    match candidate.canonicalize() {
        Ok(canonical_candidate) => {
            if !canonical_candidate.starts_with(canonical_base) {
                return LocalImageLookup::TraversalRejected;
            }
            if !canonical_candidate.is_file() {
                return LocalImageLookup::NotFound;
            }
            let ext_lower = canonical_candidate
                .extension()
                .and_then(|e| e.to_str())
                .map(|e| e.to_ascii_lowercase())
                .unwrap_or_default();
            let Some((media_type, ext)) = image_media_type_and_ext(&ext_lower) else {
                return LocalImageLookup::NotFound;
            };
            let Ok(data) = std::fs::read(&canonical_candidate) else {
                return LocalImageLookup::NotFound;
            };
            if data.is_empty() || data.len() > MAX_EMBEDDED_IMAGE_BYTES {
                return LocalImageLookup::NotFound;
            }
            LocalImageLookup::Found {
                canonical_key: canonical_candidate.to_string_lossy().into_owned(),
                media_type,
                ext,
                data,
            }
        }
        Err(_) => {
            if lexically_escapes_base(&decoded) {
                LocalImageLookup::TraversalRejected
            } else {
                LocalImageLookup::NotFound
            }
        }
    }
}

fn resolve_cover_asset(raw_src: &str, base_dir: Option<&Path>) -> Option<CoverAsset> {
    let trimmed = raw_src.trim();
    if trimmed.is_empty() {
        return None;
    }
    if strip_data_uri_prefix(trimmed).is_some() {
        let (media_type, ext, data) = parse_data_image_uri(trimmed)?;
        return Some(CoverAsset {
            href: format!("images/cover.{}", ext),
            media_type: media_type.to_string(),
            data,
        });
    }
    let base = base_dir?;
    let canonical_base = base.canonicalize().ok()?;
    match resolve_local_image(trimmed, base, &canonical_base) {
        LocalImageLookup::Found { media_type, ext, data, .. } => Some(CoverAsset {
            href: format!("images/cover.{}", ext),
            media_type: media_type.to_string(),
            data,
        }),
        LocalImageLookup::TraversalRejected | LocalImageLookup::NotFound => None,
    }
}

enum ImageResolveOutcome {
    Embedded(String),
    RejectedUnsafe,
    Unresolved,
}

struct PreloadedRemoteImage {
    media_type: String,
    ext: String,
    data: Vec<u8>,
}

struct AssetCollector<'a> {
    base_dir: Option<&'a Path>,
    canonical_base: Option<PathBuf>,
    assets: Vec<EmbeddedAsset>,
    dedup: HashMap<String, String>,
    remote_images: HashMap<String, PreloadedRemoteImage>,
    drop_unresolved_remote_imgs: bool,
}

impl<'a> AssetCollector<'a> {
    fn new(base_dir: Option<&'a Path>) -> Self {
        let canonical_base = base_dir.and_then(|d| d.canonicalize().ok());
        Self {
            base_dir,
            canonical_base,
            assets: Vec::new(),
            dedup: HashMap::new(),
            remote_images: HashMap::new(),
            drop_unresolved_remote_imgs: false,
        }
    }

    fn with_remote_images(images: &[WebArticleImage]) -> Self {
        let mut remote_images = HashMap::with_capacity(images.len());
        for img in images {
            if !img.original_url.is_empty() && !img.data.is_empty() {
                remote_images.insert(
                    img.original_url.clone(),
                    PreloadedRemoteImage {
                        media_type: img.media_type.clone(),
                        ext: img.ext.clone(),
                        data: img.data.clone(),
                    },
                );
            }
        }
        Self {
            base_dir: None,
            canonical_base: None,
            assets: Vec::new(),
            dedup: HashMap::new(),
            remote_images,
            drop_unresolved_remote_imgs: true,
        }
    }

    fn resolve_and_register(&mut self, raw_src: &str) -> ImageResolveOutcome {
        let trimmed = raw_src.trim();
        if trimmed.is_empty() {
            return ImageResolveOutcome::Unresolved;
        }
        if let Some(preloaded) = self.remote_images.get(trimmed) {
            let digest = Sha256::digest(&preloaded.data);
            let key = format!("remote:{}:{:x}", preloaded.ext, digest);
            let media_type = preloaded.media_type.clone();
            let ext = preloaded.ext.clone();
            let data = preloaded.data.clone();
            return ImageResolveOutcome::Embedded(
                self.register_unique_owned(key, media_type, ext, data),
            );
        }
        if strip_data_uri_prefix(trimmed).is_some() {
            let Some((media_type, ext, data)) = parse_data_image_uri(trimmed) else {
                return ImageResolveOutcome::RejectedUnsafe;
            };
            let digest = Sha256::digest(&data);
            let key = format!("data:{}:{:x}", ext, digest);
            return ImageResolveOutcome::Embedded(self.register_unique(key, media_type, ext, data));
        }
        let (Some(base), Some(canonical_base)) = (self.base_dir, self.canonical_base.as_ref())
        else {
            if self.drop_unresolved_remote_imgs {
                return ImageResolveOutcome::RejectedUnsafe;
            }
            if lexically_escapes_base(trimmed) {
                return ImageResolveOutcome::RejectedUnsafe;
            }
            return ImageResolveOutcome::Unresolved;
        };
        match resolve_local_image(trimmed, base, canonical_base) {
            LocalImageLookup::Found { canonical_key, media_type, ext, data } => {
                ImageResolveOutcome::Embedded(self.register_unique(
                    format!("file:{}", canonical_key),
                    media_type,
                    ext,
                    data,
                ))
            }
            LocalImageLookup::TraversalRejected => ImageResolveOutcome::RejectedUnsafe,
            LocalImageLookup::NotFound => ImageResolveOutcome::Unresolved,
        }
    }

    fn register_unique(
        &mut self,
        key: String,
        media_type: &'static str,
        ext: &'static str,
        data: Vec<u8>,
    ) -> String {
        self.register_unique_owned(key, media_type.to_string(), ext.to_string(), data)
    }

    fn register_unique_owned(
        &mut self,
        key: String,
        media_type: String,
        ext: String,
        data: Vec<u8>,
    ) -> String {
        if let Some(existing_href) = self.dedup.get(&key) {
            return existing_href.clone();
        }
        let index = self.assets.len() + 1;
        let id = format!("img-{:03}", index);
        let href = format!("images/{}.{}", id, ext);
        self.assets.push(EmbeddedAsset { id, href: href.clone(), media_type, data });
        self.dedup.insert(key, href.clone());
        href
    }

    fn into_assets(self) -> Vec<EmbeddedAsset> {
        self.assets
    }
}

/// Word-wrap text into at most `max_lines` lines of roughly `max_chars` characters.
fn wrap_cover_text(text: &str, max_chars: usize, max_lines: usize) -> Vec<String> {
    let mut lines: Vec<String> = Vec::new();
    let mut current = String::new();

    for word in text.split_whitespace() {
        let word_len = word.chars().count();
        let cur_len = current.chars().count();
        if current.is_empty() {
            if word_len > max_chars {
                let truncated: String = word.chars().take(max_chars.saturating_sub(1)).collect();
                current.push_str(&truncated);
                current.push('…');
            } else {
                current.push_str(word);
            }
        } else if cur_len + 1 + word_len <= max_chars {
            current.push(' ');
            current.push_str(word);
        } else {
            lines.push(std::mem::take(&mut current));
            if lines.len() == max_lines {
                if let Some(last) = lines.last_mut() {
                    if !last.ends_with('…') {
                        last.push('…');
                    }
                }
                return lines;
            }
            if word_len > max_chars {
                let truncated: String = word.chars().take(max_chars.saturating_sub(1)).collect();
                current.push_str(&truncated);
                current.push('…');
            } else {
                current.push_str(word);
            }
        }
    }

    if !current.is_empty() && lines.len() < max_lines {
        lines.push(current);
    }
    if lines.is_empty() {
        lines.push("Untitled".to_string());
    }
    lines
}

/// Generate a refined portrait typographic SVG cover (600x900) deterministically
/// styled from the book title hash.
fn generate_typographic_svg_cover(
    title: &str,
    author: Option<&str>,
    format: ImportableFormat,
) -> CoverAsset {
    generate_typographic_svg_cover_with_badge(title, author, source_format_badge(format))
}

fn generate_typographic_svg_cover_with_badge(
    title: &str,
    author: Option<&str>,
    badge: &str,
) -> CoverAsset {
    struct Palette {
        bg_top: &'static str,
        bg_bottom: &'static str,
        accent: &'static str,
        text_primary: &'static str,
        text_muted: &'static str,
    }

    const PALETTES: &[Palette] = &[
        // Deep Navy & Warm Gold
        Palette {
            bg_top: "#162238",
            bg_bottom: "#0D1524",
            accent: "#D4A853",
            text_primary: "#F6F1E7",
            text_muted: "#B8C2D1",
        },
        // Forest Moss & Parchment
        Palette {
            bg_top: "#1A2E25",
            bg_bottom: "#101E18",
            accent: "#C9A66B",
            text_primary: "#F4EFE6",
            text_muted: "#AFC2B7",
        },
        // Burgundy & Champagne
        Palette {
            bg_top: "#3A1822",
            bg_bottom: "#230D14",
            accent: "#E0B68A",
            text_primary: "#FAF3EB",
            text_muted: "#D4B3BC",
        },
        // Slate & Amber
        Palette {
            bg_top: "#222A35",
            bg_bottom: "#141920",
            accent: "#E29D52",
            text_primary: "#F2F4F7",
            text_muted: "#AAB4C2",
        },
        // Espresso & Ivory
        Palette {
            bg_top: "#2E211B",
            bg_bottom: "#1B130F",
            accent: "#D9A773",
            text_primary: "#F7F0E6",
            text_muted: "#C4B1A3",
        },
        // Deep Teal & Copper
        Palette {
            bg_top: "#142D35",
            bg_bottom: "#0B1B21",
            accent: "#D68E63",
            text_primary: "#F1F6F7",
            text_muted: "#A4C0C7",
        },
        // Charcoal & Sage
        Palette {
            bg_top: "#232528",
            bg_bottom: "#151618",
            accent: "#9AB89E",
            text_primary: "#F3F4F2",
            text_muted: "#B3B7B4",
        },
        // Deep Plum & Rose Gold
        Palette {
            bg_top: "#2B1E36",
            bg_bottom: "#191121",
            accent: "#DDA59A",
            text_primary: "#F7F2FA",
            text_muted: "#C2B5CE",
        },
    ];

    let clean_title = if title.trim().is_empty() { "Untitled" } else { title.trim() };
    let hash = Sha256::digest(clean_title.as_bytes());
    let palette = &PALETTES[(hash[0] as usize) % PALETTES.len()];

    let title_chars = clean_title.chars().count();
    let (font_size, line_height, max_chars) = if title_chars <= 22 {
        (46usize, 58usize, 15usize)
    } else if title_chars <= 55 {
        (38usize, 48usize, 19usize)
    } else {
        (32usize, 42usize, 23usize)
    };
    let title_lines = wrap_cover_text(clean_title, max_chars, 5);

    let title_block_height = title_lines.len() * line_height;
    let title_start_y = 330usize.saturating_sub(title_block_height / 3);

    let mut title_tspans = String::new();
    for (idx, line) in title_lines.iter().enumerate() {
        let y = title_start_y + idx * line_height;
        title_tspans.push_str(&format!(
            "    <text x=\"300\" y=\"{y}\" text-anchor=\"middle\" font-family=\"Georgia, 'Times New Roman', serif\" font-size=\"{font_size}\" font-weight=\"600\" fill=\"{color}\">{text}</text>\n",
            y = y,
            font_size = font_size,
            color = palette.text_primary,
            text = escape_xml(line),
        ));
    }

    let divider_y = title_start_y + title_block_height + 28;
    let mut author_svg = String::new();
    if let Some(raw_author) = author.map(str::trim).filter(|a| !a.is_empty()) {
        let author_lines = wrap_cover_text(raw_author, 30, 2);
        for (idx, line) in author_lines.iter().enumerate() {
            let y = divider_y + 52 + idx * 30;
            author_svg.push_str(&format!(
                "    <text x=\"300\" y=\"{y}\" text-anchor=\"middle\" font-family=\"'Helvetica Neue', Arial, sans-serif\" font-size=\"22\" letter-spacing=\"1.2\" fill=\"{color}\">{text}</text>\n",
                y = y,
                color = palette.text_muted,
                text = escape_xml(line),
            ));
        }
    }

    let svg = format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n\
<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 600 900\" width=\"600\" height=\"900\">\n\
  <defs>\n\
    <linearGradient id=\"bg\" x1=\"0\" y1=\"0\" x2=\"0\" y2=\"1\">\n\
      <stop offset=\"0%\" stop-color=\"{bg_top}\"/>\n\
      <stop offset=\"100%\" stop-color=\"{bg_bottom}\"/>\n\
    </linearGradient>\n\
  </defs>\n\
  <rect width=\"600\" height=\"900\" fill=\"url(#bg)\"/>\n\
  <rect x=\"36\" y=\"36\" width=\"528\" height=\"828\" rx=\"4\" fill=\"none\" stroke=\"{accent}\" stroke-opacity=\"0.38\" stroke-width=\"1.5\"/>\n\
  <rect x=\"48\" y=\"48\" width=\"504\" height=\"804\" rx=\"2\" fill=\"none\" stroke=\"{accent}\" stroke-opacity=\"0.16\" stroke-width=\"1\"/>\n\
  <g fill=\"{accent}\" opacity=\"0.85\">\n\
    <polygon points=\"300,132 308,142 300,152 292,142\"/>\n\
    <line x1=\"210\" y1=\"142\" x2=\"282\" y2=\"142\" stroke=\"{accent}\" stroke-width=\"1\" stroke-opacity=\"0.55\"/>\n\
    <line x1=\"318\" y1=\"142\" x2=\"390\" y2=\"142\" stroke=\"{accent}\" stroke-width=\"1\" stroke-opacity=\"0.55\"/>\n\
  </g>\n\
  <g>\n\
{title_tspans}\
  </g>\n\
  <line x1=\"250\" y1=\"{divider_y}\" x2=\"350\" y2=\"{divider_y}\" stroke=\"{accent}\" stroke-width=\"1.5\" stroke-opacity=\"0.75\"/>\n\
  <g>\n\
{author_svg}\
  </g>\n\
  <g>\n\
    <rect x=\"264\" y=\"782\" width=\"72\" height=\"28\" rx=\"14\" fill=\"none\" stroke=\"{accent}\" stroke-opacity=\"0.55\" stroke-width=\"1\"/>\n\
    <text x=\"300\" y=\"801\" text-anchor=\"middle\" font-family=\"'Helvetica Neue', Arial, sans-serif\" font-size=\"12\" font-weight=\"600\" letter-spacing=\"2\" fill=\"{accent}\">{badge}</text>\n\
  </g>\n\
</svg>\n",
        bg_top = palette.bg_top,
        bg_bottom = palette.bg_bottom,
        accent = palette.accent,
        title_tspans = title_tspans,
        divider_y = divider_y,
        author_svg = author_svg,
        badge = badge,
    );

    CoverAsset {
        href: "images/cover.svg".to_string(),
        media_type: "image/svg+xml".to_string(),
        data: svg.into_bytes(),
    }
}

pub(crate) fn normalize_html_fragment_to_xhtml(
    input: &str,
    chapter_href: &str,
    toc: &mut Vec<TocEntry>,
    heading_counter: &mut usize,
    chapter_h1_uses_bare_href: bool,
) -> String {
    let mut assets = AssetCollector::new(None);
    normalize_to_strict_xhtml_for_chapter(
        input,
        chapter_href,
        toc,
        heading_counter,
        &mut assets,
        chapter_h1_uses_bare_href,
    )
}

/// Converts sanitized HTML5 into strictly well-formed XHTML for a specific chapter:
/// - Self-closes void tags (`<br/>`, `<hr/>`, `<img .../>`).
/// - Normalizes named HTML entities to UTF-8 / numeric references and escapes stray `&`.
/// - Injects deterministic `id="h-N"` on `h1`–`h3` headings (when missing) and records TOC entries
///   pointing to `chapter_href` (or `chapter_href#id`).
/// - Embeds local relative images and `data:image/...;base64,...` images via `assets`.
/// - Guarantees balanced tags.
fn normalize_to_strict_xhtml_for_chapter(
    input: &str,
    chapter_href: &str,
    toc: &mut Vec<TocEntry>,
    heading_counter: &mut usize,
    assets: &mut AssetCollector<'_>,
    chapter_h1_uses_bare_href: bool,
) -> String {
    let mut out = String::with_capacity(input.len());
    let mut open_stack: Vec<String> = Vec::new();
    let mut active_heading: Option<(u8, String, String)> = None; // (level, id, collected plain text)
    let mut seen_chapter_h1 = false;

    let bytes = input.as_bytes();
    let len = bytes.len();
    let mut i = 0usize;

    let mut push_toc_heading = |hlevel: u8, hid: String, htext: String| {
        let clean = htext.split_whitespace().collect::<Vec<_>>().join(" ");
        if !clean.is_empty() {
            let entry_href = if chapter_h1_uses_bare_href && hlevel == 1 && !seen_chapter_h1 {
                seen_chapter_h1 = true;
                chapter_href.to_string()
            } else {
                format!("{}#{}", chapter_href, hid)
            };
            toc.push(TocEntry { level: hlevel, title: clean, href: entry_href });
        }
    };

    while i < len {
        if bytes[i] == b'<' {
            if let Some(rel_end) = find_tag_end(&input[i..]) {
                let raw_tag = &input[i..=i + rel_end];
                i += rel_end + 1;

                let inner = raw_tag[1..raw_tag.len() - 1].trim();
                if inner.is_empty() || inner.starts_with('!') || inner.starts_with('?') {
                    continue;
                }

                if let Some(close_rest) = inner.strip_prefix('/') {
                    let tag_name =
                        close_rest.split_whitespace().next().unwrap_or("").to_ascii_lowercase();
                    if tag_name.is_empty()
                        || VOID_HTML_TAGS.contains(&tag_name.as_str())
                        || DROPPED_HTML_TAGS.contains(&tag_name.as_str())
                    {
                        continue;
                    }
                    if let Some(pos) = open_stack.iter().rposition(|t| t == &tag_name) {
                        while open_stack.len() > pos {
                            let popped = open_stack.pop().unwrap();
                            out.push_str(&format!("</{}>", popped));
                            if matches!(popped.as_str(), "h1" | "h2" | "h3") {
                                if let Some((hlevel, hid, htext)) = active_heading.take() {
                                    push_toc_heading(hlevel, hid, htext);
                                }
                            }
                        }
                    }
                    continue;
                }

                let explicit_self_close = inner.ends_with('/');
                let tag_body = inner.trim_end_matches('/').trim();
                let name_end = tag_body.find(|c: char| c.is_whitespace()).unwrap_or(tag_body.len());
                let raw_name = &tag_body[..name_end];
                let tag_name = raw_name.to_ascii_lowercase();

                if tag_name.is_empty()
                    || !tag_name.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == ':')
                    || !tag_name.chars().next().is_some_and(|c| c.is_ascii_alphabetic())
                {
                    continue;
                }

                if DROPPED_HTML_TAGS.contains(&tag_name.as_str()) {
                    continue;
                }

                let mut attrs = parse_html_attributes(&format!("<{}>", tag_body));
                attrs.retain(|(k, v)| {
                    let kl = k.to_ascii_lowercase();
                    if kl.starts_with("on") {
                        return false;
                    }
                    if kl == "href" {
                        if is_unsafe_url(v) || v.trim().to_ascii_lowercase().starts_with("data:") {
                            return false;
                        }
                    } else if kl == "src" && is_unsafe_url(v) {
                        return false;
                    }
                    !kl.is_empty()
                        && kl
                            .chars()
                            .all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_' || c == ':')
                        && kl.chars().next().is_some_and(|c| c.is_ascii_alphabetic() || c == '_')
                });

                // Deduplicate attribute names (XML forbids duplicate attributes).
                let mut dedup_attrs: Vec<(String, String)> = Vec::new();
                for (k, v) in attrs {
                    let kl = k.to_ascii_lowercase();
                    if !dedup_attrs.iter().any(|(ek, _)| ek == &kl) {
                        dedup_attrs.push((kl, v));
                    }
                }

                // Rewrite embedded local / data: URI / preloaded remote images on <img> tags.
                if tag_name == "img" {
                    let mut drop_src = false;
                    let mut has_embedded_src = false;
                    if let Some((_, src_val)) = dedup_attrs.iter_mut().find(|(k, _)| k == "src") {
                        let decoded_src = decode_entities_to_plain_text(src_val);
                        match assets.resolve_and_register(&decoded_src) {
                            ImageResolveOutcome::Embedded(new_href) => {
                                *src_val = new_href;
                                has_embedded_src = true;
                            }
                            ImageResolveOutcome::RejectedUnsafe => {
                                drop_src = true;
                            }
                            ImageResolveOutcome::Unresolved => {}
                        }
                    }
                    if drop_src {
                        if assets.drop_unresolved_remote_imgs && !has_embedded_src {
                            // Omit unresolved remote <img> tags in offline web-article EPUBs so
                            // reading never triggers external requests or renders broken image icons.
                            continue;
                        }
                        dedup_attrs.retain(|(k, _)| k != "src");
                    }
                }

                let is_void = VOID_HTML_TAGS.contains(&tag_name.as_str()) || explicit_self_close;

                // Ensure h1-h3 have an id for TOC linking.
                if !is_void {
                    let heading_level = match tag_name.as_str() {
                        "h1" => Some(1u8),
                        "h2" => Some(2u8),
                        "h3" => Some(3u8),
                        _ => None,
                    };
                    if let Some(level) = heading_level {
                        let existing_id = dedup_attrs
                            .iter()
                            .find(|(k, _)| k == "id")
                            .map(|(_, v)| v.clone())
                            .filter(|v| !v.is_empty());
                        let hid = if let Some(id) = existing_id {
                            id
                        } else {
                            *heading_counter += 1;
                            let generated = format!("h-{}", *heading_counter);
                            dedup_attrs.push(("id".to_string(), generated.clone()));
                            generated
                        };
                        active_heading = Some((level, hid, String::new()));
                    }
                }

                out.push('<');
                out.push_str(&tag_name);
                for (k, v) in &dedup_attrs {
                    out.push(' ');
                    out.push_str(k);
                    out.push_str("=\"");
                    out.push_str(&escape_xml(&decode_entities_to_plain_text(v)));
                    out.push('"');
                }
                if is_void {
                    out.push_str("/>");
                } else {
                    out.push('>');
                    open_stack.push(tag_name);
                }
                continue;
            }
        }

        // Plain text until next '<'. Only advance past byte `i` when it is an unclosed
        // ASCII '<' so we never infinite-loop and never slice inside a multi-byte UTF-8 char.
        let search_start = if bytes[i] == b'<' { i + 1 } else { i };
        let next_lt = input[search_start..].find('<').map(|p| search_start + p).unwrap_or(len);
        let text_chunk = &input[i..next_lt];
        if let Some((_, _, ref mut htext)) = active_heading {
            htext.push_str(&decode_entities_to_plain_text(text_chunk));
        }
        // Escape any stray '<' or '>' inside text chunks, then normalize entities.
        let safe_text =
            sanitize_entities_for_xml(text_chunk).replace('<', "&lt;").replace('>', "&gt;");
        out.push_str(&safe_text);
        i = next_lt;
    }

    // Close any remaining open tags in LIFO order.
    while let Some(popped) = open_stack.pop() {
        out.push_str(&format!("</{}>", popped));
        if matches!(popped.as_str(), "h1" | "h2" | "h3") {
            if let Some((hlevel, hid, htext)) = active_heading.take() {
                push_toc_heading(hlevel, hid, htext);
            }
        }
    }

    out
}

fn find_tag_end(s: &str) -> Option<usize> {
    let mut in_quote: Option<u8> = None;
    for (idx, &b) in s.as_bytes().iter().enumerate() {
        match in_quote {
            Some(q) => {
                if b == q {
                    in_quote = None;
                }
            }
            None => match b {
                b'"' | b'\'' => in_quote = Some(b),
                b'>' => return Some(idx),
                _ => {}
            },
        }
    }
    None
}

fn parse_html_attributes(tag: &str) -> Vec<(String, String)> {
    let inner = tag
        .trim()
        .strip_prefix('<')
        .unwrap_or(tag)
        .strip_suffix('>')
        .unwrap_or(tag)
        .trim()
        .trim_end_matches('/')
        .trim();

    let name_end = inner.find(|c: char| c.is_whitespace()).unwrap_or(inner.len());
    let rest = inner[name_end..].trim();
    let bytes = rest.as_bytes();
    let len = bytes.len();
    let mut i = 0usize;
    let mut attrs = Vec::new();

    while i < len {
        while i < len && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i >= len {
            break;
        }
        let key_start = i;
        while i < len && !bytes[i].is_ascii_whitespace() && bytes[i] != b'=' {
            i += 1;
        }
        let key = rest[key_start..i].trim().to_string();
        while i < len && bytes[i].is_ascii_whitespace() {
            i += 1;
        }
        if i < len && bytes[i] == b'=' {
            i += 1;
            while i < len && bytes[i].is_ascii_whitespace() {
                i += 1;
            }
            let val = if i < len && (bytes[i] == b'"' || bytes[i] == b'\'') {
                let quote = bytes[i];
                i += 1;
                let val_start = i;
                while i < len && bytes[i] != quote {
                    i += 1;
                }
                let v = rest[val_start..i].to_string();
                if i < len {
                    i += 1;
                }
                v
            } else {
                let val_start = i;
                while i < len && !bytes[i].is_ascii_whitespace() {
                    i += 1;
                }
                rest[val_start..i].to_string()
            };
            if !key.is_empty() {
                attrs.push((key, val));
            }
        } else if !key.is_empty() {
            // Boolean attribute (e.g. `disabled`) -> valid XML `disabled="disabled"`.
            attrs.push((key.clone(), key));
        }
    }

    attrs
}

// ─── Canonical EPUB 3 Archive Writer ─────────────────────────────────────────

#[allow(clippy::too_many_arguments)]
fn write_epub3_archive(
    dest_path: &Path,
    book_uuid: &str,
    source_format: &str,
    metadata: &PackagedMetadata,
    chapters: &[Chapter],
    toc: &[TocEntry],
    assets: &[EmbeddedAsset],
    cover: &CoverAsset,
) -> AppResult<()> {
    let file = File::create(dest_path).map_err(|err| {
        AppError::InvalidInput(format!(
            "Failed to create packaged EPUB {}: {}",
            dest_path.display(),
            err
        ))
    })?;
    write_epub3_archive_to_writer(
        file,
        book_uuid,
        source_format,
        metadata,
        chapters,
        toc,
        assets,
        cover,
    )?;
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn write_epub3_archive_to_writer<W: Write + std::io::Seek>(
    writer: W,
    book_uuid: &str,
    source_format: &str,
    metadata: &PackagedMetadata,
    chapters: &[Chapter],
    toc: &[TocEntry],
    assets: &[EmbeddedAsset],
    cover: &CoverAsset,
) -> AppResult<W> {
    let mut zip = ZipWriter::new(writer);

    let stored = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
    let deflated = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);

    let map_zip_err =
        |err: zip::result::ZipError| AppError::InvalidInput(format!("EPUB zip error: {}", err));
    let map_io_err =
        |err: std::io::Error| AppError::InvalidInput(format!("EPUB write error: {}", err));

    // 1. mimetype — FIRST entry, uncompressed, exact bytes.
    zip.start_file("mimetype", stored).map_err(map_zip_err)?;
    zip.write_all(b"application/epub+zip").map_err(map_io_err)?;

    // 2. META-INF/container.xml
    let container_xml = r#"<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>
"#;
    zip.start_file("META-INF/container.xml", deflated).map_err(map_zip_err)?;
    zip.write_all(container_xml.as_bytes()).map_err(map_io_err)?;

    // 3. OEBPS/content.opf
    let modified = Utc::now().format("%Y-%m-%dT%H:%M:%SZ").to_string();
    let opf =
        build_content_opf(book_uuid, &modified, source_format, metadata, chapters, assets, cover);
    zip.start_file("OEBPS/content.opf", deflated).map_err(map_zip_err)?;
    zip.write_all(opf.as_bytes()).map_err(map_io_err)?;

    // 4. OEBPS/nav.xhtml & OEBPS/toc.ncx
    let nav_xhtml = build_nav_xhtml(metadata, toc);
    zip.start_file("OEBPS/nav.xhtml", deflated).map_err(map_zip_err)?;
    zip.write_all(nav_xhtml.as_bytes()).map_err(map_io_err)?;

    let toc_ncx = build_toc_ncx(book_uuid, metadata, toc);
    zip.start_file("OEBPS/toc.ncx", deflated).map_err(map_zip_err)?;
    zip.write_all(toc_ncx.as_bytes()).map_err(map_io_err)?;

    // 5. OEBPS/style.css
    zip.start_file("OEBPS/style.css", deflated).map_err(map_zip_err)?;
    zip.write_all(DEFAULT_STYLE_CSS.as_bytes()).map_err(map_io_err)?;

    // 6. Cover image
    zip.start_file(format!("OEBPS/{}", cover.href), deflated).map_err(map_zip_err)?;
    zip.write_all(&cover.data).map_err(map_io_err)?;

    // 7. Embedded inline images
    for asset in assets {
        zip.start_file(format!("OEBPS/{}", asset.href), deflated).map_err(map_zip_err)?;
        zip.write_all(&asset.data).map_err(map_io_err)?;
    }

    // 8. Chapter XHTML files
    for chapter in chapters {
        let xhtml = build_chapter_xhtml(&metadata.language, &chapter.title, &chapter.body_xhtml);
        zip.start_file(format!("OEBPS/{}", chapter.href), deflated).map_err(map_zip_err)?;
        zip.write_all(xhtml.as_bytes()).map_err(map_io_err)?;
    }

    let inner = zip.finish().map_err(map_zip_err)?;
    Ok(inner)
}

fn build_content_opf(
    book_uuid: &str,
    modified: &str,
    source_format: &str,
    metadata: &PackagedMetadata,
    chapters: &[Chapter],
    assets: &[EmbeddedAsset],
    cover: &CoverAsset,
) -> String {
    let mut xml = String::new();
    xml.push_str("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    xml.push_str(
        "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bookid\">\n",
    );
    xml.push_str("  <metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n");
    xml.push_str(&format!(
        "    <dc:identifier id=\"bookid\">{}</dc:identifier>\n",
        escape_xml(book_uuid)
    ));
    if let Some(isbn13) = &metadata.isbn13 {
        xml.push_str(&format!(
            "    <dc:identifier>urn:isbn:{}</dc:identifier>\n",
            escape_xml(isbn13)
        ));
    }
    xml.push_str(&format!("    <dc:title>{}</dc:title>\n", escape_xml(&metadata.title)));
    if let Some(author) = &metadata.author {
        xml.push_str(&format!("    <dc:creator>{}</dc:creator>\n", escape_xml(author)));
    }
    xml.push_str(&format!("    <dc:language>{}</dc:language>\n", escape_xml(&metadata.language)));
    if let Some(description) = &metadata.description {
        xml.push_str(&format!(
            "    <dc:description>{}</dc:description>\n",
            escape_xml(description)
        ));
    }
    if let Some(source_url) = &metadata.source_url {
        xml.push_str(&format!("    <dc:source>{}</dc:source>\n", escape_xml(source_url)));
    }
    if let Some(series) = metadata.series.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
        xml.push_str(&format!(
            "    <meta property=\"belongs-to-collection\" id=\"collection-1\">{}</meta>\n",
            escape_xml(series)
        ));
        xml.push_str(
            "    <meta refines=\"#collection-1\" property=\"collection-type\">series</meta>\n",
        );
        if let Some(index) =
            metadata.series_index.as_deref().map(str::trim).filter(|s| !s.is_empty())
        {
            xml.push_str(&format!(
                "    <meta refines=\"#collection-1\" property=\"group-position\">{}</meta>\n",
                escape_xml(index)
            ));
        }
    }
    xml.push_str(&format!("    <meta property=\"dcterms:modified\">{}</meta>\n", modified));
    xml.push_str("    <meta name=\"cover\" content=\"cover-image\"/>\n");
    xml.push_str(&format!(
        "    <meta name=\"nexo:source-format\" content=\"{}\"/>\n",
        escape_xml(source_format)
    ));
    xml.push_str("  </metadata>\n");

    xml.push_str("  <manifest>\n");
    xml.push_str(
        "    <item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n",
    );
    xml.push_str(
        "    <item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n",
    );
    xml.push_str("    <item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n");
    xml.push_str(&format!(
        "    <item id=\"cover-image\" href=\"{}\" media-type=\"{}\" properties=\"cover-image\"/>\n",
        escape_xml(&cover.href),
        escape_xml(&cover.media_type)
    ));
    for asset in assets {
        xml.push_str(&format!(
            "    <item id=\"{}\" href=\"{}\" media-type=\"{}\"/>\n",
            escape_xml(&asset.id),
            escape_xml(&asset.href),
            escape_xml(&asset.media_type)
        ));
    }
    for chapter in chapters {
        xml.push_str(&format!(
            "    <item id=\"{}\" href=\"{}\" media-type=\"application/xhtml+xml\"/>\n",
            escape_xml(&chapter.id),
            escape_xml(&chapter.href)
        ));
    }
    xml.push_str("  </manifest>\n");

    xml.push_str("  <spine toc=\"ncx\">\n");
    for chapter in chapters {
        xml.push_str(&format!("    <itemref idref=\"{}\"/>\n", escape_xml(&chapter.id)));
    }
    xml.push_str("  </spine>\n");
    xml.push_str("</package>\n");
    xml
}

fn build_nav_xhtml(metadata: &PackagedMetadata, toc: &[TocEntry]) -> String {
    let mut xml = String::new();
    xml.push_str("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    xml.push_str("<!DOCTYPE html>\n");
    xml.push_str(&format!(
        "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" xml:lang=\"{lang}\" lang=\"{lang}\">\n",
        lang = escape_xml(&metadata.language)
    ));
    xml.push_str("  <head>\n");
    xml.push_str("    <meta charset=\"utf-8\"/>\n");
    xml.push_str(&format!("    <title>{}</title>\n", escape_xml(&metadata.title)));
    xml.push_str("  </head>\n");
    xml.push_str("  <body>\n");
    xml.push_str("    <nav epub:type=\"toc\" id=\"toc\">\n");
    xml.push_str(&format!("      <h1>{}</h1>\n", escape_xml(&metadata.title)));
    xml.push_str("      <ol>\n");
    for entry in toc {
        xml.push_str(&format!(
            "        <li><a href=\"{}\">{}</a></li>\n",
            escape_xml(&entry.href),
            escape_xml(&entry.title)
        ));
    }
    xml.push_str("      </ol>\n");
    xml.push_str("    </nav>\n");
    xml.push_str("  </body>\n");
    xml.push_str("</html>\n");
    xml
}

fn build_toc_ncx(book_uuid: &str, metadata: &PackagedMetadata, toc: &[TocEntry]) -> String {
    let mut xml = String::new();
    xml.push_str("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
    xml.push_str("<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n");
    xml.push_str("  <head>\n");
    xml.push_str(&format!("    <meta name=\"dtb:uid\" content=\"{}\"/>\n", escape_xml(book_uuid)));
    xml.push_str("    <meta name=\"dtb:depth\" content=\"1\"/>\n");
    xml.push_str("    <meta name=\"dtb:totalPageCount\" content=\"0\"/>\n");
    xml.push_str("    <meta name=\"dtb:maxPageNumber\" content=\"0\"/>\n");
    xml.push_str("  </head>\n");
    xml.push_str(&format!("  <docTitle><text>{}</text></docTitle>\n", escape_xml(&metadata.title)));
    xml.push_str("  <navMap>\n");
    for (idx, entry) in toc.iter().enumerate() {
        let order = idx + 1;
        xml.push_str(&format!(
            "    <navPoint id=\"navPoint-{order}\" playOrder=\"{order}\">\n\
             \x20     <navLabel><text>{title}</text></navLabel>\n\
             \x20     <content src=\"{href}\"/>\n\
             \x20   </navPoint>\n",
            order = order,
            title = escape_xml(&entry.title),
            href = escape_xml(&entry.href)
        ));
    }
    xml.push_str("  </navMap>\n");
    xml.push_str("</ncx>\n");
    xml
}

fn build_chapter_xhtml(language: &str, title: &str, body_xhtml: &str) -> String {
    format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n\
<!DOCTYPE html>\n\
<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" xml:lang=\"{lang}\" lang=\"{lang}\">\n\
  <head>\n\
    <meta charset=\"utf-8\"/>\n\
    <title>{title}</title>\n\
    <link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/>\n\
  </head>\n\
  <body>\n\
{body}\
  </body>\n\
</html>\n",
        lang = escape_xml(language),
        title = escape_xml(title),
        body = body_xhtml
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use epub::doc::EpubDoc;
    use std::io::Read;

    fn assert_valid_epub_archive_structure(epub_path: &Path) {
        let file = File::open(epub_path).expect("open epub zip");
        let mut archive = zip::ZipArchive::new(file).expect("valid zip archive");

        // First entry MUST be uncompressed `mimetype` with exact bytes.
        let mut first = archive.by_index(0).expect("first zip entry");
        assert_eq!(first.name(), "mimetype");
        assert_eq!(first.compression(), CompressionMethod::Stored);
        let mut mime = Vec::new();
        first.read_to_end(&mut mime).unwrap();
        assert_eq!(mime, b"application/epub+zip");
    }

    #[test]
    fn packages_txt_utf8_with_bom_and_chapter_detection() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("novela.txt");
        let dest = dir.path().join("novela.epub");

        let content = "\u{FEFF}Capítulo 1: El Comienzo\r\n\r\nPrimera línea.\r\nSegunda línea.\r\n\r\nEste párrafo tiene suficiente contenido narrativo para superar fácilmente los cien caracteres requeridos entre capítulos consecutivos.\r\n\r\nCapítulo 2: El Final\r\n\r\nTexto final con <etiquetas> & símbolos.\r\n";
        std::fs::write(&src, content.as_bytes()).unwrap();

        let result = package_file_to_epub(&src, &dest, ImportableFormat::Txt, "Novela").unwrap();
        assert_eq!(result.metadata.title, "Novela");
        assert_valid_epub_archive_structure(&dest);

        let mut doc = EpubDoc::new(&dest).expect("epub crate must parse generated epub");
        assert_eq!(doc.mdata("title").unwrap().value, "Novela");
        assert_eq!(doc.spine.len(), 2);
        assert_eq!(doc.toc.len(), 2);
        assert_eq!(doc.toc[0].label, "Capítulo 1: El Comienzo");
        assert_eq!(doc.toc[1].label, "Capítulo 2: El Final");

        let (ch1, _) = doc.get_current_str().unwrap();
        assert!(ch1.contains("Primera línea.<br/>Segunda línea."));
        doc.go_next();
        let (ch2, _) = doc.get_current_str().unwrap();
        assert!(ch2.contains("&lt;etiquetas&gt; &amp; símbolos."));
    }

    #[test]
    fn packages_txt_latin1_fallback_single_chapter() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("notes.txt");
        let dest = dir.path().join("notes.epub");

        // Windows-1252 / Latin-1 bytes: "Café — mañana"
        let bytes = b"Caf\xe9 \x97 ma\xf1ana\n\nSegundo p\xe1rrafo.";
        std::fs::write(&src, bytes).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Txt, "Notes").unwrap();
        assert_valid_epub_archive_structure(&dest);

        let mut doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.spine.len(), 1);
        let (body, _) = doc.get_current_str().unwrap();
        assert!(body.contains("Café — mañana"));
        assert!(body.contains("Segundo párrafo."));
    }

    #[test]
    fn txt_rejects_prose_false_positives_and_short_toc_lists() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("essay.txt");
        let dest = dir.path().join("essay.epub");

        let content = "\
Parte del problema era que nadie escuchaba.

Chapter 2 was the hardest part of the whole journey.

Part of me wanted to stay,

Prólogo de una historia que nunca empezó,
";
        std::fs::write(&src, content).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Txt, "Essay").unwrap();
        let doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.spine.len(), 1, "prose false positives must not split chapters");
        assert_eq!(doc.toc.len(), 1);
        assert_eq!(doc.toc[0].label, "Essay");

        // Double-spaced TOC list with <100-char average body must NOT split.
        let toc_src = dir.path().join("toc.txt");
        let toc_dest = dir.path().join("toc.epub");
        let toc_content = "\
Chapter 1: Dawn

Short summary.

Chapter 2: Noon

Brief note.

Chapter 3: Dusk

Ending note.
";
        std::fs::write(&toc_src, toc_content).unwrap();
        package_file_to_epub(&toc_src, &toc_dest, ImportableFormat::Txt, "TOC").unwrap();
        let doc_toc = EpubDoc::new(&toc_dest).expect("valid epub");
        assert_eq!(doc_toc.spine.len(), 1, "short TOC list must not split chapters");
    }

    #[test]
    fn txt_detects_chapters_across_languages_without_dictionaries() {
        let dir = tempfile::tempdir().unwrap();
        let body = "This is a substantive paragraph with more than one hundred characters of narrative prose separating consecutive chapter headings.";

        let cases: &[(&str, Vec<&str>)] = &[
            ("french", vec!["Chapitre 1: L'Aube", "Chapitre 2: Le Midi", "Chapitre 3: Le Soir"]),
            ("german", vec!["Kapitel I", "Kapitel II"]),
            ("russian", vec!["Глава 1", "Глава 2"]),
            ("korean", vec!["제1장", "제2장"]),
            ("chinese", vec!["第一章 初遇", "第二章 重逢"]),
            ("spanish", vec!["Capítulo 1: Inicio", "Capítulo 2: Desarrollo"]),
            ("english", vec!["Chapter 1", "Chapter 2"]),
        ];

        for (name, headings) in cases {
            let src = dir.path().join(format!("{name}.txt"));
            let dest = dir.path().join(format!("{name}.epub"));
            let content =
                headings.iter().map(|h| format!("{h}\n\n{body}")).collect::<Vec<_>>().join("\n\n");
            std::fs::write(&src, content).unwrap();

            package_file_to_epub(&src, &dest, ImportableFormat::Txt, name).unwrap();
            let doc = EpubDoc::new(&dest).expect("valid epub");
            let labels: Vec<&str> = doc.toc.iter().map(|t| t.label.as_str()).collect();
            assert_eq!(labels, *headings, "language case `{name}` failed");
            assert_eq!(doc.spine.len(), headings.len(), "spine count mismatch for `{name}`");
        }
    }

    #[test]
    fn txt_detects_setext_underlined_headings() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("setext.txt");
        let dest = dir.path().join("setext.epub");

        let content = "\
The Arrival
===========

We landed at dawn after a long crossing.

The Departure
-------------

By dusk the harbor was empty again.
";
        std::fs::write(&src, content).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Txt, "Voyage").unwrap();
        let mut doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.spine.len(), 2);
        assert_eq!(doc.toc[0].label, "The Arrival");
        assert_eq!(doc.toc[1].label, "The Departure");
        let (ch1, _) = doc.get_current_str().unwrap();
        assert!(!ch1.contains("==========="));
        assert!(ch1.contains("We landed at dawn"));
    }

    #[test]
    fn txt_detects_bare_roman_numerals_only_when_body_is_substantive() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("roman.txt");
        let dest = dir.path().join("roman.epub");

        let body = "This is a substantive paragraph with more than one hundred characters of narrative prose between sections.";
        let content = format!("I\n\n{body}\n\nII\n\n{body}\n\nIII\n\n{body}\n");
        std::fs::write(&src, content).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Txt, "Meditations").unwrap();
        let doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.spine.len(), 3);
        assert_eq!(doc.toc[0].label, "I");
        assert_eq!(doc.toc[1].label, "II");
        assert_eq!(doc.toc[2].label, "III");

        // Short TOC-like numeral list must NOT split.
        let src_toc = dir.path().join("short.txt");
        let dest_toc = dir.path().join("short.epub");
        std::fs::write(&src_toc, "1\n\nIntro\n\n2\n\nMiddle\n\n3\n\nEnd\n").unwrap();
        package_file_to_epub(&src_toc, &dest_toc, ImportableFormat::Txt, "Short").unwrap();
        let doc_toc = EpubDoc::new(&dest_toc).expect("valid epub");
        assert_eq!(doc_toc.spine.len(), 1);
    }

    #[test]
    fn txt_chunks_large_chapterless_document_on_paragraph_boundaries() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("long.txt");
        let dest = dir.path().join("long.epub");

        // ~105,000 chars across paragraphs, zero chapter headings.
        let para = "A".repeat(1_000);
        let content = (0..105).map(|_| para.as_str()).collect::<Vec<_>>().join("\n\n");
        std::fs::write(&src, content).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Txt, "Long Essay").unwrap();
        assert_valid_epub_archive_structure(&dest);

        let doc = EpubDoc::new(&dest).expect("valid epub");
        assert!(doc.spine.len() >= 3, "expected >= 3 chunks, got {}", doc.spine.len());
        assert_eq!(doc.toc[0].label, "Long Essay (1)");
        assert_eq!(doc.toc[1].label, "Long Essay (2)");
        assert_eq!(doc.toc[2].label, "Long Essay (3)");
    }

    #[test]
    fn packages_markdown_with_frontmatter_complex_gfm_and_toc() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("guide.md");
        let dest = dir.path().join("guide.epub");

        let md = r#"---
title: "Rust & EPUB Guide"
author: Jane Doe
lang: es
description: "A concise guide to packaging."
---

# Introduction

Some **bold**, *italic*, ~~struck~~, and `inline <code/>` text with a [link](https://example.com) and inline <script>alert(1)</script> stripped.

## Comparison Table

| Format | Status |
| --- | --- |
| TXT | Ready |
| MD | Ready |

> Quoted wisdom.

```rust
fn main() {
    println!("Hello <world> & all!");
}
```

- First item
  - Nested A
  - Nested B
- Second item

---

### Deep Dive

1. Step one
2. Step two
"#;
        std::fs::write(&src, md).unwrap();

        let result =
            package_file_to_epub(&src, &dest, ImportableFormat::Markdown, "guide").unwrap();
        assert_eq!(result.metadata.title, "Rust & EPUB Guide");
        assert_eq!(result.metadata.author.as_deref(), Some("Jane Doe"));
        assert_eq!(result.metadata.language, "es");
        assert_eq!(result.metadata.description.as_deref(), Some("A concise guide to packaging."));
        assert_valid_epub_archive_structure(&dest);

        let mut doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.mdata("title").unwrap().value, "Rust & EPUB Guide");
        assert_eq!(doc.mdata("creator").unwrap().value, "Jane Doe");
        assert_eq!(doc.mdata("language").unwrap().value, "es");
        assert_eq!(doc.mdata("description").unwrap().value, "A concise guide to packaging.");
        assert_eq!(doc.toc.len(), 3);
        assert_eq!(doc.toc[0].label, "Introduction");
        assert_eq!(doc.toc[1].label, "Comparison Table");
        assert_eq!(doc.toc[2].label, "Deep Dive");

        let (body, _) = doc.get_current_str().unwrap();
        assert!(body.contains("<h1 id=\"h-1\">Introduction</h1>"));
        assert!(body.contains("<strong>bold</strong>"));
        assert!(body.contains("<em>italic</em>"));
        assert!(body.contains("<del>struck</del>"));
        assert!(body.contains("<code>inline &lt;code/&gt;</code>"));
        assert!(!body.contains("<script"));
        assert!(body.contains("<table>"));
        assert!(body.contains("<blockquote>"));
        assert!(body.contains("<pre><code"));
        assert!(body.contains("<hr/>"));
        assert!(body.contains("<ul>"));
        assert!(body.contains("<li>Nested A</li>"));
        assert!(body.contains("<ol>"));
    }

    #[test]
    fn packages_markdown_uses_first_h1_when_no_frontmatter() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("raw.markdown");
        let dest = dir.path().join("raw.epub");

        std::fs::write(&src, "# My Real Title\n\nParagraph text.\n").unwrap();

        let result = package_file_to_epub(&src, &dest, ImportableFormat::Markdown, "raw").unwrap();
        assert_eq!(result.metadata.title, "My Real Title");

        let doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.mdata("title").unwrap().value, "My Real Title");
    }

    #[test]
    fn packages_messy_real_world_html5_sanitizes_and_builds_toc() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("article.htm");
        let dest = dir.path().join("article.epub");

        let html = r#"<!DOCTYPE html>
<html lang="fr">
<head>
  <meta charset="utf-8">
  <title>L&rsquo;Article &mdash; Test</title>
  <meta content="Victor Hugo" name="author">
  <meta name="description" content="Un r&eacute;sum&eacute; court.">
  <style>body { color: red; }</style>
</head>
<body>
  <script>alert('xss')</script>
  <h1 onclick="evil()">Chapitre Premier</h1>
  <p>Bonjour&nbsp;&ldquo;monde&rdquo; &amp; amis<br>Ligne 2<hr>
  <p>Unclosed paragraph with <b><i>misnested</b></i> and <img src="pic.png" alt="photo"> and <a href="javascript:alert(1)">bad</a>.
  <ul>
    <li>Unclosed item one
    <li>Unclosed item two
  </ul>
  <h2 id="custom-id">Sous-titre</h2>
  <form><input type="text"></form>
  <iframe src="https://evil.example"></iframe>
</body>
</html>"#;
        std::fs::write(&src, html).unwrap();

        let result = package_file_to_epub(&src, &dest, ImportableFormat::Html, "article").unwrap();
        assert_eq!(result.metadata.title, "L’Article — Test");
        assert_eq!(result.metadata.author.as_deref(), Some("Victor Hugo"));
        assert_eq!(result.metadata.language, "fr");
        assert_eq!(result.metadata.description.as_deref(), Some("Un résumé court."));
        assert_valid_epub_archive_structure(&dest);

        let mut doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.mdata("title").unwrap().value, "L’Article — Test");
        assert_eq!(doc.mdata("creator").unwrap().value, "Victor Hugo");
        assert_eq!(doc.mdata("language").unwrap().value, "fr");
        assert_eq!(doc.toc.len(), 2);
        assert_eq!(doc.toc[0].label, "Chapitre Premier");
        assert_eq!(doc.toc[1].label, "Sous-titre");

        let (body, _) = doc.get_current_str().unwrap();
        assert!(!body.contains("<script"));
        assert!(!body.contains("alert('xss')"));
        assert!(!body.contains("<style"));
        assert!(!body.contains("<iframe"));
        assert!(!body.contains("<form"));
        assert!(!body.contains("onclick"));
        assert!(!body.contains("javascript:"));
        assert!(!body.contains("&nbsp;"));
        assert!(!body.contains("&ldquo;"));
        assert!(body.contains("<br/>"));
        assert!(body.contains("<hr/>"));
        assert!(body.contains("<img src=\"pic.png\" alt=\"photo\"/>"));
        assert!(body.contains("<li>Unclosed item one"));
        assert!(body.contains("</li>"));
        assert!(body.contains("id=\"custom-id\""));
    }

    fn read_zip_entry_string(epub_path: &Path, entry_name: &str) -> String {
        let file = File::open(epub_path).expect("open epub zip");
        let mut archive = zip::ZipArchive::new(file).expect("valid zip");
        let mut entry = archive.by_name(entry_name).expect("entry must exist");
        let mut buf = String::new();
        entry.read_to_string(&mut buf).unwrap();
        buf
    }

    fn zip_entry_names(epub_path: &Path) -> Vec<String> {
        let file = File::open(epub_path).expect("open epub zip");
        let mut archive = zip::ZipArchive::new(file).expect("valid zip");
        (0..archive.len()).map(|i| archive.by_index(i).unwrap().name().to_string()).collect()
    }

    // Minimal valid 1x1 transparent PNG bytes.
    const SAMPLE_PNG_BASE64: &str = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII=";

    #[test]
    fn txt_strips_project_gutenberg_boilerplate_and_extracts_metadata() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("pg1342.txt");
        let dest = dir.path().join("pg1342.epub");

        let content = "\
The Project Gutenberg eBook of Pride and Prejudice

Title: Pride and Prejudice
Author: Jane Austen
Language: English

*** START OF THE PROJECT GUTENBERG EBOOK PRIDE AND PREJUDICE ***

Chapter 1

It is a truth universally acknowledged, that a single man in possession
of a good fortune, must be in want of a wife.

Chapter 2

Mr. Bennet was among the earliest of those who waited on Mr. Bingley.

*** END OF THE PROJECT GUTENBERG EBOOK PRIDE AND PREJUDICE ***

End of the Project Gutenberg EBook license text that must not appear.
";
        std::fs::write(&src, content).unwrap();

        let result = package_file_to_epub(&src, &dest, ImportableFormat::Txt, "pg1342").unwrap();
        assert_eq!(result.metadata.title, "Pride and Prejudice");
        assert_eq!(result.metadata.author.as_deref(), Some("Jane Austen"));
        assert_eq!(result.metadata.language, "en");

        let mut doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.mdata("title").unwrap().value, "Pride and Prejudice");
        assert_eq!(doc.mdata("creator").unwrap().value, "Jane Austen");
        assert_eq!(doc.mdata("language").unwrap().value, "en");
        assert_eq!(doc.spine.len(), 2);

        let (ch1, _) = doc.get_current_str().unwrap();
        assert!(ch1.contains("It is a truth universally acknowledged"));
        assert!(!ch1.contains("The Project Gutenberg eBook"));
        doc.go_next();
        let (ch2, _) = doc.get_current_str().unwrap();
        assert!(ch2.contains("Mr. Bennet was among the earliest"));
        assert!(!ch2.contains("license text that must not appear"));
    }

    #[test]
    fn txt_reflows_hard_wrapped_prose_while_preserving_dialogue_poetry_and_scene_breaks() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("wrapped.txt");
        let dest = dir.path().join("wrapped.epub");

        let content = "\
In a hole in the ground there lived a hobbit who enjoyed peaceful mornings
and long afternoon walks along the winding lane that led toward the river
beyond the old stone bridge at the edge of town.

—\"Good morning!\" said the traveler at the gate.
—\"What do you mean?\" asked the host calmly.

    Roses are red,
    Violets are blue,
    Short indented verse
    Stays broken for you.

* * *

After the pause, the journey resumed across the misty valley where shadows
lengthened beneath the ancient oaks and birds fell silent for the evening
before night settled over the hills.

---

~~~

Final line after scene breaks.
";
        std::fs::write(&src, content).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Txt, "Wrapped").unwrap();
        let mut doc = EpubDoc::new(&dest).expect("valid epub");
        let (body, _) = doc.get_current_str().unwrap();

        // Hard-wrapped prose joined with single space (no <br/> inside prose).
        assert!(
            body.contains("peaceful mornings and long afternoon walks along the winding lane that led toward the river beyond the old stone bridge"),
            "expected reflowed prose, got:\n{body}"
        );
        assert!(
            body.contains("where shadows lengthened beneath the ancient oaks and birds fell silent for the evening before night settled"),
            "expected second reflowed paragraph, got:\n{body}"
        );
        // Dialogue preserves <br/>.
        assert!(
            body.contains("gate.<br/>—&quot;What do you mean?&quot;")
                || body.contains("gate.<br/>—\"What do you mean?\""),
            "expected dialogue line break preserved, got:\n{body}"
        );
        // Indented poetry preserves <br/>.
        assert!(
            body.contains("    Roses are red,<br/>    Violets are blue,"),
            "expected indented poetry line breaks preserved, got:\n{body}"
        );
        // Scene breaks become <hr class="scene-break"/>.
        assert_eq!(body.matches("<hr class=\"scene-break\"/>").count(), 3);
    }

    #[test]
    fn markdown_splits_multi_chapter_by_h1_with_accurate_nav_and_ncx_hrefs() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("book.md");
        let dest = dir.path().join("book.epub");

        let md = "\
---
title: \"Multi-Chapter Handbook\"
author: \"Ada Lovelace\"
---

# Chapter One

Opening prose.

## First Section

Section details.

# Chapter Two

Second chapter prose.

### Deep Note

Nested note in chapter two.
";
        std::fs::write(&src, md).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Markdown, "book").unwrap();
        assert_valid_epub_archive_structure(&dest);

        let doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.spine.len(), 2, "expected 2 spine chapters");

        let nav = read_zip_entry_string(&dest, "OEBPS/nav.xhtml");
        assert!(nav.contains("href=\"ch001.xhtml\">Chapter One</a>"), "nav:\n{nav}");
        assert!(nav.contains("href=\"ch001.xhtml#h-2\">First Section</a>"), "nav:\n{nav}");
        assert!(nav.contains("href=\"ch002.xhtml\">Chapter Two</a>"), "nav:\n{nav}");
        assert!(nav.contains("href=\"ch002.xhtml#h-4\">Deep Note</a>"), "nav:\n{nav}");

        let ncx = read_zip_entry_string(&dest, "OEBPS/toc.ncx");
        assert!(ncx.contains("src=\"ch001.xhtml\""), "ncx:\n{ncx}");
        assert!(ncx.contains("src=\"ch001.xhtml#h-2\""), "ncx:\n{ncx}");
        assert!(ncx.contains("src=\"ch002.xhtml\""), "ncx:\n{ncx}");
        assert!(ncx.contains("src=\"ch002.xhtml#h-4\""), "ncx:\n{ncx}");
    }

    #[test]
    fn embeds_local_relative_and_data_uri_images_and_rejects_path_traversal() {
        let root = tempfile::tempdir().unwrap();
        let outside_png = root.path().join("secret.png");
        let png_bytes = decode_base64(SAMPLE_PNG_BASE64).unwrap();
        std::fs::write(&outside_png, &png_bytes).unwrap();

        let book_dir = root.path().join("book_src");
        let images_dir = book_dir.join("images");
        std::fs::create_dir_all(&images_dir).unwrap();
        std::fs::write(images_dir.join("fig.png"), &png_bytes).unwrap();

        let src = book_dir.join("illustrated.md");
        let dest = root.path().join("illustrated.epub");
        let md = format!(
            "# Illustrated\n\n\
             ![Figure](./images/fig.png)\n\n\
             ![Inline](data:image/png;base64,{SAMPLE_PNG_BASE64})\n\n\
             ![Escape](../secret.png)\n"
        );
        std::fs::write(&src, md).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Markdown, "Illustrated").unwrap();
        assert_valid_epub_archive_structure(&dest);

        let entries = zip_entry_names(&dest);
        assert!(entries.contains(&"OEBPS/images/img-001.png".to_string()), "entries: {entries:?}");
        assert!(entries.contains(&"OEBPS/images/img-002.png".to_string()), "entries: {entries:?}");
        assert!(
            !entries.contains(&"OEBPS/images/img-003.png".to_string()),
            "traversal image must NOT be embedded: {entries:?}"
        );

        let ch1 = read_zip_entry_string(&dest, "OEBPS/ch001.xhtml");
        assert!(ch1.contains("src=\"images/img-001.png\""), "ch1:\n{ch1}");
        assert!(ch1.contains("src=\"images/img-002.png\""), "ch1:\n{ch1}");
        assert!(!ch1.contains("secret.png"), "traversal src must be stripped: {ch1}");

        let opf = read_zip_entry_string(&dest, "OEBPS/content.opf");
        assert!(opf.contains("href=\"images/img-001.png\" media-type=\"image/png\""));
        assert!(opf.contains("href=\"images/img-002.png\" media-type=\"image/png\""));
    }

    #[test]
    fn extracts_covers_from_md_and_html_and_generates_typographic_svg_fallback() {
        let dir = tempfile::tempdir().unwrap();
        let png_bytes = decode_base64(SAMPLE_PNG_BASE64).unwrap();
        std::fs::write(dir.path().join("my-cover.png"), &png_bytes).unwrap();

        // 1. Markdown frontmatter cover
        let md_src = dir.path().join("with_cover.md");
        let md_dest = dir.path().join("with_cover.epub");
        std::fs::write(
            &md_src,
            "---\ntitle: \"Covered MD\"\ncover: ./my-cover.png\n---\n\n# Hello\n\nBody.\n",
        )
        .unwrap();
        package_file_to_epub(&md_src, &md_dest, ImportableFormat::Markdown, "with_cover").unwrap();
        let md_opf = read_zip_entry_string(&md_dest, "OEBPS/content.opf");
        assert!(md_opf.contains("<meta name=\"cover\" content=\"cover-image\"/>"));
        assert!(md_opf.contains(
            "<item id=\"cover-image\" href=\"images/cover.png\" media-type=\"image/png\" properties=\"cover-image\"/>"
        ));
        let extracted_md = crate::repository::covers::extract_epub_cover_bytes(&md_dest)
            .expect("must extract raster cover");
        assert_eq!(extracted_md.1, "image/png");
        assert_eq!(extracted_md.0, png_bytes);

        // 2. HTML <meta property="og:image"> data URI cover
        let html_src = dir.path().join("with_og.html");
        let html_dest = dir.path().join("with_og.epub");
        std::fs::write(
            &html_src,
            format!(
                "<html><head><title>OG HTML</title><meta property=\"og:image\" content=\"data:image/png;base64,{SAMPLE_PNG_BASE64}\"></head><body><p>Hi</p></body></html>"
            ),
        )
        .unwrap();
        package_file_to_epub(&html_src, &html_dest, ImportableFormat::Html, "with_og").unwrap();
        let extracted_html = crate::repository::covers::extract_epub_cover_bytes(&html_dest)
            .expect("must extract og:image data URI cover");
        assert_eq!(extracted_html.1, "image/png");
        assert_eq!(extracted_html.0, png_bytes);

        // 3. Automatic typographic SVG cover fallback (TXT with no cover)
        let txt_src = dir.path().join("plain.txt");
        let txt_dest = dir.path().join("plain.epub");
        std::fs::write(&txt_src, "Just a simple plain text story.\n").unwrap();
        package_file_to_epub(&txt_src, &txt_dest, ImportableFormat::Txt, "Midnight Chronicles")
            .unwrap();
        let txt_opf = read_zip_entry_string(&txt_dest, "OEBPS/content.opf");
        assert!(txt_opf.contains(
            "<item id=\"cover-image\" href=\"images/cover.svg\" media-type=\"image/svg+xml\" properties=\"cover-image\"/>"
        ));
        let (svg_bytes, svg_mime) = crate::repository::covers::extract_epub_cover_bytes(&txt_dest)
            .expect("must extract generated SVG cover");
        assert_eq!(svg_mime, "image/svg+xml");
        let svg_str = String::from_utf8(svg_bytes).unwrap();
        assert!(svg_str.contains("<svg "));
        assert!(svg_str.contains("viewBox=\"0 0 600 900\""));
        assert!(svg_str.contains("Midnight"));
        assert!(svg_str.contains(">TXT<"));
    }

    #[test]
    fn deterministic_dc_identifier_and_source_format_metadata() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("same.md");
        let dest1 = dir.path().join("same1.epub");
        let dest2 = dir.path().join("same2.epub");

        std::fs::write(&src, "# Deterministic\n\nSame bytes every time.\n").unwrap();
        package_file_to_epub(&src, &dest1, ImportableFormat::Markdown, "same").unwrap();
        package_file_to_epub(&src, &dest2, ImportableFormat::Markdown, "same").unwrap();

        let doc1 = EpubDoc::new(&dest1).unwrap();
        let doc2 = EpubDoc::new(&dest2).unwrap();
        let id1 = doc1.mdata("identifier").unwrap().value.clone();
        let id2 = doc2.mdata("identifier").unwrap().value.clone();
        assert!(id1.starts_with("urn:uuid:"), "unexpected id: {id1}");
        assert_eq!(id1, id2, "packaging identical bytes must yield identical dc:identifier");

        let opf = read_zip_entry_string(&dest1, "OEBPS/content.opf");
        assert!(opf.contains("<meta name=\"nexo:source-format\" content=\"md\"/>"));
    }

    #[test]
    fn packaged_txt_md_and_html_extract_isbn_emit_opf_identifier_and_use_filename_fallback() {
        let dir = tempfile::tempdir().unwrap();

        // 1. Markdown YAML frontmatter isbn + Last, First author normalization
        let md_src = dir.path().join("md_book.md");
        let md_dest = dir.path().join("md_book.epub");
        std::fs::write(
            &md_src,
            "---\ntitle: El Aleph\nauthor: Borges, Jorge Luis\nisbn: 0-14-143951-3\n---\n\n# El Aleph\n\nTexto.\n",
        )
        .unwrap();
        let md_res =
            package_file_to_epub(&md_src, &md_dest, ImportableFormat::Markdown, "md_book").unwrap();
        assert_eq!(md_res.metadata.author.as_deref(), Some("Jorge Luis Borges"));
        assert_eq!(md_res.metadata.isbn13.as_deref(), Some("9780141439518"));
        let md_opf = read_zip_entry_string(&md_dest, "OEBPS/content.opf");
        assert!(md_opf.contains("<dc:identifier>urn:isbn:9780141439518</dc:identifier>"));

        // 2. HTML <meta name="isbn">
        let html_src = dir.path().join("html_book.html");
        let html_dest = dir.path().join("html_book.epub");
        std::fs::write(
            &html_src,
            "<html><head><title>Web Essay</title><meta name=\"isbn\" content=\"978-0-306-40615-7\"></head><body><p>Hello</p></body></html>",
        )
        .unwrap();
        let html_res =
            package_file_to_epub(&html_src, &html_dest, ImportableFormat::Html, "html_book")
                .unwrap();
        assert_eq!(html_res.metadata.isbn13.as_deref(), Some("9780306406157"));
        let html_opf = read_zip_entry_string(&html_dest, "OEBPS/content.opf");
        assert!(html_opf.contains("<dc:identifier>urn:isbn:9780306406157</dc:identifier>"));

        // 3. TXT first-pages ISBN scan + smart filename fallback
        let txt_src = dir.path().join("Ursula_Le_Guin_-_Earthsea_(1968)_(z-lib.org).txt");
        let txt_dest = dir.path().join("earthsea.epub");
        std::fs::write(
            &txt_src,
            "Copyright 1968. ISBN-13: 978-0-7653-2635-5.\n\nOnly in silence the word.\n",
        )
        .unwrap();
        let txt_res = package_file_to_epub(
            &txt_src,
            &txt_dest,
            ImportableFormat::Txt,
            "Ursula_Le_Guin_-_Earthsea_(1968)_(z-lib.org)",
        )
        .unwrap();
        assert_eq!(txt_res.metadata.title, "Earthsea");
        assert_eq!(txt_res.metadata.author.as_deref(), Some("Ursula Le Guin"));
        assert_eq!(txt_res.metadata.isbn13.as_deref(), Some("9780765326355"));
        let txt_opf = read_zip_entry_string(&txt_dest, "OEBPS/content.opf");
        assert!(txt_opf.contains("<dc:identifier>urn:isbn:9780765326355</dc:identifier>"));
    }

    #[test]
    fn multibyte_utf8_after_html_tags_and_in_image_srcs_does_not_panic() {
        let dir = tempfile::tempdir().unwrap();
        let html_src = dir.path().join("utf8_edge.html");
        let html_dest = dir.path().join("utf8_edge.epub");

        // Multi-byte UTF-8 chars immediately after opening, closing, and self-closing tags,
        // plus unclosed '<' before multi-byte UTF-8, plus multi-byte UTF-8 image/cover srcs
        // whose byte index 5 falls mid-codepoint (e.g. "ééé.png", "中文.jpg").
        let html = r#"<!DOCTYPE html>
<html>
<head>
  <title>UTF-8 Edge Cases</title>
  <meta property="og:image" content="ééé.png">
</head>
<body>
  <h1>—Capítulo 1: “Prólogo”</h1>
  <p>—Hola, <i>é</i>sto es <b>ñ</b>andú</p>”texto tras cierre
  <p>Antes<br/>第1章<hr/>—fin &amp; café</p>
  <p><img src="中文.jpg" alt="中文"/><span>ñ</span>—</p>
  <p>Stray &lt; and unclosed <é and <—</p>
</body>
</html>"#;

        std::fs::write(&html_src, html).unwrap();
        let res = package_file_to_epub(&html_src, &html_dest, ImportableFormat::Html, "utf8_edge")
            .expect("packaging HTML with multi-byte UTF-8 after tags must not panic");
        assert_eq!(res.metadata.title, "UTF-8 Edge Cases");
        assert!(EpubDoc::new(&html_dest).is_ok());

        let xhtml = read_zip_entry_string(&html_dest, "OEBPS/ch001.xhtml");
        assert!(xhtml.contains("—Capítulo 1: “Prólogo”"));
        assert!(xhtml.contains("”texto tras cierre"));
        assert!(xhtml.contains("<br/>第1章"));
        assert!(xhtml.contains("<hr/>—fin &amp; café"));
        assert!(xhtml.contains("<i>é</i>sto"));
        assert!(xhtml.contains("<b>ñ</b>andú"));

        // Direct unit coverage for normalize_to_strict_xhtml_for_chapter with raw unclosed '<'
        let mut toc = Vec::new();
        let mut counter = 0usize;
        let mut assets = AssetCollector::new(None);
        let normalized = normalize_to_strict_xhtml_for_chapter(
            "<p>—</p>”<i>é</i><b>ñ</b><br/>第<—",
            "ch001.xhtml",
            &mut toc,
            &mut counter,
            &mut assets,
            false,
        );
        assert_eq!(normalized, "<p>—</p>”<i>é</i><b>ñ</b><br/>第&lt;—");

        // Direct unit coverage for multi-byte UTF-8 inputs to data-URI prefix checks
        assert!(parse_data_image_uri("ééé.png").is_none());
        assert!(parse_data_image_uri("中文.jpg").is_none());
        assert!(resolve_cover_asset("ééé.png", None).is_none());
        assert!(resolve_cover_asset("中文.jpg", None).is_none());
    }

    #[test]
    fn html_strips_project_gutenberg_boilerplate_cleans_title_and_extracts_author() {
        let dir = tempfile::tempdir().unwrap();

        // 1. Modern PG HTML with <header id="pg-header">, <footer id="pg-footer">,
        //    <title>... | Project Gutenberg</title>, and <meta name="dc.creator">.
        let modern_src = dir.path().join("frankenstein.html");
        let modern_dest = dir.path().join("frankenstein.epub");
        let modern_html = r#"<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <title>Frankenstein | Project Gutenberg</title>
  <meta name="dc.creator" content="Shelley, Mary Wollstonecraft, 1797-1851">
</head>
<body>
  <header class="pg-boilerplate pgheader" id="pg-header" lang="en">
    <h2 id="pg-header-heading">The Project Gutenberg eBook of Frankenstein</h2>
    <div class="container" id="pg-machine-header">
      <p><strong>Title</strong>: Frankenstein</p>
      <div id="pg-header-authlist">
        <p><strong>Author</strong>: Mary Wollstonecraft Shelley</p>
      </div>
    </div>
    <div id="pg-start-separator">
      <span>*** START OF THE PROJECT GUTENBERG EBOOK FRANKENSTEIN ***</span>
    </div>
  </header>
  <h1>Frankenstein;</h1>
  <p>You will rejoice to hear that no disaster has accompanied the commencement of an enterprise.</p>
  <footer class="pg-boilerplate pgheader" id="pg-footer" lang="en">
    <div id="pg-end-separator">
      <span>*** END OF THE PROJECT GUTENBERG EBOOK FRANKENSTEIN ***</span>
    </div>
    <h2 id="pg-footer-heading">THE FULL PROJECT GUTENBERG LICENSE</h2>
    <div>Boilerplate license text that must not appear.</div>
  </footer>
</body>
</html>"#;
        std::fs::write(&modern_src, modern_html).unwrap();

        let res =
            package_file_to_epub(&modern_src, &modern_dest, ImportableFormat::Html, "frankenstein")
                .unwrap();
        assert_eq!(res.metadata.title, "Frankenstein");
        assert_eq!(res.metadata.author.as_deref(), Some("Mary Wollstonecraft Shelley"));

        let xhtml = read_zip_entry_string(&modern_dest, "OEBPS/ch001.xhtml");
        assert!(xhtml.contains("Frankenstein;"));
        assert!(xhtml.contains("You will rejoice to hear"));
        assert!(!xhtml.contains("START OF THE PROJECT GUTENBERG EBOOK"));
        assert!(!xhtml.contains("THE FULL PROJECT GUTENBERG LICENSE"));
        assert!(!xhtml.contains("Boilerplate license text"));
        assert!(!xhtml.contains("pg-header"));
        assert!(!xhtml.contains("pg-footer"));

        // 2. HTML without <meta name="author"> or dc.creator, extracting Author: from #pg-header,
        //    plus cleaning "The Project Gutenberg eBook of ... - Project Gutenberg".
        let header_author_src = dir.path().join("header_author.html");
        let header_author_dest = dir.path().join("header_author.epub");
        let header_author_html = r#"<!DOCTYPE html>
<html lang="en">
<head>
  <title>The Project Gutenberg eBook of Pride and Prejudice - Project Gutenberg</title>
</head>
<body>
  <section id="pg-header">
    <div><p><strong>Author</strong>: Jane Austen</p></div>
  </section>
  <h1>Chapter 1</h1>
  <p>It is a truth universally acknowledged.</p>
  <div class="pg-boilerplate">
    <p>License footer text.</p>
  </div>
</body>
</html>"#;
        std::fs::write(&header_author_src, header_author_html).unwrap();
        let res2 = package_file_to_epub(
            &header_author_src,
            &header_author_dest,
            ImportableFormat::Html,
            "header_author",
        )
        .unwrap();
        assert_eq!(res2.metadata.title, "Pride and Prejudice");
        assert_eq!(res2.metadata.author.as_deref(), Some("Jane Austen"));
        let xhtml2 = read_zip_entry_string(&header_author_dest, "OEBPS/ch001.xhtml");
        assert!(xhtml2.contains("It is a truth universally acknowledged."));
        assert!(!xhtml2.contains("License footer text."));

        // 3. Legacy PG HTML with *** START/END OF THIS PROJECT GUTENBERG EBOOK *** wrappers
        //    and <meta name="DC.Creator"> (uppercase).
        let legacy_src = dir.path().join("legacy_pg.html");
        let legacy_dest = dir.path().join("legacy_pg.epub");
        let legacy_html = r#"<html>
<head>
  <title>The Project Gutenberg eBook of Moby Dick</title>
  <meta name="DC.Creator" content="Melville, Herman">
</head>
<body>
  <pre>
The Project Gutenberg EBook of Moby Dick
*** START OF THIS PROJECT GUTENBERG EBOOK MOBY DICK ***
  </pre>
  <h1>Call me Ishmael.</h1>
  <p>Some years ago—never mind how long precisely.</p>
  <pre>
*** END OF THIS PROJECT GUTENBERG EBOOK MOBY DICK ***
End of Project Gutenberg license.
  </pre>
</body>
</html>"#;
        std::fs::write(&legacy_src, legacy_html).unwrap();
        let res3 =
            package_file_to_epub(&legacy_src, &legacy_dest, ImportableFormat::Html, "legacy_pg")
                .unwrap();
        assert_eq!(res3.metadata.title, "Moby Dick");
        assert_eq!(res3.metadata.author.as_deref(), Some("Herman Melville"));
        let xhtml3 = read_zip_entry_string(&legacy_dest, "OEBPS/ch001.xhtml");
        assert!(xhtml3.contains("Call me Ishmael."));
        assert!(xhtml3.contains("Some years ago"));
        assert!(!xhtml3.contains("START OF THIS PROJECT GUTENBERG"));
        assert!(!xhtml3.contains("End of Project Gutenberg license."));
    }
}
