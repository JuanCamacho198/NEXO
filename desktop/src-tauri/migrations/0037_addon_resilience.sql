-- 0037_addon_resilience: local-only manifest refresh metadata and health on
-- installed_addons. None of these columns are part of the synced addon row
-- (user_addons) or the ADDON outbox payload; they are device-local state.
--
-- manifest_checked_at / last_ok_at / last_error_at are epoch milliseconds;
-- 0 means "never". Health is derived from the two timestamps:
-- last_error_at >= last_ok_at (with at least one > 0) => error, else ok.
ALTER TABLE installed_addons ADD COLUMN manifest_etag TEXT;
ALTER TABLE installed_addons ADD COLUMN manifest_checked_at INTEGER NOT NULL DEFAULT 0;
ALTER TABLE installed_addons ADD COLUMN last_error_code TEXT;
ALTER TABLE installed_addons ADD COLUMN last_error_at INTEGER NOT NULL DEFAULT 0;
ALTER TABLE installed_addons ADD COLUMN last_ok_at INTEGER NOT NULL DEFAULT 0;
