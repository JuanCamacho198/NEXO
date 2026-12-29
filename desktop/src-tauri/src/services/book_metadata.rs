use std::collections::HashMap;
use std::io::{Cursor, Read, Seek};
use std::path::Path;
use std::sync::OnceLock;

use epub::doc::EpubDoc;
use regex::Regex;
use zip::ZipArchive;

use crate::models::BookFormat;
use crate::services::isbn::{extract_isbn_from_text, normalize_isbn_candidate};

const MAX_TAGS: usize = 12;
const MAX_TAG_CHARS: usize = 50;
const ISBN_SCAN_MAX_SPINE_DOCS: usize = 3;
const ISBN_SCAN_MAX_PDF_PAGES: usize = 5;
const ISBN_SCAN_MAX_CHARS: usize = 15_000;

#[derive(Debug, Clone, Default, PartialEq)]
pub struct DescriptiveMetadata {
    pub description: Option<String>,
    pub publisher: Option<String>,
    pub tags: Vec<String>,
    pub chapter_count: i64,
    pub series: Option<String>,
    pub series_index: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct FilenameMetadata {
    pub title: String,
    pub author: Option<String>,
    pub year: Option<String>,
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct LocalBookMetadata {
    pub title: Option<String>,
    pub author: Option<String>,
    pub genre: Option<String>,
    pub language: Option<String>,
    pub publication_date: Option<String>,
    pub isbn13: Option<String>,
    pub description: Option<String>,
    pub publisher: Option<String>,
    pub tags: Vec<String>,
    pub series: Option<String>,
    pub series_index: Option<String>,
    pub chapter_count: i64,
}

impl LocalBookMetadata {
    pub fn to_descriptive(&self) -> DescriptiveMetadata {
        DescriptiveMetadata {
            description: self.description.clone(),
            publisher: self.publisher.clone(),
            tags: self.tags.clone(),
            chapter_count: self.chapter_count,
            series: self.series.clone(),
            series_index: self.series_index.clone(),
        }
    }
}

pub fn clean_text(value: &str) -> Option<String> {
    let trimmed = value.trim();
    (!trimmed.is_empty()).then(|| trimmed.to_string())
}

pub fn normalize_tags<'a>(raw: impl IntoIterator<Item = &'a str>) -> Vec<String> {
    let mut tags: Vec<String> = Vec::new();
    for item in raw {
        for part in item.split([',', ';']) {
            let tag = part.trim();
            if tag.is_empty() || tag.chars().count() > MAX_TAG_CHARS {
                continue;
            }
            if tags.iter().any(|existing| existing.eq_ignore_ascii_case(tag)) {
                continue;
            }
            tags.push(tag.to_string());
            if tags.len() == MAX_TAGS {
                return tags;
            }
        }
    }
    tags
}

// ─── HTML / XML Entity Decoding & Description Cleaning ───────────────────────

pub fn decode_html_xml_entities(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = String::with_capacity(input.len());
    let mut i = 0usize;

    while i < bytes.len() {
        if bytes[i] == b'&' {
            if let Some(rel_semi) = input[i..].find(';') {
                let candidate = &input[i + 1..i + rel_semi];
                if !candidate.is_empty() && candidate.len() <= 32 {
                    if let Some(resolved) = resolve_entity(candidate) {
                        out.push_str(&resolved);
                        i += rel_semi + 1;
                        continue;
                    }
                }
            }
            out.push('&');
            i += 1;
        } else {
            let ch = input[i..].chars().next().unwrap();
            out.push(ch);
            i += ch.len_utf8();
        }
    }

    out
}

fn resolve_entity(name: &str) -> Option<String> {
    if let Some(rest) = name.strip_prefix('#') {
        let code = if let Some(hex) = rest.strip_prefix('x').or_else(|| rest.strip_prefix('X')) {
            u32::from_str_radix(hex, 16).ok()
        } else {
            rest.parse::<u32>().ok()
        };
        return code.and_then(char::from_u32).map(|c| c.to_string());
    }

    let mapped: Option<&str> = match name {
        "amp" => Some("&"),
        "lt" => Some("<"),
        "gt" => Some(">"),
        "quot" => Some("\""),
        "apos" => Some("'"),
        "nbsp" => Some(" "),
        "mdash" => Some("\u{2014}"),
        "ndash" => Some("\u{2013}"),
        "hellip" => Some("\u{2026}"),
        "ldquo" => Some("\u{201C}"),
        "rdquo" => Some("\u{201D}"),
        "lsquo" => Some("\u{2018}"),
        "rsquo" => Some("\u{2019}"),
        "laquo" => Some("\u{00AB}"),
        "raquo" => Some("\u{00BB}"),
        "copy" => Some("\u{00A9}"),
        "reg" => Some("\u{00AE}"),
        "trade" => Some("\u{2122}"),
        "bull" => Some("\u{2022}"),
        "middot" => Some("\u{00B7}"),
        "iquest" => Some("\u{00BF}"),
        "iexcl" => Some("\u{00A1}"),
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
        "egrave" => Some("è"),
        "igrave" => Some("ì"),
        "ograve" => Some("ò"),
        "ugrave" => Some("ù"),
        "ccedil" => Some("ç"),
        "Ccedil" => Some("Ç"),
        "auml" => Some("ä"),
        "ouml" => Some("ö"),
        "szlig" => Some("ß"),
        _ => None,
    };

    mapped.map(str::to_string)
}

/// Strips HTML/XML markup from a `<dc:description>` (or XMP description) and
/// decodes HTML/XML entities into clean readable text.
pub fn clean_html_description(raw: &str) -> Option<String> {
    static BLOCK_BREAK_RE: OnceLock<Regex> = OnceLock::new();
    static TAG_RE: OnceLock<Regex> = OnceLock::new();
    static MULTI_NEWLINE_RE: OnceLock<Regex> = OnceLock::new();

    let block_re = BLOCK_BREAK_RE.get_or_init(|| {
        Regex::new(r"(?i)</?(?:p|div|br|li|tr|h[1-6]|blockquote)\b[^>]*>")
            .expect("valid block tag regex")
    });
    let tag_re = TAG_RE.get_or_init(|| Regex::new(r"<[^>]+>").expect("valid tag regex"));
    let multi_nl_re =
        MULTI_NEWLINE_RE.get_or_init(|| Regex::new(r"\n{3,}").expect("valid newline regex"));

    // Decode first in case HTML tags were XML-escaped inside `<dc:description>`.
    let unescaped = decode_html_xml_entities(raw);
    let with_breaks = block_re.replace_all(&unescaped, "\n");
    let stripped = tag_re.replace_all(&with_breaks, "");
    let decoded = decode_html_xml_entities(&stripped);

    let normalized_lines: Vec<String> =
        decoded.lines().map(|line| line.split_whitespace().collect::<Vec<_>>().join(" ")).collect();
    let joined = normalized_lines.join("\n");
    let collapsed = multi_nl_re.replace_all(&joined, "\n\n");
    clean_text(&collapsed)
}

fn strip_markup_to_plain_text(html: &str) -> String {
    static SCRIPT_STYLE_RE: OnceLock<Regex> = OnceLock::new();
    static TAG_RE: OnceLock<Regex> = OnceLock::new();

    let ss_re = SCRIPT_STYLE_RE.get_or_init(|| {
        Regex::new(r"(?is)<(?:script|style)\b[^>]*>.*?</(?:script|style)>")
            .expect("valid script/style regex")
    });
    let tag_re = TAG_RE.get_or_init(|| Regex::new(r"<[^>]+>").expect("valid tag regex"));

    let no_ss = ss_re.replace_all(html, " ");
    let no_tags = tag_re.replace_all(&no_ss, " ");
    decode_html_xml_entities(&no_tags)
}

// ─── Anti-Junk Filters & Author Normalization ────────────────────────────────

pub fn is_junk_title(title: &str) -> bool {
    let trimmed = title.trim();
    if trimmed.is_empty() {
        return true;
    }

    let lower = trimmed.to_ascii_lowercase();

    // Exact generic placeholder titles.
    const EXACT_JUNK: &[&str] = &[
        "untitled",
        "untitled document",
        "untitled presentation",
        "sin título",
        "sin titulo",
        "documento sin título",
        "documento sin titulo",
        "document",
        "new document",
        "presentation",
        "powerpoint presentation",
        "microsoft word",
        "microsoft powerpoint",
        "microsoft excel",
        "full text",
        "unknown",
        "unknown title",
        "no title",
        "none",
        "n/a",
        "null",
        "calibre",
        "adobe indesign",
        "quarkxpress",
        "latex",
        "slide 1",
    ];
    if EXACT_JUNK.contains(&lower.as_str()) {
        return true;
    }

    // Prefixes injected by Word/PowerPoint/Excel export filters.
    const JUNK_PREFIXES: &[&str] = &[
        "microsoft word -",
        "microsoft word –",
        "microsoft word —",
        "microsoft powerpoint -",
        "microsoft excel -",
        "untitled -",
    ];
    if JUNK_PREFIXES.iter().any(|p| lower.starts_with(p)) {
        return true;
    }

    // Generic numbered defaults like "Document1", "Document 2", "Doc1", "Book1".
    static NUMBERED_DEFAULT_RE: OnceLock<Regex> = OnceLock::new();
    let num_re = NUMBERED_DEFAULT_RE.get_or_init(|| {
        Regex::new(r"(?i)^(?:document|doc|book|presentation|slide|untitled|sheet|file)\s*\d+$")
            .expect("valid numbered default regex")
    });
    if num_re.is_match(trimmed) {
        return true;
    }

    // Raw source file extensions leaked into PDF/EPUB title metadata.
    const RAW_EXTENSIONS: &[&str] = &[
        ".docx", ".doc", ".odt", ".rtf", ".indd", ".qxd", ".tex", ".dvi", ".ps", ".eps", ".pdf",
        ".epub", ".txt", ".html", ".htm", ".md", ".ppt", ".pptx", ".xls", ".xlsx", ".pages",
        ".wpd",
    ];
    if RAW_EXTENSIONS.iter().any(|ext| lower.ends_with(ext)) {
        return true;
    }

    // Windows / Unix file paths.
    if (trimmed.len() >= 3 && trimmed.as_bytes()[1] == b':' && trimmed.as_bytes()[2] == b'\\')
        || trimmed.starts_with("\\\\")
        || trimmed.starts_with("/Users/")
        || trimmed.starts_with("/home/")
        || trimmed.starts_with("C:/")
        || trimmed.starts_with("c:/")
    {
        return true;
    }

    false
}

pub fn is_junk_author(author: &str) -> bool {
    let trimmed = author.trim();
    if trimmed.is_empty() {
        return true;
    }

    let lower = trimmed.to_ascii_lowercase();
    const JUNK_AUTHORS: &[&str] = &[
        "unknown",
        "unknown author",
        "anonymous",
        "calibre",
        "admin",
        "administrator",
        "user",
        "author",
        "owner",
        "default",
        "none",
        "n/a",
        "null",
        "desconocido",
        "autor desconocido",
        "sin autor",
        "microsoft",
        "microsoft office",
        "adobe",
        "hp",
        "dell",
        "lenovo",
        "acer",
        "asus",
        "windows user",
        "macbook",
    ];
    if JUNK_AUTHORS.contains(&lower.as_str()) {
        return true;
    }

    // Email addresses.
    if trimmed.contains('@') && trimmed.contains('.') && !trimmed.contains(' ') {
        return true;
    }

    // URLs.
    if lower.starts_with("http://") || lower.starts_with("https://") || lower.starts_with("www.") {
        return true;
    }

    // Windows / Unix paths.
    if (trimmed.len() >= 3 && trimmed.as_bytes()[1] == b':' && trimmed.as_bytes()[2] == b'\\')
        || trimmed.starts_with("\\\\")
        || trimmed.starts_with("/Users/")
        || trimmed.starts_with("/home/")
        || trimmed.starts_with("C:/")
        || trimmed.starts_with("c:/")
    {
        return true;
    }

    false
}

/// Normalizes an author name:
/// - Rejects junk authors (`Unknown`, `Calibre`, `Admin`, emails, paths).
/// - Flips `"Last, First"` → `"First Last"` unless the right-hand segment is a
///   generational/title suffix (`Jr.`, `Sr.`, `II`, `III`, `IV`, `PhD`, etc.).
pub fn normalize_author_name(raw: &str) -> Option<String> {
    let cleaned = raw.split_whitespace().collect::<Vec<_>>().join(" ");
    if cleaned.is_empty() || is_junk_author(&cleaned) {
        return None;
    }

    let comma_count = cleaned.chars().filter(|&c| c == ',').count();
    let normalized = if comma_count == 1 {
        let (left, right) = cleaned.split_once(',').unwrap();
        let left = left.trim();
        let right = right.trim();
        let right_lower = right.trim_end_matches('.').to_ascii_lowercase();
        const SUFFIXES: &[&str] = &[
            "jr", "sr", "ii", "iii", "iv", "v", "vi", "phd", "ph.d", "md", "m.d", "esq", "dr",
            "ed", "eds", "trans",
        ];
        if !left.is_empty() && !right.is_empty() && !SUFFIXES.contains(&right_lower.as_str()) {
            format!("{right} {left}")
        } else {
            cleaned
        }
    } else {
        cleaned
    };

    if is_junk_author(&normalized) {
        None
    } else {
        Some(normalized)
    }
}

fn normalize_authors_list<'a>(raw_authors: impl IntoIterator<Item = &'a str>) -> Option<String> {
    let mut out: Vec<String> = Vec::new();
    for raw in raw_authors {
        for part in raw.split(';') {
            if let Some(norm) = normalize_author_name(part) {
                if !out.iter().any(|existing| existing.eq_ignore_ascii_case(&norm)) {
                    out.push(norm);
                }
            }
        }
    }
    if out.is_empty() {
        None
    } else {
        Some(out.join(", "))
    }
}

// ─── Smart Filename Parser (Calibre-style Fallback) ──────────────────────────

/// Parses a book filename (with or without path/extension) into clean
/// `title`, optional `author`, and optional `year`.
///
/// Handles:
/// - Known extensions (`.epub`, `.pdf`, `.txt`, `.md`, `.markdown`, `.html`, `.htm`)
/// - Release/source noise tags (`[epublibre]`, `(z-lib.org)`, `(libgen.li)`, `(zlib)`,
///   `(Spanish Edition)`, `(English Edition)`, `(v1.0)`, trailing `_v2`, etc.)
/// - Underscores → spaces & whitespace collapsing
/// - `"Author - Title (Year)"`, `"Title - Author"`, `"[Series 01] Title"`, etc.
pub fn parse_filename_metadata(filename: &str) -> FilenameMetadata {
    static NOISE_BRACKET_RE: OnceLock<Regex> = OnceLock::new();
    static YEAR_TAG_RE: OnceLock<Regex> = OnceLock::new();
    static TRAILING_VER_RE: OnceLock<Regex> = OnceLock::new();
    static LEADING_SERIES_RE: OnceLock<Regex> = OnceLock::new();

    let noise_re = NOISE_BRACKET_RE.get_or_init(|| {
        Regex::new(
            r"(?i)\s*[\(\[](?:epublibre|z-?lib(?:\.org)?|libgen(?:\.[a-z]+)?|anna'?s?\s*archive|b-?ok(?:\.org)?|pdfdrive|oceanofpdf(?:\.com)?|epub|pdf|mobi|azw3?|retail|fixed|ocr|scan(?:ned)?|searchable|converted|unabridged|illustrated|complete|revised|v\d+(?:\.\d+)*|r\d+(?:\.\d+)*|(?:spanish|english|french|german|italian|portuguese|kindle|special|collector'?s?|\d+(?:st|nd|rd|th))\s+edition|edici[oó]n\s+espa[ñn]ola)[\)\]]",
        )
        .expect("valid noise tag regex")
    });
    let year_re = YEAR_TAG_RE
        .get_or_init(|| Regex::new(r"[\(\[]\s*((?:19|20)\d{2})\s*[\)\]]").expect("valid year re"));
    let trailing_ver_re = TRAILING_VER_RE
        .get_or_init(|| Regex::new(r"(?i)(?:[_\s]+v\d+(?:\.\d+)*|[_\s]+r\d+(?:\.\d+)*)$").unwrap());
    let leading_series_re = LEADING_SERIES_RE
        .get_or_init(|| Regex::new(r"^\s*\[[^\]]{2,60}\]\s*(.+)$").expect("valid series re"));

    // Extract basename if a path was passed.
    let base = Path::new(filename).file_name().and_then(|n| n.to_str()).unwrap_or(filename).trim();

    // Strip known book extensions (case-insensitive, compound `.fb2.zip` first).
    let mut stem = base.to_string();
    for ext in [
        ".markdown",
        ".fb2.zip",
        ".epub",
        ".html",
        ".azw3",
        ".mobi",
        ".htm",
        ".pdf",
        ".cbz",
        ".cb7",
        ".cbr",
        ".txt",
        ".fb2",
        ".prc",
        ".md",
    ] {
        if stem.len() > ext.len() && stem[stem.len() - ext.len()..].eq_ignore_ascii_case(ext) {
            stem.truncate(stem.len() - ext.len());
            break;
        }
    }

    // Strip noisy release/edition tags (iterate in case multiple tags appear).
    loop {
        let next = noise_re.replace_all(&stem, " ").into_owned();
        if next == stem {
            break;
        }
        stem = next;
    }

    // Strip trailing version suffixes like `_v2` or ` v1.0`.
    stem = trailing_ver_re.replace(&stem, "").into_owned();

    // Extract `(YYYY)` or `[YYYY]` year tag when there is other text besides the year.
    let mut year: Option<String> = None;
    if let Some(caps) = year_re.captures(&stem) {
        let candidate_year = caps[1].to_string();
        let without_year = year_re.replace(&stem, " ").into_owned();
        if !without_year.trim().is_empty() {
            year = Some(candidate_year);
            stem = without_year;
        }
    }

    // Replace underscores with spaces and collapse whitespace.
    let normalized = stem.replace('_', " ").split_whitespace().collect::<Vec<_>>().join(" ");
    let cleaned = normalized.trim_matches(|c: char| matches!(c, '-' | '–' | '—' | ' ')).trim();

    if cleaned.is_empty() {
        return FilenameMetadata {
            title: if base.is_empty() { "Untitled".to_string() } else { base.to_string() },
            author: None,
            year,
        };
    }

    // Handle leading `[Series 01] Title` before checking ` - ` split.
    let working = if let Some(caps) = leading_series_re.captures(cleaned) {
        caps[1].trim().to_string()
    } else {
        cleaned.to_string()
    };

    // Split on spaced dash separators (` - `, ` — `, ` – `).
    let parts: Vec<&str> = split_spaced_dash(&working);
    if parts.len() >= 2 {
        let left = parts[0].trim();
        let right = if parts.len() == 2 {
            parts[1].trim().to_string()
        } else {
            // e.g. `Author - [Series 01] - Title` or `Author - Series 01 - Title`
            let last = parts.last().unwrap().trim();
            if parts.len() == 3 && looks_like_series_segment(parts[1].trim()) {
                last.to_string()
            } else {
                parts[1..].join(" - ")
            }
        };

        // Strip leading `[Series 01]` inside the right segment if present.
        let right_clean = if let Some(caps) = leading_series_re.captures(&right) {
            caps[1].trim().to_string()
        } else {
            right
        };

        if !left.is_empty() && !right_clean.is_empty() {
            // Decide `"Author - Title"` vs `"Title - Author"`.
            let left_is_last_first = looks_like_last_first_name(left);
            let right_is_last_first = looks_like_last_first_name(&right_clean);

            let (raw_author, raw_title) = if !left_is_last_first
                && (right_is_last_first
                    || (looks_like_title_not_author(left) && looks_like_person_name(&right_clean)))
            {
                (right_clean.as_str(), left)
            } else {
                (left, right_clean.as_str())
            };

            if let Some(norm_author) = normalize_author_name(raw_author) {
                let final_title = raw_title.trim();
                if !final_title.is_empty() {
                    return FilenameMetadata {
                        title: final_title.to_string(),
                        author: Some(norm_author),
                        year,
                    };
                }
            }
        }
    }

    FilenameMetadata { title: working, author: None, year }
}

fn split_spaced_dash(s: &str) -> Vec<&str> {
    if s.contains(" - ") {
        s.split(" - ").collect()
    } else if s.contains(" — ") {
        s.split(" — ").collect()
    } else if s.contains(" – ") {
        s.split(" – ").collect()
    } else {
        vec![s]
    }
}

fn looks_like_series_segment(seg: &str) -> bool {
    let trimmed = seg.trim();
    (trimmed.starts_with('[') && trimmed.ends_with(']'))
        || trimmed.chars().any(|c| c.is_ascii_digit())
}

fn looks_like_last_first_name(seg: &str) -> bool {
    let comma_count = seg.chars().filter(|&c| c == ',').count();
    if comma_count != 1 {
        return false;
    }
    let (left, right) = seg.split_once(',').unwrap();
    let left_words = left.split_whitespace().count();
    let right_words = right.split_whitespace().count();
    (1..=3).contains(&left_words) && (1..=3).contains(&right_words)
}

fn looks_like_title_not_author(seg: &str) -> bool {
    let words: Vec<&str> = seg.split_whitespace().collect();
    if words.len() >= 5 {
        return true;
    }
    let lower = seg.to_ascii_lowercase();
    lower.starts_with("the ")
        || lower.starts_with("a ")
        || lower.starts_with("an ")
        || lower.starts_with("el ")
        || lower.starts_with("la ")
        || lower.starts_with("los ")
        || lower.starts_with("las ")
        || lower.contains(':')
}

fn looks_like_person_name(seg: &str) -> bool {
    let words: Vec<&str> = seg.split_whitespace().collect();
    if !(2..=4).contains(&words.len()) {
        return false;
    }
    words.iter().all(|w| {
        w.chars().next().is_some_and(|c| c.is_uppercase()) && !w.chars().any(|c| c.is_ascii_digit())
    })
}

// ─── EPUB 2 & EPUB 3 OPF Extraction + First-Pages ISBN Scan ─────────────────

#[derive(Debug, Default)]
struct OpfExtracted {
    title: Option<String>,
    author: Option<String>,
    language: Option<String>,
    publication_date: Option<String>,
    isbn13: Option<String>,
    description: Option<String>,
    publisher: Option<String>,
    subjects: Vec<String>,
    series: Option<String>,
    series_index: Option<String>,
}

fn parse_xml_attributes(tag: &str) -> Vec<(String, String)> {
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
                attrs.push((key, decode_html_xml_entities(&val)));
            }
        }
    }

    attrs
}

fn attr_value<'a>(attrs: &'a [(String, String)], name: &str) -> Option<&'a str> {
    attrs.iter().find(|(k, _)| k.eq_ignore_ascii_case(name)).map(|(_, v)| v.as_str())
}

fn attr_value_local<'a>(attrs: &'a [(String, String)], local: &str) -> Option<&'a str> {
    attrs
        .iter()
        .find(|(k, _)| {
            k.eq_ignore_ascii_case(local)
                || k.rsplit_once(':').is_some_and(|(_, tail)| tail.eq_ignore_ascii_case(local))
        })
        .map(|(_, v)| v.as_str())
}

fn read_opf_xml_from_zip<R: Read + Seek>(archive: &mut ZipArchive<R>) -> Option<String> {
    // 1. Read META-INF/container.xml to locate the rootfile full-path.
    let container_xml = {
        let mut entry = archive.by_name("META-INF/container.xml").ok()?;
        let mut s = String::new();
        entry.read_to_string(&mut s).ok()?;
        s
    };

    static ROOTFILE_RE: OnceLock<Regex> = OnceLock::new();
    let rootfile_re = ROOTFILE_RE.get_or_init(|| {
        Regex::new(r#"(?is)<rootfile\b[^>]*full-path\s*=\s*["']([^"']+)["']"#)
            .expect("valid rootfile regex")
    });
    let opf_path = rootfile_re.captures(&container_xml)?.get(1)?.as_str().trim().to_string();

    let mut opf_entry = archive.by_name(&opf_path).ok()?;
    let mut opf_xml = String::new();
    opf_entry.read_to_string(&mut opf_xml).ok()?;
    Some(opf_xml)
}

fn parse_opf_xml(opf_xml: &str) -> OpfExtracted {
    static METADATA_BLOCK_RE: OnceLock<Regex> = OnceLock::new();
    static DC_ELEM_RE: OnceLock<Regex> = OnceLock::new();
    static META_PAIRED_RE: OnceLock<Regex> = OnceLock::new();
    static META_SELF_RE: OnceLock<Regex> = OnceLock::new();

    let metadata_block_re = METADATA_BLOCK_RE.get_or_init(|| {
        Regex::new(
            r"(?is)<(?:[a-zA-Z0-9_-]+:)?metadata\b[^>]*>(.*?)</(?:[a-zA-Z0-9_-]+:)?metadata>",
        )
        .expect("valid metadata block regex")
    });
    let dc_elem_re = DC_ELEM_RE.get_or_init(|| {
        Regex::new(r"(?is)<(?:[a-zA-Z0-9_-]+:)?(title|creator|identifier|description|publisher|subject|language|date)(\b[^>]*)>(.*?)</(?:[a-zA-Z0-9_-]+:)?(?:title|creator|identifier|description|publisher|subject|language|date)>")
            .expect("valid dc element regex")
    });
    let meta_paired_re = META_PAIRED_RE.get_or_init(|| {
        Regex::new(r"(?is)<(?:[a-zA-Z0-9_-]+:)?meta(\b[^>]*)>(.*?)</(?:[a-zA-Z0-9_-]+:)?meta>")
            .expect("valid paired meta regex")
    });
    let meta_self_re = META_SELF_RE.get_or_init(|| {
        Regex::new(r"(?is)<(?:[a-zA-Z0-9_-]+:)?meta(\b[^>]*)/\s*>")
            .expect("valid self-closing meta regex")
    });

    let block = metadata_block_re
        .captures(opf_xml)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str())
        .unwrap_or(opf_xml);

    // Pass 1: Collect EPUB 3 `<meta refines="#id" property="...">value</meta>`,
    // EPUB 3 `<meta property="belongs-to-collection" id="...">name</meta>`,
    // and Calibre `<meta name="calibre:series" content="..."/>`.
    let mut refines: HashMap<String, Vec<(String, String)>> = HashMap::new();
    let mut epub3_collections: Vec<(Option<String>, String)> = Vec::new();
    let mut calibre_series: Option<String> = None;
    let mut calibre_series_index: Option<String> = None;

    for caps in meta_paired_re.captures_iter(block) {
        let open_tag = format!("<meta{}>", &caps[1]);
        let attrs = parse_xml_attributes(&open_tag);
        let value = decode_html_xml_entities(caps[2].trim());
        let value = value.trim().to_string();
        if value.is_empty() {
            continue;
        }
        let prop = attr_value(&attrs, "property").map(|s| s.trim().to_ascii_lowercase());
        let ref_target = attr_value(&attrs, "refines")
            .map(|s| s.trim().trim_start_matches('#').to_string())
            .filter(|s| !s.is_empty());

        if let (Some(target), Some(p)) = (ref_target, prop.clone()) {
            refines.entry(target).or_default().push((p, value));
        } else if prop.as_deref() == Some("belongs-to-collection") {
            let id = attr_value(&attrs, "id").map(|s| s.trim().to_string());
            epub3_collections.push((id, value));
        }
    }

    for caps in meta_self_re.captures_iter(block) {
        let open_tag = format!("<meta{}>", &caps[1]);
        let attrs = parse_xml_attributes(&open_tag);
        let name = attr_value(&attrs, "name").map(|s| s.trim().to_ascii_lowercase());
        let content = attr_value(&attrs, "content").and_then(clean_text);
        match (name.as_deref(), content) {
            (Some("calibre:series"), Some(v)) if calibre_series.is_none() => {
                calibre_series = Some(v);
            }
            (Some("calibre:series_index"), Some(v)) if calibre_series_index.is_none() => {
                calibre_series_index = Some(normalize_series_index(&v));
            }
            _ => {}
        }
    }

    // Pass 2: Collect `<dc:*>` elements.
    struct CreatorEntry {
        raw: String,
        role: Option<String>,
    }

    let mut titles: Vec<(Option<String>, String)> = Vec::new();
    let mut creators: Vec<CreatorEntry> = Vec::new();
    let mut isbn_explicit: Option<String> = None;
    let mut isbn_fallback: Option<String> = None;
    let mut description: Option<String> = None;
    let mut publisher: Option<String> = None;
    let mut subjects: Vec<String> = Vec::new();
    let mut language: Option<String> = None;
    let mut publication_date: Option<String> = None;

    for caps in dc_elem_re.captures_iter(block) {
        let tag = caps[1].to_ascii_lowercase();
        let open_tag = format!("<dc:{}{}>", tag, &caps[2]);
        let attrs = parse_xml_attributes(&open_tag);
        let raw_inner = caps[3].trim();
        let id = attr_value(&attrs, "id").map(|s| s.trim().to_string());

        match tag.as_str() {
            "title" => {
                if let Some(val) = clean_text(&decode_html_xml_entities(raw_inner)) {
                    let title_type = id.as_deref().and_then(|eid| {
                        refines
                            .get(eid)
                            .and_then(|list| list.iter().find(|(p, _)| p == "title-type"))
                            .map(|(_, v)| v.to_ascii_lowercase())
                    });
                    titles.push((title_type, val));
                }
            }
            "creator" => {
                if let Some(val) = clean_text(&decode_html_xml_entities(raw_inner)) {
                    let role = attr_value_local(&attrs, "role")
                        .map(|r| r.trim().to_ascii_lowercase())
                        .or_else(|| {
                            id.as_deref().and_then(|eid| {
                                refines
                                    .get(eid)
                                    .and_then(|list| list.iter().find(|(p, _)| p == "role"))
                                    .map(|(_, v)| v.to_ascii_lowercase())
                            })
                        });
                    creators.push(CreatorEntry { raw: val, role });
                }
            }
            "identifier" => {
                let val = decode_html_xml_entities(raw_inner);
                let scheme = attr_value_local(&attrs, "scheme")
                    .map(|s| s.trim().to_ascii_lowercase())
                    .or_else(|| {
                        id.as_deref().and_then(|eid| {
                            refines
                                .get(eid)
                                .and_then(|list| list.iter().find(|(p, _)| p == "identifier-type"))
                                .map(|(_, v)| v.to_ascii_lowercase())
                        })
                    });
                let is_isbn_hint = scheme.as_deref().is_some_and(|s| s.contains("isbn"))
                    || val.trim().to_ascii_lowercase().starts_with("urn:isbn:")
                    || val.trim().to_ascii_lowercase().starts_with("isbn");
                if let Some(isbn13) = normalize_isbn_candidate(&val) {
                    if is_isbn_hint && isbn_explicit.is_none() {
                        isbn_explicit = Some(isbn13);
                    } else if isbn_fallback.is_none() {
                        isbn_fallback = Some(isbn13);
                    }
                }
            }
            "description" if description.is_none() => {
                description = clean_html_description(raw_inner);
            }
            "publisher" if publisher.is_none() => {
                publisher = clean_text(&decode_html_xml_entities(raw_inner));
            }
            "subject" => {
                if let Some(val) = clean_text(&decode_html_xml_entities(raw_inner)) {
                    subjects.push(val);
                }
            }
            "language" if language.is_none() => {
                language = clean_text(&decode_html_xml_entities(raw_inner));
            }
            "date" if publication_date.is_none() => {
                publication_date = clean_text(&decode_html_xml_entities(raw_inner));
            }
            _ => {}
        }
    }

    // Prefer `title-type = main` if present, otherwise first non-junk title.
    let title = titles
        .iter()
        .find(|(tt, t)| tt.as_deref() == Some("main") && !is_junk_title(t))
        .or_else(|| titles.iter().find(|(_, t)| !is_junk_title(t)))
        .map(|(_, t)| t.clone());

    // Author role filtering:
    // 1. Explicit `aut` / `author` role.
    // 2. Creators with NO role specified.
    // 3. Reject translators (`trl`), illustrators (`ill`), editors (`edt`), etc.
    let explicit_authors: Vec<&str> = creators
        .iter()
        .filter(|c| matches!(c.role.as_deref(), Some("aut") | Some("author")))
        .map(|c| c.raw.as_str())
        .collect();
    let unroled_authors: Vec<&str> =
        creators.iter().filter(|c| c.role.is_none()).map(|c| c.raw.as_str()).collect();

    let author = if !explicit_authors.is_empty() {
        normalize_authors_list(explicit_authors)
    } else {
        normalize_authors_list(unroled_authors)
    };

    // Series resolution: prefer EPUB 3 `belongs-to-collection` (+ `group-position`),
    // fall back to Calibre `calibre:series` (+ `calibre:series_index`).
    let (series, series_index) = if let Some((col_id, col_name)) = epub3_collections
        .iter()
        .find(|(cid, _)| {
            cid.as_deref().is_none_or(|id| {
                refines
                    .get(id)
                    .and_then(|list| list.iter().find(|(p, _)| p == "collection-type"))
                    .is_none_or(|(_, v)| v.eq_ignore_ascii_case("series"))
            })
        })
        .or_else(|| epub3_collections.first())
    {
        let pos = col_id
            .as_deref()
            .and_then(|id| {
                refines
                    .get(id)
                    .and_then(|list| list.iter().find(|(p, _)| p == "group-position"))
                    .map(|(_, v)| normalize_series_index(v))
            })
            .or(calibre_series_index);
        (Some(col_name.clone()), pos)
    } else {
        (calibre_series, calibre_series_index)
    };

    OpfExtracted {
        title,
        author,
        language,
        publication_date,
        isbn13: isbn_explicit.or(isbn_fallback),
        description,
        publisher,
        subjects,
        series,
        series_index,
    }
}

pub(crate) fn normalize_series_index(raw: &str) -> String {
    let trimmed = raw.trim();
    if let Some(stripped) = trimmed.strip_suffix(".0") {
        if !stripped.is_empty() && stripped.chars().all(|c| c.is_ascii_digit()) {
            return stripped.to_string();
        }
    }
    if trimmed.len() > 1 && trimmed.chars().all(|c| c.is_ascii_digit()) {
        let no_zeros = trimmed.trim_start_matches('0');
        return if no_zeros.is_empty() { "0".to_string() } else { no_zeros.to_string() };
    }
    trimmed.to_string()
}

fn format_series_tag(series: &str, series_index: Option<&str>) -> String {
    match series_index.map(str::trim).filter(|s| !s.is_empty()) {
        Some(idx) => format!("{series} #{idx}"),
        None => series.to_string(),
    }
}

pub(crate) fn append_series_tag(
    tags: &mut Vec<String>,
    series: Option<&str>,
    series_index: Option<&str>,
) {
    let Some(series_name) = series.map(str::trim).filter(|s| !s.is_empty()) else {
        return;
    };
    let tag = format_series_tag(series_name, series_index);
    if tag.chars().count() > MAX_TAG_CHARS {
        return;
    }
    if tags.iter().any(|existing| existing.eq_ignore_ascii_case(&tag)) {
        return;
    }
    if tags.len() < MAX_TAGS {
        tags.push(tag);
    }
}

fn scan_epub_first_pages_for_isbn<R: Read + Seek>(doc: &mut EpubDoc<R>) -> Option<String> {
    let spine_ids: Vec<String> =
        doc.spine.iter().take(ISBN_SCAN_MAX_SPINE_DOCS).map(|item| item.idref.clone()).collect();
    let mut combined = String::new();
    let mut chars_collected = 0usize;

    for idref in spine_ids {
        if chars_collected >= ISBN_SCAN_MAX_CHARS {
            break;
        }
        if let Some((xhtml, _mime)) = doc.get_resource_str(&idref) {
            let plain = strip_markup_to_plain_text(&xhtml);
            let remaining = ISBN_SCAN_MAX_CHARS.saturating_sub(chars_collected);
            let snippet: String = plain.chars().take(remaining).collect();
            chars_collected += snippet.chars().count();
            combined.push_str(&snippet);
            combined.push('\n');
        }
    }

    extract_isbn_from_text(&combined)
}

pub fn read_descriptive<R: Read + Seek>(doc: &EpubDoc<R>) -> DescriptiveMetadata {
    let description = doc.mdata("description").and_then(|item| clean_html_description(&item.value));
    let publisher = doc.mdata("publisher").and_then(|item| clean_text(&item.value));
    let subjects = doc
        .metadata
        .iter()
        .filter(|item| item.property == "subject")
        .map(|item| item.value.as_str());
    let chapter_count = doc
        .spine
        .iter()
        .filter(|item| item.linear && doc.resources.contains_key(&item.idref))
        .count() as i64;

    // Also pick up EPUB 3 `belongs-to-collection` / Calibre `calibre:series` when
    // present in `doc.metadata`.
    let series_item = doc
        .metadata
        .iter()
        .find(|item| item.property == "belongs-to-collection" || item.property == "calibre:series");
    let series = series_item.and_then(|item| clean_text(&item.value));
    let series_index = series_item
        .and_then(|item| {
            item.refined
                .iter()
                .find(|r| r.property == "group-position")
                .and_then(|r| clean_text(&r.value))
        })
        .or_else(|| doc.mdata("calibre:series_index").and_then(|item| clean_text(&item.value)))
        .map(|s| normalize_series_index(&s));

    let mut tags = normalize_tags(subjects);
    append_series_tag(&mut tags, series.as_deref(), series_index.as_deref());

    DescriptiveMetadata { description, publisher, tags, chapter_count, series, series_index }
}

pub fn read_descriptive_from_path(path: &Path) -> Option<DescriptiveMetadata> {
    let data = std::fs::read(path).ok()?;
    let meta = extract_epub_metadata_from_bytes(&data)?;
    Some(meta.to_descriptive())
}

pub fn extract_epub_metadata_from_bytes(bytes: &[u8]) -> Option<LocalBookMetadata> {
    let opf_extracted = ZipArchive::new(Cursor::new(bytes))
        .ok()
        .and_then(|mut archive| read_opf_xml_from_zip(&mut archive))
        .map(|xml| parse_opf_xml(&xml));

    let mut doc = EpubDoc::from_reader(Cursor::new(bytes)).ok()?;
    let fallback_desc = read_descriptive(&doc);

    let opf = opf_extracted.unwrap_or_default();

    let title = opf.title.or_else(|| {
        doc.mdata("title")
            .and_then(|m| clean_text(&decode_html_xml_entities(&m.value)))
            .filter(|t| !is_junk_title(t))
    });

    let author = opf.author.or_else(|| {
        let creators: Vec<&str> = doc
            .metadata
            .iter()
            .filter(|m| m.property == "creator")
            .map(|m| m.value.as_str())
            .collect();
        normalize_authors_list(creators)
    });

    let language =
        opf.language.or_else(|| doc.mdata("language").and_then(|m| clean_text(&m.value)));
    let publication_date =
        opf.publication_date.or_else(|| doc.mdata("date").and_then(|m| clean_text(&m.value)));
    let description = opf.description.or(fallback_desc.description);
    let publisher = opf.publisher.or(fallback_desc.publisher);
    let series = opf.series.or(fallback_desc.series);
    let series_index = opf.series_index.or(fallback_desc.series_index);

    let mut tags = if !opf.subjects.is_empty() {
        normalize_tags(opf.subjects.iter().map(String::as_str))
    } else {
        fallback_desc.tags
    };
    append_series_tag(&mut tags, series.as_deref(), series_index.as_deref());

    let genre = tags.first().cloned();

    // ISBN: prefer OPF `<dc:identifier>`, then `doc.metadata`, then first-pages scan.
    let isbn13 = opf
        .isbn13
        .or_else(|| {
            doc.metadata
                .iter()
                .filter(|m| m.property == "identifier")
                .find_map(|m| normalize_isbn_candidate(&m.value))
        })
        .or_else(|| scan_epub_first_pages_for_isbn(&mut doc));

    Some(LocalBookMetadata {
        title,
        author,
        genre,
        language,
        publication_date,
        isbn13,
        description,
        publisher,
        tags,
        series,
        series_index,
        chapter_count: fallback_desc.chapter_count,
    })
}

// ─── PDF /Info + XMP Metadata Extraction + Anti-Junk Filter ─────────────────

fn decode_pdf_string_bytes(bytes: &[u8]) -> Option<String> {
    if bytes.is_empty() {
        return None;
    }
    // UTF-16BE with BOM (0xFE 0xFF)
    if bytes.len() >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF {
        let utf16: Vec<u16> =
            bytes[2..].chunks_exact(2).map(|c| u16::from_be_bytes([c[0], c[1]])).collect();
        return clean_text(&String::from_utf16_lossy(&utf16));
    }
    // UTF-16LE with BOM (0xFF 0xFE)
    if bytes.len() >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE {
        let utf16: Vec<u16> =
            bytes[2..].chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
        return clean_text(&String::from_utf16_lossy(&utf16));
    }
    if let Ok(utf8) = std::str::from_utf8(bytes) {
        return clean_text(utf8.strip_prefix('\u{FEFF}').unwrap_or(utf8));
    }
    // PDFDocEncoding / Latin-1 fallback
    let decoded: String = bytes.iter().map(|&b| b as char).collect();
    clean_text(&decoded)
}

fn read_pdf_dict_string(
    doc: &lopdf::Document,
    dict: &lopdf::Dictionary,
    key: &[u8],
) -> Option<String> {
    let obj = dict.get(key).ok()?;
    let resolved = doc.dereference(obj).map(|(_, o)| o).unwrap_or(obj);
    match resolved {
        lopdf::Object::String(bytes, _) => decode_pdf_string_bytes(bytes),
        _ => None,
    }
}

/// Normalizes a PDF date like `D:20210514123000Z` to `2021-05-14` (or `2021`).
fn normalize_pdf_date(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let body = trimmed.strip_prefix("D:").or_else(|| trimmed.strip_prefix("d:")).unwrap_or(trimmed);
    let digits: String = body.chars().take_while(|c| c.is_ascii_digit()).collect();
    if digits.len() >= 8 {
        let year = &digits[0..4];
        let month = &digits[4..6];
        let day = &digits[6..8];
        if (1..=12).contains(&month.parse::<u32>().unwrap_or(0))
            && (1..=31).contains(&day.parse::<u32>().unwrap_or(0))
        {
            return Some(format!("{year}-{month}-{day}"));
        }
    }
    if digits.len() >= 4 {
        return Some(digits[0..4].to_string());
    }
    Some(trimmed.to_string())
}

#[derive(Debug, Default)]
struct XmpExtracted {
    title: Option<String>,
    author: Option<String>,
    description: Option<String>,
    subjects: Vec<String>,
    language: Option<String>,
    publisher: Option<String>,
    isbn13: Option<String>,
}

fn extract_xmp_tag_values(xmp: &str, tag_pattern: &str) -> Vec<String> {
    let outer_re = Regex::new(&format!(r"(?is)<{tag_pattern}\b[^>]*>(.*?)</{tag_pattern}>"))
        .expect("valid xmp outer regex");
    static LI_RE: OnceLock<Regex> = OnceLock::new();
    let li_re = LI_RE.get_or_init(|| {
        Regex::new(r"(?is)<(?:rdf:)?li\b[^>]*>(.*?)</(?:rdf:)?li>").expect("valid rdf:li regex")
    });

    let mut values = Vec::new();
    for caps in outer_re.captures_iter(xmp) {
        let inner = &caps[1];
        let mut found_li = false;
        for li_caps in li_re.captures_iter(inner) {
            found_li = true;
            if let Some(val) = clean_text(&decode_html_xml_entities(&li_caps[1])) {
                values.push(val);
            }
        }
        if !found_li {
            let plain = strip_markup_to_plain_text(inner);
            if let Some(val) = clean_text(&plain) {
                values.push(val);
            }
        }
    }
    values
}

fn parse_xmp_xml(xmp: &str) -> XmpExtracted {
    let titles = extract_xmp_tag_values(xmp, "dc:title");
    let title = titles.into_iter().find(|t| !is_junk_title(t));

    let creators = extract_xmp_tag_values(xmp, "dc:creator");
    let author = normalize_authors_list(creators.iter().map(String::as_str));

    let descriptions = extract_xmp_tag_values(xmp, "dc:description");
    let description = descriptions.into_iter().find_map(|d| clean_html_description(&d));

    let subjects = extract_xmp_tag_values(xmp, "dc:subject");
    let language = extract_xmp_tag_values(xmp, "dc:language").into_iter().next();
    let publisher = extract_xmp_tag_values(xmp, "dc:publisher").into_iter().next();

    let mut isbn_candidates = extract_xmp_tag_values(xmp, "prism:isbn");
    isbn_candidates.extend(extract_xmp_tag_values(xmp, "pdfx:ISBN"));
    isbn_candidates.extend(extract_xmp_tag_values(xmp, "dc:identifier"));
    let isbn13 = isbn_candidates.iter().find_map(|c| normalize_isbn_candidate(c));

    XmpExtracted { title, author, description, subjects, language, publisher, isbn13 }
}

fn read_pdf_xmp_packet(doc: &lopdf::Document) -> Option<String> {
    let root_ref = doc.trailer.get(b"Root").ok()?;
    let catalog = doc.dereference(root_ref).ok()?.1.as_dict().ok()?;
    let metadata_ref = catalog.get(b"Metadata").ok()?;
    let stream = doc.dereference(metadata_ref).ok()?.1.as_stream().ok()?;
    let content = stream.decompressed_content().unwrap_or_else(|_| stream.content.clone());
    let text = String::from_utf8_lossy(&content).into_owned();
    if text.contains("xmpmeta") || text.contains("rdf:RDF") || text.contains("dc:") {
        Some(text)
    } else {
        None
    }
}

fn scan_pdf_first_pages_for_isbn(doc: &lopdf::Document) -> Option<String> {
    let pages = doc.get_pages();
    if pages.is_empty() {
        return None;
    }
    let page_nums: Vec<u32> = pages.keys().copied().take(ISBN_SCAN_MAX_PDF_PAGES).collect();
    let text = doc.extract_text(&page_nums).ok()?;
    let capped: String = text.chars().take(ISBN_SCAN_MAX_CHARS).collect();
    extract_isbn_from_text(&capped)
}

pub fn extract_pdf_metadata_from_bytes(bytes: &[u8]) -> Option<LocalBookMetadata> {
    let doc = lopdf::Document::load_mem(bytes).ok()?;

    // 1. Embedded XMP XML packet.
    let xmp = read_pdf_xmp_packet(&doc).map(|xml| parse_xmp_xml(&xml)).unwrap_or_default();

    // 2. Classic `/Info` dictionary (properly dereferenced).
    let info_dict = doc
        .trailer
        .get(b"Info")
        .ok()
        .and_then(|obj| doc.dereference(obj).ok().map(|(_, o)| o).or(Some(obj)))
        .and_then(|obj| obj.as_dict().ok());

    let info_title = info_dict
        .and_then(|d| read_pdf_dict_string(&doc, d, b"Title"))
        .filter(|t| !is_junk_title(t));
    let info_author = info_dict
        .and_then(|d| read_pdf_dict_string(&doc, d, b"Author"))
        .and_then(|a| normalize_authors_list([a.as_str()]));
    let info_subject = info_dict.and_then(|d| read_pdf_dict_string(&doc, d, b"Subject"));
    let info_keywords = info_dict.and_then(|d| read_pdf_dict_string(&doc, d, b"Keywords"));
    let info_date = info_dict
        .and_then(|d| read_pdf_dict_string(&doc, d, b"CreationDate"))
        .and_then(|d| normalize_pdf_date(&d));
    let info_isbn = info_dict.and_then(|d| {
        read_pdf_dict_string(&doc, d, b"ISBN")
            .and_then(|v| normalize_isbn_candidate(&v))
            .or_else(|| info_keywords.as_deref().and_then(extract_isbn_from_text))
            .or_else(|| info_subject.as_deref().and_then(extract_isbn_from_text))
    });

    // Combine subjects/keywords into tags.
    let mut raw_tags: Vec<&str> = xmp.subjects.iter().map(String::as_str).collect();
    if let Some(ref s) = info_subject {
        raw_tags.push(s.as_str());
    }
    if let Some(ref k) = info_keywords {
        raw_tags.push(k.as_str());
    }
    let tags = normalize_tags(raw_tags);
    let genre = tags.first().cloned();

    let isbn13 = xmp.isbn13.or(info_isbn).or_else(|| scan_pdf_first_pages_for_isbn(&doc));

    Some(LocalBookMetadata {
        title: xmp.title.or(info_title),
        author: xmp.author.or(info_author),
        genre,
        language: xmp.language,
        publication_date: info_date,
        isbn13,
        description: xmp.description,
        publisher: xmp.publisher,
        tags,
        series: None,
        series_index: None,
        chapter_count: 0,
    })
}

/// Extracts metadata from a CBZ archive's embedded `ComicInfo.xml` if present.
pub fn extract_cbz_metadata_from_bytes(bytes: &[u8]) -> Option<LocalBookMetadata> {
    let index = crate::services::cbz_reader::inspect_cbz_reader(
        Cursor::new(bytes),
        std::path::PathBuf::new(),
    )
    .ok()?;
    let info = index.comic_info?;

    let title = info
        .title
        .filter(|t| !is_junk_title(t))
        .or_else(|| {
            info.series.as_deref().map(|series| match info.number.as_deref() {
                Some(num) => format!("{series} #{num}"),
                None => series.to_string(),
            })
        })
        .filter(|t| !is_junk_title(t));

    let raw_authors: Vec<&str> =
        [info.writer.as_deref(), info.penciller.as_deref()].into_iter().flatten().collect();
    let author = normalize_authors_list(raw_authors);

    let series = info.series;
    let series_index = info.number.map(|n| normalize_series_index(&n));
    let mut tags = normalize_tags(info.genre.as_deref());
    append_series_tag(&mut tags, series.as_deref(), series_index.as_deref());
    let genre = tags.first().cloned();

    Some(LocalBookMetadata {
        title,
        author,
        genre,
        language: info.language,
        publication_date: info.year,
        isbn13: None,
        description: info.summary,
        publisher: info.publisher,
        tags,
        series,
        series_index,
        chapter_count: 0,
    })
}

// ─── Unified Local Book Metadata Extractor ───────────────────────────────────

/// Extracts local metadata from in-memory bytes for EPUB, PDF, or CBZ (used by
/// `repository/files.rs` where bytes are already in memory).
pub fn extract_metadata_from_bytes(format: &str, bytes: &[u8]) -> Option<LocalBookMetadata> {
    match BookFormat::parse(format) {
        Some(BookFormat::Epub) => extract_epub_metadata_from_bytes(bytes),
        Some(BookFormat::Pdf) => extract_pdf_metadata_from_bytes(bytes),
        Some(BookFormat::Cbz) => extract_cbz_metadata_from_bytes(bytes),
        Some(BookFormat::Audiobook) | None => None,
    }
}

/// Authoritative unified local metadata extractor for Desktop (`import_book`).
///
/// Extracts embedded metadata (EPUB 2/3 OPF + first-pages ISBN scan, PDF
/// XMP + `/Info` + anti-junk + first-pages ISBN scan, or CBZ `ComicInfo.xml`),
/// then fills any missing `title`, `author`, or `publication_date` using the
/// Smart Filename Parser.
pub fn extract_local_book_metadata(
    path: &Path,
    original_filename: Option<&str>,
) -> LocalBookMetadata {
    let format = path.extension().and_then(|e| e.to_str()).and_then(BookFormat::from_extension);

    let mut meta = std::fs::read(path)
        .ok()
        .and_then(|bytes| match format {
            Some(BookFormat::Epub) => extract_epub_metadata_from_bytes(&bytes),
            Some(BookFormat::Pdf) => extract_pdf_metadata_from_bytes(&bytes),
            Some(BookFormat::Cbz) => extract_cbz_metadata_from_bytes(&bytes),
            Some(BookFormat::Audiobook) | None => None,
        })
        .unwrap_or_default();

    let fallback_name =
        original_filename.or_else(|| path.file_name().and_then(|n| n.to_str())).unwrap_or_default();
    if !fallback_name.is_empty() {
        let parsed = parse_filename_metadata(fallback_name);
        if meta.title.as_deref().is_none_or(is_junk_title) {
            meta.title = clean_text(&parsed.title);
        }
        if meta.author.as_deref().is_none_or(is_junk_author) {
            meta.author = parsed.author;
        }
        if meta.publication_date.is_none() {
            meta.publication_date = parsed.year;
        }
    }

    meta
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::io::{Cursor, Write};

    pub(crate) fn epub_with_opf_metadata(extra_metadata: &str) -> Vec<u8> {
        epub_with_opf_and_chapters(extra_metadata, &["<p>hi</p>", "<p>ch2</p>", "<p>ch3</p>"])
    }

    pub(crate) fn epub_with_opf_and_chapters(extra_metadata: &str, chapters: &[&str]) -> Vec<u8> {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut zip = zip::ZipWriter::new(&mut cursor);
            let stored = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Stored);
            let deflated = zip::write::SimpleFileOptions::default()
                .compression_method(zip::CompressionMethod::Deflated);
            zip.start_file("mimetype", stored).unwrap();
            zip.write_all(b"application/epub+zip").unwrap();
            zip.start_file("META-INF/container.xml", deflated).unwrap();
            zip.write_all(
                br#"<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#,
            )
            .unwrap();
            let opf = format!(
                r#"<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" xmlns:opf="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">urn:uuid:meta-test</dc:identifier><dc:title>Meta Test</dc:title>{}</metadata><manifest><item id="c0" href="Text/c0.xhtml" media-type="application/xhtml+xml"/><item id="c1" href="Text/c1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="Text/c2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c0"/><itemref idref="c1"/><itemref idref="c2" linear="no"/></spine></package>"#,
                extra_metadata
            );
            zip.start_file("OEBPS/content.opf", deflated).unwrap();
            zip.write_all(opf.as_bytes()).unwrap();
            for (idx, name) in ["c0", "c1", "c2"].iter().enumerate() {
                let body = chapters.get(idx).copied().unwrap_or("<p>hi</p>");
                zip.start_file(format!("OEBPS/Text/{name}.xhtml"), deflated).unwrap();
                let xhtml = format!(
                    r#"<?xml version="1.0"?><html xmlns="http://www.w3.org/1999/xhtml"><body>{body}</body></html>"#
                );
                zip.write_all(xhtml.as_bytes()).unwrap();
            }
            zip.finish().unwrap();
        }
        cursor.into_inner()
    }

    fn build_pdf_bytes(info_entries: Vec<(&[u8], Vec<u8>)>, xmp_xml: Option<&str>) -> Vec<u8> {
        use lopdf::{dictionary, Document, Object, Stream};

        let mut doc = Document::with_version("1.5");
        let pages_id = doc.new_object_id();
        let page_id = doc.add_object(dictionary! {
            "Type" => "Page",
            "Parent" => pages_id,
            "MediaBox" => vec![0.into(), 0.into(), 612.into(), 792.into()],
        });
        doc.objects.insert(
            pages_id,
            Object::Dictionary(dictionary! {
                "Type" => "Pages",
                "Kids" => vec![page_id.into()],
                "Count" => 1,
            }),
        );

        let mut catalog = dictionary! {
            "Type" => "Catalog",
            "Pages" => pages_id,
        };
        if let Some(xml) = xmp_xml {
            let meta_stream = Stream::new(
                dictionary! {
                    "Type" => "Metadata",
                    "Subtype" => "XML",
                },
                xml.as_bytes().to_vec(),
            );
            let meta_id = doc.add_object(meta_stream);
            catalog.set("Metadata", meta_id);
        }
        let catalog_id = doc.add_object(catalog);
        doc.trailer.set("Root", catalog_id);

        if !info_entries.is_empty() {
            let mut info = lopdf::Dictionary::new();
            for (k, v) in info_entries {
                info.set(k, Object::String(v, lopdf::StringFormat::Literal));
            }
            let info_id = doc.add_object(info);
            doc.trailer.set("Info", info_id);
        }

        let mut buf = Vec::new();
        doc.save_to(&mut buf).unwrap();
        buf
    }

    #[test]
    fn reads_cleaned_html_description_publisher_subjects_and_linear_chapters() {
        let bytes = epub_with_opf_metadata(
            "<dc:description>&lt;p&gt;Una &lt;em&gt;gran&lt;/em&gt; historia.&lt;/p&gt;</dc:description>\
             <dc:publisher> Editorial Test </dc:publisher>\
             <dc:subject>Historia</dc:subject><dc:subject>historia</dc:subject>\
             <dc:subject>Ciencia; Viajes</dc:subject>",
        );
        let doc = EpubDoc::from_reader(Cursor::new(bytes)).unwrap();
        let meta = read_descriptive(&doc);
        assert_eq!(meta.description.as_deref(), Some("Una gran historia."));
        assert_eq!(meta.publisher.as_deref(), Some("Editorial Test"));
        assert_eq!(meta.tags, vec!["Historia", "Ciencia", "Viajes"]);
        assert_eq!(meta.chapter_count, 2, "the non-linear spine item is not a chapter");
    }

    #[test]
    fn absent_fields_stay_empty() {
        let doc = EpubDoc::from_reader(Cursor::new(epub_with_opf_metadata(""))).unwrap();
        let meta = read_descriptive(&doc);
        assert_eq!(meta.description, None);
        assert_eq!(meta.publisher, None);
        assert!(meta.tags.is_empty());
    }

    #[test]
    fn tags_are_capped_and_overlong_entries_dropped() {
        let many: Vec<String> = (0..30).map(|n| format!("t{n}")).collect();
        let joined = many.join(",");
        assert_eq!(normalize_tags([joined.as_str()]).len(), MAX_TAGS);
        let long = "x".repeat(MAX_TAG_CHARS + 1);
        assert!(normalize_tags([long.as_str()]).is_empty());
    }

    #[test]
    fn epub3_refines_roles_author_normalization_series_and_isbn() {
        let bytes = epub_with_opf_metadata(
            r##"<dc:creator id="c1">Tolkien, J. R. R.</dc:creator>
               <meta refines="#c1" property="role">aut</meta>
               <dc:creator id="c2">Translator Person</dc:creator>
               <meta refines="#c2" property="role">trl</meta>
               <dc:creator opf:role="ill">Illustrator Person</dc:creator>
               <dc:identifier opf:scheme="ISBN">0-14-143951-3</dc:identifier>
               <meta property="belongs-to-collection" id="col1">The Lord of the Rings</meta>
               <meta refines="#col1" property="collection-type">series</meta>
               <meta refines="#col1" property="group-position">1</meta>
               <dc:description>&lt;p&gt;One Ring &amp;amp; &lt;b&gt;darkness&lt;/b&gt;.&lt;/p&gt;</dc:description>"##,
        );
        let meta = extract_epub_metadata_from_bytes(&bytes).unwrap();
        assert_eq!(meta.author.as_deref(), Some("J. R. R. Tolkien"));
        assert_eq!(meta.isbn13.as_deref(), Some("9780141439518"));
        assert_eq!(meta.series.as_deref(), Some("The Lord of the Rings"));
        assert_eq!(meta.series_index.as_deref(), Some("1"));
        assert!(meta.tags.contains(&"The Lord of the Rings #1".to_string()));
        assert_eq!(meta.description.as_deref(), Some("One Ring & darkness."));
    }

    #[test]
    fn epub_calibre_legacy_series_and_junk_author_rejected() {
        let bytes = epub_with_opf_metadata(
            r#"<dc:creator>Calibre</dc:creator>
               <meta name="calibre:series" content="Stormlight Archive"/>
               <meta name="calibre:series_index" content="2.0"/>"#,
        );
        let meta = extract_epub_metadata_from_bytes(&bytes).unwrap();
        assert_eq!(meta.author, None);
        assert_eq!(meta.series.as_deref(), Some("Stormlight Archive"));
        assert_eq!(meta.series_index.as_deref(), Some("2"));
        assert!(meta.tags.contains(&"Stormlight Archive #2".to_string()));
    }

    #[test]
    fn epub_first_pages_fallback_scans_copyright_chapter_for_isbn() {
        let bytes = epub_with_opf_and_chapters(
            "",
            &[
                "<h1>Title Page</h1>",
                "<p>Copyright 2010. ISBN-13: 978-0-7653-2635-5. All rights reserved.</p>",
            ],
        );
        let meta = extract_epub_metadata_from_bytes(&bytes).unwrap();
        assert_eq!(meta.isbn13.as_deref(), Some("9780765326355"));
    }

    #[test]
    fn author_normalization_preserves_suffixes_and_rejects_junk() {
        assert_eq!(
            normalize_author_name("Sanderson, Brandon").as_deref(),
            Some("Brandon Sanderson")
        );
        assert_eq!(
            normalize_author_name("Martin Luther King, Jr.").as_deref(),
            Some("Martin Luther King, Jr.")
        );
        assert_eq!(normalize_author_name("John Smith, III").as_deref(), Some("John Smith, III"));
        assert_eq!(normalize_author_name("Unknown"), None);
        assert_eq!(normalize_author_name("admin@example.com"), None);
        assert_eq!(normalize_author_name("C:\\Users\\Alice"), None);
    }

    #[test]
    fn pdf_xmp_and_info_extraction_with_anti_junk_filter() {
        let xmp = r#"<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
                       xmlns:dc="http://purl.org/dc/elements/1.1/"
                       xmlns:prism="http://prismstandard.org/namespaces/basic/2.0/">
                <rdf:Description>
                  <dc:title><rdf:Alt><rdf:li xml:lang="x-default">Dune</rdf:li></rdf:Alt></dc:title>
                  <dc:creator><rdf:Seq><rdf:li>Herbert, Frank</rdf:li></rdf:Seq></dc:creator>
                  <dc:description><rdf:Alt><rdf:li>&lt;p&gt;Desert planet Arrakis.&lt;/p&gt;</rdf:li></rdf:Alt></dc:description>
                  <dc:subject><rdf:Bag><rdf:li>Science Fiction</rdf:li><rdf:li>Classic</rdf:li></rdf:Bag></dc:subject>
                  <dc:language><rdf:Bag><rdf:li>en</rdf:li></rdf:Bag></dc:language>
                  <prism:isbn>978-0-441-17271-9</prism:isbn>
                </rdf:Description>
              </rdf:RDF>
            </x:xmpmeta>"#;

        let pdf_bytes = build_pdf_bytes(
            vec![
                (b"Title", b"Microsoft Word - draft.docx".to_vec()),
                (b"Author", b"Admin".to_vec()),
                (b"CreationDate", b"D:20210514123000Z".to_vec()),
            ],
            Some(xmp),
        );

        let meta = extract_pdf_metadata_from_bytes(&pdf_bytes).unwrap();
        assert_eq!(meta.title.as_deref(), Some("Dune"));
        assert_eq!(meta.author.as_deref(), Some("Frank Herbert"));
        assert_eq!(meta.description.as_deref(), Some("Desert planet Arrakis."));
        assert_eq!(meta.language.as_deref(), Some("en"));
        assert_eq!(meta.isbn13.as_deref(), Some("9780441172719"));
        assert_eq!(meta.publication_date.as_deref(), Some("2021-05-14"));
        assert_eq!(meta.tags, vec!["Science Fiction", "Classic"]);
    }

    #[test]
    fn pdf_junk_info_falls_back_to_smart_filename_parser() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("Brandon_Sanderson_-_The_Way_of_Kings_(2010)_(z-lib.org).pdf");
        let pdf_bytes = build_pdf_bytes(
            vec![
                (b"Title", b"Microsoft Word - Chapter1.docx".to_vec()),
                (b"Author", b"User".to_vec()),
            ],
            None,
        );
        std::fs::write(&path, pdf_bytes).unwrap();

        let meta = extract_local_book_metadata(&path, None);
        assert_eq!(meta.title.as_deref(), Some("The Way of Kings"));
        assert_eq!(meta.author.as_deref(), Some("Brandon Sanderson"));
        assert_eq!(meta.publication_date.as_deref(), Some("2010"));
    }

    #[test]
    fn smart_filename_parser_handles_noise_tags_series_and_formats() {
        let m1 = parse_filename_metadata(
            "Gabriel_Garcia_Marquez_-_Cien_Anos_de_Soledad_(1967)_[epublibre].epub",
        );
        assert_eq!(m1.author.as_deref(), Some("Gabriel Garcia Marquez"));
        assert_eq!(m1.title, "Cien Anos de Soledad");
        assert_eq!(m1.year.as_deref(), Some("1967"));

        let m2 = parse_filename_metadata(
            "[Stormlight 01] The Way of Kings (Spanish Edition) (z-lib.org)_v2.pdf",
        );
        assert_eq!(m2.title, "The Way of Kings");
        assert_eq!(m2.author, None);

        let m3 = parse_filename_metadata("The Name of the Wind - Rothfuss, Patrick (libgen.li).md");
        assert_eq!(m3.title, "The Name of the Wind");
        assert_eq!(m3.author.as_deref(), Some("Patrick Rothfuss"));

        let m4 = parse_filename_metadata("notes_on_rust_v1.0.txt");
        assert_eq!(m4.title, "notes on rust");
        assert_eq!(m4.author, None);
    }
}
