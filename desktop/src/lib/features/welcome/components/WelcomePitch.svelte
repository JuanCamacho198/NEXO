<script lang="ts">
  import BookOpen from 'lucide-svelte/icons/book-open';
  import Cloud from 'lucide-svelte/icons/cloud';
  import PencilLine from 'lucide-svelte/icons/pencil-line';
  import type { MessageKey } from '$lib/shared/i18n';

  let { t }: { t: (key: MessageKey) => string } = $props();

  // Three promises, one per reason to open the app. Sync is the one a sign-in
  // buys, so it closes the list; stats are found once inside.
  const features = [
    { icon: BookOpen, label: 'welcome.feature1Label' },
    { icon: PencilLine, label: 'welcome.feature2Label' },
    { icon: Cloud, label: 'welcome.feature4Label' },
  ] as const;

  const headline = $derived(t('welcome.headline'));
  const endsInDot = $derived(headline.endsWith('.'));
</script>

<section class="flex min-w-0 flex-col items-start" aria-labelledby="welcome-headline">
  <img
    src="./nexo-horizontal-light.svg"
    alt="NEXO"
    draggable="false"
    class="welcome-lockup w-auto"
    data-welcome-solid
  />
  <p class="welcome-eyebrow m-0 font-medium uppercase max-[899px]:hidden" data-welcome-solid>
    {t('welcome.eyebrow')}
  </p>
  <h1
    id="welcome-headline"
    class="welcome-headline m-0 font-semibold min-[900px]:whitespace-pre-line"
    data-welcome-solid
  >
    {endsInDot ? headline.slice(0, -1) : headline}{#if endsInDot}<span
        class="text-(--welcome-orange)">.</span
      >{/if}
  </h1>
  <p class="welcome-subtitle m-0 max-[899px]:hidden" data-welcome-solid>
    {t('welcome.subtitle')}
  </p>
  <ul class="welcome-features m-0 grid list-none p-0 max-[899px]:hidden">
    {#each features as feature (feature.label)}
      {@const FeatureIcon = feature.icon}
      <li class="welcome-feature flex w-fit items-center" data-welcome-solid>
        <span
          class="welcome-feature-icon flex shrink-0 items-center justify-center"
          aria-hidden="true"
        >
          <FeatureIcon strokeWidth={1.8} />
        </span>
        <span class="welcome-feature-label font-medium">{t(feature.label)}</span>
      </li>
    {/each}
  </ul>
</section>
