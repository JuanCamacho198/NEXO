CREATE TABLE IF NOT EXISTS audiobook_epub_links (
  audiobook_id TEXT PRIMARY KEY REFERENCES books(id) ON DELETE CASCADE,
  epub_book_id TEXT NOT NULL REFERENCES books(id) ON DELETE CASCADE,
  updated_at TEXT NOT NULL DEFAULT (datetime('now'))
);
