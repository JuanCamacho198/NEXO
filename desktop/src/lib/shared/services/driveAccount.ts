import { getLiveSession } from '$lib/services/supabase';

/**
 * Whether the signed-in account may connect Google Drive.
 *
 * Connecting Drive is a full Google sign-in on the app's own session
 * (`DriveConnectService.exchangeCodeForGrant`). On an account without a Google
 * identity, picking a Google address other than the account's would leave the
 * user signed in to a different account, so Drive is not offered there. Same
 * outcome as Android's `DriveConnectPromptGate`.
 */
export function canConnectDrive(): boolean {
  const user = getLiveSession()?.user;
  if (!user || user.is_anonymous) return true;
  const { provider, providers } = user.app_metadata;
  return provider === 'google' || (providers?.includes('google') ?? false);
}
