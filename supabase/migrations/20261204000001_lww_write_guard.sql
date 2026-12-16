-- Server-side last-write-wins guard.
--
-- Clients push rows with a blind upsert carrying their own `updated_at` clock.
-- Without a guard, a device that was offline flushes an old change later and
-- overwrites a newer row (phone at page 50 at 10:00, PC at page 120 at 11:00,
-- phone reconnects: the server goes back to page 50).
--
-- These BEFORE UPDATE triggers drop a stale row write by returning NULL. No
-- error is raised, so PostgREST answers success with zero rows and clients do
-- not retry forever. Equal timestamps pass. A write that does not send
-- `updated_at` keeps OLD.updated_at and passes.
--
-- Two variants:
--   * lww_skip_stale_update: `updated_at` only.
--   * lww_skip_stale_or_undelete: also tombstone-wins (mirrors the client
--     ConflictResolver): a deleted row is never brought back by a live write,
--     and when both are deleted the later `deleted_at` is kept.
--
-- Table coverage:
--   reading_progress, reading_sessions, user_preferences: `updated_at` only
--     (no `deleted_at` column).
--   bookmarks, highlights: `updated_at` + tombstone. Ids are random UUIDs per
--     add, so no legitimate write revives a deleted id. Android's
--     softDeleteBookmark/softDeleteHighlight set only `deleted_at`, so the
--     tombstone rule is what stops a stale live write from undoing them.
--   user_dictionary_words: `updated_at` only. Rows are keyed by
--     (user_id, normalized_word), so re-adding a deleted word is a legitimate
--     un-delete; both apps bump `updated_at` on soft delete, so a stale
--     revive is already rejected by the clock.
--   user_books: not guarded. Its winner is (catalog_version, updated_at, id)
--     (DriveCatalogContract.catalogRowWinner); a clock-only guard could drop a
--     higher catalog_version carrying an older `updated_at`.

create or replace function public.lww_skip_stale_update()
returns trigger
language plpgsql
security invoker
set search_path = ''
as $$
begin
  if new.updated_at < old.updated_at then
    return null;
  end if;
  return new;
end;
$$;

create or replace function public.lww_skip_stale_or_undelete()
returns trigger
language plpgsql
security invoker
set search_path = ''
as $$
begin
  if new.updated_at < old.updated_at then
    return null;
  end if;
  if old.deleted_at is not null then
    if new.deleted_at is null then
      return null;
    end if;
    new.deleted_at := greatest(old.deleted_at, new.deleted_at);
  end if;
  return new;
end;
$$;

revoke all on function public.lww_skip_stale_update() from public;
revoke all on function public.lww_skip_stale_or_undelete() from public;
revoke all on function public.lww_skip_stale_update() from anon, authenticated;
revoke all on function public.lww_skip_stale_or_undelete() from anon, authenticated;

drop trigger if exists lww_write_guard on public.reading_progress;
create trigger lww_write_guard
  before update on public.reading_progress
  for each row execute function public.lww_skip_stale_update();

drop trigger if exists lww_write_guard on public.reading_sessions;
create trigger lww_write_guard
  before update on public.reading_sessions
  for each row execute function public.lww_skip_stale_update();

drop trigger if exists lww_write_guard on public.user_preferences;
create trigger lww_write_guard
  before update on public.user_preferences
  for each row execute function public.lww_skip_stale_update();

drop trigger if exists lww_write_guard on public.user_dictionary_words;
create trigger lww_write_guard
  before update on public.user_dictionary_words
  for each row execute function public.lww_skip_stale_update();

drop trigger if exists lww_write_guard on public.bookmarks;
create trigger lww_write_guard
  before update on public.bookmarks
  for each row execute function public.lww_skip_stale_or_undelete();

drop trigger if exists lww_write_guard on public.highlights;
create trigger lww_write_guard
  before update on public.highlights
  for each row execute function public.lww_skip_stale_or_undelete();
