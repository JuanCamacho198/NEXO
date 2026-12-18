use thiserror::Error;

/// Typed failures returned by any [`crate::torrent::TorrentClient`] implementation.
///
/// Messages never include credentials or request tokens; T13 maps these variants
/// to user-facing diagnostics without leaking secrets.
#[derive(Debug, Error, Clone, PartialEq, Eq)]
pub enum TorrentError {
    #[error(
        "could not connect to the torrent client (is it running, and is the port correct?): {0}"
    )]
    ConnectionRefused(String),

    #[error("the torrent client is unreachable: {0}")]
    Unreachable(String),

    #[error("the configured endpoint did not respond like a torrent WebUI: {0}")]
    WrongPort(String),

    #[error("authentication with the torrent client failed")]
    AuthFailed,

    #[error("torrent client token negotiation failed: {0}")]
    TokenFailed(String),

    #[error("unexpected HTTP status from the torrent client: {0}")]
    UnexpectedStatus(u16),

    #[error("could not parse the torrent client response: {0}")]
    ParseError(String),

    #[error("the torrent client request timed out")]
    Timeout,

    /// A magnet's details never arrived: nobody shared them in time.
    #[error("no peer shared the torrent's details in time")]
    MetadataTimeout,

    #[error("the torrent client response exceeded the size limit")]
    ResponseTooLarge,

    #[error("the torrent client reported an API error: {0}")]
    ApiError(String),

    #[error("invalid torrent client configuration: {0}")]
    InvalidConfig(String),

    #[error("invalid torrent client input: {0}")]
    InvalidInput(String),

    #[error("the torrent client endpoint address is not allowed: {0}")]
    EndpointNotAllowed(String),
}
