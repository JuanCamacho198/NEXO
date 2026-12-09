-- Migration: evaluate auth.uid() once per statement in the remaining owner policies.
--
-- A bare `auth.uid()` in a policy is re-evaluated for every candidate row; wrapped
-- as `(select auth.uid())` the planner hoists it into an InitPlan and runs it once.
-- Same predicate, same roles, same commands: only the evaluation strategy changes.
-- Siblings created later (user_books, reading_sessions, user_dictionary_words,
-- user_preferences) already use the wrapped form; harden_rls_policies covered
-- devices_update_own, "Users own highlight_tags" and the reading_progress update
-- policy. ALTER POLICY is idempotent and keeps each policy in place.

alter policy "Users own bookmarks" on public.bookmarks
  to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

alter policy devices_select_own on public.devices
  to authenticated
  using ((select auth.uid()) = user_id);

alter policy devices_insert_own on public.devices
  to authenticated
  with check ((select auth.uid()) = user_id);

alter policy devices_delete_own on public.devices
  to authenticated
  using ((select auth.uid()) = user_id);

alter policy "Users own highlights" on public.highlights
  to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

alter policy "Users can view own reading progress" on public.reading_progress
  to authenticated
  using ((select auth.uid()) = user_id);

alter policy "Users can insert own reading progress" on public.reading_progress
  to authenticated
  with check ((select auth.uid()) = user_id);

alter policy "Users own tags" on public.tags
  to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);