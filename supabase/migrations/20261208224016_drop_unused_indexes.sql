-- Migration: drop two indexes that no query can use.
--
-- Measured on production: 0 scans each since stats were last reset.
--
--   idx_udw_norm (user_dictionary_words.normalized_word)
--     Every client filter on normalized_word also filters user_id (android
--     SupabaseDictionaryDataSource, desktop SupabaseDictionarySync), and the
--     upsert conflict target is (user_id, normalized_word). The unique index
--     user_dictionary_words_user_id_normalized_word_key already serves all of
--     those, so this single-column index is pure write cost.
--
--   idx_user_books_remote_reference (user_books.user_id, remote_provider, remote_file_id)
--     No client query filters or orders user_books by remote_provider or
--     remote_file_id; desktop SupabaseBookCatalogSync only SELECTs them as
--     output columns after filtering by (user_id, id), which the primary key serves.
--
-- Kept on purpose (also 0 scans, but clients filter `updated_at > since` and
-- order by updated_at on these tables, so the planner may need them as rows grow):
--   idx_bm_updated, idx_udw_updated.
--
-- Plain DROP INDEX (not CONCURRENTLY): migrations run inside a transaction and
-- both tables are tiny, so the lock is momentary. Idempotent via IF EXISTS.

drop index if exists public.idx_udw_norm;
drop index if exists public.idx_user_books_remote_reference;