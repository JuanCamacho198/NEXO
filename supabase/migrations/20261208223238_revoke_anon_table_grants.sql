-- Migration: remove every table privilege from the `anon` role in schema public.
--
-- Why: Supabase's default ACL gave `anon` the full set (SELECT, INSERT, UPDATE,
-- DELETE, TRUNCATE, REFERENCES, TRIGGER) on every public table. RLS already
-- denied anon every row (all policies are `to authenticated`), but TRUNCATE is
-- not subject to RLS, so the publishable key alone could empty a table.
--
-- Who is affected: nobody legitimate. Both apps only touch these tables with a
-- session; the "local"/anonymous mode uses supabase.auth.signInAnonymously(),
-- whose JWT carries role `authenticated` (is_anonymous = true), not `anon`.
-- A request with no session now gets "permission denied" instead of an empty
-- result.
--
-- The default-privilege change keeps tables created later by `postgres` (every
-- migration applied through the Supabase MCP) from re-granting anon. Grants
-- issued by supabase_admin's own default ACL are outside this project's control.
-- Idempotent: REVOKE of an absent privilege is a no-op.

revoke all on all tables in schema public from anon;

alter default privileges for role postgres in schema public
  revoke all on tables from anon;