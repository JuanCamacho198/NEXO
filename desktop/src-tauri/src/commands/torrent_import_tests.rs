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
    assert_eq!(row.import_book_id.as_deref(), Some(BOOK_ID));
    assert_eq!(row.import_file_name.as_deref(), Some("moby-dick.epub"));
    assert_eq!(row.imported_at, Some(2000));
    assert_eq!(row.import_attempted_at, Some(2000));

    let book: (String, String, String, String, Option<String>, Option<String>) = guard
        .connection()
        .query_row(
            "SELECT title, author, format, file_path, source_addon_id, source_item_id
             FROM books WHERE id = ?1",
            params![BOOK_ID],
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
    assert_eq!(provenance.1, BOOK_ID);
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
    }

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
    assert_eq!(row.import_book_id.as_deref(), Some(format!("torrent:{HASH}").as_str()));
    assert_eq!(row.import_file_name.as_deref(), Some("first.pdf"));
    let format: String = guard
        .connection()
        .query_row(
            "SELECT format FROM books WHERE id = ?1",
            params![format!("torrent:{HASH}")],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(format, "pdf");
    let source_item: Option<String> = guard
        .connection()
        .query_row(
            "SELECT source_item_id FROM books WHERE id = ?1",
            params![format!("torrent:{HASH}")],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(source_item.as_deref(), Some(format!("torrent://{HASH}").as_str()));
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
