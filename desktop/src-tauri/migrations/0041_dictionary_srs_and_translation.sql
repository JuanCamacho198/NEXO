-- 0041_dictionary_srs_and_translation: nullable translation and Leitner SRS review timestamps.
-- Additive and nullable only: no default, no backfill, no index. A pre-existing row
-- stays valid and reads NULL for every new column (due immediately for SRS review).
ALTER TABLE dictionary_words ADD COLUMN translation TEXT;
ALTER TABLE dictionary_words ADD COLUMN next_review_at TEXT;
ALTER TABLE dictionary_words ADD COLUMN last_reviewed_at TEXT;
