-- 0031_book_user_state_sync: per-field sync stamps for rating / status / favorite,
-- and sync identity + soft delete for collections.
--
-- Where each field lives (unchanged by this migration, only stamped):
--   rating    -> books.rating (new)
--   status    -> book_reading_status.status (NULL = automatic = no row)
--   favorite  -> membership of the system collection id 1 ("Favoritos") in book_collections
-- Each has its own `*_updated_at` on `books`, the unit of last-write-wins against
-- user_books.{rating,reading_status,is_favorite}_updated_at on the server.
-- Timestamps are RFC 3339 UTC. NULL means "never set on this device".

ALTER TABLE books ADD COLUMN rating INTEGER CHECK (rating IS NULL OR rating BETWEEN 1 AND 5);
ALTER TABLE books ADD COLUMN rating_updated_at TEXT;
ALTER TABLE books ADD COLUMN reading_status_updated_at TEXT;
ALTER TABLE books ADD COLUMN favorite_updated_at TEXT;

-- remote_id is the server-side uuid; system collections never sync, so it stays NULL for them.
ALTER TABLE collections ADD COLUMN remote_id TEXT;
ALTER TABLE collections ADD COLUMN updated_at TEXT;
ALTER TABLE collections ADD COLUMN deleted_at TEXT;
ALTER TABLE book_collections ADD COLUMN updated_at TEXT;
ALTER TABLE book_collections ADD COLUMN deleted_at TEXT;

UPDATE collections
SET updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now'),
    remote_id = CASE WHEN is_system = 0 THEN lower(
      hex(randomblob(4)) || '-' || hex(randomblob(2)) || '-4' || substr(hex(randomblob(2)), 2) || '-' ||
      substr('89ab', 1 + (abs(random()) % 4), 1) || substr(hex(randomblob(2)), 2) || '-' ||
      hex(randomblob(6))) END;
UPDATE book_collections SET updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now');

-- Existing manual choices get a stamp so the first sync pushes them.
UPDATE books SET favorite_updated_at = strftime('%Y-%m-%dT%H:%M:%fZ', 'now')
WHERE id IN (SELECT book_id FROM book_collections WHERE collection_id = 1);

CREATE UNIQUE INDEX IF NOT EXISTS idx_collections_remote_id
  ON collections(remote_id) WHERE remote_id IS NOT NULL;
