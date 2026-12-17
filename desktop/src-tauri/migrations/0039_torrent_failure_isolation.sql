-- 0039_torrent_failure_isolation: stall tracking on transfer rows and
-- per-addon health derived from torrent failures.
--
-- `last_progress_at` is the epoch second of the last observed progress change
-- while a transfer was downloading; `stalled` is derived when no change is
-- seen for the bounded stall window. Stalled rows stay in the registry and
-- recover automatically when progress resumes.
ALTER TABLE torrent_transfers ADD COLUMN last_progress_at INTEGER;
ALTER TABLE torrent_transfers ADD COLUMN stalled INTEGER NOT NULL DEFAULT 0;

-- One current health state per addon. A healthy addon has no row; a failing
-- addon has a single degraded row whose `reason_code` is the latest stable
-- torrent error code. Identical repeated codes refresh the timestamps and
-- expiry without inflating `failure_count`; different codes increment it.
CREATE TABLE IF NOT EXISTS addon_health (
    addon_id TEXT PRIMARY KEY,
    status TEXT NOT NULL,
    reason_code TEXT NOT NULL,
    failure_count INTEGER NOT NULL DEFAULT 1,
    first_failed_at INTEGER NOT NULL,
    last_failed_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_addon_health_expires_at ON addon_health(expires_at);
