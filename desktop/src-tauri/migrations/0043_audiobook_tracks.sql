CREATE TABLE IF NOT EXISTS audiobook_tracks (
  id TEXT PRIMARY KEY,
  book_id TEXT NOT NULL REFERENCES books(id) ON DELETE CASCADE,
  track_index INTEGER NOT NULL,
  title TEXT NOT NULL,
  local_path TEXT NOT NULL,
  remote_url TEXT,
  duration_ms INTEGER NOT NULL DEFAULT 0,
  byte_size INTEGER NOT NULL DEFAULT 0,
  UNIQUE(book_id, track_index)
);
CREATE INDEX IF NOT EXISTS idx_audiobook_tracks_book_id ON audiobook_tracks(book_id, track_index);
