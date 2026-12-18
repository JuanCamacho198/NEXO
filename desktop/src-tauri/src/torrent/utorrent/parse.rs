use serde_json::Value;

use super::super::error::TorrentError;
use super::super::model::{derive_status, FilePriority, Torrent, TorrentFile};

fn parse_error(detail: impl Into<String>) -> TorrentError {
    TorrentError::ParseError(detail.into())
}

fn u64_at(values: &[Value], index: usize) -> u64 {
    match values.get(index) {
        Some(Value::Number(number)) => number
            .as_u64()
            .or_else(|| number.as_i64().and_then(|value| u64::try_from(value).ok()))
            .unwrap_or(0),
        _ => 0,
    }
}

fn u32_at(values: &[Value], index: usize) -> u32 {
    u32::try_from(u64_at(values, index)).unwrap_or(u32::MAX)
}

fn string_at(values: &[Value], index: usize) -> Option<String> {
    values.get(index).and_then(Value::as_str).map(ToOwned::to_owned)
}

fn non_empty_string_at(values: &[Value], index: usize) -> Option<String> {
    string_at(values, index).filter(|value| !value.is_empty())
}

fn timestamp_at(values: &[Value], index: usize) -> Option<i64> {
    let value = values.get(index)?;
    let timestamp = value
        .as_i64()
        .or_else(|| value.as_u64().and_then(|raw| i64::try_from(raw).ok()))
        .unwrap_or(0);
    (timestamp > 0).then_some(timestamp)
}

fn parse_torrent_tuple(tuple: &[Value]) -> Option<Torrent> {
    let raw_hash = non_empty_string_at(tuple, 0)?;
    let hash = raw_hash.to_ascii_uppercase();
    let status_bits = u32_at(tuple, 1);
    let progress_permille = u32_at(tuple, 4);
    let peers_connected =
        (tuple.len() > 12).then(|| u32_at(tuple, 12).saturating_add(u32_at(tuple, 14)));
    let peers_seen =
        (tuple.len() > 13).then(|| u32_at(tuple, 13).saturating_add(u32_at(tuple, 15)));
    Some(Torrent {
        hash,
        status_bits,
        status: derive_status(status_bits, progress_permille),
        name: string_at(tuple, 2).unwrap_or_default(),
        size_bytes: u64_at(tuple, 3),
        progress_permille,
        progress_percent: f64::from(progress_permille.min(1000)) / 10.0,
        downloaded_bytes: u64_at(tuple, 5),
        uploaded_bytes: u64_at(tuple, 6),
        ratio_permille: u64_at(tuple, 7),
        upload_speed_bps: u64_at(tuple, 8),
        download_speed_bps: u64_at(tuple, 9),
        eta_seconds: u64_at(tuple, 10),
        label: string_at(tuple, 11).unwrap_or_default(),
        download_url: non_empty_string_at(tuple, 19),
        status_message: non_empty_string_at(tuple, 21),
        added_at: timestamp_at(tuple, 23),
        completed_at: timestamp_at(tuple, 24),
        save_path: non_empty_string_at(tuple, 26),
        peers_connected,
        peers_seen,
    })
}

pub fn parse_list_value(value: &Value) -> Result<Vec<Torrent>, TorrentError> {
    let root = value.as_object().ok_or_else(|| parse_error("list response is not an object"))?;
    let entries = root
        .get("torrents")
        .and_then(Value::as_array)
        .ok_or_else(|| parse_error("list response is missing the torrents array"))?;
    let mut torrents = Vec::with_capacity(entries.len());
    for entry in entries {
        let Some(tuple) = entry.as_array() else {
            continue;
        };
        if let Some(torrent) = parse_torrent_tuple(tuple) {
            torrents.push(torrent);
        }
    }
    Ok(torrents)
}

#[cfg(test)]
pub fn parse_list_body(body: &[u8]) -> Result<Vec<Torrent>, TorrentError> {
    let value: Value =
        serde_json::from_slice(body).map_err(|_| parse_error("list response is not valid JSON"))?;
    parse_list_value(&value)
}

fn parse_file_row(row: &[Value]) -> Option<TorrentFile> {
    if row.len() < 4 {
        return None;
    }
    let name = non_empty_string_at(row, 0)?;
    let priority_code = u32_at(row, 3);
    let priority = FilePriority::from_code(priority_code).unwrap_or(FilePriority::Normal);
    Some(TorrentFile {
        name,
        size_bytes: u64_at(row, 1),
        downloaded_bytes: u64_at(row, 2),
        priority,
    })
}

pub fn parse_files_value(value: &Value, hash: &str) -> Result<Vec<TorrentFile>, TorrentError> {
    let root =
        value.as_object().ok_or_else(|| parse_error("getfiles response is not an object"))?;
    let entries = root
        .get("files")
        .and_then(Value::as_array)
        .ok_or_else(|| parse_error("getfiles response is missing the files array"))?;
    let target = hash.to_ascii_uppercase();
    for entry in entries {
        let Some(pair) = entry.as_array() else {
            continue;
        };
        let Some(hash_value) = pair.first() else {
            continue;
        };
        let Some(rows_value) = pair.get(1) else {
            continue;
        };
        let Some(entry_hash) = hash_value.as_str() else {
            continue;
        };
        if !entry_hash.eq_ignore_ascii_case(&target) {
            continue;
        }
        let rows = rows_value
            .as_array()
            .ok_or_else(|| parse_error("getfiles torrent rows are not an array"))?;
        let mut files = Vec::with_capacity(rows.len());
        for row in rows {
            let Some(row) = row.as_array() else {
                continue;
            };
            if let Some(file) = parse_file_row(row) {
                files.push(file);
            }
        }
        return Ok(files);
    }
    Ok(Vec::new())
}

/// Extract the token from the classic WebUI `token.html` response.
pub fn extract_token_from_html(html: &str) -> Option<String> {
    let lower = html.to_ascii_lowercase();
    let single = lower.find("id='token'");
    let double = lower.find("id=\"token\"");
    let marker = match (single, double) {
        (Some(a), Some(b)) => a.min(b),
        (Some(a), None) => a,
        (None, Some(b)) => b,
        (None, None) => return None,
    };
    let tag_end = lower[marker..].find('>')? + marker;
    let value_start = tag_end + 1;
    let value_end = lower[value_start..].find('<')? + value_start;
    let token = html.get(value_start..value_end)?.trim();
    if token.is_empty() {
        return None;
    }
    Some(token.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::torrent::model::TorrentStatus;
    use serde_json::json;

    fn full_tuple() -> Vec<Value> {
        json!([
            "abc123",
            203,
            "Example Book.epub",
            12345,
            500,
            400,
            100,
            250,
            10,
            20,
            120,
            "books",
            3,
            10,
            2,
            5,
            0,
            0,
            0,
            "http://example/t.torrent",
            0,
            "some message",
            0,
            1700000000,
            0,
            0,
            "/downloads/books"
        ])
        .as_array()
        .unwrap()
        .clone()
    }

    #[test]
    fn parses_full_tuple_by_index() {
        let value = json!({ "build": 1, "torrents": [full_tuple()] });
        let torrents = parse_list_value(&value).unwrap();
        assert_eq!(torrents.len(), 1);
        let torrent = &torrents[0];
        assert_eq!(torrent.hash, "ABC123");
        assert_eq!(torrent.status_bits, 203);
        assert_eq!(torrent.status, TorrentStatus::Checking);
        assert_eq!(torrent.name, "Example Book.epub");
        assert_eq!(torrent.size_bytes, 12345);
        assert_eq!(torrent.progress_permille, 500);
        assert_eq!(torrent.progress_percent, 50.0);
        assert_eq!(torrent.downloaded_bytes, 400);
        assert_eq!(torrent.uploaded_bytes, 100);
        assert_eq!(torrent.ratio_permille, 250);
        assert_eq!(torrent.upload_speed_bps, 10);
        assert_eq!(torrent.download_speed_bps, 20);
        assert_eq!(torrent.eta_seconds, 120);
        assert_eq!(torrent.label, "books");
        assert_eq!(torrent.download_url.as_deref(), Some("http://example/t.torrent"));
        assert_eq!(torrent.status_message.as_deref(), Some("some message"));
        assert_eq!(torrent.added_at, Some(1_700_000_000));
        assert_eq!(torrent.completed_at, None);
        assert_eq!(torrent.save_path.as_deref(), Some("/downloads/books"));
        assert_eq!(torrent.peers_connected, Some(5));
        assert_eq!(torrent.peers_seen, Some(15));
    }

    #[test]
    fn short_old_build_tuples_default_missing_fields() {
        let old_tuple = json!([
            "deadbeef",
            1,
            "Old Torrent",
            1000,
            1000,
            1000,
            0,
            0,
            0,
            0,
            0,
            "",
            0,
            0,
            0,
            0,
            0,
            0,
            0
        ]);
        let value = json!({ "build": 1, "torrents": [old_tuple] });
        let torrents = parse_list_value(&value).unwrap();
        assert_eq!(torrents.len(), 1);
        let torrent = &torrents[0];
        assert_eq!(torrent.hash, "DEADBEEF");
        assert_eq!(torrent.status, TorrentStatus::Seeding);
        assert_eq!(torrent.progress_percent, 100.0);
        assert_eq!(torrent.download_url, None);
        assert_eq!(torrent.save_path, None);
        assert_eq!(torrent.added_at, None);
    }

    #[test]
    fn unknown_long_tuples_and_malformed_entries_are_tolerated() {
        let long_tuple = json!([
            "hash1",
            0,
            "Long",
            1,
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            "",
            0,
            0,
            0,
            0,
            0,
            0,
            0,
            "",
            0,
            "",
            0,
            0,
            0,
            0,
            "/save",
            "extra-field",
            99
        ]);
        let value = json!({ "torrents": [long_tuple, "not-a-tuple", [], ["only-two", 0]] });
        let torrents = parse_list_value(&value).unwrap();
        assert_eq!(torrents.len(), 2);
        assert_eq!(torrents[0].name, "Long");
        assert_eq!(torrents[0].save_path.as_deref(), Some("/save"));
        assert_eq!(torrents[1].name, "");
        assert_eq!(torrents[1].status, TorrentStatus::Queued);
    }

    #[test]
    fn rejects_non_json_and_wrong_shape() {
        assert!(matches!(parse_list_body(b"not json"), Err(TorrentError::ParseError(_))));
        let value = json!({ "build": 1 });
        assert!(matches!(parse_list_value(&value), Err(TorrentError::ParseError(_))));
        assert!(matches!(parse_list_value(&json!([1, 2, 3])), Err(TorrentError::ParseError(_))));
    }

    #[test]
    fn parses_getfiles_flat_pairs_with_defensive_rows() {
        let value = json!({
            "build": 1,
            "files": [
                ["other", [["other.mkv", 1, 0, 0]]],
                ["aaBB", [
                    ["book.epub", 100, 50, 2, 8, 0],
                    ["cover.jpg", 10, 10, 0],
                    ["short-row"],
                    [123, 1, 1, 1],
                    ["unknown-prio.txt", 5, 0, 7]
                ]]
            ]
        });
        let files = parse_files_value(&value, "AABB").unwrap();
        assert_eq!(files.len(), 3);
        assert_eq!(
            files[0],
            TorrentFile {
                name: "book.epub".to_string(),
                size_bytes: 100,
                downloaded_bytes: 50,
                priority: FilePriority::Normal,
            }
        );
        assert_eq!(files[1].priority, FilePriority::Skip);
        assert_eq!(files[2].name, "unknown-prio.txt");
        assert_eq!(files[2].priority, FilePriority::Normal);
        assert_eq!(files[2].size_bytes, 5);
    }

    #[test]
    fn getfiles_missing_hash_returns_empty_and_bad_shape_errors() {
        let value = json!({ "files": [["other", []]] });
        assert!(parse_files_value(&value, "AABB").unwrap().is_empty());
        let bad_pair = json!({ "files": [["AABB", "not-rows"]] });
        assert!(matches!(parse_files_value(&bad_pair, "AABB"), Err(TorrentError::ParseError(_))));
        assert!(matches!(
            parse_files_value(&json!({ "build": 1 }), "AABB"),
            Err(TorrentError::ParseError(_))
        ));
    }

    #[test]
    fn extracts_token_from_token_div() {
        assert_eq!(
            extract_token_from_html(
                "<html><div id='token' style='display:none;'>ABC123</div></html>"
            )
            .as_deref(),
            Some("ABC123")
        );
        assert_eq!(extract_token_from_html("<div id=\"token\">XYZ</div>").as_deref(), Some("XYZ"));
        assert_eq!(extract_token_from_html("<html>no token here</html>"), None);
        assert_eq!(extract_token_from_html("<div id='token'></div>"), None);
    }
}
