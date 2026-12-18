import { get } from 'svelte/store';
import type { SupabaseClient } from '@supabase/supabase-js';
import { createRecoveryClient, getSessionClient } from '$lib/services/supabase';
import { i18n } from '$lib/shared/i18n';
import { logger } from '$lib/shared/logger/Logger';
import { adoptSession } from './SupabaseAuthService';

export type EmailAuthErrorCode =
  | 'invalidCredentials'
  | 'emailNotConfirmed'
  | 'alreadyRegistered'
  | 'alreadyRegisteredOrPending'
  | 'weakPassword'
  | 'samePassword'
  | 'invalidEmail'
  | 'wrongCode'
  | 'emailNotSent'
  | 'rateLimit'
  | 'network'
  | 'failed';

/** Carries only a code: the raw messages embed request URLs and are never shown. */
export class EmailAuthError extends Error {
  constructor(
    readonly code: EmailAuthErrorCode,
    /** Seconds until this address may get another email; set only when one was just sent. */
    readonly retryAfter: number | null = null,
  ) {
    super(code);
    this.name = 'EmailAuthError';
  }
}

/** Must match "Email OTP length" in the Supabase project. */
export const CODE_LENGTH = 6;
/** The server sends one email per address and minute. */
export const RESEND_SECONDS = 60;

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
  otp_expired: 'wrongCode',
  email_address_not_authorized: 'emailNotSent',
  over_email_send_rate_limit: 'emailNotSent',
  over_request_rate_limit: 'rateLimit',
};

type AuthFailure = { code?: string; name?: string; status?: number; message?: string };

/** "For security purposes, you can only request this after 42 seconds." */
function retryAfterSeconds(message: string | undefined): number | null {
  const seconds = message?.match(/only request this after (\d+) second/i)?.[1];
  return seconds ? Number(seconds) : null;
}

function classify(error: unknown): EmailAuthErrorCode {
  const { code, name, status, message } = (error ?? {}) as AuthFailure;
  if (retryAfterSeconds(message) !== null) return 'rateLimit';
  const known = code ? CODES[code] : undefined;
  if (known) return known;
  if (status === 429) return 'rateLimit';
  if (name === 'AuthRetryableFetchError' || error instanceof TypeError) return 'network';
  const text = message?.toLowerCase() ?? '';
  if (text.includes('invalid login credentials')) return 'invalidCredentials';
  if (text.includes('email not confirmed')) return 'emailNotConfirmed';
  if (text.includes('already registered')) return 'alreadyRegistered';
  if (text.includes('token has expired or is invalid')) return 'wrongCode';
  if (text.startsWith('error sending')) return 'emailNotSent';
  if (text.includes('rate limit')) return 'rateLimit';
  return 'failed';
}

export function toEmailAuthError(error: unknown): EmailAuthError {
  if (error instanceof EmailAuthError) return error;
  return new EmailAuthError(classify(error), retryAfterSeconds((error as AuthFailure)?.message));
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

export type CodePurpose = 'signUp' | 'recovery';

export type CodeSent = {
  /** Seconds until another code can be asked for. */
  resendIn: number;
  /** No new email went out: the code sent less than a minute ago still works. */
  alreadySent: boolean;
};

/** The password typed at sign-up, until its code is confirmed. See `verifyCode`. */
let pendingSignUp: { email: string; password: string } | null = null;

let recovery: { client: SupabaseClient; savedPassword: string | null } | null = null;

async function sending(request: () => Promise<{ error: unknown }>): Promise<CodeSent> {
  try {
    const { error } = await request();
    if (error) throw error;
    return { resendIn: RESEND_SECONDS, alreadySent: false };
  } catch (error) {
    const { retryAfter } = toEmailAuthError(error);
    if (retryAfter === null) throw error;
    return { resendIn: retryAfter, alreadySent: true };
  }
}

/**
 * Emails a new code. For `recovery` the server answers the same whether or not
 * the address has an account.
 *
 * @throws {EmailAuthError}
 */
export async function sendCode(purpose: CodePurpose, email: string): Promise<CodeSent> {
  const address = email.trim();
  return guarded(`send ${purpose} code`, () =>
    sending(() => {
      if (purpose === 'signUp') {
        return getSessionClient().auth.resend({ type: 'signup', email: address });
      }
      recovery ??= { client: createRecoveryClient(), savedPassword: null };
      return recovery.client.auth.resetPasswordForEmail(address);
    }),
  );
}

/** supabase-js emits SIGNED_IN, so `AppState` claims the local library and starts sync as after Google. */
async function passwordSignIn(email: string, password: string): Promise<void> {
  const { data, error } = await getSessionClient().auth.signInWithPassword({ email, password });
  if (error) throw error;
  await adoptSession(data.session);
}

/**
 * Null once signed in. An address that was never confirmed gets a new code
 * instead; the server only says so after checking the password.
 *
 * @throws {EmailAuthError}
 */
export async function signInWithEmail(email: string, password: string): Promise<CodeSent | null> {
  const address = email.trim();
  try {
    await guarded('sign in', () => passwordSignIn(address, password));
    return null;
  } catch (error) {
    if (toEmailAuthError(error).code !== 'emailNotConfirmed') throw error;
    return sendCode('signUp', address);
  }
}

/**
 * Null when the project signs in without asking for a code.
 *
 * @throws {EmailAuthError}
 */
export async function signUpWithEmail(input: {
  email: string;
  password: string;
  fullName: string;
}): Promise<CodeSent | null> {
  const email = input.email.trim();
  const { password } = input;
  return guarded('sign up', async () => {
    let signedIn = false;
    const sent = await sending(async () => {
      const { data, error } = await getSessionClient().auth.signUp({
        email,
        password,
        // The email templates pick their language from `locale`.
        options: { data: { full_name: input.fullName.trim(), locale: get(i18n.locale) } },
      });
      if (error) return { error };
      if (data.session) {
        await adoptSession(data.session);
        signedIn = true;
      } else if (data.user?.identities?.length === 0) {
        // Supabase hides that an address is taken behind a user with no identities.
        throw new EmailAuthError('alreadyRegisteredOrPending');
      }
      return { error: null };
    });
    if (signedIn) return null;
    pendingSignUp = { email, password };
    return sent;
  });
}

/**
 * For `signUp` this signs in, exactly like a password does. For `recovery` it
 * only opens the way to `completePasswordReset`.
 *
 * @throws {EmailAuthError}
 */
export async function verifyCode(
  purpose: CodePurpose,
  email: string,
  token: string,
): Promise<void> {
  const address = email.trim();
  await guarded(`verify ${purpose} code`, () =>
    purpose === 'signUp' ? verifySignUp(address, token) : verifyRecovery(address, token),
  );
}

async function verifySignUp(email: string, token: string): Promise<void> {
  // Signing in closes the welcome screen, which clears the pending sign-up.
  const password = pendingSignUp?.email === email ? pendingSignUp.password : null;
  const { auth } = getSessionClient();
  const { data, error } = await auth.verifyOtp({ email, token, type: 'email' });
  if (error) throw error;
  if (!data.session) throw new EmailAuthError('failed');
  await adoptSession(data.session);
  pendingSignUp = null;
  if (password === null) return;
  // Signing up again with an unconfirmed address keeps its first password on the
  // server. The one just typed is the one the owner expects to work.
  const saved = await auth
    .updateUser({ password })
    .catch((failure: unknown) => ({ error: failure }));
  if (saved.error && toEmailAuthError(saved.error).code !== 'samePassword') {
    logger.warn('Email auth failed: keep sign-up password', undefined, 'app_shell');
  }
}

async function verifyRecovery(email: string, token: string): Promise<void> {
  const attempt = (recovery ??= { client: createRecoveryClient(), savedPassword: null });
  const { data, error } = await attempt.client.auth.verifyOtp({ email, token, type: 'recovery' });
  if (error) throw error;
  if (!data.session) throw new EmailAuthError('failed');
  if (recovery !== attempt) await closeRecovery(attempt.client);
}

/**
 * Saves the new password and signs in with it, which starts the normal session.
 *
 * @throws {EmailAuthError}
 */
export async function completePasswordReset(email: string, password: string): Promise<void> {
  const attempt = recovery;
  await guarded('save new password', async () => {
    if (!attempt) throw new EmailAuthError('failed');
    // A retry after the sign-in below failed must not be told "same password".
    if (attempt.savedPassword !== password) {
      const { error } = await attempt.client.auth.updateUser({ password });
      if (error) throw error;
      attempt.savedPassword = password;
    }
    await passwordSignIn(email.trim(), password);
  });
  await abandonCode();
}

async function closeRecovery(client: SupabaseClient): Promise<void> {
  await client.auth.signOut({ scope: 'local' }).catch(() => undefined);
}

/** Forgets whatever a code was going to finish, recovery session included. */
export async function abandonCode(): Promise<void> {
  const open = recovery;
  recovery = null;
  pendingSignUp = null;
  if (open) await closeRecovery(open.client);
}
