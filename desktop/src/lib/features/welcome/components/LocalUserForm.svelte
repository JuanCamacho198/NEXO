<script lang="ts">
  import Mail from 'lucide-svelte/icons/mail';
  import User from 'lucide-svelte/icons/user';
  import type { MessageKey } from '$lib/shared/i18n';
  import WelcomeCardHeading from './WelcomeCardHeading.svelte';
  import WelcomeField from './WelcomeField.svelte';
  import WelcomePill from './WelcomePill.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    error: string | null;
    isSubmitting: boolean;
    onSubmit: (name: string, email: string | null) => void;
  };

  let { t, error, isSubmitting, onSubmit }: Props = $props();

  let name = $state('');
  let email = $state('');

  function handleSubmit(event: SubmitEvent): void {
    event.preventDefault();
    onSubmit(name, email.trim() || null);
  }
</script>

<WelcomeCardHeading title={t('welcome.localTitle')} subtitle={t('welcome.localHint')} />
<form
  class="mt-5 flex flex-col gap-3"
  onsubmit={handleSubmit}
  novalidate
  aria-label={t('welcome.localFormAriaLabel')}
>
  <WelcomeField
    id="local-name"
    label={t('welcome.localNameLabel')}
    icon={User}
    bind:value={name}
    autocomplete="name"
    maxlength={80}
    focusFirst
    disabled={isSubmitting}
    {error}
  />
  <WelcomeField
    id="local-email"
    label={t('welcome.localEmailLabel')}
    icon={Mail}
    type="email"
    bind:value={email}
    autocomplete="email"
    disabled={isSubmitting}
  />
  <div class="mt-1">
    <WelcomePill
      type="submit"
      label={isSubmitting ? t('welcome.saving') : t('welcome.localSubmit')}
      loading={isSubmitting}
    />
  </div>
</form>
