-- 20261221000001_dictionary_srs_and_translation.sql
-- Dictionary SRS scheduling & translation fields on public.user_dictionary_words.
-- Adds three nullable columns:
--   * translation: user-authored or looked-up translation text (unconstrained text,
--     matching `definition` and sibling rich-entry columns from 20260919000001).
--   * next_review_at: next scheduled SRS review timestamp (UTC).
--   * last_reviewed_at: timestamp of the most recent SRS review (UTC).
--
-- Additive and nullable only: no default, no backfill, and no change to RLS,
-- grants, the realtime publication (table-level with replica identity full), or
-- the LWW trigger (lww_skip_stale_update passes the full NEW row).

alter table public.user_dictionary_words add column if not exists translation text;
alter table public.user_dictionary_words add column if not exists next_review_at timestamptz;
alter table public.user_dictionary_words add column if not exists last_reviewed_at timestamptz;

create index if not exists idx_udw_user_next_review
  on public.user_dictionary_words (user_id, next_review_at)
  where deleted_at is null;
