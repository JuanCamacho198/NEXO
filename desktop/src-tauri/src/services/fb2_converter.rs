//! FictionBook 2.0 / 2.1 (`.fb2` and `.fb2.zip`) → canonical EPUB 3 converter.
//!
//! Converts FB2 XML archives into the shared [`ConvertedDocument`] representation
//! consumed by [`super::epub_packager`]:
//! - `.fb2.zip` extraction with strict anti-zip-bomb capping (<= 100 MiB).
//! - XML prolog / BOM charset detection (`utf-8`, `windows-1251`, `iso-8859-1`,
//!   `utf-16le`/`utf-16be`, `koi8-r`, etc.) via `encoding_rs`.
//! - `<description><title-info>` metadata (`book-title`, authors, `annotation`,
//!   `lang`, `<coverpage><image>`, and `<publish-info><isbn>`).
//! - `<binary>` base64 payloads decoded and mapped to `images/cover.*` or
//!   `images/img-NNN.*` with magic-byte media-type sniffing.
//! - `<section>` hierarchy mapped to EPUB 3 chapters + TOC.
//! - `<body name="notes">` (and `<body name="comments">`) mapped to
//!   `notes.xhtml` with `epub:type="footnote"` and rewritten `epub:type="noteref"`
//!   references from main body chapters.

use std::collections::{HashMap, HashSet};
use std::io::{Cursor, Read};

use encoding_rs::Encoding;
use quick_xml::events::{BytesStart, Event};
use quick_xml::Reader;
use zip::ZipArchive;

use crate::error::{AppError, AppResult};
use crate::services::book_metadata::{
    decode_html_xml_entities, normalize_author_name, normalize_series_index,
};
use crate::services::epub_packager::{
    decode_base64, detect_image_media_type, escape_xml, Chapter, ConvertedDocument, CoverAsset,
    EmbeddedAsset, PackagedMetadata, TocEntry, MAX_EMBEDDED_IMAGE_BYTES,
};
use crate::services::isbn::{extract_isbn_from_text, normalize_isbn_candidate};

/// Maximum allowed uncompressed FB2 payload size (100 MiB) to guard against zip bombs.
pub(crate) const MAX_FB2_UNCOMPRESSED_BYTES: u64 = 100 * 1024 * 1024;
const MAX_TOTAL_BINARY_BYTES: usize = 80 * 1024 * 1024;

/// Convert raw `.fb2.zip` archive bytes into a [`ConvertedDocument`].
pub(crate) fn convert_fb2_zip_bytes(
    zip_bytes: &[u8],
    fallback_title: &str,
) -> AppResult<ConvertedDocument> {
    let xml_bytes = extract_fb2_from_zip(zip_bytes)?;
    convert_fb2_bytes(&xml_bytes, fallback_title)
}

/// Extract the primary `.fb2` entry from a `.fb2.zip` archive, enforcing the
/// 100 MiB uncompressed ceiling both from header metadata and while streaming.
pub(crate) fn extract_fb2_from_zip(zip_bytes: &[u8]) -> AppResult<Vec<u8>> {
    let mut archive = ZipArchive::new(Cursor::new(zip_bytes))
        .map_err(|err| AppError::ImportError(format!("Invalid .fb2.zip archive: {err}")))?;

    let mut fb2_index: Option<usize> = None;
    let mut xml_fallback_index: Option<usize> = None;

    for idx in 0..archive.len() {
        let entry = archive
            .by_index(idx)
            .map_err(|err| AppError::ImportError(format!("Failed to read zip entry: {err}")))?;
        if entry.is_dir() {
            continue;
        }
        let name = entry.name();
        if is_ignored_archive_entry(name) {
            continue;
        }
        let lower = name.to_ascii_lowercase();
        if lower.ends_with(".fb2") {
            fb2_index = Some(idx);
            break;
        }
        if xml_fallback_index.is_none() && lower.ends_with(".xml") {
            xml_fallback_index = Some(idx);
        }
    }

    let target_index = fb2_index.or(xml_fallback_index).ok_or_else(|| {
        AppError::ImportError("No .fb2 document found inside .fb2.zip archive".to_string())
    })?;

    let mut entry = archive
        .by_index(target_index)
        .map_err(|err| AppError::ImportError(format!("Failed to open .fb2 entry: {err}")))?;

    if entry.size() > MAX_FB2_UNCOMPRESSED_BYTES {
        return Err(AppError::ImportError(format!(
            "FB2 archive entry exceeds maximum uncompressed size of {} MB",
            MAX_FB2_UNCOMPRESSED_BYTES / (1024 * 1024)
        )));
    }

    let mut out = Vec::with_capacity(entry.size().min(1024 * 1024) as usize);
    let mut limited = entry.by_ref().take(MAX_FB2_UNCOMPRESSED_BYTES + 1);
    limited
        .read_to_end(&mut out)
        .map_err(|err| AppError::ImportError(format!("Failed to decompress .fb2 entry: {err}")))?;

    if out.len() as u64 > MAX_FB2_UNCOMPRESSED_BYTES {
        return Err(AppError::ImportError(format!(
            "FB2 archive entry exceeds maximum uncompressed size of {} MB",
            MAX_FB2_UNCOMPRESSED_BYTES / (1024 * 1024)
        )));
    }

    Ok(out)
}

fn is_ignored_archive_entry(name: &str) -> bool {
    let normalized = name.replace('\\', "/");
    if normalized.starts_with("__MACOSX/") || normalized.contains("/__MACOSX/") {
        return true;
    }
    let basename = normalized.rsplit('/').next().unwrap_or(&normalized);
    basename.starts_with("._")
}

/// Detect the XML character encoding from BOM or `<?xml ... encoding="..."?>`
/// prolog and decode into a UTF-8 string with normalized `\n` line endings.
pub(crate) fn decode_fb2_xml_bytes(bytes: &[u8]) -> AppResult<String> {
    if bytes.is_empty() {
        return Err(AppError::ImportError("FB2 file is empty".to_string()));
    }
    if bytes.len() as u64 > MAX_FB2_UNCOMPRESSED_BYTES {
        return Err(AppError::ImportError(format!(
            "FB2 file exceeds maximum size of {} MB",
            MAX_FB2_UNCOMPRESSED_BYTES / (1024 * 1024)
        )));
    }

    let decoded = if let Some(rest) = bytes.strip_prefix(&[0xEF, 0xBB, 0xBF]) {
        let (cow, _, _) = encoding_rs::UTF_8.decode(rest);
        cow.into_owned()
    } else if let Some(rest) = bytes.strip_prefix(&[0xFF, 0xFE]) {
        let (cow, _, _) = encoding_rs::UTF_16LE.decode(rest);
        cow.into_owned()
    } else if let Some(rest) = bytes.strip_prefix(&[0xFE, 0xFF]) {
        let (cow, _, _) = encoding_rs::UTF_16BE.decode(rest);
        cow.into_owned()
    } else if bytes.len() >= 4
        && bytes[0] == b'<'
        && bytes[1] == 0
        && bytes[2] == b'?'
        && bytes[3] == 0
    {
        let (cow, _, _) = encoding_rs::UTF_16LE.decode(bytes);
        cow.into_owned()
    } else if bytes.len() >= 4
        && bytes[0] == 0
        && bytes[1] == b'<'
        && bytes[2] == 0
        && bytes[3] == b'?'
    {
        let (cow, _, _) = encoding_rs::UTF_16BE.decode(bytes);
        cow.into_owned()
    } else if let Some(encoding) = detect_xml_prolog_encoding(bytes) {
        let (cow, _, _) = encoding.decode(bytes);
        cow.into_owned()
    } else if let Ok(utf8) = std::str::from_utf8(bytes) {
        utf8.to_string()
    } else {
        // Legacy Russian FB2 files without an encoding header are overwhelmingly Windows-1251.
        let (cow, _, _) = encoding_rs::WINDOWS_1251.decode(bytes);
        cow.into_owned()
    };

    let clean = decoded.strip_prefix('\u{FEFF}').unwrap_or(&decoded);
    Ok(clean.replace("\r\n", "\n").replace('\r', "\n"))
}

fn detect_xml_prolog_encoding(bytes: &[u8]) -> Option<&'static Encoding> {
    let head_len = bytes.len().min(512);
    let head: String = bytes[..head_len].iter().map(|&b| b as char).collect();
    let trimmed = head.trim_start();
    if !trimmed.starts_with("<?xml") {
        return None;
    }
    let end = trimmed.find("?>")?;
    let prolog = &trimmed[..end];
    let lower = prolog.to_ascii_lowercase();
    let enc_idx = lower.find("encoding")?;
    let after_key = prolog[enc_idx + "encoding".len()..].trim_start();
    let after_eq = after_key.strip_prefix('=')?.trim_start();
    let quote = after_eq.chars().next()?;
    if quote != '"' && quote != '\'' {
        return None;
    }
    let rest = &after_eq[1..];
    let close = rest.find(quote)?;
    let label = rest[..close].trim();
    if label.is_empty() {
        return None;
    }
    Encoding::for_label(label.as_bytes())
}

// ─── Internal FB2 AST ────────────────────────────────────────────────────────

#[derive(Default)]
struct Fb2Author {
    first_name: String,
    middle_name: String,
    last_name: String,
    nickname: String,
}

impl Fb2Author {
    fn format_display(&self) -> Option<String> {
        let parts: Vec<&str> =
            [self.first_name.trim(), self.middle_name.trim(), self.last_name.trim()]
                .into_iter()
                .filter(|s| !s.is_empty())
                .collect();
        let candidate =
            if !parts.is_empty() { parts.join(" ") } else { self.nickname.trim().to_string() };
        normalize_author_name(&candidate)
    }
}

#[derive(Default)]
struct Fb2Binary {
    content_type: Option<String>,
    data: Vec<u8>,
}

#[derive(Default)]
struct Fb2SectionNode {
    id: Option<String>,
    title: String,
    /// Direct HTML content before any child `<section>`s (or all content if leaf).
    html: String,
    /// Child `<section>` elements.
    children: Vec<Fb2SectionNode>,
    /// All element `id` attributes appearing inside this section.
    anchor_ids: Vec<String>,
}

#[derive(Default)]
struct Fb2BodyNode {
    name: Option<String>,
    title: String,
    preamble_html: String,
    sections: Vec<Fb2SectionNode>,
}

impl Fb2BodyNode {
    fn is_notes_body(&self) -> bool {
        self.name
            .as_deref()
            .is_some_and(|n| n.eq_ignore_ascii_case("notes") || n.eq_ignore_ascii_case("comments"))
    }
}

struct ParsedFb2 {
    title: Option<String>,
    authors: Vec<Fb2Author>,
    annotation: String,
    language: Option<String>,
    isbn13: Option<String>,
    series: Option<String>,
    series_index: Option<String>,
    cover_ref: Option<String>,
    bodies: Vec<Fb2BodyNode>,
    binaries: HashMap<String, Fb2Binary>,
}

/// Convert raw `.fb2` XML bytes into a [`ConvertedDocument`].
pub(crate) fn convert_fb2_bytes(
    bytes: &[u8],
    fallback_title: &str,
) -> AppResult<ConvertedDocument> {
    let xml = decode_fb2_xml_bytes(bytes)?;
    let parsed = parse_fb2_xml(&xml)?;
    assemble_fb2_document(parsed, fallback_title)
}

fn local_name_lower(raw: &[u8]) -> String {
    let tail = raw.rsplit(|&b| b == b':').next().unwrap_or(raw);
    String::from_utf8_lossy(tail).to_ascii_lowercase()
}

fn get_attr_local(start: &BytesStart<'_>, target_local: &str) -> Option<String> {
    for attr in start.attributes().flatten() {
        let key = local_name_lower(attr.key.as_ref());
        if key == target_local {
            let decoded = String::from_utf8_lossy(&attr.value);
            return Some(decode_html_xml_entities(&decoded));
        }
    }
    None
}

fn parse_fb2_xml(xml: &str) -> AppResult<ParsedFb2> {
    let mut reader = Reader::from_str(xml);
    reader.config_mut().trim_text(false);
    reader.config_mut().check_end_names = false;

    let mut title: Option<String> = None;
    let mut authors: Vec<Fb2Author> = Vec::new();
    let mut current_author: Option<Fb2Author> = None;
    let mut annotation = String::new();
    let mut language: Option<String> = None;
    let mut isbn13: Option<String> = None;
    let mut series: Option<String> = None;
    let mut series_index: Option<String> = None;
    let mut cover_ref: Option<String> = None;
    let mut bodies: Vec<Fb2BodyNode> = Vec::new();
    let mut binaries: HashMap<String, Fb2Binary> = HashMap::new();
    let mut total_binary_bytes: usize = 0;

    // Context stack tracking XML path.
    let mut in_description = false;
    let mut in_title_info = false;
    let mut in_publish_info = false;
    let mut in_coverpage = false;
    let mut in_annotation = false;
    let mut meta_text_field: Option<String> = None;
    let mut meta_text_buf = String::new();

    // Binary capture state.
    let mut active_binary: Option<(String, Option<String>, String)> = None;

    // Body / section capture state.
    let mut active_body: Option<Fb2BodyNode> = None;
    let mut section_stack: Vec<Fb2SectionNode> = Vec::new();
    let mut in_title_depth: usize = 0;
    let mut title_text_buf = String::new();
    let mut inline_para_depth: usize = 0;
    let mut open_html_tags: Vec<String> = Vec::new();
    let mut saw_fictionbook_root = false;

    let mut append_body_html =
        |body: &mut Option<Fb2BodyNode>, sections: &mut [Fb2SectionNode], snippet: &str| {
            if let Some(sec) = sections.last_mut() {
                sec.html.push_str(snippet);
            } else if let Some(b) = body.as_mut() {
                b.preamble_html.push_str(snippet);
            }
        };

    loop {
        match reader.read_event() {
            Ok(Event::Start(ref e)) => {
                let tag = local_name_lower(e.name().as_ref());
                if tag == "fictionbook" {
                    saw_fictionbook_root = true;
                    continue;
                }

                if tag == "binary" {
                    let id = get_attr_local(e, "id").unwrap_or_default().trim().to_string();
                    let content_type = get_attr_local(e, "content-type")
                        .map(|v| v.trim().to_string())
                        .filter(|v| !v.is_empty());
                    if !id.is_empty() {
                        active_binary = Some((id, content_type, String::new()));
                    }
                    continue;
                }

                if active_binary.is_some() {
                    continue;
                }

                if tag == "description" && active_body.is_none() {
                    in_description = true;
                    continue;
                }

                if in_description {
                    match tag.as_str() {
                        "title-info" => in_title_info = true,
                        "publish-info" => in_publish_info = true,
                        "coverpage" if in_title_info => in_coverpage = true,
                        "annotation" if in_title_info => in_annotation = true,
                        "author" if in_title_info => current_author = Some(Fb2Author::default()),
                        "sequence" if in_title_info && series.is_none() => {
                            if let Some(name) = get_attr_local(e, "name")
                                .map(|v| v.split_whitespace().collect::<Vec<_>>().join(" "))
                                .filter(|v| !v.is_empty())
                            {
                                series = Some(name);
                                series_index = get_attr_local(e, "number")
                                    .map(|v| normalize_series_index(&v))
                                    .filter(|v| !v.is_empty());
                            }
                        }
                        "image" if in_coverpage && cover_ref.is_none() => {
                            if let Some(href) = get_attr_local(e, "href") {
                                let clean = href.trim().trim_start_matches('#').to_string();
                                if !clean.is_empty() {
                                    cover_ref = Some(clean);
                                }
                            }
                        }
                        "book-title" | "lang" if in_title_info && current_author.is_none() => {
                            meta_text_buf.clear();
                            meta_text_field = Some(tag);
                        }
                        "first-name" | "middle-name" | "last-name" | "nickname"
                            if current_author.is_some() =>
                        {
                            meta_text_buf.clear();
                            meta_text_field = Some(tag);
                        }
                        "isbn" if in_publish_info => {
                            meta_text_buf.clear();
                            meta_text_field = Some(tag);
                        }
                        "p" if in_annotation
                            && !annotation.is_empty()
                            && !annotation.ends_with('\n') =>
                        {
                            annotation.push('\n');
                        }
                        _ => {}
                    }
                    continue;
                }

                if tag == "body" {
                    let name = get_attr_local(e, "name")
                        .map(|v| v.trim().to_string())
                        .filter(|v| !v.is_empty());
                    active_body = Some(Fb2BodyNode { name, ..Default::default() });
                    section_stack.clear();
                    open_html_tags.clear();
                    inline_para_depth = 0;
                    in_title_depth = 0;
                    continue;
                }

                if active_body.is_some() {
                    handle_body_start_tag(
                        &tag,
                        e,
                        false,
                        &mut active_body,
                        &mut section_stack,
                        &mut in_title_depth,
                        &mut title_text_buf,
                        &mut inline_para_depth,
                        &mut open_html_tags,
                        &mut append_body_html,
                    );
                }
            }
            Ok(Event::Empty(ref e)) => {
                let tag = local_name_lower(e.name().as_ref());
                if in_description {
                    if tag == "image" && in_coverpage && cover_ref.is_none() {
                        if let Some(href) = get_attr_local(e, "href") {
                            let clean = href.trim().trim_start_matches('#').to_string();
                            if !clean.is_empty() {
                                cover_ref = Some(clean);
                            }
                        }
                    } else if tag == "sequence" && in_title_info && series.is_none() {
                        if let Some(name) = get_attr_local(e, "name")
                            .map(|v| v.split_whitespace().collect::<Vec<_>>().join(" "))
                            .filter(|v| !v.is_empty())
                        {
                            series = Some(name);
                            series_index = get_attr_local(e, "number")
                                .map(|v| normalize_series_index(&v))
                                .filter(|v| !v.is_empty());
                        }
                    }
                    continue;
                }
                if active_body.is_some() {
                    handle_body_start_tag(
                        &tag,
                        e,
                        true,
                        &mut active_body,
                        &mut section_stack,
                        &mut in_title_depth,
                        &mut title_text_buf,
                        &mut inline_para_depth,
                        &mut open_html_tags,
                        &mut append_body_html,
                    );
                }
            }
            Ok(Event::End(ref e)) => {
                let tag = local_name_lower(e.name().as_ref());

                if tag == "binary" {
                    if let Some((id, content_type, b64)) = active_binary.take() {
                        if let Some(decoded) = decode_base64(&b64) {
                            if !decoded.is_empty()
                                && decoded.len() <= MAX_EMBEDDED_IMAGE_BYTES
                                && total_binary_bytes + decoded.len() <= MAX_TOTAL_BINARY_BYTES
                            {
                                total_binary_bytes += decoded.len();
                                binaries.insert(id, Fb2Binary { content_type, data: decoded });
                            }
                        }
                    }
                    continue;
                }

                if active_binary.is_some() {
                    continue;
                }

                if in_description {
                    if meta_text_field.as_deref() == Some(tag.as_str()) {
                        let value = meta_text_buf.split_whitespace().collect::<Vec<_>>().join(" ");
                        match tag.as_str() {
                            "book-title" if !value.is_empty() && title.is_none() => {
                                title = Some(value);
                            }
                            "lang" if !value.is_empty() && language.is_none() => {
                                language = Some(value);
                            }
                            "first-name" => {
                                if let Some(a) = current_author.as_mut() {
                                    a.first_name = value;
                                }
                            }
                            "middle-name" => {
                                if let Some(a) = current_author.as_mut() {
                                    a.middle_name = value;
                                }
                            }
                            "last-name" => {
                                if let Some(a) = current_author.as_mut() {
                                    a.last_name = value;
                                }
                            }
                            "nickname" => {
                                if let Some(a) = current_author.as_mut() {
                                    a.nickname = value;
                                }
                            }
                            "isbn" if isbn13.is_none() => {
                                isbn13 = normalize_isbn_candidate(&value);
                            }
                            _ => {}
                        }
                        meta_text_buf.clear();
                        meta_text_field = None;
                    }

                    match tag.as_str() {
                        "author" => {
                            if let Some(a) = current_author.take() {
                                authors.push(a);
                            }
                        }
                        "coverpage" => in_coverpage = false,
                        "annotation" => in_annotation = false,
                        "title-info" => in_title_info = false,
                        "publish-info" => in_publish_info = false,
                        "description" => in_description = false,
                        _ => {}
                    }
                    continue;
                }

                if active_body.is_some() {
                    if tag == "body" {
                        // Close any unclosed sections gracefully.
                        while let Some(finished) = section_stack.pop() {
                            if let Some(parent) = section_stack.last_mut() {
                                parent.children.push(finished);
                            } else if let Some(body) = active_body.as_mut() {
                                body.sections.push(finished);
                            }
                        }
                        if let Some(body) = active_body.take() {
                            bodies.push(body);
                        }
                        open_html_tags.clear();
                        inline_para_depth = 0;
                        in_title_depth = 0;
                        continue;
                    }

                    if tag == "section" {
                        // Flush any open inline/block tags inside the section before popping.
                        while let Some(open_tag) = open_html_tags.pop() {
                            append_body_html(
                                &mut active_body,
                                &mut section_stack,
                                &format!("</{open_tag}>"),
                            );
                        }
                        inline_para_depth = 0;
                        if let Some(finished) = section_stack.pop() {
                            if let Some(parent) = section_stack.last_mut() {
                                parent.children.push(finished);
                            } else if let Some(body) = active_body.as_mut() {
                                body.sections.push(finished);
                            }
                        }
                        continue;
                    }

                    if tag == "title" && in_title_depth > 0 {
                        in_title_depth -= 1;
                        if in_title_depth == 0 {
                            let clean_title =
                                title_text_buf.split_whitespace().collect::<Vec<_>>().join(" ");
                            if !clean_title.is_empty() {
                                if let Some(sec) = section_stack.last_mut() {
                                    if sec.title.is_empty() {
                                        sec.title = clean_title;
                                    }
                                } else if let Some(body) = active_body.as_mut() {
                                    if body.title.is_empty() {
                                        body.title = clean_title;
                                    }
                                }
                            }
                            title_text_buf.clear();
                        }
                        continue;
                    }

                    if in_title_depth > 0 {
                        if tag == "p"
                            && !title_text_buf.ends_with(' ')
                            && !title_text_buf.is_empty()
                        {
                            title_text_buf.push(' ');
                        }
                        continue;
                    }

                    handle_body_end_tag(
                        &tag,
                        &mut active_body,
                        &mut section_stack,
                        &mut inline_para_depth,
                        &mut open_html_tags,
                        &mut append_body_html,
                    );
                }
            }
            Ok(Event::Text(ref e)) => {
                if let Ok(text) = e.decode() {
                    append_fb2_text(
                        &text,
                        &mut active_binary,
                        in_description,
                        in_annotation,
                        &meta_text_field,
                        &mut meta_text_buf,
                        &mut annotation,
                        &mut active_body,
                        &mut section_stack,
                        in_title_depth,
                        &mut title_text_buf,
                    );
                }
            }
            Ok(Event::CData(ref e)) => {
                if let Ok(text) = e.decode() {
                    append_fb2_text(
                        &text,
                        &mut active_binary,
                        in_description,
                        in_annotation,
                        &meta_text_field,
                        &mut meta_text_buf,
                        &mut annotation,
                        &mut active_body,
                        &mut section_stack,
                        in_title_depth,
                        &mut title_text_buf,
                    );
                }
            }
            Ok(Event::GeneralRef(ref e)) => {
                let resolved = if let Ok(Some(ch)) = e.resolve_char_ref() {
                    ch.to_string()
                } else if let Ok(name) = e.decode() {
                    decode_html_xml_entities(&format!("&{name};"))
                } else {
                    String::new()
                };
                if !resolved.is_empty() {
                    append_fb2_text(
                        &resolved,
                        &mut active_binary,
                        in_description,
                        in_annotation,
                        &meta_text_field,
                        &mut meta_text_buf,
                        &mut annotation,
                        &mut active_body,
                        &mut section_stack,
                        in_title_depth,
                        &mut title_text_buf,
                    );
                }
            }
            Ok(Event::Eof) => break,
            Err(err) => {
                return Err(AppError::ImportError(format!("Malformed FB2 XML: {err}")));
            }
            _ => {}
        }
    }

    if !saw_fictionbook_root && bodies.is_empty() {
        return Err(AppError::ImportError(
            "Input does not appear to be a valid FictionBook (FB2) document".to_string(),
        ));
    }

    Ok(ParsedFb2 {
        title,
        authors,
        annotation,
        language,
        isbn13,
        series,
        series_index,
        cover_ref,
        bodies,
        binaries,
    })
}

#[allow(clippy::too_many_arguments)]
fn append_fb2_text(
    text: &str,
    active_binary: &mut Option<(String, Option<String>, String)>,
    in_description: bool,
    in_annotation: bool,
    meta_text_field: &Option<String>,
    meta_text_buf: &mut String,
    annotation: &mut String,
    active_body: &mut Option<Fb2BodyNode>,
    section_stack: &mut [Fb2SectionNode],
    in_title_depth: usize,
    title_text_buf: &mut String,
) {
    if let Some((_, _, ref mut b64)) = active_binary {
        b64.push_str(text);
        return;
    }
    if in_description {
        if meta_text_field.is_some() {
            meta_text_buf.push_str(text);
        } else if in_annotation {
            annotation.push_str(text);
        }
        return;
    }
    if active_body.is_some() {
        if in_title_depth > 0 {
            title_text_buf.push_str(text);
        } else {
            let escaped = escape_xml(text);
            if let Some(sec) = section_stack.last_mut() {
                sec.html.push_str(&escaped);
            } else if let Some(b) = active_body.as_mut() {
                b.preamble_html.push_str(&escaped);
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn handle_body_start_tag<F>(
    tag: &str,
    e: &BytesStart<'_>,
    is_empty: bool,
    active_body: &mut Option<Fb2BodyNode>,
    section_stack: &mut Vec<Fb2SectionNode>,
    in_title_depth: &mut usize,
    title_text_buf: &mut String,
    inline_para_depth: &mut usize,
    open_html_tags: &mut Vec<String>,
    append_html: &mut F,
) where
    F: FnMut(&mut Option<Fb2BodyNode>, &mut [Fb2SectionNode], &str),
{
    if tag == "section" {
        if is_empty {
            return;
        }
        let id = get_attr_local(e, "id").map(|v| v.trim().to_string()).filter(|v| !v.is_empty());
        let mut node = Fb2SectionNode { id: id.clone(), ..Default::default() };
        if let Some(id_val) = id {
            node.anchor_ids.push(id_val);
        }
        section_stack.push(node);
        return;
    }

    if tag == "title" {
        if !is_empty {
            *in_title_depth += 1;
            if *in_title_depth == 1 {
                title_text_buf.clear();
            }
        }
        return;
    }

    if *in_title_depth > 0 {
        return;
    }

    let id_attr = get_attr_local(e, "id").map(|v| v.trim().to_string()).filter(|v| !v.is_empty());
    if let Some(ref id_val) = id_attr {
        if let Some(sec) = section_stack.last_mut() {
            sec.anchor_ids.push(id_val.clone());
        }
    }

    let id_fragment =
        id_attr.as_deref().map(|id| format!(" id=\"{}\"", escape_xml(id))).unwrap_or_default();

    match tag {
        "p" => {
            if is_empty {
                append_html(active_body, section_stack, &format!("<p{id_fragment}></p>\n"));
            } else {
                *inline_para_depth += 1;
                open_html_tags.push("p".to_string());
                append_html(active_body, section_stack, &format!("<p{id_fragment}>"));
            }
        }
        "subtitle" if !is_empty => {
            *inline_para_depth += 1;
            open_html_tags.push("h3".to_string());
            append_html(
                active_body,
                section_stack,
                &format!("<h3 class=\"subtitle\"{id_fragment}>"),
            );
        }
        "empty-line" => {
            append_html(active_body, section_stack, "<p class=\"empty-line\">&#160;</p>\n");
        }
        "epigraph" if !is_empty => {
            open_html_tags.push("blockquote".to_string());
            append_html(
                active_body,
                section_stack,
                &format!("<blockquote class=\"epigraph\"{id_fragment}>\n"),
            );
        }
        "cite" if !is_empty => {
            open_html_tags.push("blockquote".to_string());
            append_html(
                active_body,
                section_stack,
                &format!("<blockquote class=\"cite\"{id_fragment}>\n"),
            );
        }
        "text-author" if !is_empty => {
            *inline_para_depth += 1;
            open_html_tags.push("p".to_string());
            append_html(
                active_body,
                section_stack,
                &format!("<p class=\"text-author\"{id_fragment}>"),
            );
        }
        "poem" if !is_empty => {
            open_html_tags.push("div".to_string());
            append_html(
                active_body,
                section_stack,
                &format!("<div class=\"poem\"{id_fragment}>\n"),
            );
        }
        "stanza" if !is_empty => {
            open_html_tags.push("div".to_string());
            append_html(
                active_body,
                section_stack,
                &format!("<div class=\"stanza\"{id_fragment}>\n"),
            );
        }
        "v" => {
            if is_empty {
                append_html(active_body, section_stack, "<p class=\"verse\">&#160;</p>\n");
            } else {
                *inline_para_depth += 1;
                open_html_tags.push("p".to_string());
                append_html(
                    active_body,
                    section_stack,
                    &format!("<p class=\"verse\"{id_fragment}>"),
                );
            }
        }
        "date" if !is_empty => {
            *inline_para_depth += 1;
            open_html_tags.push("p".to_string());
            append_html(active_body, section_stack, &format!("<p class=\"date\"{id_fragment}>"));
        }
        "emphasis" if !is_empty => {
            open_html_tags.push("em".to_string());
            append_html(active_body, section_stack, "<em>");
        }
        "strong" if !is_empty => {
            open_html_tags.push("strong".to_string());
            append_html(active_body, section_stack, "<strong>");
        }
        "strikethrough" if !is_empty => {
            open_html_tags.push("del".to_string());
            append_html(active_body, section_stack, "<del>");
        }
        "sub" if !is_empty => {
            open_html_tags.push("sub".to_string());
            append_html(active_body, section_stack, "<sub>");
        }
        "sup" if !is_empty => {
            open_html_tags.push("sup".to_string());
            append_html(active_body, section_stack, "<sup>");
        }
        "code" if !is_empty => {
            open_html_tags.push("code".to_string());
            append_html(active_body, section_stack, "<code>");
        }
        "a" if !is_empty => {
            let raw_href = get_attr_local(e, "href").unwrap_or_default();
            let trimmed_href = raw_href.trim();
            let link_type = get_attr_local(e, "type").unwrap_or_default();
            let is_note = link_type.eq_ignore_ascii_case("note");
            let safe_href = sanitize_fb2_href(trimmed_href);
            open_html_tags.push("a".to_string());
            if let Some(href) = safe_href {
                if is_note {
                    append_html(
                        active_body,
                        section_stack,
                        &format!(
                            "<a epub:type=\"noteref\" class=\"noteref\" href=\"{}\">",
                            escape_xml(&href)
                        ),
                    );
                } else {
                    append_html(
                        active_body,
                        section_stack,
                        &format!("<a href=\"{}\">", escape_xml(&href)),
                    );
                }
            } else {
                append_html(active_body, section_stack, "<a>");
            }
        }
        "image" => {
            if let Some(href) = get_attr_local(e, "href") {
                let bin_id = href.trim().trim_start_matches('#');
                if !bin_id.is_empty() {
                    let alt = get_attr_local(e, "alt").unwrap_or_default();
                    let img_tag = format!(
                        "<img src=\"fb2-binary://{}\" alt=\"{}\"/>",
                        escape_xml(bin_id),
                        escape_xml(alt.trim())
                    );
                    if *inline_para_depth > 0 {
                        append_html(active_body, section_stack, &img_tag);
                    } else {
                        append_html(
                            active_body,
                            section_stack,
                            &format!("<p class=\"fb2-image\">{img_tag}</p>\n"),
                        );
                    }
                }
            }
        }
        "table" if !is_empty => {
            open_html_tags.push("table".to_string());
            append_html(active_body, section_stack, &format!("<table{id_fragment}>\n"));
        }
        "tr" if !is_empty => {
            open_html_tags.push("tr".to_string());
            append_html(active_body, section_stack, "<tr>");
        }
        "th" if !is_empty => {
            *inline_para_depth += 1;
            open_html_tags.push("th".to_string());
            append_html(active_body, section_stack, "<th>");
        }
        "td" if !is_empty => {
            *inline_para_depth += 1;
            open_html_tags.push("td".to_string());
            append_html(active_body, section_stack, "<td>");
        }
        _ => {}
    }
}

fn handle_body_end_tag<F>(
    tag: &str,
    active_body: &mut Option<Fb2BodyNode>,
    section_stack: &mut [Fb2SectionNode],
    inline_para_depth: &mut usize,
    open_html_tags: &mut Vec<String>,
    append_html: &mut F,
) where
    F: FnMut(&mut Option<Fb2BodyNode>, &mut [Fb2SectionNode], &str),
{
    let expected = match tag {
        "p" | "text-author" | "v" | "date" => Some(("p", true)),
        "subtitle" => Some(("h3", true)),
        "epigraph" | "cite" => Some(("blockquote", false)),
        "poem" | "stanza" => Some(("div", false)),
        "emphasis" => Some(("em", false)),
        "strong" => Some(("strong", false)),
        "strikethrough" => Some(("del", false)),
        "sub" => Some(("sub", false)),
        "sup" => Some(("sup", false)),
        "code" => Some(("code", false)),
        "a" => Some(("a", false)),
        "table" => Some(("table", false)),
        "tr" => Some(("tr", false)),
        "th" => Some(("th", true)),
        "td" => Some(("td", true)),
        _ => None,
    };

    if let Some((html_tag, dec_para)) = expected {
        if let Some(pos) = open_html_tags.iter().rposition(|t| t == html_tag) {
            while open_html_tags.len() > pos {
                let popped = open_html_tags.pop().unwrap();
                append_html(active_body, section_stack, &format!("</{popped}>"));
                if matches!(popped.as_str(), "p" | "h3" | "blockquote" | "div" | "table" | "tr") {
                    append_html(active_body, section_stack, "\n");
                }
            }
        }
        if dec_para {
            *inline_para_depth = inline_para_depth.saturating_sub(1);
        }
    }
}

fn sanitize_fb2_href(href: &str) -> Option<String> {
    if href.is_empty() {
        return None;
    }
    let lower = href.to_ascii_lowercase();
    if lower.starts_with("javascript:")
        || lower.starts_with("vbscript:")
        || lower.starts_with("data:")
    {
        return None;
    }
    if href.starts_with('#') || lower.starts_with("http://") || lower.starts_with("https://") {
        Some(href.to_string())
    } else {
        None
    }
}

// ─── Document Assembly (Binaries, Notes, Chapters & TOC) ─────────────────────

fn sniff_fb2_binary_media(binary: &Fb2Binary) -> (&'static str, &'static str) {
    if let Some(detected) = detect_image_media_type(&binary.data) {
        return detected;
    }
    if let Some(ct) = binary.content_type.as_deref() {
        let lower = ct.split(';').next().unwrap_or(ct).trim().to_ascii_lowercase();
        match lower.as_str() {
            "image/png" => return ("image/png", "png"),
            "image/jpeg" | "image/jpg" => return ("image/jpeg", "jpg"),
            "image/gif" => return ("image/gif", "gif"),
            "image/webp" => return ("image/webp", "webp"),
            "image/svg+xml" => return ("image/svg+xml", "svg"),
            _ => {}
        }
    }
    ("image/jpeg", "jpg")
}

struct BinaryRegistry<'a> {
    binaries: &'a HashMap<String, Fb2Binary>,
    lowercase_index: HashMap<String, String>,
    assigned: HashMap<String, String>,
    assets: Vec<EmbeddedAsset>,
}

impl<'a> BinaryRegistry<'a> {
    fn new(binaries: &'a HashMap<String, Fb2Binary>) -> Self {
        let lowercase_index =
            binaries.keys().map(|k| (k.to_ascii_lowercase(), k.clone())).collect();
        Self { binaries, lowercase_index, assigned: HashMap::new(), assets: Vec::new() }
    }

    fn lookup(&self, id: &str) -> Option<(&str, &Fb2Binary)> {
        if let Some((k, v)) = self.binaries.get_key_value(id) {
            return Some((k.as_str(), v));
        }
        let lower = id.to_ascii_lowercase();
        let canonical_key = self.lowercase_index.get(&lower)?;
        self.binaries.get_key_value(canonical_key).map(|(k, v)| (k.as_str(), v))
    }

    fn resolve_cover(&self, cover_id: &str) -> Option<CoverAsset> {
        let (_, bin) = self.lookup(cover_id)?;
        let (media_type, ext) = sniff_fb2_binary_media(bin);
        Some(CoverAsset {
            href: format!("images/cover.{ext}"),
            media_type: media_type.to_string(),
            data: bin.data.clone(),
        })
    }

    fn register_inline(&mut self, raw_id: &str) -> Option<String> {
        let (canonical_key, bin) = self.lookup(raw_id)?;
        let key = canonical_key.to_string();
        if let Some(existing) = self.assigned.get(&key) {
            return Some(existing.clone());
        }
        let (media_type, ext) = sniff_fb2_binary_media(bin);
        let idx = self.assets.len() + 1;
        let id = format!("img-{idx:03}");
        let href = format!("images/{id}.{ext}");
        self.assets.push(EmbeddedAsset {
            id,
            href: href.clone(),
            media_type: media_type.to_string(),
            data: bin.data.clone(),
        });
        self.assigned.insert(key, href.clone());
        Some(href)
    }
}

fn rewrite_binary_placeholders(html: &str, registry: &mut BinaryRegistry<'_>) -> String {
    const PREFIX: &str = "fb2-binary://";
    let mut out = String::with_capacity(html.len());
    let mut cursor = 0usize;

    while let Some(rel) = html[cursor..].find(PREFIX) {
        let start = cursor + rel;
        out.push_str(&html[cursor..start]);
        let id_start = start + PREFIX.len();
        let id_end = html[id_start..].find('"').map(|p| id_start + p).unwrap_or(html.len());
        let raw_id = decode_html_xml_entities(&html[id_start..id_end]);
        if let Some(resolved_href) = registry.register_inline(&raw_id) {
            out.push_str(&escape_xml(&resolved_href));
        }
        cursor = id_end;
    }

    out.push_str(&html[cursor..]);
    out
}

fn rewrite_note_links(html: &str, note_ids: &HashSet<String>) -> String {
    if note_ids.is_empty() {
        return html.to_string();
    }
    let mut out = String::with_capacity(html.len());
    let mut cursor = 0usize;

    while let Some(rel) = html[cursor..].find("<a ") {
        let tag_start = cursor + rel;
        out.push_str(&html[cursor..tag_start]);
        let Some(rel_end) = html[tag_start..].find('>') else {
            out.push_str(&html[tag_start..]);
            return out;
        };
        let tag_end = tag_start + rel_end + 1;
        let raw_tag = &html[tag_start..tag_end];

        if let Some(href_pos) = raw_tag.find("href=\"#") {
            let id_start = href_pos + "href=\"#".len();
            if let Some(rel_quote) = raw_tag[id_start..].find('"') {
                let target_id = decode_html_xml_entities(&raw_tag[id_start..id_start + rel_quote]);
                if note_ids.contains(&target_id) {
                    let mut rewritten = String::new();
                    rewritten.push_str("<a ");
                    if !raw_tag.contains("epub:type=") {
                        rewritten.push_str("epub:type=\"noteref\" class=\"noteref\" ");
                    }
                    // Preserve any existing attributes before href, rewriting href to notes.xhtml#id.
                    let before_href = &raw_tag[3..href_pos];
                    let after_href = &raw_tag[id_start + rel_quote + 1..];
                    rewritten.push_str(before_href);
                    rewritten.push_str("href=\"notes.xhtml#");
                    rewritten.push_str(&escape_xml(&target_id));
                    rewritten.push('"');
                    rewritten.push_str(after_href);
                    out.push_str(&rewritten);
                    cursor = tag_end;
                    continue;
                }
            }
        }

        out.push_str(raw_tag);
        cursor = tag_end;
    }

    out.push_str(&html[cursor..]);
    out
}

fn collect_note_ids(section: &Fb2SectionNode, out: &mut HashSet<String>) {
    if let Some(id) = &section.id {
        out.insert(id.clone());
    }
    for anchor in &section.anchor_ids {
        out.insert(anchor.clone());
    }
    for child in &section.children {
        collect_note_ids(child, out);
    }
}

fn render_nested_section(
    section: &Fb2SectionNode,
    depth: u8,
    chapter_href: &str,
    toc: &mut Vec<TocEntry>,
    heading_counter: &mut usize,
    out: &mut String,
) {
    let heading_level = depth.clamp(1, 3);
    let heading_tag = match heading_level {
        1 => "h1",
        2 => "h2",
        _ => "h3",
    };

    if !section.title.is_empty() {
        *heading_counter += 1;
        let heading_id = section.id.clone().unwrap_or_else(|| format!("sec-{}", *heading_counter));
        out.push_str(&format!(
            "<{heading_tag} id=\"{}\">{}</{heading_tag}>\n",
            escape_xml(&heading_id),
            escape_xml(&section.title)
        ));
        let entry_href = if heading_level == 1 && out.len() <= section.title.len() + 64 {
            chapter_href.to_string()
        } else {
            format!("{chapter_href}#{heading_id}")
        };
        toc.push(TocEntry { level: heading_level, title: section.title.clone(), href: entry_href });
    } else if let Some(ref id) = section.id {
        out.push_str(&format!("<div id=\"{}\"></div>\n", escape_xml(id)));
    }

    out.push_str(&section.html);
    for child in &section.children {
        render_nested_section(
            child,
            depth.saturating_add(1),
            chapter_href,
            toc,
            heading_counter,
            out,
        );
    }
}

fn render_note_section(section: &Fb2SectionNode, out: &mut String) {
    let id_attr =
        section.id.as_deref().map(|id| format!(" id=\"{}\"", escape_xml(id))).unwrap_or_default();
    out.push_str(&format!("<aside epub:type=\"footnote\" class=\"footnote\"{id_attr}>\n"));
    if !section.title.is_empty() {
        out.push_str(&format!(
            "  <p class=\"footnote-title\"><strong>{}</strong></p>\n",
            escape_xml(&section.title)
        ));
    }
    out.push_str(&section.html);
    for child in &section.children {
        render_note_section(child, out);
    }
    out.push_str("</aside>\n");
}

fn assemble_fb2_document(parsed: ParsedFb2, fallback_title: &str) -> AppResult<ConvertedDocument> {
    let resolved_title = parsed
        .title
        .filter(|t| !t.trim().is_empty())
        .or_else(|| {
            parsed
                .bodies
                .iter()
                .find(|b| !b.is_notes_body() && !b.title.trim().is_empty())
                .map(|b| b.title.clone())
        })
        .unwrap_or_else(|| fallback_title.to_string());

    let mut author_names: Vec<String> = Vec::new();
    for a in &parsed.authors {
        if let Some(name) = a.format_display() {
            if !author_names.iter().any(|existing| existing.eq_ignore_ascii_case(&name)) {
                author_names.push(name);
            }
        }
    }
    let author = if author_names.is_empty() { None } else { Some(author_names.join(", ")) };

    let language = parsed
        .language
        .map(|l| l.trim().to_string())
        .filter(|l| !l.is_empty())
        .unwrap_or_else(|| "en".to_string());

    let description = {
        let cleaned = parsed
            .annotation
            .lines()
            .map(|l| l.split_whitespace().collect::<Vec<_>>().join(" "))
            .filter(|l| !l.is_empty())
            .collect::<Vec<_>>()
            .join("\n\n");
        (!cleaned.is_empty()).then_some(cleaned)
    };

    let mut registry = BinaryRegistry::new(&parsed.binaries);
    let cover = parsed.cover_ref.as_deref().and_then(|id| registry.resolve_cover(id));

    // Separate main bodies and notes bodies.
    let mut main_bodies: Vec<&Fb2BodyNode> = Vec::new();
    let mut notes_bodies: Vec<&Fb2BodyNode> = Vec::new();
    for body in &parsed.bodies {
        if body.is_notes_body() {
            notes_bodies.push(body);
        } else {
            main_bodies.push(body);
        }
    }

    let mut note_ids: HashSet<String> = HashSet::new();
    for nb in &notes_bodies {
        for sec in &nb.sections {
            collect_note_ids(sec, &mut note_ids);
        }
    }

    let mut chapters: Vec<Chapter> = Vec::new();
    let mut toc: Vec<TocEntry> = Vec::new();
    let mut heading_counter = 0usize;
    let mut chapter_num = 0usize;

    for body in main_bodies {
        // If a body has a single top-level wrapper section containing >= 2 child
        // sections, split its children into individual chapters for better TOC/navigation.
        let top_sections: Vec<&Fb2SectionNode> =
            if body.sections.len() == 1 && body.sections[0].children.len() >= 2 {
                let wrapper = &body.sections[0];
                if !wrapper.html.trim().is_empty() || !wrapper.title.is_empty() {
                    chapter_num += 1;
                    let id = format!("ch{chapter_num:03}");
                    let href = format!("{id}.xhtml");
                    let intro_title = if !wrapper.title.is_empty() {
                        wrapper.title.clone()
                    } else {
                        resolved_title.clone()
                    };
                    let mut raw_body = String::new();
                    raw_body.push_str(&format!("<h1>{}</h1>\n", escape_xml(&intro_title)));
                    raw_body.push_str(&wrapper.html);
                    let with_notes = rewrite_note_links(&raw_body, &note_ids);
                    let final_body = rewrite_binary_placeholders(&with_notes, &mut registry);
                    toc.push(TocEntry { level: 1, title: intro_title.clone(), href: href.clone() });
                    chapters.push(Chapter { id, href, title: intro_title, body_xhtml: final_body });
                }
                wrapper.children.iter().collect()
            } else {
                body.sections.iter().collect()
            };

        if !body.preamble_html.trim().is_empty() {
            chapter_num += 1;
            let id = format!("ch{chapter_num:03}");
            let href = format!("{id}.xhtml");
            let preamble_title =
                if !body.title.is_empty() { body.title.clone() } else { resolved_title.clone() };
            let with_notes = rewrite_note_links(&body.preamble_html, &note_ids);
            let final_body = rewrite_binary_placeholders(&with_notes, &mut registry);
            toc.push(TocEntry { level: 1, title: preamble_title.clone(), href: href.clone() });
            chapters.push(Chapter { id, href, title: preamble_title, body_xhtml: final_body });
        }

        for section in top_sections {
            chapter_num += 1;
            let id = format!("ch{chapter_num:03}");
            let href = format!("{id}.xhtml");
            let mut ch_toc = Vec::new();
            let mut raw_body = String::new();
            render_nested_section(
                section,
                1,
                &href,
                &mut ch_toc,
                &mut heading_counter,
                &mut raw_body,
            );

            let ch_title = if !section.title.is_empty() {
                section.title.clone()
            } else if chapters.is_empty() {
                resolved_title.clone()
            } else {
                format!("Chapter {chapter_num}")
            };

            if ch_toc.is_empty() {
                toc.push(TocEntry { level: 1, title: ch_title.clone(), href: href.clone() });
            } else {
                toc.extend(ch_toc);
            }

            let with_notes = rewrite_note_links(&raw_body, &note_ids);
            let final_body = rewrite_binary_placeholders(&with_notes, &mut registry);
            chapters.push(Chapter {
                id,
                href,
                title: ch_title,
                body_xhtml: if final_body.trim().is_empty() {
                    "<p></p>\n".to_string()
                } else {
                    final_body
                },
            });
        }
    }

    if chapters.is_empty() {
        chapters.push(Chapter {
            id: "ch001".to_string(),
            href: "ch001.xhtml".to_string(),
            title: resolved_title.clone(),
            body_xhtml: format!("<h1>{}</h1>\n<p></p>\n", escape_xml(&resolved_title)),
        });
        toc.push(TocEntry {
            level: 1,
            title: resolved_title.clone(),
            href: "ch001.xhtml".to_string(),
        });
    }

    // Emit dedicated notes.xhtml when `<body name="notes">` is present.
    if !notes_bodies.is_empty() {
        let notes_title = notes_bodies
            .iter()
            .find(|nb| !nb.title.trim().is_empty())
            .map(|nb| nb.title.clone())
            .unwrap_or_else(|| "Notes".to_string());
        let mut raw_notes = format!("<h1>{}</h1>\n", escape_xml(&notes_title));
        for nb in &notes_bodies {
            if !nb.preamble_html.trim().is_empty() {
                raw_notes.push_str(&nb.preamble_html);
            }
            for sec in &nb.sections {
                render_note_section(sec, &mut raw_notes);
            }
        }
        let final_notes = rewrite_binary_placeholders(&raw_notes, &mut registry);
        chapters.push(Chapter {
            id: "notes".to_string(),
            href: "notes.xhtml".to_string(),
            title: notes_title.clone(),
            body_xhtml: final_notes,
        });
        toc.push(TocEntry { level: 1, title: notes_title, href: "notes.xhtml".to_string() });
    }

    let isbn13 = parsed.isbn13.or_else(|| {
        let mut scan = String::new();
        for ch in chapters.iter().take(2) {
            scan.push_str(&ch.body_xhtml);
            if scan.len() >= 15_000 {
                break;
            }
        }
        extract_isbn_from_text(&scan)
    });

    let metadata = PackagedMetadata {
        title: resolved_title,
        author,
        language,
        description,
        isbn13,
        source_url: None,
        series: parsed.series,
        series_index: parsed.series_index,
    };

    Ok(ConvertedDocument { metadata, chapters, toc, assets: registry.assets, cover })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::models::ImportableFormat;
    use crate::services::epub_packager::{package_bytes_to_epub_bytes, package_file_to_epub};
    use epub::doc::EpubDoc;
    use std::io::Write;
    use zip::write::SimpleFileOptions;
    use zip::{CompressionMethod, ZipWriter};

    // Valid 1x1 PNG base64.
    const TINY_PNG_B64: &str =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

    fn sample_fb2_xml() -> String {
        format!(
            r##"<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
  <description>
    <title-info>
      <author>
        <first-name>Leo</first-name>
        <last-name>Tolstoy</last-name>
      </author>
      <book-title>War and Peace</book-title>
      <annotation><p>An epic novel of Russian society.</p></annotation>
      <lang>en</lang>
      <coverpage><image l:href="#cover.png"/></coverpage>
    </title-info>
    <publish-info>
      <isbn>978-0-14-044793-4</isbn>
    </publish-info>
  </description>
  <body>
    <section>
      <title><p>Chapter 1</p></title>
      <epigraph><p>All happy families.</p><text-author>Proverb</text-author></epigraph>
      <p>Well, Prince, so <emphasis>Genoa</emphasis> &amp; <strong>Lucca</strong> are now family estates.<a l:href="#n1" type="note">[1]</a></p>
      <image l:href="#fig1.png" alt="Map"/>
      <poem><stanza><v>Line one</v><v>Line two</v></stanza></poem>
    </section>
    <section>
      <title><p>Chapter 2</p></title>
      <p>Anna Pavlovna smiled.</p>
    </section>
  </body>
  <body name="notes">
    <title><p>Footnotes</p></title>
    <section id="n1">
      <title><p>1</p></title>
      <p>Historical note about 1805.</p>
    </section>
  </body>
  <binary id="cover.png" content-type="image/png">{TINY_PNG_B64}</binary>
  <binary id="fig1.png" content-type="image/png">{TINY_PNG_B64}</binary>
</FictionBook>"##
        )
    }

    #[test]
    fn converts_utf8_fb2_with_cover_images_toc_and_footnotes_into_valid_epub3() {
        let xml = sample_fb2_xml();
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("war_and_peace.fb2");
        let dest = dir.path().join("war_and_peace.epub");
        std::fs::write(&src, xml.as_bytes()).unwrap();

        let res = package_file_to_epub(&src, &dest, ImportableFormat::Fb2, "fallback").unwrap();
        assert_eq!(res.metadata.title, "War and Peace");
        assert_eq!(res.metadata.author.as_deref(), Some("Leo Tolstoy"));
        assert_eq!(res.metadata.language, "en");
        assert_eq!(res.metadata.isbn13.as_deref(), Some("9780140447934"));
        assert!(res.metadata.description.as_deref().unwrap().contains("epic novel"));

        let mut doc = EpubDoc::new(&dest).expect("epub crate must parse generated EPUB");
        assert_eq!(doc.mdata("title").unwrap().value, "War and Peace");
        assert_eq!(doc.spine.len(), 3, "2 chapters + notes.xhtml");
        assert_eq!(doc.toc.len(), 3);
        assert_eq!(doc.toc[0].label, "Chapter 1");
        assert_eq!(doc.toc[1].label, "Chapter 2");
        assert_eq!(doc.toc[2].label, "Footnotes");

        let (ch1, _) = doc.get_current_str().unwrap();
        assert!(ch1.contains("<em>Genoa</em> &amp; <strong>Lucca</strong>"));
        assert!(ch1.contains("epub:type=\"noteref\""));
        assert!(ch1.contains("href=\"notes.xhtml#n1\""));
        assert!(ch1.contains("images/img-001.png"));
        assert!(ch1.contains("class=\"epigraph\""));
        assert!(ch1.contains("class=\"poem\""));

        doc.go_next();
        doc.go_next();
        let (notes, _) = doc.get_current_str().unwrap();
        assert!(notes.contains("epub:type=\"footnote\""));
        assert!(notes.contains("id=\"n1\""));
        assert!(notes.contains("Historical note about 1805."));

        // Cover image must be embedded and readable.
        let (cover_bytes, cover_mime) = doc.get_cover().expect("cover present");
        assert_eq!(cover_mime, "image/png");
        assert!(!cover_bytes.is_empty());
    }

    #[test]
    fn decodes_windows_1251_iso_8859_1_and_utf16_fb2_charsets() {
        // 1. Windows-1251 Cyrillic
        let ru_xml = r#"<?xml version="1.0" encoding="windows-1251"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description><title-info><book-title>Война и мир</book-title><lang>ru</lang></title-info></description>
  <body><section><title><p>Глава 1</p></title><p>Привет, мир!</p></section></body>
</FictionBook>"#;
        let (win1251_bytes, _, _) = encoding_rs::WINDOWS_1251.encode(ru_xml);
        let doc_ru = convert_fb2_bytes(&win1251_bytes, "fallback").unwrap();
        assert_eq!(doc_ru.metadata.title, "Война и мир");
        assert_eq!(doc_ru.metadata.language, "ru");
        assert!(doc_ru.chapters[0].body_xhtml.contains("Привет, мир!"));

        // 2. ISO-8859-1 Latin-1
        let es_xml = r#"<?xml version="1.0" encoding="iso-8859-1"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description><title-info><book-title>El niño</book-title><lang>es</lang></title-info></description>
  <body><section><title><p>Capítulo 1</p></title><p>Café y mañana.</p></section></body>
</FictionBook>"#;
        let (latin1_bytes, _, _) = encoding_rs::WINDOWS_1252.encode(es_xml);
        let doc_es = convert_fb2_bytes(&latin1_bytes, "fallback").unwrap();
        assert_eq!(doc_es.metadata.title, "El niño");
        assert!(doc_es.chapters[0].body_xhtml.contains("Café y mañana."));

        // 3. UTF-16LE with BOM
        let utf16_xml = r#"<?xml version="1.0" encoding="utf-16"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description><title-info><book-title>UTF16 Title</book-title></title-info></description>
  <body><section><title><p>One</p></title><p>Hello UTF-16 — 世界</p></section></body>
</FictionBook>"#;
        let mut utf16_bytes = vec![0xFF, 0xFE];
        for unit in utf16_xml.encode_utf16() {
            utf16_bytes.extend_from_slice(&unit.to_le_bytes());
        }
        let doc_u16 = convert_fb2_bytes(&utf16_bytes, "fallback").unwrap();
        assert_eq!(doc_u16.metadata.title, "UTF16 Title");
        assert!(doc_u16.chapters[0].body_xhtml.contains("Hello UTF-16 — 世界"));
    }

    #[test]
    fn converts_fb2_zip_archive_and_skips_macos_metadata_entries() {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut zip = ZipWriter::new(&mut cursor);
            let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
            zip.start_file("__MACOSX/._book.fb2", opts).unwrap();
            zip.write_all(b"appledouble junk").unwrap();
            zip.start_file("book.fb2", opts).unwrap();
            zip.write_all(sample_fb2_xml().as_bytes()).unwrap();
            zip.finish().unwrap();
        }
        let epub_bytes = package_bytes_to_epub_bytes(
            cursor.get_ref(),
            ImportableFormat::Fb2Zip,
            "fallback",
            None,
        )
        .expect("package fb2.zip");
        let doc = EpubDoc::from_reader(Cursor::new(epub_bytes)).expect("valid epub");
        assert_eq!(doc.mdata("title").unwrap().value, "War and Peace");
    }

    #[test]
    fn extracts_sequence_series_and_emits_epub3_collection_metadata() {
        let xml = r#"<?xml version="1.0" encoding="utf-8"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0">
  <description>
    <title-info>
      <author>
        <first-name>J. R. R.</first-name>
        <last-name>Tolkien</last-name>
      </author>
      <book-title>The Fellowship of the Ring</book-title>
      <lang>en</lang>
      <sequence name="The Lord of the Rings" number="01"/>
    </title-info>
  </description>
  <body>
    <section>
      <title><p>A Long-expected Party</p></title>
      <p>When Mr. Bilbo Baggins of Bag End announced that he would shortly be celebrating his eleventy-first birthday.</p>
    </section>
  </body>
</FictionBook>"#;

        let converted = convert_fb2_bytes(xml.as_bytes(), "fallback").unwrap();
        assert_eq!(converted.metadata.series.as_deref(), Some("The Lord of the Rings"));
        assert_eq!(converted.metadata.series_index.as_deref(), Some("1"));

        let epub_bytes =
            package_bytes_to_epub_bytes(xml.as_bytes(), ImportableFormat::Fb2, "fallback", None)
                .expect("package fb2 with sequence");

        // Verify OPF contains EPUB 3 belongs-to-collection + group-position.
        let mut zip = ZipArchive::new(Cursor::new(&epub_bytes)).expect("valid epub zip");
        let mut opf = String::new();
        zip.by_name("OEBPS/content.opf").unwrap().read_to_string(&mut opf).unwrap();
        assert!(opf.contains(
            r##"<meta property="belongs-to-collection" id="collection-1">The Lord of the Rings</meta>"##
        ));
        assert!(opf.contains(
            r##"<meta refines="#collection-1" property="collection-type">series</meta>"##
        ));
        assert!(
            opf.contains(r##"<meta refines="#collection-1" property="group-position">1</meta>"##)
        );

        // Verify local metadata extractor reads series + appends series tag.
        let extracted =
            crate::services::book_metadata::extract_epub_metadata_from_bytes(&epub_bytes)
                .expect("extract epub metadata");
        assert_eq!(extracted.series.as_deref(), Some("The Lord of the Rings"));
        assert_eq!(extracted.series_index.as_deref(), Some("1"));
        assert!(extracted.tags.iter().any(|t| t == "The Lord of the Rings #1"));
    }

    #[test]
    fn rejects_empty_zip_without_fb2_entry() {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut zip = ZipWriter::new(&mut cursor);
            let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
            zip.start_file("readme.txt", opts).unwrap();
            zip.write_all(b"not an fb2").unwrap();
            zip.finish().unwrap();
        }
        let err = extract_fb2_from_zip(cursor.get_ref()).expect_err("must reject zip without fb2");
        assert!(matches!(err, AppError::ImportError(_)));
    }
}
