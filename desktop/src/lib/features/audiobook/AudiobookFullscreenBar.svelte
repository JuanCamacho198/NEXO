<script lang="ts">
  import Minimize2 from 'lucide-svelte/icons/minimize-2';
  import Pause from 'lucide-svelte/icons/pause';
  import Play from 'lucide-svelte/icons/play';
  import RotateCcw from 'lucide-svelte/icons/rotate-ccw';
  import RotateCw from 'lucide-svelte/icons/rotate-cw';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type { AudiobookPlayerStore } from './audiobookPlayerStore.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    t,
    player,
    chapterTitle,
    bookTitle,
    onExit,
  }: {
    t: Translate;
    player: AudiobookPlayerStore;
    chapterTitle: string;
    bookTitle: string;
    onExit: () => void;
  } = $props();
</script>

<div class="pointer-events-none absolute inset-x-0 bottom-4 z-30 flex justify-center px-4">
  <div
    data-testid="audiobook-player-fullscreen-bar"
    class="pointer-events-auto flex w-full max-w-3xl items-center gap-2 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-glass-strong) px-3 py-2 backdrop-blur-2xl sm:gap-3 sm:px-4"
    style="box-shadow: var(--shadow-panel);"
  >
    <div class="flex shrink-0 items-center gap-1">
      <button
        type="button"
        onclick={() => player.skipBack15s()}
        data-testid="audiobook-player-fullscreen-skip-back"
        aria-label={t('audiobook.player.skipBack15')}
        class="inline-flex size-9 cursor-pointer items-center justify-center rounded-full text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
      >
        <RotateCcw size={16} strokeWidth={2} aria-hidden="true" />
      </button>
      <button
        type="button"
        onclick={() => void player.togglePlayPause()}
        data-testid="audiobook-player-fullscreen-toggle"
        aria-label={player.isPlaying ? t('audiobook.player.pause') : t('audiobook.player.play')}
        class="inline-flex size-11 cursor-pointer items-center justify-center rounded-full bg-(--audiobook-accent) text-(--audiobook-accent-ink) transition-transform hover:scale-[1.04] focus-visible:outline-none"
      >
        {#if player.isPlaying}
          <Pause size={18} strokeWidth={2.2} aria-hidden="true" />
        {:else}
          <Play size={18} strokeWidth={2.2} class="translate-x-0.5" aria-hidden="true" />
        {/if}
      </button>
      <button
        type="button"
        onclick={() => player.skipForward30s()}
        data-testid="audiobook-player-fullscreen-skip-forward"
        aria-label={t('audiobook.player.skipForward30')}
        class="inline-flex size-9 cursor-pointer items-center justify-center rounded-full text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
      >
        <RotateCw size={16} strokeWidth={2} aria-hidden="true" />
      </button>
    </div>

    <div class="min-w-0 flex-1 px-1">
      <p class="m-0 truncate text-sm font-medium text-(--color-primary)">{chapterTitle}</p>
      <p class="m-0 truncate text-xs text-(--color-text-muted)">{bookTitle}</p>
    </div>

    <button
      type="button"
      onclick={onExit}
      data-testid="audiobook-player-exit-fullscreen"
      aria-label={t('audiobook.player.exitFullscreen')}
      class="inline-flex size-9 shrink-0 cursor-pointer items-center justify-center rounded-full text-(--color-secondary) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none"
    >
      <Minimize2 size={16} strokeWidth={2} aria-hidden="true" />
    </button>
  </div>
</div>
