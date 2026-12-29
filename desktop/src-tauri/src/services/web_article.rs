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
pub const ARTICLE_MAX_TOTAL_IMAGE_BYTES: u64 = 10 * 1024 * 1024;
pub const ARTICLE_MAX_SINGLE_IMAGE_BYTES: u64 = 2 * 1024 * 1024;
pub const ARTICLE_MAX_IMAGES: usize = 25;
pub const ARTICLE_MAX_REDIRECTS: usize = 5;

const HTML_CONNECT_TIMEOUT_SECS: u64 = 10;
const HTML_REQUEST_TIMEOUT_SECS: u64 = 30;
const IMAGE_CONNECT_TIMEOUT_SECS: u64 = 5;
const IMAGE_REQUEST_TIMEOUT_SECS: u64 = 8;
const MAX_URL_LENGTH: usize = 4096;
const MIN_READABLE_TEXT_CHARS: usize = 80;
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

struct FetchedPayload {
    final_url: Url,
    content_type: Option<String>,
    bytes: Vec<u8>,
}

async fn fetch_guarded_bytes(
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

#[derive(Debug, Default, Clone)]
struct SupplementalMeta {
    cover_image_url: Option<String>,
    author: Option<String>,
    title: Option<String>,
    description: Option<String>,
    site_name: Option<String>,
    published_time: Option<String>,
    language: Option<String>,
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
    pub cover_image_url: Option<String>,
    pub inline_image_urls: Vec<String>,
}

/// Extract readable article HTML, metadata, cover candidate, and inline image URLs
/// from raw HTML offline (no network I/O).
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

    let article = readability.parse().map_err(|_| {
        WebArticleError::new(
            ERR_EMPTY_CONTENT,
            "No readable article content could be extracted from this page",
        )
    })?;

    let plain_len = article.text_content.chars().filter(|c| !c.is_whitespace()).count();
    if plain_len < MIN_READABLE_TEXT_CHARS {
        return Err(WebArticleError::new(
            ERR_EMPTY_CONTENT,
            "Extracted article content is too short or empty",
        ));
    }

    let sanitized_html = sanitize_article_html(article.content.as_ref());

    // Collect unique HTTPS inline image URLs in document order (capped to ARTICLE_MAX_IMAGES).
    let content_doc = Document::from(sanitized_html.as_str());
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
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(supplemental.author);

    let site_name = article
        .site_name
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(supplemental.site_name)
        .or_else(|| source_url.host_str().map(str::to_string));

    let language = article
        .lang
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(supplemental.language);

    let description = article
        .excerpt
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or(supplemental.description);

    let published_time = article
        .published_time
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
        cover_image_url,
        inline_image_urls,
    })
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

/// Full pipeline: fetch public HTTPS web page, extract article, optionally download
/// bounded offline images (non-fatal on failure), and build `WebArticleInput` ready
/// for `epub_packager::package_web_article_to_epub`.
pub async fn fetch_and_extract_web_article(
    raw_url: &str,
    include_images: bool,
) -> Result<WebArticleInput, WebArticleError> {
    let payload = fetch_guarded_bytes(
        raw_url,
        "text/html,application/xhtml+xml;q=0.9,*/*;q=0.1",
        ARTICLE_MAX_HTML_BYTES,
        HTML_CONNECT_TIMEOUT_SECS,
        HTML_REQUEST_TIMEOUT_SECS,
        true,
    )
    .await?;

    let html = decode_text_bytes(&payload.bytes);
    let extracted = extract_article_from_html(&html, &payload.final_url)?;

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

    Ok(WebArticleInput {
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
    })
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
}
