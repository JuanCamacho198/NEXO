<script lang="ts" module>
  export type EmailView = 'signIn' | 'register' | 'reset' | 'checkEmail' | 'newPassword';
</script>

<script lang="ts">
  import Lock from 'lucide-svelte/icons/lock';
  import Mail from 'lucide-svelte/icons/mail';
  import MailCheck from 'lucide-svelte/icons/mail-check';
  import User from 'lucide-svelte/icons/user';
  import type { MessageKey } from '$lib/shared/i18n';
  import {
    completePasswordReset,
    isPasswordValid,
    requestPasswordReset,
    signInWithEmail,
    signUpWithEmail,
    toEmailAuthError,
  } from '$lib/shared/services/EmailAuthService';
  import { passwordRecovery } from '$lib/shared/stores/PasswordRecoveryState.svelte';
  import WelcomeCardHeading from './WelcomeCardHeading.svelte';
  import WelcomeField from './WelcomeField.svelte';
  import WelcomeGoogle from './WelcomeGoogle.svelte';
  import WelcomeLegal from './WelcomeLegal.svelte';
  import WelcomePill from './WelcomePill.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    view: EmailView;
    /** Kept by the host, so it survives moving between the forms. */
    email: string;
    busy: boolean;
    onView: (view: EmailView) => void;
  };

  let { t, view, email = $bindable(), busy = $bindable(), onView }: Props = $props();

  type Field = 'name' | 'email' | 'password';
  type FormView = Exclude<EmailView, 'checkEmail'>;
  type FormCopy = { title: MessageKey; subtitle: MessageKey; action: MessageKey; fields: Field[] };

  const FORMS: Record<FormView, FormCopy> = {
    signIn: {
      title: 'welcome.email.signInTitle',
      subtitle: 'welcome.email.signInSubtitle',
      action: 'welcome.email.signInAction',
      fields: ['email', 'password'],
    },
    register: {
      title: 'welcome.email.registerTitle',
      subtitle: 'welcome.email.registerSubtitle',
      action: 'welcome.email.registerAction',
      fields: ['name', 'email', 'password'],
    },
    reset: {
      title: 'welcome.email.resetTitle',
      subtitle: 'welcome.email.resetSubtitle',
      action: 'welcome.email.resetAction',
      fields: ['email'],
    },
    newPassword: {
      title: 'welcome.email.newPasswordTitle',
      subtitle: 'welcome.email.newPasswordSubtitle',
      action: 'welcome.email.newPasswordAction',
      fields: ['password'],
    },
  };

  let name = $state('');
  let password = $state('');
  let invalid = $state<{ field: Field; message: string } | null>(null);
  let failure = $state<string | null>(null);

  const choosesPassword = $derived(view === 'register' || view === 'newPassword');
  const notice = $derived(
    failure ??
      (passwordRecovery.stage === 'linkFailed' ? t('welcome.email.error.linkFailed') : null),
  );
  const fieldError = (field: Field): string | null =>
    invalid?.field === field ? invalid.message : null;

  function validate(fields: Field[]): typeof invalid {
    if (fields.includes('name') && !name.trim()) {
      return { field: 'name', message: t('welcome.email.error.nameRequired') };
    }
    if (fields.includes('email') && !/^\S+@\S+\.\S+$/.test(email.trim())) {
      return { field: 'email', message: t('welcome.email.error.invalidEmail') };
    }
    if (fields.includes('password') && !password) {
      return { field: 'password', message: t('welcome.email.error.passwordRequired') };
    }
    if (choosesPassword && !isPasswordValid(password)) {
      return { field: 'password', message: t('welcome.email.error.passwordRule') };
    }
    return null;
  }

  async function send(form: FormView): Promise<void> {
    if (form === 'signIn') return signInWithEmail(email, password);
    if (form === 'newPassword') return completePasswordReset(password);
    if (form === 'reset') {
      await requestPasswordReset(email);
    } else if ((await signUpWithEmail({ email, password, fullName: name })) === 'signedIn') {
      return;
    }
    onView('checkEmail');
  }

  async function handleSubmit(event: SubmitEvent, form: FormView): Promise<void> {
    event.preventDefault();
    if (busy) return;
    failure = null;
    invalid = validate(FORMS[form].fields);
    if (invalid) {
      document.getElementById(`welcome-${invalid.field}`)?.focus();
      return;
    }
    busy = true;
    try {
      await send(form);
    } catch (error) {
      failure = t(`welcome.email.error.${toEmailAuthError(error).code}`);
    } finally {
      busy = false;
    }
  }
</script>

{#if view === 'checkEmail'}
  <div class="flex flex-col items-center gap-4 pt-1" role="status">
    <span class="welcome-feature-icon flex items-center justify-center" aria-hidden="true">
      <MailCheck strokeWidth={1.8} />
    </span>
    <div>
      <WelcomeCardHeading
        title={t('welcome.email.checkTitle')}
        subtitle={passwordRecovery.stage === 'waiting'
          ? t('welcome.email.checkReset', { email: passwordRecovery.email })
          : t('welcome.email.checkConfirm', { email: email.trim() })}
      />
    </div>
    <div class="mt-2 w-full">
      <WelcomePill
        tone="white"
        label={t('welcome.email.backToSignIn')}
        onclick={() => onView('signIn')}
      />
    </div>
  </div>
{:else}
  {@const form = FORMS[view]}
  <WelcomeCardHeading
    title={t(form.title)}
    subtitle={t(form.subtitle, { email: passwordRecovery.email })}
  />
  <form
    class="mt-5 flex flex-col gap-3"
    novalidate
    aria-label={t(form.title)}
    onsubmit={(event) => void handleSubmit(event, view)}
  >
    {#if form.fields.includes('name')}
      <WelcomeField
        id="welcome-name"
        label={t('welcome.email.name')}
        icon={User}
        bind:value={name}
        autocomplete="name"
        maxlength={80}
        focusFirst
        disabled={busy}
        error={fieldError('name')}
      />
    {/if}
    {#if form.fields.includes('email')}
      <WelcomeField
        id="welcome-email"
        label={t('welcome.email.address')}
        icon={Mail}
        type="email"
        bind:value={email}
        autocomplete={view === 'signIn' ? 'username' : 'email'}
        focusFirst={view !== 'register'}
        disabled={busy}
        error={fieldError('email')}
      />
    {/if}
    {#if form.fields.includes('password')}
      <WelcomeField
        id="welcome-password"
        label={t(view === 'newPassword' ? 'welcome.email.newPassword' : 'welcome.email.password')}
        icon={Lock}
        type="password"
        bind:value={password}
        autocomplete={choosesPassword ? 'new-password' : 'current-password'}
        focusFirst={view === 'newPassword'}
        disabled={busy}
        hint={choosesPassword ? t('welcome.email.passwordHint') : undefined}
        error={fieldError('password')}
        reveal={{
          show: t('welcome.email.showPassword'),
          hide: t('welcome.email.hidePassword'),
        }}
      />
    {/if}
    {#if view === 'signIn'}
      <button
        type="button"
        class="welcome-small welcome-link mr-2 cursor-pointer self-end"
        disabled={busy}
        onclick={() => onView('reset')}
      >
        {t('welcome.email.forgot')}
      </button>
    {/if}
    {#if notice}
      <p class="welcome-error m-0 text-center text-pretty" role="alert">{notice}</p>
    {/if}
    <div class="mt-1">
      <WelcomePill
        type="submit"
        label={busy ? t('welcome.email.working') : t(form.action)}
        loading={busy}
      />
    </div>
  </form>
  {#if view === 'signIn' || view === 'register'}
    {@const registering = view === 'register'}
    {#if registering}
      <WelcomeGoogle {t} divider="above" disabled={busy} />
      <p class="welcome-small m-0 mt-3 text-center text-balance">
        {t('welcome.email.registerBooksNote')}
      </p>
    {/if}
    <p class="welcome-small m-0 mt-[calc(var(--u)*1.5)] text-center">
      {t(registering ? 'welcome.haveAccount' : 'welcome.noAccount')}
      <button
        type="button"
        class="welcome-link ml-1 cursor-pointer"
        disabled={busy}
        onclick={() => onView(registering ? 'signIn' : 'register')}
      >
        {t(registering ? 'welcome.signInLink' : 'welcome.register')}
      </button>
    </p>
    {#if registering}
      <WelcomeLegal {t} />
    {/if}
  {/if}
{/if}
