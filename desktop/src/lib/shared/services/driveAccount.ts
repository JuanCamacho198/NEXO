import { getLiveSession } from '$lib/services/supabase';

type SessionUserLike = {
  is_anonymous?: boolean;
  app_metadata?: { provider?: string; providers?: string[] };
  identities?: Array<{ provider?: string }>;
};

/**
 * Whether the signed-in account already has a Google identity linked.
 *
 * Accounts with a Google identity authorize Drive via `signInWithOAuth`;
 * email-only accounts link any Google account to their existing NEXO user via
 * `linkIdentity` so they stay on the same NEXO account.
 */
export function hasGoogleIdentity(): boolean {
  const user = getLiveSession()?.user as SessionUserLike | undefined;
  if (!user) return false;
  const provider = user.app_metadata?.provider;
  const providers = user.app_metadata?.providers;
  if (provider === 'google' || (providers?.includes('google') ?? false)) return true;
  return user.identities?.some((identity) => identity.provider === 'google') ?? false;
}

/**
 * Whether the signed-in account may connect Google Drive.
 *
 * Both Google and email accounts can connect Drive: email accounts link a
 * Google identity via Supabase manual linking while keeping their NEXO user.
 */
export function canConnectDrive(): boolean {
  const user = getLiveSession()?.user as SessionUserLike | undefined;
  if (!user || user.is_anonymous) return true;
  return true;
}
