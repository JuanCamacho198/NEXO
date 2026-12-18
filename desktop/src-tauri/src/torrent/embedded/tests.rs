use std::io::{Read, Write};
use std::net::{SocketAddr, TcpListener};
use std::path::Path;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use librqbit::dht::Id20;
use librqbit::spawn_utils::BlockingSpawner;
use librqbit::{create_torrent, CreateTorrentOptions};
use tempfile::tempdir;
use tokio::time::sleep;

use super::{
    bounded_status_message, fs_config_error, map_engine_error, normalize_hash, normalize_hashes,
    validate_add_source, validate_settings, AddSourceKind, EmbeddedTorrentClient,
    EmbeddedTorrentSettings, MAX_ERROR_MESSAGE_CHARS, MAX_SOURCE_BYTES,
};
use crate::torrent::error::TorrentError;
use crate::torrent::model::{
    status_bits, status_message_indicates_disk_full, FilePriority, Torrent, TorrentFile,
    TorrentStatus,
};
use crate::torrent::port::TorrentClient;

fn test_settings(root: &Path) -> EmbeddedTorrentSettings {
    EmbeddedTorrentSettings::new(root.join("torrents"))
        .with_listen_addr("127.0.0.1:0".parse().expect("loopback addr"))
        .with_dht(false)
        .with_trackers(false)
        .with_metadata_timeout(Duration::from_secs(5))
}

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

struct LoopbackTorrentServer {
    addr: SocketAddr,
    stop: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl LoopbackTorrentServer {
    fn start(body: Vec<u8>, status_line: &'static str, content_type: &'static str) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind loopback");
        let addr = listener.local_addr().expect("local addr");
        listener.set_nonblocking(true).expect("nonblocking listener");
        let stop = Arc::new(AtomicBool::new(false));
        let stop_flag = stop.clone();
        let handle = thread::spawn(move || {
            let head = format!(
                "HTTP/1.1 {status_line}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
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

impl Drop for LoopbackTorrentServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(handle) = self.handle.take() {
            let _ = handle.join();
        }
    }
}

struct StalledPeer {
    addr: SocketAddr,
    stop: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl StalledPeer {
    fn start() -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind loopback");
        let addr = listener.local_addr().expect("local addr");
        listener.set_nonblocking(true).expect("nonblocking listener");
        let stop = Arc::new(AtomicBool::new(false));
        let stop_flag = stop.clone();
        let handle = thread::spawn(move || {
            let mut held = Vec::new();
            while !stop_flag.load(Ordering::Relaxed) {
                match listener.accept() {
                    Ok((stream, _)) => held.push(stream),
                    Err(err) if err.kind() == std::io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(5));
                    }
                    Err(_) => break,
                }
            }
            drop(held);
        });
        Self { addr, stop, handle: Some(handle) }
    }
}

impl Drop for StalledPeer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(handle) = self.handle.take() {
            let _ = handle.join();
        }
    }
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

async fn wait_for_torrent(
    client: &EmbeddedTorrentClient,
    hash: &str,
    predicate: impl Fn(&Torrent) -> bool,
) -> Torrent {
    let deadline = Instant::now() + Duration::from_secs(15);
    loop {
        let torrents = client.list_torrents().await.expect("list torrents");
        if let Some(torrent) = torrents.into_iter().find(|torrent| torrent.hash == hash) {
            if predicate(&torrent) {
                return torrent;
            }
        }
        assert!(Instant::now() < deadline, "timed out waiting for torrent {hash}");
        sleep(Duration::from_millis(25)).await;
    }
}

#[test]
fn settings_and_input_validation() {
    let base = tempdir().expect("tempdir");
    let absolute = base.path().join("torrents");
    assert!(validate_settings(&EmbeddedTorrentSettings::new(absolute.clone())).is_ok());
    assert!(matches!(
        validate_settings(&EmbeddedTorrentSettings::new("relative/torrents")),
        Err(TorrentError::InvalidConfig(_))
    ));
    assert!(matches!(
        validate_settings(
            &EmbeddedTorrentSettings::new(absolute.clone())
                .with_metadata_timeout(Duration::from_millis(0))
        ),
        Err(TorrentError::InvalidConfig(_))
    ));
    assert!(matches!(
        validate_settings(
            &EmbeddedTorrentSettings::new(absolute.clone()).with_persistence_dir("rel")
        ),
        Err(TorrentError::InvalidConfig(_))
    ));

    let magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Example";
    match validate_add_source(magnet).expect("valid magnet") {
        AddSourceKind::Magnet { hash, id20 } => {
            assert_eq!(hash, "0123456789ABCDEF0123456789ABCDEF01234567");
            assert_eq!(id20.as_string(), hash.to_ascii_lowercase());
        }
        other => panic!("expected magnet, got {other:?}"),
    }
    assert_eq!(
        validate_add_source("https://example.com/book.torrent").expect("valid url"),
        AddSourceKind::HttpUrl
    );
    for invalid in [
        "",
        "not a url",
        "file:///etc/passwd",
        "ftp://example.com/book.torrent",
        "magnet:?dn=no-hash",
        "magnet:?xt=urn:btih:ABCDEFGHIJKLMNOPQRSTUVWXYZ234567",
    ] {
        assert!(
            matches!(validate_add_source(invalid), Err(TorrentError::InvalidInput(_))),
            "expected InvalidInput for {invalid:?}"
        );
    }
    assert!(matches!(
        validate_add_source(&format!("https://example.com/{}", "a".repeat(MAX_SOURCE_BYTES))),
        Err(TorrentError::InvalidInput(_))
    ));

    assert_eq!(
        normalize_hash("  0123456789abcdef0123456789abcdef01234567 ").expect("normalize"),
        "0123456789ABCDEF0123456789ABCDEF01234567"
    );
    assert!(matches!(normalize_hash("abc"), Err(TorrentError::InvalidInput(_))));
    assert!(matches!(normalize_hashes(&[]), Err(TorrentError::InvalidInput(_))));

    let long = format!("{} no space left on device", "x".repeat(300));
    let bounded = bounded_status_message(&long);
    assert!(bounded.chars().count() <= MAX_ERROR_MESSAGE_CHARS);
    assert!(status_message_indicates_disk_full(&bounded));
    assert!(bounded.starts_with("disk full: "));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn start_rejects_invalid_settings() {
    let result =
        EmbeddedTorrentClient::start(EmbeddedTorrentSettings::new("relative/torrents")).await;
    assert!(matches!(result, Err(TorrentError::InvalidConfig(_))));
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn embedded_lifecycle_with_synthetic_torrent() {
    let temp = tempdir().expect("tempdir");
    let source = temp.path().join("source");
    std::fs::create_dir_all(&source).expect("create source dir");
    std::fs::write(source.join("book.epub"), b"EPUB-".repeat(2000)).expect("write epub");
    std::fs::write(source.join("notes.nfo"), b"NFO-".repeat(500)).expect("write nfo");
    let (id20, bytes) = create_dir_torrent(&source).await;
    let hash = id20.as_string().to_ascii_uppercase();
    let server = LoopbackTorrentServer::start(bytes, "200 OK", "application/x-bittorrent");

    let settings = test_settings(temp.path());
    let root = settings.download_root.clone();
    let client = EmbeddedTorrentClient::start(settings).await.expect("start engine");
    client.test_connection().await.expect("test_connection");
    assert!(client.listen_addr().is_some());

    let returned = client.add_url(&server.url()).await.expect("add_url");
    assert_eq!(returned, Some(hash.clone()));
    let expected_folder = root.join(&hash);
    assert!(expected_folder.is_dir(), "per-torrent output folder must exist");
    assert_eq!(client.torrent_count(), 1);

    let torrent =
        wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Downloading).await;
    assert_eq!(torrent.status_bits, status_bits::STARTED | status_bits::CHECKED);
    assert_eq!(torrent.name, "Shelf");
    assert_eq!(torrent.size_bytes, 12_000);
    assert_eq!(torrent.progress_permille, 0);
    assert_eq!(torrent.progress_percent, 0.0);
    assert_eq!(torrent.downloaded_bytes, 0);
    assert_eq!(torrent.download_speed_bps, 0);
    assert_eq!(torrent.eta_seconds, 0);
    assert!(torrent.status_message.is_none());
    assert_eq!(torrent.save_path.as_deref(), Some(expected_folder.to_string_lossy().as_ref()));

    let files = client.get_files(&hash).await.expect("get_files");
    assert_eq!(files.len(), 2);
    let book = files.iter().find(|file| file.name == "book.epub").expect("relative book name");
    let notes = files.iter().find(|file| file.name == "notes.nfo").expect("relative notes name");
    assert_eq!(book.size_bytes, 10_000);
    assert_eq!(notes.size_bytes, 2_000);
    assert_eq!(book.priority, FilePriority::Normal);
    assert_eq!(notes.priority, FilePriority::Normal);
    assert!(files.iter().all(|file| !file.name.contains("Shelf")));
    let book_index = files.iter().position(|file| file.name == "book.epub").expect("book idx");
    let notes_index = files.iter().position(|file| file.name == "notes.nfo").expect("notes idx");

    let props = client.get_props(&hash).await.expect("get_props");
    assert_eq!(props["hash"].as_str(), Some(hash.as_str()));
    assert_eq!(props["engine"].as_str(), Some("embedded"));
    assert_eq!(props["name"].as_str(), Some("Shelf"));
    assert_eq!(props["state"].as_str(), Some("live"));
    assert_eq!(props["file_count"].as_u64(), Some(2));
    assert_eq!(props["stats"]["finished"].as_bool(), Some(false));

    client.select_files(&hash, 2, &[book_index]).await.expect("select one");
    let files = client.get_files(&hash).await.expect("files after select");
    let selected = |files: &[TorrentFile], name: &str| {
        files.iter().find(|file| file.name == name).map(|file| file.priority)
    };
    assert_eq!(selected(&files, "book.epub"), Some(FilePriority::Normal));
    assert_eq!(selected(&files, "notes.nfo"), Some(FilePriority::Skip));
    assert_eq!(
        client.get_props(&hash).await.expect("props")["only_files"],
        serde_json::json!([book_index])
    );

    // Empty indices are a no-op and never clear the current selection.
    client.set_file_priorities(&hash, FilePriority::Skip, &[]).await.expect("empty priority no-op");
    let files = client.get_files(&hash).await.expect("files after noop");
    assert_eq!(selected(&files, "book.epub"), Some(FilePriority::Normal));
    assert_eq!(selected(&files, "notes.nfo"), Some(FilePriority::Skip));

    // High/Low degrade to Normal; Skip removes only the named index.
    client
        .set_file_priorities(&hash, FilePriority::High, &[notes_index])
        .await
        .expect("high priority");
    client
        .set_file_priorities(&hash, FilePriority::Low, &[book_index])
        .await
        .expect("low priority");
    let files = client.get_files(&hash).await.expect("files after priorities");
    assert_eq!(selected(&files, "book.epub"), Some(FilePriority::Normal));
    assert_eq!(selected(&files, "notes.nfo"), Some(FilePriority::Normal));
    client.set_file_priorities(&hash, FilePriority::Skip, &[book_index]).await.expect("skip book");
    let files = client.get_files(&hash).await.expect("files after skip");
    assert_eq!(selected(&files, "book.epub"), Some(FilePriority::Skip));
    assert_eq!(selected(&files, "notes.nfo"), Some(FilePriority::Normal));

    // select_files overrides with one update_only_files call; empty = all skip.
    client.select_files(&hash, 2, &[]).await.expect("all skip");
    let files = client.get_files(&hash).await.expect("files after all skip");
    assert!(files.iter().all(|file| file.priority == FilePriority::Skip));
    client
        .select_files(&hash, 2, &[notes_index, notes_index, book_index])
        .await
        .expect("select wanted deduped");
    let files = client.get_files(&hash).await.expect("files after wanted");
    assert!(files.iter().all(|file| file.priority == FilePriority::Normal));

    assert!(matches!(
        client.select_files(&hash, 3, &[0]).await,
        Err(TorrentError::InvalidInput(_))
    ));
    assert!(matches!(
        client.select_files(&hash, 2, &[2]).await,
        Err(TorrentError::InvalidInput(_))
    ));
    assert!(matches!(
        client.set_file_priorities(&hash, FilePriority::Normal, &[2]).await,
        Err(TorrentError::InvalidInput(_))
    ));
    assert!(matches!(client.get_files(&"A".repeat(40)).await, Err(TorrentError::ApiError(_))));
    assert!(matches!(client.get_files("not-a-hash").await, Err(TorrentError::InvalidInput(_))));

    // Pause/unpause are idempotent; stop maps to pause and start to unpause.
    client.pause_torrents(std::slice::from_ref(&hash)).await.expect("pause");
    let paused = wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Paused).await;
    assert_eq!(paused.status_bits, status_bits::PAUSED | status_bits::CHECKED);
    client.pause_torrents(std::slice::from_ref(&hash)).await.expect("pause idempotent");
    client.unpause_torrents(std::slice::from_ref(&hash)).await.expect("unpause");
    wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Downloading).await;
    client.unpause_torrents(std::slice::from_ref(&hash)).await.expect("unpause idempotent");
    client.stop_torrents(std::slice::from_ref(&hash)).await.expect("stop");
    wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Paused).await;
    client.start_torrents(std::slice::from_ref(&hash)).await.expect("start");
    wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Downloading).await;

    let missing = "B".repeat(40);
    client.pause_torrents(std::slice::from_ref(&missing)).await.expect("missing pause no-op");
    client.unpause_torrents(std::slice::from_ref(&missing)).await.expect("missing unpause no-op");
    client.remove_torrents(std::slice::from_ref(&missing)).await.expect("missing remove no-op");
    assert!(matches!(client.get_props(&missing).await, Err(TorrentError::ApiError(_))));
    assert!(matches!(client.pause_torrents(&[]).await, Err(TorrentError::InvalidInput(_))));

    // Remove keeping data: engine forgets the torrent, files stay on disk.
    let marker = expected_folder.join("book.epub");
    std::fs::write(&marker, b"kept-data").expect("write marker");
    client.remove_torrents(std::slice::from_ref(&hash)).await.expect("remove keep data");
    assert!(client.list_torrents().await.expect("list").is_empty());
    assert!(marker.exists(), "keep-data removal must not delete files");
    client.remove_torrents(std::slice::from_ref(&hash)).await.expect("remove missing no-op");

    // Re-add from the same loopback URL and delete with data explicitly.
    let returned = client.add_url(&server.url()).await.expect("re-add");
    assert_eq!(returned, Some(hash.clone()));
    assert!(marker.exists(), "existing data is kept until explicit removal");
    wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Downloading).await;
    client.remove_torrents_and_data(std::slice::from_ref(&hash)).await.expect("remove with data");
    assert!(client.list_torrents().await.expect("list").is_empty());
    assert!(!marker.exists(), "remove_and_data must delete tracked files");
    assert!(!expected_folder.exists(), "remove_and_data must not leave an empty folder");

    client.shutdown().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_rejected_paused_torrent_leaves_no_folder() {
    let temp = tempdir().expect("tempdir");
    let source = temp.path().join("source");
    std::fs::create_dir_all(source.join("extras")).expect("create source dir");
    std::fs::write(source.join("movie.mkv"), b"MKV-".repeat(2000)).expect("write video");
    std::fs::write(source.join("extras").join("trailer.mkv"), b"MKV-".repeat(500))
        .expect("write trailer");
    let (id20, bytes) = create_dir_torrent(&source).await;
    let hash = id20.as_string().to_ascii_uppercase();
    let server = LoopbackTorrentServer::start(bytes, "200 OK", "application/x-bittorrent");
    let settings = test_settings(temp.path());
    let folder = settings.download_root.join(&hash);
    let client = EmbeddedTorrentClient::start(settings).await.expect("start");

    client.add_url_paused(&server.url()).await.expect("add paused");
    wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Paused).await;
    client.remove_torrents_and_data(std::slice::from_ref(&hash)).await.expect("remove");

    assert!(!folder.exists(), "the rejected torrent's folder must be gone");
    client.shutdown().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn a_paused_add_lists_files_without_downloading_until_unpaused() {
    let temp = tempdir().expect("tempdir");
    let source = temp.path().join("source");
    std::fs::create_dir_all(&source).expect("create source dir");
    std::fs::write(source.join("book.epub"), b"EPUB-".repeat(2000)).expect("write epub");
    std::fs::write(source.join("movie.mkv"), b"MKV-".repeat(500)).expect("write video");
    let (id20, bytes) = create_dir_torrent(&source).await;
    let hash = id20.as_string().to_ascii_uppercase();
    let server = LoopbackTorrentServer::start(bytes, "200 OK", "application/x-bittorrent");
    let client = EmbeddedTorrentClient::start(test_settings(temp.path())).await.expect("start");

    assert_eq!(client.add_url_paused(&server.url()).await.unwrap(), Some(hash.clone()));
    let paused = wait_for_torrent(&client, &hash, |t| t.status != TorrentStatus::Checking).await;
    assert_eq!(paused.status, TorrentStatus::Paused);
    let files = client.get_files(&hash).await.expect("files known while paused");
    assert_eq!(files.len(), 2);
    let book = files.iter().position(|file| file.name == "book.epub").expect("book idx");

    client.select_files(&hash, 2, &[book]).await.expect("select while paused");
    client.unpause_torrents(std::slice::from_ref(&hash)).await.expect("unpause");
    wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Downloading).await;
    let files = client.get_files(&hash).await.expect("files after unpause");
    let skipped: Vec<_> = files.iter().filter(|f| f.priority == FilePriority::Skip).collect();
    assert_eq!(skipped.len(), 1);
    assert_eq!(skipped[0].name, "movie.mkv");
    client.shutdown().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn finished_torrent_maps_to_seeding_and_selection_on_finished() {
    let temp = tempdir().expect("tempdir");
    let source_dir = temp.path().join("source");
    std::fs::create_dir_all(&source_dir).expect("create source dir");
    let payload = b"synthetic payload ".repeat(500);
    let source_file = source_dir.join("sample.txt");
    std::fs::write(&source_file, &payload).expect("write source");
    let (id20, bytes) = create_file_torrent(&source_file).await;
    let hash = id20.as_string().to_ascii_uppercase();
    let server = LoopbackTorrentServer::start(bytes, "200 OK", "application/x-bittorrent");

    let settings = test_settings(temp.path());
    let root = settings.download_root.clone();
    let folder = root.join(&hash);
    std::fs::create_dir_all(&folder).expect("pre-create output folder");
    std::fs::write(folder.join("sample.txt"), &payload).expect("pre-materialize complete file");
    let client = EmbeddedTorrentClient::start(settings).await.expect("start engine");

    let returned = client.add_url(&server.url()).await.expect("add_url");
    assert_eq!(returned, Some(hash.clone()));
    let seeding = wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Seeding).await;
    assert_eq!(seeding.status_bits, status_bits::STARTED | status_bits::CHECKED);
    assert_eq!(seeding.progress_permille, 1000);
    assert_eq!(seeding.progress_percent, 100.0);
    assert_eq!(seeding.size_bytes, payload.len() as u64);
    assert_eq!(seeding.downloaded_bytes, payload.len() as u64);
    assert_eq!(seeding.eta_seconds, 0);

    let files = client.get_files(&hash).await.expect("get_files");
    assert_eq!(files.len(), 1);
    assert_eq!(files[0].name, "sample.txt");
    assert_eq!(files[0].downloaded_bytes, payload.len() as u64);
    assert_eq!(files[0].priority, FilePriority::Normal);

    // librqbit pause == stop, so a finished torrent paused stays Paused (the
    // uTorrent-style Done state is never synthesized).
    client.pause_torrents(std::slice::from_ref(&hash)).await.expect("pause");
    let paused = wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Paused).await;
    assert_eq!(paused.status_bits, status_bits::PAUSED | status_bits::CHECKED);
    assert_eq!(paused.progress_permille, 1000);
    client.unpause_torrents(std::slice::from_ref(&hash)).await.expect("unpause");
    wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Seeding).await;

    // Selection changes work on a finished torrent and are reflected by get_files.
    client.select_files(&hash, 1, &[]).await.expect("all skip on finished");
    let files = client.get_files(&hash).await.expect("files after all skip");
    assert_eq!(files[0].priority, FilePriority::Skip);
    client.select_files(&hash, 1, &[0]).await.expect("wanted on finished");
    let files = client.get_files(&hash).await.expect("files after wanted");
    assert_eq!(files[0].priority, FilePriority::Normal);
    client.pause_torrents(std::slice::from_ref(&hash)).await.expect("pause after selection");
    client.unpause_torrents(std::slice::from_ref(&hash)).await.expect("unpause after selection");

    client.shutdown().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn magnet_without_metadata_times_out_and_cleans_up() {
    let temp = tempdir().expect("tempdir");
    let peer = StalledPeer::start();
    let settings = test_settings(temp.path())
        .with_initial_peers(vec![peer.addr])
        .with_metadata_timeout(Duration::from_millis(400));
    let client = EmbeddedTorrentClient::start(settings).await.expect("start engine");

    let magnet = format!("magnet:?xt=urn:btih:{}&dn=Stalled", "a".repeat(40));
    let started = Instant::now();
    let result = client.add_url(&magnet).await;
    let elapsed = started.elapsed();
    assert!(
        matches!(result, Err(TorrentError::MetadataTimeout)),
        "expected metadata timeout, got {result:?}"
    );
    assert!(elapsed < Duration::from_secs(5), "timeout must be bounded, took {elapsed:?}");
    assert!(client.list_torrents().await.expect("list").is_empty());
    assert_eq!(client.torrent_count(), 0);
    let folder = temp.path().join("torrents").join("A".repeat(40));
    assert!(!folder.exists(), "a magnet that never resolved leaves no empty folder");

    assert!(matches!(
        client.add_url("file:///etc/passwd").await,
        Err(TorrentError::InvalidInput(_))
    ));
    assert!(matches!(
        client.add_url("magnet:?dn=no-hash").await,
        Err(TorrentError::InvalidInput(_))
    ));
    assert!(matches!(client.add_url("not a url").await, Err(TorrentError::InvalidInput(_))));
    assert!(client.list_torrents().await.expect("list").is_empty());
    client.shutdown().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn http_torrent_failure_maps_to_api_error_and_leaves_no_state() {
    let temp = tempdir().expect("tempdir");
    let server = LoopbackTorrentServer::start(b"not found".to_vec(), "404 Not Found", "text/plain");
    let client =
        EmbeddedTorrentClient::start(test_settings(temp.path())).await.expect("start engine");
    let result = client.add_url(&server.url()).await;
    match result {
        Err(TorrentError::ApiError(message)) => assert!(!message.is_empty()),
        other => panic!("expected ApiError, got {other:?}"),
    }
    assert!(client.list_torrents().await.expect("list").is_empty());
    client.shutdown().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn persistence_writes_only_under_the_configured_folder() {
    let temp = tempdir().expect("tempdir");
    let persistence = temp.path().join("persistence");
    let settings = test_settings(temp.path()).with_persistence_dir(&persistence);
    let client = EmbeddedTorrentClient::start(settings).await.expect("start engine");
    client.test_connection().await.expect("test_connection");
    assert!(persistence.is_dir());
    client.shutdown().await;
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn failure_paths_map_to_typed_codes_without_crashing_and_never_storm() {
    use crate::commands::torrent_import::TorrentImportStatus;
    use crate::commands::torrent_transfers::TorrentTransferStatus;
    use crate::commands::torrent_transfers::{
        apply_torrent_snapshot, poll_backoff_delay, row_keeps_poller_alive,
        torrent_client_error_code, PollBackoff, TorrentTransferRow, TORRENT_POLL_BACKOFF_CAP,
        TORRENT_POLL_INTERVAL, TORRENT_STALL_WINDOW_SECONDS,
    };

    // Unwritable/unsafe download root: a regular file used as the root fails
    // typed at engine start (settings validation) and never panics.
    let temp = tempdir().expect("tempdir");
    let blocker = temp.path().join("not-a-dir");
    std::fs::write(&blocker, b"file").expect("write blocker");
    let err =
        EmbeddedTorrentClient::start(test_settings(&blocker)).await.err().expect("start must fail");
    assert!(
        matches!(&err, TorrentError::InvalidConfig(message) if message.contains("could not create torrent download root")),
        "got {err:?}"
    );
    assert_eq!(torrent_client_error_code(&err), ("TORRENT_CLIENT_INVALID_CONFIG", false));

    // Disk-full filesystem error becomes bounded disk-full text -> disk-full code.
    let full = fs_config_error(
        "could not create torrent output folder",
        &std::io::Error::new(std::io::ErrorKind::Other, "There is not enough space on the disk"),
    );
    assert!(matches!(&full, TorrentError::ApiError(message) if message.starts_with("disk full: ")));
    assert_eq!(torrent_client_error_code(&full), ("TORRENT_CLIENT_DISK_FULL", true));
    let generic = map_engine_error("connection reset by peer");
    assert_eq!(torrent_client_error_code(&generic), ("TORRENT_CLIENT_API_ERROR", true));
    let timed = map_engine_error("operation timed out");
    assert_eq!(torrent_client_error_code(&timed), ("TORRENT_CLIENT_TIMEOUT", true));

    // Corrupt .torrent bytes: typed error, no state left behind.
    let server = LoopbackTorrentServer::start(
        b"this is not bencoded torrent data".to_vec(),
        "200 OK",
        "application/x-bittorrent",
    );
    let client =
        EmbeddedTorrentClient::start(test_settings(temp.path())).await.expect("start engine");
    let corrupt = client.add_url(&server.url()).await.err().expect("corrupt torrent rejected");
    assert!(
        matches!(corrupt, TorrentError::ParseError(_) | TorrentError::ApiError(_)),
        "got {corrupt:?}"
    );
    assert!(client.list_torrents().await.expect("list").is_empty());

    // Invalid magnet: typed input error before any client I/O.
    let invalid = client.add_url("magnet:?dn=no-hash").await.unwrap_err();
    assert_eq!(torrent_client_error_code(&invalid), ("TORRENT_INVALID_INPUT", false));

    // No peers: a valid .torrent with trackers/DHT off stays Downloading at 0%
    // (no crash, no internal retry storms); reconcile flags it stalled after
    // the no-progress window and it stops keeping the poller alive.
    let source_dir = temp.path().join("source");
    std::fs::create_dir_all(&source_dir).unwrap();
    let source_file = source_dir.join("sample.epub");
    std::fs::write(&source_file, b"no-peer payload ".repeat(100)).unwrap();
    let (id20, bytes) = create_file_torrent(&source_file).await;
    let hash = id20.as_string().to_ascii_uppercase();
    let server2 = LoopbackTorrentServer::start(bytes, "200 OK", "application/x-bittorrent");
    assert_eq!(client.add_url(&server2.url()).await.unwrap(), Some(hash.clone()));
    let downloading =
        wait_for_torrent(&client, &hash, |t| t.status == TorrentStatus::Downloading).await;
    assert_eq!(downloading.progress_permille, 0);
    assert_eq!(downloading.download_speed_bps, 0);

    let mut row = TorrentTransferRow {
        info_hash: hash.to_ascii_lowercase(),
        addon_id: "aaaaaaaaaaaaaaaa".to_string(),
        book_id: None,
        name: None,
        title: None,
        format_hint: None,
        file_idx: None,
        file_must_include: None,
        sources: vec![],
        added_at: 1,
        last_status: TorrentTransferStatus::Downloading,
        error_code: None,
        error_message: None,
        progress_percent: 0.0,
        downloaded_bytes: 0,
        total_bytes: 0,
        download_speed_bps: 0,
        upload_speed_bps: 0,
        eta_seconds: 0,
        peers_connected: None,
        peers_seen: None,
        seeding_started_at: None,
        updated_at: 1,
        last_progress_at: None,
        stalled: false,
        import_status: TorrentImportStatus::Pending,
        import_error_code: None,
        import_book_id: None,
        import_file_name: None,
        import_attempted_at: None,
        imported_at: None,
    };
    apply_torrent_snapshot(&mut row, Some(&downloading), 1000);
    assert_eq!(row.last_progress_at, Some(1000));
    assert!(!row.stalled);
    assert!(row_keeps_poller_alive(&row));
    apply_torrent_snapshot(&mut row, Some(&downloading), 1000 + TORRENT_STALL_WINDOW_SECONDS);
    assert!(row.stalled);
    assert_eq!(row.last_status, TorrentTransferStatus::Downloading);
    assert!(row_keeps_poller_alive(&row));
    assert_eq!(
        crate::commands::torrent_transfers::poller_interval_for_rows(&[row]),
        Some(crate::commands::torrent_transfers::TORRENT_STALLED_POLL_INTERVAL)
    );

    // Backoff: repeated identical engine failures log once and bound polling.
    let mut backoff = PollBackoff::new();
    let mut previous_delay = TORRENT_POLL_INTERVAL;
    for attempt in 1..=8u32 {
        let (delay, should_log) = backoff.record_failure("TORRENT_CLIENT_TIMEOUT");
        assert_eq!(should_log, attempt == 1, "distinct failure logged once");
        assert!(delay >= previous_delay);
        assert!(delay <= TORRENT_POLL_BACKOFF_CAP);
        previous_delay = delay;
    }
    assert_eq!(backoff.consecutive_failures(), 8);
    assert_eq!(poll_backoff_delay(1), TORRENT_POLL_INTERVAL);
    assert_eq!(poll_backoff_delay(5), TORRENT_POLL_BACKOFF_CAP);
    assert_eq!(poll_backoff_delay(50), TORRENT_POLL_BACKOFF_CAP);
    backoff.record_success();
    assert_eq!(backoff.consecutive_failures(), 0);

    // Stopped engine: operations fail typed (never panic); new work fails with
    // a recoverable code instead of hanging forever.
    client.shutdown().await;
    let stopped = client.test_connection().await.unwrap_err();
    assert_eq!(torrent_client_error_code(&stopped), ("TORRENT_CLIENT_UNREACHABLE", true));
    let _ = client.list_torrents().await;
    let unknown = "C".repeat(40);
    let missing = client.get_files(&unknown).await.unwrap_err();
    assert_eq!(torrent_client_error_code(&missing), ("TORRENT_CLIENT_API_ERROR", true));
}

#[test]
fn socks_proxy_url_validation_accepts_socks5_and_rejects_others() {
    use super::validate_socks_proxy_url;
    assert!(validate_socks_proxy_url("socks5://127.0.0.1:1080").is_ok());
    assert!(validate_socks_proxy_url("socks5h://user:pass@proxy.local:1080").is_ok());
    for bad in [
        "",
        "http://127.0.0.1:8080",
        "https://127.0.0.1:8080",
        "socks5://127.0.0.1",
        "socks5://127.0.0.1:1080#frag",
        "socks5://127.0.0.1:1080 with space",
    ] {
        assert!(
            matches!(validate_socks_proxy_url(bad), Err(TorrentError::InvalidConfig(_))),
            "expected InvalidConfig for {bad}"
        );
    }
}

#[tokio::test(flavor = "multi_thread", worker_threads = 2)]
async fn default_dual_stack_listener_starts_cleanly() {
    let temp = tempdir().expect("tempdir");
    let settings = EmbeddedTorrentSettings::new(temp.path().join("torrents"))
        .with_listen_port(0)
        .with_dht(false)
        .with_trackers(false);
    let client = EmbeddedTorrentClient::start(settings).await.expect("start dual-stack engine");
    assert!(client.listen_addr().is_some());
    client.test_connection().await.expect("operational");
    client.shutdown().await;
}
