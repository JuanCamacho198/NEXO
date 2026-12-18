import { getSessionClient } from '$lib/services/supabase';
import { logger } from '$lib/shared/logger/Logger';
import { passwordRecovery } from '$lib/shared/stores/PasswordRecoveryState.svelte';
import { adoptSession, closeCallbackServer, openCallbackServer } from './SupabaseAuthService';

export type EmailAuthErrorCode =
  | 'invalidCredentials'
  | 'emailNotConfirmed'
  | 'alreadyRegistered'
  | 'alreadyRegisteredOrPending'
  | 'weakPassword'
  | 'samePassword'
  | 'invalidEmail'
  | 'rateLimit'
  | 'network'
  | 'failed';

/** Carries only a code: the raw messages embed request URLs and are never shown. */
export class EmailAuthError extends Error {
  constructor(readonly code: EmailAuthErrorCode) {
    super(code);
    this.name = 'EmailAuthError';
  }
}

/** Same rule as Android's `AuthValidation.kt`, and the one `passwordHint` states. */
export const MIN_PASSWORD_LENGTH = 8;

export function isPasswordValid(password: string): boolean {
  return (
    password.length >= MIN_PASSWORD_LENGTH && /\p{L}/u.test(password) && /\p{Nd}/u.test(password)
  );
}

const CODES: Readonly<Record<string, EmailAuthErrorCode>> = {
  invalid_credentials: 'invalidCredentials',
  email_not_confirmed: 'emailNotConfirmed',
  user_already_exists: 'alreadyRegistered',
  email_exists: 'alreadyRegistered',
  weak_password: 'weakPassword',
  same_password: 'samePassword',
  email_address_invalid: 'invalidEmail',
  over_request_rate_limit: 'rateLimit',
  over_email_send_rate_limit: 'rateLimit',
};

type AuthFailure = { code?: string; name?: string; status?: number; message?: string };

function classify(error: unknown): EmailAuthErrorCode {
  const { code, name, status, message } = (error ?? {}) as AuthFailure;
  const known = code ? CODES[code] : undefined;
  if (known) return known;
  if (status === 429) return 'rateLimit';
  if (name === 'AuthRetryableFetchError' || error instanceof TypeError) return 'network';
  const text = message?.toLowerCase() ?? '';
  if (text.includes('invalid login credentials')) return 'invalidCredentials';
  if (text.includes('email not confirmed')) return 'emailNotConfirmed';
  if (text.includes('already registered')) return 'alreadyRegistered';
  if (text.includes('rate limit')) return 'rateLimit';
  return 'failed';
}

export function toEmailAuthError(error: unknown): EmailAuthError {
  return error instanceof EmailAuthError ? error : new EmailAuthError(classify(error));
}

async function guarded<T>(action: string, run: () => Promise<T>): Promise<T> {
  try {
    return await run();
  } catch (error) {
    const mapped = toEmailAuthError(error);
    logger.warn(`Email auth failed: ${action}`, { code: mapped.code }, 'app_shell');
    throw mapped;
  }
}

/**
 * supabase-js emits SIGNED_IN for this call, so `AppState` claims the local
 * library and starts sync exactly as it does after Google.
 *
 * @throws {EmailAuthError}
 */
export async function signInWithEmail(email: string, password: string): Promise<void> {
  await guarded('sign in', async () => {
    const { data, error } = await getSessionClient().auth.signInWithPassword({
      email: email.trim(),
      password,
    });
    if (error) throw error;
    await adoptSession(data.session);
  });
}

export type SignUpResult = 'signedIn' | 'confirmEmail';

/** @throws {EmailAuthError} */
export async function signUpWithEmail(input: {
  email: string;
  password: string;
  fullName: string;
}): Promise<SignUpResult> {
  return guarded('sign up', async () => {
    const { data, error } = await getSessionClient().auth.signUp({
      email: input.email.trim(),
      password: input.password,
      options: { data: { full_name: input.fullName.trim() } },
    });
    if (error) throw error;
    if (data.session) {
      await adoptSession(data.session);
      return 'signedIn';
    }
    // Supabase hides that an address is taken behind a user with no identities.
    if (data.user?.identities?.length === 0) {
      throw new EmailAuthError('alreadyRegisteredOrPending');
    }
    return 'confirmEmail';
  });
}

/**
 * Android sends the link to its own app scheme, which the desktop shell does
 * not handle. Here it returns through the loopback server Google sign-in uses,
 * so it works on this computer while NEXO stays open.
 *
 * @throws {EmailAuthError}
 */
export async function requestPasswordReset(email: string): Promise<void> {
  const address = email.trim();
  await guarded('password reset', async () => {
    const redirectTo = await openCallbackServer('passwordReset');
    try {
      const { error } = await getSessionClient().auth.resetPasswordForEmail(address, {
        redirectTo,
      });
      if (error) throw error;
    } catch (error) {
      await closeCallbackServer();
      throw error;
    }
    passwordRecovery.waitForLink(address);
  });
}

/**
 * The reset link leaves a recovery session that the app ignores. Signing in
 * with the new password is what starts the normal, fully wired session.
 *
 * @throws {EmailAuthError}
 */
export async function completePasswordReset(password: string): Promise<void> {
  const { email } = passwordRecovery;
  await guarded('save new password', async () => {
    const { error } = await getSessionClient().auth.updateUser({ password });
    if (error) throw error;
  });
  await signInWithEmail(email, password);
  passwordRecovery.clear();
}

/** Leaves no server listening and no recovery session behind. */
export async function abandonPasswordReset(): Promise<void> {
  const { stage } = passwordRecovery;
  passwordRecovery.clear();
  if (stage === 'waiting') await closeCallbackServer();
  if (stage === 'choosePassword') await getSessionClient().auth.signOut({ scope: 'local' });
}
