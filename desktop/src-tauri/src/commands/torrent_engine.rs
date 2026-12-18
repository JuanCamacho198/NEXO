//! Active torrent engine selection and embedded engine lifecycle.
//!
//! Every transfer command resolves its client through
//! [`resolve_torrent_client`]: persisted `torrent.engine` picks either the
//! in-process embedded engine or the external uTorrent WebUI adapter. The
//! embedded engine is started lazily once and reused through
//! [`EmbeddedEngineManager`] (held in `AppState`); changing settings that
//! affect the engine restarts it, and changing the selected engine pauses
//! active registry transfers on the previous engine (best effort), shuts the
//! embedded engine down and lets the new engine's reconcile mark unknown rows
//! as before.
use std::path::{Path, PathBuf};
use std::sync::Arc;

use tauri::{AppHandle, Manager};

use crate::commands::torrent_settings::{
    build_utorrent_client_from_settings, credential_store_for, embedded_settings_for,
    load_torrent_settings, BUILTIN_TORRENTS_DIR_NAME,
};
use crate::commands::torrent_settings::{TorrentEngine, TorrentSettingsRecord};
use crate::commands::torrent_transfers::{
    reconcile_torrent_transfers_on_startup, stop_target_hashes,
};
use crate::state::AppState;
use crate::torrent::{
    CredentialStore, EmbeddedTorrentClient, TorrentClient, TorrentError, UTorrentClient,
};

pub const BUILTIN_SESSION_DIR_NAME: &str = "session";

/// App-data session/DHT persistence folder for the embedded engine.
pub fn builtin_session_dir(app_data_dir: &Path) -> PathBuf {
    app_data_dir.join(BUILTIN_TORRENTS_DIR_NAME).join(BUILTIN_SESSION_DIR_NAME)
}

/// Settings fields that require restarting a running embedded engine.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmbeddedEngineKey {
    download_root: PathBuf,
    persistence_dir: PathBuf,
    listen_port: u16,
    dht: bool,
    lsd: bool,
    upnp: bool,
    download_rate_cap_bps: u32,
    upload_rate_cap_bps: u32,
    socks_proxy_url: Option<String>,
    bind_ip: Option<String>,
}

impl EmbeddedEngineKey {
    pub fn from_settings(settings: &TorrentSettingsRecord, app_data_dir: &Path) -> Self {
        Self {
            download_root: crate::commands::torrent_settings::effective_builtin_download_dir(
                settings,
                app_data_dir,
            ),
            persistence_dir: builtin_session_dir(app_data_dir),
            listen_port: settings.builtin_listen_port,
            dht: settings.builtin_dht,
            lsd: settings.builtin_lsd,
            upnp: settings.builtin_upnp,
            download_rate_cap_bps: settings.builtin_download_rate_cap_bps,
            upload_rate_cap_bps: settings.builtin_upload_rate_cap_bps,
            socks_proxy_url: settings.builtin_socks_proxy_url.clone(),
            bind_ip: settings.builtin_bind_ip.clone(),
        }
    }
}

pub struct EmbeddedEngineSlot {
    pub key: EmbeddedEngineKey,
    pub client: EmbeddedTorrentClient,
}

/// Guarded owner of the single embedded engine instance. Shared through
/// `AppState`; `Arc` keeps it cheap to clone into the exit hook.
#[derive(Clone, Default)]
pub struct EmbeddedEngineManager {
    slot: Arc<tokio::sync::Mutex<Option<EmbeddedEngineSlot>>>,
}

impl EmbeddedEngineManager {
    pub fn new() -> Self {
        Self::default()
    }

    /// Return the running engine for these settings, starting it lazily or
    /// restarting it when engine-affecting settings changed. Failures leave no
    /// half-started slot behind so the next call retries cleanly.
    pub async fn acquire(
        &self,
        settings: &TorrentSettingsRecord,
        app_data_dir: &Path,
    ) -> Result<EmbeddedTorrentClient, TorrentError> {
        let key = EmbeddedEngineKey::from_settings(settings, app_data_dir);
        let mut slot = self.slot.lock().await;
        if let Some(existing) = slot.as_ref() {
            if existing.key == key {
                return Ok(existing.client.clone());
            }
            existing.client.shutdown().await;
            *slot = None;
        }
        let engine_settings = embedded_settings_for(settings, app_data_dir)
            .with_persistence_dir(key.persistence_dir.clone());
        let client = EmbeddedTorrentClient::start(engine_settings).await?;
        *slot = Some(EmbeddedEngineSlot { key, client: client.clone() });
        Ok(client)
    }

    pub async fn snapshot(&self) -> Option<EmbeddedTorrentClient> {
        self.slot.lock().await.as_ref().map(|slot| slot.client.clone())
    }

    /// Return the running client only if its `EmbeddedEngineKey` matches the
    /// given settings. Used by the connection test to probe the live engine
    /// without binding a second colliding listener on the same port.
    pub async fn snapshot_if_matches(
        &self,
        settings: &TorrentSettingsRecord,
        app_data_dir: &Path,
    ) -> Option<EmbeddedTorrentClient> {
        let key = EmbeddedEngineKey::from_settings(settings, app_data_dir);
        let slot = self.slot.lock().await;
        slot.as_ref().filter(|existing| existing.key == key).map(|existing| existing.client.clone())
    }

    pub async fn is_running(&self) -> bool {
        self.slot.lock().await.is_some()
    }

    /// Stop the engine session and drop the slot. Idempotent.
    pub async fn shutdown(&self) {
        let existing = self.slot.lock().await.take();
        if let Some(existing) = existing {
            existing.client.shutdown().await;
        }
    }
}

/// Active client resolved from persisted engine settings.
pub enum ActiveTorrentClient {
    Builtin(EmbeddedTorrentClient),
    UTorrent(UTorrentClient),
}

impl ActiveTorrentClient {
    pub fn engine(&self) -> TorrentEngine {
        match self {
            Self::Builtin(_) => TorrentEngine::Builtin,
            Self::UTorrent(_) => TorrentEngine::UTorrent,
        }
    }

    pub fn as_client(&self) -> &dyn TorrentClient {
        match self {
            Self::Builtin(client) => client,
            Self::UTorrent(client) => client,
        }
    }
}

/// Engine factory: one place that turns persisted settings into the active
/// client for transfer operations. `utorrent` behaves as before (endpoint +
/// stored credentials, `InvalidConfig` when missing); `builtin` reuses or
/// starts the embedded engine with app-data persistence.
pub async fn resolve_torrent_client(
    manager: &EmbeddedEngineManager,
    app_data_dir: &Path,
    store: &dyn CredentialStore,
    settings: &TorrentSettingsRecord,
) -> Result<ActiveTorrentClient, TorrentError> {
    match settings.engine {
        TorrentEngine::UTorrent => {
            // Switching to the external engine retires the embedded one so its
            // listener and persistence files are released.
            if manager.is_running().await {
                manager.shutdown().await;
            }
            let client = build_utorrent_client_from_settings(settings, store)?;
            Ok(ActiveTorrentClient::UTorrent(client))
        }
        TorrentEngine::Builtin => {
            let client = manager.acquire(settings, app_data_dir).await?;
            Ok(ActiveTorrentClient::Builtin(client))
        }
    }
}

/// Best-effort pause of active registry hashes on the outgoing engine. Never
/// removes torrents or data; failures are ignored because the new engine's
/// reconcile will surface unknown transfers as typed errors.
pub async fn pause_active_best_effort(
    client: Option<&dyn TorrentClient>,
    hashes: &[String],
) -> bool {
    let Some(client) = client else {
        return false;
    };
    if hashes.is_empty() {
        return false;
    }
    client.pause_torrents(hashes).await.is_ok()
}

/// Called after settings are saved with a different engine. Pauses active
/// NEXO-started transfers on the previous engine, shuts down the embedded
/// engine if it was the previous one, and kicks a reconcile with the new
/// engine (which marks missing rows `TORRENT_TRANSFER_NOT_IN_CLIENT` as
/// usual). Registry rows are left untouched here.
pub async fn handle_engine_switch(
    app: &AppHandle,
    previous: &TorrentSettingsRecord,
    saved: &TorrentSettingsRecord,
) {
    if previous.engine == saved.engine {
        return;
    }
    let state = app.state::<AppState>();
    let active_hashes = {
        let Ok(repo) = state.repository.lock() else {
            return;
        };
        stop_target_hashes(repo.connection(), None).unwrap_or_default()
    };
    let old_client: Option<Box<dyn TorrentClient>> = match previous.engine {
        TorrentEngine::Builtin => state
            .torrent_engine
            .snapshot()
            .await
            .map(|client| Box::new(client) as Box<dyn TorrentClient>),
        TorrentEngine::UTorrent => {
            let store = credential_store_for(&state.app_data_dir);
            build_utorrent_client_from_settings(previous, &store)
                .ok()
                .map(|client| Box::new(client) as Box<dyn TorrentClient>)
        }
    };
    let paused = pause_active_best_effort(old_client.as_deref(), &active_hashes).await;
    if previous.engine == TorrentEngine::Builtin {
        state.torrent_engine.shutdown().await;
    }
    eprintln!(
        "[nexo] torrent engine switched {} -> {} ({} active row(s), old pause {})",
        previous.engine.as_str(),
        saved.engine.as_str(),
        active_hashes.len(),
        if paused { "ok" } else { "skipped/failed" }
    );
    if active_hashes.is_empty() {
        return;
    }
    let handle = app.clone();
    tauri::async_runtime::spawn(async move {
        reconcile_torrent_transfers_on_startup(handle).await;
    });
}

/// App-exit shutdown hook for the embedded engine.
pub async fn shutdown_embedded_engine(state: &AppState) {
    state.torrent_engine.shutdown().await;
}

/// Load settings + resolve the active client for commands that do not already
/// hold settings. Repository lock is acquired only for the settings read.
pub async fn client_for_app_state(state: &AppState) -> Result<ActiveTorrentClient, TorrentError> {
    let settings = {
        let repo = state
            .repository
            .lock()
            .map_err(|_| TorrentError::InvalidConfig("repository lock is poisoned".to_string()))?;
        load_torrent_settings(&repo)
            .map_err(|error| TorrentError::InvalidConfig(error.to_string()))?
    };
    let store = credential_store_for(&state.app_data_dir);
    resolve_torrent_client(&state.torrent_engine, &state.app_data_dir, &store, &settings).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::commands::torrent_settings::{
        TorrentSeedPolicy, TorrentSettingsRecord, UTORRENT_PASSWORD_ACCOUNT,
        UTORRENT_USERNAME_ACCOUNT,
    };
    use crate::torrent::{CredentialError, TorrentFuture, UTORRENT_SERVICE};
    use std::sync::Mutex;
    use tempfile::tempdir;

    struct MemoryStore {
        values: Mutex<Vec<(String, String, String)>>,
    }

    impl MemoryStore {
        fn new() -> Self {
            Self { values: Mutex::new(Vec::new()) }
        }
    }

    impl CredentialStore for MemoryStore {
        fn save_password(
            &self,
            service: &str,
            account: &str,
            password: &str,
        ) -> Result<(), CredentialError> {
            let mut values = self.values.lock().unwrap();
            values.retain(|(s, a, _)| !(s == service && a == account));
            values.push((service.to_string(), account.to_string(), password.to_string()));
            Ok(())
        }
        fn load_password(
            &self,
            service: &str,
            account: &str,
        ) -> Result<Option<String>, CredentialError> {
            let values = self.values.lock().unwrap();
            Ok(values
                .iter()
                .find(|(s, a, _)| s == service && a == account)
                .map(|(_, _, p)| p.clone()))
        }
        fn delete_password(&self, service: &str, account: &str) -> Result<(), CredentialError> {
            let mut values = self.values.lock().unwrap();
            values.retain(|(s, a, _)| !(s == service && a == account));
            Ok(())
        }
    }

    fn builtin_settings(_app_data: &Path) -> TorrentSettingsRecord {
        TorrentSettingsRecord {
            engine: TorrentEngine::Builtin,
            enabled: true,
            consent_acknowledged: true,
            builtin_listen_port: 0,
            builtin_dht: false,
            builtin_seed_policy: TorrentSeedPolicy::StopAfterImport,
            ..TorrentSettingsRecord::default()
        }
    }

    fn utorrent_settings() -> TorrentSettingsRecord {
        TorrentSettingsRecord {
            engine: TorrentEngine::UTorrent,
            enabled: true,
            consent_acknowledged: true,
            endpoint_host: "127.0.0.1".to_string(),
            endpoint_port: 8080,
            endpoint_base_path: "/gui/".to_string(),
            ..TorrentSettingsRecord::default()
        }
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn factory_starts_embedded_for_builtin_with_app_data_dirs() {
        let temp = tempdir().unwrap();
        let manager = EmbeddedEngineManager::new();
        let store = MemoryStore::new();
        let settings = builtin_settings(temp.path());
        let client = resolve_torrent_client(&manager, temp.path(), &store, &settings)
            .await
            .expect("embedded client");
        assert_eq!(client.engine(), TorrentEngine::Builtin);
        assert!(manager.is_running().await);
        assert!(temp.path().join("torrents").join("session").is_dir());
        assert!(temp.path().join("torrents").is_dir());
        client.as_client().test_connection().await.expect("embedded engine operational");
        // Second resolve reuses the same running engine.
        let again = resolve_torrent_client(&manager, temp.path(), &store, &settings)
            .await
            .expect("embedded client reused");
        assert!(matches!(again, ActiveTorrentClient::Builtin(_)));
        manager.shutdown().await;
        assert!(!manager.is_running().await);
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn factory_restarts_embedded_when_engine_settings_change_and_shuts_down() {
        let temp = tempdir().unwrap();
        let manager = EmbeddedEngineManager::new();
        let store = MemoryStore::new();
        let mut settings = builtin_settings(temp.path());
        let first = resolve_torrent_client(&manager, temp.path(), &store, &settings)
            .await
            .expect("first engine");
        let first_handle = manager.snapshot().await.expect("slot present");
        manager.shutdown().await;
        drop(first);
        assert!(first_handle.test_connection().await.is_err(), "shutdown stops the old engine");
        assert!(!manager.is_running().await);

        // Changed engine-affecting setting starts a fresh engine and works.
        settings.builtin_dht = true;
        let second = resolve_torrent_client(&manager, temp.path(), &store, &settings)
            .await
            .expect("restarted engine");
        second.as_client().test_connection().await.expect("new engine operational");
        manager.shutdown().await;
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn factory_picks_utorrent_when_selected_and_keeps_embedded_stopped() {
        let temp = tempdir().unwrap();
        let manager = EmbeddedEngineManager::new();
        let store = MemoryStore::new();
        // Without stored credentials the uTorrent path fails typed, never Embedded.
        let missing =
            resolve_torrent_client(&manager, temp.path(), &store, &utorrent_settings()).await;
        assert!(matches!(missing, Err(TorrentError::InvalidConfig(_))));
        assert!(!manager.is_running().await);

        store.save_password(UTORRENT_SERVICE, UTORRENT_USERNAME_ACCOUNT, "admin").unwrap();
        store.save_password(UTORRENT_SERVICE, UTORRENT_PASSWORD_ACCOUNT, "secret").unwrap();
        let client = resolve_torrent_client(&manager, temp.path(), &store, &utorrent_settings())
            .await
            .expect("utorrent client");
        assert_eq!(client.engine(), TorrentEngine::UTorrent);
        assert!(matches!(client, ActiveTorrentClient::UTorrent(_)));
        assert!(!manager.is_running().await);

        // And a running embedded engine is retired when switching to uTorrent.
        let embedded =
            resolve_torrent_client(&manager, temp.path(), &store, &builtin_settings(temp.path()))
                .await
                .expect("embedded engine");
        let handle = manager.snapshot().await.expect("slot");
        drop(embedded);
        let _ = resolve_torrent_client(&manager, temp.path(), &store, &utorrent_settings())
            .await
            .expect("utorrent client again");
        assert!(!manager.is_running().await);
        assert!(handle.test_connection().await.is_err());
    }

    struct RecordingClient {
        paused: Mutex<Vec<String>>,
        fail: bool,
    }

    impl TorrentClient for RecordingClient {
        fn test_connection(&self) -> TorrentFuture<'_, ()> {
            Box::pin(async { Ok(()) })
        }
        fn add_url<'a>(&'a self, _source: &'a str) -> TorrentFuture<'a, Option<String>> {
            Box::pin(async { Ok(None) })
        }
        fn list_torrents(&self) -> TorrentFuture<'_, Vec<crate::torrent::Torrent>> {
            Box::pin(async { Ok(Vec::new()) })
        }
        fn get_files<'a>(
            &'a self,
            _hash: &'a str,
        ) -> TorrentFuture<'a, Vec<crate::torrent::TorrentFile>> {
            Box::pin(async { Ok(Vec::new()) })
        }
        fn get_props<'a>(&'a self, _hash: &'a str) -> TorrentFuture<'a, serde_json::Value> {
            Box::pin(async { Ok(serde_json::json!({})) })
        }
        fn start_torrents<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
            Box::pin(async { Ok(()) })
        }
        fn stop_torrents<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
            Box::pin(async { Ok(()) })
        }
        fn pause_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
            Box::pin(async move {
                if self.fail {
                    return Err(TorrentError::ApiError("pause failed".to_string()));
                }
                self.paused.lock().unwrap().extend_from_slice(hashes);
                Ok(())
            })
        }
        fn unpause_torrents<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
            Box::pin(async { Ok(()) })
        }
        fn remove_torrents<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
            Box::pin(async { Ok(()) })
        }
        fn remove_torrents_and_data<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
            Box::pin(async {
                Err(TorrentError::ApiError("data deletion must never be called".to_string()))
            })
        }
        fn set_file_priorities<'a>(
            &'a self,
            _hash: &'a str,
            _priority: crate::torrent::FilePriority,
            _file_indices: &'a [usize],
        ) -> TorrentFuture<'a, ()> {
            Box::pin(async { Ok(()) })
        }
    }

    #[tokio::test]
    async fn switch_pause_is_best_effort_and_never_removes() {
        let client = RecordingClient { paused: Mutex::new(Vec::new()), fail: false };
        let hashes = vec!["A".to_string(), "B".to_string()];
        assert!(pause_active_best_effort(Some(&client), &hashes).await);
        assert_eq!(*client.paused.lock().unwrap(), hashes);

        let failing = RecordingClient { paused: Mutex::new(Vec::new()), fail: true };
        assert!(!pause_active_best_effort(Some(&failing), &hashes).await);
        assert!(!pause_active_best_effort(None, &hashes).await);
        assert!(!pause_active_best_effort(Some(&client), &[]).await);
    }

    #[test]
    fn key_tracks_only_engine_affecting_fields() {
        let temp = tempdir().unwrap();
        let base = builtin_settings(temp.path());
        let key = EmbeddedEngineKey::from_settings(&base, temp.path());
        let mut other = base.clone();
        other.builtin_seed_policy = TorrentSeedPolicy::KeepSeeding;
        other.endpoint_port = 9999;
        // Seed policy is applied by the import layer, not the engine session.
        assert_eq!(EmbeddedEngineKey::from_settings(&other, temp.path()), key);
        other.builtin_listen_port = 6881;
        assert_ne!(EmbeddedEngineKey::from_settings(&other, temp.path()), key);

        let mut proxy_changed = base.clone();
        proxy_changed.builtin_socks_proxy_url = Some("socks5h://127.0.0.1:1080".to_string());
        assert_ne!(EmbeddedEngineKey::from_settings(&proxy_changed, temp.path()), key);

        let mut bind_changed = base.clone();
        bind_changed.builtin_bind_ip = Some("127.0.0.1".to_string());
        assert_ne!(EmbeddedEngineKey::from_settings(&bind_changed, temp.path()), key);
    }
}
