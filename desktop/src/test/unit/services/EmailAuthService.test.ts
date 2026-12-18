import { beforeEach, describe, expect, it, vi } from 'vitest';

const auth = vi.hoisted(() => ({
  signInWithPassword: vi.fn(),
  signUp: vi.fn(),
  resetPasswordForEmail: vi.fn(),
  updateUser: vi.fn(),
  signOut: vi.fn(),
}));
const google = vi.hoisted(() => ({
  adoptSession: vi.fn(),
  openCallbackServer: vi.fn(),
  closeCallbackServer: vi.fn(),
}));

vi.mock('$lib/services/supabase', () => ({ getSessionClient: () => ({ auth }) }));
vi.mock('$lib/shared/services/SupabaseAuthService', () => google);
vi.mock('$lib/shared/logger/Logger', () => ({
  logger: { error: vi.fn(), warn: vi.fn(), info: vi.fn(), debug: vi.fn() },
}));

import {
  abandonPasswordReset,
  completePasswordReset,
  isPasswordValid,
  requestPasswordReset,
  signInWithEmail,
  signUpWithEmail,
  toEmailAuthError,
} from '$lib/shared/services/EmailAuthService';
import { passwordRecovery } from '$lib/shared/stores/PasswordRecoveryState.svelte';

const session = { access_token: 'a', refresh_token: 'r', user: { id: 'u1', email: 'a@b.co' } };
const REDIRECT = 'http://127.0.0.1:47321/callback';

beforeEach(() => {
  vi.resetAllMocks();
  passwordRecovery.clear();
  google.openCallbackServer.mockResolvedValue(REDIRECT);
  google.closeCallbackServer.mockResolvedValue(undefined);
  auth.signOut.mockResolvedValue({ error: null });
});

describe('signInWithEmail', () => {
  it('adopts the session the same way the Google flow does', async () => {
    auth.signInWithPassword.mockResolvedValue({ data: { session }, error: null });
    await signInWithEmail(' a@b.co ', 'secret12');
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
    expect(google.adoptSession).not.toHaveBeenCalled();
  });
});

describe('signUpWithEmail', () => {
  const input = { email: 'a@b.co', password: 'secret12', fullName: ' Ana ' };

  it('sends the name as full_name and asks for confirmation when no session comes back', async () => {
    auth.signUp.mockResolvedValue({
      data: { session: null, user: { id: 'u1', identities: [{ id: 'i' }] } },
      error: null,
    });
    await expect(signUpWithEmail(input)).resolves.toBe('confirmEmail');
    expect(auth.signUp).toHaveBeenCalledWith({
      email: 'a@b.co',
      password: 'secret12',
      options: { data: { full_name: 'Ana' } },
    });
    expect(google.adoptSession).not.toHaveBeenCalled();
  });

  it('signs in at once when the project returns a session', async () => {
    auth.signUp.mockResolvedValue({ data: { session, user: session.user }, error: null });
    await expect(signUpWithEmail(input)).resolves.toBe('signedIn');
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
});

describe('password reset', () => {
  it('sends the link back to the loopback server and waits for it', async () => {
    auth.resetPasswordForEmail.mockResolvedValue({ data: {}, error: null });
    await requestPasswordReset('a@b.co');
    expect(google.openCallbackServer).toHaveBeenCalledWith('passwordReset');
    expect(auth.resetPasswordForEmail).toHaveBeenCalledWith('a@b.co', { redirectTo: REDIRECT });
    expect(passwordRecovery.stage).toBe('waiting');
  });

  it('closes the server when the email could not be sent', async () => {
    auth.resetPasswordForEmail.mockResolvedValue({
      data: null,
      error: { code: 'over_email_send_rate_limit', message: 'x' },
    });
    await expect(requestPasswordReset('a@b.co')).rejects.toMatchObject({ code: 'rateLimit' });
    expect(google.closeCallbackServer).toHaveBeenCalled();
    expect(passwordRecovery.stage).toBe('idle');
  });

  it('saves the new password and then signs in with it', async () => {
    passwordRecovery.choosePassword('a@b.co');
    auth.updateUser.mockResolvedValue({ data: {}, error: null });
    auth.signInWithPassword.mockResolvedValue({ data: { session }, error: null });
    await completePasswordReset('newpass12');
    expect(auth.updateUser).toHaveBeenCalledWith({ password: 'newpass12' });
    expect(auth.signInWithPassword).toHaveBeenCalledWith({
      email: 'a@b.co',
      password: 'newpass12',
    });
    expect(google.adoptSession).toHaveBeenCalledWith(session);
    expect(passwordRecovery.stage).toBe('idle');
  });

  it('drops the recovery session when the reader backs out', async () => {
    passwordRecovery.choosePassword('a@b.co');
    await abandonPasswordReset();
    expect(auth.signOut).toHaveBeenCalledWith({ scope: 'local' });
    expect(passwordRecovery.stage).toBe('idle');
  });

  it('only closes the server when the link was never opened', async () => {
    passwordRecovery.waitForLink('a@b.co');
    await abandonPasswordReset();
    expect(google.closeCallbackServer).toHaveBeenCalled();
    expect(auth.signOut).not.toHaveBeenCalled();
  });

  it('does nothing when no reset is in progress', async () => {
    await abandonPasswordReset();
    expect(google.closeCallbackServer).not.toHaveBeenCalled();
    expect(auth.signOut).not.toHaveBeenCalled();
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
    [{ code: 'over_request_rate_limit' }, 'rateLimit'],
    [{ status: 429, message: 'x' }, 'rateLimit'],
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
