-- Migration: Harden RLS policies -- explicit WITH CHECK on owner policies.
--
-- Adapted for production. The original repo draft targeted a devices schema
-- (`supabase_user_id` column, `users_*_own_devices` policies with a
-- `supabase_user_id is null` bypass) that never existed in production. The live
-- devices table keys ownership on `user_id uuid not null references auth.users`
-- and its policies (`devices_*_own`) have no null-owner bypass, so hole 1 is
-- already closed there. Both apps register/read devices by `user_id`
-- (android SupabaseDeviceDataSource, desktop services/devices.ts).
--
-- What this migration does (no behaviour change for legitimate clients):
--   * devices_update_own, "Users own highlight_tags" and
--     "Users can update own reading progress" get an explicit WITH CHECK, so the
--     new-row ownership rule is declared rather than implied by USING.
--   * auth.uid() is wrapped in a scalar subquery so it is evaluated once per
--     statement instead of once per row.
-- ALTER POLICY keeps each policy in place (no drop/create window) and is
-- idempotent.

alter policy devices_update_own on public.devices
  to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

alter policy "Users own highlight_tags" on public.highlight_tags
  to authenticated
  using (
    exists (
      select 1 from public.highlights h
      where h.id = highlight_id and h.user_id = (select auth.uid())
    )
  )
  with check (
    exists (
      select 1 from public.highlights h
      where h.id = highlight_id and h.user_id = (select auth.uid())
    )
  );

alter policy "Users can update own reading progress" on public.reading_progress
  to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);