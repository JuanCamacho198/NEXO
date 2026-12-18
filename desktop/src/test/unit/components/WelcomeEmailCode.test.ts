import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const service = vi.hoisted(() => ({
  signInWithEmail: vi.fn(),
  signUpWithEmail: vi.fn(),
  sendCode: vi.fn(),
  verifyCode: vi.fn(),
  completePasswordReset: vi.fn(),
  abandonCode: vi.fn(),
}));

vi.mock('$lib/shared/services/EmailAuthService', async (original) => ({
  ...(await original<typeof import('$lib/shared/services/EmailAuthService')>()),
  ...service,
}));

vi.mock('$lib/features/library', async () => {
  const mod = await import('../../mocks/MockGoogleLoginButton.svelte');
  return { GoogleLoginButton: mod.default };
});

import WelcomeScreen from '$lib/features/welcome/WelcomeScreen.svelte';
import { EmailAuthError } from '$lib/shared/services/EmailAuthService';

const t = (key: string, params?: Record<string, string | number>) =>
  params?.seconds === undefined ? key : `${key} ${params.seconds}`;
const FRESH = { resendIn: 60, alreadySent: false };
const PASSWORD = 'secret123';

const codeField = () => screen.findByLabelText<HTMLInputElement>('welcome.email.codeLabel');
const emailField = () => screen.findByLabelText<HTMLInputElement>('welcome.email.address');
const click = async (name: string) => fireEvent.click(await screen.findByRole('button', { name }));
const fill = async (label: string, value: string) =>
  fireEvent.input(await screen.findByLabelText(label), { target: { value } });

async function register(): Promise<HTMLInputElement> {
  render(WelcomeScreen, { props: { t } });
  await click('welcome.register');
  await fill('welcome.email.name', 'Ana');
  await fill('welcome.email.address', 'ana@example.com');
  await fill('welcome.email.password', PASSWORD);
  await click('welcome.email.registerAction');
  const field = await codeField();
  await waitFor(() => expect(field).toHaveFocus());
  return field;
}

async function askForReset(): Promise<HTMLInputElement> {
  render(WelcomeScreen, { props: { t } });
  await click('welcome.continueEmail');
  await click('welcome.email.forgot');
  await fill('welcome.email.address', 'ana@example.com');
  await click('welcome.email.resetAction');
  const field = await codeField();
  await waitFor(() => expect(field).toHaveFocus());
  return field;
}

beforeEach(() => {
  vi.resetAllMocks();
  service.signUpWithEmail.mockResolvedValue(FRESH);
  service.sendCode.mockResolvedValue(FRESH);
  service.abandonCode.mockResolvedValue(undefined);
  service.verifyCode.mockResolvedValue(undefined);
});

afterEach(() => vi.useRealTimers());

describe('typing the code', () => {
  it('is one plain field that phones and password managers can fill', async () => {
    const field = await register();
    expect(field).toHaveAttribute('autocomplete', 'one-time-code');
    expect(field).toHaveAttribute('inputmode', 'numeric');
    expect(screen.getByRole('heading', { name: 'welcome.email.checkTitle' })).toBeInTheDocument();
  });

  it('takes digits only and sends them on the sixth', async () => {
    const user = userEvent.setup();
    const field = await register();
    await user.type(field, '12a 3-45');
    expect(field.value).toBe('12345');
    expect(service.verifyCode).not.toHaveBeenCalled();
    await user.keyboard('6');
    expect(service.verifyCode).toHaveBeenCalledExactlyOnceWith(
      'signUp',
      'ana@example.com',
      '123456',
    );
  });

  it.each(['123 456', '123-456', ' 1 2 3 4 5 6\n'])('accepts %j pasted', async (text) => {
    const user = userEvent.setup();
    const field = await register();
    await user.click(field);
    await user.paste(text);
    expect(service.verifyCode).toHaveBeenCalledExactlyOnceWith(
      'signUp',
      'ana@example.com',
      '123456',
    );
  });

  it('corrects a digit with the arrows, and deletes backwards', async () => {
    const user = userEvent.setup();
    const field = await register();
    await user.type(field, '1294');
    await user.keyboard('{ArrowLeft}{ArrowLeft}3');
    expect(field.value).toBe('1234');
    await user.keyboard('{End}{Backspace}{Backspace}');
    expect(field.value).toBe('12');
    await user.keyboard('{Home}{Backspace}');
    expect(field.value).toBe('2');
    await user.keyboard('9');
    expect(field.value).toBe('92');
  });

  it('does not send an incomplete code', async () => {
    const user = userEvent.setup();
    await user.type(await register(), '123');
    await click('welcome.email.codeAction');
    expect(service.verifyCode).not.toHaveBeenCalled();
    expect(screen.getByRole('status')).toHaveTextContent('welcome.email.error.codeIncomplete');
  });
});

describe('when the code does not work', () => {
  it('clears and focuses the boxes and says so politely', async () => {
    service.verifyCode.mockRejectedValue(new EmailAuthError('wrongCode'));
    const user = userEvent.setup();
    const field = await register();
    await user.type(field, '000000');
    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent('welcome.email.error.wrongCode'),
    );
    expect(field.value).toBe('');
    expect(field).toHaveFocus();
    expect(field).toHaveAttribute('aria-invalid', 'true');

    await user.keyboard('1');
    expect(screen.getByRole('status')).not.toHaveTextContent('welcome.email');
    expect(field).not.toHaveAttribute('aria-invalid');
  });

  it.each(['network', 'rateLimit'] as const)('keeps the digits to retry on %s', async (code) => {
    service.verifyCode.mockRejectedValueOnce(new EmailAuthError(code));
    const user = userEvent.setup();
    const field = await register();
    await user.type(field, '123456');
    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent(`welcome.email.error.${code}`),
    );
    expect(field.value).toBe('123456');
    await click('welcome.email.codeAction');
    expect(service.verifyCode).toHaveBeenCalledTimes(2);
  });
});

describe('asking for another code', () => {
  it('opens only after a 60 s countdown', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    await register();
    expect(screen.getByRole('button', { name: /resendIn (60|59)$/ })).toBeDisabled();
    await vi.advanceTimersByTimeAsync(30_000);
    expect(screen.getByRole('button', { name: /resendIn (30|29)$/ })).toBeDisabled();
    await vi.advanceTimersByTimeAsync(31_000);
    expect(screen.getByRole('button', { name: 'welcome.email.resend' })).toBeEnabled();
  });

  it('asks for it, and says it was sent', async () => {
    service.signUpWithEmail.mockResolvedValue({ resendIn: 0, alreadySent: true });
    await register();
    await click('welcome.email.resend');
    expect(service.sendCode).toHaveBeenCalledWith('signUp', 'ana@example.com');
    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent('welcome.email.resent'),
    );
    expect(screen.getByRole('button', { name: 'welcome.email.resendIn 60' })).toBeDisabled();
  });

  it('says when the email could not be sent, and lets the reader try again', async () => {
    service.signUpWithEmail.mockResolvedValue({ resendIn: 0, alreadySent: true });
    service.sendCode.mockRejectedValue(new EmailAuthError('emailNotSent'));
    await register();
    await click('welcome.email.resend');
    await waitFor(() =>
      expect(screen.getByRole('status')).toHaveTextContent('welcome.email.error.emailNotSent'),
    );
    expect(screen.getByRole('button', { name: 'welcome.email.resend' })).toBeEnabled();
  });
});

describe('moving around', () => {
  it.each([
    ['the other-email link', () => click('welcome.email.otherEmail')],
    ['the back arrow', () => click('welcome.back')],
    ['Escape', () => fireEvent.keyDown(window, { key: 'Escape' })],
  ])('%s keeps name and email but not the password', async (_, leave) => {
    await register();
    await leave();
    expect((await emailField()).value).toBe('ana@example.com');
    expect(screen.getByLabelText<HTMLInputElement>('welcome.email.name').value).toBe('Ana');
    expect(screen.getByLabelText<HTMLInputElement>('welcome.email.password').value).toBe('');
    expect(service.abandonCode).toHaveBeenCalled();
  });

  it('takes an unconfirmed address from sign-in to the code screen', async () => {
    service.signInWithEmail.mockResolvedValue(FRESH);
    render(WelcomeScreen, { props: { t } });
    await click('welcome.continueEmail');
    await fill('welcome.email.address', 'ana@example.com');
    await fill('welcome.email.password', PASSWORD);
    await click('welcome.email.signInAction');
    await codeField();
    expect(screen.getByText('welcome.email.checkUnconfirmed')).toBeInTheDocument();
    await click('welcome.back');
    expect(await screen.findByText('welcome.email.signInTitle')).toBeInTheDocument();
  });
});

describe('forgotten password', () => {
  it('goes from the code to the new password', async () => {
    const user = userEvent.setup();
    const field = await askForReset();
    expect(service.sendCode).toHaveBeenCalledWith('recovery', 'ana@example.com');
    await user.type(field, '123456');
    expect(service.verifyCode).toHaveBeenCalledWith('recovery', 'ana@example.com', '123456');
    const password = await screen.findByLabelText('welcome.email.newPassword');
    await waitFor(() => expect(password).toHaveFocus());
    service.abandonCode.mockClear();
    await fill('welcome.email.newPassword', 'newpass12');
    await click('welcome.email.newPasswordAction');
    expect(service.completePasswordReset).toHaveBeenCalledWith('ana@example.com', 'newpass12');
    expect(service.abandonCode).not.toHaveBeenCalled();
  });

  it('drops the recovery session when the reader leaves the new-password form', async () => {
    const user = userEvent.setup();
    await user.type(await askForReset(), '123456');
    await screen.findByLabelText('welcome.email.newPassword');
    service.abandonCode.mockClear();
    await click('welcome.back');
    expect(service.abandonCode).toHaveBeenCalled();
  });
});
