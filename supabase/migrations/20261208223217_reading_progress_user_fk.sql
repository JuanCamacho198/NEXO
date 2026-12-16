-- Migration: add the missing FK from public.reading_progress.user_id to auth.users(id)
--
-- Gap closed:
--   public.reading_progress (create_reading_progress) declared
--   `user_id uuid not null` with NO foreign key, unlike every sibling table
--   (bookmarks, highlights, highlight_tags, user_books, user_dictionary_words,
--   reading_sessions), all of which declare `references auth.users(id) on delete
--   cascade`. The consequence was that deleting an auth user orphaned their
--   reading_progress rows.
--
-- Pre-existing rows: checked against production before applying -- 0 of 43
-- rows had a user_id missing from auth.users, so nothing was deleted. The
-- constraint is still added NOT VALID and validated as a separate, visible step
-- so a re-run on a database with orphans fails loudly instead of deleting data.
--
-- Note: NOT VALID only skips the check of EXISTING rows; the FK is enforced for
-- every INSERT and UPDATE immediately after the ALTER TABLE, even before VALIDATE.

alter table public.reading_progress
  drop constraint if exists reading_progress_user_id_fkey;

alter table public.reading_progress
  add constraint reading_progress_user_id_fkey
    foreign key (user_id) references auth.users(id) on delete cascade
    not valid;

alter table public.reading_progress
  validate constraint reading_progress_user_id_fkey;