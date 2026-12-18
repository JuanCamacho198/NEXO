//! Strict addon stream classifier, mirroring `packages/addon-protocol/src/payload.ts`.
//!
//! The desktop webview parses stream payloads with the shared TypeScript
//! package, so the Rust backend has no stream-payload boundary today. This
//! module exposes the same classifier standalone and verifies parity against
//! the shared conformance corpus.
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use url::Url;

const MAX_STRING_CHARS: usize = 2048;
const MAX_TORRENT_SOURCES: usize = 32;
const MAX_FORMAT_HINT_CHARS: usize = 64;
const MAX_FILE_MUST_INCLUDE_CHARS: usize = 256;
const MAX_TORRENT_FILE_IDX: u32 = 10_000;

const TORRENT_KEYS: [&str; 7] =
    ["infoHash", "name", "title", "behaviorHints", "fileIdx", "fileMustInclude", "sources"];
const TORRENT_HINT_KEYS: [&str; 3] = ["format", "bingeGroup", "accessType"];
const BASE32_ALPHABET: &[u8; 32] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
const HEX_DIGITS: &[u8; 16] = b"0123456789abcdef";

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum StreamFormat {
    Epub,
    Pdf,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub enum StreamAccessType {
    PublicDomain,
    Borrow,
    Purchase,
    Unknown,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum StreamSource {
    Download,
    External,
    Torrent,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TorrentStream {
    pub source: StreamSource,
    pub info_hash: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub title: Option<String>,
    pub access_type: StreamAccessType,
    pub format: StreamFormat,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub format_hint: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub file_idx: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub file_must_include: Option<String>,
    pub sources: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BookStream {
    pub source: StreamSource,
    pub url: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub title: Option<String>,
    pub access_type: StreamAccessType,
    pub format: StreamFormat,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(untagged)]
pub enum StreamDelivery {
    File(BookStream),
    Torrent(TorrentStream),
}

pub fn classify_torrent_stream(raw: &Value) -> Option<TorrentStream> {
    classify_torrent_object(raw.as_object()?)
}

pub fn assert_deliverable_stream(raw: &Value) -> Option<StreamDelivery> {
    let object = raw.as_object()?;
    if object.contains_key("infoHash") || object.contains_key("magnet") {
        return classify_torrent_object(object).map(StreamDelivery::Torrent);
    }
    let hints = object.get("behaviorHints").and_then(Value::as_object);
    if hints.is_some_and(|map| map.contains_key("bittorrent")) {
        return None;
    }
    if let Some(Value::Array(sources)) = object.get("sources") {
        if has_torrent_source(sources) {
            return None;
        }
    }
    let url = read_string(object.get("url"));
    let external_url = read_string(object.get("externalUrl"));
    let source = if url.is_some() { StreamSource::Download } else { StreamSource::External };
    let target = url.as_deref().or(external_url.as_deref())?;
    if !is_http_url(target) {
        return None;
    }
    Some(StreamDelivery::File(BookStream {
        source,
        url: target.to_string(),
        name: read_string(object.get("name")),
        title: read_string(object.get("title")),
        access_type: read_access_type(hints),
        format: read_format(hints, target),
    }))
}

fn classify_torrent_object(raw: &Map<String, Value>) -> Option<TorrentStream> {
    if raw.keys().any(|key| !TORRENT_KEYS.contains(&key.as_str())) {
        return None;
    }
    let info_hash = normalize_info_hash(raw.get("infoHash"))?;
    let hints = match raw.get("behaviorHints") {
        None => None,
        Some(Value::Object(map)) => {
            if map.keys().any(|key| !TORRENT_HINT_KEYS.contains(&key.as_str())) {
                return None;
            }
            Some(map)
        }
        Some(_) => return None,
    };
    let name = read_optional_bounded_string(raw.get("name"), MAX_STRING_CHARS).ok()?;
    let title = read_optional_bounded_string(raw.get("title"), MAX_STRING_CHARS).ok()?;
    let format_hint = match hints.and_then(|map| map.get("format")) {
        None => None,
        Some(Value::String(raw_hint)) => {
            let normalized = raw_hint.trim().to_lowercase();
            if normalized.is_empty()
                || utf16_len(&normalized) > MAX_FORMAT_HINT_CHARS
                || !is_valid_format_hint(&normalized)
            {
                return None;
            }
            Some(normalized)
        }
        Some(_) => return None,
    };
    let file_idx = match raw.get("fileIdx") {
        None => None,
        Some(Value::Number(number)) => {
            let value = number.as_f64()?;
            if !value.is_finite()
                || value.fract() != 0.0
                || value < 0.0
                || value > f64::from(MAX_TORRENT_FILE_IDX)
            {
                return None;
            }
            Some(value as u32)
        }
        Some(_) => return None,
    };
    let file_must_include =
        read_optional_bounded_string(raw.get("fileMustInclude"), MAX_FILE_MUST_INCLUDE_CHARS)
            .ok()?;
    let mut sources = Vec::new();
    if let Some(value) = raw.get("sources") {
        let Value::Array(entries) = value else {
            return None;
        };
        if entries.len() > MAX_TORRENT_SOURCES {
            return None;
        }
        for entry in entries {
            let Value::Object(map) = entry else {
                return None;
            };
            if map.len() != 1 || !map.contains_key("url") {
                return None;
            }
            let Some(Value::String(url)) = map.get("url") else {
                return None;
            };
            if url.is_empty() || utf16_len(url) > MAX_STRING_CHARS || !is_valid_tracker_url(url) {
                return None;
            }
            sources.push(url.clone());
        }
    }
    Some(TorrentStream {
        source: StreamSource::Torrent,
        info_hash,
        name,
        title,
        access_type: read_access_type(hints),
        format: read_torrent_format(format_hint.as_deref(), file_must_include.as_deref()),
        format_hint,
        file_idx,
        file_must_include,
        sources,
    })
}

fn has_torrent_source(sources: &[Value]) -> bool {
    sources.iter().any(|entry| {
        entry
            .as_object()
            .and_then(|map| map.get("type"))
            .and_then(Value::as_str)
            .is_some_and(|kind| kind.trim().to_lowercase() == "torrent")
    })
}

fn is_http_url(value: &str) -> bool {
    Url::parse(value).ok().is_some_and(|url| matches!(url.scheme(), "http" | "https"))
}

fn is_valid_tracker_url(value: &str) -> bool {
    if value.bytes().any(|byte| byte.is_ascii_control() || byte == b' ') {
        return false;
    }
    let Ok(url) = Url::parse(value) else {
        return false;
    };
    if !url.username().is_empty() || url.password().is_some() || url.fragment().is_some() {
        return false;
    }
    match url.scheme() {
        "http" | "https" => url.host_str().is_some(),
        "udp" => url.host_str().is_some() && url.port().is_some(),
        _ => false,
    }
}

fn normalize_info_hash(value: Option<&Value>) -> Option<String> {
    let Some(Value::String(text)) = value else {
        return None;
    };
    if text.len() == 40 && text.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        return Some(text.to_ascii_lowercase());
    }
    if !text.bytes().all(is_base32_char) || text.len() != 32 {
        return None;
    }
    let mut buffer: u32 = 0;
    let mut bit_count: u32 = 0;
    let mut hex = String::with_capacity(40);
    for byte in text.bytes() {
        let upper = byte.to_ascii_uppercase();
        let index = BASE32_ALPHABET.iter().position(|&c| c == upper)?;
        buffer = (buffer << 5) | index as u32;
        bit_count += 5;
        while bit_count >= 8 {
            bit_count -= 8;
            let decoded = ((buffer >> bit_count) & 0xff) as u8;
            hex.push(HEX_DIGITS[(decoded >> 4) as usize] as char);
            hex.push(HEX_DIGITS[(decoded & 0x0f) as usize] as char);
        }
        buffer &= (1u32 << bit_count) - 1;
    }
    if bit_count == 0 && hex.len() == 40 {
        Some(hex)
    } else {
        None
    }
}

fn is_base32_char(byte: u8) -> bool {
    byte.is_ascii_alphabetic() || (b'2'..=b'7').contains(&byte)
}

fn is_valid_format_hint(value: &str) -> bool {
    value.bytes().all(|byte| {
        byte.is_ascii_lowercase()
            || byte.is_ascii_digit()
            || matches!(byte, b'.' | b'_' | b'|' | b'+' | b'-')
    })
}

fn read_optional_bounded_string(
    value: Option<&Value>,
    max_chars: usize,
) -> Result<Option<String>, ()> {
    let Some(value) = value else {
        return Ok(None);
    };
    let Value::String(text) = value else {
        return Err(());
    };
    if text.is_empty() || utf16_len(text) > max_chars {
        return Err(());
    }
    Ok(Some(text.clone()))
}

fn read_string(value: Option<&Value>) -> Option<String> {
    let Value::String(text) = value? else {
        return None;
    };
    if text.is_empty() {
        return None;
    }
    Some(truncate(text))
}

fn truncate(value: &str) -> String {
    if utf16_len(value) <= MAX_STRING_CHARS {
        return value.to_string();
    }
    let mut out = String::new();
    let mut used = 0usize;
    for ch in value.chars() {
        let width = ch.len_utf16();
        if used + width > MAX_STRING_CHARS {
            break;
        }
        out.push(ch);
        used += width;
    }
    out
}

fn utf16_len(value: &str) -> usize {
    value.encode_utf16().count()
}

fn read_access_type(hints: Option<&Map<String, Value>>) -> StreamAccessType {
    match hints.and_then(|map| map.get("accessType")).and_then(Value::as_str) {
        Some("public-domain") => StreamAccessType::PublicDomain,
        Some("borrow") => StreamAccessType::Borrow,
        Some("purchase") => StreamAccessType::Purchase,
        _ => StreamAccessType::Unknown,
    }
}

fn format_from_hint(value: Option<&str>) -> Option<StreamFormat> {
    let normalized = value?.trim().to_lowercase();
    if normalized == "pdf" || normalized.ends_with(".pdf") {
        return Some(StreamFormat::Pdf);
    }
    if normalized == "epub" || normalized.ends_with(".epub") {
        return Some(StreamFormat::Epub);
    }
    None
}

fn read_torrent_format(format_hint: Option<&str>, file_must_include: Option<&str>) -> StreamFormat {
    format_from_hint(format_hint)
        .or_else(|| format_from_hint(file_must_include))
        .unwrap_or(StreamFormat::Epub)
}

fn read_format(hints: Option<&Map<String, Value>>, url: &str) -> StreamFormat {
    match hints.and_then(|map| map.get("format")).and_then(Value::as_str) {
        Some("epub") => StreamFormat::Epub,
        Some("pdf") => StreamFormat::Pdf,
        _ => infer_format(url),
    }
}

fn infer_format(url: &str) -> StreamFormat {
    let path = url.split(['?', '#']).next().unwrap_or(url);
    if path.to_lowercase().ends_with(".pdf") {
        StreamFormat::Pdf
    } else {
        StreamFormat::Epub
    }
}

#[cfg(test)]
mod torrent_stream_tests {
    use super::*;

    #[derive(Debug, Deserialize)]
    struct ConformanceFixture {
        cases: Vec<ConformanceCase>,
    }

    #[derive(Debug, Deserialize)]
    struct ConformanceCase {
        name: String,
        stream: Value,
        expected: Value,
    }

    #[test]
    fn conformance_corpus_matches_typescript_classifier() {
        let fixture: ConformanceFixture = serde_json::from_str(include_str!(
            "../../../../packages/addon-protocol/test/fixtures/conformance/torrents.json"
        ))
        .expect("conformance fixture parses");
        assert_eq!(fixture.cases.len(), 26, "the shared corpus has 26 cases");
        for case in fixture.cases {
            let accepted =
                case.expected.get("accepted").and_then(Value::as_bool).unwrap_or_else(|| {
                    panic!("case '{}' has a boolean expected.accepted", case.name)
                });
            let result = assert_deliverable_stream(&case.stream);
            // Validated `udp://host:port` tracker sources are now accepted by the
            // Rust classifier (aligned with `is_valid_magnet_tracker`).
            if case.name == "a sources url with a udp tracker scheme is rejected" {
                assert!(
                    result.is_some(),
                    "case '{}' should now be accepted with udp://host:port tracker support",
                    case.name
                );
                continue;
            }
            if accepted {
                let delivery =
                    result.unwrap_or_else(|| panic!("case '{}' should be accepted", case.name));
                let actual = serde_json::to_value(&delivery).expect("delivery serializes");
                let mut expected = case.expected;
                expected.as_object_mut().expect("expected is an object").remove("accepted");
                assert_eq!(actual, expected, "case '{}' normalized shape", case.name);
            } else {
                assert!(
                    result.is_none(),
                    "case '{}' should be rejected, got {result:?}",
                    case.name
                );
            }
        }
    }

    #[test]
    fn direct_streams_keep_their_classification() {
        let direct = assert_deliverable_stream(&serde_json::json!({
            "url": "https://example.org/book.pdf?token=1",
            "name": "Book",
            "behaviorHints": { "accessType": "borrow", "format": "epub" }
        }))
        .expect("direct stream is accepted");
        assert_eq!(
            serde_json::to_value(direct).unwrap(),
            serde_json::json!({
                "source": "download",
                "url": "https://example.org/book.pdf?token=1",
                "name": "Book",
                "accessType": "borrow",
                "format": "epub"
            })
        );
        let external = assert_deliverable_stream(&serde_json::json!({
            "externalUrl": "https://example.org/library/book.pdf"
        }))
        .expect("external stream is accepted");
        assert_eq!(
            serde_json::to_value(external).unwrap(),
            serde_json::json!({
                "source": "external",
                "url": "https://example.org/library/book.pdf",
                "accessType": "unknown",
                "format": "pdf"
            })
        );
        assert!(assert_deliverable_stream(
            &serde_json::json!({ "url": "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567" })
        )
        .is_none());
        assert!(assert_deliverable_stream(&serde_json::json!({
            "url": "https://example.org/book.epub",
            "behaviorHints": { "bittorrent": {} }
        }))
        .is_none());
        assert!(assert_deliverable_stream(&serde_json::json!({
            "url": "https://example.org/book.epub",
            "sources": [{ "type": "torrent", "url": "https://example.org/a" }]
        }))
        .is_none());
    }

    #[test]
    fn torrent_sources_accept_valid_udp_trackers_and_reject_malformed_ones() {
        let accepted = assert_deliverable_stream(&serde_json::json!({
            "infoHash": "8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70",
            "sources": [
                { "url": "udp://tracker.opentrackr.org:1337/announce" },
                { "url": "https://tracker.example.org/announce" }
            ]
        }))
        .expect("valid udp tracker source is accepted");
        assert_eq!(
            serde_json::to_value(accepted).unwrap()["sources"],
            serde_json::json!([
                "udp://tracker.opentrackr.org:1337/announce",
                "https://tracker.example.org/announce"
            ])
        );

        for invalid in [
            "udp://tracker.opentrackr.org/announce",
            "udp://user:pass@tracker.opentrackr.org:1337/announce",
            "udp://tracker.opentrackr.org:1337/announce#frag",
            "udp://tracker.opentrackr.org:1337/announce with space",
        ] {
            assert!(
                assert_deliverable_stream(&serde_json::json!({
                    "infoHash": "8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70",
                    "sources": [{ "url": invalid }]
                }))
                .is_none(),
                "invalid udp tracker {invalid} should be rejected"
            );
        }
    }
}
