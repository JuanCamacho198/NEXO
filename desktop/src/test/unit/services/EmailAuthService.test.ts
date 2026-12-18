import { beforeEach, describe, expect, it, vi } from 'vitest';

const auth = vi.hoisted(() => ({
  signInWithPassword: vi.fn(),
  signUp: vi.fn(),
  resend: vi.fn(),
  verifyOtp: vi.fn(),
  updateUser: vi.fn(),
}));
const recoveryAuth = vi.hoisted(() => ({
  resetPasswordForEmail: vi.fn(),
  verifyOtp: vi.fn(),
  updateUser: vi.fn(),
  signOut: vi.fn(),
}));
const google = vi.hoisted(() => ({ adoptSession: vi.fn() }));

vi.mock('$lib/services/supabase', () => ({
  getSessionClient: () => ({ auth }),
  createRecoveryClient: () => ({ auth: recoveryAuth }),
}));
vi.mock('$lib/shared/services/SupabaseAuthService', () => google);
vi.mock('$lib/shared/logger/Logger', () => ({
  logger: { error: vi.fn(), warn: vi.fn(), info: vi.fn(), debug: vi.fn() },
}));

import { i18n } from '$lib/shared/i18n';
import {
  abandonCode,
  completePasswordReset,
  isPasswordValid,
  sendCode,
  signInWithEmail,
  signUpWithEmail,
  toEmailAuthError,
  verifyCode,
} from '$lib/shared/services/EmailAuthService';

const session = { access_token: 'a', refresh_token: 'r', user: { id: 'u1', email: 'a@b.co' } };
const ok = { data: {}, error: null };
const signedIn = { data: { session, user: session.user }, error: null };
const tooSoon = {
  data: null,
  error: {
    code: 'over_email_send_rate_limit',
    status: 429,
    message: 'For security purposes, you can only request this after 42 seconds.',
  },
};
const unconfirmed = {
  data: { session: null },
  error: { code: 'email_not_confirmed', message: 'Email not confirmed' },
};
const wrongCode = {
  data: { session: null, user: null },
  error: { code: 'otp_expired', status: 403, message: 'Token has expired or is invalid' },
};
const FRESH = { resendIn: 60, alreadySent: false };

beforeEach(async () => {
  await abandonCode();
  vi.resetAllMocks();
  i18n.locale.set('es');
  recoveryAuth.signOut.mockResolvedValue({ error: null });
});

describe('signInWithEmail', () => {
  it('adopts the session the same way the Google flow does', async () => {
    auth.signInWithPassword.mockResolvedValue(signedIn);
    await expect(signInWithEmail(' a@b.co ', 'secret12')).resolves.toBeNull();
    expect(auth.signInWithPassword).toHaveBeenCalledWith({ email: 'a@b.co', password: 'secret12' });
    expect(google.adoptSession).toHaveBeenCalledWith(session);
  });

  it('rejects with a code and never adopts a session on failure', async () => {
    auth.signInWithPassword.mockResolvedValue({
      data: { session: null },
      error: { code: 'invalid_credentials', message: 'Invalid login credentials' },
    });
    await expect(signInWithEmail('a@b.co', 'x')).rejects.toMatchObject({
      code: 'invalidCredentials',
    });
    expect(auth.resend).not.toHaveBeenCalled();
    expect(google.adoptSession).not.toHaveBeenCalled();
  });

  it('sends a new code to an address that was never confirmed', async () => {
    auth.signInWithPassword.mockResolvedValue(unconfirmed);
    auth.resend.mockResolvedValue(ok);
    await expect(signInWithEmail(' a@b.co ', 'secret12')).resolves.toEqual(FRESH);
    expect(auth.resend).toHaveBeenCalledWith({ type: 'signup', email: 'a@b.co' });
    expect(google.adoptSession).not.toHaveBeenCalled();
  });

  it('says so when that code could not be sent', async () => {
    auth.signInWithPassword.mockResolvedValue(unconfirmed);
    auth.resend.mockRejectedValue(new TypeError('Failed to fetch'));
    await expect(signInWithEmail('a@b.co', 'secret12')).rejects.toMatchObject({ code: 'network' });
  });
});

describe('signUpWithEmail', () => {
  const input = { email: ' a@b.co ', password: 'secret12', fullName: ' Ana ' };
  const pending = {
    data: { session: null, user: { id: 'u1', identities: [{ id: 'i' }] } },
    error: null,
  };

  it.each(['es', 'en'] as const)(
    'sends the name and the %s locale, and waits for the code',
    async (locale) => {
      i18n.locale.set(locale);
      auth.signUp.mockResolvedValue(pending);
      await expect(signUpWithEmail(input)).resolves.toEqual(FRESH);
      expect(auth.signUp).toHaveBeenCalledWith({
        email: 'a@b.co',
        password: 'secret12',
        options: { data: { full_name: 'Ana', locale } },
      });
      expect(google.adoptSession).not.toHaveBeenCalled();
    },
  );

  it('signs in at once when the project returns a session', async () => {
    auth.signUp.mockResolvedValue(signedIn);
    await expect(signUpWithEmail(input)).resolves.toBeNull();
    expect(google.adoptSession).toHaveBeenCalledWith(session);
  });

  it('reads the identity-less user as an address that is already taken', async () => {
    auth.signUp.mockResolvedValue({
      data: { session: null, user: { id: 'u1', identities: [] } },
      error: null,
    });
    await expect(signUpWithEmail(input)).rejects.toMatchObject({
      code: 'alreadyRegisteredOrPending',
    });
  });

  it('goes on to the code when one was sent less than a minute ago', async () => {
    auth.signUp.mockResolvedValue(tooSoon);
    await expect(signUpWithEmail(input)).resolves.toEqual({ resendIn: 42, alreadySent: true });
  });

  it('keeps the last password typed, which the server ignores on a repeated sign-up', async () => {
    auth.signUp.mockResolvedValue(pending);
    auth.verifyOtp.mockResolvedValue(signedIn);
    auth.updateUser.mockResolvedValue(ok);
    await signUpWithEmail(input);
    await signUpWithEmail({ ...input, password: 'another34' });
    await verifyCode('signUp', 'a@b.co', '123456');
    expect(auth.updateUser).toHaveBeenCalledWith({ password: 'another34' });
  });

  it('still signs in when that password could not be saved', async () => {
    auth.signUp.mockResolvedValue(pending);
    auth.verifyOtp.mockResolvedValue(signedIn);
    auth.updateUser.mockRejectedValue(new TypeError('Failed to fetch'));
    await signUpWithEmail(input);
    await expect(verifyCode('signUp', 'a@b.co', '123456')).resolves.toBeUndefined();
    expect(google.adoptSession).toHaveBeenCalledWith(session);
  });

  it('uses the password even when signing in closes the screen mid-way', async () => {
    auth.signUp.mockResolvedValue(pending);
    auth.updateUser.mockResolvedValue(ok);
    auth.verifyOtp.mockImplementation(async () => {
      await abandonCode();
      return signedIn;
    });
    await signUpWithEmail(input);
    await verifyCode('signUp', 'a@b.co', '123456');
    expect(auth.updateUser).toHaveBeenCalledWith({ password: 'secret12' });
  });
});

describe('verifyCode for a sign-up', () => {
  it('adopts the session exactly like a password sign-in', async () => {
    auth.verifyOtp.mockResolvedValue(signedIn);
    await verifyCode('signUp', ' a@b.co ', '123456');
    expect(auth.verifyOtp).toHaveBeenCalledWith({
      email: 'a@b.co',
      token: '123456',
      type: 'email',
    });
    expect(google.adoptSession).toHaveBeenCalledWith(session);
    expect(auth.updateUser).not.toHaveBeenCalled();
  });

  it('lets nobody in with a wrong or expired code', async () => {
    auth.verifyOtp.mockResolvedValue(wrongCode);
    await expect(verifyCode('signUp', 'a@b.co', '000000')).rejects.toMatchObject({
      code: 'wrongCode',
    });
    expect(google.adoptSession).not.toHaveBeenCalled();
  });
});

describe('sendCode', () => {
  it('reports the wait left when the last code is under a minute old', async () => {
    auth.resend.mockResolvedValue(tooSoon);
    await expect(sendCode('signUp', 'a@b.co')).resolves.toEqual({
      resendIn: 42,
      alreadySent: true,
    });
  });

  it('asks for a recovery code without any link back', async () => {
    recoveryAuth.resetPasswordForEmail.mockResolvedValue(ok);
    await expect(sendCode('recovery', ' a@b.co ')).resolves.toEqual(FRESH);
    expect(recoveryAuth.resetPasswordForEmail).toHaveBeenCalledWith('a@b.co');
  });

  it('says the email was not sent when the project ran out of them', async () => {
    recoveryAuth.resetPasswordForEmail.mockResolvedValue({
      data: null,
      error: {
        code: 'over_email_send_rate_limit',
        status: 429,
        message: 'email rate limit exceeded',
      },
    });
    await expect(sendCode('recovery', 'a@b.co')).rejects.toMatchObject({ code: 'emailNotSent' });
  });
});

describe('password reset', () => {
  async function confirmCode(): Promise<void> {
    recoveryAuth.verifyOtp.mockResolvedValue(signedIn);
    await verifyCode('recovery', 'a@b.co', '123456');
  }

  it('does not sign in when the code is right', async () => {
    await confirmCode();
    expect(recoveryAuth.verifyOtp).toHaveBeenCalledWith({
      email: 'a@b.co',
      token: '123456',
      type: 'recovery',
    });
    expect(auth.verifyOtp).not.toHaveBeenCalled();
    expect(google.adoptSession).not.toHaveBeenCalled();
  });

  it('saves the new password, signs in with it and drops the recovery session', async () => {
    await confirmCode();
    recoveryAuth.updateUser.mockResolvedValue(ok);
    auth.signInWithPassword.mockResolvedValue(signedIn);
    await completePasswordReset(' a@b.co ', 'newpass12');
    expect(recoveryAuth.updateUser).toHaveBeenCalledWith({ password: 'newpass12' });
    expect(auth.signInWithPassword).toHaveBeenCalledWith({
      email: 'a@b.co',
      password: 'newpass12',
    });
    expect(google.adoptSession).toHaveBeenCalledWith(session);
    expect(recoveryAuth.signOut).toHaveBeenCalledWith({ scope: 'local' });
  });

  it('only signs in on a retry when the password was already saved', async () => {
    await confirmCode();
    recoveryAuth.updateUser.mockResolvedValue(ok);
    auth.signInWithPassword.mockRejectedValueOnce(new TypeError('Failed to fetch'));
    await expect(completePasswordReset('a@b.co', 'newpass12')).rejects.toMatchObject({
      code: 'network',
    });
    auth.signInWithPassword.mockResolvedValue(signedIn);
    await completePasswordReset('a@b.co', 'newpass12');
    expect(recoveryAuth.updateUser).toHaveBeenCalledTimes(1);
    expect(google.adoptSession).toHaveBeenCalledTimes(1);
  });

  it('drops the recovery session when the reader backs out', async () => {
    await confirmCode();
    await abandonCode();
    expect(recoveryAuth.signOut).toHaveBeenCalledWith({ scope: 'local' });
    await expect(completePasswordReset('a@b.co', 'newpass12')).rejects.toMatchObject({
      code: 'failed',
    });
    expect(recoveryAuth.updateUser).not.toHaveBeenCalled();
  });

  it('drops a recovery session that arrives after the reader left', async () => {
    recoveryAuth.verifyOtp.mockImplementation(async () => {
      await abandonCode();
      recoveryAuth.signOut.mockClear();
      return signedIn;
    });
    await verifyCode('recovery', 'a@b.co', '123456');
    expect(recoveryAuth.signOut).toHaveBeenCalledWith({ scope: 'local' });
  });

  it('does nothing when no reset is in progress', async () => {
    await abandonCode();
    expect(recoveryAuth.signOut).not.toHaveBeenCalled();
  });
});

describe('toEmailAuthError', () => {
  it.each([
    [{ code: 'invalid_credentials' }, 'invalidCredentials'],
    [{ message: 'Invalid login credentials' }, 'invalidCredentials'],
    [{ code: 'email_not_confirmed' }, 'emailNotConfirmed'],
    [{ code: 'user_already_exists' }, 'alreadyRegistered'],
    [{ code: 'email_exists' }, 'alreadyRegistered'],
    [{ code: 'weak_password' }, 'weakPassword'],
    [{ code: 'same_password' }, 'samePassword'],
    [{ code: 'email_address_invalid' }, 'invalidEmail'],
    [{ code: 'otp_expired', status: 403 }, 'wrongCode'],
    [{ status: 403, message: 'Token has expired or is invalid' }, 'wrongCode'],
    [{ code: 'over_request_rate_limit', status: 429 }, 'rateLimit'],
    [{ status: 429, message: 'x' }, 'rateLimit'],
    [tooSoon.error, 'rateLimit'],
    [{ code: 'over_email_send_rate_limit', status: 429 }, 'emailNotSent'],
    [{ code: 'email_address_not_authorized' }, 'emailNotSent'],
    [
      { code: 'unexpected_failure', status: 500, message: 'Error sending confirmation email' },
      'emailNotSent',
    ],
    [{ name: 'AuthRetryableFetchError', status: 0, message: 'Failed to fetch' }, 'network'],
    [new TypeError('Failed to fetch'), 'network'],
    [{ message: 'https://secret.example/boom' }, 'failed'],
  ])('maps %o to %s', (error, code) => {
    const mapped = toEmailAuthError(error);
    expect(mapped.code).toBe(code);
    expect(mapped.message).toBe(code);
  });
});

it('uses the Android password rule: 8 characters or more, with a letter and a number', () => {
  expect(isPasswordValid('abcd123')).toBe(false);
  expect(isPasswordValid('12345678')).toBe(false);
  expect(isPasswordValid('contraseña')).toBe(false);
  expect(isPasswordValid('contraseña1')).toBe(true);
});
