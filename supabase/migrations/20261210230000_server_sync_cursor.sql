-- PROPOSED, NOT APPLIED. `updated_at` is written by each client and also drives last-write-wins,
-- so it cannot be a pull cursor: a device with a slow clock (or a delayed push) writes rows below
-- every other device's pull marker. `synced_at` is assigned by the server on every write.
-- Clients keep `updated_at` for LWW and switch their pull cursor to `synced_at` afterwards.

alter table public.collections add column if not exists synced_at timestamptz not null default now();
alter table public.collection_books add column if not exists synced_at timestamptz not null default now();
alter table public.user_books add column if not exists synced_at timestamptz not null default now();

create or replace function public.set_synced_at() returns trigger
language plpgsql as $$
begin
  new.synced_at := clock_timestamp();
  return new;
end;
$$;

create trigger collections_set_synced_at before insert or update on public.collections
  for each row execute function public.set_synced_at();
create trigger collection_books_set_synced_at before insert or update on public.collection_books
  for each row execute function public.set_synced_at();
create trigger user_books_set_synced_at before insert or update on public.user_books
  for each row execute function public.set_synced_at();

create index if not exists collections_user_synced_idx on public.collections (user_id, synced_at);
create index if not exists collection_books_user_synced_idx on public.collection_books (user_id, synced_at);
create index if not exists user_books_user_synced_idx on public.user_books (user_id, synced_at);
