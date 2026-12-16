-- Per-account addon registry sync (Desktop <-> Android).
--
-- One row per installed addon, keyed by (user_id, addon_id) where addon_id is
-- the client-shared registry id (sha256(url) first 16 hex chars). `updated_at`
-- is the client LWW stamp; `deleted_at` is the uninstall tombstone; `synced_at`
-- is the server-assigned pull cursor (set_synced_at trigger), same convention as
-- collections / user_books / reading data.
--
-- Device-local security state (addons.allowLocalNetwork, credentials, caches,
-- health, downloaded files) is deliberately NOT stored here.

create table public.user_addons (
  user_id uuid not null references auth.users(id) on delete cascade,
  addon_id text not null check (length(addon_id) between 1 and 64),
  url text not null check (length(url) between 1 and 2048),
  manifest_json jsonb not null,
  enabled boolean not null default true,
  position integer not null default 0,
  stream_consent boolean not null default false,
  library_meta_consent boolean not null default false,
  updated_at timestamptz not null default now(),
  deleted_at timestamptz null,
  synced_at timestamptz not null default now(),
  primary key (user_id, addon_id)
);

create index if not exists user_addons_user_synced_idx
  on public.user_addons (user_id, synced_at);

alter table public.user_addons enable row level security;

revoke all on public.user_addons from anon, public;
revoke all on public.user_addons from authenticated;
grant select, insert, update, delete on public.user_addons to authenticated;
grant all on public.user_addons to service_role;

create policy user_addons_select_own on public.user_addons for select to authenticated
  using ((select auth.uid()) = user_id);
create policy user_addons_insert_own on public.user_addons for insert to authenticated
  with check ((select auth.uid()) = user_id);
create policy user_addons_update_own on public.user_addons for update to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);
create policy user_addons_delete_own on public.user_addons for delete to authenticated
  using ((select auth.uid()) = user_id);

create trigger user_addons_set_synced_at before insert or update on public.user_addons
  for each row execute function public.set_synced_at();

drop trigger if exists lww_write_guard on public.user_addons;
create trigger lww_write_guard
  before update on public.user_addons
  for each row execute function public.lww_skip_stale_or_undelete();

-- Retention: soft-deleted addon tombstones are pruned with the rest of the
-- account data (same 30-day body plus the new table).
create or replace function public.prune_soft_deleted(
  p_older_than interval default interval '30 days'
)
returns integer
language plpgsql
security definer
set search_path to 'public', 'pg_temp'
as $function$
declare
  v_cutoff  timestamptz := now() - p_older_than;
  v_removed integer := 0;
  v_count   integer;
begin
  delete from public.bookmarks
   where deleted_at is not null and deleted_at < v_cutoff;
  get diagnostics v_count = row_count;
  v_removed := v_removed + v_count;

  delete from public.highlights
   where deleted_at is not null and deleted_at < v_cutoff;
  get diagnostics v_count = row_count;
  v_removed := v_removed + v_count;

  delete from public.user_books
   where deleted_at is not null and deleted_at < v_cutoff;
  get diagnostics v_count = row_count;
  v_removed := v_removed + v_count;

  delete from public.user_dictionary_words
   where deleted_at is not null and deleted_at < v_cutoff;
  get diagnostics v_count = row_count;
  v_removed := v_removed + v_count;

  delete from public.collection_books
   where deleted_at is not null and deleted_at < v_cutoff;
  get diagnostics v_count = row_count;
  v_removed := v_removed + v_count;

  delete from public.collections
   where deleted_at is not null and deleted_at < v_cutoff;
  get diagnostics v_count = row_count;
  v_removed := v_removed + v_count;

  delete from public.user_addons
   where deleted_at is not null and deleted_at < v_cutoff;
  get diagnostics v_count = row_count;
  v_removed := v_removed + v_count;

  return v_removed;
end;
$function$;

revoke all on function public.prune_soft_deleted(interval) from public;
revoke all on function public.prune_soft_deleted(interval) from anon, authenticated;
grant all on function public.prune_soft_deleted(interval) to service_role;
