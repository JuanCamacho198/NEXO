use super::*;
use crate::commands::torrent_transfers::{
    persist_row_snapshot, persist_started_transfer, validate_start_request,
    StartTorrentTransferInput,
};
use crate::torrent::{FilePriority, TorrentClient, TorrentError, TorrentFuture, TorrentStatus};
use rusqlite::Connection;
use std::future::Future;
use std::sync::Mutex;

const HASH: &str = "8f2a1c4b6d9e0f3a5c7b1d2e4f6a8c0b1d3e5f70";
const ADDON: &str = "aaaaaaaaaaaaaaaa";
const BOOK_ID: &str = "gutenberg:1342";

fn run<T>(future: impl Future<Output = T>) -> T {
    tauri::async_runtime::block_on(future)
}

fn test_connection() -> Connection {
    let conn = Connection::open_in_memory().unwrap();
    conn.execute_batch(include_str!("../../migrations/0001_init.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0002_books.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0004_desktop_feature_parity.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0005_hidden_books.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0011_book_metadata.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0035_book_provenance.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0037_torrent_transfers.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0038_torrent_import.sql")).unwrap();
    conn.execute_batch(include_str!("../../migrations/0039_torrent_failure_isolation.sql"))
        .unwrap();
    conn.execute_batch(include_str!("../../migrations/0040_torrent_improvements.sql")).unwrap();
    conn
}

fn test_repo() -> Mutex<LibraryRepository> {
    Mutex::new(LibraryRepository::new(test_connection()))
}

fn torrent_file(name: &str) -> TorrentFile {
    TorrentFile {
        name: name.to_string(),
        size_bytes: 16,
        downloaded_bytes: 16,
        priority: FilePriority::Normal,
    }
}

fn torrent_entry(hash: &str, name: &str, save_path: Option<&Path>) -> Torrent {
    Torrent {
        hash: hash.to_ascii_uppercase(),
        status_bits: 8,
        status: TorrentStatus::Done,
        name: name.to_string(),
        size_bytes: 2048,
        progress_permille: 1000,
        progress_percent: 100.0,
        downloaded_bytes: 2048,
        uploaded_bytes: 0,
        ratio_permille: 0,
        upload_speed_bps: 0,
        download_speed_bps: 0,
        eta_seconds: 0,
        label: String::new(),
        download_url: None,
        status_message: None,
        added_at: Some(1000),
        completed_at: Some(1500),
        save_path: save_path.map(|path| path.to_string_lossy().to_string()),
        peers_connected: None,
        peers_seen: None,
    }
}

fn seed_row(repo: &Mutex<LibraryRepository>, hash: &str) -> TorrentTransferRow {
    let request = validate_start_request(StartTorrentTransferInput {
        addon_id: ADDON.to_string(),
        book_id: Some(BOOK_ID.to_string()),
        info_hash: hash.to_string(),
        name: Some("Example Torrents".to_string()),
        title: Some("Moby Dick, EPUB".to_string()),
        format_hint: Some("epub".to_string()),
        file_idx: None,
        file_must_include: Some("moby-dick.epub".to_string()),
        sources: vec![],
    })
    .unwrap();
    let mut row = {
        let guard = repo.lock().unwrap();
        persist_started_transfer(guard.connection(), &request, 1000).unwrap()
    };
    row.last_status = TorrentTransferStatus::Done;
    row.progress_percent = 100.0;
    {
        let guard = repo.lock().unwrap();
        persist_row_snapshot(guard.connection(), &row).unwrap();
    }
    row
}

#[derive(Default)]
struct FakeClientState {
    torrents: Vec<Torrent>,
    files: Vec<TorrentFile>,
    get_files_error: Option<TorrentError>,
    list_calls: usize,
    get_files_calls: usize,
    paused: Vec<String>,
    pause_error: bool,
    removed: usize,
    removed_with_data: usize,
}

#[derive(Default)]
struct FakeClient {
    state: Mutex<FakeClientState>,
}

impl FakeClient {
    fn new(torrents: Vec<Torrent>, files: Vec<TorrentFile>) -> Self {
        let client = Self::default();
        {
            let mut state = client.state.lock().unwrap();
            state.torrents = torrents;
            state.files = files;
        }
        client
    }
}

impl TorrentClient for FakeClient {
    fn test_connection(&self) -> TorrentFuture<'_, ()> {
        Box::pin(async { Ok(()) })
    }
    fn add_url<'a>(&'a self, _source: &'a str) -> TorrentFuture<'a, Option<String>> {
        Box::pin(async { Ok(None) })
    }
    fn list_torrents(&self) -> TorrentFuture<'_, Vec<Torrent>> {
        Box::pin(async {
            let mut state = self.state.lock().unwrap();
            state.list_calls += 1;
            Ok(state.torrents.clone())
        })
    }
    fn get_files<'a>(&'a self, _hash: &'a str) -> TorrentFuture<'a, Vec<TorrentFile>> {
        Box::pin(async {
            let mut state = self.state.lock().unwrap();
            state.get_files_calls += 1;
            if let Some(error) = state.get_files_error.clone() {
                return Err(error);
            }
            Ok(state.files.clone())
        })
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
            let mut state = self.state.lock().unwrap();
            if state.pause_error {
                return Err(TorrentError::ApiError("pause failed".to_string()));
            }
            state.paused.extend_from_slice(hashes);
            Ok(())
        })
    }
    fn unpause_torrents<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async { Ok(()) })
    }
    fn remove_torrents<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move {
            self.state.lock().unwrap().removed += 1;
            Ok(())
        })
    }
    fn remove_torrents_and_data<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
        Box::pin(async move {
            self.state.lock().unwrap().removed_with_data += 1;
            Ok(())
        })
    }
    fn set_file_priorities<'a>(
        &'a self,
        _hash: &'a str,
        _priority: FilePriority,
        _file_indices: &'a [usize],
    ) -> TorrentFuture<'a, ()> {
        Box::pin(async { Ok(()) })
    }
}

#[test]
fn selection_honors_file_idx_must_include_and_epub_pdf_cbz_preference() {
    let files = vec![
        torrent_file("cover.jpg"),
        torrent_file("book.cbz"),
        torrent_file("book.pdf"),
        torrent_file("book.epub"),
    ];
    assert_eq!(select_torrent_file(&files, None, None).unwrap(), 3);
    let pdf_cbz = vec![torrent_file("a.cbz"), torrent_file("a.pdf")];
    assert_eq!(select_torrent_file(&pdf_cbz, None, None).unwrap(), 1);
    let cbz_pdf = vec![torrent_file("a.pdf"), torrent_file("a.cbz")];
    assert_eq!(select_torrent_file(&cbz_pdf, None, None).unwrap(), 0);
    let must = vec![
        torrent_file("nested/book.pdf"),
        torrent_file("nested/book.epub"),
        torrent_file("nested/book.cbz"),
    ];
    assert_eq!(select_torrent_file(&must, None, Some("BOOK")).unwrap(), 1);
    assert_eq!(select_torrent_file(&must, Some(0), Some("book.epub")).unwrap(), 0);
    assert_eq!(
        select_torrent_file(&must, Some(9), None).unwrap_err().code,
        ERROR_CODE_FILE_NOT_FOUND
    );
    assert_eq!(
        select_torrent_file(&must, None, Some("missing")).unwrap_err().code,
        ERROR_CODE_FILE_NOT_FOUND
    );
    let none_book = vec![torrent_file("notes.txt"), torrent_file("cover.jpg")];
    assert_eq!(
        select_torrent_file(&none_book, None, None).unwrap_err().code,
        ERROR_CODE_UNSUPPORTED_FORMAT
    );
    assert_eq!(select_torrent_file(&[], None, None).unwrap_err().code, ERROR_CODE_FILE_NOT_FOUND);
}

#[test]
fn locates_single_file_torrent_and_multi_file_nested_paths() {
    let dir = tempfile::tempdir().unwrap();
    let save_root = dir.path().join("downloads");
    fs::create_dir_all(save_root.join("Moby Dick")).unwrap();
    fs::write(save_root.join("Moby Dick.epub"), b"single-file").unwrap();
    fs::write(save_root.join("Moby Dick").join("nested.pdf"), b"pdf-bytes").unwrap();
    fs::write(save_root.join("Moby Dick").join("nested.epub"), b"epub-bytes").unwrap();
    let root_text = save_root.to_string_lossy().to_string();

    let single = locate_finished_file(
        &[torrent_file("Moby Dick.epub")],
        None,
        None,
        Some(&root_text),
        None,
        Some("Moby Dick.epub"),
    )
    .unwrap();
    assert_eq!(single.format, "epub");
    assert_eq!(single.file_name, "Moby Dick.epub");
    assert_eq!(fs::read(&single.path).unwrap(), b"single-file");

    let multi = locate_finished_file(
        &[torrent_file("nested.pdf"), torrent_file("nested.epub")],
        None,
        None,
        Some(&root_text),
        None,
        Some("Moby Dick"),
    )
    .unwrap();
    assert_eq!(multi.format, "epub");
    assert_eq!(multi.file_name, "nested.epub");
    assert!(multi.path.starts_with(fs::canonicalize(&save_root).unwrap()));

    // Nested path under the torrent name when get_files omits the folder.
    let nested_by_idx = locate_finished_file(
        &[torrent_file("nested.pdf")],
        Some(0),
        None,
        Some(&root_text),
        None,
        Some("Moby Dick"),
    )
    .unwrap();
    assert_eq!(nested_by_idx.format, "pdf");
    assert_eq!(fs::read(&nested_by_idx.path).unwrap(), b"pdf-bytes");

    // Missing file after completion is a typed not-found error.
    let missing = locate_finished_file(
        &[torrent_file("not-there.epub")],
        None,
        None,
        Some(&root_text),
        None,
        Some("Moby Dick"),
    )
    .unwrap_err();
    assert_eq!(missing.code, ERROR_CODE_FILE_NOT_FOUND);
}

#[test]
fn rejects_unsafe_paths_traversal_absolute_nul_and_symlink_escape() {
    let dir = tempfile::tempdir().unwrap();
    let save_root = dir.path().join("save");
    fs::create_dir_all(&save_root).unwrap();
    fs::write(dir.path().join("secret.epub"), b"secret").unwrap();
    fs::write(save_root.join("ok.epub"), b"ok").unwrap();
    let root_text = save_root.to_string_lossy().to_string();

    for raw in [
        "../secret.epub",
        "folder/../../secret.epub",
        "/etc/passwd.epub",
        "\\\\server\\share\\book.epub",
        "C:\\Windows\\book.epub",
        "bad\0.epub",
    ] {
        let error =
            locate_finished_file(&[torrent_file(raw)], None, None, Some(&root_text), None, None)
                .unwrap_err();
        assert_eq!(error.code, ERROR_CODE_UNSAFE_PATH, "path {raw:?}");
    }
    assert_eq!(safe_relative_path("a/./b.epub").unwrap(), PathBuf::from("a").join("b.epub"));
    assert_eq!(safe_relative_path("a/../b.epub").unwrap_err().code, ERROR_CODE_UNSAFE_PATH);

    // A directory named like a book file is not a regular file.
    fs::create_dir_all(save_root.join("folder.epub")).unwrap();
    let not_file = locate_finished_file(
        &[torrent_file("folder.epub")],
        None,
        None,
        Some(&root_text),
        None,
        None,
    )
    .unwrap_err();
    assert_eq!(not_file.code, ERROR_CODE_FILE_NOT_FOUND);

    // Symlink escaping the save root is rejected when the OS allows creating
    // one in the test (Windows may require Developer Mode).
    let link = save_root.join("link.epub");
    let outside = dir.path().join("secret.epub");
    #[cfg(windows)]
    let created = std::os::windows::fs::symlink_file(&outside, &link).is_ok();
    #[cfg(not(windows))]
    let created = std::os::unix::fs::symlink(&outside, &link).is_ok();
    if created {
        let escape = locate_finished_file(
            &[torrent_file("link.epub")],
            None,
            None,
            Some(&root_text),
            None,
            None,
        )
        .unwrap_err();
        assert_eq!(escape.code, ERROR_CODE_UNSAFE_PATH);
    }
}

#[test]
fn oversized_files_are_rejected_by_cap() {
    assert!(validate_torrent_import_size(MAX_TORRENT_IMPORT_BYTES).is_ok());
    let error = validate_torrent_import_size(MAX_TORRENT_IMPORT_BYTES + 1).unwrap_err();
    assert_eq!(error.code, ERROR_CODE_TOO_LARGE);
}

#[test]
fn automatic_import_on_done_records_provenance_and_never_touches_source() {
    let dir = tempfile::tempdir().unwrap();
    let save_root = dir.path().join("downloads");
    fs::create_dir_all(&save_root).unwrap();
    let source = save_root.join("moby-dick.epub");
    let source_bytes = b"fake-epub-payload".to_vec();
    fs::write(&source, &source_bytes).unwrap();
    let books_dir = dir.path().join("data").join("books");
    let repo = test_repo();
    let row = seed_row(&repo, HASH);
    let client = FakeClient::new(
        vec![torrent_entry(HASH, "Moby Dick", Some(&save_root))],
        vec![torrent_file("moby-dick.epub"), torrent_file("cover.jpg")],
    );
    let torrents = client.state.lock().unwrap().torrents.clone();
    run(attempt_transfer_imports(
        &repo,
        &books_dir,
        None,
        &client,
        &[row],
        &torrents,
        None,
        TorrentSeedPolicy::KeepSeeding,
        2000,
    ))
    .unwrap();

    let guard = repo.lock().unwrap();
    let row = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
    assert_eq!(row.import_status, TorrentImportStatus::Imported);
    assert_eq!(row.import_error_code, None);
    let book_id = row.import_book_id.clone().expect("imported book id");
    assert!(uuid::Uuid::parse_str(&book_id).is_ok(), "{book_id}");
    assert_eq!(row.import_file_name.as_deref(), Some("moby-dick.epub"));
    assert_eq!(row.imported_at, Some(2000));
    assert_eq!(row.import_attempted_at, Some(2000));

    let book: (String, String, String, String, Option<String>, Option<String>) = guard
        .connection()
        .query_row(
            "SELECT title, author, format, file_path, source_addon_id, source_item_id
             FROM books WHERE id = ?1",
            params![book_id],
            |row| {
                Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?, row.get(4)?, row.get(5)?))
            },
        )
        .unwrap();
    assert_eq!(book.0, "Moby Dick, EPUB");
    assert_eq!(book.1, "");
    assert_eq!(book.2, "epub");
    assert_eq!(book.4.as_deref(), Some(ADDON));
    assert_eq!(book.5.as_deref(), Some(BOOK_ID));
    let imported_path = PathBuf::from(&book.3);
    assert!(imported_path.starts_with(&books_dir));
    assert_eq!(fs::read(&imported_path).unwrap(), source_bytes);

    let canonical_source = fs::canonicalize(&source).unwrap();
    let provenance: (
        String,
        String,
        String,
        Option<String>,
        Option<String>,
        Option<String>,
        Option<String>,
        String,
        String,
    ) = guard
        .connection()
        .query_row(
            "SELECT addon_id, book_id, source_identifier, option_book_id, torrent_name,
                    option_name, option_title, file_name, format
             FROM torrent_imports WHERE info_hash = ?1 AND file_path = ?2",
            params![HASH, canonical_source.to_string_lossy().to_string()],
            |row| {
                Ok((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                    row.get(5)?,
                    row.get(6)?,
                    row.get(7)?,
                    row.get(8)?,
                ))
            },
        )
        .unwrap();
    assert_eq!(provenance.0, ADDON);
    assert_eq!(provenance.1, book_id);
    assert_eq!(provenance.2, format!("torrent://{HASH}"));
    assert_eq!(provenance.3.as_deref(), Some(BOOK_ID));
    assert_eq!(provenance.4.as_deref(), Some("Moby Dick"));
    assert_eq!(provenance.5.as_deref(), Some("Example Torrents"));
    assert_eq!(provenance.6.as_deref(), Some("Moby Dick, EPUB"));
    assert_eq!(provenance.7, "moby-dick.epub");
    assert_eq!(provenance.8, "epub");
    drop(guard);

    // Never delete, move or modify the user's torrented file.
    assert_eq!(fs::read(&source).unwrap(), source_bytes);

    // Idempotent re-import: no duplicate book or provenance row.
    let torrents = client.state.lock().unwrap().torrents.clone();
    run(attempt_transfer_imports(
        &repo,
        &books_dir,
        None,
        &client,
        &[row],
        &torrents,
        None,
        TorrentSeedPolicy::KeepSeeding,
        3000,
    ))
    .unwrap();
    run(retry_finished_transfer_import(
        &repo,
        &books_dir,
        None,
        &client,
        HASH,
        None,
        TorrentSeedPolicy::KeepSeeding,
        4000,
    ))
    .unwrap();
    let guard = repo.lock().unwrap();
    let book_count: i64 =
        guard.connection().query_row("SELECT COUNT(*) FROM books", [], |row| row.get(0)).unwrap();
    let import_count: i64 = guard
        .connection()
        .query_row("SELECT COUNT(*) FROM torrent_imports", [], |row| row.get(0))
        .unwrap();
    assert_eq!(book_count, 1);
    assert_eq!(import_count, 1);
    let reloaded = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
    assert_eq!(reloaded.import_status, TorrentImportStatus::Imported);
    assert_eq!(reloaded.import_attempted_at, Some(2000));
    assert_eq!(client.state.lock().unwrap().list_calls, 0);
}

#[test]
fn missing_file_records_not_found_and_manual_retry_imports_when_it_appears() {
    let dir = tempfile::tempdir().unwrap();
    let save_root = dir.path().join("downloads");
    fs::create_dir_all(&save_root).unwrap();
    let books_dir = dir.path().join("data").join("books");
    let repo = test_repo();
    let row = seed_row(&repo, HASH);
    let client = FakeClient::new(
        vec![torrent_entry(HASH, "Moby Dick", Some(&save_root))],
        vec![torrent_file("moby-dick.epub")],
    );
    let torrents = client.state.lock().unwrap().torrents.clone();
    run(attempt_transfer_imports(
        &repo,
        &books_dir,
        None,
        &client,
        &[row.clone()],
        &torrents,
        None,
        TorrentSeedPolicy::KeepSeeding,
        2000,
    ))
    .unwrap();
    {
        let guard = repo.lock().unwrap();
        let row = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
        assert_eq!(row.import_status, TorrentImportStatus::NotFound);
        assert_eq!(row.import_error_code.as_deref(), Some(ERROR_CODE_FILE_NOT_FOUND));
        let book_count: i64 = guard
            .connection()
            .query_row("SELECT COUNT(*) FROM books", [], |row| row.get(0))
            .unwrap();
        assert_eq!(book_count, 0);
    }
    // Simulate a bounded automatic pass: a not_found row is not pending, so the
    // poller does not keep retrying it on every tick.
    {
        let guard = repo.lock().unwrap();
        let stored = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
        assert!(!crate::commands::torrent_transfers::import_pending_for_row(&stored));
    }
    // Manual retry after the file becomes available.
    fs::write(save_root.join("moby-dick.epub"), b"late-file").unwrap();
    run(retry_finished_transfer_import(
        &repo,
        &books_dir,
        None,
        &client,
        HASH,
        None,
        TorrentSeedPolicy::KeepSeeding,
        3000,
    ))
    .unwrap();
    let guard = repo.lock().unwrap();
    let row = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
    assert_eq!(row.import_status, TorrentImportStatus::Imported);
    assert_eq!(row.import_error_code, None);
    let book_count: i64 =
        guard.connection().query_row("SELECT COUNT(*) FROM books", [], |row| row.get(0)).unwrap();
    assert_eq!(book_count, 1);
}

#[test]
fn unsafe_path_and_client_errors_are_recorded_as_typed_import_errors() {
    let dir = tempfile::tempdir().unwrap();
    let save_root = dir.path().join("save");
    fs::create_dir_all(&save_root).unwrap();
    fs::write(dir.path().join("secret.epub"), b"secret").unwrap();
    let books_dir = dir.path().join("books");
    let repo = test_repo();
    let row = seed_row(&repo, HASH);
    let client = FakeClient::new(
        vec![torrent_entry(HASH, "Moby Dick", Some(&save_root))],
        vec![torrent_file("../moby-dick.epub")],
    );
    let torrents = client.state.lock().unwrap().torrents.clone();
    run(attempt_transfer_imports(
        &repo,
        &books_dir,
        None,
        &client,
        &[row],
        &torrents,
        None,
        TorrentSeedPolicy::KeepSeeding,
        2000,
    ))
    .unwrap();
    {
        let guard = repo.lock().unwrap();
        let row = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
        assert_eq!(row.import_status, TorrentImportStatus::Error);
        assert_eq!(row.import_error_code.as_deref(), Some(ERROR_CODE_UNSAFE_PATH));
        assert_eq!(row.last_status, TorrentTransferStatus::Paused, "a failed import stops sharing");
    }
    assert_eq!(client.state.lock().unwrap().paused, vec![HASH.to_string()]);

    // Client failure while listing files maps onto the existing T11 client code.
    let repo2 = test_repo();
    let row2 = seed_row(&repo2, HASH);
    let failing = FakeClient::new(vec![torrent_entry(HASH, "Moby Dick", Some(&save_root))], vec![]);
    failing.state.lock().unwrap().get_files_error = Some(TorrentError::Timeout);
    let torrents = failing.state.lock().unwrap().torrents.clone();
    run(attempt_transfer_imports(
        &repo2,
        &books_dir,
        None,
        &failing,
        &[row2],
        &torrents,
        None,
        TorrentSeedPolicy::KeepSeeding,
        2000,
    ))
    .unwrap();
    let guard = repo2.lock().unwrap();
    let row = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
    assert_eq!(row.import_status, TorrentImportStatus::Error);
    assert_eq!(row.import_error_code.as_deref(), Some("TORRENT_CLIENT_TIMEOUT"));
}

#[test]
fn import_uses_configured_download_dir_fallback_and_file_idx() {
    let dir = tempfile::tempdir().unwrap();
    let download_root = dir.path().join("downloads");
    fs::create_dir_all(&download_root).unwrap();
    fs::write(download_root.join("first.pdf"), b"pdf-bytes").unwrap();
    fs::write(download_root.join("second.epub"), b"epub-bytes").unwrap();
    let books_dir = dir.path().join("books");
    let repo = test_repo();
    {
        let guard = repo.lock().unwrap();
        let request = validate_start_request(StartTorrentTransferInput {
            addon_id: ADDON.to_string(),
            book_id: None,
            info_hash: HASH.to_string(),
            name: Some("Example Torrents".to_string()),
            title: Some("Moby Dick, EPUB".to_string()),
            format_hint: Some("epub".to_string()),
            file_idx: Some(0),
            file_must_include: None,
            sources: vec![],
        })
        .unwrap();
        let mut row = persist_started_transfer(guard.connection(), &request, 1000).unwrap();
        row.last_status = TorrentTransferStatus::Done;
        persist_row_snapshot(guard.connection(), &row).unwrap();
        let raw = serde_json::to_string(&download_root.to_string_lossy().to_string()).unwrap();
        guard
            .connection()
            .execute(
                "INSERT INTO app_settings (key, value_json, updated_at) VALUES (?1, ?2, 'test')",
                params![TORRENT_DOWNLOAD_DIR_SETTING_KEY, raw],
            )
            .unwrap();
    }
    let download_dir = {
        let guard = repo.lock().unwrap();
        load_torrent_download_dir(&guard).unwrap()
    };
    let row = {
        let guard = repo.lock().unwrap();
        load_transfer_row(guard.connection(), HASH).unwrap().unwrap()
    };
    // Save path absent: the configured download directory is used and fileIdx
    // forces the first (PDF) file instead of the preferred EPUB.
    let client = FakeClient::new(
        vec![torrent_entry(HASH, "Moby Dick", None)],
        vec![torrent_file("first.pdf"), torrent_file("second.epub")],
    );
    let torrents = client.state.lock().unwrap().torrents.clone();
    run(attempt_transfer_imports(
        &repo,
        &books_dir,
        None,
        &client,
        &[row],
        &torrents,
        Some(&download_dir),
        TorrentSeedPolicy::KeepSeeding,
        2000,
    ))
    .unwrap();
    let guard = repo.lock().unwrap();
    let row = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
    assert_eq!(row.import_status, TorrentImportStatus::Imported);
    let book_id = row.import_book_id.clone().expect("imported book id");
    assert!(uuid::Uuid::parse_str(&book_id).is_ok(), "{book_id}");
    assert_eq!(row.import_file_name.as_deref(), Some("first.pdf"));
    let format: String = guard
        .connection()
        .query_row("SELECT format FROM books WHERE id = ?1", params![book_id], |row| row.get(0))
        .unwrap();
    assert_eq!(format, "pdf");
    let source_item: Option<String> = guard
        .connection()
        .query_row("SELECT source_item_id FROM books WHERE id = ?1", params![book_id], |row| {
            row.get(0)
        })
        .unwrap();
    assert_eq!(source_item.as_deref(), Some(format!("torrent://{HASH}").as_str()));
}

#[test]
fn a_torrent_of_a_book_imported_before_reuses_its_row() {
    let dir = tempfile::tempdir().unwrap();
    let save = dir.path().join("downloads");
    let books_dir = dir.path().join("books");
    fs::create_dir_all(&save).unwrap();
    let source = save.join("moby-dick.epub");
    fs::write(&source, b"epub-bytes").unwrap();
    let repo = test_repo();
    let row = seed_row(&repo, HASH);
    {
        let guard = repo.lock().unwrap();
        guard
            .connection()
            .execute(
                "INSERT INTO books (id, title, author, file_path, format, sync_status, current_page,
                     total_pages, created_at, updated_at, version, hidden_at)
                 VALUES (?1, 'Moby Dick', '', '', 'epub', 'local', 0, 0, 'x', 'x', 1, 'x')",
                params![BOOK_ID],
            )
            .unwrap();
    }
    let client = FakeClient::new(
        vec![torrent_entry(HASH, "Moby Dick", Some(&save))],
        vec![torrent_file("moby-dick.epub")],
    );
    let torrents = client.state.lock().unwrap().torrents.clone();

    run(attempt_transfer_imports(
        &repo,
        &books_dir,
        None,
        &client,
        &[row],
        &torrents,
        None,
        TorrentSeedPolicy::KeepSeeding,
        2000,
    ))
    .unwrap();

    let guard = repo.lock().unwrap();
    let stored = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
    assert_eq!(stored.import_book_id.as_deref(), Some(BOOK_ID));
    let (count, hidden): (i64, Option<String>) = guard
        .connection()
        .query_row(
            "SELECT COUNT(*), MAX(hidden_at) FROM books WHERE deleted_at IS NULL",
            [],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .unwrap();
    assert_eq!((count, hidden), (1, None), "one visible row, shown again");
}

#[test]
fn seeding_transfer_with_complete_progress_is_imported() {
    let dir = tempfile::tempdir().unwrap();
    let save_root = dir.path().join("save");
    fs::create_dir_all(&save_root).unwrap();
    fs::write(save_root.join("moby-dick.epub"), b"seed-bytes").unwrap();
    let books_dir = dir.path().join("books");
    let repo = test_repo();
    let request = validate_start_request(StartTorrentTransferInput {
        addon_id: ADDON.to_string(),
        book_id: Some(BOOK_ID.to_string()),
        info_hash: HASH.to_string(),
        name: None,
        title: Some("Moby Dick".to_string()),
        format_hint: Some("epub".to_string()),
        file_idx: None,
        file_must_include: Some("moby-dick.epub".to_string()),
        sources: vec![],
    })
    .unwrap();
    let row = {
        let guard = repo.lock().unwrap();
        let mut row = persist_started_transfer(guard.connection(), &request, 1000).unwrap();
        row.last_status = TorrentTransferStatus::Seeding;
        row.progress_percent = 100.0;
        persist_row_snapshot(guard.connection(), &row).unwrap();
        row
    };
    let mut torrent = torrent_entry(HASH, "Moby Dick", Some(&save_root));
    torrent.status = TorrentStatus::Seeding;
    let client = FakeClient::new(vec![torrent], vec![torrent_file("moby-dick.epub")]);
    let torrents = client.state.lock().unwrap().torrents.clone();
    run(attempt_transfer_imports(
        &repo,
        &books_dir,
        None,
        &client,
        &[row],
        &torrents,
        None,
        TorrentSeedPolicy::KeepSeeding,
        2000,
    ))
    .unwrap();
    let guard = repo.lock().unwrap();
    let row = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
    assert_eq!(row.import_status, TorrentImportStatus::Imported);
    assert_eq!(row.last_status, TorrentTransferStatus::Seeding);
}

#[test]
fn stop_after_import_pauses_torrent_and_keeps_data_while_keep_seeding_leaves_it() {
    fn seed_fixture(
    ) -> (tempfile::TempDir, std::sync::Mutex<LibraryRepository>, TorrentTransferRow, FakeClient)
    {
        let dir = tempfile::tempdir().unwrap();
        let save_root = dir.path().join("save");
        fs::create_dir_all(&save_root).unwrap();
        fs::write(save_root.join("moby-dick.epub"), b"seed-bytes").unwrap();
        let repo = test_repo();
        let request = validate_start_request(StartTorrentTransferInput {
            addon_id: ADDON.to_string(),
            book_id: Some(BOOK_ID.to_string()),
            info_hash: HASH.to_string(),
            name: None,
            title: Some("Moby Dick".to_string()),
            format_hint: Some("epub".to_string()),
            file_idx: None,
            file_must_include: Some("moby-dick.epub".to_string()),
            sources: vec![],
        })
        .unwrap();
        let row = {
            let guard = repo.lock().unwrap();
            let mut row = persist_started_transfer(guard.connection(), &request, 1000).unwrap();
            row.last_status = TorrentTransferStatus::Seeding;
            row.progress_percent = 100.0;
            persist_row_snapshot(guard.connection(), &row).unwrap();
            row
        };
        let mut torrent = torrent_entry(HASH, "Moby Dick", Some(&save_root));
        torrent.status = TorrentStatus::Seeding;
        let client = FakeClient::new(vec![torrent], vec![torrent_file("moby-dick.epub")]);
        (dir, repo, row, client)
    }

    // Default policy: pause after import, keep data, mark registry row paused.
    let (dir, repo, row, client) = seed_fixture();
    let books_dir = dir.path().join("books");
    let torrents = client.state.lock().unwrap().torrents.clone();
    run(attempt_transfer_imports(
        &repo,
        &books_dir,
        None,
        &client,
        &[row.clone()],
        &torrents,
        None,
        TorrentSeedPolicy::StopAfterImport,
        2000,
    ))
    .unwrap();
    {
        let guard = repo.lock().unwrap();
        let stored = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
        assert_eq!(stored.import_status, TorrentImportStatus::Imported);
        assert_eq!(stored.last_status, TorrentTransferStatus::Paused);
    }
    {
        let state = client.state.lock().unwrap();
        assert_eq!(state.paused, vec![HASH.to_string()]);
        assert_eq!(state.removed_with_data, 0, "seed policy must never delete data");
        assert_eq!(state.removed, 0);
    }
    assert!(dir.path().join("save").join("moby-dick.epub").exists());
    // Idempotent second pass keeps the same state and never deletes anything.
    run(apply_seed_policy_after_import(
        &repo,
        &client,
        HASH,
        TorrentSeedPolicy::StopAfterImport,
        2100,
    ));
    {
        let state = client.state.lock().unwrap();
        assert_eq!(state.removed_with_data, 0);
        assert_eq!(state.removed, 0);
    }
    assert!(dir.path().join("save").join("moby-dick.epub").exists());

    // Pause failure is best-effort: the import still succeeds, no deletion.
    let (dir, repo, row, client) = seed_fixture();
    client.state.lock().unwrap().pause_error = true;
    let books_dir = dir.path().join("books");
    let torrents = client.state.lock().unwrap().torrents.clone();
    run(attempt_transfer_imports(
        &repo,
        &books_dir,
        None,
        &client,
        &[row],
        &torrents,
        None,
        TorrentSeedPolicy::StopAfterImport,
        2000,
    ))
    .unwrap();
    {
        let guard = repo.lock().unwrap();
        let stored = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
        assert_eq!(stored.import_status, TorrentImportStatus::Imported);
    }
    assert_eq!(client.state.lock().unwrap().removed_with_data, 0);
}

#[test]
fn retry_rejects_unfinished_transfer_without_client_io() {
    let repo = test_repo();
    let request = validate_start_request(StartTorrentTransferInput {
        addon_id: ADDON.to_string(),
        book_id: None,
        info_hash: HASH.to_string(),
        name: None,
        title: None,
        format_hint: None,
        file_idx: None,
        file_must_include: None,
        sources: vec![],
    })
    .unwrap();
    {
        let guard = repo.lock().unwrap();
        persist_started_transfer(guard.connection(), &request, 1000).unwrap();
    }
    let dir = tempfile::tempdir().unwrap();
    let client = FakeClient::default();
    let error = run(retry_finished_transfer_import(
        &repo,
        dir.path(),
        None,
        &client,
        HASH,
        None,
        TorrentSeedPolicy::KeepSeeding,
        2000,
    ))
    .unwrap_err();
    assert_eq!(error.code, ERROR_CODE_NOT_READY);
    assert_eq!(client.state.lock().unwrap().list_calls, 0);
}

// ---- T7: embedded engine end-to-end import handoff (loopback only) ----
mod embedded_handoff {
    use super::*;
    use crate::commands::torrent_transfers::{reconcile_rows_with_torrents, ValidatedStartRequest};
    use crate::torrent::{EmbeddedTorrentClient, EmbeddedTorrentSettings};
    use librqbit::dht::Id20;
    use librqbit::spawn_utils::BlockingSpawner;
    use librqbit::{create_torrent, CreateTorrentOptions};
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::Arc;
    use std::thread::{self, JoinHandle};
    use std::time::{Duration, Instant};
    use tokio::time::sleep;

    fn read_request_head(stream: &mut std::net::TcpStream) -> bool {
        let mut request = Vec::new();
        let mut buffer = [0u8; 512];
        loop {
            match stream.read(&mut buffer) {
                Ok(0) => return false,
                Ok(read) => {
                    request.extend_from_slice(&buffer[..read]);
                    if request.windows(4).any(|window| window == b"\r\n\r\n") {
                        return true;
                    }
                    if request.len() > 8192 {
                        return false;
                    }
                }
                Err(err) if err.kind() == std::io::ErrorKind::Interrupted => continue,
                Err(_) => return false,
            }
        }
    }

    struct LoopbackServer {
        addr: std::net::SocketAddr,
        stop: Arc<AtomicBool>,
        handle: Option<JoinHandle<()>>,
    }

    impl LoopbackServer {
        fn start(body: Vec<u8>) -> Self {
            let listener = TcpListener::bind("127.0.0.1:0").expect("bind loopback");
            let addr = listener.local_addr().expect("local addr");
            listener.set_nonblocking(true).expect("nonblocking");
            let stop = Arc::new(AtomicBool::new(false));
            let stop_flag = stop.clone();
            let handle = thread::spawn(move || {
                let head = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/x-bittorrent\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                while !stop_flag.load(Ordering::Relaxed) {
                    match listener.accept() {
                        Ok((mut stream, _)) => {
                            let _ = stream.set_nonblocking(false);
                            let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
                            if read_request_head(&mut stream) {
                                let _ = stream.write_all(head.as_bytes());
                                let _ = stream.write_all(&body);
                                let _ = stream.flush();
                            }
                        }
                        Err(err) if err.kind() == std::io::ErrorKind::WouldBlock => {
                            thread::sleep(Duration::from_millis(5));
                        }
                        Err(_) => break,
                    }
                }
            });
            Self { addr, stop, handle: Some(handle) }
        }

        fn url(&self) -> String {
            format!("http://{}/book.torrent", self.addr)
        }
    }

    impl Drop for LoopbackServer {
        fn drop(&mut self) {
            self.stop.store(true, Ordering::Relaxed);
            if let Some(handle) = self.handle.take() {
                let _ = handle.join();
            }
        }
    }

    async fn create_file_torrent(source_file: &Path) -> (Id20, Vec<u8>) {
        let spawner = BlockingSpawner::new(2);
        let created = create_torrent(
            source_file,
            CreateTorrentOptions { name: None, trackers: vec![], piece_length: Some(16 * 1024) },
            &spawner,
        )
        .await
        .expect("create file torrent");
        let bytes = created.as_bytes().expect("serialize torrent").to_vec();
        (created.info_hash(), bytes)
    }

    async fn create_dir_torrent(source_dir: &Path) -> (Id20, Vec<u8>) {
        let spawner = BlockingSpawner::new(2);
        let created = create_torrent(
            source_dir,
            CreateTorrentOptions {
                name: Some("Shelf"),
                trackers: vec![],
                piece_length: Some(16 * 1024),
            },
            &spawner,
        )
        .await
        .expect("create dir torrent");
        let bytes = created.as_bytes().expect("serialize torrent").to_vec();
        (created.info_hash(), bytes)
    }

    async fn start_embedded(
        root: &Path,
        peers: Vec<std::net::SocketAddr>,
    ) -> EmbeddedTorrentClient {
        let mut settings = EmbeddedTorrentSettings::new(root)
            .with_listen_addr("127.0.0.1:0".parse().expect("loopback addr"))
            .with_dht(false)
            .with_trackers(false)
            .with_metadata_timeout(Duration::from_secs(10));
        if !peers.is_empty() {
            settings = settings.with_initial_peers(peers);
        }
        EmbeddedTorrentClient::start(settings).await.expect("start embedded engine")
    }

    async fn wait_for_status(
        client: &EmbeddedTorrentClient,
        hash: &str,
        status: TorrentStatus,
    ) -> Torrent {
        let deadline = Instant::now() + Duration::from_secs(30);
        loop {
            let torrents = client.list_torrents().await.expect("list torrents");
            if let Some(torrent) = torrents
                .into_iter()
                .find(|torrent| torrent.hash == hash && torrent.status == status)
            {
                return torrent;
            }
            assert!(Instant::now() < deadline, "timed out waiting for {hash} to reach {status:?}");
            sleep(Duration::from_millis(50)).await;
        }
    }

    fn seed_row_request(hash: &str, must_include: Option<&str>) -> ValidatedStartRequest {
        validate_start_request(StartTorrentTransferInput {
            addon_id: ADDON.to_string(),
            book_id: Some(BOOK_ID.to_string()),
            info_hash: hash.to_string(),
            name: Some("Moby Dick".to_string()),
            title: Some("Moby Dick, EPUB".to_string()),
            format_hint: Some("epub".to_string()),
            file_idx: None,
            file_must_include: must_include.map(str::to_string),
            sources: vec![],
        })
        .unwrap()
    }

    fn seed_registry_row(
        repo: &Mutex<LibraryRepository>,
        request: &ValidatedStartRequest,
    ) -> TorrentTransferRow {
        let guard = repo.lock().unwrap();
        persist_started_transfer(guard.connection(), request, 1000).unwrap()
    }

    async fn import_completed(
        repo: &Mutex<LibraryRepository>,
        books_dir: &Path,
        client: &dyn TorrentClient,
        row: &TorrentTransferRow,
        now: i64,
        policy: TorrentSeedPolicy,
    ) -> TorrentTransferRow {
        let torrents = client.list_torrents().await.expect("list");
        let mut rows = vec![row.clone()];
        reconcile_rows_with_torrents(&mut rows, &torrents, now - 10);
        {
            let guard = repo.lock().unwrap();
            persist_row_snapshot(guard.connection(), &rows[0]).unwrap();
        }
        let pending: Vec<TorrentTransferRow> =
            rows.iter().filter(|row| row_is_complete_for_import(row)).cloned().collect();
        assert_eq!(pending.len(), 1, "completed embedded transfer is import-eligible");
        attempt_transfer_imports(
            repo, books_dir, None, client, &pending, &torrents, None, policy, now,
        )
        .await
        .unwrap();
        let guard = repo.lock().unwrap();
        load_transfer_row(guard.connection(), &row.info_hash).unwrap().unwrap()
    }

    fn find_file_recursive(root: &Path, wanted: &str) -> Option<PathBuf> {
        let mut stack = vec![root.to_path_buf()];
        while let Some(dir) = stack.pop() {
            let Ok(entries) = fs::read_dir(&dir) else { continue };
            for entry in entries.flatten() {
                let path = entry.path();
                if path.is_dir() {
                    stack.push(path);
                } else if path.file_name().and_then(|name| name.to_str()) == Some(wanted) {
                    return Some(path);
                }
            }
        }
        None
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn embedded_engine_downloads_epub_and_import_handoff_pauses_after_import() {
        let app_data = tempfile::tempdir().unwrap();
        let app_data_dir = app_data.path();
        let download_root = app_data_dir.join("torrents");
        let books_dir = app_data_dir.join("books");
        let payload = b"synthetic epub payload ".repeat(800);
        let source_dir = app_data_dir.join("src");
        fs::create_dir_all(&source_dir).unwrap();
        let source_file = source_dir.join("moby-dick.epub");
        fs::write(&source_file, &payload).unwrap();
        let (id20, torrent_bytes) = create_file_torrent(&source_file).await;
        let hash = id20.as_string().to_ascii_uppercase();
        let server = LoopbackServer::start(torrent_bytes);

        // Seed peer with pre-materialized data in its own output folder.
        let seed_root = app_data_dir.join("seed-torrents");
        let seed_folder = seed_root.join(&hash);
        fs::create_dir_all(&seed_folder).unwrap();
        fs::write(seed_folder.join("moby-dick.epub"), &payload).unwrap();
        let seed = start_embedded(&seed_root, vec![]).await;
        assert_eq!(seed.add_url(&server.url()).await.unwrap(), Some(hash.clone()));
        wait_for_status(&seed, &hash, TorrentStatus::Seeding).await;
        let seed_addr = seed.listen_addr().expect("seed listen addr");

        // Downloader completes over loopback only: no trackers, no DHT.
        let downloader = start_embedded(&download_root, vec![seed_addr]).await;
        let magnet = format!("magnet:?xt=urn:btih:{}", hash.to_ascii_lowercase());
        assert_eq!(downloader.add_url(&magnet).await.unwrap(), Some(hash.clone()));
        let torrent = wait_for_status(&downloader, &hash, TorrentStatus::Seeding).await;
        assert_eq!(torrent.progress_permille, 1000);
        let expected_folder = download_root.join(&hash);
        assert_eq!(torrent.save_path.as_deref(), Some(expected_folder.to_string_lossy().as_ref()));
        let downloaded = expected_folder.join("moby-dick.epub");
        assert_eq!(fs::read(&downloaded).unwrap(), payload);

        let repo = test_repo();
        let request = seed_row_request(&hash, Some("moby-dick.epub"));
        let row = seed_registry_row(&repo, &request);
        let stored = import_completed(
            &repo,
            &books_dir,
            &downloader,
            &row,
            2000,
            TorrentSeedPolicy::StopAfterImport,
        )
        .await;
        assert_eq!(stored.import_status, TorrentImportStatus::Imported);
        assert_eq!(stored.import_error_code, None);
        assert_eq!(stored.import_file_name.as_deref(), Some("moby-dick.epub"));
        let book_id = stored.import_book_id.clone().expect("imported book id");
        assert!(uuid::Uuid::parse_str(&book_id).is_ok(), "{book_id}");
        assert_eq!(stored.last_status, TorrentTransferStatus::Paused, "seed policy paused");
        {
            let guard = repo.lock().unwrap();
            let conn = guard.connection();
            let (source_addon, source_item, format, file_path): (
                Option<String>,
                Option<String>,
                String,
                String,
            ) = conn
                .query_row(
                    "SELECT source_addon_id, source_item_id, format, file_path
                     FROM books WHERE id = ?1",
                    params![book_id],
                    |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?)),
                )
                .unwrap();
            assert_eq!(source_addon.as_deref(), Some(ADDON));
            assert_eq!(source_item.as_deref(), Some(BOOK_ID));
            assert_eq!(format, "epub");
            assert_eq!(fs::read(&file_path).unwrap(), payload);
            let imports: i64 = conn
                .query_row(
                    "SELECT COUNT(*) FROM torrent_imports WHERE info_hash = ?1",
                    params![hash.to_ascii_lowercase()],
                    |row| row.get(0),
                )
                .unwrap();
            assert_eq!(imports, 1);
        }
        // No automatic deletion of downloaded data; engine is paused, data kept.
        assert_eq!(fs::read(&downloaded).unwrap(), payload);
        let paused = downloader.list_torrents().await.unwrap();
        assert_eq!(paused[0].status, TorrentStatus::Paused);
        assert_eq!(downloader.torrent_count(), 1);

        // Manual retry after seed-policy pause is idempotent.
        retry_finished_transfer_import(
            &repo,
            &books_dir,
            None,
            &downloader,
            &hash,
            None,
            TorrentSeedPolicy::StopAfterImport,
            2100,
        )
        .await
        .unwrap();
        {
            let guard = repo.lock().unwrap();
            let conn = guard.connection();
            let book_count: i64 =
                conn.query_row("SELECT COUNT(*) FROM books", [], |row| row.get(0)).unwrap();
            assert_eq!(book_count, 1);
            let stored = load_transfer_row(conn, &hash.to_ascii_lowercase()).unwrap().unwrap();
            assert_eq!(stored.import_status, TorrentImportStatus::Imported);
            assert_eq!(stored.last_status, TorrentTransferStatus::Paused);
        }
        assert_eq!(fs::read(&downloaded).unwrap(), payload);

        downloader.shutdown().await;
        seed.shutdown().await;
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn embedded_multi_file_torrent_resolves_file_must_include_with_epub_preference() {
        let app_data = tempfile::tempdir().unwrap();
        let app_data_dir = app_data.path();
        let download_root = app_data_dir.join("torrents");
        let books_dir = app_data_dir.join("books");
        let epub_bytes = b"multi-file epub ".repeat(900);
        let pdf_bytes = b"multi-file pdf ".repeat(900);
        let source_dir = app_data_dir.join("src");
        fs::create_dir_all(source_dir.join("extras")).unwrap();
        fs::create_dir_all(source_dir.join("sub")).unwrap();
        fs::write(source_dir.join("cover.jpg"), b"cover".repeat(200)).unwrap();
        fs::write(source_dir.join("extras").join("novel.pdf"), &pdf_bytes).unwrap();
        fs::write(source_dir.join("sub").join("novel.epub"), &epub_bytes).unwrap();
        let (id20, torrent_bytes) = create_dir_torrent(&source_dir).await;
        let hash = id20.as_string().to_ascii_uppercase();
        let server = LoopbackServer::start(torrent_bytes);

        let seed_root = app_data_dir.join("seed-torrents");
        let seed_folder = seed_root.join(&hash);
        fs::create_dir_all(seed_folder.join("extras")).unwrap();
        fs::create_dir_all(seed_folder.join("sub")).unwrap();
        fs::write(seed_folder.join("cover.jpg"), b"cover".repeat(200)).unwrap();
        fs::write(seed_folder.join("extras").join("novel.pdf"), &pdf_bytes).unwrap();
        fs::write(seed_folder.join("sub").join("novel.epub"), &epub_bytes).unwrap();
        let seed = start_embedded(&seed_root, vec![]).await;
        assert_eq!(seed.add_url(&server.url()).await.unwrap(), Some(hash.clone()));
        wait_for_status(&seed, &hash, TorrentStatus::Seeding).await;
        let seed_addr = seed.listen_addr().expect("seed listen addr");

        let downloader = start_embedded(&download_root, vec![seed_addr]).await;
        let magnet = format!("magnet:?xt=urn:btih:{}", hash.to_ascii_lowercase());
        assert_eq!(downloader.add_url(&magnet).await.unwrap(), Some(hash.clone()));
        wait_for_status(&downloader, &hash, TorrentStatus::Seeding).await;

        let files = downloader.get_files(&hash).await.unwrap();
        let names: Vec<&str> = files.iter().map(|file| file.name.as_str()).collect();
        assert!(names.iter().any(|name| name.ends_with("novel.epub")), "names: {names:?}");
        let expected_folder = download_root.join(&hash);
        let downloaded_epub = find_file_recursive(&expected_folder, "novel.epub")
            .expect("downloaded epub exists under the per-hash output folder");
        assert_eq!(fs::read(&downloaded_epub).unwrap(), epub_bytes);

        let repo = test_repo();
        let request = seed_row_request(&hash, Some("novel"));
        let row = seed_registry_row(&repo, &request);
        let stored = import_completed(
            &repo,
            &books_dir,
            &downloader,
            &row,
            2000,
            TorrentSeedPolicy::KeepSeeding,
        )
        .await;
        assert_eq!(
            stored.import_status,
            TorrentImportStatus::Imported,
            "{:?}",
            stored.import_error_code
        );
        assert_eq!(stored.import_file_name.as_deref(), Some("novel.epub"));
        assert_eq!(stored.last_status, TorrentTransferStatus::Seeding);
        {
            let guard = repo.lock().unwrap();
            let conn = guard.connection();
            let (format, file_path): (String, String) = conn
                .query_row(
                    "SELECT format, file_path FROM books WHERE id = ?1",
                    params![stored.import_book_id.as_deref().expect("imported book id")],
                    |row| Ok((row.get(0)?, row.get(1)?)),
                )
                .unwrap();
            assert_eq!(format, "epub");
            assert_eq!(fs::read(&file_path).unwrap(), epub_bytes);
        }
        // KeepSeeding leaves the engine seeding.
        assert_eq!(downloader.list_torrents().await.unwrap()[0].status, TorrentStatus::Seeding);

        downloader.shutdown().await;
        seed.shutdown().await;
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn embedded_missing_file_and_unsafe_path_map_to_typed_import_codes() {
        let app_data = tempfile::tempdir().unwrap();
        let app_data_dir = app_data.path();
        let download_root = app_data_dir.join("torrents");
        let books_dir = app_data_dir.join("books");
        let payload = b"missing epub payload ".repeat(400);
        let source_dir = app_data_dir.join("src");
        fs::create_dir_all(&source_dir).unwrap();
        let source_file = source_dir.join("moby-dick.epub");
        fs::write(&source_file, &payload).unwrap();
        let (id20, torrent_bytes) = create_file_torrent(&source_file).await;
        let hash = id20.as_string().to_ascii_uppercase();
        let server = LoopbackServer::start(torrent_bytes);

        // Pre-materialized output under an app-data-style root completes through
        // the engine's own check/seed path (no network needed).
        let folder = download_root.join(&hash);
        fs::create_dir_all(&folder).unwrap();
        fs::write(folder.join("moby-dick.epub"), &payload).unwrap();
        let client = start_embedded(&download_root, vec![]).await;
        assert_eq!(client.add_url(&server.url()).await.unwrap(), Some(hash.clone()));
        wait_for_status(&client, &hash, TorrentStatus::Seeding).await;

        // Missing finished file: T12 typed not-found code on the registry row.
        let repo = test_repo();
        let request = seed_row_request(&hash, Some("moby-dick.epub"));
        let row = seed_registry_row(&repo, &request);
        fs::remove_file(folder.join("moby-dick.epub")).unwrap();
        let stored = import_completed(
            &repo,
            &books_dir,
            &client,
            &row,
            2000,
            TorrentSeedPolicy::KeepSeeding,
        )
        .await;
        assert_eq!(stored.import_status, TorrentImportStatus::NotFound);
        assert_eq!(stored.import_error_code.as_deref(), Some(ERROR_CODE_FILE_NOT_FOUND));

        // Unsafe relative name from the client: traversal outside the embedded
        // per-hash save root is rejected even though a decoy file exists.
        fs::write(folder.join("moby-dick.epub"), &payload).unwrap();
        fs::write(download_root.join("escape.epub"), b"decoy-sibling").unwrap();
        fs::write(app_data_dir.join("escape.epub"), b"decoy-app-data").unwrap();
        let repo2 = test_repo();
        let row2 = seed_registry_row(&repo2, &seed_row_request(&hash, None));
        struct UnsafeFilesClient {
            inner: EmbeddedTorrentClient,
            files: Vec<TorrentFile>,
        }
        impl TorrentClient for UnsafeFilesClient {
            fn test_connection(&self) -> TorrentFuture<'_, ()> {
                self.inner.test_connection()
            }
            fn add_url<'a>(&'a self, source: &'a str) -> TorrentFuture<'a, Option<String>> {
                self.inner.add_url(source)
            }
            fn list_torrents(&self) -> TorrentFuture<'_, Vec<Torrent>> {
                self.inner.list_torrents()
            }
            fn get_files<'a>(&'a self, _hash: &'a str) -> TorrentFuture<'a, Vec<TorrentFile>> {
                let files = self.files.clone();
                Box::pin(async move { Ok(files) })
            }
            fn get_props<'a>(&'a self, hash: &'a str) -> TorrentFuture<'a, serde_json::Value> {
                self.inner.get_props(hash)
            }
            fn start_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
                self.inner.start_torrents(hashes)
            }
            fn stop_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
                self.inner.stop_torrents(hashes)
            }
            fn pause_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
                self.inner.pause_torrents(hashes)
            }
            fn unpause_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
                self.inner.unpause_torrents(hashes)
            }
            fn remove_torrents<'a>(&'a self, hashes: &'a [String]) -> TorrentFuture<'a, ()> {
                self.inner.remove_torrents(hashes)
            }
            fn remove_torrents_and_data<'a>(
                &'a self,
                hashes: &'a [String],
            ) -> TorrentFuture<'a, ()> {
                self.inner.remove_torrents_and_data(hashes)
            }
            fn set_file_priorities<'a>(
                &'a self,
                hash: &'a str,
                priority: FilePriority,
                file_indices: &'a [usize],
            ) -> TorrentFuture<'a, ()> {
                self.inner.set_file_priorities(hash, priority, file_indices)
            }
        }
        let unsafe_client = UnsafeFilesClient {
            inner: client.clone(),
            files: vec![torrent_file("../escape.epub")],
        };
        let stored = import_completed(
            &repo2,
            &books_dir,
            &unsafe_client,
            &row2,
            2000,
            TorrentSeedPolicy::KeepSeeding,
        )
        .await;
        assert_eq!(stored.import_status, TorrentImportStatus::Error);
        assert_eq!(stored.import_error_code.as_deref(), Some(ERROR_CODE_UNSAFE_PATH));
        {
            let guard = repo2.lock().unwrap();
            let books: i64 = guard
                .connection()
                .query_row("SELECT COUNT(*) FROM books", [], |row| row.get(0))
                .unwrap();
            assert_eq!(books, 0, "unsafe path must never import");
        }
        assert_eq!(fs::read(download_root.join("escape.epub")).unwrap(), b"decoy-sibling");
        assert_eq!(fs::read(app_data_dir.join("escape.epub")).unwrap(), b"decoy-app-data");

        client.shutdown().await;
    }

    #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
    async fn remove_and_delete_after_import_removes_torrent_and_deletes_data() {
        let temp = tempfile::tempdir().unwrap();
        let save_dir = temp.path().join("save");
        let books_dir = temp.path().join("books");
        fs::create_dir_all(&save_dir).unwrap();
        fs::create_dir_all(&books_dir).unwrap();
        let book_file = save_dir.join("moby-dick.epub");
        fs::write(&book_file, b"PK\x03\x04fake-epub-bytes").unwrap();

        let repo = test_repo();
        let row = seed_row(&repo, HASH);

        struct RemoveRecordingClient {
            save_dir: PathBuf,
            removed_with_data: Mutex<Vec<String>>,
        }
        impl TorrentClient for RemoveRecordingClient {
            fn test_connection(&self) -> TorrentFuture<'_, ()> {
                Box::pin(async { Ok(()) })
            }
            fn add_url<'a>(&'a self, _source: &'a str) -> TorrentFuture<'a, Option<String>> {
                Box::pin(async { Ok(None) })
            }
            fn list_torrents(&self) -> TorrentFuture<'_, Vec<Torrent>> {
                let save_dir = self.save_dir.clone();
                Box::pin(async move { Ok(vec![torrent_entry(HASH, "Moby Dick", Some(&save_dir))]) })
            }
            fn get_files<'a>(&'a self, _hash: &'a str) -> TorrentFuture<'a, Vec<TorrentFile>> {
                Box::pin(async { Ok(vec![torrent_file("moby-dick.epub")]) })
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
            fn pause_torrents<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
                Box::pin(async { Ok(()) })
            }
            fn unpause_torrents<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
                Box::pin(async { Ok(()) })
            }
            fn remove_torrents<'a>(&'a self, _hashes: &'a [String]) -> TorrentFuture<'a, ()> {
                Box::pin(async { Ok(()) })
            }
            fn remove_torrents_and_data<'a>(
                &'a self,
                hashes: &'a [String],
            ) -> TorrentFuture<'a, ()> {
                Box::pin(async move {
                    self.removed_with_data.lock().unwrap().extend_from_slice(hashes);
                    Ok(())
                })
            }
            fn set_file_priorities<'a>(
                &'a self,
                _hash: &'a str,
                _priority: FilePriority,
                _file_indices: &'a [usize],
            ) -> TorrentFuture<'a, ()> {
                Box::pin(async { Ok(()) })
            }
        }

        let client = RemoveRecordingClient {
            save_dir: save_dir.clone(),
            removed_with_data: Mutex::new(Vec::new()),
        };
        let torrents = client.list_torrents().await.unwrap();
        attempt_transfer_imports(
            &repo,
            &books_dir,
            None,
            &client,
            &[row],
            &torrents,
            None,
            TorrentSeedPolicy::RemoveAndDeleteAfterImport,
            2000,
        )
        .await
        .unwrap();

        assert_eq!(*client.removed_with_data.lock().unwrap(), vec![HASH.to_string()]);
        let guard = repo.lock().unwrap();
        let stored = load_transfer_row(guard.connection(), HASH).unwrap().unwrap();
        assert_eq!(stored.import_status, TorrentImportStatus::Imported);
        assert_eq!(stored.last_status, TorrentTransferStatus::Done);
    }
}
