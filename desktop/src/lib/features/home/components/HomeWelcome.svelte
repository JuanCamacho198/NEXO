<script lang="ts">
  import type { MessageKey } from '$lib/shared/i18n';
  import GradientImportButton from './GradientImportButton.svelte';
  import BookOpen from 'lucide-svelte/icons/book-open';
  import HomeHorizon from './HomeHorizon.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onImport: () => void;
    onOpenSample: () => void;
  };

  let { t, onImport, onOpenSample }: Props = $props();
</script>

<section
  data-testid="home-welcome"
  aria-labelledby="home-welcome-heading"
  class="relative isolate overflow-hidden rounded-(--radius-xl) border border-(--color-edge) bg-(--color-horizon-fade) px-7 py-12"
>
  <div class="absolute inset-0 -z-10"><HomeHorizon /></div>
  <h2
    id="home-welcome-heading"
    class="text-2xl font-bold tracking-[-0.02em] text-(--color-primary)"
  >
    {t('home.welcome.title')}
  </h2>
  <p class="mt-2 max-w-md text-base text-(--color-secondary)">{t('home.welcome.body')}</p>
  <div class="mt-6 flex flex-wrap items-center gap-3">
    <GradientImportButton label={t('home.welcome.import')} onclick={onImport} />
    <GradientImportButton label={t('home.welcome.sample')} onclick={onOpenSample} icon={BookOpen} />
  </div>
</section>
