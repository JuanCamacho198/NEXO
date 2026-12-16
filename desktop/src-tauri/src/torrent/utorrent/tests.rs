use std::collections::VecDeque;
use std::future::Future;
use std::io::{BufRead, BufReader, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;

use serde_json::json;

use super::{UTorrentClient, UTorrentConfig, DEFAULT_UTORRENT_ENDPOINT, MAX_RESPONSE_BYTES};
use crate::torrent::error::TorrentError;
use crate::torrent::model::{FilePriority, TorrentStatus};
use crate::torrent::port::{TorrentClient, TorrentClientSettings};

const BASIC_ADMIN_SECRET: &str = "Basic YWRtaW46c2VjcmV0";

fn run<T>(future: impl Future<Output = T>) -> T {
    tauri::async_runtime::block_on(future)
}

fn hash(seed: u8) -> String {
    format!("{seed:02X}").repeat(20)
}

#[derive(Debug, Clone)]
struct RecordedRequest {
    method: String,
    target: String,
    headers: Vec<(String, String)>,
}

impl RecordedRequest {
    fn path(&self) -> &str {
        self.target.split('?').next().unwrap_or("")
    }

    fn raw_query(&self) -> &str {
        self.target.split_once('?').map(|(_, query)| query).unwrap_or("")
    }

    fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .iter()
            .find(|(header_name, _)| header_name == name)
            .map(|(_, value)| value.as_str())
    }

    fn query_pairs(&self) -> Vec<(String, String)> {
        url::form_urlencoded::parse(self.raw_query().as_bytes()).into_owned().collect()
    }
}

#[derive(Clone)]
struct MockReply {
    status: u16,
    headers: Vec<(String, String)>,
    body: Vec<u8>,
    delay: Duration,
}

impl MockReply {
    fn new(status: u16, body: impl Into<String>) -> Self {
        Self { status, headers: Vec::new(), body: body.into().into_bytes(), delay: Duration::ZERO }
    }

    fn json(body: impl Into<String>) -> Self {
        Self::new(200, body).header("Content-Type", "application/json")
    }

    fn html(body: impl Into<String>) -> Self {
        Self::new(200, body).header("Content-Type", "text/html")
    }

    fn header(mut self, name: &str, value: impl Into<String>) -> Self {
        self.headers.push((name.to_string(), value.into()));
        self
    }

    fn delayed(mut self, delay: Duration) -> Self {
        self.delay = delay;
        self
    }
}

fn token_page(guid: Option<&str>, token: &str) -> MockReply {
    let mut reply = MockReply::html(format!(
        "<html><div id='token' style='display:none;'>{token}</div></html>"
    ));
    if let Some(guid) = guid {
        reply = reply.header("Set-Cookie", format!("GUID={guid}; path=/"));
    }
    reply
}

fn list_json(torrents: serde_json::Value) -> MockReply {
    MockReply::json(json!({ "build": 44170, "torrents": torrents }).to_string())
}

fn write_response(stream: &mut TcpStream, reply: &MockReply) {
    let reason = match reply.status {
        200 => "OK",
        300 => "Multiple Choices",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        500 => "Internal Server Error",
        _ => "Status",
    };
    let mut out = format!(
        "HTTP/1.1 {} {}\r\nContent-Length: {}\r\nConnection: close\r\n",
        reply.status,
        reason,
        reply.body.len()
    )
    .into_bytes();
    for (name, value) in &reply.headers {
        out.extend_from_slice(format!("{name}: {value}\r\n").as_bytes());
    }
    out.extend_from_slice(b"\r\n");
    out.extend_from_slice(&reply.body);
    let _ = stream.write_all(&out);
    let _ = stream.flush();
}

fn read_request(stream: &TcpStream) -> Option<RecordedRequest> {
    let mut reader = BufReader::new(stream.try_clone().ok()?);
    let mut line = String::new();
    if reader.read_line(&mut line).ok()? == 0 {
        return None;
    }
    let mut parts = line.split_whitespace();
    let method = parts.next()?.to_string();
    let target = parts.next()?.to_string();
    let mut headers = Vec::new();
    loop {
        let mut header_line = String::new();
        if reader.read_line(&mut header_line).ok()? == 0 {
            break;
        }
        let trimmed = header_line.trim_end_matches(['\r', '\n']);
        if trimmed.is_empty() {
            break;
        }
        if let Some((name, value)) = trimmed.split_once(':') {
            headers.push((name.trim().to_ascii_lowercase(), value.trim().to_string()));
        }
    }
    Some(RecordedRequest { method, target, headers })
}

struct MockServer {
    addr: SocketAddr,
    requests: Arc<Mutex<Vec<RecordedRequest>>>,
    shutdown: Arc<AtomicBool>,
    handle: Option<JoinHandle<()>>,
}

impl MockServer {
    fn start(
        handler: impl Fn(&RecordedRequest, usize) -> MockReply + Send + Sync + 'static,
    ) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind mock server");
        listener.set_nonblocking(true).expect("nonblocking listener");
        let addr = listener.local_addr().expect("mock addr");
        let requests = Arc::new(Mutex::new(Vec::new()));
        let shutdown = Arc::new(AtomicBool::new(false));
        let handler = Arc::new(handler);
        let recorded = Arc::clone(&requests);
        let stop = Arc::clone(&shutdown);
        let handle = thread::spawn(move || {
            let mut count = 0usize;
            while !stop.load(Ordering::Relaxed) {
                match listener.accept() {
                    Ok((mut stream, _)) => {
                        let _ = stream.set_nonblocking(false);
                        let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
                        if let Some(request) = read_request(&stream) {
                            let index = count;
                            count += 1;
                            recorded.lock().unwrap().push(request.clone());
                            let reply = handler(&request, index);
                            if !reply.delay.is_zero() {
                                thread::sleep(reply.delay);
                            }
                            write_response(&mut stream, &reply);
                        }
                    }
                    Err(err) if err.kind() == std::io::ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(2));
                    }
                    Err(_) => break,
                }
            }
        });
        Self { addr, requests, shutdown, handle: Some(handle) }
    }

    fn scripted(replies: Vec<MockReply>) -> Self {
        let queue = Arc::new(Mutex::new(VecDeque::from(replies)));
        Self::start(move |_request, _index| {
            queue
                .lock()
                .unwrap()
                .pop_front()
                .unwrap_or_else(|| MockReply::new(500, "script exhausted"))
        })
    }

    fn url(&self) -> String {
        format!("http://{}/gui/", self.addr)
    }

    fn requests(&self) -> Vec<RecordedRequest> {
        self.requests.lock().unwrap().clone()
    }

    fn request_count(&self) -> usize {
        self.requests.lock().unwrap().len()
    }
}

impl Drop for MockServer {
    fn drop(&mut self) {
        self.shutdown.store(true, Ordering::Relaxed);
        if let Some(handle) = self.handle.take() {
            let _ = handle.join();
        }
    }
}

fn client_for(server: &MockServer) -> UTorrentClient {
    client_with_timeout(server, Duration::from_secs(5))
}

fn client_with_timeout(server: &MockServer, timeout: Duration) -> UTorrentClient {
    let settings = TorrentClientSettings::new(server.url(), "admin", "secret", false);
    let mut config = UTorrentConfig::from_settings(&settings).unwrap();
    config.request_timeout = timeout;
    UTorrentClient::from_config(config).unwrap()
}

#[test]
fn handshake_then_list_parses_tuples_and_sends_token_first() {
    let server = MockServer::start(|request, _index| {
        if request.path() == "/gui/token.html" {
            assert_eq!(request.method, "GET");
            assert_eq!(request.header("authorization"), Some(BASIC_ADMIN_SECRET));
            assert_eq!(request.header("cookie"), None);
            return token_page(Some("guid-1"), "tok-1");
        }
        if request.path() == "/gui/" {
            assert_eq!(request.raw_query(), "token=tok-1&list=1");
            assert_eq!(request.header("cookie"), Some("GUID=guid-1"));
            assert_eq!(request.header("authorization"), Some(BASIC_ADMIN_SECRET));
            return list_json(json!([
                [
                    "0123456789abcdef0123456789abcdef01234567",
                    1,
                    "Example.epub",
                    2048,
                    250,
                    512,
                    0,
                    0,
                    0,
                    1024,
                    60,
                    "books",
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
                    0,
                    "",
                    0,
                    1700000000,
                    0,
                    0,
                    "/downloads"
                ],
                [
                    "FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF",
                    32,
                    "Paused.pdf",
                    100,
                    1000,
                    100,
                    0,
                    0,
                    0,
                    0,
                    0
                ]
            ]));
        }
        MockReply::new(404, "not found")
    });
    let client = client_for(&server);
    let torrents = run(client.list_torrents()).unwrap();
    assert_eq!(torrents.len(), 2);
    assert_eq!(torrents[0].hash, "0123456789ABCDEF0123456789ABCDEF01234567");
    assert_eq!(torrents[0].status, TorrentStatus::Downloading);
    assert_eq!(torrents[0].name, "Example.epub");
    assert_eq!(torrents[0].progress_percent, 25.0);
    assert_eq!(torrents[0].download_speed_bps, 1024);
    assert_eq!(torrents[0].save_path.as_deref(), Some("/downloads"));
    assert_eq!(torrents[0].added_at, Some(1_700_000_000));
    assert_eq!(torrents[1].status, TorrentStatus::Paused);
    assert_eq!(torrents[1].progress_percent, 100.0);
    assert_eq!(server.request_count(), 2);
}

#[test]
fn test_connection_reports_auth_failure_without_retry() {
    let server = MockServer::scripted(vec![
        MockReply::new(401, "").header("WWW-Authenticate", "Basic realm=\"uTorrent\"")
    ]);
    let client = client_for(&server);
    let error = run(client.test_connection()).unwrap_err();
    assert_eq!(error, TorrentError::AuthFailed);
    assert_eq!(server.request_count(), 1);
}

#[test]
fn refreshes_token_once_for_300_400_401_and_keeps_guid_cookie() {
    for status in [300u16, 400, 401] {
        let server = MockServer::scripted(vec![
            token_page(Some("guid-1"), "tok-old"),
            MockReply::new(status, ""),
            token_page(None, "tok-new"),
            list_json(json!([])),
        ]);
        let client = client_for(&server);
        let torrents = run(client.list_torrents()).unwrap();
        assert!(torrents.is_empty());
        let requests = server.requests();
        assert_eq!(requests.len(), 4, "status {status}");
        assert_eq!(requests[2].path(), "/gui/token.html");
        assert_eq!(requests[2].header("cookie"), Some("GUID=guid-1"));
        assert_eq!(requests[2].header("authorization"), Some(BASIC_ADMIN_SECRET));
        assert_eq!(requests[3].raw_query(), "token=tok-new&list=1");
        assert_eq!(requests[3].header("cookie"), Some("GUID=guid-1"));
    }
}

#[test]
fn refresh_updates_guid_cookie_when_server_rotates_it() {
    let server = MockServer::scripted(vec![
        token_page(Some("guid-1"), "tok-1"),
        MockReply::new(401, ""),
        token_page(Some("guid-2"), "tok-2"),
        list_json(json!([])),
    ]);
    let client = client_for(&server);
    run(client.test_connection()).unwrap();
    let requests = server.requests();
    assert_eq!(requests[2].header("cookie"), Some("GUID=guid-1"));
    assert_eq!(requests[3].header("cookie"), Some("GUID=guid-2"));
}

#[test]
fn invalid_request_body_refreshes_once_and_never_storms() {
    let server = MockServer::scripted(vec![
        token_page(Some("guid-1"), "tok-old"),
        MockReply::new(200, "\"invalid request\""),
        token_page(None, "tok-new"),
        list_json(json!([])),
    ]);
    let client = client_for(&server);
    run(client.list_torrents()).unwrap();
    let requests = server.requests();
    assert_eq!(requests.len(), 4);
    assert_eq!(requests[3].raw_query(), "token=tok-new&list=1");

    let storm_server = MockServer::scripted(vec![
        token_page(Some("guid-1"), "tok-1"),
        MockReply::new(200, "invalid request"),
        token_page(None, "tok-2"),
        MockReply::new(200, "invalid request"),
    ]);
    let storm_client = client_for(&storm_server);
    let error = run(storm_client.list_torrents()).unwrap_err();
    assert!(matches!(error, TorrentError::TokenFailed(_)));
    assert_eq!(storm_server.request_count(), 4, "retry must be bounded to one");
}

#[test]
fn unexpected_status_is_returned_without_refresh() {
    let server = MockServer::scripted(vec![
        token_page(Some("guid-1"), "tok-1"),
        MockReply::new(500, "boom"),
    ]);
    let client = client_for(&server);
    let error = run(client.list_torrents()).unwrap_err();
    assert_eq!(error, TorrentError::UnexpectedStatus(500));
    assert_eq!(server.request_count(), 2);
}

#[test]
fn connection_refused_and_timeout_are_typed() {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let closed_addr = listener.local_addr().unwrap();
    drop(listener);
    let settings =
        TorrentClientSettings::new(format!("http://{closed_addr}/gui/"), "admin", "secret", false);
    let refused_client = UTorrentClient::from_settings(settings).unwrap();
    let error = run(refused_client.test_connection()).unwrap_err();
    assert!(
        matches!(error, TorrentError::ConnectionRefused(_)),
        "expected ConnectionRefused, got {error:?}"
    );

    let server = MockServer::scripted(vec![
        token_page(Some("guid-1"), "tok-1").delayed(Duration::from_millis(600))
    ]);
    let client = client_with_timeout(&server, Duration::from_millis(250));
    let error = run(client.test_connection()).unwrap_err();
    assert_eq!(error, TorrentError::Timeout);
    assert_eq!(server.request_count(), 1);
}

#[test]
fn oversized_and_malformed_responses_are_rejected() {
    let huge_body = format!("{{\"torrents\":[]}}{}", "x".repeat(MAX_RESPONSE_BYTES));
    let oversized_server =
        MockServer::scripted(vec![token_page(Some("guid-1"), "tok-1"), MockReply::json(huge_body)]);
    let oversized_client = client_for(&oversized_server);
    let error = run(oversized_client.list_torrents()).unwrap_err();
    assert_eq!(error, TorrentError::ResponseTooLarge);

    let malformed_server = MockServer::scripted(vec![
        token_page(Some("guid-1"), "tok-1"),
        MockReply::json("not json"),
    ]);
    let malformed_client = client_for(&malformed_server);
    let error = run(malformed_client.list_torrents()).unwrap_err();
    assert!(matches!(error, TorrentError::ParseError(_)));
}

#[test]
fn token_page_anomalies_map_to_typed_errors() {
    let no_token_server = MockServer::scripted(vec![MockReply::html("<html>not uTorrent</html>")]);
    let client = client_for(&no_token_server);
    assert!(matches!(run(client.test_connection()), Err(TorrentError::WrongPort(_))));

    let no_guid_server = MockServer::scripted(vec![token_page(None, "tok-1")]);
    let client = client_for(&no_guid_server);
    assert!(matches!(run(client.test_connection()), Err(TorrentError::TokenFailed(_))));

    let missing_token_server = MockServer::scripted(vec![
        MockReply::html("<html>no token</html>").header("Set-Cookie", "GUID=guid-1; path=/")
    ]);
    let client = client_for(&missing_token_server);
    assert!(matches!(run(client.test_connection()), Err(TorrentError::TokenFailed(_))));

    let unsafe_token_server = MockServer::scripted(vec![token_page(Some("guid-1"), "AB&CD")]);
    let client = client_for(&unsafe_token_server);
    assert!(matches!(run(client.test_connection()), Err(TorrentError::TokenFailed(_))));
}

#[test]
fn add_url_encodes_full_source_and_returns_magnet_hash() {
    let server = MockServer::start(|request, _index| {
        if request.path() == "/gui/token.html" {
            return token_page(Some("guid-1"), "tok-1");
        }
        MockReply::json(json!({ "build": 44170 }).to_string())
    });
    let client = client_for(&server);
    let magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=My%20Book&tr=http%3A%2F%2Ftracker.example%2Fannounce";
    let parsed_hash = run(client.add_url(magnet)).unwrap();
    assert_eq!(parsed_hash.as_deref(), Some("0123456789ABCDEF0123456789ABCDEF01234567"));
    let requests = server.requests();
    let api = &requests[1];
    assert_eq!(api.raw_query().split('&').next(), Some("token=tok-1"));
    let pairs = api.query_pairs();
    assert_eq!(pairs.len(), 3, "magnet must stay inside the encoded s param");
    assert_eq!(pairs[0], ("token".to_string(), "tok-1".to_string()));
    assert_eq!(pairs[1], ("action".to_string(), "add-url".to_string()));
    assert_eq!(pairs[2], ("s".to_string(), magnet.to_string()));
    assert!(!api.raw_query().contains("&tr="));

    let url_hash = run(client.add_url("https://example.com/book.torrent")).unwrap();
    assert_eq!(url_hash, None);
    let invalid_error = run(client.add_url("file:///etc/passwd")).unwrap_err();
    assert!(matches!(invalid_error, TorrentError::InvalidInput(_)));
    assert_eq!(server.request_count(), 3, "invalid source must not reach the server");
}

#[test]
fn api_error_field_maps_to_api_error() {
    let server = MockServer::scripted(vec![
        token_page(Some("guid-1"), "tok-1"),
        MockReply::json(json!({ "build": 44170, "error": "invalid url" }).to_string()),
    ]);
    let client = client_for(&server);
    let error = run(client.add_url("https://example.com/book.torrent")).unwrap_err();
    assert_eq!(error, TorrentError::ApiError("invalid url".to_string()));
}

#[test]
fn allowlisted_actions_and_multiple_hashes() {
    let hash_a = hash(0x0A);
    let hash_b = hash(0x0B);
    let closure_hash = hash_a.clone();
    let server = MockServer::start(move |request, _index| {
        if request.path() == "/gui/token.html" {
            return token_page(Some("guid-1"), "tok-1");
        }
        let pairs = request.query_pairs();
        let action = pairs
            .iter()
            .find(|(key, _)| key == "action")
            .map(|(_, value)| value.as_str())
            .unwrap_or("");
        match action {
            "getfiles" => MockReply::json(
                json!({
                    "files": [[closure_hash.clone(), [["book.epub", 100, 50, 2]]]]
                })
                .to_string(),
            ),
            "getprops" => {
                MockReply::json(json!({ "props": [{ "hash": closure_hash }] }).to_string())
            }
            _ => MockReply::json(json!({ "build": 44170 }).to_string()),
        }
    });
    let client = client_for(&server);
    let both = vec![hash_a.clone(), hash_b.clone()];
    run(client.start_torrents(&both)).unwrap();
    run(client.stop_torrents(&[hash_a.clone()])).unwrap();
    run(client.pause_torrents(&[hash_a.clone()])).unwrap();
    run(client.unpause_torrents(&[hash_a.clone()])).unwrap();
    run(client.remove_torrents(&[hash_a.clone()])).unwrap();
    run(client.remove_torrents_and_data(&[hash_a.clone()])).unwrap();
    let files = run(client.get_files(&hash_a)).unwrap();
    assert_eq!(files.len(), 1);
    assert_eq!(files[0].name, "book.epub");
    let props = run(client.get_props(&hash_a)).unwrap();
    assert_eq!(props["props"][0]["hash"], hash_a);

    let requests = server.requests();
    let api_requests = &requests[1..];
    let actions: Vec<String> = api_requests
        .iter()
        .map(|request| {
            let pairs = request.query_pairs();
            assert_eq!(pairs[0].0, "token");
            pairs.iter().find(|(key, _)| key == "action").map(|(_, value)| value.clone()).unwrap()
        })
        .collect();
    assert_eq!(
        actions,
        vec!["start", "stop", "pause", "unpause", "remove", "removedata", "getfiles", "getprops"]
    );
    let start_hashes: Vec<String> = api_requests[0]
        .query_pairs()
        .into_iter()
        .filter(|(key, _)| key == "hash")
        .map(|(_, value)| value)
        .collect();
    assert_eq!(start_hashes, vec![hash_a.clone(), hash_b]);

    let count_before = server.request_count();
    let invalid = run(client.pause_torrents(&["not-a-hash".to_string()])).unwrap_err();
    assert!(matches!(invalid, TorrentError::InvalidInput(_)));
    let empty = run(client.start_torrents(&[])).unwrap_err();
    assert!(matches!(empty, TorrentError::InvalidInput(_)));
    assert_eq!(server.request_count(), count_before);
}

#[test]
fn selection_sets_all_files_skip_then_wanted_normal() {
    let target = hash(0x0C);
    let server = MockServer::start(|request, _index| {
        if request.path() == "/gui/token.html" {
            return token_page(Some("guid-1"), "tok-1");
        }
        MockReply::json(json!({ "build": 44170 }).to_string())
    });
    let client = client_for(&server);
    run(client.select_files(&target, 3, &[2, 0, 2])).unwrap();
    let requests = server.requests();
    assert_eq!(requests.len(), 3, "token + two setprio calls");
    let first = requests[1].query_pairs();
    assert_eq!(first[1], ("action".to_string(), "setprio".to_string()));
    assert_eq!(first[2], ("hash".to_string(), target.clone()));
    assert_eq!(first[3], ("p".to_string(), "0".to_string()));
    let skip_indices: Vec<&str> =
        first.iter().filter(|(key, _)| key == "f").map(|(_, value)| value.as_str()).collect();
    assert_eq!(skip_indices, vec!["0", "1", "2"]);
    let second = requests[2].query_pairs();
    assert_eq!(second[3], ("p".to_string(), "2".to_string()));
    let wanted_indices: Vec<&str> =
        second.iter().filter(|(key, _)| key == "f").map(|(_, value)| value.as_str()).collect();
    assert_eq!(wanted_indices, vec!["0", "2"]);

    let count_before = server.request_count();
    let out_of_range = run(client.select_files(&target, 2, &[2])).unwrap_err();
    assert!(matches!(out_of_range, TorrentError::InvalidInput(_)));
    assert_eq!(server.request_count(), count_before);

    run(client.select_files(&target, 2, &[])).unwrap();
    let skip_only = server.requests().last().unwrap().query_pairs();
    assert_eq!(skip_only[3], ("p".to_string(), "0".to_string()));
    let skip_only_indices: Vec<&str> =
        skip_only.iter().filter(|(key, _)| key == "f").map(|(_, value)| value.as_str()).collect();
    assert_eq!(skip_only_indices, vec!["0", "1"]);

    let count_before = server.request_count();
    run(client.set_file_priorities(&target, FilePriority::Skip, &[])).unwrap();
    assert_eq!(server.request_count(), count_before, "empty priority set is a no-op");
}

#[test]
fn endpoint_policy_and_config_validation() {
    let default_client =
        UTorrentClient::from_settings(TorrentClientSettings::new("", "admin", "", false)).unwrap();
    assert_eq!(default_client.config.base_url.as_str(), DEFAULT_UTORRENT_ENDPOINT);

    for allowed in [
        "http://127.0.0.1:8080/gui/",
        "http://localhost:8080/gui/",
        "http://[::1]:8080/gui/",
        "https://127.0.0.1:443/gui/",
    ] {
        assert!(
            UTorrentConfig::from_settings(&TorrentClientSettings::new(
                allowed, "admin", "blank-ok", false
            ))
            .is_ok(),
            "expected allowed endpoint {allowed}"
        );
    }

    let lan_settings =
        TorrentClientSettings::new("http://192.168.1.10:8080/gui/", "admin", "", false);
    assert!(matches!(
        UTorrentConfig::from_settings(&lan_settings),
        Err(TorrentError::EndpointNotAllowed(_))
    ));
    let lan_allowed =
        TorrentClientSettings::new("http://192.168.1.10:8080/gui/", "admin", "", true);
    assert!(UTorrentConfig::from_settings(&lan_allowed).is_ok());

    for blocked in [
        "http://8.8.8.8:8080/gui/",
        "http://169.254.169.254:8080/gui/",
        "http://example.com:8080/gui/",
    ] {
        let settings = TorrentClientSettings::new(blocked, "admin", "", true);
        assert!(
            matches!(
                UTorrentConfig::from_settings(&settings),
                Err(TorrentError::EndpointNotAllowed(_)) | Err(TorrentError::InvalidConfig(_))
            ),
            "expected blocked endpoint {blocked}"
        );
    }

    for invalid in [
        "http://user:pass@127.0.0.1:8080/gui/",
        "ftp://127.0.0.1/gui/",
        "http://127.0.0.1:8080/gui/?token=x",
        "http://127.0.0.1:8080/gui/#frag",
        "not a url",
    ] {
        let settings = TorrentClientSettings::new(invalid, "admin", "", false);
        let result = UTorrentConfig::from_settings(&settings);
        assert!(result.is_err(), "expected invalid endpoint {invalid}");
    }

    let empty_username =
        UTorrentConfig::from_settings(&TorrentClientSettings::new("", "  ", "", false));
    assert!(matches!(empty_username, Err(TorrentError::InvalidConfig(_))));

    let custom = UTorrentConfig::from_settings(&TorrentClientSettings::new(
        "http://127.0.0.1:8080/custom",
        "admin",
        "",
        false,
    ))
    .unwrap();
    assert_eq!(custom.base_url.path(), "/custom/");

    let settings =
        TorrentClientSettings::new("http://127.0.0.1:8080/gui/", "admin", "s3cret", false);
    let rendered = format!("{settings:?}");
    assert!(!rendered.contains("s3cret"));
    assert!(rendered.contains("[redacted]"));
}
