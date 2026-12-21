-- 20261221000002_dictionary_images.sql
-- Dictionary entry image fields on public.user_dictionary_words.
-- Adds two nullable columns:
--   * image_url: optional URL for a dictionary entry illustration/photo.
--   * image_attribution: optional attribution/credit text for the image.
--
-- Additive and nullable only: no default, no backfill, no index, and no change
-- to RLS, grants, the realtime publication (table-level with replica identity
-- full), or the LWW trigger (lww_skip_stale_update passes the full NEW row).

alter table public.user_dictionary_words add column if not exists image_url text;
alter table public.user_dictionary_words add column if not exists image_attribution text;
