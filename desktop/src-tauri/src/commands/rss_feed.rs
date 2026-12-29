//! Tauri command for fetching and parsing public HTTPS RSS 2.0 / Atom 1.0 feeds.

use super::CommandError;
use crate::services::rss_feed::{fetch_rss_feed, RssFeedDto};

#[allow(non_snake_case)]
#[tauri::command(rename_all = "camelCase")]
pub async fn fetchRssFeed(url: String) -> Result<RssFeedDto, CommandError> {
    fetch_rss_feed(&url).await.map_err(|err| CommandError::coded(&err.code, err.message))
}
