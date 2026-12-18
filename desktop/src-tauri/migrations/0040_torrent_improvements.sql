-- 0040_torrent_improvements: peer counts, seeding start timestamp for seed-time limits,
-- and human-readable error message for async metadata resolution / transfer failures.
ALTER TABLE torrent_transfers ADD COLUMN peers_connected INTEGER;
ALTER TABLE torrent_transfers ADD COLUMN peers_seen INTEGER;
ALTER TABLE torrent_transfers ADD COLUMN seeding_started_at INTEGER;
ALTER TABLE torrent_transfers ADD COLUMN error_message TEXT;
