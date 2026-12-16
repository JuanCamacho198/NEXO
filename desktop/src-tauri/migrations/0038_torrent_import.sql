-- 0024_torrent_import: import state for completed torrent transfers and the
-- provenance record of each file handed to the local-library import pipeline.
--
-- `torrent_transfers` keeps the T11 registry shape; the import columns are
-- additive and default to `pending` so rows that finished before this migration
-- are picked up once on the next reconcile/poll tick. `import_status` is one of
-- `pending`, `imported`, `not_found`, `error`. Failures record a stable
-- `TORRENT_IMPORT_*` (or mapped `TORRENT_CLIENT_*`) code for T13 health.
ALTER TABLE torrent_transfers ADD COLUMN import_status TEXT NOT NULL DEFAULT 'pending';
ALTER TABLE torrent_transfers ADD COLUMN import_error_code TEXT;
ALTER TABLE torrent_transfers ADD COLUMN import_book_id TEXT;
ALTER TABLE torrent_transfers ADD COLUMN import_file_name TEXT;
ALTER TABLE torrent_transfers ADD COLUMN import_attempted_at INTEGER;
ALTER TABLE torrent_transfers ADD COLUMN imported_at INTEGER;

-- Torrent provenance extension mirrored onto `books.source_addon_id` /
-- `books.source_item_id` by the import pipeline. `source_identifier` is the
-- magnet-free `torrent://<infoHash>` identifier. The table is intentionally not
-- keyed by a foreign key to `torrent_transfers`: cancelling or evicting a
-- registry row must not erase where an already imported book came from.
-- `(info_hash, file_path)` is the idempotency key for one finished file.
CREATE TABLE IF NOT EXISTS torrent_imports (
    info_hash TEXT NOT NULL,
    file_path TEXT NOT NULL,
    addon_id TEXT NOT NULL,
    book_id TEXT NOT NULL,
    option_book_id TEXT,
    torrent_name TEXT,
    option_name TEXT,
    option_title TEXT,
    file_name TEXT NOT NULL,
    format TEXT NOT NULL,
    file_size_bytes INTEGER NOT NULL,
    source_identifier TEXT NOT NULL,
    imported_at INTEGER NOT NULL,
    PRIMARY KEY (info_hash, file_path)
);

CREATE INDEX IF NOT EXISTS idx_torrent_imports_book_id ON torrent_imports(book_id);
