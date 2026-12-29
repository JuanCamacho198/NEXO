//! Save Web Article ("Read Later") service.
//!
//! Fetches a public HTTPS web page with strict SSRF protections (`allow_local = false`
//! always, DNS vetting + address pinning, manual redirects up to 5 hops, no cookie jar,
//! 5 MiB streaming HTML cap, `text/html` / `application/xhtml+xml` content-type validation),
//! extracts readable article content via `dom_smoothie` (Readability), extracts metadata
//! (`og:image`, `twitter:image`, JSON-LD), sanitizes with `ammonia`, and optionally
//! downloads bounded offline images (max 10 MiB total, 2 MiB/image, 25 images, 8 s/image;
//! image failures are non-fatal).

use std::collections::{HashMap, HashSet};
use std::net::{IpAddr, SocketAddr};
use std::time::Duration;

use dom_smoothie::dom_query::Document;
use dom_smoothie::{Config as ReadabilityConfig, Readability};
use futures_util::StreamExt;
use url::Url;

use crate::commands::addon_fetch::{
    classify_host_literal, is_allowed_class, validate_resolved, ADDON_USER_AGENT,
};
use crate::services::epub_packager::{decode_text_bytes, WebArticleImage, WebArticleInput};

pub const ARTICLE_MAX_HTML_BYTES: u64 = 5 * 1024 * 1024;
pub const ARTICLE_MAX_PDF_BYTES: u64 = 50 * 1024 * 1024;
pub const ARTICLE_MAX_TOTAL_IMAGE_BYTES: u64 = 10 * 1024 * 1024;
pub const ARTICLE_MAX_SINGLE_IMAGE_BYTES: u64 = 2 * 1024 * 1024;
pub const ARTICLE_MAX_IMAGES: usize = 25;
pub const ARTICLE_MAX_REDIRECTS: usize = 5;

pub const WEB_ARTICLE_SOURCE_ADDON_PREFIX: &str = "web-article";
pub const WEB_ARTICLE_WORDS_PER_MINUTE: usize = 200;

pub(crate) const HTML_CONNECT_TIMEOUT_SECS: u64 = 10;
pub(crate) const HTML_REQUEST_TIMEOUT_SECS: u64 = 30;
const PDF_REQUEST_TIMEOUT_SECS: u64 = 90;
const IMAGE_CONNECT_TIMEOUT_SECS: u64 = 5;
const IMAGE_REQUEST_TIMEOUT_SECS: u64 = 8;
const MAX_URL_LENGTH: usize = 4096;
const MIN_READABLE_TEXT_CHARS: usize = 80;
const FALLBACK_TRIGGER_TEXT_CHARS: usize = 150;
const MAX_READABILITY_ELEMENTS: usize = 100_000;

pub const ERR_INVALID_URL: &str = "ARTICLE_INVALID_URL";
pub const ERR_HTTPS_REQUIRED: &str = "ARTICLE_HTTPS_REQUIRED";
pub const ERR_BLOCKED_ADDRESS: &str = "ARTICLE_BLOCKED_ADDRESS";
pub const ERR_TOO_LARGE: &str = "ARTICLE_TOO_LARGE";
pub const ERR_UNSUPPORTED_CONTENT_TYPE: &str = "ARTICLE_UNSUPPORTED_CONTENT_TYPE";
pub const ERR_EMPTY_CONTENT: &str = "ARTICLE_EMPTY_CONTENT";
pub const ERR_NETWORK: &str = "ARTICLE_NETWORK";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WebArticleError {
    pub code: String,
    pub message: String,
}

impl WebArticleError {
    pub fn new(code: impl Into<String>, message: impl Into<String>) -> Self {
        Self { code: code.into(), message: message.into() }
    }

    pub fn http_status(status: u16) -> Self {
        Self::new(format!("ARTICLE_HTTP_{status}"), format!("Remote server returned HTTP {status}"))
    }
}

impl std::fmt::Display for WebArticleError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.message)
    }
}

impl std::error::Error for WebArticleError {}

/// Validate and normalize an article URL before any network I/O.
/// Always enforces `https://` and rejects local/private/metadata addresses (`allow_local = false`).
pub fn validate_article_url(raw: &str) -> Result<Url, WebArticleError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.len() > MAX_URL_LENGTH {
        return Err(WebArticleError::new(ERR_INVALID_URL, "Article URL is empty or too long"));
    }

    let parsed = Url::parse(trimmed)
        .map_err(|_| WebArticleError::new(ERR_INVALID_URL, format!("Invalid URL: {trimmed}")))?;

    if parsed.scheme() != "https" {
        return Err(WebArticleError::new(
            ERR_HTTPS_REQUIRED,
            format!("Article URL must use HTTPS: {trimmed}"),
        ));
    }

    let host = parsed
        .host_str()
        .filter(|h| !h.trim().is_empty())
        .ok_or_else(|| WebArticleError::new(ERR_INVALID_URL, "Article URL has no host"))?;

    if classify_host_literal(host).is_some_and(|class| !is_allowed_class(class, false)) {
        return Err(WebArticleError::new(
            ERR_BLOCKED_ADDRESS,
            format!("Blocked non-public address: {host}"),
        ));
    }

    Ok(parsed)
}

/// Resolve a redirect `Location` against `current_url` with `allow_local = false`.
pub fn resolve_article_redirect(current: &Url, location: &str) -> Result<Url, WebArticleError> {
    let joined = current.join(location).map_err(|err| {
        WebArticleError::new(ERR_NETWORK, format!("Invalid redirect location: {err}"))
    })?;
    validate_article_url(joined.as_str())
}

/// Check that a `Content-Type` header declares HTML or XHTML.
pub fn validate_html_content_type(content_type: Option<&str>) -> Result<(), WebArticleError> {
    let Some(raw) = content_type else {
        return Err(WebArticleError::new(
            ERR_UNSUPPORTED_CONTENT_TYPE,
            "Response did not include a Content-Type header",
        ));
    };
    let media_type = raw.split(';').next().unwrap_or("").trim().to_ascii_lowercase();
    if media_type == "text/html"
        || media_type == "application/xhtml+xml"
        || media_type == "application/xhtml"
    {
        Ok(())
    } else {
        Err(WebArticleError::new(
            ERR_UNSUPPORTED_CONTENT_TYPE,
            format!("Unsupported Content-Type: {media_type}"),
        ))
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WebResourceKind {
    Html,
    Pdf,
}

/// Returns true when the byte buffer begins with a PDF `%PDF-` signature
/// (tolerating optional leading UTF-8 BOM or ASCII whitespace per common PDF files).
pub fn looks_like_pdf_bytes(bytes: &[u8]) -> bool {
    let trimmed = bytes.strip_prefix(&[0xEF, 0xBB, 0xBF]).unwrap_or(bytes);
    let start = trimmed
        .iter()
        .position(|b| !matches!(b, b' ' | b'\t' | b'\r' | b'\n' | 0x0C))
        .unwrap_or(trimmed.len());
    trimmed[start..].starts_with(b"%PDF-")
}

/// Classify a fetched web resource as HTML or direct PDF using `Content-Type`
/// and/or leading `%PDF-` magic bytes.
pub fn classify_web_resource_content_type(
    content_type: Option<&str>,
    sniffed_prefix: &[u8],
) -> Result<WebResourceKind, WebArticleError> {
    let media_type =
        content_type.map(|raw| raw.split(';').next().unwrap_or("").trim().to_ascii_lowercase());

    match media_type.as_deref() {
        Some("application/pdf" | "application/x-pdf") => Ok(WebResourceKind::Pdf),
        Some("text/html" | "application/xhtml+xml" | "application/xhtml") => {
            if looks_like_pdf_bytes(sniffed_prefix) {
                Ok(WebResourceKind::Pdf)
            } else {
                Ok(WebResourceKind::Html)
            }
        }
        Some("application/octet-stream" | "binary/octet-stream") | None => {
            if looks_like_pdf_bytes(sniffed_prefix) {
                Ok(WebResourceKind::Pdf)
            } else {
                Err(WebArticleError::new(
                    ERR_UNSUPPORTED_CONTENT_TYPE,
                    format!(
                        "Unsupported Content-Type: {}",
                        media_type.as_deref().unwrap_or("missing")
                    ),
                ))
            }
        }
        Some(other) => {
            if looks_like_pdf_bytes(sniffed_prefix) {
                Ok(WebResourceKind::Pdf)
            } else {
                Err(WebArticleError::new(
                    ERR_UNSUPPORTED_CONTENT_TYPE,
                    format!("Unsupported Content-Type: {other}"),
                ))
            }
        }
    }
}

/// Count whitespace-delimited words in plain text.
pub fn count_words(text: &str) -> usize {
    text.split_whitespace().count()
}

/// Estimate reading time in minutes at ~200 words/min (minimum 1 min for non-empty text).
pub fn estimate_read_minutes_from_words(word_count: usize) -> Option<i32> {
    if word_count == 0 {
        return None;
    }
    let mins = word_count.div_ceil(WEB_ARTICLE_WORDS_PER_MINUTE).max(1);
    Some(mins.min(i32::MAX as usize) as i32)
}

/// Encode web-article provenance + optional estimated reading minutes into the
/// existing `books.source_addon_id` column (`"web-article"` or `"web-article:<mins>"`).
pub fn encode_web_article_source_addon_id(estimated_read_minutes: Option<i32>) -> String {
    match estimated_read_minutes {
        Some(mins) if mins > 0 => format!("{WEB_ARTICLE_SOURCE_ADDON_PREFIX}:{mins}"),
        _ => WEB_ARTICLE_SOURCE_ADDON_PREFIX.to_string(),
    }
}

/// Decode web-article `(source_url, estimated_read_minutes)` from persisted
/// `(source_addon_id, source_item_id)` columns without any schema migration.
pub fn decode_web_article_meta(
    source_addon_id: Option<&str>,
    source_item_id: Option<&str>,
) -> (Option<String>, Option<i32>) {
    let Some(addon_id) = source_addon_id.map(str::trim) else {
        return (None, None);
    };
    let is_web_article = addon_id == WEB_ARTICLE_SOURCE_ADDON_PREFIX
        || addon_id.starts_with(&format!("{WEB_ARTICLE_SOURCE_ADDON_PREFIX}:"));
    if !is_web_article {
        return (None, None);
    }

    let estimated_minutes = addon_id
        .strip_prefix(&format!("{WEB_ARTICLE_SOURCE_ADDON_PREFIX}:"))
        .and_then(|raw| raw.parse::<i32>().ok())
        .filter(|&mins| mins > 0);

    let source_url = source_item_id
        .map(str::trim)
        .filter(|raw| !raw.is_empty())
        .and_then(|raw| Url::parse(raw).ok())
        .filter(|parsed| parsed.scheme() == "https")
        .map(|parsed| parsed.to_string());

    (source_url, estimated_minutes)
}

/// Enforce the streaming byte cap as chunks arrive without buffering past `max_bytes`.
pub fn push_bounded_chunk(
    buf: &mut Vec<u8>,
    max_bytes: u64,
    chunk: &[u8],
) -> Result<(), WebArticleError> {
    let projected = (buf.len() as u64).saturating_add(chunk.len() as u64);
    if projected > max_bytes {
        return Err(WebArticleError::new(
            ERR_TOO_LARGE,
            format!("Response exceeds maximum allowed size of {max_bytes} bytes"),
        ));
    }
    buf.extend_from_slice(chunk);
    Ok(())
}

/// Vet a parsed URL via `addon_fetch`'s strict SSRF rules (`allow_local = false` always).
/// Returns `Some((domain, pinned_addrs))` for domains that require DNS pinning,
/// or `None` for already-vetted literal public IP addresses.
async fn vet_article_target(
    parsed: &Url,
) -> Result<Option<(String, Vec<SocketAddr>)>, WebArticleError> {
    let port = parsed.port_or_known_default().unwrap_or(443);
    let Some(host) = parsed.host() else {
        return Err(WebArticleError::new(ERR_INVALID_URL, "URL has no host"));
    };

    match host {
        url::Host::Ipv4(ip) => {
            let addr = SocketAddr::new(IpAddr::V4(ip), port);
            validate_resolved(&ip.to_string(), &[addr], false)
                .map_err(|err| WebArticleError::new(ERR_BLOCKED_ADDRESS, err.detail))?;
            Ok(None)
        }
        url::Host::Ipv6(ip) => {
            let addr = SocketAddr::new(IpAddr::V6(ip), port);
            validate_resolved(&ip.to_string(), &[addr], false)
                .map_err(|err| WebArticleError::new(ERR_BLOCKED_ADDRESS, err.detail))?;
            Ok(None)
        }
        url::Host::Domain(domain) => {
            if classify_host_literal(domain).is_some_and(|class| !is_allowed_class(class, false)) {
                return Err(WebArticleError::new(
                    ERR_BLOCKED_ADDRESS,
                    format!("Blocked non-public address: {domain}"),
                ));
            }
            let lookup_name = domain.to_string();
            let resolved = tauri::async_runtime::spawn_blocking(move || {
                use std::net::ToSocketAddrs;
                (lookup_name.as_str(), port)
                    .to_socket_addrs()
                    .map(|iter| iter.collect::<Vec<SocketAddr>>())
            })
            .await
            .map_err(|err| WebArticleError::new(ERR_NETWORK, format!("DNS task failed: {err}")))?
            .map_err(|err| {
                WebArticleError::new(ERR_NETWORK, format!("DNS lookup failed for {domain}: {err}"))
            })?;

            validate_resolved(domain, &resolved, false)
                .map_err(|err| WebArticleError::new(ERR_BLOCKED_ADDRESS, err.detail))?;
            Ok(Some((domain.to_string(), resolved)))
        }
    }
}

fn build_hop_client(
    pinned: Option<(String, Vec<SocketAddr>)>,
    connect_timeout_secs: u64,
    request_timeout_secs: u64,
) -> Result<reqwest::Client, WebArticleError> {
    // Deliberately NO cookie store and NO automatic redirects.
    let mut builder = reqwest::Client::builder()
        .redirect(reqwest::redirect::Policy::none())
        .user_agent(ADDON_USER_AGENT)
        .connect_timeout(Duration::from_secs(connect_timeout_secs))
        .timeout(Duration::from_secs(request_timeout_secs));
    if let Some((host, addrs)) = pinned {
        builder = builder.resolve_to_addrs(&host, &addrs);
    }
    builder.build().map_err(|err| {
        WebArticleError::new(ERR_NETWORK, format!("HTTP client build failed: {err}"))
    })
}

pub(crate) struct FetchedPayload {
    pub(crate) final_url: Url,
    pub(crate) content_type: Option<String>,
    pub(crate) bytes: Vec<u8>,
}

pub(crate) async fn fetch_guarded_bytes(
    initial_url: &str,
    accept_header: &str,
    max_bytes: u64,
    connect_timeout_secs: u64,
    request_timeout_secs: u64,
    require_html_content_type: bool,
) -> Result<FetchedPayload, WebArticleError> {
    let mut current = validate_article_url(initial_url)?;
    let mut redirects_followed = 0usize;

    loop {
        let pinned = vet_article_target(&current).await?;
        let client = build_hop_client(pinned, connect_timeout_secs, request_timeout_secs)?;

        let response = client
            .get(current.as_str())
            .header(reqwest::header::ACCEPT, accept_header)
            .send()
            .await
            .map_err(|err| WebArticleError::new(ERR_NETWORK, format!("Request failed: {err}")))?;

        let status = response.status();
        if matches!(status.as_u16(), 301 | 302 | 303 | 307 | 308) {
            if redirects_followed >= ARTICLE_MAX_REDIRECTS {
                return Err(WebArticleError::new(ERR_NETWORK, "Too many redirects"));
            }
            let location = response
                .headers()
                .get(reqwest::header::LOCATION)
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| {
                    WebArticleError::new(ERR_NETWORK, "Redirect response missing Location header")
                })?;
            current = resolve_article_redirect(&current, location)?;
            redirects_followed += 1;
            continue;
        }

        if !status.is_success() {
            return Err(WebArticleError::http_status(status.as_u16()));
        }

        let content_type = response
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .map(str::to_string);

        if require_html_content_type {
            validate_html_content_type(content_type.as_deref())?;
        }

        if let Some(declared_len) = response.content_length() {
            if declared_len > max_bytes {
                return Err(WebArticleError::new(
                    ERR_TOO_LARGE,
                    format!("Declared content length {declared_len} exceeds {max_bytes} bytes"),
                ));
            }
        }

        let mut bytes = Vec::new();
        let mut stream = response.bytes_stream();
        while let Some(chunk) = stream.next().await {
            let chunk = chunk.map_err(|err| {
                WebArticleError::new(ERR_NETWORK, format!("Stream failed: {err}"))
            })?;
            push_bounded_chunk(&mut bytes, max_bytes, &chunk)?;
        }

        return Ok(FetchedPayload { final_url: current, content_type, bytes });
    }
}

struct FetchedWebResourcePayload {
    final_url: Url,
    kind: WebResourceKind,
    bytes: Vec<u8>,
}

async fn fetch_guarded_article_or_pdf(
    initial_url: &str,
) -> Result<FetchedWebResourcePayload, WebArticleError> {
    let mut current = validate_article_url(initial_url)?;
    let mut redirects_followed = 0usize;

    loop {
        let pinned = vet_article_target(&current).await?;
        let client = build_hop_client(pinned, HTML_CONNECT_TIMEOUT_SECS, PDF_REQUEST_TIMEOUT_SECS)?;

        let response = client
            .get(current.as_str())
            .header(
                reqwest::header::ACCEPT,
                "text/html,application/xhtml+xml;q=0.9,application/pdf;q=0.8,*/*;q=0.1",
            )
            .send()
            .await
            .map_err(|err| WebArticleError::new(ERR_NETWORK, format!("Request failed: {err}")))?;

        let status = response.status();
        if matches!(status.as_u16(), 301 | 302 | 303 | 307 | 308) {
            if redirects_followed >= ARTICLE_MAX_REDIRECTS {
                return Err(WebArticleError::new(ERR_NETWORK, "Too many redirects"));
            }
            let location = response
                .headers()
                .get(reqwest::header::LOCATION)
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| {
                    WebArticleError::new(ERR_NETWORK, "Redirect response missing Location header")
                })?;
            current = resolve_article_redirect(&current, location)?;
            redirects_followed += 1;
            continue;
        }

        if !status.is_success() {
            return Err(WebArticleError::http_status(status.as_u16()));
        }

        let content_type = response
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .map(str::to_string);

        let media_type = content_type
            .as_deref()
            .map(|raw| raw.split(';').next().unwrap_or("").trim().to_ascii_lowercase());

        // Pre-validate declared Content-Type before streaming body bytes.
        let mut resolved_kind: Option<WebResourceKind> = match media_type.as_deref() {
            Some("application/pdf" | "application/x-pdf") => Some(WebResourceKind::Pdf),
            Some("text/html" | "application/xhtml+xml" | "application/xhtml") => {
                Some(WebResourceKind::Html)
            }
            // Allow sniffing first chunk for `%PDF-` magic bytes on generic/missing headers.
            Some("application/octet-stream" | "binary/octet-stream") | None => None,
            Some(other) => {
                return Err(WebArticleError::new(
                    ERR_UNSUPPORTED_CONTENT_TYPE,
                    format!("Unsupported Content-Type: {other}"),
                ));
            }
        };

        let initial_cap = match resolved_kind {
            Some(WebResourceKind::Html) => ARTICLE_MAX_HTML_BYTES,
            Some(WebResourceKind::Pdf) | None => ARTICLE_MAX_PDF_BYTES,
        };

        if let Some(declared_len) = response.content_length() {
            if declared_len > initial_cap {
                return Err(WebArticleError::new(
                    ERR_TOO_LARGE,
                    format!("Declared content length {declared_len} exceeds {initial_cap} bytes"),
                ));
            }
        }

        let mut bytes = Vec::new();
        let mut stream = response.bytes_stream();
        while let Some(chunk) = stream.next().await {
            let chunk = chunk.map_err(|err| {
                WebArticleError::new(ERR_NETWORK, format!("Stream failed: {err}"))
            })?;
            let current_cap = match resolved_kind {
                Some(WebResourceKind::Html) => ARTICLE_MAX_HTML_BYTES,
                Some(WebResourceKind::Pdf) | None => ARTICLE_MAX_PDF_BYTES,
            };
            push_bounded_chunk(&mut bytes, current_cap, &chunk)?;

            if resolved_kind.is_none() && bytes.len() >= 8 {
                let kind = classify_web_resource_content_type(content_type.as_deref(), &bytes)?;
                resolved_kind = Some(kind);
                if kind == WebResourceKind::Html && bytes.len() as u64 > ARTICLE_MAX_HTML_BYTES {
                    return Err(WebArticleError::new(
                        ERR_TOO_LARGE,
                        format!(
                            "Response exceeds maximum allowed size of {ARTICLE_MAX_HTML_BYTES} bytes"
                        ),
                    ));
                }
            }
        }

        let final_kind = match resolved_kind {
            Some(kind) => kind,
            None => classify_web_resource_content_type(content_type.as_deref(), &bytes)?,
        };

        if final_kind == WebResourceKind::Pdf && !looks_like_pdf_bytes(&bytes) {
            return Err(WebArticleError::new(
                ERR_UNSUPPORTED_CONTENT_TYPE,
                "Response declared PDF content type but payload is not a valid PDF document",
            ));
        }

        return Ok(FetchedWebResourcePayload { final_url: current, kind: final_kind, bytes });
    }
}

#[derive(Debug, Default, Clone)]
struct SupplementalMeta {
    cover_image_url: Option<String>,
    author: Option<String>,
    title: Option<String>,
    description: Option<String>,
    site_name: Option<String>,
    published_time: Option<String>,
    language: Option<String>,
    article_body: Option<String>,
}

fn json_ld_type_is_article(val: &serde_json::Value) -> bool {
    match val {
        serde_json::Value::String(s) => {
            let short = s.rsplit('/').next().unwrap_or(s).trim().to_ascii_lowercase();
            matches!(
                short.as_str(),
                "article"
                    | "newsarticle"
                    | "blogposting"
                    | "techarticle"
                    | "scholarlyarticle"
                    | "reportagenewsarticle"
                    | "analysisnewsarticle"
                    | "opinionnewsarticle"
                    | "reviewnewsarticle"
                    | "liveblogposting"
                    | "socialmediaposting"
            )
        }
        serde_json::Value::Array(items) => items.iter().any(json_ld_type_is_article),
        _ => false,
    }
}

fn normalized_text_len(text: &str) -> usize {
    let mut count = 0usize;
    let mut in_ws = true;
    for ch in text.chars() {
        if ch.is_whitespace() {
            if !in_ws {
                count += 1;
                in_ws = true;
            }
        } else {
            count += 1;
            in_ws = false;
        }
    }
    if in_ws && count > 0 {
        count - 1
    } else {
        count
    }
}

fn escape_html_text(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for ch in raw.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            other => out.push(other),
        }
    }
    out
}

fn article_body_to_html(body: &str) -> String {
    let trimmed = body.trim();
    let lower = trimmed.to_ascii_lowercase();
    if lower.contains("<p") || lower.contains("<div") || lower.contains("<br") {
        return trimmed.to_string();
    }

    let normalized = trimmed.replace("\r\n", "\n").replace('\r', "\n");
    let paragraphs: Vec<String> = if normalized.contains("\n\n") {
        normalized
            .split("\n\n")
            .map(|p| {
                p.lines().map(str::trim).filter(|l| !l.is_empty()).collect::<Vec<_>>().join(" ")
            })
            .filter(|p| !p.is_empty())
            .map(|p| format!("<p>{}</p>", escape_html_text(&p)))
            .collect()
    } else {
        normalized
            .lines()
            .map(str::trim)
            .filter(|l| !l.is_empty())
            .map(|p| format!("<p>{}</p>", escape_html_text(p)))
            .collect()
    };

    if paragraphs.is_empty() {
        format!("<p>{}</p>", escape_html_text(trimmed))
    } else {
        paragraphs.join("\n")
    }
}

/// Extract an SSRF-validated HTTPS `<link rel="amphtml" href="...">` URL from HTML,
/// returning `None` if absent, invalid, non-HTTPS, private/local, or equal to `base`.
pub fn extract_amphtml_url(raw_html: &str, base: &Url) -> Option<Url> {
    let doc = Document::from(raw_html);
    for node in doc.select("link[rel][href]").iter() {
        let Some(rel) = node.attr("rel") else {
            continue;
        };
        let is_amp = rel.split_whitespace().any(|token| token.eq_ignore_ascii_case("amphtml"));
        if !is_amp {
            continue;
        }
        let Some(href) = node.attr("href") else {
            continue;
        };
        let trimmed = href.trim();
        if trimmed.is_empty() {
            continue;
        }
        let Ok(joined) = base.join(trimmed) else {
            continue;
        };
        let Ok(validated) = validate_article_url(joined.as_str()) else {
            continue;
        };
        if validated.as_str() != base.as_str() {
            return Some(validated);
        }
    }
    None
}

fn resolve_optional_url(base: &Url, candidate: &str) -> Option<String> {
    let trimmed = candidate.trim();
    if trimmed.is_empty() {
        return None;
    }
    let joined = base.join(trimmed).ok()?;
    if joined.scheme() == "https" {
        Some(joined.to_string())
    } else {
        None
    }
}

fn json_ld_string(val: &serde_json::Value) -> Option<String> {
    match val {
        serde_json::Value::String(s) => {
            let trimmed = s.trim();
            if trimmed.is_empty() {
                None
            } else {
                Some(trimmed.to_string())
            }
        }
        serde_json::Value::Object(map) => {
            map.get("url").or_else(|| map.get("name")).and_then(json_ld_string)
        }
        serde_json::Value::Array(items) => items.iter().find_map(json_ld_string),
        _ => None,
    }
}

fn inspect_json_ld_value(value: &serde_json::Value, base: &Url, meta: &mut SupplementalMeta) {
    match value {
        serde_json::Value::Array(items) => {
            for item in items {
                inspect_json_ld_value(item, base, meta);
            }
        }
        serde_json::Value::Object(map) => {
            if let Some(graph) = map.get("@graph") {
                inspect_json_ld_value(graph, base, meta);
            }
            if meta.cover_image_url.is_none() {
                if let Some(img) = map.get("image").and_then(json_ld_string) {
                    meta.cover_image_url = resolve_optional_url(base, &img);
                }
            }
            if meta.author.is_none() {
                if let Some(author) = map.get("author").and_then(json_ld_string) {
                    meta.author = Some(author);
                }
            }
            if meta.title.is_none() {
                if let Some(headline) =
                    map.get("headline").or_else(|| map.get("name")).and_then(json_ld_string)
                {
                    meta.title = Some(headline);
                }
            }
            if meta.description.is_none() {
                if let Some(desc) = map.get("description").and_then(json_ld_string) {
                    meta.description = Some(desc);
                }
            }
            if meta.published_time.is_none() {
                if let Some(date) = map.get("datePublished").and_then(json_ld_string) {
                    meta.published_time = Some(date);
                }
            }
            if meta.language.is_none() {
                if let Some(lang) = map.get("inLanguage").and_then(json_ld_string) {
                    meta.language = Some(lang);
                }
            }
            if meta.site_name.is_none() {
                if let Some(pub_name) = map.get("publisher").and_then(json_ld_string) {
                    meta.site_name = Some(pub_name);
                }
            }
            if map.get("@type").is_some_and(json_ld_type_is_article) {
                if let Some(body) = map.get("articleBody").and_then(json_ld_string) {
                    let is_longer = meta
                        .article_body
                        .as_deref()
                        .is_none_or(|prev| normalized_text_len(&body) > normalized_text_len(prev));
                    if is_longer {
                        meta.article_body = Some(body);
                    }
                }
            }
        }
        _ => {}
    }
}

fn extract_supplemental_metadata(html: &str, base: &Url) -> SupplementalMeta {
    let doc = Document::from(html);
    let mut meta = SupplementalMeta::default();

    // Extract OpenGraph, Twitter Card, and standard <meta> tags.
    for node in doc.select("meta").iter() {
        let Some(content_attr) = node.attr("content") else {
            continue;
        };
        let content = content_attr.trim();
        if content.is_empty() {
            continue;
        }
        let prop = node
            .attr("property")
            .or_else(|| node.attr("name"))
            .map(|v| v.trim().to_ascii_lowercase());
        let Some(key) = prop else {
            continue;
        };
        match key.as_str() {
            "og:image:secure_url" | "og:image" | "twitter:image" | "twitter:image:src"
                if meta.cover_image_url.is_none() =>
            {
                meta.cover_image_url = resolve_optional_url(base, content);
            }
            "og:site_name" if meta.site_name.is_none() => {
                meta.site_name = Some(content.to_string());
            }
            "author" | "article:author" if meta.author.is_none() => {
                meta.author = Some(content.to_string());
            }
            "description" | "og:description" | "twitter:description"
                if meta.description.is_none() =>
            {
                meta.description = Some(content.to_string());
            }
            "article:published_time" if meta.published_time.is_none() => {
                meta.published_time = Some(content.to_string());
            }
            _ => {}
        }
    }

    // Parse JSON-LD <script type="application/ld+json"> blocks.
    for script in doc.select("script[type='application/ld+json']").iter() {
        let raw_json = script.text();
        let trimmed = raw_json.trim();
        if trimmed.is_empty() {
            continue;
        }
        if let Ok(parsed) = serde_json::from_str::<serde_json::Value>(trimmed) {
            inspect_json_ld_value(&parsed, base, &mut meta);
        }
    }

    if meta.title.is_none() {
        let doc_title = doc.select("title").text();
        let trimmed = doc_title.trim();
        if !trimmed.is_empty() {
            meta.title = Some(trimmed.to_string());
        }
    }

    if meta.language.is_none() {
        if let Some(lang) = doc.select("html").attr("lang") {
            let trimmed = lang.trim();
            if !trimmed.is_empty() {
                meta.language = Some(trimmed.to_string());
            }
        }
    }

    meta
}

/// Sanitize extracted article HTML with `ammonia` for safe EPUB 3 embedding.
pub fn sanitize_article_html(raw_html: &str) -> String {
    ammonia::Builder::default()
        .add_generic_attributes(["id", "class", "lang", "dir"])
        .add_url_schemes(["data"])
        .clean(raw_html)
        .to_string()
}

/// Intermediate extracted article before downloading remote images.
#[derive(Debug, Clone)]
pub struct ExtractedWebArticle {
    pub source_url: String,
    pub title: String,
    pub author: Option<String>,
    pub site_name: Option<String>,
    pub language: Option<String>,
    pub description: Option<String>,
    pub published_time: Option<String>,
    pub sanitized_html: String,
    pub text_len: usize,
    pub word_count: usize,
    pub estimated_read_minutes: Option<i32>,
    pub cover_image_url: Option<String>,
    pub inline_image_urls: Vec<String>,
}

fn collect_inline_image_urls(sanitized_html: &str, source_url: &Url) -> Vec<String> {
    let content_doc = Document::from(sanitized_html);
    let mut seen_urls = HashSet::new();
    let mut inline_image_urls = Vec::new();
    for img in content_doc.select("img[src]").iter() {
        if inline_image_urls.len() >= ARTICLE_MAX_IMAGES {
            break;
        }
        let Some(raw_src) = img.attr("src") else {
            continue;
        };
        let src = raw_src.trim();
        if src.is_empty() || src.to_ascii_lowercase().starts_with("data:") {
            continue;
        }
        if let Some(resolved) = resolve_optional_url(source_url, src) {
            if seen_urls.insert(resolved.clone()) {
                inline_image_urls.push(resolved);
            }
        }
    }
    inline_image_urls
}

fn build_json_ld_fallback_article(
    supplemental: SupplementalMeta,
    source_url: &Url,
) -> Option<ExtractedWebArticle> {
    let body = supplemental.article_body?;
    let plain_len = normalized_text_len(&body);
    if plain_len < MIN_READABLE_TEXT_CHARS {
        return None;
    }

    let raw_html = article_body_to_html(&body);
    let sanitized_html = sanitize_article_html(&raw_html);
    let plain_text = Document::from(sanitized_html.as_str()).select("body").text();
    let word_count = count_words(if plain_text.trim().is_empty() { &body } else { &plain_text });
    let estimated_read_minutes = estimate_read_minutes_from_words(word_count);
    let inline_image_urls = collect_inline_image_urls(&sanitized_html, source_url);

    let title = supplemental
        .title
        .filter(|t| !t.trim().is_empty())
        .unwrap_or_else(|| source_url.host_str().unwrap_or("Untitled Article").to_string());

    let site_name = supplemental
        .site_name
        .filter(|s| !s.trim().is_empty())
        .or_else(|| source_url.host_str().map(str::to_string));

    Some(ExtractedWebArticle {
        source_url: source_url.to_string(),
        title,
        author: supplemental.author,
        site_name,
        language: supplemental.language,
        description: supplemental.description,
        published_time: supplemental.published_time,
        sanitized_html,
        text_len: plain_len,
        word_count,
        estimated_read_minutes,
        cover_image_url: supplemental.cover_image_url,
        inline_image_urls,
    })
}

/// Extract readable article HTML, metadata, cover candidate, and inline image URLs
/// from raw HTML offline (no network I/O).
///
/// Falls back to JSON-LD `articleBody` (`Article` / `NewsArticle` / `BlogPosting`)
/// when `dom_smoothie` yields empty or `< 150` chars of readable content.
pub fn extract_article_from_html(
    raw_html: &str,
    source_url: &Url,
) -> Result<ExtractedWebArticle, WebArticleError> {
    let supplemental = extract_supplemental_metadata(raw_html, source_url);

    let config = ReadabilityConfig {
        max_elements_to_parse: MAX_READABILITY_ELEMENTS,
        ..ReadabilityConfig::default()
    };
    let mut readability = Readability::new(raw_html, Some(source_url.as_str()), Some(config))
        .map_err(|err| WebArticleError::new(ERR_INVALID_URL, err.to_string()))?;

    let parsed_article = readability.parse().ok();
    let readability_len = parsed_article
        .as_ref()
        .map(|article| normalized_text_len(article.text_content.as_ref()))
        .unwrap_or(0);

    // If Readability yielded empty or < 150 chars, try JSON-LD `articleBody` first.
    if readability_len < FALLBACK_TRIGGER_TEXT_CHARS {
        if let Some(fallback) = build_json_ld_fallback_article(supplemental.clone(), source_url) {
            if fallback.text_len > readability_len {
                return Ok(fallback);
            }
        }
    }

    let Some(article) = parsed_article.filter(|_| readability_len >= MIN_READABLE_TEXT_CHARS)
    else {
        return Err(WebArticleError::new(
            ERR_EMPTY_CONTENT,
            "No readable article content could be extracted from this page",
        ));
    };
    let plain_len = readability_len;

    let sanitized_html = sanitize_article_html(article.content.as_ref());
    let word_count = count_words(article.text_content.as_ref());
    let estimated_read_minutes = estimate_read_minutes_from_words(word_count);
    let inline_image_urls = collect_inline_image_urls(&sanitized_html, source_url);

    let title = {
        let t = article.title.trim();
        if !t.is_empty() {
            t.to_string()
        } else if let Some(st) = supplemental.title {
            st
        } else {
            source_url.host_str().unwrap_or("Untitled Article").to_string()
        }
    };

    let author = article
        .byline
        .as_ref()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(supplemental.author);

    let site_name = article
        .site_name
        .as_ref()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(supplemental.site_name)
        .or_else(|| source_url.host_str().map(str::to_string));

    let language = article
        .lang
        .as_ref()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(supplemental.language);

    let description = article
        .excerpt
        .as_ref()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(supplemental.description);

    let published_time = article
        .published_time
        .as_ref()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(supplemental.published_time);

    let cover_image_url = article
        .image
        .as_deref()
        .and_then(|u| resolve_optional_url(source_url, u))
        .or(supplemental.cover_image_url);

    Ok(ExtractedWebArticle {
        source_url: source_url.to_string(),
        title,
        author,
        site_name,
        language,
        description,
        published_time,
        sanitized_html,
        text_len: plain_len,
        word_count,
        estimated_read_minutes,
        cover_image_url,
        inline_image_urls,
    })
}

/// Extract article from HTML, falling back to fetching `<link rel="amphtml">` via
/// `fetch_amp_html` when primary extraction (Readability + JSON-LD) yields empty or `< 150` chars.
async fn extract_article_with_amp_fallback<F, Fut>(
    raw_html: &str,
    canonical_url: &Url,
    fetch_amp_html: F,
) -> Result<ExtractedWebArticle, WebArticleError>
where
    F: FnOnce(Url) -> Fut,
    Fut: std::future::Future<Output = Result<(Url, String), WebArticleError>>,
{
    match extract_article_from_html(raw_html, canonical_url) {
        Ok(extracted) if extracted.text_len >= FALLBACK_TRIGGER_TEXT_CHARS => Ok(extracted),
        primary_result => {
            let Some(amp_url) = extract_amphtml_url(raw_html, canonical_url) else {
                return primary_result;
            };
            let Ok((final_amp_url, amp_html)) = fetch_amp_html(amp_url).await else {
                return primary_result;
            };
            match extract_article_from_html(&amp_html, &final_amp_url) {
                Ok(mut amp_extracted) => {
                    // Preserve canonical source URL so "Open original source" links to the main page.
                    amp_extracted.source_url = canonical_url.to_string();
                    match primary_result {
                        Ok(primary) if primary.text_len >= amp_extracted.text_len => Ok(primary),
                        _ => Ok(amp_extracted),
                    }
                }
                Err(_) => primary_result,
            }
        }
    }
}

/// Detect supported raster image media type from Content-Type header or magic bytes.
/// Only raster formats (`png`, `jpeg`, `gif`, `webp`) are accepted from untrusted origins.
fn detect_raster_image_type(
    content_type: Option<&str>,
    bytes: &[u8],
) -> Option<(&'static str, &'static str)> {
    // Magic bytes first so mislabeled HTML error pages are never accepted as images.
    if bytes.starts_with(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]) {
        return Some(("image/png", "png"));
    }
    if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        return Some(("image/jpeg", "jpg"));
    }
    if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
        return Some(("image/gif", "gif"));
    }
    if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        return Some(("image/webp", "webp"));
    }

    // Reject if bytes don't match a known raster signature (even if header claimed image/*).
    let _ = content_type;
    None
}

async fn try_download_image(url: &str, max_bytes: u64) -> Option<WebArticleImage> {
    if max_bytes == 0 {
        return None;
    }
    let payload = fetch_guarded_bytes(
        url,
        "image/avif,image/webp,image/png,image/jpeg,image/gif,*/*;q=0.5",
        max_bytes,
        IMAGE_CONNECT_TIMEOUT_SECS,
        IMAGE_REQUEST_TIMEOUT_SECS,
        false,
    )
    .await
    .ok()?;

    let (media_type, ext) =
        detect_raster_image_type(payload.content_type.as_deref(), &payload.bytes)?;

    Some(WebArticleImage {
        original_url: url.to_string(),
        media_type: media_type.to_string(),
        ext: ext.to_string(),
        data: payload.bytes,
    })
}

#[derive(Debug, Clone)]
pub struct DirectPdfArticle {
    pub source_url: String,
    pub title: String,
    pub site_name: Option<String>,
    pub bytes: Vec<u8>,
}

#[derive(Debug, Clone)]
pub enum FetchedWebResource {
    Article { input: Box<WebArticleInput>, word_count: usize, estimated_read_minutes: Option<i32> },
    Pdf(DirectPdfArticle),
}

fn infer_pdf_title_from_url(url: &Url) -> String {
    let segment = url
        .path_segments()
        .and_then(|mut segments| segments.rfind(|s| !s.is_empty()))
        .unwrap_or("");
    let decoded = segment.replace("%20", " ").replace(['_', '-'], " ");
    let trimmed = decoded.trim();
    let without_ext =
        if trimmed.len() > 4 && trimmed[trimmed.len() - 4..].eq_ignore_ascii_case(".pdf") {
            trimmed[..trimmed.len() - 4].trim()
        } else {
            trimmed
        };
    if without_ext.is_empty() {
        url.host_str().unwrap_or("Web PDF").to_string()
    } else {
        without_ext.to_string()
    }
}

async fn download_article_images(
    extracted: &ExtractedWebArticle,
    include_images: bool,
) -> (Vec<WebArticleImage>, Option<WebArticleImage>) {
    let mut downloaded_by_url: HashMap<String, WebArticleImage> = HashMap::new();
    let mut total_image_bytes: u64 = 0;
    let mut cover: Option<WebArticleImage> = None;

    if include_images {
        if let Some(ref cover_url) = extracted.cover_image_url {
            let cap = ARTICLE_MAX_SINGLE_IMAGE_BYTES
                .min(ARTICLE_MAX_TOTAL_IMAGE_BYTES.saturating_sub(total_image_bytes));
            if let Some(img) = try_download_image(cover_url, cap).await {
                total_image_bytes = total_image_bytes.saturating_add(img.data.len() as u64);
                downloaded_by_url.insert(cover_url.clone(), img.clone());
                cover = Some(img);
            }
        }

        let mut downloaded_inline_count = 0usize;
        for img_url in &extracted.inline_image_urls {
            if downloaded_inline_count >= ARTICLE_MAX_IMAGES {
                break;
            }
            if downloaded_by_url.contains_key(img_url) {
                downloaded_inline_count += 1;
                continue;
            }
            let remaining = ARTICLE_MAX_TOTAL_IMAGE_BYTES.saturating_sub(total_image_bytes);
            if remaining == 0 {
                break;
            }
            let cap = remaining.min(ARTICLE_MAX_SINGLE_IMAGE_BYTES);
            if let Some(img) = try_download_image(img_url, cap).await {
                total_image_bytes = total_image_bytes.saturating_add(img.data.len() as u64);
                downloaded_by_url.insert(img_url.clone(), img);
                downloaded_inline_count += 1;
            }
        }
    }

    let images: Vec<WebArticleImage> = extracted
        .inline_image_urls
        .iter()
        .filter_map(|u| downloaded_by_url.get(u).cloned())
        .collect();

    (images, cover)
}

/// Full pipeline: fetch public HTTPS web page or direct `.pdf` URL, extract article
/// (with Readability -> JSON-LD `articleBody` -> `<link rel="amphtml">` fallback),
/// optionally download bounded offline images (non-fatal on failure), and return
/// either an extracted EPUB-ready article or direct PDF bytes.
pub async fn fetch_and_extract_web_resource(
    raw_url: &str,
    include_images: bool,
) -> Result<FetchedWebResource, WebArticleError> {
    let payload = fetch_guarded_article_or_pdf(raw_url).await?;

    if payload.kind == WebResourceKind::Pdf {
        let title = infer_pdf_title_from_url(&payload.final_url);
        let site_name = payload.final_url.host_str().map(str::to_string);
        return Ok(FetchedWebResource::Pdf(DirectPdfArticle {
            source_url: payload.final_url.to_string(),
            title,
            site_name,
            bytes: payload.bytes,
        }));
    }

    let html = decode_text_bytes(&payload.bytes);
    let extracted =
        extract_article_with_amp_fallback(&html, &payload.final_url, |amp_url| async move {
            let amp_payload = fetch_guarded_bytes(
                amp_url.as_str(),
                "text/html,application/xhtml+xml;q=0.9,*/*;q=0.1",
                ARTICLE_MAX_HTML_BYTES,
                HTML_CONNECT_TIMEOUT_SECS,
                HTML_REQUEST_TIMEOUT_SECS,
                true,
            )
            .await?;
            let amp_html = decode_text_bytes(&amp_payload.bytes);
            Ok((amp_payload.final_url, amp_html))
        })
        .await?;

    let (images, cover) = download_article_images(&extracted, include_images).await;
    let word_count = extracted.word_count;
    let estimated_read_minutes = extracted.estimated_read_minutes;

    Ok(FetchedWebResource::Article {
        input: Box::new(WebArticleInput {
            source_url: extracted.source_url,
            title: extracted.title,
            author: extracted.author,
            site_name: extracted.site_name,
            language: extracted.language,
            description: extracted.description,
            published_time: extracted.published_time,
            body_html: extracted.sanitized_html,
            images,
            cover,
        }),
        word_count,
        estimated_read_minutes,
    })
}

/// Full pipeline returning an EPUB-ready `WebArticleInput` (HTML pages only).
pub async fn fetch_and_extract_web_article(
    raw_url: &str,
    include_images: bool,
) -> Result<WebArticleInput, WebArticleError> {
    match fetch_and_extract_web_resource(raw_url, include_images).await? {
        FetchedWebResource::Article { input, .. } => Ok(*input),
        FetchedWebResource::Pdf(_) => Err(WebArticleError::new(
            ERR_UNSUPPORTED_CONTENT_TYPE,
            "Expected an HTML article but received a PDF document",
        )),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::services::epub_packager::{
        package_web_article_to_epub, package_web_article_to_epub_bytes,
    };
    use epub::doc::EpubDoc;
    use std::io::{Cursor, Read};

    // Tiny valid 1x1 PNG (67 bytes).
    const TINY_PNG: &[u8] = &[
        0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44,
        0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1F,
        0x15, 0xC4, 0x89, 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9C, 0x63, 0x00,
        0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4, 0x00, 0x00, 0x00, 0x00, 0x49,
        0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
    ];

    const EDITORIAL_HTML: &str = r#"<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <title>The Craft of Quiet Reading — The Morning Ledger</title>
  <meta property="og:site_name" content="The Morning Ledger" />
  <meta property="og:image" content="https://cdn.example.com/hero.png" />
  <meta name="author" content="Elena Vance" />
  <meta name="description" content="Why long-form reading thrives away from noisy feeds." />
  <meta property="article:published_time" content="2026-04-15T08:00:00Z" />
</head>
<body>
  <header><nav><a href="/">Home</a><a href="/subscribe">Subscribe</a></nav></header>
  <aside class="ad-banner">Buy our newsletter bundle now!</aside>
  <main>
    <article>
      <h1>The Craft of Quiet Reading</h1>
      <p class="byline">By Elena Vance</p>
      <p>Long-form reading demands uninterrupted attention. When an essay is lifted out of infinite feeds and pop-up banners, its cadence becomes immediately legible again.</p>
      <p>Readers who archive essays into a personal library report deeper retention and more thoughtful annotations. Highlighting a passage beside books from the same domain creates unexpected bridges across ideas.</p>
      <blockquote><p>A quiet page is an invitation to think slowly and remember carefully.</p></blockquote>
      <p>Packaging articles into portable EPUB 3 volumes ensures they remain readable offline years later, independent of link rot or redesigns.</p>
      <img src="https://cdn.example.com/inline-diagram.png" alt="Reading room" />
    </article>
  </main>
  <footer>Copyright 2026 The Morning Ledger</footer>
  <script>window.evilTracker = true;</script>
</body>
</html>"#;

    const TECHNICAL_HTML: &str = r#"<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <title>Deterministic EPUB Packaging in Rust</title>
  <meta name="twitter:image" content="/assets/cover.png" />
  <script type="application/ld+json">
  {
    "@context": "https://schema.org",
    "@type": "TechArticle",
    "headline": "Deterministic EPUB Packaging in Rust",
    "author": { "@type": "Person", "name": "Marcus Lin" },
    "datePublished": "2026-03-10",
    "inLanguage": "en",
    "image": "https://tech.example.org/assets/ld-cover.png"
  }
  </script>
</head>
<body>
  <article>
    <h1>Deterministic EPUB Packaging in Rust</h1>
    <p>Building reproducible EPUB 3 archives requires storing the mimetype entry first without compression, followed by container metadata and strictly well-formed XHTML chapters.</p>
    <h2>Streaming Guards</h2>
    <p>Always bound memory consumption while reading untrusted HTTP bodies by counting bytes as chunks stream in rather than trusting Content-Length headers blindly.</p>
    <pre><code>fn push_chunk(buf: &amp;mut Vec&lt;u8&gt;, max: u64, chunk: &amp;[u8]) -&gt; Result&lt;(), Error&gt; {
    if buf.len() as u64 + chunk.len() as u64 &gt; max { return Err(Error::TooLarge); }
    buf.extend_from_slice(chunk);
    Ok(())
}</code></pre>
    <table>
      <thead><tr><th>Limit</th><th>Value</th></tr></thead>
      <tbody><tr><td>HTML max</td><td>5 MiB</td></tr><tr><td>Images total</td><td>10 MiB</td></tr></tbody>
    </table>
    <img src="https://tech.example.org/img/pipeline.png" onerror="alert('xss')" alt="Pipeline" />
    <script>alert('xss')</script>
  </article>
</body>
</html>"#;

    const EMPTY_SPA_HTML: &str = r#"<!DOCTYPE html>
<html lang="en">
<head><title>App</title></head>
<body>
  <div id="root"></div>
  <noscript>Please enable JavaScript to view this app.</noscript>
  <script src="/static/bundle.js"></script>
</body>
</html>"#;

    #[test]
    fn url_validation_enforces_https_and_blocks_ssrf_targets() {
        assert_eq!(validate_article_url("").unwrap_err().code, ERR_INVALID_URL);
        assert_eq!(validate_article_url("not a url").unwrap_err().code, ERR_INVALID_URL);
        assert_eq!(
            validate_article_url("http://example.com/post").unwrap_err().code,
            ERR_HTTPS_REQUIRED
        );
        assert_eq!(
            validate_article_url("file:///etc/passwd").unwrap_err().code,
            ERR_HTTPS_REQUIRED
        );
        assert_eq!(
            validate_article_url("ftp://example.com/a.html").unwrap_err().code,
            ERR_HTTPS_REQUIRED
        );

        for blocked in [
            "https://localhost/article",
            "https://sub.localhost/article",
            "https://127.0.0.1/article",
            "https://10.0.0.1/internal",
            "https://172.16.0.5/internal",
            "https://192.168.1.20/router",
            "https://169.254.169.254/latest/meta-data",
            "https://[::1]/article",
            "https://[fd00:ec2::254]/latest/meta-data",
            "https://[::ffff:127.0.0.1]/article",
            "https://0.0.0.0/article",
            "https://2130706433/article",
        ] {
            let err = validate_article_url(blocked).expect_err(blocked);
            assert_eq!(err.code, ERR_BLOCKED_ADDRESS, "expected blocked for {blocked}");
        }

        assert!(validate_article_url("https://example.com/articles/rust").is_ok());
        assert!(validate_article_url("https://8.8.8.8/article").is_ok());
    }

    #[test]
    fn redirects_recheck_https_and_ssrf_guards() {
        let base = Url::parse("https://example.com/start").unwrap();
        assert_eq!(
            resolve_article_redirect(&base, "http://example.com/downgrade").unwrap_err().code,
            ERR_HTTPS_REQUIRED
        );
        assert_eq!(
            resolve_article_redirect(&base, "https://127.0.0.1/secret").unwrap_err().code,
            ERR_BLOCKED_ADDRESS
        );
        assert_eq!(
            resolve_article_redirect(&base, "https://169.254.169.254/latest/meta-data")
                .unwrap_err()
                .code,
            ERR_BLOCKED_ADDRESS
        );
        assert_eq!(
            resolve_article_redirect(&base, "/final-post").unwrap().as_str(),
            "https://example.com/final-post"
        );
    }

    #[test]
    fn streaming_cap_aborts_when_exceeding_limit() {
        let mut buf = Vec::new();
        push_bounded_chunk(&mut buf, 1024, &[1u8; 600]).unwrap();
        push_bounded_chunk(&mut buf, 1024, &[2u8; 424]).unwrap();
        assert_eq!(buf.len(), 1024);

        let err = push_bounded_chunk(&mut buf, 1024, &[3u8; 1]).unwrap_err();
        assert_eq!(err.code, ERR_TOO_LARGE);
        assert_eq!(buf.len(), 1024, "buffer must not grow past cap");
    }

    #[test]
    fn content_type_validation_accepts_html_and_rejects_others() {
        assert!(validate_html_content_type(Some("text/html")).is_ok());
        assert!(validate_html_content_type(Some("text/html; charset=utf-8")).is_ok());
        assert!(validate_html_content_type(Some("application/xhtml+xml; charset=UTF-8")).is_ok());

        for bad in [None, Some("application/pdf"), Some("application/json"), Some("image/png")] {
            let err = validate_html_content_type(bad).unwrap_err();
            assert_eq!(err.code, ERR_UNSUPPORTED_CONTENT_TYPE, "{bad:?}");
        }
    }

    #[test]
    fn extracts_editorial_fixture_with_og_image_and_strips_scripts() {
        let url = Url::parse("https://ledger.example.com/quiet-reading").unwrap();
        let extracted = extract_article_from_html(EDITORIAL_HTML, &url).unwrap();

        assert!(extracted.title.contains("The Craft of Quiet Reading"));
        assert_eq!(extracted.author.as_deref(), Some("Elena Vance"));
        assert_eq!(extracted.site_name.as_deref(), Some("The Morning Ledger"));
        assert_eq!(extracted.cover_image_url.as_deref(), Some("https://cdn.example.com/hero.png"));
        assert_eq!(
            extracted.inline_image_urls,
            vec!["https://cdn.example.com/inline-diagram.png".to_string()]
        );
        assert!(extracted.sanitized_html.contains("uninterrupted attention"));
        assert!(!extracted.sanitized_html.contains("evilTracker"));
        assert!(!extracted.sanitized_html.contains("<script"));
    }

    #[test]
    fn extracts_technical_fixture_preserves_code_and_tables_and_sanitizes_xss() {
        let url = Url::parse("https://tech.example.org/posts/epub-rust").unwrap();
        let extracted = extract_article_from_html(TECHNICAL_HTML, &url).unwrap();

        assert_eq!(extracted.title, "Deterministic EPUB Packaging in Rust");
        assert_eq!(extracted.author.as_deref(), Some("Marcus Lin"));
        assert_eq!(
            extracted.cover_image_url.as_deref(),
            Some("https://tech.example.org/assets/ld-cover.png")
        );
        assert!(extracted.sanitized_html.contains("<pre>"));
        assert!(extracted.sanitized_html.contains("<table>"));
        assert!(!extracted.sanitized_html.contains("onerror"));
        assert!(!extracted.sanitized_html.contains("alert('xss')"));
    }

    #[test]
    fn resolves_relative_twitter_image_when_json_ld_is_absent() {
        let html = r#"<!DOCTYPE html>
<html lang="en">
<head>
  <title>Relative Cover Test</title>
  <meta name="twitter:image" content="/assets/twitter-cover.png" />
</head>
<body>
  <article>
    <h1>Relative Cover Test</h1>
    <p>This article verifies that relative twitter:image URLs are resolved against the canonical article URL when no og:image or JSON-LD image is present.</p>
  </article>
</body>
</html>"#;
        let url = Url::parse("https://blog.example.org/posts/relative").unwrap();
        let extracted = extract_article_from_html(html, &url).unwrap();
        assert_eq!(
            extracted.cover_image_url.as_deref(),
            Some("https://blog.example.org/assets/twitter-cover.png")
        );
    }

    #[test]
    fn rejects_empty_spa_shell_as_empty_content() {
        let url = Url::parse("https://spa.example.com/app").unwrap();
        let err = extract_article_from_html(EMPTY_SPA_HTML, &url).unwrap_err();
        assert_eq!(err.code, ERR_EMPTY_CONTENT);
    }

    #[test]
    fn packages_web_article_to_valid_epub3_with_dc_source_and_embedded_images() {
        let url = Url::parse("https://ledger.example.com/quiet-reading").unwrap();
        let extracted = extract_article_from_html(EDITORIAL_HTML, &url).unwrap();

        let input = WebArticleInput {
            source_url: extracted.source_url,
            title: extracted.title,
            author: extracted.author,
            site_name: extracted.site_name,
            language: extracted.language,
            description: extracted.description,
            published_time: extracted.published_time,
            body_html: extracted.sanitized_html,
            images: vec![WebArticleImage {
                original_url: "https://cdn.example.com/inline-diagram.png".to_string(),
                media_type: "image/png".to_string(),
                ext: "png".to_string(),
                data: TINY_PNG.to_vec(),
            }],
            cover: Some(WebArticleImage {
                original_url: "https://cdn.example.com/hero.png".to_string(),
                media_type: "image/png".to_string(),
                ext: "png".to_string(),
                data: TINY_PNG.to_vec(),
            }),
        };

        let dir = tempfile::tempdir().unwrap();
        let dest = dir.path().join("quiet-reading.epub");
        let packaged = package_web_article_to_epub(&input, &dest).unwrap();
        assert_eq!(
            packaged.metadata.source_url.as_deref(),
            Some("https://ledger.example.com/quiet-reading")
        );

        // Validate ZIP structure and OPF metadata.
        let file = std::fs::File::open(&dest).unwrap();
        let mut zip = zip::ZipArchive::new(file).unwrap();
        {
            let mut first = zip.by_index(0).unwrap();
            assert_eq!(first.name(), "mimetype");
            assert_eq!(first.compression(), zip::CompressionMethod::Stored);
            let mut mime = Vec::new();
            first.read_to_end(&mut mime).unwrap();
            assert_eq!(mime, b"application/epub+zip");
        }
        let mut opf = String::new();
        zip.by_name("OEBPS/content.opf").unwrap().read_to_string(&mut opf).unwrap();
        assert!(opf.contains(r#"<meta name="nexo:source-format" content="web"/>"#), "{opf}");
        assert!(
            opf.contains("<dc:source>https://ledger.example.com/quiet-reading</dc:source>"),
            "{opf}"
        );
        assert!(opf.contains(r#"href="images/cover.png""#), "{opf}");
        assert!(opf.contains(r#"href="images/img-001.png""#), "{opf}");

        // Validate via `epub::doc::EpubDoc`.
        let mut doc = EpubDoc::new(&dest).expect("epub crate must parse web article EPUB 3");
        assert!(doc.mdata("title").unwrap().value.contains("The Craft of Quiet Reading"));
        let (chapter_xhtml, _) = doc.get_current_str().unwrap();
        assert!(chapter_xhtml.contains("images/img-001.png"), "{chapter_xhtml}");
        assert!(
            !chapter_xhtml.contains("https://cdn.example.com/inline-diagram.png"),
            "remote image URL must be rewritten to local EPUB asset"
        );
    }

    #[test]
    fn packages_web_article_without_images_uses_typographic_web_svg_cover() {
        let url = Url::parse("https://tech.example.org/posts/epub-rust").unwrap();
        let extracted = extract_article_from_html(TECHNICAL_HTML, &url).unwrap();

        let input = WebArticleInput {
            source_url: extracted.source_url,
            title: extracted.title,
            author: extracted.author,
            site_name: extracted.site_name,
            language: extracted.language,
            description: extracted.description,
            published_time: extracted.published_time,
            body_html: extracted.sanitized_html,
            images: Vec::new(),
            cover: None,
        };

        let (bytes, _) = package_web_article_to_epub_bytes(&input).unwrap();
        let mut zip = zip::ZipArchive::new(Cursor::new(&bytes)).unwrap();
        let mut cover_svg = String::new();
        zip.by_name("OEBPS/images/cover.svg")
            .expect("typographic SVG cover must exist")
            .read_to_string(&mut cover_svg)
            .unwrap();
        assert!(cover_svg.contains(">WEB</text>"), "{cover_svg}");

        let mut doc = EpubDoc::from_reader(Cursor::new(&bytes)).expect("valid epub");
        let (chapter_xhtml, _) = doc.get_current_str().unwrap();
        assert!(
            !chapter_xhtml.contains("https://tech.example.org/img/pipeline.png"),
            "unresolved remote <img> must be stripped in text-only offline EPUB"
        );
    }

    #[test]
    fn raster_image_detection_rejects_html_error_pages() {
        assert_eq!(
            detect_raster_image_type(Some("image/png"), TINY_PNG),
            Some(("image/png", "png"))
        );
        assert_eq!(detect_raster_image_type(Some("image/png"), b"<html>404</html>"), None);
        assert_eq!(detect_raster_image_type(Some("image/svg+xml"), b"<svg></svg>"), None);
    }

    #[test]
    fn classifies_direct_pdf_by_content_type_and_magic_bytes() {
        assert_eq!(
            classify_web_resource_content_type(Some("application/pdf"), b"%PDF-1.7\n").unwrap(),
            WebResourceKind::Pdf
        );
        assert_eq!(
            classify_web_resource_content_type(
                Some("application/pdf; charset=binary"),
                b"%PDF-1.4\n"
            )
            .unwrap(),
            WebResourceKind::Pdf
        );
        assert_eq!(
            classify_web_resource_content_type(
                Some("application/octet-stream"),
                b"  \n%PDF-1.5\n..."
            )
            .unwrap(),
            WebResourceKind::Pdf
        );
        assert_eq!(
            classify_web_resource_content_type(None, b"%PDF-2.0\n").unwrap(),
            WebResourceKind::Pdf
        );
        assert_eq!(
            classify_web_resource_content_type(
                Some("text/html; charset=utf-8"),
                b"<!DOCTYPE html>"
            )
            .unwrap(),
            WebResourceKind::Html
        );
        assert_eq!(
            classify_web_resource_content_type(Some("application/json"), b"{}").unwrap_err().code,
            ERR_UNSUPPORTED_CONTENT_TYPE
        );
        assert!(!looks_like_pdf_bytes(b"<html><body>404 Not Found</body></html>"));
        assert!(looks_like_pdf_bytes(b"%PDF-1.7\n%binary"));
    }

    #[test]
    fn falls_back_to_json_ld_article_body_for_spa_pages() {
        let spa_with_json_ld = r#"<!DOCTYPE html>
<html lang="es">
<head>
  <title>Arquitectura de lectores offline</title>
  <script type="application/ld+json">
  {
    "@context": "https://schema.org",
    "@type": "NewsArticle",
    "headline": "Arquitectura de lectores offline",
    "author": { "@type": "Person", "name": "Lucía Méndez" },
    "publisher": { "@type": "Organization", "name": "Revista Bitácora" },
    "datePublished": "2026-05-01T10:00:00Z",
    "articleBody": "Cuando una aplicación moderna renderiza el cuerpo principal mediante JavaScript, el HTML inicial suele contener muy poco texto visible.\n\nSin embargo, muchos medios y blogs estructurados publican el texto íntegro dentro de un bloque JSON-LD con articleBody para indexación y accesibilidad.\n\nAprovechar este respaldo permite guardar artículos completos sin necesidad de ejecutar scripts remotos ni sacrificar seguridad."
  }
  </script>
</head>
<body>
  <div id="root"></div>
  <noscript>Enable JavaScript.</noscript>
</body>
</html>"#;

        let url = Url::parse("https://bitacora.example.com/arquitectura-offline").unwrap();
        let extracted = extract_article_from_html(spa_with_json_ld, &url).unwrap();
        assert_eq!(extracted.title, "Arquitectura de lectores offline");
        assert_eq!(extracted.author.as_deref(), Some("Lucía Méndez"));
        assert_eq!(extracted.site_name.as_deref(), Some("Revista Bitácora"));
        assert!(extracted.sanitized_html.contains("respaldo permite guardar artículos completos"));
        assert!(extracted.word_count >= 40);
        assert_eq!(extracted.estimated_read_minutes, Some(1));
    }

    #[test]
    fn extracts_amphtml_link_and_rejects_unsafe_amp_targets() {
        let base = Url::parse("https://news.example.com/2026/story").unwrap();
        let html_rel = r#"<!DOCTYPE html><html><head>
            <link rel="amphtml" href="/amp/2026/story" />
        </head><body><div id="app"></div></body></html>"#;
        assert_eq!(
            extract_amphtml_url(html_rel, &base).unwrap().as_str(),
            "https://news.example.com/amp/2026/story"
        );

        let html_ssrf = r#"<!DOCTYPE html><html><head>
            <link rel="amphtml" href="https://127.0.0.1/internal-amp" />
        </head><body></body></html>"#;
        assert_eq!(extract_amphtml_url(html_ssrf, &base), None);

        let html_http = r#"<!DOCTYPE html><html><head>
            <link rel="amphtml" href="http://news.example.com/amp/story" />
        </head><body></body></html>"#;
        assert_eq!(extract_amphtml_url(html_http, &base), None);
    }

    #[tokio::test]
    async fn amphtml_fallback_recovers_article_and_preserves_canonical_source_url() {
        let canonical = Url::parse("https://news.example.com/story").unwrap();
        let spa_shell = r#"<!DOCTYPE html>
<html lang="en">
<head>
  <title>SPA Story</title>
  <link rel="amphtml" href="https://news.example.com/story/amp" />
</head>
<body><div id="root">Loading...</div></body>
</html>"#;

        let amp_page = r#"<!DOCTYPE html>
<html lang="en">
<head>
  <title>Recovered AMP Story</title>
  <meta name="author" content="Ada Lovelace" />
</head>
<body>
  <article>
    <h1>Recovered AMP Story</h1>
    <p>When a single-page application ships an empty shell to non-JavaScript clients, an alternate AMP document often holds the complete static article markup ready for extraction.</p>
    <p>Fetching that AMP document through the exact same SSRF-guarded transport lets NEXO preserve the reading experience without weakening network boundaries.</p>
  </article>
</body>
</html>"#;

        let extracted =
            extract_article_with_amp_fallback(spa_shell, &canonical, |amp_url| async move {
                assert_eq!(amp_url.as_str(), "https://news.example.com/story/amp");
                Ok((amp_url, amp_page.to_string()))
            })
            .await
            .unwrap();

        assert_eq!(extracted.title, "Recovered AMP Story");
        assert_eq!(extracted.author.as_deref(), Some("Ada Lovelace"));
        assert_eq!(extracted.source_url, "https://news.example.com/story");
        assert!(extracted.sanitized_html.contains("exact same SSRF-guarded transport"));
    }

    #[test]
    fn reading_time_and_web_article_metadata_round_trip() {
        assert_eq!(estimate_read_minutes_from_words(0), None);
        assert_eq!(estimate_read_minutes_from_words(50), Some(1));
        assert_eq!(estimate_read_minutes_from_words(200), Some(1));
        assert_eq!(estimate_read_minutes_from_words(201), Some(2));
        assert_eq!(estimate_read_minutes_from_words(1000), Some(5));

        let encoded = encode_web_article_source_addon_id(Some(6));
        assert_eq!(encoded, "web-article:6");
        let (url, mins) =
            decode_web_article_meta(Some(&encoded), Some("https://example.com/essay"));
        assert_eq!(url.as_deref(), Some("https://example.com/essay"));
        assert_eq!(mins, Some(6));

        // Non-web-article addon rows must decode to (None, None).
        assert_eq!(
            decode_web_article_meta(Some("org.example.gutendex"), Some("gutenberg:1342")),
            (None, None)
        );
        // Non-HTTPS URLs are rejected even for web-article rows.
        assert_eq!(
            decode_web_article_meta(Some("web-article:3"), Some("http://insecure.example.com")),
            (None, Some(3))
        );
    }
}
