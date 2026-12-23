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
    class="relative isolate flex w-full shrink-0 items-center gap-3 overflow-hidden border-t border-(--audiobook-glass-border) bg-(--audiobook-glass) px-3 py-2 backdrop-blur-2xl md:px-4"
    style="--audiobook-accent: var(--color-brand); --audiobook-accent-ink: var(--color-brand-on);"
  >
    {#if player.coverUrl}
      <img
        src={player.coverUrl}
        alt=""
        aria-hidden="true"
        data-testid="audiobook-mini-backdrop"
        class="pointer-events-none absolute inset-0 -z-10 h-full w-full scale-150 object-cover opacity-25 blur-2xl saturate-150"
      />
      <div
        aria-hidden="true"
        class="pointer-events-none absolute inset-0 -z-10"
        style="background: linear-gradient(90deg, var(--audiobook-glass-strong) 0%, var(--audiobook-glass) 62%, transparent 100%);"
      ></div>
    {/if}

    <button
      type="button"
      data-testid="audiobook-mini-open"
      onclick={onOpen}
      aria-label={t('audiobook.player.miniOpen')}
      class="group relative flex min-w-0 flex-1 cursor-pointer items-center gap-3 rounded-(--radius-md) px-1.5 py-1 text-left transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
    >
      {#if player.coverUrl}
        <img
          src={player.coverUrl}
          alt=""
          data-testid="audiobook-mini-cover"
          class="size-11 shrink-0 rounded-xl border border-white/15 object-cover transition-transform duration-300 group-hover:scale-[1.03]"
          style="box-shadow: var(--audiobook-cover-shadow);"
        />
      {:else}
        <span
          class="flex size-11 shrink-0 items-center justify-center rounded-xl border border-(--audiobook-glass-border) bg-(--audiobook-tile) text-(--color-primary)"
        >
          <Headphones size={18} strokeWidth={1.8} aria-hidden="true" />
        </span>
      {/if}
      <span class="min-w-0 flex-1">
        <span
          class="block truncate font-serif text-sm font-semibold text-(--color-primary)"
          style="font-family: var(--font-serif)"
        >
          {player.title}
        </span>
        <span class="mt-0.5 block truncate text-xs text-(--color-text-muted)">
          {currentChapterTitle}
        </span>
      </span>
    </button>

    <div class="relative flex shrink-0 items-center gap-1">
      <button
        type="button"
        data-testid="audiobook-mini-skip-back"
        onclick={() => player.skipBack15s()}
        aria-label={t('audiobook.player.skipBack15')}
        class="inline-flex size-9 cursor-pointer items-center justify-center rounded-full text-(--color-primary) transition-all hover:scale-105 hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
      >
        <RotateCcw size={15} strokeWidth={2} aria-hidden="true" />
      </button>
      <button
        type="button"
        data-testid="audiobook-mini-toggle"
        onclick={() => void player.togglePlayPause()}
        aria-label={player.isPlaying ? t('audiobook.player.pause') : t('audiobook.player.play')}
        class="inline-flex size-9 cursor-pointer items-center justify-center rounded-full bg-(--color-brand) text-(--color-brand-on) transition-transform hover:scale-[1.06] focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-background) focus-visible:outline-none"
      >
        {#if player.isPlaying}
          <Pause size={15} strokeWidth={2.2} aria-hidden="true" />
        {:else}
          <Play size={15} strokeWidth={2.2} class="translate-x-px" aria-hidden="true" />
        {/if}
      </button>
      <button
        type="button"
        data-testid="audiobook-mini-close"
        onclick={() => player.closePlayer()}
        aria-label={t('audiobook.player.close')}
        class="inline-flex size-9 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none"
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
      class="absolute inset-x-0 bottom-0 z-10 h-1 bg-(--color-border)/45"
    >
      <div
        data-testid="audiobook-mini-progress-fill"
        class="h-full rounded-r-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) transition-[width] duration-300"
        style={`width: ${progressPercent}%`}
      ></div>
    </div>
  </section>
{/if}
