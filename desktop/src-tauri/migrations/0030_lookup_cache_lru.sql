-- 0030_lookup_cache_lru: both lookup caches become bounded LRU stores.
--
-- They are what makes "Definir" and "Traducir" work offline for anything the
-- reader already looked up, so the row a reader keeps coming back to must be
-- the one that survives: eviction follows the last READ, not the first write.
-- `last_used_at` is touched on every hit and on every write; each write sweeps
-- the account back to its cap (5,000 rows per account per table, see
-- `repository/definition.rs` and `repository/translation.rs`).
--
-- Existing rows start with `last_used_at = created_at`, so the first sweep
-- evicts in the order the previous version would have.

ALTER TABLE definition_cache ADD COLUMN last_used_at TEXT NOT NULL DEFAULT '';
UPDATE definition_cache SET last_used_at = created_at;
CREATE INDEX IF NOT EXISTS idx_definition_cache_user_used
  ON definition_cache(user_id, last_used_at DESC, created_at DESC, cache_key DESC);

ALTER TABLE translation_cache ADD COLUMN last_used_at TEXT NOT NULL DEFAULT '';
UPDATE translation_cache SET last_used_at = created_at;
CREATE INDEX IF NOT EXISTS idx_translation_cache_user_used
  ON translation_cache(user_id, last_used_at DESC, created_at DESC, cache_key DESC);
