-- Synced audiobook chapter transcripts (WebVTT) shared by Desktop and Android.
--
-- One row per (user, book, chapter track). `updated_at` is the client LWW
-- stamp; the transcript payload is stored verbatim as WebVTT text plus the
-- engine/model that produced it. RLS uses the hardened InitPlan predicate
-- `(select auth.uid()) = user_id` for every command.

create table public.audiobook_transcripts (
  user_id     uuid not null references auth.users(id) on delete cascade,
  book_id     text not null,
  track_index int not null check (track_index >= 0),
  vtt_content text not null,
  engine      text not null,
  model_id    text not null,
  language    text,
  updated_at  timestamptz not null default now(),
  primary key (user_id, book_id, track_index)
);

create index if not exists idx_audiobook_transcripts_user_updated
  on public.audiobook_transcripts(user_id, updated_at desc);

alter table public.audiobook_transcripts enable row level security;

revoke all on public.audiobook_transcripts from anon, public;
revoke all on public.audiobook_transcripts from authenticated;
grant select, insert, update, delete on public.audiobook_transcripts to authenticated;
grant all on public.audiobook_transcripts to service_role;

create policy audiobook_transcripts_select_own on public.audiobook_transcripts
  for select to authenticated
  using ((select auth.uid()) = user_id);

create policy audiobook_transcripts_insert_own on public.audiobook_transcripts
  for insert to authenticated
  with check ((select auth.uid()) = user_id);

create policy audiobook_transcripts_update_own on public.audiobook_transcripts
  for update to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

create policy audiobook_transcripts_delete_own on public.audiobook_transcripts
  for delete to authenticated
  using ((select auth.uid()) = user_id);
