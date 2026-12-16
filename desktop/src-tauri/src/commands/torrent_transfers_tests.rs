use super::*;
use crate::commands::addon_consent::{set_addon_consent, set_addon_torrent_consent};
use crate::commands::torrent_settings::{
    TORRENT_CONSENT_ACKNOWLEDGED_SETTING_KEY, TORRENT_ENABLED_SETTING_KEY,
};
use crate::repository::LibraryRepository;
use crate::torrent::{info_hash_from_magnet, FilePriority, TorrentClientSettings, UTorrentClient};
use std::future::Future;
use std::io::{Read, Write};
use std::net::TcpListener;
use std::sync::Mutex;
use std::thread;
const HASH: &str = "8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70";
const HASH2: &str = "1a2b3c4d5e6f7a8b9c0d1e2f3a4b5c6d7e8f9a0b";
const HASH3: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
const USER_HASH: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
const ADDON_A: &str = "aaaaaaaaaaaaaaaa";
const ADDON_B: &str = "bbbbbbbbbbbbbbbb";
const TRACKER: &str = "https://tracker-a.example/announce";
fn run<T>(future: impl Future<Output = T>) -> T {
    tauri::async_runtime::block_on(future)
}
fn test_connection() -> Connection {
    let conn = Connection::open_in_memory().unwrap();
    conn.execute_batch(include_str!("../../migrations/0001_init.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0004_desktop_feature_parity.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0018_addon_consent.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0023_torrent_transfers.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0024_torrent_import.sql")).unwrap();
    conn
}
fn test_repo() -> LibraryRepository {
    LibraryRepository::new(test_connection())
}
fn set_bool_setting(repo: &LibraryRepository, key: &str, value: bool) {
    let raw = serde_json::to_string(&value).unwrap();
    repo.connection()
        .execute(
            "INSERT INTO app_settings (key, value_json, updated_at) VALUES (?1, ?2, 'test')
             ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json",
            params![key, raw],
        )
        .unwrap();
}
fn enable_all(repo: &LibraryRepository, addon_id: &str) {
    set_bool_setting(repo, TORRENT_ENABLED_SETTING_KEY, true);
    set_bool_setting(repo, TORRENT_CONSENT_ACKNOWLEDGED_SETTING_KEY, true);
    set_addon_torrent_consent(repo.connection(), addon_id, true, 1).unwrap();
}
fn sample_input(addon_id: &str, hash: &str) -> StartTorrentTransferInput {
    StartTorrentTransferInput {
        addon_id: addon_id.to_string(),
        book_id: Some("gutenberg:1342".to_string()),
        info_hash: hash.to_string(),
        name: Some("Example Torrents".to_string()),
        title: Some("Moby Dick, EPUB".to_string()),
        format_hint: Some("EPUB".to_string()),
        file_idx: None,
        file_must_include: Some("moby-dick.epub".to_string()),
        sources: vec![TRACKER.to_string()],
    }
}
fn sample_request(addon_id: &str, hash: &str) -> ValidatedStartRequest {
    validate_start_request(sample_input(addon_id, hash)).unwrap()
}
fn file(name: &str) -> TorrentFile {
    TorrentFile {
        name: name.to_string(),
        size_bytes: 1024,
        downloaded_bytes: 0,
        priority: FilePriority::Normal,
    }
}
fn live_torrent(
    hash: &str,
    status: TorrentStatus,
    status_bits: u32,
    progress_permille: u32,
) -> Torrent {
    Torrent {
        hash: hash.to_ascii_uppercase(),
        status_bits,
        status,
        name: "Moby Dick.epub".to_string(),
        size_bytes: 2048,
        progress_permille,
        progress_percent: f64::from(progress_permille) / 10.0,
        downloaded_bytes: 512,
        uploaded_bytes: 0,
        ratio_permille: 0,
        upload_speed_bps: 512,
        download_speed_bps: 1024,
        eta_seconds: 60,
        label: String::new(),
        download_url: None,
        status_message: None,
        added_at: Some(1000),
        completed_at: None,
        save_path: Some("/downloads".to_string()),
    }
}
#[derive(Default)]
struct FakeState {
    add_urls: Vec<String>,
    priorities: Vec<(String, FilePriority, Vec<usize>)>,
    paused: Vec<Vec<String>>,
    unpaused: Vec<Vec<String>>,
    removed: Vec<Vec<String>>,
    removed_with_data: Vec<Vec<String>>,
    torrents: Vec<Torrent>,
    files: Vec<TorrentFile>,
    add_error: Option<TorrentError>,
}
#[derive(Default)]
struct FakeTorrentClient {
    state: Mutex<FakeState>,
}
impl FakeTorrentClient {
    fn with_files(files: Vec<TorrentFile>) -> Self {
        let client = Self::default();
        client.state.lock().unwrap().files = files;
        client
    }
    fn snapshot(&self) -> std::sync::MutexGuard<'_, FakeState> {
        self.state.lock().unwrap()
    }
}
fn normalized(hashes: &[String]) -> Vec<String> {
    hashes.iter().map(|hash| hash.to_ascii_uppercase()).collect()
}
impl TorrentClient for FakeTorrentClient {
    fn test_connection(&self) -> crate::torrent::TorrentFuture<'_, ()> {
        Box::pin(async { Ok(()) })
    }
    fn add_url<'a>(&'a self, source: &'a str) -> crate::torrent::TorrentFuture<'a, Option<String>> {
        Box::pin(async move {
            let mut state = self.state.lock().unwrap();
            state.add_urls.push(source.to_string());
            if let Some(error) = state.add_error.clone() {
                return Err(error);
            }
            Ok(info_hash_from_magnet(source))
        })
    }
    fn list_torrents(&self) -> crate::torrent::TorrentFuture<'_, Vec<Torrent>> {
        Box::pin(async move { Ok(self.state.lock().unwrap().torrents.clone()) })
    }
    fn get_files<'a>(
        &'a self,
        _hash: &'a str,
    ) -> crate::torrent::TorrentFuture<'a, Vec<TorrentFile>> {
        Box::pin(async move { Ok(self.state.lock().unwrap().files.clone()) })
    }
    fn get_props<'a>(
        &'a self,
        _hash: &'a str,
    ) -> crate::torrent::TorrentFuture<'a, serde_json::Value> {
        Box::pin(async { Ok(serde_json::json!({})) })
    }
    fn start_torrents<'a>(
        &'a self,
        _hashes: &'a [String],
    ) -> crate::torrent::TorrentFuture<'a, ()> {
        Box::pin(async { Ok(()) })
    }
    fn stop_torrents<'a>(&'a self, _hashes: &'a [String]) -> crate::torrent::TorrentFuture<'a, ()> {
        Box::pin(async { Ok(()) })
    }
    fn pause_torrents<'a>(&'a self, hashes: &'a [String]) -> crate::torrent::TorrentFuture<'a, ()> {
        Box::pin(async move {
            self.state.lock().unwrap().paused.push(normalized(hashes));
            Ok(())
        })
    }
    fn unpause_torrents<'a>(
        &'a self,
        hashes: &'a [String],
    ) -> crate::torrent::TorrentFuture<'a, ()> {
        Box::pin(async move {
            self.state.lock().unwrap().unpaused.push(normalized(hashes));
            Ok(())
        })
    }
    fn remove_torrents<'a>(
        &'a self,
        hashes: &'a [String],
    ) -> crate::torrent::TorrentFuture<'a, ()> {
        Box::pin(async move {
            self.state.lock().unwrap().removed.push(normalized(hashes));
            Ok(())
        })
    }
    fn remove_torrents_and_data<'a>(
        &'a self,
        hashes: &'a [String],
    ) -> crate::torrent::TorrentFuture<'a, ()> {
        Box::pin(async move {
            self.state.lock().unwrap().removed_with_data.push(normalized(hashes));
            Ok(())
        })
    }
    fn set_file_priorities<'a>(
        &'a self,
        hash: &'a str,
        priority: FilePriority,
        file_indices: &'a [usize],
    ) -> crate::torrent::TorrentFuture<'a, ()> {
        Box::pin(async move {
            self.state.lock().unwrap().priorities.push((
                hash.to_ascii_uppercase(),
                priority,
                file_indices.to_vec(),
            ));
            Ok(())
        })
    }
}
#[test]
fn validates_inputs_and_rebuilds_magnet_from_validated_fields_only() {
    let mut input = sample_input(ADDON_A, &HASH.to_uppercase());
    input.sources = vec![TRACKER.to_string(), TRACKER.to_string()];
    let request = validate_start_request(input).unwrap();
    assert_eq!(request.info_hash, HASH);
    assert_eq!(request.format_hint.as_deref(), Some("epub"));
    assert_eq!(request.sources, vec![TRACKER.to_string()]);
    let magnet = build_magnet(&request.info_hash, &request.sources).unwrap();
    assert_eq!(
        magnet,
        format!("magnet:?xt=urn:btih:{HASH}&tr=https%3A%2F%2Ftracker-a.example%2Fannounce")
    );
    assert!(!magnet.contains("Example Torrents"));
    assert!(!magnet.contains("Moby"));
    assert!(!magnet.contains("dn="));
    // A raw magnet in infoHash is rejected, never forwarded.
    let mut raw = sample_input(ADDON_A, HASH);
    raw.info_hash = format!("magnet:?xt=urn:btih:{HASH}");
    assert_eq!(validate_start_request(raw).unwrap_err().code, "TORRENT_INVALID_INPUT");
    // Non-http(s) trackers are rejected at the addon boundary.
    for bad in [
        "magnet:?xt=urn:btih:0000000000000000000000000000000000000000",
        "javascript:alert(1)",
        "file:///C:/secret",
        "udp://tracker.example:80/announce",
    ] {
        let mut input = sample_input(ADDON_A, HASH);
        input.sources = vec![bad.to_string()];
        assert_eq!(
            validate_start_request(input).unwrap_err().code,
            "TORRENT_INVALID_INPUT",
            "source {bad}"
        );
    }
    // Magnet builder accepts validated http(s)/udp trackers and rejects others.
    let udp = "udp://tracker.example:80/announce".to_string();
    let built = build_magnet(HASH, &[udp.clone()]).unwrap();
    assert!(built.contains("&tr=udp%3A%2F%2Ftracker.example%3A80%2Fannounce"));
    assert!(build_magnet(HASH, &["file:///tmp/x".to_string()]).is_err());
    // Bounds.
    let mut too_many = sample_input(ADDON_A, HASH);
    too_many.sources = (0..33).map(|i| format!("https://t{i}.example/announce")).collect();
    assert_eq!(validate_start_request(too_many).unwrap_err().code, "TORRENT_INVALID_INPUT");
    let mut bad_idx = sample_input(ADDON_A, HASH);
    bad_idx.file_idx = Some(10_001);
    assert_eq!(validate_start_request(bad_idx).unwrap_err().code, "TORRENT_INVALID_INPUT");
    let mut long_title = sample_input(ADDON_A, HASH);
    long_title.title = Some("x".repeat(2049));
    assert_eq!(validate_start_request(long_title).unwrap_err().code, "TORRENT_INVALID_INPUT");
    // Unknown fields (for example raw `magnet`) are rejected by serde.
    let raw_json = serde_json::json!({
        "addonId": ADDON_A,
        "infoHash": HASH,
        "magnet": format!("magnet:?xt=urn:btih:{HASH}")
    });
    assert!(serde_json::from_value::<StartTorrentTransferInput>(raw_json).is_err());
}
#[test]
fn start_gates_reject_disabled_missing_consent_and_missing_addon_consent() {
    let repo = test_repo();
    let disabled = prepare_start(&repo, sample_input(ADDON_A, HASH)).unwrap_err();
    assert_eq!(disabled.code, "TORRENT_DISABLED");
    set_bool_setting(&repo, TORRENT_ENABLED_SETTING_KEY, true);
    set_addon_torrent_consent(repo.connection(), ADDON_A, true, 1).unwrap();
    let no_ack = prepare_start(&repo, sample_input(ADDON_A, HASH)).unwrap_err();
    assert_eq!(no_ack.code, "TORRENT_CONSENT_ACKNOWLEDGEMENT_REQUIRED");
    set_bool_setting(&repo, TORRENT_ENABLED_SETTING_KEY, false);
    set_bool_setting(&repo, TORRENT_CONSENT_ACKNOWLEDGED_SETTING_KEY, true);
    assert_eq!(
        prepare_start(&repo, sample_input(ADDON_A, HASH)).unwrap_err().code,
        "TORRENT_DISABLED"
    );
    enable_all(&repo, ADDON_B);
    // Withdraw A's torrent consent so only the per-addon gate is missing.
    set_addon_torrent_consent(repo.connection(), ADDON_A, false, 2).unwrap();
    let no_addon = prepare_start(&repo, sample_input(ADDON_A, HASH)).unwrap_err();
    assert_eq!(no_addon.code, "TORRENT_ADDON_CONSENT_REQUIRED");
    // Stream consent alone never satisfies torrent gating.
    set_addon_consent(repo.connection(), ADDON_A, true, 1).unwrap();
    assert_eq!(
        prepare_start(&repo, sample_input(ADDON_A, HASH)).unwrap_err().code,
        "TORRENT_ADDON_CONSENT_REQUIRED"
    );
    enable_all(&repo, ADDON_A);
    assert!(matches!(
        prepare_start(&repo, sample_input(ADDON_A, HASH)).unwrap(),
        PreparedStart::New(_)
    ));
}
#[test]
fn start_flow_adds_rebuilt_magnet_selects_files_and_persists_registry() {
    let repo = test_repo();
    enable_all(&repo, ADDON_A);
    let client = FakeTorrentClient::with_files(vec![file("moby-dick.epub"), file("cover.jpg")]);
    let PreparedStart::New(request) = prepare_start(&repo, sample_input(ADDON_A, HASH)).unwrap()
    else {
        panic!("expected a new request");
    };
    run(add_transfer_to_client(&client, &request)).unwrap();
    let row = persist_started_transfer(repo.connection(), &request, 1000).unwrap();
    assert_eq!(row.last_status, TorrentTransferStatus::Queued);
    assert_eq!(row.addon_id, ADDON_A);
    assert_eq!(row.book_id.as_deref(), Some("gutenberg:1342"));
    assert_eq!(row.title.as_deref(), Some("Moby Dick, EPUB"));
    assert_eq!(row.file_must_include.as_deref(), Some("moby-dick.epub"));
    assert_eq!(row.format_hint.as_deref(), Some("epub"));
    assert_eq!(row.sources, vec![TRACKER.to_string()]);
    let state = client.snapshot();
    assert_eq!(
        state.add_urls,
        vec![format!("magnet:?xt=urn:btih:{HASH}&tr=https%3A%2F%2Ftracker-a.example%2Fannounce")]
    );
    assert_eq!(
        state.priorities,
        vec![
            (HASH.to_uppercase(), FilePriority::Skip, vec![0, 1]),
            (HASH.to_uppercase(), FilePriority::Normal, vec![0]),
        ]
    );
    assert!(state.removed.is_empty());
    drop(state);
    // Idempotent second start returns the existing registry row before any
    // network I/O, and persistence keeps a single row.
    assert!(matches!(
        prepare_start(&repo, sample_input(ADDON_A, HASH)).unwrap(),
        PreparedStart::Existing(existing) if existing.info_hash == HASH
    ));
    let again = persist_started_transfer(repo.connection(), &request, 2000).unwrap();
    assert_eq!(again.added_at, 1000);
    assert_eq!(load_transfer_rows(repo.connection()).unwrap().len(), 1);
    assert_eq!(client.snapshot().add_urls.len(), 1);
    // The DTO keeps the camelCase wire shape.
    let dto = row_to_dto(row);
    let json = serde_json::to_string(&dto).unwrap();
    assert!(json.contains("\"infoHash\""));
    assert!(json.contains("\"status\":\"queued\""));
    assert!(json.contains("\"addonId\""));
}
#[test]
fn start_selection_honors_file_idx_and_cleans_up_when_selection_fails() {
    let repo = test_repo();
    enable_all(&repo, ADDON_A);
    let client = FakeTorrentClient::with_files(vec![file("a.epub"), file("b.pdf"), file("c.pdf")]);
    let mut input = sample_input(ADDON_A, HASH);
    input.file_must_include = None;
    input.file_idx = Some(2);
    let PreparedStart::New(request) = prepare_start(&repo, input).unwrap() else {
        panic!("expected new");
    };
    run(add_transfer_to_client(&client, &request)).unwrap();
    let state = client.snapshot();
    assert_eq!(
        state.priorities,
        vec![
            (HASH.to_uppercase(), FilePriority::Skip, vec![0, 1, 2]),
            (HASH.to_uppercase(), FilePriority::Normal, vec![2]),
        ]
    );
    drop(state);
    // A missing file match fails and removes the just-added torrent while
    // keeping data; no registry row is persisted by the flow.
    let empty_client = FakeTorrentClient::with_files(vec![file("only.pdf")]);
    let PreparedStart::New(request) = prepare_start(&repo, sample_input(ADDON_A, HASH2)).unwrap()
    else {
        panic!("expected new");
    };
    let error = run(add_transfer_to_client(&empty_client, &request)).unwrap_err();
    assert_eq!(error.code, "TORRENT_INVALID_INPUT");
    assert_eq!(empty_client.snapshot().removed, vec![vec![HASH2.to_uppercase()]]);
    assert!(empty_client.snapshot().removed_with_data.is_empty());
    assert!(load_transfer_row(repo.connection(), HASH2).unwrap().is_none());
}
#[test]
fn reconcile_matches_registry_by_hash_across_restart_and_ignores_user_torrents() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("nexo.db");
    {
        let conn = Connection::open(&path).unwrap();
        conn.execute_batch(include_str!("../../migrations/0001_init.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0004_desktop_feature_parity.sql"))
            .unwrap();
        conn.execute_batch(include_str!("../../migrations/0018_addon_consent.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0023_torrent_transfers.sql")).unwrap();
        conn.execute_batch(include_str!("../../migrations/0024_torrent_import.sql")).unwrap();
        let repo = LibraryRepository::new(conn);
        enable_all(&repo, ADDON_A);
        let request = sample_request(ADDON_A, HASH);
        persist_started_transfer(repo.connection(), &request, 1000).unwrap();
    }
    // Reopen: simulated app restart. The registry row survives, and the
    // client list includes both the NEXO transfer and a user-added torrent.
    let conn = Connection::open(&path).unwrap();
    let rows = load_transfer_rows(&conn).unwrap();
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].last_status, TorrentTransferStatus::Queued);
    let client = FakeTorrentClient::default();
    {
        let mut state = client.snapshot();
        state.torrents = vec![
            live_torrent(HASH, TorrentStatus::Downloading, 1, 250),
            live_torrent(USER_HASH, TorrentStatus::Seeding, 1, 1000),
        ];
    }
    let updated = run(fetch_and_reconcile(&client, rows, 2000)).unwrap();
    assert_eq!(updated.len(), 1);
    assert_eq!(updated[0].last_status, TorrentTransferStatus::Downloading);
    assert_eq!(updated[0].progress_percent, 25.0);
    assert_eq!(updated[0].downloaded_bytes, 512);
    assert_eq!(updated[0].total_bytes, 2048);
    assert_eq!(updated[0].download_speed_bps, 1024);
    assert_eq!(updated[0].upload_speed_bps, 512);
    assert_eq!(updated[0].eta_seconds, 60);
    persist_row_snapshot(&conn, &updated[0]).unwrap();
    // User-added torrent was neither adopted nor touched.
    assert_eq!(load_transfer_rows(&conn).unwrap().len(), 1);
    assert!(load_transfer_row(&conn, USER_HASH).unwrap().is_none());
    assert!(client.snapshot().paused.is_empty());
    assert!(client.snapshot().removed.is_empty());
    // Restart again: last reconciled snapshot persisted.
    drop(conn);
    let reopened = Connection::open(&path).unwrap();
    let rows = load_transfer_rows(&reopened).unwrap();
    assert_eq!(rows[0].last_status, TorrentTransferStatus::Downloading);
    assert_eq!(rows[0].progress_percent, 25.0);
    // A registry transfer missing from the client list becomes a typed error.
    let empty_client = FakeTorrentClient::default();
    let reconciled = run(fetch_and_reconcile(&empty_client, rows, 3000)).unwrap();
    assert_eq!(reconciled[0].last_status, TorrentTransferStatus::Error);
    assert_eq!(reconciled[0].error_code.as_deref(), Some(ERROR_CODE_NOT_IN_CLIENT));
}
#[test]
fn progress_mapping_covers_every_status_and_keeps_terminal_rows() {
    let mut row = TorrentTransferRow {
        info_hash: HASH.to_string(),
        addon_id: ADDON_A.to_string(),
        book_id: None,
        name: None,
        title: None,
        format_hint: None,
        file_idx: None,
        file_must_include: None,
        sources: vec![],
        added_at: 1,
        last_status: TorrentTransferStatus::Queued,
        error_code: None,
        progress_percent: 0.0,
        downloaded_bytes: 0,
        total_bytes: 0,
        download_speed_bps: 0,
        upload_speed_bps: 0,
        eta_seconds: 0,
        updated_at: 1,
        import_status: TorrentImportStatus::Pending,
        import_error_code: None,
        import_book_id: None,
        import_file_name: None,
        import_attempted_at: None,
        imported_at: None,
    };
    let cases = [
        (TorrentStatus::Queued, 64, 0, TorrentTransferStatus::Queued),
        (TorrentStatus::Checking, 2, 0, TorrentTransferStatus::Checking),
        (TorrentStatus::Paused, 32, 500, TorrentTransferStatus::Paused),
        (TorrentStatus::Error, 16, 100, TorrentTransferStatus::Error),
        (TorrentStatus::Seeding, 1, 1000, TorrentTransferStatus::Seeding),
        (TorrentStatus::Done, 8, 1000, TorrentTransferStatus::Done),
        (TorrentStatus::Downloading, 1, 500, TorrentTransferStatus::Downloading),
    ];
    for (client_status, bits, permille, expected) in cases {
        let torrent = live_torrent(HASH, client_status, bits, permille);
        apply_torrent_snapshot(&mut row, Some(&torrent), 10);
        assert_eq!(row.last_status, expected, "{client_status:?}");
        if client_status == TorrentStatus::Error {
            assert_eq!(row.error_code.as_deref(), Some(ERROR_CODE_CLIENT_ERROR));
        } else {
            assert_eq!(row.error_code, None);
        }
    }
    row.last_status = TorrentTransferStatus::Done;
    apply_torrent_snapshot(&mut row, None, 20);
    assert_eq!(row.last_status, TorrentTransferStatus::Done);
    row.last_status = TorrentTransferStatus::Paused;
    apply_torrent_snapshot(&mut row, None, 30);
    assert_eq!(row.last_status, TorrentTransferStatus::Error);
    assert_eq!(row.error_code.as_deref(), Some(ERROR_CODE_NOT_IN_CLIENT));
    assert_eq!(row.download_speed_bps, 0);
}
#[test]
fn pause_resume_cancel_are_idempotent_and_cancel_keeps_data() {
    let repo = test_repo();
    enable_all(&repo, ADDON_A);
    let request = sample_request(ADDON_A, HASH);
    persist_started_transfer(repo.connection(), &request, 1000).unwrap();
    let client = FakeTorrentClient::default();
    // Pause once, then a repeat is a no-op with no second client call.
    let PauseDecision::NeedsClient(target) = pause_decision(repo.connection(), HASH).unwrap()
    else {
        panic!("expected pause call");
    };
    run(client.pause_torrents(&[target])).unwrap();
    apply_pause(repo.connection(), HASH, 2000).unwrap();
    let paused = load_transfer_row(repo.connection(), HASH).unwrap().unwrap();
    assert_eq!(paused.last_status, TorrentTransferStatus::Paused);
    assert_eq!(paused.download_speed_bps, 0);
    assert!(matches!(pause_decision(repo.connection(), HASH).unwrap(), PauseDecision::NoOp));
    assert_eq!(client.snapshot().paused, vec![vec![HASH.to_uppercase()]]);
    // Resume once, then repeat is a no-op.
    let ResumeDecision::NeedsClient(target) = resume_decision(repo.connection(), HASH).unwrap()
    else {
        panic!("expected resume call");
    };
    run(client.unpause_torrents(&[target])).unwrap();
    apply_resume(repo.connection(), HASH, 3000).unwrap();
    let resumed = load_transfer_row(repo.connection(), HASH).unwrap().unwrap();
    assert_eq!(resumed.last_status, TorrentTransferStatus::Queued);
    assert!(matches!(resume_decision(repo.connection(), HASH).unwrap(), ResumeDecision::NoOp));
    assert_eq!(client.snapshot().unpaused, vec![vec![HASH.to_uppercase()]]);
    // Cancel removes keeping data, deletes only the registry row.
    run(client.remove_torrents(&[HASH.to_string()])).unwrap();
    assert!(delete_transfer_row(repo.connection(), HASH).unwrap());
    assert!(load_transfer_row(repo.connection(), HASH).unwrap().is_none());
    assert_eq!(client.snapshot().removed, vec![vec![HASH.to_uppercase()]]);
    assert!(client.snapshot().removed_with_data.is_empty());
    assert!(!delete_transfer_row(repo.connection(), HASH).unwrap());
    // Unknown hash is rejected, never touched in the client.
    let error = pause_decision(repo.connection(), HASH2).unwrap_err();
    assert_eq!(error.code, "TORRENT_TRANSFER_NOT_FOUND");
    assert_eq!(client.snapshot().paused.len(), 1);
}
#[test]
fn stop_all_and_addon_withdrawal_only_pause_registry_hashes() {
    let repo = test_repo();
    enable_all(&repo, ADDON_A);
    enable_all(&repo, ADDON_B);
    let mut row_a =
        persist_started_transfer(repo.connection(), &sample_request(ADDON_A, HASH), 1000).unwrap();
    let row_b =
        persist_started_transfer(repo.connection(), &sample_request(ADDON_B, HASH2), 1000).unwrap();
    let mut row_done =
        persist_started_transfer(repo.connection(), &sample_request(ADDON_A, HASH3), 1000).unwrap();
    row_a.last_status = TorrentTransferStatus::Downloading;
    persist_row_snapshot(repo.connection(), &row_a).unwrap();
    row_done.last_status = TorrentTransferStatus::Done;
    persist_row_snapshot(repo.connection(), &row_done).unwrap();
    assert_eq!(row_b.last_status, TorrentTransferStatus::Queued);
    let client = FakeTorrentClient::default();
    {
        let mut state = client.snapshot();
        state.torrents = vec![
            live_torrent(HASH, TorrentStatus::Downloading, 1, 200),
            live_torrent(HASH2, TorrentStatus::Queued, 64, 0),
            live_torrent(USER_HASH, TorrentStatus::Seeding, 1, 1000),
        ];
    }
    // Per-addon withdrawal stops only that addon's active registry hashes.
    let addon_targets = stop_target_hashes(repo.connection(), Some(ADDON_A)).unwrap();
    assert_eq!(addon_targets, vec![HASH.to_string()]);
    run(client.pause_torrents(&addon_targets)).unwrap();
    apply_stop(repo.connection(), &addon_targets, 2000).unwrap();
    assert_eq!(
        load_transfer_row(repo.connection(), HASH).unwrap().unwrap().last_status,
        TorrentTransferStatus::Paused
    );
    assert_eq!(
        load_transfer_row(repo.connection(), HASH2).unwrap().unwrap().last_status,
        TorrentTransferStatus::Queued
    );
    // Repeat withdrawal is idempotent and performs no client call.
    assert!(stop_target_hashes(repo.connection(), Some(ADDON_A)).unwrap().is_empty());
    // Global stopAll pauses the remaining active registry hash only.
    let all_targets = stop_target_hashes(repo.connection(), None).unwrap();
    assert_eq!(all_targets, vec![HASH2.to_string()]);
    run(client.pause_torrents(&all_targets)).unwrap();
    apply_stop(repo.connection(), &all_targets, 3000).unwrap();
    assert!(stop_target_hashes(repo.connection(), None).unwrap().is_empty());
    let state = client.snapshot();
    assert_eq!(state.paused, vec![vec![HASH.to_uppercase()], vec![HASH2.to_uppercase()]]);
    assert!(!state.paused.iter().flatten().any(|hash| hash == USER_HASH));
    assert!(state.removed.is_empty());
    assert!(state.removed_with_data.is_empty());
    assert!(state.unpaused.is_empty());
}
#[test]
fn finished_transfers_expose_the_t12_import_handoff_snapshot() {
    let repo = test_repo();
    enable_all(&repo, ADDON_A);
    let mut row =
        persist_started_transfer(repo.connection(), &sample_request(ADDON_A, HASH), 1000).unwrap();
    row.last_status = TorrentTransferStatus::Done;
    row.progress_percent = 100.0;
    persist_row_snapshot(repo.connection(), &row).unwrap();
    persist_started_transfer(repo.connection(), &sample_request(ADDON_A, HASH2), 1000).unwrap();
    let finished = finished_transfers_for_import(repo.connection()).unwrap();
    assert_eq!(finished.len(), 1);
    assert_eq!(finished[0].info_hash, HASH);
    assert_eq!(finished[0].book_id.as_deref(), Some("gutenberg:1342"));
    assert_eq!(finished[0].file_must_include.as_deref(), Some("moby-dick.epub"));
    assert_eq!(finished[0].addon_id, ADDON_A);
}
#[test]
fn loopback_mock_utorrent_start_and_progress_flow() {
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::Arc;
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let addr = listener.local_addr().unwrap();
    listener.set_nonblocking(true).unwrap();
    let requests: Arc<Mutex<Vec<String>>> = Arc::new(Mutex::new(Vec::new()));
    let shutdown = Arc::new(AtomicBool::new(false));
    let recorded = Arc::clone(&requests);
    let stop = Arc::clone(&shutdown);
    let handle = thread::spawn(move || {
        while !stop.load(Ordering::Relaxed) {
            match listener.accept() {
                Ok((mut stream, _)) => {
                    stream.set_nonblocking(false).unwrap();
                    let mut buffer = [0u8; 8192];
                    let read = stream.read(&mut buffer).unwrap_or(0);
                    let head = String::from_utf8_lossy(&buffer[..read]).to_string();
                    let first = head.lines().next().unwrap_or("").to_string();
                    let target = first.split_whitespace().nth(1).unwrap_or("").to_string();
                    recorded.lock().unwrap().push(target.clone());
                    let (headers, body) = if target.starts_with("/gui/token.html") {
                        (
                            "Content-Type: text/html\r\nSet-Cookie: GUID=guid-1; path=/"
                                .to_string(),
                            "<div id='token'>tok-1</div>".to_string(),
                        )
                    } else if target.contains("action=add-url") {
                        ("Content-Type: application/json".to_string(), "{\"build\":1}".to_string())
                    } else if target.contains("action=getfiles") {
                        let files = format!(
                            "{{\"files\":[[\"{}\",[[\"moby-dick.epub\",2048,0,2],[\"cover.jpg\",10,0,2]]]]}}",
                            HASH.to_uppercase()
                        );
                        ("Content-Type: application/json".to_string(), files)
                    } else if target.contains("action=setprio") {
                        ("Content-Type: application/json".to_string(), "{\"build\":1}".to_string())
                    } else if target.contains("list=1") {
                        let list = format!(
                            "{{\"build\":1,\"torrents\":[[\"{}\",1,\"Moby Dick.epub\",2048,500,1024,0,0,0,2048,30,\"\",0,0,0,0,0,0,0,\"\",0,\"\",0,0,0,0,\"/downloads\"]]}}",
                            HASH.to_uppercase()
                        );
                        ("Content-Type: application/json".to_string(), list)
                    } else {
                        ("Content-Type: application/json".to_string(), "{\"build\":1}".to_string())
                    };
                    let response = format!(
                        "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n{}\r\n\r\n{}",
                        body.len(),
                        headers,
                        body
                    );
                    let _ = stream.write_all(response.as_bytes());
                    let _ = stream.flush();
                }
                Err(error) if error.kind() == std::io::ErrorKind::WouldBlock => {
                    thread::sleep(Duration::from_millis(2));
                }
                Err(_) => break,
            }
        }
    });
    let endpoint = format!("http://{addr}/gui/");
    let client = UTorrentClient::from_settings(TorrentClientSettings::new(
        endpoint, "admin", "secret", false,
    ))
    .unwrap();
    let repo = test_repo();
    enable_all(&repo, ADDON_A);
    let PreparedStart::New(request) = prepare_start(&repo, sample_input(ADDON_A, HASH)).unwrap()
    else {
        panic!("expected new");
    };
    run(add_transfer_to_client(&client, &request)).unwrap();
    let row = persist_started_transfer(repo.connection(), &request, 1000).unwrap();
    let updated = run(fetch_and_reconcile(&client, vec![row], 2000)).unwrap();
    assert_eq!(updated[0].last_status, TorrentTransferStatus::Downloading);
    assert_eq!(updated[0].progress_percent, 50.0);
    assert_eq!(updated[0].download_speed_bps, 2048);
    persist_row_snapshot(repo.connection(), &updated[0]).unwrap();
    shutdown.store(true, Ordering::Relaxed);
    let _ = handle.join();
    let recorded = requests.lock().unwrap().clone();
    let add_request =
        recorded.iter().find(|target| target.contains("action=add-url")).expect("add-url request");
    assert!(add_request.contains("s=magnet%3A%3Fxt%3Durn%3Abtih%3A"));
    assert!(add_request.contains("tr%3Dhttps%253A%252F%252Ftracker-a.example%252Fannounce"));
    assert!(!add_request.contains("Moby"));
    let setprio_count = recorded.iter().filter(|target| target.contains("action=setprio")).count();
    assert_eq!(setprio_count, 2, "select_files sets skip-all then wanted normal");
    let list_request = recorded.iter().find(|target| target.contains("list=1")).unwrap();
    assert!(list_request.starts_with("/gui/?token=tok-1&"));
}
