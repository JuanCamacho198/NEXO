<script lang="ts">
  import { GoogleLoginButton } from '$lib/features/library';
  import type { MessageKey } from '$lib/shared/i18n';
  import WelcomePill from './WelcomePill.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    /** Which side of the button the "or" line goes: towards the other way in. */
    divider: 'above' | 'below';
    disabled?: boolean;
  };

  let { t, divider, disabled = false }: Props = $props();
</script>

{#snippet orLine()}
  <div class="my-[calc(var(--u)*1.1)] flex items-center gap-5 px-3" aria-hidden="true">
    <span class="h-px flex-1 bg-(--welcome-ink)/14"></span>
    <span class="welcome-small leading-none">{t('welcome.divider')}</span>
    <span class="h-px flex-1 bg-(--welcome-ink)/14"></span>
  </div>
{/snippet}

{#if divider === 'above'}{@render orLine()}{/if}
<GoogleLoginButton {t}>
  {#snippet button({ label, loading, icon, onclick })}
    <WelcomePill tone="white" {label} {loading} {disabled} {icon} {onclick} />
  {/snippet}
</GoogleLoginButton>
{#if divider === 'below'}{@render orLine()}{/if}
