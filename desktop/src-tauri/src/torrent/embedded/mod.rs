//! In-process torrent engine backed by `librqbit`.
//!
//! Implements [`TorrentClient`] without any external daemon or credentials.
//! Every torrent downloads into a sandboxed per-hash folder under the
//! configured download root (app data `torrents/`), and the session never
//! writes persistence outside an explicit app-data directory.
//!
//! Known engine limitations (documented per method):
//! - File priorities are binary include/exclude: `Low`/`High` degrade to `Normal`.
//! - `stop` is not distinct from `pause` (librqbit only has paused/live).
//! - Hash convention matches the uTorrent adapter: `Torrent.hash` and the hash
//!   returned by `add_url` are uppercase 40-hex; lookup accepts either case.

use std::collections::HashSet;
use std::net::{IpAddr, Ipv6Addr, SocketAddr};
use std::num::NonZeroU32;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use librqbit::api::TorrentIdOrHash;
use librqbit::dht::{DhtPersistenceConfig, Id20};
use librqbit::limits::LimitsConfig;
use librqbit::{
    AddTorrent, AddTorrentOptions, AddTorrentResponse, ConnectionOptions, DhtSessionConfig,
    ListenerOptions, ManagedTorrent, Session, SessionOptions, SessionPersistenceConfig,
    TorrentStatsState,
};
use serde_json::{json, Value};
use tokio::time::timeout;
use url::Url;

use super::error::TorrentError;
use super::model::{
    derive_status, info_hash_from_magnet, status_bits, status_message_indicates_disk_full,
    FilePriority, Torrent, TorrentFile,
};
use super::port::{normalize_file_selection, TorrentClient, TorrentFuture};

const MAX_SOURCE_BYTES: usize = 8192;
const MAX_HASHES: usize = 256;
const MAX_FILE_INDICES: usize = 10_000;
const MAX_ERROR_MESSAGE_CHARS: usize = 200;
const DEFAULT_METADATA_TIMEOUT: Duration = Duration::from_secs(120);

/// Settings for [`EmbeddedTorrentClient`], separate from the uTorrent
/// [`super::port::TorrentClientSettings`].
///
/// Defaults: DHT on, trackers on, LSD/UPnP off, ephemeral listener, no rate
/// caps, in-memory session (no persistence writes unless a persistence
/// directory is provided explicitly).
#[derive(Debug, Clone)]
pub struct EmbeddedTorrentSettings {
    download_root: PathBuf,
    listen_addr: SocketAddr,
    /// When true and `listen_addr` is an IPv6 unspecified address (`[::]`),
    /// fall back cleanly to IPv4 `0.0.0.0:<port>` if IPv6 binding fails.
    allow_ipv4_fallback: bool,
    dht_enabled: bool,
    trackers_enabled: bool,
    local_service_discovery: bool,
    upnp_enabled: bool,
    upload_rate_cap_bps: Option<u32>,
    download_rate_cap_bps: Option<u32>,
    persistence_dir: Option<PathBuf>,
    socks_proxy_url: Option<String>,
    initial_peers: Vec<SocketAddr>,
    metadata_timeout: Duration,
}

impl EmbeddedTorrentSettings {
    /// `download_root` is the app-data torrents directory; each torrent gets a
    /// sandboxed `<download_root>/<INFO_HASH>/` output folder.
    pub fn new(download_root: impl Into<PathBuf>) -> Self {
        Self {
            download_root: download_root.into(),
            listen_addr: SocketAddr::new(IpAddr::V6(Ipv6Addr::UNSPECIFIED), 0),
            allow_ipv4_fallback: true,
            dht_enabled: true,
            trackers_enabled: true,
            local_service_discovery: false,
            upnp_enabled: false,
            upload_rate_cap_bps: None,
            download_rate_cap_bps: None,
            persistence_dir: None,
            socks_proxy_url: None,
            initial_peers: Vec::new(),
            metadata_timeout: DEFAULT_METADATA_TIMEOUT,
        }
    }

    pub fn with_listen_addr(mut self, listen_addr: SocketAddr) -> Self {
        self.listen_addr = listen_addr;
        self.allow_ipv4_fallback = false;
        self
    }

    /// Dual-stack listener on `[::]:<port>` with automatic fallback to
    /// `0.0.0.0:<port>` if IPv6 binding fails on the host.
    pub fn with_listen_port(mut self, port: u16) -> Self {
        self.listen_addr = SocketAddr::new(IpAddr::V6(Ipv6Addr::UNSPECIFIED), port);
        self.allow_ipv4_fallback = true;
        self
    }

    pub fn with_socks_proxy_url(mut self, proxy_url: Option<String>) -> Self {
        self.socks_proxy_url = proxy_url.filter(|value| !value.trim().is_empty());
        self
    }

    pub fn with_dht(mut self, enabled: bool) -> Self {
        self.dht_enabled = enabled;
        self
    }

    pub fn with_trackers(mut self, enabled: bool) -> Self {
        self.trackers_enabled = enabled;
        self
    }

    pub fn with_local_service_discovery(mut self, enabled: bool) -> Self {
        self.local_service_discovery = enabled;
        self
    }

    pub fn with_upnp(mut self, enabled: bool) -> Self {
        self.upnp_enabled = enabled;
        self
    }

    /// Rate caps in bytes per second; `None` or `Some(0)` disables a cap.
    pub fn with_rate_caps(mut self, upload_bps: Option<u32>, download_bps: Option<u32>) -> Self {
        self.upload_rate_cap_bps = upload_bps.filter(|bps| *bps > 0);
        self.download_rate_cap_bps = download_bps.filter(|bps| *bps > 0);
        self
    }

    /// Explicit app-data folder for session/DHT persistence. When `None` the
    /// session stays in memory and nothing is written to OS config dirs.
    pub fn with_persistence_dir(mut self, persistence_dir: impl Into<PathBuf>) -> Self {
        self.persistence_dir = Some(persistence_dir.into());
        self
    }

    /// Test hook: peers dialed before trackers/DHT return any.
    pub fn with_initial_peers(mut self, initial_peers: Vec<SocketAddr>) -> Self {
        self.initial_peers = initial_peers;
        self
    }

    pub fn with_metadata_timeout(mut self, metadata_timeout: Duration) -> Self {
        self.metadata_timeout = metadata_timeout;
        self
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum AddSourceKind {
    Magnet { hash: String, id20: Id20 },
    HttpUrl,
}

/// In-process [`TorrentClient`] implementation. Construct with
/// [`EmbeddedTorrentClient::start`] inside a Tokio runtime.
#[derive(Clone)]
pub struct EmbeddedTorrentClient {
    settings: EmbeddedTorrentSettings,
    session: Arc<Session>,
}

impl EmbeddedTorrentClient {
    /// Validate settings and start the engine session.
    pub async fn start(mut settings: EmbeddedTorrentSettings) -> Result<Self, TorrentError> {
        validate_settings(&settings)?;
        if let Some(persistence_dir) = settings.persistence_dir.as_ref() {
            std::fs::create_dir_all(persistence_dir).map_err(|err| {
                fs_config_error("could not create torrent persistence folder", &err)
            })?;
        }
        std::fs::create_dir_all(&settings.download_root)
            .map_err(|err| fs_config_error("could not create torrent download root", &err))?;

        let options = build_session_options(&settings, settings.listen_addr);
        let session = match Session::new_with_opts(settings.download_root.clone(), options).await {
            Ok(session) => session,
            Err(_first_err) if settings.allow_ipv4_fallback && settings.listen_addr.is_ipv6() => {
                let fallback_addr = SocketAddr::from(([0, 0, 0, 0], settings.listen_addr.port()));
                let fallback_options = build_session_options(&settings, fallback_addr);
                match Session::new_with_opts(settings.download_root.clone(), fallback_options).await
                {
                    Ok(session) => {
                        settings.listen_addr = fallback_addr;
                        session
                    }
                    Err(err) => return Err(map_start_error(err)),
                }
            }
            Err(err) => return Err(map_start_error(err)),
        };
        Ok(Self { settings, session })
    }

    /// Stop the session and all engine tasks. The client must not be reused.
    pub async fn shutdown(&self) {
        self.session.stop().await;
    }

    /// Bound listener address (port resolved when `listen_addr` used port 0).
    pub fn listen_addr(&self) -> Option<SocketAddr> {
        self.session.listen_addr()
    }

    /// Currently managed torrent count.
    pub fn torrent_count(&self) -> usize {
        self.session.with_torrents(|torrents| torrents.count())
    }

    async fn test_connection_inner(&self) -> Result<(), TorrentError> {
        if self.session.cancellation_token().is_cancelled() {
            return Err(TorrentError::Unreachable(
                "embedded torrent engine is stopped".to_string(),
            ));
        }
        if self.session.listen_addr().is_none() {
            return Err(TorrentError::Unreachable(
                "embedded torrent engine has no active listener".to_string(),
            ));
        }
        self.session.with_torrents(|_| ());
        Ok(())
    }

    fn prepare_output_folder(&self, normalized_hash: &str) -> Result<PathBuf, TorrentError> {
        let folder = self.settings.download_root.join(normalized_hash);
        if folder.parent() != Some(self.settings.download_root.as_path())
            || folder.file_name().and_then(|name| name.to_str()) != Some(normalized_hash)
        {
            return Err(TorrentError::InvalidConfig(
                "torrent output folder escaped the download root".to_string(),
            ));
        }
        std::fs::create_dir_all(&folder)
            .map_err(|err| fs_config_error("could not create torrent output folder", &err))?;
        Ok(folder)
    }

    /// Drops the per-hash output folder when a failed add left it empty; a
    /// folder holding any file (earlier data) is kept.
    fn remove_empty_output_folder(&self, normalized_hash: &str) {
        let _ = std::fs::remove_dir(self.settings.download_root.join(normalized_hash));
    }

    fn add_options(&self, output_folder: Option<PathBuf>, paused: bool) -> AddTorrentOptions {
        AddTorrentOptions {
            paused,
            // Required by librqbit to resume/seed existing files in this
            // torrent's sandboxed output folder.
            overwrite: true,
            output_folder: output_folder.map(|folder| folder.to_string_lossy().into_owned()),
            disable_trackers: !self.settings.trackers_enabled,
            initial_peers: if self.settings.initial_peers.is_empty() {
                None
            } else {
                Some(self.settings.initial_peers.clone())
            },
            ..Default::default()
        }
    }

    async fn add_url_inner(
        &self,
        source: &str,
        paused: bool,
    ) -> Result<Option<String>, TorrentError> {
        match validate_add_source(source)? {
            AddSourceKind::Magnet { hash, id20 } => {
                let folder = self.prepare_output_folder(&hash)?;
                let added = timeout(
                    self.settings.metadata_timeout,
                    self.session.add_torrent(
                        AddTorrent::from_url(source),
                        Some(self.add_options(Some(folder), paused)),
                    ),
                )
                .await;
                match added {
                    Ok(Ok(response)) => finish_added(response, &hash),
                    Ok(Err(err)) => {
                        let _ = self.session.delete(TorrentIdOrHash::Hash(id20), false).await;
                        self.remove_empty_output_folder(&hash);
                        Err(map_engine_error(err))
                    }
                    Err(_) => {
                        // Metadata never arrived. Dropping the add future stops
                        // resolution; remove any partial registration while
                        // keeping files on disk (never delete user data here).
                        let _ = self.session.delete(TorrentIdOrHash::Hash(id20), false).await;
                        self.remove_empty_output_folder(&hash);
                        Err(TorrentError::MetadataTimeout)
                    }
                }
            }
            AddSourceKind::HttpUrl => {
                // Resolve the .torrent bytes and hash first (bounded) so the
                // output folder can be sandboxed per info hash.
                let list_options =
                    AddTorrentOptions { list_only: true, ..self.add_options(None, paused) };
                let listed = timeout(
                    self.settings.metadata_timeout,
                    self.session.add_torrent(AddTorrent::from_url(source), Some(list_options)),
                )
                .await;
                let response = match listed {
                    Ok(Ok(response)) => response,
                    Ok(Err(err)) => return Err(map_engine_error(err)),
                    Err(_) => return Err(TorrentError::Timeout),
                };
                let AddTorrentResponse::ListOnly(list) = response else {
                    return Err(TorrentError::ParseError(
                        "embedded engine did not return torrent details for the URL".to_string(),
                    ));
                };
                let id20 = list.info_hash;
                let hash = id20.as_string().to_ascii_uppercase();
                let folder = self.prepare_output_folder(&hash)?;
                let added = timeout(
                    self.settings.metadata_timeout,
                    self.session.add_torrent(
                        AddTorrent::from_bytes(list.torrent_bytes),
                        Some(self.add_options(Some(folder), paused)),
                    ),
                )
                .await;
                match added {
                    Ok(Ok(response)) => finish_added(response, &hash),
                    Ok(Err(err)) => {
                        let _ = self.session.delete(TorrentIdOrHash::Hash(id20), false).await;
                        self.remove_empty_output_folder(&hash);
                        Err(map_engine_error(err))
                    }
                    Err(_) => {
                        let _ = self.session.delete(TorrentIdOrHash::Hash(id20), false).await;
                        self.remove_empty_output_folder(&hash);
                        Err(TorrentError::Timeout)
                    }
                }
            }
        }
    }

    fn managed(&self, id20: Id20) -> Result<Arc<ManagedTorrent>, TorrentError> {
        self.session.get(TorrentIdOrHash::Hash(id20)).ok_or_else(|| {
            TorrentError::ApiError(format!(
                "torrent {} is not managed by the embedded engine",
                id20.as_string().to_ascii_uppercase()
            ))
        })
    }

    fn metadata_file_count(&self, handle: &ManagedTorrent) -> Result<usize, TorrentError> {
        handle.with_metadata(|metadata| metadata.file_infos.len()).map_err(map_engine_error)
    }

    async fn apply_only_files(
        &self,
        handle: &Arc<ManagedTorrent>,
        wanted: &HashSet<usize>,
    ) -> Result<(), TorrentError> {
        if matches!(handle.stats().state, TorrentStatsState::Initializing { .. }) {
            timeout(self.settings.metadata_timeout, handle.wait_until_initialized())
                .await
                .map_err(|_| TorrentError::Timeout)?
                .map_err(map_engine_error)?;
        }
        self.session.update_only_files(handle, wanted).await.map_err(map_engine_error)
    }

    async fn pause_hashes(&self, hashes: &[String]) -> Result<(), TorrentError> {
        for (_, id20) in normalize_hashes(hashes)? {
            let Some(handle) = self.session.get(TorrentIdOrHash::Hash(id20)) else {
                continue;
            };
            if handle.is_paused() {
                continue;
            }
            if let Err(err) = self.session.pause(&handle).await {
                if engine_error_message(&err).contains("already paused") {
                    continue;
                }
                return Err(map_engine_error(err));
            }
        }
        Ok(())
    }

    async fn unpause_hashes(&self, hashes: &[String]) -> Result<(), TorrentError> {
        for (_, id20) in normalize_hashes(hashes)? {
            let Some(handle) = self.session.get(TorrentIdOrHash::Hash(id20)) else {
                continue;
            };
            // librqbit's unpause is not idempotent: it errors "torrent is
            // already live" on a running torrent (verified in the spike).
            if !handle.is_paused() {
                continue;
            }
            if let Err(err) = self.session.unpause(&handle).await {
                if engine_error_message(&err).contains("already live") {
                    continue;
                }
                return Err(map_engine_error(err));
            }
        }
        Ok(())
    }

    async fn remove_hashes(
        &self,
        hashes: &[String],
        delete_files: bool,
    ) -> Result<(), TorrentError> {
        for (normalized, id20) in normalize_hashes(hashes)? {
            if self.session.get(TorrentIdOrHash::Hash(id20)).is_some() {
                if let Err(err) =
                    self.session.delete(TorrentIdOrHash::Hash(id20), delete_files).await
                {
                    if !engine_error_message(&err).contains("no such torrent") {
                        return Err(map_engine_error(err));
                    }
                }
            }
            if delete_files {
                let folder = self.settings.download_root.join(&normalized);
                if folder.parent() == Some(self.settings.download_root.as_path())
                    && folder.file_name().and_then(|name| name.to_str())
                        == Some(normalized.as_str())
                    && folder.is_dir()
                {
                    let _ = std::fs::remove_dir_all(&folder);
                }
            }
        }
        Ok(())
    }
}

impl TorrentClient for EmbeddedTorrentClient {
    fn test_connection(&self) -> TorrentFuture<'_, ()> {
        Box::pin(async move { self.test_connection_inner().await })
    }

    fn add_url<'a>(&'a self, source: &'a str) -> TorrentFuture<'a, Option<String>> {
        Box::pin(async move { self.add_url_inner(source, false).await })
    }

    fn add_url_paused<'a>(&'a self, source: &'a str) -> TorrentFuture<'a, Option<String>> {
        Box::pin(async move { self.add_url_inner(source, true).await })
    }

    fn list_torrents(&self) -> TorrentFuture<'_, Vec<Torrent>> {
        Box::pin(async move {
            let torrents = self.session.with_torrents(|torrents| {
                torrents.map(|(_, handle)| map_managed_torrent(handle)).collect()
            });
            Ok(torrents)
        })
    }

    fn get_files<'a>(&'a self, hash: &'a str) -> TorrentFuture<'a, Vec<TorrentFile>> {
        Box::pin(async move {
            let (_, id20) = parse_hash(hash)?;
            let handle = self.managed(id20)?;
            let only_files: Option<HashSet<usize>> =
                handle.only_files().map(|indices| indices.into_iter().collect());
            let stats = handle.stats();
            let files = handle
                .with_metadata(|metadata| {
                    metadata
                        .file_infos
                        .iter()
                        .enumerate()
                        .map(|(index, info)| {
                            let wanted =
                                only_files.as_ref().is_none_or(|wanted| wanted.contains(&index));
                            TorrentFile {
                                name: info.relative_filename.to_string_lossy().into_owned(),
                                size_bytes: info.len,
                                downloaded_bytes: stats
                                    .file_progress
                                    .get(index)
                                    .copied()
                                    .unwrap_or(0),
                                // Binary engine: Low/High degrade to Normal.
                                priority: if wanted {
                                    FilePriority::Normal
                                } else {
                                    FilePriority::Skip
                                },
                            }
                        })
                        .collect::<Vec<_>>()
                })
                .map_err(map_engine_error)?;
            Ok(files)
        })
    }

    fn get_props<'a>(&'a self, hash: &'a str) -> TorrentFuture<'a, Value> {
        Box::pin(async move {
            let (normalized, id20) = parse_hash(hash)?;
            let handle = self.managed(id20)?;
            let stats = handle.stats();
            let stats_value = serde_json::to_value(&stats).map_err(|err| {
                TorrentError::ParseError(format!("could not serialize torrent stats: {err}"))
            })?;
            let trackers: Vec<String> =
                handle.shared().trackers.iter().map(|tracker| tracker.to_string()).collect();
            let file_count = self.metadata_file_count(&handle).ok();
            Ok(json!({
                "hash": normalized,
                "engine": "embedded",
                "id": handle.id(),
                "name": handle.name(),
                "output_folder": handle.output_folder().to_string_lossy(),
                "state": stats.state.to_string(),
                "stats": stats_value,
                "file_count": file_count,
                "only_files": handle.only_files(),
                "trackers": trackers,
                "listen_addr": self.session.listen_addr().map(|addr| addr.to_string()),
                "dht_enabled": self.session.get_dht().is_some(),
            }))
        })
    }

    fn start_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        // librqbit has no `start` distinct from unpause.
        Box::pin(async move { self.unpause_hashes(hashes).await })
    }

    fn stop_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        // librqbit has no `stop` distinct from pause (no announce-only stop).
        Box::pin(async move { self.pause_hashes(hashes).await })
    }

    fn pause_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.pause_hashes(hashes).await })
    }

    fn unpause_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.unpause_hashes(hashes).await })
    }

    fn remove_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.remove_hashes(hashes, false).await })
    }

    fn remove_torrents_and_data<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move { self.remove_hashes(hashes, true).await })
    }

    fn set_file_priorities<'a>(
        &'a self,
        hash: &'a str,
        priority: FilePriority,
        file_indices: &'a [usize],
    ) -> TorrentFuture<'a, ()> {
        Box::pin(async move {
            let (_, id20) = parse_hash(hash)?;
            if file_indices.len() > MAX_FILE_INDICES {
                return Err(TorrentError::InvalidInput("too many file indices".to_string()));
            }
            // Parity with the uTorrent adapter: empty indices is a no-op and
            // must never clear the current selection.
            if file_indices.is_empty() {
                return Ok(());
            }
            let handle = self.managed(id20)?;
            let file_count = self.metadata_file_count(&handle)?;
            for &index in file_indices {
                if index >= file_count {
                    return Err(TorrentError::InvalidInput(format!(
                        "file index {index} is out of range for {file_count} files"
                    )));
                }
            }
            let mut wanted: HashSet<usize> = match handle.only_files() {
                Some(indices) => indices.into_iter().collect(),
                None => (0..file_count).collect(),
            };
            match priority {
                FilePriority::Skip => {
                    for &index in file_indices {
                        wanted.remove(&index);
                    }
                }
                // Binary engine: Low and High degrade to Normal.
                FilePriority::Low | FilePriority::Normal | FilePriority::High => {
                    for &index in file_indices {
                        wanted.insert(index);
                    }
                }
            }
            self.apply_only_files(&handle, &wanted).await
        })
    }

    fn select_files<'a>(
        &'a self,
        hash: &'a str,
        file_count: usize,
        wanted_indices: &'a [usize],
    ) -> TorrentFuture<'a, ()> {
        Box::pin(async move {
            let wanted = normalize_file_selection(file_count, wanted_indices)?;
            let (_, id20) = parse_hash(hash)?;
            let handle = self.managed(id20)?;
            let actual_count = self.metadata_file_count(&handle)?;
            if actual_count != file_count {
                return Err(TorrentError::InvalidInput(format!(
                    "file_count {file_count} does not match torrent metadata ({actual_count} files)"
                )));
            }
            // One update_only_files call; an empty wanted set is an explicit
            // all-skip request, while any failure leaves the prior selection.
            let wanted_set: HashSet<usize> = wanted.into_iter().collect();
            self.apply_only_files(&handle, &wanted_set).await
        })
    }
}

fn validate_settings(settings: &EmbeddedTorrentSettings) -> Result<(), TorrentError> {
    if settings.download_root.as_os_str().is_empty() || !settings.download_root.is_absolute() {
        return Err(TorrentError::InvalidConfig(
            "torrent download root must be an absolute path".to_string(),
        ));
    }
    let invalid_persistence = settings.persistence_dir.as_ref().is_some_and(|persistence_dir| {
        persistence_dir.as_os_str().is_empty() || !persistence_dir.is_absolute()
    });
    if invalid_persistence {
        return Err(TorrentError::InvalidConfig(
            "torrent persistence folder must be an absolute path".to_string(),
        ));
    }
    if settings.metadata_timeout.is_zero() {
        return Err(TorrentError::InvalidConfig(
            "torrent metadata timeout must be greater than zero".to_string(),
        ));
    }
    if let Some(proxy_url) = settings.socks_proxy_url.as_deref() {
        validate_socks_proxy_url(proxy_url)?;
    }
    Ok(())
}

fn build_session_options(
    settings: &EmbeddedTorrentSettings,
    listen_addr: SocketAddr,
) -> SessionOptions {
    let persistence = settings
        .persistence_dir
        .as_ref()
        .map(|dir| SessionPersistenceConfig::Json { folder: Some(dir.clone()) });
    let fastresume = settings.persistence_dir.is_some();
    let dht = if settings.dht_enabled {
        Some(DhtSessionConfig {
            bootstrap_addrs: None,
            port: None,
            persistence: settings.persistence_dir.as_ref().map(|dir| DhtPersistenceConfig {
                dump_interval: None,
                config_filename: Some(dir.join("dht.json")),
            }),
        })
    } else {
        None
    };
    let ipv4_only = listen_addr.is_ipv4();
    let connect = settings.socks_proxy_url.as_ref().map(|proxy_url| ConnectionOptions {
        proxy_url: Some(proxy_url.clone()),
        ..Default::default()
    });
    SessionOptions {
        dht,
        disable_trackers: !settings.trackers_enabled,
        fastresume,
        persistence,
        listen: Some(ListenerOptions {
            listen_addr,
            enable_upnp_port_forwarding: settings.upnp_enabled,
            ipv4_only,
            ..Default::default()
        }),
        connect,
        ratelimits: LimitsConfig {
            upload_bps: settings.upload_rate_cap_bps.and_then(NonZeroU32::new),
            download_bps: settings.download_rate_cap_bps.and_then(NonZeroU32::new),
        },
        disable_local_service_discovery: !settings.local_service_discovery,
        ipv4_only,
        ..Default::default()
    }
}

fn map_start_error(err: impl std::fmt::Display) -> TorrentError {
    let text = format!("{err:#}");
    if status_message_indicates_disk_full(&text) {
        return TorrentError::ApiError(bounded_status_message(&format!(
            "embedded torrent engine could not start: {text}"
        )));
    }
    TorrentError::InvalidConfig(format!(
        "embedded torrent engine could not start: {}",
        truncate_message(&text)
    ))
}

pub fn validate_socks_proxy_url(raw: &str) -> Result<(), TorrentError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.len() > 512 {
        return Err(TorrentError::InvalidConfig(
            "SOCKS proxy URL is empty or too long".to_string(),
        ));
    }
    if trimmed.bytes().any(|byte| byte.is_ascii_control() || byte == b' ') {
        return Err(TorrentError::InvalidConfig(
            "SOCKS proxy URL must not contain whitespace or control characters".to_string(),
        ));
    }
    let parsed = Url::parse(trimmed).map_err(|_| {
        TorrentError::InvalidConfig("SOCKS proxy URL is not a valid URL".to_string())
    })?;
    if !matches!(parsed.scheme(), "socks5" | "socks5h") {
        return Err(TorrentError::InvalidConfig(
            "SOCKS proxy URL must use the socks5:// or socks5h:// scheme".to_string(),
        ));
    }
    if parsed.host_str().is_none() || parsed.port().is_none() {
        return Err(TorrentError::InvalidConfig(
            "SOCKS proxy URL must include a host and port".to_string(),
        ));
    }
    if parsed.fragment().is_some() {
        return Err(TorrentError::InvalidConfig(
            "SOCKS proxy URL must not include a fragment".to_string(),
        ));
    }
    Ok(())
}

fn finish_added(
    response: AddTorrentResponse,
    expected_hash: &str,
) -> Result<Option<String>, TorrentError> {
    let handle = response.into_handle().ok_or_else(|| {
        TorrentError::ParseError("embedded engine did not return a torrent handle".to_string())
    })?;
    let hash = handle.info_hash().as_string().to_ascii_uppercase();
    if hash != expected_hash {
        return Err(TorrentError::ParseError(
            "embedded engine returned a different info hash".to_string(),
        ));
    }
    Ok(Some(hash))
}

fn normalize_hash(hash: &str) -> Result<String, TorrentError> {
    let trimmed = hash.trim();
    if trimmed.len() == 40 && trimmed.bytes().all(|byte| byte.is_ascii_hexdigit()) {
        Ok(trimmed.to_ascii_uppercase())
    } else {
        Err(TorrentError::InvalidInput(
            "info hash must be exactly 40 hexadecimal characters".to_string(),
        ))
    }
}

fn parse_hash(hash: &str) -> Result<(String, Id20), TorrentError> {
    let normalized = normalize_hash(hash)?;
    let id20 = normalized.parse::<Id20>().map_err(|_| {
        TorrentError::InvalidInput("info hash is not valid hexadecimal".to_string())
    })?;
    Ok((normalized, id20))
}

fn normalize_hashes(hashes: &[String]) -> Result<Vec<(String, Id20)>, TorrentError> {
    if hashes.is_empty() {
        return Err(TorrentError::InvalidInput("at least one info hash is required".to_string()));
    }
    if hashes.len() > MAX_HASHES {
        return Err(TorrentError::InvalidInput("too many info hashes in one request".to_string()));
    }
    hashes.iter().map(|hash| parse_hash(hash)).collect()
}

fn validate_add_source(source: &str) -> Result<AddSourceKind, TorrentError> {
    if source.is_empty() || source.len() > MAX_SOURCE_BYTES {
        return Err(TorrentError::InvalidInput("torrent source is empty or too long".to_string()));
    }
    if source.bytes().any(|byte| byte.is_ascii_control() || byte == b' ') {
        return Err(TorrentError::InvalidInput(
            "torrent source contains whitespace or control characters".to_string(),
        ));
    }
    if source.get(..7).is_some_and(|prefix| prefix.eq_ignore_ascii_case("magnet:")) {
        let hash = info_hash_from_magnet(source).ok_or_else(|| {
            TorrentError::InvalidInput(
                "magnet link must contain a v1 40-character hexadecimal info hash".to_string(),
            )
        })?;
        let id20 = hash.parse::<Id20>().map_err(|_| {
            TorrentError::InvalidInput("magnet info hash is not valid hexadecimal".to_string())
        })?;
        return Ok(AddSourceKind::Magnet { hash, id20 });
    }
    let parsed = Url::parse(source).map_err(|_| {
        TorrentError::InvalidInput("torrent source is not a valid URL or magnet".to_string())
    })?;
    if !matches!(parsed.scheme(), "http" | "https") || parsed.host_str().is_none() {
        return Err(TorrentError::InvalidInput(
            "torrent source must be a magnet, http or https URL".to_string(),
        ));
    }
    Ok(AddSourceKind::HttpUrl)
}

fn map_managed_torrent(handle: &ManagedTorrent) -> Torrent {
    let stats = handle.stats();
    let total_bytes = stats.total_bytes;
    let progress_bytes = stats.progress_bytes;
    let progress_permille = if total_bytes == 0 {
        if stats.finished {
            1000
        } else {
            0
        }
    } else {
        let permille =
            (u128::from(progress_bytes.min(total_bytes)) * 1000) / u128::from(total_bytes);
        u32::try_from(permille).unwrap_or(1000).min(1000)
    };
    let progress_percent = f64::from(progress_permille) / 10.0;

    let status_bits_value = match stats.state {
        TorrentStatsState::Initializing { paused } => {
            let mut bits = status_bits::CHECKING;
            if paused {
                bits |= status_bits::PAUSED;
            }
            bits
        }
        TorrentStatsState::Live => status_bits::STARTED | status_bits::CHECKED,
        TorrentStatsState::Paused => status_bits::PAUSED | status_bits::CHECKED,
        TorrentStatsState::Error => status_bits::ERROR,
    };
    let status = derive_status(status_bits_value, progress_permille);

    let (download_speed_bps, upload_speed_bps, peers_connected, peers_seen) =
        match stats.live.as_ref() {
            Some(live) => (
                live.download_speed.as_bytes(),
                live.upload_speed.as_bytes(),
                Some(live.snapshot.peer_stats.live),
                Some(live.snapshot.peer_stats.seen),
            ),
            None => (0, 0, None, None),
        };
    let eta_seconds = if stats.finished || download_speed_bps == 0 {
        0
    } else {
        total_bytes.saturating_sub(progress_bytes) / download_speed_bps
    };
    let ratio_permille = if progress_bytes == 0 {
        0
    } else {
        let ratio = (u128::from(stats.uploaded_bytes) * 1000) / u128::from(progress_bytes);
        u64::try_from(ratio).unwrap_or(u64::MAX)
    };
    let status_message = match stats.state {
        TorrentStatsState::Error => stats.error.as_deref().map(bounded_status_message),
        _ => None,
    };

    Torrent {
        hash: handle.info_hash().as_string().to_ascii_uppercase(),
        status_bits: status_bits_value,
        status,
        name: handle.name().unwrap_or_default(),
        size_bytes: total_bytes,
        progress_permille,
        progress_percent,
        downloaded_bytes: progress_bytes,
        uploaded_bytes: stats.uploaded_bytes,
        ratio_permille,
        upload_speed_bps,
        download_speed_bps,
        eta_seconds,
        label: String::new(),
        download_url: None,
        status_message,
        added_at: None,
        completed_at: None,
        save_path: Some(handle.output_folder().to_string_lossy().into_owned()),
        peers_connected,
        peers_seen,
    }
}

fn engine_error_message(err: &impl std::fmt::Display) -> String {
    format!("{err:#}").to_ascii_lowercase()
}

fn map_engine_error(err: impl std::fmt::Display) -> TorrentError {
    let raw = format!("{err:#}");
    let lowered = raw.to_ascii_lowercase();
    if lowered.contains("timed out")
        || lowered.contains("timeout")
        || lowered.contains("deadline has elapsed")
    {
        return TorrentError::Timeout;
    }
    TorrentError::ApiError(bounded_status_message(&raw))
}

/// Filesystem setup failures are configuration errors unless the OS reports
/// out-of-space, in which case the bounded disk-full text is returned as an API
/// error so the shared disk-full mapping yields `TORRENT_CLIENT_DISK_FULL`.
fn fs_config_error(context: &str, err: &std::io::Error) -> TorrentError {
    let text = format!("{context}: {err}");
    if status_message_indicates_disk_full(&text) {
        TorrentError::ApiError(bounded_status_message(&format!("{context}: {err}")))
    } else {
        TorrentError::InvalidConfig(format!("{context}: {err}"))
    }
}

fn bounded_status_message(raw: &str) -> String {
    if status_message_indicates_disk_full(raw) {
        truncate_message(&format!("disk full: {raw}"))
    } else {
        truncate_message(raw)
    }
}

fn truncate_message(message: &str) -> String {
    message.chars().take(MAX_ERROR_MESSAGE_CHARS).collect()
}

#[cfg(test)]
mod tests;
