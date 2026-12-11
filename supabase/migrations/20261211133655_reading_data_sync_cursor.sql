-- Same server pull cursor as 20261210222945_server_sync_cursor.sql, for reading data.
-- `updated_at` stays the client LWW stamp (lww_write_guard); `synced_at` is the pull cursor.

alter table public.reading_progress add column if not exists synced_at timestamptz not null default now();
alter table public.highlights add column if not exists synced_at timestamptz not null default now();
alter table public.bookmarks add column if not exists synced_at timestamptz not null default now();
alter table public.reading_sessions add column if not exists synced_at timestamptz not null default now();

create trigger reading_progress_set_synced_at before insert or update on public.reading_progress
  for each row execute function public.set_synced_at();
create trigger highlights_set_synced_at before insert or update on public.highlights
  for each row execute function public.set_synced_at();
create trigger bookmarks_set_synced_at before insert or update on public.bookmarks
  for each row execute function public.set_synced_at();
create trigger reading_sessions_set_synced_at before insert or update on public.reading_sessions
  for each row execute function public.set_synced_at();

create index if not exists reading_progress_user_synced_idx on public.reading_progress (user_id, synced_at);
create index if not exists highlights_user_synced_idx on public.highlights (user_id, synced_at);
create index if not exists bookmarks_user_synced_idx on public.bookmarks (user_id, synced_at);
create index if not exists reading_sessions_user_synced_idx on public.reading_sessions (user_id, synced_at);
