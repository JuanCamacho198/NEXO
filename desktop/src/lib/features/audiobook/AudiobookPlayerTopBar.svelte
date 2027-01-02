<script lang="ts">
  import ArrowLeft from 'lucide-svelte/icons/arrow-left';
  import Columns2 from 'lucide-svelte/icons/columns-2';
  import Headphones from 'lucide-svelte/icons/headphones';
  import Maximize2 from 'lucide-svelte/icons/maximize-2';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;
  type PlayerLayout = 'audio' | 'split' | 'fullscreen';

  const layoutOptions: readonly { value: PlayerLayout; labelKey: MessageKey }[] = [
    { value: 'audio', labelKey: 'audiobook.player.layout.audio' },
    { value: 'split', labelKey: 'audiobook.player.layout.split' },
    { value: 'fullscreen', labelKey: 'audiobook.player.layout.fullscreen' },
  ];

  let {
    t,
    onBack,
    layoutMode,
    onSelectLayout,
  }: {
    t: Translate;
    onBack: () => void;
    layoutMode: PlayerLayout;
    onSelectLayout: (layout: PlayerLayout) => void;
  } = $props();
</script>

<header class="grid shrink-0 grid-cols-[1fr_auto_1fr] items-center gap-3 px-4 py-4 sm:px-6">
  <div class="justify-self-start">
    <button
      type="button"
      onclick={onBack}
      data-testid="audiobook-player-back"
      aria-label={t('audiobook.player.back')}
      class="inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-2.5 py-2 text-xs font-medium text-(--color-primary) backdrop-blur-xl transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
    >
      <ArrowLeft size={16} strokeWidth={2} aria-hidden="true" />
      <span class="hidden sm:inline">{t('audiobook.player.back')}</span>
    </button>
  </div>

  <p
    class="m-0 text-center text-xs font-semibold tracking-[0.14em] text-(--color-secondary) uppercase"
  >
    {t('audiobook.player.nowPlaying')}
  </p>

  <div class="justify-self-end">
    <div
      role="group"
      aria-label={t('audiobook.player.layoutToggle')}
      class="inline-flex items-center gap-0.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-glass) p-1 backdrop-blur-xl"
    >
      {#each layoutOptions as option (option.value)}
        <button
          type="button"
          aria-pressed={layoutMode === option.value}
          data-testid={`audiobook-player-layout-${option.value}`}
          onclick={() => onSelectLayout(option.value)}
          class="inline-flex cursor-pointer items-center gap-1.5 rounded-full border px-2.5 py-1 text-xs font-medium whitespace-nowrap transition-[background-color,border-color,color,box-shadow] duration-150 focus-visible:outline-none {layoutMode ===
          option.value
            ? 'border-white/15 bg-white/12 text-(--color-primary) shadow-xs'
            : 'border-transparent text-(--color-secondary) hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary)'}"
        >
          {#if option.value === 'audio'}
            <Headphones size={13} strokeWidth={2} aria-hidden="true" />
          {:else if option.value === 'split'}
            <Columns2 size={13} strokeWidth={2} aria-hidden="true" />
          {:else}
            <Maximize2 size={13} strokeWidth={2} aria-hidden="true" />
          {/if}
          <span>{t(option.labelKey)}</span>
        </button>
      {/each}
    </div>
  </div>
</header>
