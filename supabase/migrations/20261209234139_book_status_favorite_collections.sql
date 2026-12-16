alter table public.user_books
  add column reading_status text null check (reading_status in ('to_read','reading','completed')),
  add column reading_status_updated_at timestamptz null,
  add column is_favorite boolean not null default false,
  add column favorite_updated_at timestamptz null;

create table public.collections (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references auth.users(id) on delete cascade,
  name text not null check (length(trim(name)) between 1 and 80),
  color text null,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  deleted_at timestamptz null
);

create table public.collection_books (
  collection_id uuid not null references public.collections(id) on delete cascade,
  user_book_id text not null,
  user_id uuid not null,
  added_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  deleted_at timestamptz null,
  primary key (collection_id, user_book_id),
  foreign key (user_id, user_book_id) references public.user_books(user_id, id) on delete cascade
);

create index collections_user_id_idx on public.collections (user_id);
create index collection_books_user_id_idx on public.collection_books (user_id);
create index collection_books_user_book_idx on public.collection_books (user_id, user_book_id);

alter table public.collections enable row level security;
alter table public.collection_books enable row level security;

revoke all on public.collections, public.collection_books from anon, public;
revoke all on public.collections, public.collection_books from authenticated;
grant select, insert, update, delete on public.collections, public.collection_books to authenticated;
grant all on public.collections, public.collection_books to service_role;

create policy collections_select_own on public.collections for select to authenticated
  using ((select auth.uid()) = user_id);
create policy collections_insert_own on public.collections for insert to authenticated
  with check ((select auth.uid()) = user_id);
create policy collections_update_own on public.collections for update to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);
create policy collections_delete_own on public.collections for delete to authenticated
  using ((select auth.uid()) = user_id);

create policy collection_books_select_own on public.collection_books for select to authenticated
  using ((select auth.uid()) = user_id);
create policy collection_books_insert_own on public.collection_books for insert to authenticated
  with check ((select auth.uid()) = user_id);
create policy collection_books_update_own on public.collection_books for update to authenticated
  using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);
create policy collection_books_delete_own on public.collection_books for delete to authenticated
  using ((select auth.uid()) = user_id);

create or replace function public.prune_soft_deleted(p_older_than interval default '30 days'::interval)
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

  return v_removed;
end;
$function$;
