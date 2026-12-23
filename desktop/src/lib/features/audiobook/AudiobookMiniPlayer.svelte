<script lang="ts">
  import Headphones from 'lucide-svelte/icons/headphones';
  import Pause from 'lucide-svelte/icons/pause';
  import Play from 'lucide-svelte/icons/play';
  import RotateCcw from 'lucide-svelte/icons/rotate-ccw';
  import X from 'lucide-svelte/icons/x';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import { audiobookPlayerStore, type AudiobookPlayerStore } from './audiobookPlayerStore.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    t,
    onOpen,
    player = audiobookPlayerStore,
  }: {
    t: Translate;
    onOpen: () => void;
    player?: AudiobookPlayerStore;
  } = $props();

  const currentTrack = $derived(player.currentTrack);
  const currentChapterTitle = $derived(currentTrack?.title ?? '');
  const totalDurationMs = $derived(Math.max(0, player.totalDurationMs));
  const progressPercent = $derived(
    totalDurationMs > 0
      ? Math.min(100, Math.max(0, (player.totalElapsedMs / totalDurationMs) * 100))
      : 0,
  );
</script>

{#if player.bookId !== null}
  <section
    data-testid="audiobook-mini-player"
    aria-label={t('audiobook.player.title')}
    class="relative flex w-full shrink-0 items-center gap-3 border-t border-(--color-edge) bg-(--color-home-card) px-3 py-2 md:px-4"
  >
    <button
      type="button"
      data-testid="audiobook-mini-open"
      onclick={onOpen}
      aria-label={t('audiobook.player.miniOpen')}
      class="flex min-w-0 flex-1 cursor-pointer items-center gap-3 rounded-(--radius-md) px-1 py-0.5 text-left transition-colors hover:bg-(--color-surface-hover) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
    >
      {#if player.coverUrl}
        <img
          src={player.coverUrl}
          alt=""
          class="size-10 shrink-0 rounded-(--radius-sm) border border-(--color-edge) object-cover"
        />
      {:else}
        <span
          class="flex size-10 shrink-0 items-center justify-center rounded-(--radius-sm) border border-(--color-edge) bg-(--color-surface-subtle) text-(--color-brand-text)"
        >
          <Headphones size={18} strokeWidth={1.8} aria-hidden="true" />
        </span>
      {/if}
      <span class="min-w-0 flex-1">
        <span class="block truncate text-sm font-semibold text-(--color-primary)">
          {player.title}
        </span>
        <span class="block truncate text-xs text-(--color-text-muted)">
          {currentChapterTitle}
        </span>
      </span>
    </button>

    <div class="flex shrink-0 items-center gap-1">
      <button
        type="button"
        data-testid="audiobook-mini-skip-back"
        onclick={() => player.skipBack15s()}
        aria-label={t('audiobook.player.skipBack15')}
        class="inline-flex size-9 cursor-pointer items-center justify-center rounded-full text-(--color-primary) transition-colors hover:bg-(--color-surface-hover) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
      >
        <RotateCcw size={15} strokeWidth={2} aria-hidden="true" />
      </button>
      <button
        type="button"
        data-testid="audiobook-mini-toggle"
        onclick={() => void player.togglePlayPause()}
        aria-label={player.isPlaying ? t('audiobook.player.pause') : t('audiobook.player.play')}
        class="inline-flex size-9 cursor-pointer items-center justify-center rounded-full bg-(--color-brand) text-(--color-brand-on) transition-transform hover:scale-[1.04] focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-background) focus-visible:outline-none"
      >
        {#if player.isPlaying}
          <Pause size={15} strokeWidth={2.2} aria-hidden="true" />
        {:else}
          <Play size={15} strokeWidth={2.2} aria-hidden="true" />
        {/if}
      </button>
      <button
        type="button"
        data-testid="audiobook-mini-close"
        onclick={() => player.closePlayer()}
        aria-label={t('audiobook.player.close')}
        class="inline-flex size-9 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--color-surface-hover) hover:text-(--color-primary) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
      >
        <X size={16} strokeWidth={2} aria-hidden="true" />
      </button>
    </div>

    <div
      role="progressbar"
      aria-label={t('audiobook.player.miniProgress', { percent: Math.round(progressPercent) })}
      aria-valuemin="0"
      aria-valuemax="100"
      aria-valuenow={Math.round(progressPercent)}
      data-testid="audiobook-mini-progress"
      class="absolute inset-x-0 bottom-0 h-1 bg-(--color-border)/40"
    >
      <div
        class="h-full bg-(--color-brand) transition-[width] duration-300"
        style={`width: ${progressPercent}%`}
      ></div>
    </div>
  </section>
{/if}
