use std::fmt;
use std::future::Future;
use std::pin::Pin;

use super::error::TorrentError;
use super::model::{FilePriority, Torrent, TorrentFile};

pub type TorrentFuture<'a, T> = Pin<Box<dyn Future<Output = Result<T, TorrentError>> + Send + 'a>>;

/// Settings required to construct a torrent client. Built by T9 from persisted
/// settings plus the credential store; never from addon-provided URLs.
#[derive(Clone)]
pub struct TorrentClientSettings {
    endpoint: String,
    username: String,
    password: String,
    allow_lan: bool,
}

impl TorrentClientSettings {
    pub fn new(
        endpoint: impl Into<String>,
        username: impl Into<String>,
        password: impl Into<String>,
        allow_lan: bool,
    ) -> Self {
        Self {
            endpoint: endpoint.into(),
            username: username.into(),
            password: password.into(),
            allow_lan,
        }
    }

    pub fn endpoint(&self) -> &str {
        &self.endpoint
    }

    pub fn username(&self) -> &str {
        &self.username
    }

    pub(crate) fn password(&self) -> &str {
        &self.password
    }

    pub fn allow_lan(&self) -> bool {
        self.allow_lan
    }
}

impl fmt::Debug for TorrentClientSettings {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("TorrentClientSettings")
            .field("endpoint", &self.endpoint)
            .field("username", &self.username)
            .field("password", &"[redacted]")
            .field("allow_lan", &self.allow_lan)
            .finish()
    }
}

/// Validate and normalize a file selection: indices must be in range, sorted
/// ascending, and deduplicated so callers cannot trigger duplicate API calls.
pub fn normalize_file_selection(
    file_count: usize,
    wanted_indices: &[usize],
) -> Result<Vec<usize>, TorrentError> {
    if file_count == 0 {
        return Err(TorrentError::InvalidInput("file_count must be greater than zero".to_string()));
    }
    let mut wanted = Vec::with_capacity(wanted_indices.len());
    for &index in wanted_indices {
        if index >= file_count {
            return Err(TorrentError::InvalidInput(format!(
                "file index {index} is out of range for {file_count} files"
            )));
        }
        wanted.push(index);
    }
    wanted.sort_unstable();
    wanted.dedup();
    Ok(wanted)
}

/// Client-neutral port for talking to a local torrent daemon.
///
/// Implementations must only expose allowlisted API operations, bound request
/// time and response size, and avoid unbounded polling/retry loops.
pub trait TorrentClient: Send + Sync {
    fn test_connection(&self) -> TorrentFuture<'_, ()>;

    /// Add a magnet or http(s) `.torrent` URL. Returns the parsed magnet hash
    /// when available; uTorrent's `add-url` response does not include one.
    fn add_url<'a>(&'a self, source: &'a str) -> TorrentFuture<'a, Option<String>>;

    /// Like [`Self::add_url`], but nothing downloads until the torrent is
    /// unpaused, so its files can be chosen first. Clients that cannot add a
    /// torrent paused fall back to a plain add.
    fn add_url_paused<'a>(&'a self, source: &'a str) -> TorrentFuture<'a, Option<String>> {
        self.add_url(source)
    }

    fn list_torrents(&self) -> TorrentFuture<'_, Vec<Torrent>>;

    fn get_files<'a>(&'a self, hash: &'a str) -> TorrentFuture<'a, Vec<TorrentFile>>;

    fn get_props<'a>(&'a self, hash: &'a str) -> TorrentFuture<'a, serde_json::Value>;

    fn start_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()>;

    fn stop_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()>;

    fn pause_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()>;

    fn unpause_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()>;

    /// Remove torrents from the client while keeping downloaded data.
    fn remove_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()>;

    /// Remove torrents and delete their downloaded data.
    fn remove_torrents_and_data<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()>;

    fn set_file_priorities<'a>(
        &'a self,
        hash: &'a str,
        priority: FilePriority,
        file_indices: &'a [usize],
    ) -> TorrentFuture<'a, ()>;

    /// Select wanted files by setting every file to skip and the wanted ones
    /// to normal priority (the classic WebUI has no `fileMustInclude` flag).
    fn select_files<'a>(
        &'a self,
        hash: &'a str,
        file_count: usize,
        wanted_indices: &'a [usize],
    ) -> TorrentFuture<'a, ()> {
        Box::pin(async move {
            let wanted = normalize_file_selection(file_count, wanted_indices)?;
            let all: Vec<usize> = (0..file_count).collect();
            self.set_file_priorities(hash, FilePriority::Skip, &all).await?;
            if !wanted.is_empty() {
                self.set_file_priorities(hash, FilePriority::Normal, &wanted).await?;
            }
            Ok(())
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalize_file_selection_sorts_and_dedupes() {
        assert_eq!(normalize_file_selection(4, &[3, 1, 3, 0]).unwrap(), vec![0, 1, 3]);
    }

    #[test]
    fn normalize_file_selection_rejects_out_of_range_and_empty_count() {
        assert!(matches!(normalize_file_selection(2, &[2]), Err(TorrentError::InvalidInput(_))));
        assert!(matches!(normalize_file_selection(0, &[]), Err(TorrentError::InvalidInput(_))));
    }
}
