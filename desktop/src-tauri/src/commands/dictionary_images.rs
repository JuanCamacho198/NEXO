//! Visual vocabulary image search backed by Wikipedia REST summary and
//! Wikimedia Commons API.
//!
//! Pure JSON parsers and URL builders live beside the Tauri command so every
//! filtering, deduplication, and attribution rule is unit-tested without
//! touching the network.

use std::collections::HashSet;
use std::time::Duration;

use serde::{Deserialize, Serialize};
use url::Url;

use super::define::WIKTIONARY_USER_AGENT;
use super::CommandError;

const IMAGE_SEARCH_MAX_REDIRECTS: usize = 5;
const IMAGE_SEARCH_CONNECT_TIMEOUT_S: u64 = 10;
const IMAGE_SEARCH_READ_TIMEOUT_S: u64 = 20;
const MAX_CANDIDATES: usize = 6;
const MAX_ARTIST_LEN: usize = 64;

const ERR_NETWORK: &str = "DICTIONARY_IMAGE_NETWORK";

/// One visual candidate returned by `searchDictionaryImages`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DictionaryImageCandidate {
    pub url: String,
    pub thumbnail_url: String,
    pub title: String,
    pub attribution: String,
}

fn image_search_client() -> reqwest::Client {
    static CLIENT: std::sync::OnceLock<reqwest::Client> = std::sync::OnceLock::new();
    CLIENT
        .get_or_init(|| {
            reqwest::Client::builder()
                .user_agent(WIKTIONARY_USER_AGENT)
                .redirect(reqwest::redirect::Policy::limited(IMAGE_SEARCH_MAX_REDIRECTS))
                .connect_timeout(Duration::from_secs(IMAGE_SEARCH_CONNECT_TIMEOUT_S))
                .timeout(Duration::from_secs(IMAGE_SEARCH_READ_TIMEOUT_S))
                .build()
                .expect("dictionary image search http client build")
        })
        .clone()
}

/// Normalise an optional BCP-47 language code to a safe Wikipedia subdomain
/// (2-3 lowercase ASCII letters), defaulting to `"es"`.
pub(crate) fn normalize_wiki_lang(lang: Option<&str>) -> String {
    let raw = lang.unwrap_or("").trim();
    let primary = raw.split(['-', '_']).next().unwrap_or("").to_ascii_lowercase();
    if (2..=3).contains(&primary.len()) && primary.bytes().all(|b| b.is_ascii_lowercase()) {
        primary
    } else {
        "es".to_string()
    }
}

pub(crate) fn wikipedia_summary_url(lang: &str, query: &str) -> Option<Url> {
    let base = format!("https://{lang}.wikipedia.org/api/rest_v1/page/summary/");
    let mut url = Url::parse(&base).ok()?;
    {
        let mut segments = url.path_segments_mut().ok()?;
        segments.pop_if_empty();
        segments.push(query);
    }
    Some(url)
}

pub(crate) fn commons_search_url(query: &str) -> Option<Url> {
    let mut url = Url::parse("https://commons.wikimedia.org/w/api.php").ok()?;
    url.query_pairs_mut()
        .append_pair("action", "query")
        .append_pair("generator", "search")
        .append_pair("gsrnamespace", "6")
        .append_pair("gsrsearch", query)
        .append_pair("gsrlimit", "8")
        .append_pair("prop", "imageinfo")
        .append_pair("iiprop", "url|extmetadata|mime")
        .append_pair("iiurlwidth", "480")
        .append_pair("format", "json");
    Some(url)
}

fn is_allowed_mime(mime: &str) -> bool {
    matches!(mime.trim().to_ascii_lowercase().as_str(), "image/jpeg" | "image/png" | "image/webp")
}

fn is_https_raster_url(url: &str) -> bool {
    let trimmed = url.trim();
    if !trimmed.starts_with("https://") {
        return false;
    }
    let lower = trimmed.to_ascii_lowercase();
    let path_part = lower.split(['?', '#']).next().unwrap_or(&lower);
    !path_part.ends_with(".svg") && !path_part.ends_with(".pdf") && !path_part.ends_with(".tif")
}

/// Strip simple HTML tags and collapse whitespace from Wikimedia `extmetadata` values.
pub(crate) fn strip_html_tags(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut in_tag = false;
    for ch in raw.chars() {
        match ch {
            '<' => in_tag = true,
            '>' => {
                in_tag = false;
                out.push(' ');
            }
            _ if !in_tag => out.push(ch),
            _ => {}
        }
    }
    out.replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#039;", "'")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

fn clean_commons_title(raw_title: &str) -> String {
    let without_prefix = raw_title
        .strip_prefix("File:")
        .or_else(|| raw_title.strip_prefix("file:"))
        .unwrap_or(raw_title);
    let without_ext = match without_prefix.rfind('.') {
        Some(idx) if idx > 0 => &without_prefix[..idx],
        _ => without_prefix,
    };
    without_ext.replace('_', " ").trim().to_string()
}

fn truncate_clean(text: &str, max_chars: usize) -> String {
    let trimmed = text.trim();
    if trimmed.chars().count() <= max_chars {
        return trimmed.to_string();
    }
    let truncated: String = trimmed.chars().take(max_chars.saturating_sub(1)).collect();
    format!("{}…", truncated.trim_end())
}

fn build_commons_attribution(extmetadata: Option<&serde_json::Value>) -> String {
    let Some(meta) = extmetadata.and_then(|v| v.as_object()) else {
        return "Wikimedia Commons".to_string();
    };
    let license = meta
        .get("LicenseShortName")
        .and_then(|v| v.get("value"))
        .and_then(|v| v.as_str())
        .map(strip_html_tags)
        .filter(|s| !s.is_empty());
    let artist = meta
        .get("Artist")
        .and_then(|v| v.get("value"))
        .and_then(|v| v.as_str())
        .map(strip_html_tags)
        .map(|s| truncate_clean(&s, MAX_ARTIST_LEN))
        .filter(|s| !s.is_empty());

    match (artist, license) {
        (Some(a), Some(l)) => format!("{a} · {l} (Wikimedia Commons)"),
        (Some(a), None) => format!("{a} · Wikimedia Commons"),
        (None, Some(l)) => format!("{l} · Wikimedia Commons"),
        (None, None) => "Wikimedia Commons".to_string(),
    }
}

/// Parse Wikipedia REST `/page/summary/{query}` JSON into a hero candidate.
pub(crate) fn parse_wikipedia_summary(
    body: &str,
    lang: &str,
    fallback_title: &str,
) -> Option<DictionaryImageCandidate> {
    let value: serde_json::Value = serde_json::from_str(body).ok()?;
    let thumb = value
        .get("thumbnail")
        .and_then(|t| t.get("source"))
        .and_then(|s| s.as_str())
        .map(str::trim)
        .filter(|s| is_https_raster_url(s));
    let original = value
        .get("originalimage")
        .and_then(|t| t.get("source"))
        .and_then(|s| s.as_str())
        .map(str::trim)
        .filter(|s| is_https_raster_url(s));

    let (url, thumbnail_url) = match (original, thumb) {
        (Some(o), Some(t)) => (o.to_string(), t.to_string()),
        (Some(o), None) => (o.to_string(), o.to_string()),
        (None, Some(t)) => (t.to_string(), t.to_string()),
        (None, None) => return None,
    };

    let title = value
        .get("title")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(fallback_title)
        .to_string();

    Some(DictionaryImageCandidate {
        url,
        thumbnail_url,
        title,
        attribution: format!("Wikipedia ({lang}), CC BY-SA 4.0"),
    })
}

/// Parse Wikimedia Commons `generator=search` JSON into raster image candidates.
pub(crate) fn parse_commons_search(body: &str) -> Vec<DictionaryImageCandidate> {
    let Ok(value) = serde_json::from_str::<serde_json::Value>(body) else {
        return Vec::new();
    };
    let Some(pages) = value.get("query").and_then(|q| q.get("pages")).and_then(|p| p.as_object())
    else {
        return Vec::new();
    };

    let mut ranked: Vec<(i64, DictionaryImageCandidate)> = Vec::new();
    for page in pages.values() {
        let Some(info) =
            page.get("imageinfo").and_then(|arr| arr.as_array()).and_then(|arr| arr.first())
        else {
            continue;
        };

        let mime = info.get("mime").and_then(|v| v.as_str()).unwrap_or("");
        if !is_allowed_mime(mime) {
            continue;
        }

        let Some(url) = info
            .get("url")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| s.starts_with("https://"))
        else {
            continue;
        };

        let thumbnail_url = info
            .get("thumburl")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| s.starts_with("https://"))
            .unwrap_or(url);

        let raw_title = page.get("title").and_then(|v| v.as_str()).unwrap_or("");
        let title = clean_commons_title(raw_title);
        let attribution = build_commons_attribution(info.get("extmetadata"));
        let index = page.get("index").and_then(|v| v.as_i64()).unwrap_or(i64::MAX);

        ranked.push((
            index,
            DictionaryImageCandidate {
                url: url.to_string(),
                thumbnail_url: thumbnail_url.to_string(),
                title,
                attribution,
            },
        ));
    }

    ranked.sort_by_key(|(idx, _)| *idx);
    ranked.into_iter().map(|(_, candidate)| candidate).collect()
}

/// Combine Wikipedia hero candidate + Wikimedia Commons results, deduplicating
/// by URL and capping at `max_results`.
pub(crate) fn merge_image_candidates(
    wiki: Option<DictionaryImageCandidate>,
    commons: Vec<DictionaryImageCandidate>,
    max_results: usize,
) -> Vec<DictionaryImageCandidate> {
    let mut seen: HashSet<String> = HashSet::new();
    let mut out: Vec<DictionaryImageCandidate> = Vec::with_capacity(max_results);

    for candidate in wiki.into_iter().chain(commons) {
        if out.len() >= max_results {
            break;
        }
        let key = candidate.url.to_ascii_lowercase();
        let thumb_key = candidate.thumbnail_url.to_ascii_lowercase();
        if seen.contains(&key) || seen.contains(&thumb_key) {
            continue;
        }
        seen.insert(key);
        seen.insert(thumb_key);
        out.push(candidate);
    }

    out
}

async fn fetch_wikipedia_hero(
    client: &reqwest::Client,
    lang: &str,
    query: &str,
) -> Result<Option<DictionaryImageCandidate>, String> {
    let Some(url) = wikipedia_summary_url(lang, query) else {
        return Ok(None);
    };
    let response = client
        .get(url)
        .header("Accept", "application/json")
        .send()
        .await
        .map_err(|e| format!("{ERR_NETWORK}: wikipedia request failed: {e}"))?;

    if !response.status().is_success() {
        return Ok(None);
    }
    let body = response
        .text()
        .await
        .map_err(|e| format!("{ERR_NETWORK}: wikipedia read failed: {e}"))?;
    Ok(parse_wikipedia_summary(&body, lang, query))
}

async fn fetch_commons_candidates(
    client: &reqwest::Client,
    query: &str,
) -> Result<Vec<DictionaryImageCandidate>, String> {
    let Some(url) = commons_search_url(query) else {
        return Ok(Vec::new());
    };
    let response = client
        .get(url)
        .header("Accept", "application/json")
        .send()
        .await
        .map_err(|e| format!("{ERR_NETWORK}: wikimedia commons request failed: {e}"))?;

    if !response.status().is_success() {
        return Ok(Vec::new());
    }
    let body = response
        .text()
        .await
        .map_err(|e| format!("{ERR_NETWORK}: wikimedia commons read failed: {e}"))?;
    Ok(parse_commons_search(&body))
}

/// Search Wikipedia summary + Wikimedia Commons for up to 6 raster images
/// matching `query`. Never fails on a miss (`Ok(vec![])`); returns
/// `Err(CommandError)` only when the network itself is unreachable.
#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn searchDictionaryImages(
    query: String,
    lang: Option<String>,
) -> Result<Vec<DictionaryImageCandidate>, CommandError> {
    let trimmed = query.trim();
    if trimmed.is_empty() {
        return Ok(Vec::new());
    }
    let wiki_lang = normalize_wiki_lang(lang.as_deref());
    let client = image_search_client();

    let (wiki_res, commons_res) = tokio::join!(
        fetch_wikipedia_hero(&client, &wiki_lang, trimmed),
        fetch_commons_candidates(&client, trimmed),
    );

    match (wiki_res, commons_res) {
        (Err(wiki_err), Err(_commons_err)) => Err(CommandError::coded(ERR_NETWORK, wiki_err)),
        (wiki, commons) => {
            let hero = wiki.ok().flatten();
            let list = commons.unwrap_or_default();
            Ok(merge_image_candidates(hero, list, MAX_CANDIDATES))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_wiki_lang_sanitizes_and_defaults() {
        assert_eq!(normalize_wiki_lang(None), "es");
        assert_eq!(normalize_wiki_lang(Some("")), "es");
        assert_eq!(normalize_wiki_lang(Some("en")), "en");
        assert_eq!(normalize_wiki_lang(Some("es-MX")), "es");
        assert_eq!(normalize_wiki_lang(Some("FR_fr")), "fr");
        assert_eq!(normalize_wiki_lang(Some("invalid/path")), "es");
        assert_eq!(normalize_wiki_lang(Some("123")), "es");
    }

    #[test]
    fn wikipedia_summary_url_encodes_spaces_and_accents() {
        let url = wikipedia_summary_url("es", "árbol grande").unwrap();
        assert_eq!(
            url.as_str(),
            "https://es.wikipedia.org/api/rest_v1/page/summary/%C3%A1rbol%20grande"
        );
    }

    #[test]
    fn parse_wikipedia_summary_extracts_hero_image() {
        let body = r#"{
            "title": "Efímera",
            "thumbnail": { "source": "https://upload.wikimedia.org/thumb/efimera.jpg" },
            "originalimage": { "source": "https://upload.wikimedia.org/efimera.jpg" }
        }"#;
        let candidate = parse_wikipedia_summary(body, "es", "efímera").expect("hero image");
        assert_eq!(candidate.url, "https://upload.wikimedia.org/efimera.jpg");
        assert_eq!(candidate.thumbnail_url, "https://upload.wikimedia.org/thumb/efimera.jpg");
        assert_eq!(candidate.title, "Efímera");
        assert_eq!(candidate.attribution, "Wikipedia (es), CC BY-SA 4.0");
    }

    #[test]
    fn parse_wikipedia_summary_skips_svg_and_missing_images() {
        let svg_body = r#"{
            "title": "Symbol",
            "thumbnail": { "source": "https://upload.wikimedia.org/symbol.svg" }
        }"#;
        assert!(parse_wikipedia_summary(svg_body, "en", "symbol").is_none());

        let no_image = r#"{ "title": "Abstract" }"#;
        assert!(parse_wikipedia_summary(no_image, "en", "abstract").is_none());
    }

    #[test]
    fn parse_commons_search_filters_raster_mimes_strips_html_and_orders_by_index() {
        let body = r#"{
            "query": {
                "pages": {
                    "10": {
                        "index": 2,
                        "title": "File:Mountain_Lake.png",
                        "imageinfo": [{
                            "url": "https://upload.wikimedia.org/lake.png",
                            "thumburl": "https://upload.wikimedia.org/thumb/lake.png",
                            "mime": "image/png",
                            "extmetadata": {
                                "LicenseShortName": { "value": "CC BY-SA 4.0" },
                                "Artist": { "value": "<a href=\"https://example.com\">Jane Doe</a>" }
                            }
                        }]
                    },
                    "11": {
                        "index": 1,
                        "title": "File:Sunset_Sky.jpg",
                        "imageinfo": [{
                            "url": "https://upload.wikimedia.org/sunset.jpg",
                            "thumburl": "https://upload.wikimedia.org/thumb/sunset.jpg",
                            "mime": "image/jpeg",
                            "extmetadata": {
                                "LicenseShortName": { "value": "Public domain" }
                            }
                        }]
                    },
                    "12": {
                        "index": 3,
                        "title": "File:Vector_Icon.svg",
                        "imageinfo": [{
                            "url": "https://upload.wikimedia.org/icon.svg",
                            "mime": "image/svg+xml"
                        }]
                    },
                    "13": {
                        "index": 4,
                        "title": "File:Webp_Photo.webp",
                        "imageinfo": [{
                            "url": "https://upload.wikimedia.org/photo.webp",
                            "mime": "image/webp"
                        }]
                    }
                }
            }
        }"#;

        let candidates = parse_commons_search(body);
        assert_eq!(candidates.len(), 3);
        assert_eq!(candidates[0].title, "Sunset Sky");
        assert_eq!(candidates[0].attribution, "Public domain · Wikimedia Commons");
        assert_eq!(candidates[1].title, "Mountain Lake");
        assert_eq!(candidates[1].attribution, "Jane Doe · CC BY-SA 4.0 (Wikimedia Commons)");
        assert_eq!(candidates[2].title, "Webp Photo");
        assert_eq!(candidates[2].thumbnail_url, "https://upload.wikimedia.org/photo.webp");
        assert_eq!(candidates[2].attribution, "Wikimedia Commons");
    }

    #[test]
    fn merge_image_candidates_deduplicates_and_caps_at_six() {
        let hero = Some(DictionaryImageCandidate {
            url: "https://upload.wikimedia.org/shared.jpg".to_string(),
            thumbnail_url: "https://upload.wikimedia.org/thumb/shared.jpg".to_string(),
            title: "Hero".to_string(),
            attribution: "Wikipedia (es), CC BY-SA 4.0".to_string(),
        });
        let mut commons = vec![DictionaryImageCandidate {
            url: "https://upload.wikimedia.org/shared.jpg".to_string(),
            thumbnail_url: "https://upload.wikimedia.org/thumb/shared2.jpg".to_string(),
            title: "Duplicate".to_string(),
            attribution: "Wikimedia Commons".to_string(),
        }];
        for i in 1..=8 {
            commons.push(DictionaryImageCandidate {
                url: format!("https://upload.wikimedia.org/img_{i}.jpg"),
                thumbnail_url: format!("https://upload.wikimedia.org/thumb/img_{i}.jpg"),
                title: format!("Image {i}"),
                attribution: "Wikimedia Commons".to_string(),
            });
        }

        let merged = merge_image_candidates(hero, commons, 6);
        assert_eq!(merged.len(), 6);
        assert_eq!(merged[0].title, "Hero");
        assert_eq!(merged[1].title, "Image 1");
        assert_eq!(merged[5].title, "Image 5");
    }
}
