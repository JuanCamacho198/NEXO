//! Torrent client port and adapters.
//!
//! Two [`TorrentClient`] implementations exist: the external uTorrent classic
//! WebUI adapter and the in-process embedded `librqbit` engine. All endpoints
//! are built from user settings, never from addon-provided URLs, and every
//! operation is limited to an allowlisted set of actions.

pub mod credentials;
pub mod embedded;
pub mod error;
pub mod model;
pub mod port;
pub mod utorrent;

pub use credentials::{
    CredentialError, CredentialStore, DpapiFileCredentialStore, UTORRENT_SERVICE,
};
pub use embedded::{EmbeddedTorrentClient, EmbeddedTorrentSettings};
pub use error::TorrentError;
pub use model::{
    derive_status, info_hash_from_magnet, status_bits, status_message_indicates_disk_full,
    FilePriority, Torrent, TorrentFile, TorrentStatus,
};
pub use port::{normalize_file_selection, TorrentClient, TorrentClientSettings, TorrentFuture};
pub use utorrent::{
    validate_endpoint, UTorrentClient, DEFAULT_UTORRENT_ENDPOINT, MAX_RESPONSE_BYTES,
};
