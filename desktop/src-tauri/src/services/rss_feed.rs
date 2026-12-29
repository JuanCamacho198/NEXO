//! RSS 2.0 and Atom 1.0 feed fetcher & parser for blogs and Substacks.
//!
//! Uses the exact same SSRF-guarded transport (`allow_local = false`, HTTPS-only,
//! DNS vetting + pinning, manual redirects up to 5 hops, no cookies) as `web_article`,
//! capped to 2 MiB per feed fetch.

use std::collections::HashSet;
use std::sync::OnceLock;

use dom_smoothie::dom_query::Document;
use regex::Regex;
use serde::{Deserialize, Serialize};
use url::Url;

use crate::services::book_metadata::{clean_html_description, decode_html_xml_entities};
use crate::services::epub_packager::decode_text_bytes;
use crate::services::web_article::{
    fetch_guarded_bytes, validate_article_url, WebArticleError, ERR_BLOCKED_ADDRESS,
    ERR_HTTPS_REQUIRED, ERR_INVALID_URL, ERR_NETWORK, ERR_TOO_LARGE, HTML_CONNECT_TIMEOUT_SECS,
    HTML_REQUEST_TIMEOUT_SECS,
};

pub const RSS_MAX_BYTES: u64 = 2 * 1024 * 1024;
pub const RSS_MAX_ENTRIES: usize = 50;
const MAX_SUMMARY_CHARS: usize = 280;

pub const ERR_RSS_INVALID_URL: &str = "RSS_INVALID_URL";
pub const ERR_RSS_HTTPS_REQUIRED: &str = "RSS_HTTPS_REQUIRED";
pub const ERR_RSS_BLOCKED_ADDRESS: &str = "RSS_BLOCKED_ADDRESS";
pub const ERR_RSS_TOO_LARGE: &str = "RSS_TOO_LARGE";
pub const ERR_RSS_PARSE_ERROR: &str = "RSS_PARSE_ERROR";
pub const ERR_RSS_NETWORK: &str = "RSS_NETWORK";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RssFeedError {
    pub code: String,
    pub message: String,
}

impl RssFeedError {
    pub fn new(code: impl Into<String>, message: impl Into<String>) -> Self {
        Self { code: code.into(), message: message.into() }
    }
}

impl std::fmt::Display for RssFeedError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{}: {}", self.code, self.message)
    }
}

impl std::error::Error for RssFeedError {}

impl From<WebArticleError> for RssFeedError {
    fn from(err: WebArticleError) -> Self {
        let code = if let Some(status) = err.code.strip_prefix("ARTICLE_HTTP_") {
            format!("RSS_HTTP_{status}")
        } else {
            match err.code.as_str() {
                ERR_INVALID_URL => ERR_RSS_INVALID_URL.to_string(),
                ERR_HTTPS_REQUIRED => ERR_RSS_HTTPS_REQUIRED.to_string(),
                ERR_BLOCKED_ADDRESS => ERR_RSS_BLOCKED_ADDRESS.to_string(),
                ERR_TOO_LARGE => ERR_RSS_TOO_LARGE.to_string(),
                ERR_NETWORK => ERR_RSS_NETWORK.to_string(),
                _ => ERR_RSS_NETWORK.to_string(),
            }
        };
        Self::new(code, err.message)
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct RssFeedEntryDto {
    pub id: String,
    pub title: String,
    pub url: String,
    pub published_at: Option<String>,
    pub author: Option<String>,
    pub summary: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct RssFeedDto {
    pub feed_url: String,
    pub title: String,
    pub site_url: Option<String>,
    pub description: Option<String>,
    pub entries: Vec<RssFeedEntryDto>,
}

fn unwrap_cdata(raw: &str) -> String {
    let trimmed = raw.trim();
    if let Some(inner) = trimmed.strip_prefix("<![CDATA[").and_then(|s| s.strip_suffix("]]>")) {
        inner.to_string()
    } else {
        trimmed.to_string()
    }
}

fn clean_xml_text(raw: &str) -> Option<String> {
    let unwrapped = unwrap_cdata(raw);
    let decoded = decode_html_xml_entities(&unwrapped);
    let collapsed = decoded.split_whitespace().collect::<Vec<_>>().join(" ");
    if collapsed.is_empty() {
        None
    } else {
        Some(collapsed)
    }
}

fn clean_summary_text(raw: &str) -> Option<String> {
    let unwrapped = unwrap_cdata(raw);
    let cleaned = clean_html_description(&unwrapped)?;
    let collapsed = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");
    if collapsed.is_empty() {
        return None;
    }
    if collapsed.chars().count() <= MAX_SUMMARY_CHARS {
        Some(collapsed)
    } else {
        let truncated: String = collapsed.chars().take(MAX_SUMMARY_CHARS - 1).collect();
        Some(format!("{}…", truncated.trim_end()))
    }
}

fn extract_tag_inner(xml: &str, tag_pattern: &str) -> Option<String> {
    let re =
        Regex::new(&format!(r"(?is)<(?:{tag_pattern})\b[^>]*>(.*?)</(?:{tag_pattern})>")).ok()?;
    re.captures(xml).and_then(|caps| caps.get(1)).map(|m| m.as_str().to_string())
}

fn extract_blocks(xml: &str, tag_name: &str) -> Vec<String> {
    let Ok(re) = Regex::new(&format!(r"(?is)<{tag_name}\b[^>]*>(.*?)</{tag_name}>")) else {
        return Vec::new();
    };
    re.captures_iter(xml).filter_map(|caps| caps.get(1).map(|m| m.as_str().to_string())).collect()
}

fn resolve_safe_https_url(base: &Url, candidate: &str) -> Option<String> {
    let trimmed = unwrap_cdata(candidate);
    let decoded = decode_html_xml_entities(trimmed.trim());
    let clean = decoded.trim();
    if clean.is_empty() {
        return None;
    }
    let joined = base.join(clean).ok()?;
    validate_article_url(joined.as_str()).ok().map(|u| u.to_string())
}

fn extract_atom_link(xml: &str, base: &Url) -> Option<String> {
    static LINK_TAG_RE: OnceLock<Regex> = OnceLock::new();
    static ATTR_RE: OnceLock<Regex> = OnceLock::new();

    let link_re = LINK_TAG_RE
        .get_or_init(|| Regex::new(r"(?is)<link\b([^>]*)/?>").expect("valid atom link regex"));
    let attr_re = ATTR_RE.get_or_init(|| {
        Regex::new(r#"(?is)([a-zA-Z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')"#)
            .expect("valid xml attr regex")
    });

    let mut fallback_href: Option<String> = None;

    for caps in link_re.captures_iter(xml) {
        let attrs_raw = caps.get(1).map(|m| m.as_str()).unwrap_or("");
        let mut rel: Option<String> = None;
        let mut href: Option<String> = None;

        for attr in attr_re.captures_iter(attrs_raw) {
            let name = attr.get(1).map(|m| m.as_str()).unwrap_or("").to_ascii_lowercase();
            let val = attr.get(2).or_else(|| attr.get(3)).map(|m| m.as_str()).unwrap_or("").trim();
            if name == "rel" {
                rel = Some(val.to_ascii_lowercase());
            } else if name == "href" {
                href = Some(val.to_string());
            }
        }

        let Some(raw_href) = href else {
            continue;
        };
        let Some(safe_url) = resolve_safe_https_url(base, &raw_href) else {
            continue;
        };

        match rel.as_deref() {
            Some("alternate") | None => return Some(safe_url),
            Some("self" | "hub" | "enclosure" | "replies" | "edit") => {}
            _ => {
                if fallback_href.is_none() {
                    fallback_href = Some(safe_url);
                }
            }
        }
    }

    fallback_href
}

fn parse_rss_2(xml: &str, feed_url: &Url) -> Result<RssFeedDto, RssFeedError> {
    let channel = extract_tag_inner(xml, "channel").unwrap_or_else(|| xml.to_string());
    let header_end = channel.to_ascii_lowercase().find("<item").unwrap_or(channel.len());
    let channel_header = &channel[..header_end];

    let title = extract_tag_inner(channel_header, "title")
        .as_deref()
        .and_then(clean_xml_text)
        .unwrap_or_else(|| feed_url.host_str().unwrap_or("RSS Feed").to_string());

    let site_url = extract_tag_inner(channel_header, "link")
        .as_deref()
        .and_then(|raw| resolve_safe_https_url(feed_url, raw));

    let description =
        extract_tag_inner(channel_header, "description").as_deref().and_then(clean_summary_text);

    let mut seen_urls = HashSet::new();
    let mut entries = Vec::new();

    for item in extract_blocks(&channel, "item") {
        if entries.len() >= RSS_MAX_ENTRIES {
            break;
        }
        let link = extract_tag_inner(&item, "link")
            .as_deref()
            .and_then(|raw| resolve_safe_https_url(feed_url, raw))
            .or_else(|| {
                extract_tag_inner(&item, "guid")
                    .as_deref()
                    .and_then(|raw| resolve_safe_https_url(feed_url, raw))
            });
        let Some(url) = link else {
            continue;
        };
        if !seen_urls.insert(url.clone()) {
            continue;
        }

        let item_title = extract_tag_inner(&item, "title")
            .as_deref()
            .and_then(clean_xml_text)
            .unwrap_or_else(|| url.clone());

        let id = extract_tag_inner(&item, "guid")
            .as_deref()
            .and_then(clean_xml_text)
            .unwrap_or_else(|| url.clone());

        let published_at = extract_tag_inner(&item, "pubDate|dc:date|published|updated")
            .as_deref()
            .and_then(clean_xml_text);

        let author = extract_tag_inner(&item, "dc:creator|author|itunes:author")
            .as_deref()
            .and_then(clean_xml_text);

        let summary = extract_tag_inner(&item, "description|summary|content:encoded")
            .as_deref()
            .and_then(clean_summary_text);

        entries.push(RssFeedEntryDto { id, title: item_title, url, published_at, author, summary });
    }

    Ok(RssFeedDto { feed_url: feed_url.to_string(), title, site_url, description, entries })
}

fn parse_atom_1(xml: &str, feed_url: &Url) -> Result<RssFeedDto, RssFeedError> {
    let feed = extract_tag_inner(xml, "feed").unwrap_or_else(|| xml.to_string());
    let header_end = feed.to_ascii_lowercase().find("<entry").unwrap_or(feed.len());
    let feed_header = &feed[..header_end];

    let title = extract_tag_inner(feed_header, "title")
        .as_deref()
        .and_then(clean_xml_text)
        .unwrap_or_else(|| feed_url.host_str().unwrap_or("Atom Feed").to_string());

    let site_url = extract_atom_link(feed_header, feed_url);

    let description =
        extract_tag_inner(feed_header, "subtitle|tagline").as_deref().and_then(clean_summary_text);

    let feed_default_author = extract_tag_inner(feed_header, "author")
        .and_then(|block| extract_tag_inner(&block, "name").or(Some(block)))
        .as_deref()
        .and_then(clean_xml_text);

    let mut seen_urls = HashSet::new();
    let mut entries = Vec::new();

    for entry in extract_blocks(&feed, "entry") {
        if entries.len() >= RSS_MAX_ENTRIES {
            break;
        }
        let link = extract_atom_link(&entry, feed_url).or_else(|| {
            extract_tag_inner(&entry, "id")
                .as_deref()
                .and_then(|raw| resolve_safe_https_url(feed_url, raw))
        });
        let Some(url) = link else {
            continue;
        };
        if !seen_urls.insert(url.clone()) {
            continue;
        }

        let entry_title = extract_tag_inner(&entry, "title")
            .as_deref()
            .and_then(clean_xml_text)
            .unwrap_or_else(|| url.clone());

        let id = extract_tag_inner(&entry, "id")
            .as_deref()
            .and_then(clean_xml_text)
            .unwrap_or_else(|| url.clone());

        let published_at =
            extract_tag_inner(&entry, "published|updated").as_deref().and_then(clean_xml_text);

        let author = extract_tag_inner(&entry, "author")
            .and_then(|block| extract_tag_inner(&block, "name").or(Some(block)))
            .as_deref()
            .and_then(clean_xml_text)
            .or_else(|| feed_default_author.clone());

        let summary =
            extract_tag_inner(&entry, "summary|content").as_deref().and_then(clean_summary_text);

        entries.push(RssFeedEntryDto {
            id,
            title: entry_title,
            url,
            published_at,
            author,
            summary,
        });
    }

    Ok(RssFeedDto { feed_url: feed_url.to_string(), title, site_url, description, entries })
}

/// Parse an RSS 2.0 or Atom 1.0 XML document into `RssFeedDto`.
pub fn parse_rss_or_atom(xml: &str, feed_url: &Url) -> Result<RssFeedDto, RssFeedError> {
    let trimmed = xml.trim();
    if trimmed.is_empty() {
        return Err(RssFeedError::new(ERR_RSS_PARSE_ERROR, "Feed response was empty"));
    }

    let lower = trimmed.to_ascii_lowercase();
    let looks_rss =
        lower.contains("<rss") || lower.contains("<channel") || lower.contains("<rdf:rdf");
    let looks_atom = lower.contains("<feed");

    if looks_rss {
        parse_rss_2(trimmed, feed_url)
    } else if looks_atom {
        parse_atom_1(trimmed, feed_url)
    } else {
        Err(RssFeedError::new(
            ERR_RSS_PARSE_ERROR,
            "Document is not a valid RSS 2.0 or Atom 1.0 feed",
        ))
    }
}

/// Discover an SSRF-validated HTTPS RSS/Atom `<link rel="alternate">` URL from an HTML page.
pub fn discover_feed_url_from_html(html: &str, base: &Url) -> Option<Url> {
    let doc = Document::from(html);
    for node in doc.select("link[rel][href]").iter() {
        let Some(rel) = node.attr("rel") else {
            continue;
        };
        if !rel.split_whitespace().any(|t| t.eq_ignore_ascii_case("alternate")) {
            continue;
        }
        let Some(link_type) = node.attr("type") else {
            continue;
        };
        let media = link_type.split(';').next().unwrap_or("").trim().to_ascii_lowercase();
        if !matches!(
            media.as_str(),
            "application/rss+xml" | "application/atom+xml" | "application/xml" | "text/xml"
        ) {
            continue;
        }
        let Some(href) = node.attr("href") else {
            continue;
        };
        let Ok(joined) = base.join(href.trim()) else {
            continue;
        };
        if let Ok(validated) = validate_article_url(joined.as_str()) {
            return Some(validated);
        }
    }
    None
}

/// Fetch and parse a public HTTPS RSS 2.0 or Atom 1.0 feed (`allow_local = false`,
/// 2 MiB cap, manual redirects up to 5 hops). If the URL points to an HTML page
/// declaring `<link rel="alternate" type="application/rss+xml|atom+xml">`, follows
/// that single autodiscovered feed link safely.
pub async fn fetch_rss_feed(raw_url: &str) -> Result<RssFeedDto, RssFeedError> {
    let payload = fetch_guarded_bytes(
        raw_url,
        "application/rss+xml,application/atom+xml,application/xml;q=0.9,text/xml;q=0.8,text/html;q=0.5,*/*;q=0.1",
        RSS_MAX_BYTES,
        HTML_CONNECT_TIMEOUT_SECS,
        HTML_REQUEST_TIMEOUT_SECS,
        false,
    )
    .await?;

    let text = decode_text_bytes(&payload.bytes);
    match parse_rss_or_atom(&text, &payload.final_url) {
        Ok(feed) => Ok(feed),
        Err(parse_err) => {
            if let Some(discovered_url) = discover_feed_url_from_html(&text, &payload.final_url) {
                let discovered_payload = fetch_guarded_bytes(
                    discovered_url.as_str(),
                    "application/rss+xml,application/atom+xml,application/xml;q=0.9,text/xml;q=0.8,*/*;q=0.1",
                    RSS_MAX_BYTES,
                    HTML_CONNECT_TIMEOUT_SECS,
                    HTML_REQUEST_TIMEOUT_SECS,
                    false,
                )
                .await?;
                let discovered_xml = decode_text_bytes(&discovered_payload.bytes);
                parse_rss_or_atom(&discovered_xml, &discovered_payload.final_url)
            } else {
                Err(parse_err)
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const RSS_2_SUBSTACK_FIXTURE: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:content="http://purl.org/rss/1.0/modules/content/">
  <channel>
    <title><![CDATA[Quiet Craft Weekly]]></title>
    <link>https://quietcraft.substack.com</link>
    <description><![CDATA[Essays on software and deep reading.]]></description>
    <item>
      <title><![CDATA[Why Offline Libraries Matter]]></title>
      <link>https://quietcraft.substack.com/p/why-offline-libraries-matter</link>
      <guid isPermaLink="false">post-101</guid>
      <pubDate>Wed, 15 Apr 2026 09:00:00 GMT</pubDate>
      <dc:creator><![CDATA[Elena Vance]]></dc:creator>
      <description><![CDATA[<p>Building a personal archive outlives algorithm changes and link rot.</p>]]></description>
    </item>
    <item>
      <title>Unsafe HTTP Entry Should Be Skipped</title>
      <link>http://insecure.example.com/post</link>
      <pubDate>Tue, 14 Apr 2026 09:00:00 GMT</pubDate>
    </item>
    <item>
      <title>SSRF Entry Should Be Skipped</title>
      <link>https://127.0.0.1/admin</link>
    </item>
    <item>
      <title>Designing Calm Tools &amp; Interfaces</title>
      <link>https://quietcraft.substack.com/p/designing-calm-tools</link>
      <author>Marcus Lin</author>
      <pubDate>Mon, 13 Apr 2026 12:30:00 GMT</pubDate>
      <description>A practical guide to restrained motion and quiet typography.</description>
    </item>
  </channel>
</rss>"#;

    const ATOM_1_FIXTURE: &str = r#"<?xml version="1.0" encoding="utf-8"?>
<feed xmlns="http://www.w3.org/2005/Atom">
  <title>Rust Systems Journal</title>
  <subtitle>Notes on systems programming and reliability.</subtitle>
  <link href="https://systems.example.org/atom.xml" rel="self"/>
  <link href="https://systems.example.org/" rel="alternate"/>
  <author><name>Ada Lovelace</name></author>
  <entry>
    <id>tag:systems.example.org,2026:entry-1</id>
    <title>Bounded Streaming in Rust</title>
    <link rel="self" href="https://systems.example.org/api/entry-1"/>
    <link rel="alternate" href="/posts/bounded-streaming"/>
    <published>2026-04-20T14:00:00Z</published>
    <summary type="html">&lt;p&gt;How to enforce strict memory caps while streaming HTTP responses.&lt;/p&gt;</summary>
  </entry>
  <entry>
    <id>tag:systems.example.org,2026:entry-2</id>
    <title>Zero-Copy Parsers</title>
    <link href="https://systems.example.org/posts/zero-copy"/>
    <updated>2026-04-18T08:15:00Z</updated>
    <author><name>Grace Hopper</name></author>
    <content type="text">Slices and lifetimes make parsers both fast and safe.</content>
  </entry>
</feed>"#;

    #[test]
    fn parses_rss_2_feed_and_filters_unsafe_entry_urls() {
        let feed_url = Url::parse("https://quietcraft.substack.com/feed").unwrap();
        let feed = parse_rss_or_atom(RSS_2_SUBSTACK_FIXTURE, &feed_url).unwrap();

        assert_eq!(feed.title, "Quiet Craft Weekly");
        assert_eq!(feed.site_url.as_deref(), Some("https://quietcraft.substack.com/"));
        assert_eq!(feed.description.as_deref(), Some("Essays on software and deep reading."));
        assert_eq!(feed.entries.len(), 2);

        assert_eq!(feed.entries[0].id, "post-101");
        assert_eq!(feed.entries[0].title, "Why Offline Libraries Matter");
        assert_eq!(
            feed.entries[0].url,
            "https://quietcraft.substack.com/p/why-offline-libraries-matter"
        );
        assert_eq!(feed.entries[0].author.as_deref(), Some("Elena Vance"));
        assert_eq!(feed.entries[0].published_at.as_deref(), Some("Wed, 15 Apr 2026 09:00:00 GMT"));
        assert_eq!(
            feed.entries[0].summary.as_deref(),
            Some("Building a personal archive outlives algorithm changes and link rot.")
        );

        assert_eq!(feed.entries[1].title, "Designing Calm Tools & Interfaces");
        assert_eq!(feed.entries[1].author.as_deref(), Some("Marcus Lin"));
    }

    #[test]
    fn parses_atom_1_feed_with_alternate_links_and_default_author() {
        let feed_url = Url::parse("https://systems.example.org/atom.xml").unwrap();
        let feed = parse_rss_or_atom(ATOM_1_FIXTURE, &feed_url).unwrap();

        assert_eq!(feed.title, "Rust Systems Journal");
        assert_eq!(feed.site_url.as_deref(), Some("https://systems.example.org/"));
        assert_eq!(
            feed.description.as_deref(),
            Some("Notes on systems programming and reliability.")
        );
        assert_eq!(feed.entries.len(), 2);

        assert_eq!(feed.entries[0].title, "Bounded Streaming in Rust");
        assert_eq!(feed.entries[0].url, "https://systems.example.org/posts/bounded-streaming");
        assert_eq!(feed.entries[0].author.as_deref(), Some("Ada Lovelace"));
        assert_eq!(feed.entries[0].published_at.as_deref(), Some("2026-04-20T14:00:00Z"));
        assert_eq!(
            feed.entries[0].summary.as_deref(),
            Some("How to enforce strict memory caps while streaming HTTP responses.")
        );

        assert_eq!(feed.entries[1].title, "Zero-Copy Parsers");
        assert_eq!(feed.entries[1].url, "https://systems.example.org/posts/zero-copy");
        assert_eq!(feed.entries[1].author.as_deref(), Some("Grace Hopper"));
        assert_eq!(feed.entries[1].published_at.as_deref(), Some("2026-04-18T08:15:00Z"));
        assert_eq!(
            feed.entries[1].summary.as_deref(),
            Some("Slices and lifetimes make parsers both fast and safe.")
        );
    }

    #[test]
    fn rejects_non_feed_payload_with_parse_error() {
        let feed_url = Url::parse("https://example.com/not-a-feed").unwrap();
        let err =
            parse_rss_or_atom("<html><body>Hello world</body></html>", &feed_url).unwrap_err();
        assert_eq!(err.code, ERR_RSS_PARSE_ERROR);
    }

    #[test]
    fn discovers_safe_alternate_feed_link_from_html_and_rejects_ssrf() {
        let base = Url::parse("https://blog.example.com/").unwrap();
        let html = r#"<!DOCTYPE html><html><head>
            <link rel="alternate" type="application/rss+xml" title="Blog RSS" href="/feed.xml" />
        </head><body></body></html>"#;
        assert_eq!(
            discover_feed_url_from_html(html, &base).unwrap().as_str(),
            "https://blog.example.com/feed.xml"
        );

        let unsafe_html = r#"<!DOCTYPE html><html><head>
            <link rel="alternate" type="application/atom+xml" href="https://169.254.169.254/latest/meta-data" />
        </head><body></body></html>"#;
        assert_eq!(discover_feed_url_from_html(unsafe_html, &base), None);
    }

    #[tokio::test]
    async fn fetch_rss_feed_rejects_non_https_and_private_hosts_before_network() {
        assert_eq!(
            fetch_rss_feed("http://example.com/feed.xml").await.unwrap_err().code,
            ERR_RSS_HTTPS_REQUIRED
        );
        assert_eq!(
            fetch_rss_feed("https://127.0.0.1/feed.xml").await.unwrap_err().code,
            ERR_RSS_BLOCKED_ADDRESS
        );
        assert_eq!(
            fetch_rss_feed("https://localhost/feed.xml").await.unwrap_err().code,
            ERR_RSS_BLOCKED_ADDRESS
        );
    }
}
