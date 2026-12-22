//! Packages simple text and markup formats (`.txt`, `.md`, `.markdown`,
//! `.html`, `.htm`) into canonical EPUB 3 archives at import time so every
//! book stored in NEXO shares the full EPUB reader, sync, highlight, TOC,
//! search, dictionary, and TTS pipeline.

use std::fs::File;
use std::io::Write;
use std::path::Path;
use std::sync::OnceLock;

use chrono::Utc;
use pulldown_cmark::{html as cmark_html, Options as CmarkOptions, Parser as CmarkParser};
use regex::Regex;
use uuid::Uuid;
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipWriter};

use crate::error::{AppError, AppResult};
use crate::models::ImportableFormat;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PackagedMetadata {
    pub title: String,
    pub author: Option<String>,
    pub language: String,
    pub description: Option<String>,
}

#[derive(Debug, Clone)]
pub struct PackagedEpubResult {
    pub metadata: PackagedMetadata,
}

#[derive(Debug, Clone)]
struct Chapter {
    id: String,
    href: String,
    title: String,
    body_xhtml: String,
}

#[derive(Debug, Clone)]
struct TocEntry {
    level: u8,
    title: String,
    href: String,
}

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
img {
  max-width: 100%;
  height: auto;
}
"#;

/// Package a `.txt`, `.md`/`.markdown`, or `.html`/`.htm` file into a valid
/// EPUB 3 archive at `dest_path`.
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

    let text = decode_text_bytes(&bytes);
    let safe_fallback = if fallback_title.trim().is_empty() {
        "Untitled".to_string()
    } else {
        fallback_title.trim().to_string()
    };

    let (metadata, chapters, toc) = match format {
        ImportableFormat::Txt => convert_txt(&text, &safe_fallback),
        ImportableFormat::Markdown => convert_markdown(&text, &safe_fallback),
        ImportableFormat::Html => convert_html(&text, &safe_fallback),
        ImportableFormat::Epub | ImportableFormat::Pdf => unreachable!(),
    };

    write_epub3_archive(dest_path, &metadata, &chapters, &toc)?;

    Ok(PackagedEpubResult { metadata })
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

fn escape_xml(input: &str) -> String {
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

// ─── Plain text (.txt) — Calibre/KOReader multi-tier chapter detection ───────

#[derive(Debug, Clone)]
struct DetectedTxtHeading {
    line_index: usize,
    body_start_index: usize,
    title: String,
}

fn txt_explicit_heading_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)^(Cap[ií]tulo|Cap\.?|Chapter|Ch\.?|Parte|Part|Libro|Book|Tomo|Volumen|Vol\.?|Acto|Act|Secci[oó]n|Section)\s+(\d+|[IVXLCDM]+|Uno|Dos|Tres|Cuatro|Cinco|Seis|Siete|Ocho|Nueve|Diez|One|Two|Three|Four|Five|Six|Seven|Eight|Nine|Ten)(?:\s*[:.\-\u{2014}\u{2013}]\s*.*)?$",
        )
        .expect("valid explicit txt heading regex")
    })
}

fn txt_cjk_heading_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^第[0-9零一二三四五六七八九十百千]+[章回节卷部篇册].*$")
            .expect("valid cjk txt heading regex")
    })
}

fn txt_special_section_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i)^(Pr[oó]logo|Prologue|Prefacio|Preface|Introducci[oó]n|Introduction|Ep[ií]logo|Epilogue|Postfacio|Afterword|Ap[eé]ndice|Appendix|Nota del autor|Author'?s Note)(?:\s*[:.\-\u{2014}\u{2013}]\s*.*)?$",
        )
        .expect("valid special section regex")
    })
}

fn txt_bare_numeral_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"^(?:[IVXLCDM]{1,7}|\d{1,4})\.?$").expect("valid bare numeral regex")
    })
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
    // Tier 1 + Tier 2: Explicit numbered/roman/word headings, CJK chapters, and special sections.
    let explicit_re = txt_explicit_heading_regex();
    let cjk_re = txt_cjk_heading_regex();
    let special_re = txt_special_section_regex();

    let mut tier12: Vec<DetectedTxtHeading> = Vec::new();
    for idx in 0..lines.len() {
        let Some(trimmed) = candidate_heading_text(lines, idx, true) else {
            continue;
        };
        if explicit_re.is_match(trimmed) || cjk_re.is_match(trimmed) || special_re.is_match(trimmed)
        {
            tier12.push(DetectedTxtHeading {
                line_index: idx,
                body_start_index: idx + 1,
                title: trimmed.to_string(),
            });
        }
    }
    if tier12.len() >= 2 {
        return tier12;
    }

    // Tier 3: Setext underlined headings (`===+` or `---+`).
    let mut tier3: Vec<DetectedTxtHeading> = Vec::new();
    for idx in 0..lines.len().saturating_sub(1) {
        let Some(trimmed) = candidate_heading_text(lines, idx, false) else {
            continue;
        };
        if !is_setext_underline(lines[idx + 1]) {
            continue;
        }
        let after_underline_blank = idx + 2 >= lines.len() || lines[idx + 2].trim().is_empty();
        if after_underline_blank {
            tier3.push(DetectedTxtHeading {
                line_index: idx,
                body_start_index: idx + 2,
                title: trimmed.to_string(),
            });
        }
    }
    if tier3.len() >= 2 {
        return tier3;
    }

    // Tier 4: Consistent bare Roman or Arabic numerals surrounded by blank lines,
    // only when average body between consecutive headings is >= 100 chars.
    let bare_re = txt_bare_numeral_regex();
    let mut tier4: Vec<DetectedTxtHeading> = Vec::new();
    for idx in 0..lines.len() {
        let Some(trimmed) = candidate_heading_text(lines, idx, true) else {
            continue;
        };
        if bare_re.is_match(trimmed) {
            tier4.push(DetectedTxtHeading {
                line_index: idx,
                body_start_index: idx + 1,
                title: trimmed.to_string(),
            });
        }
    }
    if tier4.len() >= 2 {
        let mut total_body_chars = 0usize;
        let intervals = tier4.len() - 1;
        for pair in tier4.windows(2) {
            let start = pair[0].body_start_index;
            let end = pair[1].line_index;
            if start < end {
                let body_chars: usize =
                    lines[start..end].iter().map(|line| line.trim().chars().count()).sum();
                total_body_chars += body_chars;
            }
        }
        if total_body_chars / intervals >= 100 {
            return tier4;
        }
    }

    Vec::new()
}

fn convert_txt(
    text: &str,
    fallback_title: &str,
) -> (PackagedMetadata, Vec<Chapter>, Vec<TocEntry>) {
    let lines: Vec<&str> = text.lines().collect();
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
            let body = format!(
                "<h1>{}</h1>\n{}",
                escape_xml(fallback_title),
                render_txt_paragraphs(&preamble)
            );
            chapters.push(Chapter {
                id,
                href: href.clone(),
                title: fallback_title.to_string(),
                body_xhtml: body,
            });
            toc.push(TocEntry { level: 1, title: fallback_title.to_string(), href });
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
                render_txt_paragraphs(&body_text)
            );
            chapters.push(Chapter {
                id,
                href: href.clone(),
                title: heading.title.clone(),
                body_xhtml,
            });
            toc.push(TocEntry { level: 1, title: heading.title.clone(), href });
        }
    } else if text.chars().count() > TXT_LARGE_DOC_THRESHOLD_CHARS {
        // Large chapterless .txt fallback: split cleanly on paragraph boundaries
        // into ~45,000-char chunks so pagination stays responsive.
        let chunks = split_txt_into_paragraph_chunks(text, TXT_CHUNK_TARGET_CHARS);
        for (idx, chunk) in chunks.into_iter().enumerate() {
            let num = idx + 1;
            let id = format!("ch{:03}", num);
            let href = format!("{}.xhtml", id);
            let chunk_title = format!("{} ({})", fallback_title, num);
            let body_xhtml =
                format!("<h1>{}</h1>\n{}", escape_xml(&chunk_title), render_txt_paragraphs(&chunk));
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
        let paragraphs = render_txt_paragraphs(text);
        let body_xhtml = format!("<h1>{}</h1>\n{}", escape_xml(fallback_title), paragraphs);
        chapters.push(Chapter {
            id,
            href: href.clone(),
            title: fallback_title.to_string(),
            body_xhtml,
        });
        toc.push(TocEntry { level: 1, title: fallback_title.to_string(), href });
    }

    let metadata = PackagedMetadata {
        title: fallback_title.to_string(),
        author: None,
        language: "en".to_string(),
        description: None,
    };

    (metadata, chapters, toc)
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

fn render_txt_paragraphs(text: &str) -> String {
    let mut out = String::new();
    let mut current: Vec<&str> = Vec::new();

    let flush = |buf: &mut Vec<&str>, target: &mut String| {
        if buf.is_empty() {
            return;
        }
        target.push_str("<p>");
        for (i, line) in buf.iter().enumerate() {
            if i > 0 {
                target.push_str("<br/>");
            }
            target.push_str(&escape_xml(line.trim_end()));
        }
        target.push_str("</p>\n");
        buf.clear();
    };

    for line in text.lines() {
        if line.trim().is_empty() {
            flush(&mut current, &mut out);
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

fn convert_markdown(
    text: &str,
    fallback_title: &str,
) -> (PackagedMetadata, Vec<Chapter>, Vec<TocEntry>) {
    let (fm, body) = parse_yaml_frontmatter(text);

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
    let mut toc: Vec<TocEntry> = Vec::new();
    let html_body = normalize_to_strict_xhtml(&cleaned_html, &mut toc);

    let first_h1 = toc.iter().find(|entry| entry.level == 1).map(|entry| entry.title.clone());
    let title = fm
        .title
        .filter(|s| !s.is_empty())
        .or(first_h1)
        .unwrap_or_else(|| fallback_title.to_string());
    let language = fm.language.filter(|s| !s.is_empty()).unwrap_or_else(|| "en".to_string());

    if toc.is_empty() {
        toc.push(TocEntry { level: 1, title: title.clone(), href: "ch001.xhtml".to_string() });
    }

    let chapter = Chapter {
        id: "ch001".to_string(),
        href: "ch001.xhtml".to_string(),
        title: title.clone(),
        body_xhtml: if html_body.trim().is_empty() { "<p></p>\n".to_string() } else { html_body },
    };

    let metadata = PackagedMetadata {
        title,
        author: fm.author.filter(|s| !s.is_empty()),
        language,
        description: fm.description.filter(|s| !s.is_empty()),
    };

    (metadata, vec![chapter], toc)
}

// ─── HTML (.html / .htm) via ammonia (html5ever) + strict XHTML serializer ───

fn clean_html_with_ammonia(raw_html: &str) -> String {
    ammonia::Builder::default().add_generic_attributes(["id"]).clean(raw_html).to_string()
}

fn strip_tags_to_plain_text(html: &str) -> String {
    static TAG_RE: OnceLock<Regex> = OnceLock::new();
    let re = TAG_RE.get_or_init(|| Regex::new(r"<[^>]*>").expect("valid tag regex"));
    let stripped = re.replace_all(html, "");
    decode_entities_to_plain_text(&stripped).split_whitespace().collect::<Vec<_>>().join(" ")
}

fn convert_html(
    text: &str,
    fallback_title: &str,
) -> (PackagedMetadata, Vec<Chapter>, Vec<TocEntry>) {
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
        .filter(|s| !s.is_empty());

    let mut author: Option<String> = None;
    let mut description: Option<String> = None;
    for m in meta_re.find_iter(text) {
        let tag = m.as_str();
        let attrs = parse_html_attributes(tag);
        let name = attrs
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case("name"))
            .map(|(_, v)| v.to_ascii_lowercase());
        let content = attrs
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case("content"))
            .map(|(_, v)| decode_entities_to_plain_text(v).trim().to_string())
            .filter(|s| !s.is_empty());
        if let (Some(name), Some(content)) = (name, content) {
            if name == "author" && author.is_none() {
                author = Some(content);
            } else if name == "description" && description.is_none() {
                description = Some(content);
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

    // Parse & sanitize messy real-world HTML5 via ammonia (backed by html5ever),
    // which handles unclosed <p>/<li>, misnested tags, script/style/iframe/form
    // stripping, event handlers, and HTML5 entity decoding.
    let cleaned_html = clean_html_with_ammonia(&raw_body);

    let mut toc: Vec<TocEntry> = Vec::new();
    let body_xhtml = normalize_to_strict_xhtml(&cleaned_html, &mut toc);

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

    let metadata = PackagedMetadata { title: resolved_title, author, language, description };

    (metadata, vec![chapter], toc)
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

/// Converts sanitized HTML5 into strictly well-formed XHTML:
/// - Self-closes void tags (`<br/>`, `<hr/>`, `<img .../>`).
/// - Normalizes named HTML entities to UTF-8 / numeric references and escapes stray `&`.
/// - Injects deterministic `id="h-N"` on `h1`–`h3` headings (when missing) and records TOC entries.
/// - Guarantees balanced tags.
fn normalize_to_strict_xhtml(input: &str, toc: &mut Vec<TocEntry>) -> String {
    let mut out = String::with_capacity(input.len());
    let mut open_stack: Vec<String> = Vec::new();
    let mut heading_counter = 0usize;
    let mut active_heading: Option<(u8, String, String)> = None; // (level, id, collected plain text)

    let bytes = input.as_bytes();
    let len = bytes.len();
    let mut i = 0usize;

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
                                    let clean =
                                        htext.split_whitespace().collect::<Vec<_>>().join(" ");
                                    if !clean.is_empty() {
                                        toc.push(TocEntry {
                                            level: hlevel,
                                            title: clean,
                                            href: format!("ch001.xhtml#{}", hid),
                                        });
                                    }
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
                    if (kl == "href" || kl == "src") && is_unsafe_url(v) {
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
                            heading_counter += 1;
                            let generated = format!("h-{}", heading_counter);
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

        // Plain text until next '<'
        let next_lt = input[i + 1..].find('<').map(|p| i + 1 + p).unwrap_or(len);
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
                let clean = htext.split_whitespace().collect::<Vec<_>>().join(" ");
                if !clean.is_empty() {
                    toc.push(TocEntry {
                        level: hlevel,
                        title: clean,
                        href: format!("ch001.xhtml#{}", hid),
                    });
                }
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

fn write_epub3_archive(
    dest_path: &Path,
    metadata: &PackagedMetadata,
    chapters: &[Chapter],
    toc: &[TocEntry],
) -> AppResult<()> {
    let file = File::create(dest_path).map_err(|err| {
        AppError::InvalidInput(format!(
            "Failed to create packaged EPUB {}: {}",
            dest_path.display(),
            err
        ))
    })?;
    let mut zip = ZipWriter::new(file);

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
    let book_uuid = format!("urn:uuid:{}", Uuid::new_v4());
    let modified = Utc::now().format("%Y-%m-%dT%H:%M:%SZ").to_string();
    let opf = build_content_opf(&book_uuid, &modified, metadata, chapters);
    zip.start_file("OEBPS/content.opf", deflated).map_err(map_zip_err)?;
    zip.write_all(opf.as_bytes()).map_err(map_io_err)?;

    // 4. OEBPS/nav.xhtml & OEBPS/toc.ncx
    let nav_xhtml = build_nav_xhtml(metadata, toc);
    zip.start_file("OEBPS/nav.xhtml", deflated).map_err(map_zip_err)?;
    zip.write_all(nav_xhtml.as_bytes()).map_err(map_io_err)?;

    let toc_ncx = build_toc_ncx(&book_uuid, metadata, toc);
    zip.start_file("OEBPS/toc.ncx", deflated).map_err(map_zip_err)?;
    zip.write_all(toc_ncx.as_bytes()).map_err(map_io_err)?;

    // 5. OEBPS/style.css
    zip.start_file("OEBPS/style.css", deflated).map_err(map_zip_err)?;
    zip.write_all(DEFAULT_STYLE_CSS.as_bytes()).map_err(map_io_err)?;

    // 6. Chapter XHTML files
    for chapter in chapters {
        let xhtml = build_chapter_xhtml(&metadata.language, &chapter.title, &chapter.body_xhtml);
        zip.start_file(format!("OEBPS/{}", chapter.href), deflated).map_err(map_zip_err)?;
        zip.write_all(xhtml.as_bytes()).map_err(map_io_err)?;
    }

    zip.finish().map_err(map_zip_err)?;
    Ok(())
}

fn build_content_opf(
    book_uuid: &str,
    modified: &str,
    metadata: &PackagedMetadata,
    chapters: &[Chapter],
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
    xml.push_str(&format!("    <meta property=\"dcterms:modified\">{}</meta>\n", modified));
    xml.push_str("  </metadata>\n");

    xml.push_str("  <manifest>\n");
    xml.push_str(
        "    <item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>\n",
    );
    xml.push_str(
        "    <item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n",
    );
    xml.push_str("    <item id=\"css\" href=\"style.css\" media-type=\"text/css\"/>\n");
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
<html xmlns=\"http://www.w3.org/1999/xhtml\" xml:lang=\"{lang}\" lang=\"{lang}\">\n\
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

        let content = "\u{FEFF}Capítulo 1: El Comienzo\r\n\r\nPrimera línea.\r\nSegunda línea.\r\n\r\nCapítulo 2: El Final\r\n\r\nTexto final con <etiquetas> & símbolos.\r\n";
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
    fn txt_rejects_prose_false_positives() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("essay.txt");
        let dest = dir.path().join("essay.epub");

        let content = "\
Parte del problema era que nadie escuchaba.

Chapter two was the hardest part of the whole journey.

Part of me wanted to stay,

Prólogo de una historia que nunca empezó,
";
        std::fs::write(&src, content).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Txt, "Essay").unwrap();
        let doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.spine.len(), 1, "prose false positives must not split chapters");
        assert_eq!(doc.toc.len(), 1);
        assert_eq!(doc.toc[0].label, "Essay");
    }

    #[test]
    fn txt_detects_cjk_and_special_sections() {
        let dir = tempfile::tempdir().unwrap();
        let src = dir.path().join("cjk.txt");
        let dest = dir.path().join("cjk.epub");

        let content = "\
Prologue

Opening thoughts before the main story begins.

第一章 初遇

故事从这里开始。

第二章 重逢

多年以后再次相遇。
";
        std::fs::write(&src, content).unwrap();

        package_file_to_epub(&src, &dest, ImportableFormat::Txt, "Story").unwrap();
        let doc = EpubDoc::new(&dest).expect("valid epub");
        assert_eq!(doc.spine.len(), 3);
        assert_eq!(doc.toc[0].label, "Prologue");
        assert_eq!(doc.toc[1].label, "第一章 初遇");
        assert_eq!(doc.toc[2].label, "第二章 重逢");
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
}
