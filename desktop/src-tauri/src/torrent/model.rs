/// Priority assigned to a torrent file (matches the classic WebUI `setprio` codes).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FilePriority {
    Skip,
    Low,
    Normal,
    High,
}

impl FilePriority {
    pub const fn code(self) -> u8 {
        match self {
            FilePriority::Skip => 0,
            FilePriority::Low => 1,
            FilePriority::Normal => 2,
            FilePriority::High => 3,
        }
    }

    pub fn from_code(code: u32) -> Option<Self> {
        match code {
            0 => Some(FilePriority::Skip),
            1 => Some(FilePriority::Low),
            2 => Some(FilePriority::Normal),
            3 => Some(FilePriority::High),
            _ => None,
        }
    }
}

/// Coarse torrent state derived from the WebUI status bitfield and progress.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TorrentStatus {
    Queued,
    Downloading,
    Seeding,
    Error,
    Paused,
    Done,
    Checking,
}

/// Status bits from the classic WebUI `list=1` tuple (field 1).
pub mod status_bits {
    pub const STARTED: u32 = 1;
    pub const CHECKING: u32 = 2;
    pub const START_AFTER_CHECK: u32 = 4;
    pub const CHECKED: u32 = 8;
    pub const ERROR: u32 = 16;
    pub const PAUSED: u32 = 32;
    pub const QUEUED: u32 = 64;
    pub const LOADED: u32 = 128;
}

/// Derive a coarse status from the uTorrent status bitfield and progress-per-mil.
pub fn derive_status(status_bits: u32, progress_permille: u32) -> TorrentStatus {
    let complete = progress_permille >= 1000;
    if status_bits & status_bits::ERROR != 0 {
        return TorrentStatus::Error;
    }
    if status_bits & status_bits::CHECKING != 0 {
        return TorrentStatus::Checking;
    }
    if status_bits & status_bits::PAUSED != 0 {
        return TorrentStatus::Paused;
    }
    if complete {
        return if status_bits & status_bits::STARTED != 0 {
            TorrentStatus::Seeding
        } else {
            TorrentStatus::Done
        };
    }
    if status_bits & status_bits::QUEUED != 0 {
        return TorrentStatus::Queued;
    }
    if status_bits & status_bits::STARTED != 0 {
        return TorrentStatus::Downloading;
    }
    TorrentStatus::Queued
}

/// One torrent entry parsed from a `list=1` response.
#[derive(Debug, Clone, PartialEq)]
pub struct Torrent {
    pub hash: String,
    pub status_bits: u32,
    pub status: TorrentStatus,
    pub name: String,
    pub size_bytes: u64,
    pub progress_permille: u32,
    /// Progress in percent (0.0..=100.0), derived from `progress_permille`.
    pub progress_percent: f64,
    pub downloaded_bytes: u64,
    pub uploaded_bytes: u64,
    pub ratio_permille: u64,
    pub upload_speed_bps: u64,
    pub download_speed_bps: u64,
    pub eta_seconds: u64,
    pub label: String,
    pub download_url: Option<String>,
    pub status_message: Option<String>,
    pub added_at: Option<i64>,
    pub completed_at: Option<i64>,
    pub save_path: Option<String>,
    pub peers_connected: Option<u32>,
    pub peers_seen: Option<u32>,
}

impl Torrent {
    pub fn is_complete(&self) -> bool {
        self.progress_permille >= 1000
    }

    /// True when uTorrent reports an error whose status message indicates the
    /// download target is out of disk space (or the volume cannot be written).
    pub fn indicates_disk_full(&self) -> bool {
        status_message_indicates_disk_full(self.status_message.as_deref().unwrap_or(""))
    }
}

/// Bounded, case-insensitive heuristic over uTorrent's status message text for
/// disk-full failures. Kept independent of the status bitfield so either the
/// error bit or the text alone can surface the typed disk-full hint.
pub fn status_message_indicates_disk_full(message: &str) -> bool {
    let text = message.trim().to_ascii_lowercase();
    if text.is_empty() {
        return false;
    }
    const PATTERNS: [&str; 14] = [
        "disk full",
        "disk is full",
        "no disk space",
        "no space",
        "not enough space",
        "not enough disk",
        "not enough room",
        "insufficient space",
        "insufficient disk",
        "out of disk",
        "out of space",
        "disco lleno",
        "sin espacio",
        "espacio insuficiente",
    ];
    PATTERNS.iter().any(|pattern| text.contains(pattern))
}

/// One entry parsed from `action=getfiles`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TorrentFile {
    pub name: String,
    pub size_bytes: u64,
    pub downloaded_bytes: u64,
    pub priority: FilePriority,
}

/// Extract the 40-char hex v1 info hash from a magnet URI, uppercased.
/// Returns `None` for non-magnets, base32-only hashes, or malformed values.
pub fn info_hash_from_magnet(magnet: &str) -> Option<String> {
    let trimmed = magnet.trim();
    if !trimmed.get(..7).is_some_and(|prefix| prefix.eq_ignore_ascii_case("magnet:")) {
        return None;
    }
    let parsed = url::Url::parse(trimmed).ok()?;
    if !parsed.scheme().eq_ignore_ascii_case("magnet") {
        return None;
    }
    for (key, value) in parsed.query_pairs() {
        if !key.eq_ignore_ascii_case("xt") {
            continue;
        }
        let lower = value.to_ascii_lowercase();
        let Some(hash) = lower.strip_prefix("urn:btih:") else {
            continue;
        };
        if hash.len() == 40 && hash.bytes().all(|byte| byte.is_ascii_hexdigit()) {
            return Some(hash.to_ascii_uppercase());
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn disk_full_torrent(message: Option<&str>) -> Torrent {
        Torrent {
            hash: "A".repeat(40),
            status_bits: status_bits::ERROR,
            status: TorrentStatus::Error,
            name: String::new(),
            size_bytes: 0,
            progress_permille: 0,
            progress_percent: 0.0,
            downloaded_bytes: 0,
            uploaded_bytes: 0,
            ratio_permille: 0,
            upload_speed_bps: 0,
            download_speed_bps: 0,
            eta_seconds: 0,
            label: String::new(),
            download_url: None,
            status_message: message.map(str::to_string),
            added_at: None,
            completed_at: None,
            save_path: None,
            peers_connected: None,
            peers_seen: None,
        }
    }

    #[test]
    fn magnet_hash_is_uppercased() {
        let magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Example";
        assert_eq!(
            info_hash_from_magnet(magnet),
            Some("0123456789ABCDEF0123456789ABCDEF01234567".to_string())
        );
    }

    #[test]
    fn magnet_hash_rejects_base32_and_invalid() {
        assert_eq!(
            info_hash_from_magnet("magnet:?xt=urn:btih:ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"),
            None
        );
        assert_eq!(info_hash_from_magnet("magnet:?xt=urn:btih:xyz"), None);
        assert_eq!(info_hash_from_magnet("magnet:?dn=no-hash"), None);
    }

    #[test]
    fn magnet_hash_skips_non_btih_xt_entries() {
        let magnet =
            "magnet:?xt=urn:btmh:1220abcd&xt=urn:btih:aaBBccDDeeFF00112233445566778899aAbBcCdD";
        assert_eq!(
            info_hash_from_magnet(magnet),
            Some("AABBCCDDEEFF00112233445566778899AABBCCDD".to_string())
        );
    }

    #[test]
    fn magnet_hash_returns_none_for_non_magnet() {
        assert_eq!(info_hash_from_magnet("https://example.com/a.torrent"), None);
        assert_eq!(info_hash_from_magnet("magnetx?xt=urn:btih:aa"), None);
    }

    #[test]
    fn status_derivation_prefers_error_checking_paused() {
        assert_eq!(
            derive_status(status_bits::ERROR | status_bits::PAUSED, 0),
            TorrentStatus::Error
        );
        assert_eq!(
            derive_status(status_bits::CHECKING | status_bits::STARTED, 500),
            TorrentStatus::Checking
        );
        assert_eq!(derive_status(status_bits::PAUSED, 1000), TorrentStatus::Paused);
        assert_eq!(derive_status(status_bits::STARTED, 1000), TorrentStatus::Seeding);
        assert_eq!(derive_status(status_bits::CHECKED, 1000), TorrentStatus::Done);
        assert_eq!(derive_status(status_bits::QUEUED, 10), TorrentStatus::Queued);
        assert_eq!(derive_status(status_bits::STARTED, 500), TorrentStatus::Downloading);
        assert_eq!(derive_status(status_bits::LOADED, 500), TorrentStatus::Queued);
    }

    #[test]
    fn disk_full_status_message_detection_is_case_insensitive_and_bounded() {
        assert!(status_message_indicates_disk_full("Not enough disk space"));
        assert!(status_message_indicates_disk_full("DISK FULL"));
        assert!(status_message_indicates_disk_full("No space left on device"));
        assert!(status_message_indicates_disk_full("Insufficient space"));
        assert!(!status_message_indicates_disk_full("Tracker error"));
        assert!(!status_message_indicates_disk_full(""));
        assert!(disk_full_torrent(Some("Not enough space on disk")).indicates_disk_full());
        assert!(!disk_full_torrent(None).indicates_disk_full());
    }

    #[test]
    fn priority_codes_round_trip() {
        for priority in
            [FilePriority::Skip, FilePriority::Low, FilePriority::Normal, FilePriority::High]
        {
            assert_eq!(FilePriority::from_code(priority.code() as u32), Some(priority));
        }
        assert_eq!(FilePriority::from_code(9), None);
    }
}
