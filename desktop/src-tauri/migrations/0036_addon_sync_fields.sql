-- 0036_addon_sync_fields: per-account addon sync fields on installed_addons.
--
-- `position` is the user-priority order (lower = higher priority, ties broken by
-- id) replacing install-time-only ordering. `updated_at` is the client LWW stamp
-- in epoch milliseconds carried by the `user_addons` table. Existing rows are
-- backfilled deterministically: stamp = added_at, priority = install order.
ALTER TABLE installed_addons ADD COLUMN position INTEGER NOT NULL DEFAULT 0;
ALTER TABLE installed_addons ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0;

UPDATE installed_addons SET updated_at = added_at;

UPDATE installed_addons
SET position = (
  SELECT COUNT(*)
  FROM installed_addons AS earlier
  WHERE earlier.added_at < installed_addons.added_at
     OR (earlier.added_at = installed_addons.added_at AND earlier.id < installed_addons.id)
);

CREATE INDEX IF NOT EXISTS idx_installed_addons_priority
  ON installed_addons (position ASC, id ASC);
