<script lang="ts">
  import { openUrl } from '@tauri-apps/plugin-opener';
  import type { MessageKey } from '$lib/shared/i18n';

  let { t }: { t: (key: MessageKey) => string } = $props();
</script>

{#snippet link(label: MessageKey, url: MessageKey)}
  <a
    href={t(url)}
    class="welcome-link"
    onclick={(event) => {
      event.preventDefault();
      void openUrl(t(url));
    }}>{t(label)}</a
  >
{/snippet}

<p class="welcome-small m-0 mt-[calc(var(--u)*1.1)] text-center text-pretty">
  {t('welcome.legalPrefix')}
  {@render link('welcome.legalTerms', 'welcome.legalTermsUrl')}
  {t('welcome.legalJoin')}
  {@render link('welcome.legalPrivacy', 'welcome.legalPrivacyUrl')}.
</p>
