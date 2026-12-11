-- 0032_book_descriptive_metadata: synopsis, publisher, tags and chapter count per book.
--
-- description / publisher / tags mirror user_books.description / publisher / tags on the server.
-- tags_json holds a JSON array of strings ('[]' = none). chapter_count is the number of linear
-- spine items of an EPUB (what the reader calls total chapters); NULL means "not scanned yet",
-- which is also the marker the background backfill selects on.
ALTER TABLE books ADD COLUMN description TEXT;
ALTER TABLE books ADD COLUMN publisher TEXT;
ALTER TABLE books ADD COLUMN tags_json TEXT NOT NULL DEFAULT '[]';
ALTER TABLE books ADD COLUMN chapter_count INTEGER;
