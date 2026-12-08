-- 20261208000001_user_preferences_completed_tours.sql
-- First-run guided tours (docs/guided-tours.md). "Already seen" is per ACCOUNT,
-- not per device: a user who finished the library tour on the phone must not
-- see it again on the desktop. It lives on the existing one-row-per-account
-- `user_preferences` table as a set of tour ids (`library_v1`, `reader_v1`, ...).
--
-- Why a column + RPCs instead of a client upsert:
--   - `user_preferences` is guarded by `lww_write_guard`
--     (20261204000001_lww_write_guard.sql): a whole-row last-write-wins on
--     `updated_at`. A blind client upsert of the full array would let device A
--     (completed `library_v1`) and device B (completed `reader_v1`) overwrite
--     each other, or be dropped silently as stale. Completed tours are a
--     grow-only set, so the merge is a set union done server-side under the
--     row lock of INSERT ... ON CONFLICT DO UPDATE; order of arrival does not
--     matter.
--   - Clients therefore NEVER write `completed_tours` through the table; they
--     call `mark_tour_completed` / `reset_completed_tours` and only read the
--     column with a plain select.
--
-- LWW guard interaction: the trigger drops an UPDATE whose NEW.updated_at is
-- older than OLD.updated_at. Clients stamp `updated_at` with their own clock,
-- so the stored value can be ahead of the server's now(). Both RPCs set
-- `updated_at = greatest(updated_at, now())`, which never goes backwards, so
-- the guard can never silently drop a tour write. Side effect (accepted): the
-- bump makes the row newer, so an offline `daily_goal_minutes` change stamped
-- before the bump and flushed after it loses, exactly as it would against any
-- other newer write to the row.
--
-- Security: both functions are SECURITY INVOKER, so the four
-- `auth.uid() = user_id` RLS policies and the trigger still apply. They act
-- only on the caller's own row and refuse an unauthenticated call. EXECUTE is
-- granted to `authenticated` only; the anonymous/local session keeps its tour
-- state on-device and never reaches this table (decision D5).

alter table public.user_preferences
  add column if not exists completed_tours text[] not null default '{}';

create or replace function public.mark_tour_completed(p_tour_id text)
returns text[]
language plpgsql
security invoker
set search_path = ''
as $$
declare
  v_user_id uuid := auth.uid();
  v_tours   text[];
begin
  if v_user_id is null then
    raise exception 'mark_tour_completed requires an authenticated session'
      using errcode = '42501';
  end if;
  -- Ids are short snake_case slugs with a version suffix (`reader_v1`); the
  -- check keeps free text and unbounded payloads out of the array.
  if p_tour_id is null or p_tour_id !~ '^[a-z0-9_]{1,64}$' then
    raise exception 'invalid tour id: %', p_tour_id
      using errcode = '22023';
  end if;

  insert into public.user_preferences as up (user_id, completed_tours, updated_at)
  values (v_user_id, array[p_tour_id], now())
  on conflict (user_id) do update
    set completed_tours = case
          when p_tour_id = any (up.completed_tours) then up.completed_tours
          else array_append(up.completed_tours, p_tour_id)
        end,
        updated_at = greatest(up.updated_at, now())
  returning up.completed_tours into v_tours;

  return coalesce(v_tours, '{}');
end;
$$;

comment on function public.mark_tour_completed(text) is
  'Guided tours: adds p_tour_id to the caller''s user_preferences.completed_tours (set union, idempotent, creates the row if missing). Returns the merged list. Clients must not write completed_tours through the table.';

create or replace function public.reset_completed_tours()
returns void
language plpgsql
security invoker
set search_path = ''
as $$
declare
  v_user_id uuid := auth.uid();
begin
  if v_user_id is null then
    raise exception 'reset_completed_tours requires an authenticated session'
      using errcode = '42501';
  end if;

  -- No row means no completed tours: nothing to reset, nothing to create.
  update public.user_preferences
     set completed_tours = '{}',
         updated_at = greatest(updated_at, now())
   where user_id = v_user_id;
end;
$$;

comment on function public.reset_completed_tours() is
  'Guided tours: empties the caller''s completed_tours (Settings > "Ver recorridos de nuevo"). Bumps updated_at monotonically so the LWW guard never drops it.';

revoke all on function public.mark_tour_completed(text) from public;
revoke all on function public.mark_tour_completed(text) from anon;
grant execute on function public.mark_tour_completed(text) to authenticated;

revoke all on function public.reset_completed_tours() from public;
revoke all on function public.reset_completed_tours() from anon;
grant execute on function public.reset_completed_tours() to authenticated;

-- Verify (run separately):
--   select column_name, data_type, is_nullable, column_default
--   from information_schema.columns
--   where table_schema = 'public' and table_name = 'user_preferences'
--     and column_name = 'completed_tours';
-- Expect: 1 row, ARRAY, NO, '{}'::text[].
--
--   select p.proname, p.prosecdef, has_function_privilege('anon', p.oid, 'execute') as anon_exec,
--          has_function_privilege('authenticated', p.oid, 'execute') as auth_exec
--   from pg_proc p join pg_namespace n on n.oid = p.pronamespace
--   where n.nspname = 'public' and p.proname in ('mark_tour_completed', 'reset_completed_tours');
-- Expect: 2 rows, prosecdef = false, anon_exec = false, auth_exec = true.
