-- 0023_torrent_transfers: bounded registry of torrent transfers NEXO started.
-- The primary key is the normalized lowercase 40-char hex info hash. Only
-- rows in this table are ever adopted by torrent commands or reconciled
-- against the local client; user-added torrents are never touched.
CREATE TABLE IF NOT EXISTS torrent_transfers (
    info_hash TEXT PRIMARY KEY,
    addon_id TEXT NOT NULL,
    book_id TEXT,
    name TEXT,
    title TEXT,
    format_hint TEXT,
    file_idx INTEGER,
    file_must_include TEXT,
    sources_json TEXT NOT NULL,
    added_at INTEGER NOT NULL,
    last_status TEXT NOT NULL,
    error_code TEXT,
    progress_percent REAL NOT NULL DEFAULT 0,
    downloaded_bytes INTEGER NOT NULL DEFAULT 0,
    total_bytes INTEGER NOT NULL DEFAULT 0,
    download_speed_bps INTEGER NOT NULL DEFAULT 0,
    upload_speed_bps INTEGER NOT NULL DEFAULT 0,
    eta_seconds INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_torrent_transfers_addon_id ON torrent_transfers(addon_id);
