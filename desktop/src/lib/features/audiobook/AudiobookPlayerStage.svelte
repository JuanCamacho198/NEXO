<script lang="ts">
  import Check from 'lucide-svelte/icons/check';
  import Download from 'lucide-svelte/icons/download';
  import Headphones from 'lucide-svelte/icons/headphones';
  import Pause from 'lucide-svelte/icons/pause';
  import Play from 'lucide-svelte/icons/play';
  import RotateCcw from 'lucide-svelte/icons/rotate-ccw';
  import RotateCw from 'lucide-svelte/icons/rotate-cw';
  import SkipBack from 'lucide-svelte/icons/skip-back';
  import SkipForward from 'lucide-svelte/icons/skip-forward';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import Wifi from 'lucide-svelte/icons/wifi';
  import SafeCover from '$lib/features/library/components/SafeCover.svelte';
  import CoverLightboxModal from '$lib/shared/ui/books/CoverLightboxModal.svelte';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type { ReaderBook } from '$lib/shared/types';
  import { formatTrackDuration } from '$lib/shared/books/audiobookFormat';
  import AudioBookWaveform from './AudiobookWaveform.svelte';
  import AudioBookQuickActions from './AudiobookQuickActions.svelte';
  import type {
    AudiobookPlaybackRate,
    AudiobookPlayerStore,
    SleepTimerMode,
  } from './audiobookPlayerStore.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    book,
    t,
    player,
    isLoaded,
    loading,
    errorMessage,
    currentChapterTitle,
    narratorLabel,
    compact = false,
    chapterBookmarkCount = 0,
    bookmarkJustSaved = false,
    onOpenChapters,
    onSetSleepTimer,
    onSetPlaybackRate,
    onAddBookmark,
    onDownloadOffline,
    onRemoveOfflineAudio = undefined,
  }: {
    book: ReaderBook;
    t: Translate;
    player: AudiobookPlayerStore;
    isLoaded: boolean;
    loading: boolean;
    errorMessage: string | null;
    currentChapterTitle: string;
    narratorLabel: string;
    compact?: boolean;
    chapterBookmarkCount?: number;
    bookmarkJustSaved?: boolean;
    onOpenChapters: () => void;
    onSetSleepTimer: (mode: SleepTimerMode, minutes?: number) => void;
    onSetPlaybackRate: (rate: AudiobookPlaybackRate) => void;
    onAddBookmark: () => void;
    onDownloadOffline: () => void;
    onRemoveOfflineAudio?: () => void;
  } = $props();

  const currentTrack = $derived(player.currentTrack);
  const trackDurationMs = $derived(Math.max(0, player.durationMs || currentTrack?.durationMs || 0));
  const totalDurationMs = $derived(Math.max(0, player.totalDurationMs));
  const progressPercent = $derived(
    totalDurationMs > 0
      ? Math.min(100, Math.round((player.totalElapsedMs / totalDurationMs) * 100))
      : 0,
  );
  const elapsedLabel = $derived(formatTrackDuration(player.positionMs));
  const remainingLabel = $derived(
    `-${formatTrackDuration(Math.max(0, trackDurationMs - player.positionMs))}`,
  );
  const coverPath = $derived((book.coverPath ?? '').trim());
  const hasCover = $derived(coverPath.length > 0);
  let coverLightboxOpen = $state(false);

  function onScrubInput(event: Event): void {
    const ms = Number((event.currentTarget as HTMLInputElement).value);
    player.seekTo(player.currentTrackIndex, ms);
  }

  function handleTogglePlayPause(): void {
    if (player.isPlaying) {
      void player.togglePlayPause();
      playUiSound('pause');
    } else {
      playUiSound('play');
      void player.togglePlayPause();
    }
  }
</script>

<div class="flex w-full flex-col items-center gap-5 text-center {compact ? '' : 'sm:gap-6'}">
  <div
    data-testid="audiobook-player-cover"
    class="relative aspect-2/3 shrink-0 overflow-hidden rounded-[1.6rem] border border-white/15 bg-(--color-surface-subtle) {compact
      ? 'w-36 sm:w-40 lg:w-44'
      : 'w-44 sm:w-52'}"
    style="box-shadow: var(--audiobook-cover-shadow)"
  >
    {#if hasCover}
      <div aria-hidden="true" class="pointer-events-none absolute inset-0 overflow-hidden">
        <SafeCover
          path={coverPath}
          alt=""
          className="h-full w-full scale-115 object-cover opacity-45 blur-xl saturate-125"
        />
        <div class="absolute inset-0 bg-black/20"></div>
      </div>
      <button
        type="button"
        onclick={() => (coverLightboxOpen = true)}
        aria-label={t('cover.lightbox.open', { title: book.title })}
        data-testid="audiobook-player-cover-button"
        class="relative z-10 block h-full w-full cursor-zoom-in border-0 bg-transparent p-0 focus-visible:ring-2 focus-visible:ring-(--audiobook-accent) focus-visible:outline-none focus-visible:ring-inset"
      >
        <SafeCover
          path={coverPath}
          alt={t('audiobook.player.coverAlt', { title: book.title })}
          className="h-full w-full object-contain"
        >
          {#snippet fallback()}
            <div
              class="flex h-full w-full items-center justify-center bg-linear-to-br from-(--color-brand-soft) via-(--audiobook-tile) to-transparent"
            >
              <Headphones
                size={compact ? 32 : 40}
                strokeWidth={1.6}
                class="text-(--color-brand-text)"
                aria-hidden="true"
              />
            </div>
          {/snippet}
        </SafeCover>
      </button>
    {:else}
      <div
        class="flex h-full w-full items-center justify-center bg-linear-to-br from-(--color-brand-soft) via-(--audiobook-tile) to-transparent"
      >
        <Headphones
          size={compact ? 32 : 40}
          strokeWidth={1.6}
          class="text-(--color-brand-text)"
          aria-hidden="true"
        />
      </div>
    {/if}
    <div
      class="pointer-events-none absolute inset-0 z-20 rounded-[inherit] ring-1 ring-white/10 ring-inset"
    ></div>
  </div>

  <div class="min-w-0 max-w-xl">
    <h1
      id="audiobook-player-heading"
      class="m-0 font-serif {compact
        ? 'text-2xl'
        : 'text-3xl'} leading-tight font-semibold tracking-[-0.02em] text-(--color-primary)"
      style="font-family: var(--font-serif)"
    >
      {book.title}
    </h1>
    <p class="mt-1.5 text-sm font-medium text-(--color-secondary)">
      {book.author || t('app.unknownAuthor')}
    </p>
    {#if narratorLabel}
      <p
        data-testid="audiobook-player-narrator"
        class="mt-1 flex items-center justify-center gap-1.5 text-xs text-(--color-text-muted)"
      >
        <Headphones size={13} strokeWidth={1.9} aria-hidden="true" />
        <span class="min-w-0 truncate">{narratorLabel}</span>
      </p>
    {/if}
    {#if isLoaded && currentChapterTitle}
      <p
        data-testid="audiobook-player-current-chapter"
        class="mt-3 inline-flex max-w-full items-center gap-2 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 py-1 text-xs font-medium text-(--color-secondary) backdrop-blur-md"
      >
        <span class="size-1.5 shrink-0 rounded-full bg-(--audiobook-accent)"></span>
        <span class="min-w-0 truncate">{currentChapterTitle}</span>
      </p>
    {/if}
  </div>

  {#if loading}
    <p role="status" class="text-sm text-(--color-text-muted)">
      {t('audiobook.player.loading')}
    </p>
  {:else if errorMessage}
    <p
      role="alert"
      class="rounded-xl border border-(--color-danger)/30 bg-(--audiobook-tile) px-4 py-3 text-sm text-(--color-danger)"
    >
      {errorMessage}
    </p>
  {:else if isLoaded}
    <div class="w-full max-w-xl">
      <AudioBookWaveform
        positionMs={player.positionMs}
        durationMs={trackDurationMs}
        {progressPercent}
        {elapsedLabel}
        {remainingLabel}
        isPlaying={player.isPlaying}
        sampleLevels={(barCount) => player.sampleAudioLevels(barCount)}
        {t}
        onScrub={onScrubInput}
      />
    </div>

    <div class="flex items-center justify-center gap-2 sm:gap-3">
      <button
        type="button"
        onclick={() => player.previousChapter()}
        aria-label={t('audiobook.player.previousChapter')}
        data-testid="audiobook-player-prev-chapter"
        class="hover-scale-sm inline-flex size-10 cursor-pointer items-center justify-center rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) text-(--color-primary) transition-[transform,background-color] duration-150 ease-(--ease-out) hover:bg-(--audiobook-tile-hover) active:scale-[0.97] focus-visible:outline-none"
      >
        <SkipBack size={17} strokeWidth={2} aria-hidden="true" />
      </button>
      <button
        type="button"
        onclick={() => player.skipBack()}
        aria-label={t('audiobook.player.skipBackSeconds', { seconds: player.skipBackSeconds })}
        data-testid="audiobook-player-skip-back"
        class="hover-scale-xs inline-flex h-11 cursor-pointer items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 text-xs font-medium text-(--color-primary) transition-[transform,background-color] duration-150 ease-(--ease-out) hover:bg-(--audiobook-tile-hover) active:scale-[0.97] focus-visible:outline-none"
      >
        <RotateCcw size={16} strokeWidth={2} aria-hidden="true" />
        <span class="tabular-nums">-{player.skipBackSeconds}s</span>
      </button>
      <button
        type="button"
        onclick={handleTogglePlayPause}
        aria-label={player.isPlaying ? t('audiobook.player.pause') : t('audiobook.player.play')}
        data-testid="audiobook-player-toggle"
        class="hover-scale-sm relative inline-flex size-16 cursor-pointer items-center justify-center rounded-full bg-(--audiobook-accent) text-(--audiobook-accent-ink) transition-transform duration-150 ease-(--ease-out) active:scale-95 focus-visible:ring-2 focus-visible:ring-(--audiobook-accent) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-background) focus-visible:outline-none sm:size-17"
        style="box-shadow: 0 18px 40px -14px var(--audiobook-accent-glow);"
      >
        <span class="relative inline-flex size-7 items-center justify-center" aria-hidden="true">
          <span
            class="play-pause-glyph {player.isPlaying ? 'play-pause-visible' : 'play-pause-hidden'}"
          >
            <Pause size={25} strokeWidth={2.2} aria-hidden="true" />
          </span>
          <span
            class="play-pause-glyph {player.isPlaying ? 'play-pause-hidden' : 'play-pause-visible'}"
          >
            <Play size={25} strokeWidth={2.2} class="translate-x-0.5" aria-hidden="true" />
          </span>
        </span>
      </button>
      <button
        type="button"
        onclick={() => player.skipForward()}
        aria-label={t('audiobook.player.skipForwardSeconds', {
          seconds: player.skipForwardSeconds,
        })}
        data-testid="audiobook-player-skip-forward"
        class="hover-scale-xs inline-flex h-11 cursor-pointer items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 text-xs font-medium text-(--color-primary) transition-[transform,background-color] duration-150 ease-(--ease-out) hover:bg-(--audiobook-tile-hover) active:scale-[0.97] focus-visible:outline-none"
      >
        <RotateCw size={16} strokeWidth={2} aria-hidden="true" />
        <span class="tabular-nums">+{player.skipForwardSeconds}s</span>
      </button>
      <button
        type="button"
        onclick={() => player.nextChapter()}
        aria-label={t('audiobook.player.nextChapter')}
        data-testid="audiobook-player-next-chapter"
        class="hover-scale-sm inline-flex size-10 cursor-pointer items-center justify-center rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) text-(--color-primary) transition-[transform,background-color] duration-150 ease-(--ease-out) hover:bg-(--audiobook-tile-hover) active:scale-[0.97] focus-visible:outline-none"
      >
        <SkipForward size={17} strokeWidth={2} aria-hidden="true" />
      </button>
    </div>

    <div class="w-full max-w-xl">
      <AudioBookQuickActions
        {t}
        playbackRate={player.playbackRate}
        sleepTimerMode={player.sleepTimerMode}
        sleepTimerMinutes={player.sleepTimerMinutes}
        sleepTimerRemainingMs={player.sleepTimerRemainingMs}
        skipSilence={player.skipSilence}
        volumeBoost={player.volumeBoost}
        effectsRequireOffline={player.effectsRequireOffline}
        skipBackSeconds={player.skipBackSeconds}
        skipForwardSeconds={player.skipForwardSeconds}
        {chapterBookmarkCount}
        {bookmarkJustSaved}
        {onOpenChapters}
        {onSetSleepTimer}
        {onSetPlaybackRate}
        onToggleSkipSilence={() => player.toggleSkipSilence()}
        onCycleVolumeBoost={() => player.cycleVolumeBoost()}
        onSetSkipBackSeconds={(seconds) => player.setSkipBackSeconds(seconds)}
        onSetSkipForwardSeconds={(seconds) => player.setSkipForwardSeconds(seconds)}
        {onAddBookmark}
      />
    </div>

    <div
      class="flex min-h-5 flex-wrap items-center justify-center gap-2 text-xs"
      data-testid="audiobook-player-offline-status"
    >
      {#if player.isDownloadingOffline}
        <span
          data-testid="audiobook-player-offline-downloading"
          class="inline-flex items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-2.5 py-1 text-(--color-secondary) backdrop-blur-md"
        >
          <Download size={13} strokeWidth={2} aria-hidden="true" />
          {t('audiobook.player.downloadingOffline')}
        </span>
      {:else if player.isFullyOffline}
        <span
          data-testid="audiobook-player-offline-ready"
          class="inline-flex items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-2.5 py-1 text-(--color-secondary) backdrop-blur-md"
        >
          <Check size={13} strokeWidth={2.2} aria-hidden="true" />
          {t('audiobook.player.offlineReady')}
        </span>
      {:else if player.missingOfflineCount > 0}
        <span
          data-testid="audiobook-player-streaming"
          class="inline-flex items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-2.5 py-1 text-(--color-secondary) backdrop-blur-md"
        >
          <Wifi size={13} strokeWidth={2} aria-hidden="true" />
          {t('audiobook.player.streaming')}
        </span>
        <button
          type="button"
          onclick={onDownloadOffline}
          data-testid="audiobook-player-download-offline"
          class="hover-scale-xs inline-flex cursor-pointer items-center gap-1.5 rounded-full bg-(--audiobook-accent) px-3 py-1 text-xs font-semibold text-(--audiobook-accent-ink) transition-transform duration-150 ease-(--ease-out) active:scale-[0.97] focus-visible:outline-none"
        >
          <Download size={13} strokeWidth={2.2} aria-hidden="true" />
          {t('audiobook.player.downloadOffline')}
        </button>
      {/if}
      {#if !player.isDownloadingOffline && player.hasRemovableOfflineAudio && onRemoveOfflineAudio}
        <button
          type="button"
          onclick={onRemoveOfflineAudio}
          disabled={player.isRemovingOfflineAudio}
          data-testid="audiobook-player-remove-offline"
          class="inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-2.5 py-1 text-xs font-medium text-(--color-secondary) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none disabled:cursor-not-allowed disabled:opacity-60"
        >
          <Trash2 size={12} strokeWidth={2} aria-hidden="true" />
          {t('audiobook.player.removeOfflineKeepStreaming')}
        </button>
      {/if}
      {#if player.offlineDownloadError}
        <span role="alert" class="text-(--color-danger)">
          {t('audiobook.player.downloadOfflineFailed')}
        </span>
      {/if}
    </div>
  {/if}
</div>

<CoverLightboxModal
  bind:open={coverLightboxOpen}
  coverPath={book.coverPath}
  title={book.title}
  {t}
/>

<style>
  .play-pause-glyph {
    position: absolute;
    inset: 0;
    display: inline-flex;
    align-items: center;
    justify-content: center;
    transition:
      opacity 160ms var(--ease-out),
      transform 160ms var(--ease-out),
      filter 160ms var(--ease-out);
  }

  .play-pause-visible {
    opacity: 1;
    transform: scale(1);
    filter: blur(0);
  }

  .play-pause-hidden {
    opacity: 0;
    transform: scale(0.84);
    filter: blur(2px);
    pointer-events: none;
  }

  @media (hover: hover) and (pointer: fine) {
    .hover-scale-sm:hover {
      transform: scale(1.04);
    }

    .hover-scale-xs:hover {
      transform: scale(1.03);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .play-pause-glyph {
      transition: none;
      filter: none;
    }
  }
</style>
