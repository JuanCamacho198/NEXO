<script lang="ts">
  import Mail from 'lucide-svelte/icons/mail';
  import User from 'lucide-svelte/icons/user';
  import type { MessageKey } from '$lib/shared/i18n';
  import WelcomeCardHeading from './WelcomeCardHeading.svelte';
  import WelcomeGoogle from './WelcomeGoogle.svelte';
  import WelcomeLegal from './WelcomeLegal.svelte';
  import WelcomePill from './WelcomePill.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    /** In dev the local entry skips the form. */
    isDev: boolean;
    isCreatingLocal: boolean;
    onEmail: () => void;
    onRegister: () => void;
    onLocal: () => void;
  };

  let { t, isDev, isCreatingLocal, onEmail, onRegister, onLocal }: Props = $props();
</script>

{#snippet mailIcon()}
  <Mail class="size-full" strokeWidth={1.8} />
{/snippet}

<WelcomeCardHeading title={t('welcome.cardTitle')} subtitle={t('welcome.cardSubtitle')} />

<div class="mt-[calc(var(--u)*1.8)]">
  <WelcomeGoogle {t} divider="below" />
  <WelcomePill label={t('welcome.continueEmail')} icon={mailIcon} onclick={onEmail} />
</div>

<div class="mt-[calc(var(--u)*1.5)] flex flex-col items-center text-center">
  <button
    type="button"
    class="welcome-quiet welcome-small inline-flex cursor-pointer items-center gap-2 px-4 py-1.5 font-medium"
    disabled={isCreatingLocal}
    title={isDev ? t('welcome.devSkipHint') : undefined}
    onclick={onLocal}
  >
    <User class="size-4.5" strokeWidth={1.8} aria-hidden="true" />
    {t('welcome.continueLocal')}
  </button>
  <p class="welcome-small m-0 text-pretty">{t('welcome.localHint')}</p>
</div>

<p class="welcome-small m-0 mt-[calc(var(--u)*1.3)] text-center">
  {t('welcome.noAccount')}
  <button type="button" class="welcome-link ml-1 cursor-pointer" onclick={onRegister}>
    {t('welcome.register')}
  </button>
</p>

<WelcomeLegal {t} />
