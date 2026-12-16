//! Torrent client port and adapters.
//!
//! Only the uTorrent classic WebUI adapter is implemented today; the
//! [`TorrentClient`] port keeps room for qBittorrent/Transmission later.
//! All endpoints are built from user settings, never from addon-provided URLs,
//! and every operation is limited to an allowlisted set of WebUI actions.

pub mod credentials;
pub mod error;
pub mod model;
pub mod port;
pub mod utorrent;

pub use credentials::{
    CredentialError, CredentialStore, DpapiFileCredentialStore, UTORRENT_SERVICE,
};
pub use error::TorrentError;
pub use model::{
    derive_status, info_hash_from_magnet, status_bits, status_message_indicates_disk_full,
    FilePriority, Torrent, TorrentFile, TorrentStatus,
};
pub use port::{normalize_file_selection, TorrentClient, TorrentClientSettings, TorrentFuture};
pub use utorrent::{
    validate_endpoint, UTorrentClient, DEFAULT_UTORRENT_ENDPOINT, MAX_RESPONSE_BYTES,
};
