<script lang="ts">
  import { tick } from 'svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import {
    CODE_LENGTH,
    sendCode,
    toEmailAuthError,
    verifyCode,
    type CodePurpose,
  } from '$lib/shared/services/EmailAuthService';
  import CodeInput from './CodeInput.svelte';
  import WelcomeCardHeading from './WelcomeCardHeading.svelte';
  import WelcomePill from './WelcomePill.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    purpose: CodePurpose;
    subtitle: MessageKey;
    email: string;
    /** When another code may be asked for, in epoch ms. */
    resendAt: number;
    busy: boolean;
    onVerified: () => void;
    onOtherEmail: () => void;
  };

  let {
    t,
    purpose,
    subtitle,
    email,
    resendAt = $bindable(),
    busy = $bindable(),
    onVerified,
    onOtherEmail,
  }: Props = $props();

  let field: CodeInput | undefined = $state();
  let code = $state('');
  let notice = $state<{ text: string; isError: boolean } | null>(null);
  let isWrong = $state(false);
  let verifying = $state(false);
  let now = $state(Date.now());

  const secondsLeft = $derived(Math.max(0, Math.ceil((resendAt - now) / 1000)));

  $effect(() => {
    const timer = setInterval(() => (now = Date.now()), 250);
    return () => clearInterval(timer);
  });

  // Typing again answers the last message.
  $effect(() => {
    if (!code) return;
    isWrong = false;
    notice = null;
  });

  function fail(error: unknown): void {
    const reason = toEmailAuthError(error).code;
    if (reason === 'wrongCode') {
      code = '';
      isWrong = true;
    }
    notice = { text: t(`welcome.email.error.${reason}`), isError: true };
  }

  /** Whether it worked. */
  async function run(action: () => Promise<void>): Promise<boolean> {
    busy = true;
    isWrong = false;
    notice = null;
    try {
      await action();
      return true;
    } catch (error) {
      fail(error);
      return false;
    } finally {
      busy = false;
      verifying = false;
      await tick();
      field?.focus();
    }
  }

  async function verify(): Promise<void> {
    if (busy) return;
    if (code.length < CODE_LENGTH) {
      notice = {
        text: t('welcome.email.error.codeIncomplete', { length: CODE_LENGTH }),
        isError: true,
      };
      field?.focus();
      return;
    }
    verifying = true;
    if (await run(() => verifyCode(purpose, email, code))) onVerified();
  }

  async function resend(): Promise<void> {
    if (busy || secondsLeft > 0) return;
    await run(async () => {
      const { resendIn, alreadySent } = await sendCode(purpose, email);
      now = Date.now();
      resendAt = now + resendIn * 1000;
      code = '';
      notice = {
        text: t(alreadySent ? 'welcome.email.alreadySent' : 'welcome.email.resent'),
        isError: false,
      };
    });
  }
</script>

<WelcomeCardHeading
  title={t('welcome.email.checkTitle')}
  subtitle={t(subtitle, { email: email.trim(), length: CODE_LENGTH })}
/>
<form
  class="mt-5 flex flex-col"
  novalidate
  aria-label={t('welcome.email.checkTitle')}
  onsubmit={(event) => {
    event.preventDefault();
    void verify();
  }}
>
  <div class={isWrong ? 'welcome-shake' : undefined}>
    <CodeInput
      bind:this={field}
      id="welcome-code"
      label={t('welcome.email.codeLabel', { length: CODE_LENGTH })}
      length={CODE_LENGTH}
      bind:value={code}
      readonly={busy}
      invalid={isWrong}
      describedby="welcome-code-note"
      onComplete={() => void verify()}
    />
  </div>
  <p
    id="welcome-code-note"
    role="status"
    class="m-0 text-center text-pretty {notice ? 'mt-3' : ''} {notice?.isError
      ? 'welcome-error'
      : 'welcome-small'}"
  >
    {notice?.text ?? ''}
  </p>
  <div class="mt-4">
    <WelcomePill
      type="submit"
      label={verifying ? t('welcome.email.working') : t('welcome.email.codeAction')}
      loading={verifying}
      disabled={busy}
    />
  </div>
</form>
<div
  class="welcome-small mt-[calc(var(--u)*1.5)] flex flex-wrap items-center justify-center gap-x-6 gap-y-2"
>
  <button
    type="button"
    class="welcome-link cursor-pointer tabular-nums"
    disabled={busy || secondsLeft > 0}
    onclick={() => void resend()}
  >
    {secondsLeft > 0
      ? t('welcome.email.resendIn', { seconds: secondsLeft })
      : t('welcome.email.resend')}
  </button>
  <button type="button" class="welcome-link cursor-pointer" disabled={busy} onclick={onOtherEmail}>
    {t('welcome.email.otherEmail')}
  </button>
</div>
