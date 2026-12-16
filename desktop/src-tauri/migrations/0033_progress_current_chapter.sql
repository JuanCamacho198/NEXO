-- 0033_progress_current_chapter: 1-based chapter the reader was last on (same unit as books.chapter_count).
-- NULL = unknown; local only, never synced.
ALTER TABLE reading_progress ADD COLUMN current_chapter INTEGER;
