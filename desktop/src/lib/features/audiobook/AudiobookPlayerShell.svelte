<script lang="ts">
  import { untrack } from 'svelte';
  import ArrowLeft from 'lucide-svelte/icons/arrow-left';
  import Gauge from 'lucide-svelte/icons/gauge';
  import Headphones from 'lucide-svelte/icons/headphones';
  import ListMusic from 'lucide-svelte/icons/list-music';
  import Pause from 'lucide-svelte/icons/pause';
  import Play from 'lucide-svelte/icons/play';
  import RotateCcw from 'lucide-svelte/icons/rotate-ccw';
  import RotateCw from 'lucide-svelte/icons/rotate-cw';
  import SkipBack from 'lucide-svelte/icons/skip-back';
  import SkipForward from 'lucide-svelte/icons/skip-forward';
  import Timer from 'lucide-svelte/icons/timer';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import SafeCover from '$lib/features/library/components/SafeCover.svelte';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type { ReaderBook } from '$lib/shared/types';
  import { formatTrackDuration } from '$lib/shared/books/audiobookFormat';
  import {
    AUDIOBOOK_PLAYBACK_RATES,
    AUDIOBOOK_SLEEP_TIMER_MINUTES,
    audiobookPlayerStore,
    type AudiobookPlayerStore,
    type AudiobookPlaybackRate,
  } from './audiobookPlayerStore.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    book,
    t,
    onBack,
    player = audiobookPlayerStore,
  }: {
    book: ReaderBook | null;
    t: Translate;
    onBack: () => void;
    player?: AudiobookPlayerStore;
  } = $props();

  let showChapters = $state(true);

  const bookId = $derived(book?.id ?? null);
  const currentTrack = $derived(player.currentTrack);
  const currentChapterTitle = $derived(currentTrack?.title ?? '');
  const isLoaded = $derived(bookId !== null && player.bookId === bookId);
  const loading = $derived(
    bookId !== null && (player.isLoading || (!isLoaded && player.error === null)),
  );
  const errorMessage = $derived(
    player.error === 'empty'
      ? t('audiobook.player.empty')
      : player.error
        ? t('audiobook.player.error')
        : null,
  );
  const totalDurationMs = $derived(Math.max(0, player.totalDurationMs));
  const progressPercent = $derived(
    totalDurationMs > 0
      ? Math.min(100, Math.round((player.totalElapsedMs / totalDurationMs) * 100))
      : 0,
  );
  const trackDurationMs = $derived(Math.max(0, player.durationMs || currentTrack?.durationMs || 0));
  const scrubberMax = $derived(Math.max(1, Math.round(trackDurationMs)));
  const elapsedLabel = $derived(formatTrackDuration(player.positionMs));
  const remainingLabel = $derived(
    `-${formatTrackDuration(Math.max(0, trackDurationMs - player.positionMs))}`,
  );
  const sleepTimerValue = $derived(
    player.sleepTimerMode === 'minutes' && player.sleepTimerMinutes !== null
      ? String(player.sleepTimerMinutes)
      : player.sleepTimerMode === 'end_of_chapter'
        ? 'end_of_chapter'
        : 'off',
  );

  $effect(() => {
    const target = book;
    if (!target) return;
    untrack(() => {
      if (player.bookId !== target.id) {
        void player.openAndPlay(target.id, {
          id: target.id,
          title: target.title,
          author: target.author,
          coverPath: target.coverPath ?? null,
        });
      }
    });
  });

  $effect(() => {
    const onKeydown = (event: KeyboardEvent): void => {
      if (event.ctrlKey || event.metaKey || event.altKey) return;
      const target = event.target as HTMLElement | null;
      if (target) {
        const tag = target.tagName;
        if (
          tag === 'INPUT' ||
          tag === 'TEXTAREA' ||
          tag === 'SELECT' ||
          tag === 'BUTTON' ||
          tag === 'A' ||
          target.isContentEditable
        ) {
          return;
        }
      }
      if (event.key === ' ') {
        event.preventDefault();
        void player.togglePlayPause();
      } else if (event.key === 'ArrowLeft') {
        event.preventDefault();
        player.skipBack15s();
      } else if (event.key === 'ArrowRight') {
        event.preventDefault();
        player.skipForward30s();
      }
    };
    window.addEventListener('keydown', onKeydown);
    return () => window.removeEventListener('keydown', onKeydown);
  });

  function onSpeedChange(event: Event): void {
    const value = Number((event.currentTarget as HTMLSelectElement).value);
    player.setPlaybackRate(value);
  }

  function onSleepTimerChange(event: Event): void {
    const value = (event.currentTarget as HTMLSelectElement).value;
    if (value === 'off') {
      player.setSleepTimer('off');
    } else if (value === 'end_of_chapter') {
      player.setSleepTimer('end_of_chapter');
    } else {
      player.setSleepTimer('minutes', Number(value));
    }
  }

  function onScrubInput(event: Event): void {
    const ms = Number((event.currentTarget as HTMLInputElement).value);
    player.seekTo(player.currentTrackIndex, ms);
  }

  function paceLabel(rate: AudiobookPlaybackRate): string {
    return `${rate}×`;
  }
</script>

<section
  aria-labelledby="audiobook-player-heading"
  data-testid="audiobook-player-shell"
  class="mx-auto flex w-full max-w-5xl flex-col gap-6"
>
  <div class="flex items-center gap-3">
    <Button variant="ghost" size="sm" onclick={onBack} data-testid="audiobook-player-back">
      {#snippet leadingIcon()}
        <ArrowLeft size={16} strokeWidth={2} aria-hidden="true" />
      {/snippet}
      {t('audiobook.player.back')}
    </Button>
  </div>

  {#if book === null}
    <p role="status" class="text-sm text-(--color-text-muted)">{t('audiobook.player.notFound')}</p>
  {:else}
    <div class="grid gap-6 lg:grid-cols-[minmax(0,1fr)_20rem]">
      <div
        class="flex flex-col gap-6 rounded-(--radius-lg) border border-(--color-edge) bg-(--color-home-card) p-5 md:p-6"
      >
        <div class="flex flex-col gap-5 sm:flex-row sm:items-start">
          <div
            class="aspect-2/3 w-36 shrink-0 overflow-hidden rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) shadow-[0_18px_36px_-16px_rgba(0,0,0,0.7)] sm:w-44"
          >
            <SafeCover
              path={book.coverPath ?? ''}
              alt={t('audiobook.player.coverAlt', { title: book.title })}
              className="h-full w-full object-cover"
            >
              {#snippet fallback()}
                <div
                  class="flex h-full w-full items-center justify-center bg-linear-to-br from-(--color-brand-soft) to-transparent"
                >
                  <Headphones
                    size={36}
                    strokeWidth={1.6}
                    class="text-(--color-brand-text)"
                    aria-hidden="true"
                  />
                </div>
              {/snippet}
            </SafeCover>
          </div>

          <div class="min-w-0 flex-1">
            <p
              class="m-0 text-xs font-semibold tracking-[0.12em] text-(--color-text-muted) uppercase"
            >
              {t('audiobook.player.title')}
            </p>
            <h1
              id="audiobook-player-heading"
              class="mt-1 text-2xl leading-tight font-bold tracking-[-0.02em] text-(--color-primary)"
            >
              {book.title}
            </h1>
            <p class="mt-1.5 text-base text-(--color-secondary)">
              {book.author || t('app.unknownAuthor')}
            </p>
            {#if isLoaded && currentChapterTitle}
              <p
                data-testid="audiobook-player-current-chapter"
                class="mt-3 flex items-center gap-2 text-sm font-medium text-(--color-brand-text)"
              >
                <Headphones size={15} strokeWidth={1.9} aria-hidden="true" />
                <span class="min-w-0 truncate">{currentChapterTitle}</span>
              </p>
            {/if}
          </div>
        </div>

        {#if loading}
          <p role="status" class="text-sm text-(--color-text-muted)">
            {t('audiobook.player.loading')}
          </p>
        {:else if errorMessage}
          <p role="alert" class="text-sm text-(--color-danger)">
            {errorMessage}
          </p>
        {:else if isLoaded}
          <div class="flex flex-col gap-2">
            <input
              type="range"
              min="0"
              max={scrubberMax}
              step="1000"
              value={Math.min(Math.round(player.positionMs), scrubberMax)}
              oninput={onScrubInput}
              aria-label={t('audiobook.player.scrubberAria')}
              aria-valuetext={`${elapsedLabel} / ${formatTrackDuration(trackDurationMs)}`}
              data-testid="audiobook-player-scrubber"
              class="h-2 w-full cursor-pointer accent-(--color-brand)"
            />
            <div class="flex items-center justify-between gap-3 text-xs tabular-nums">
              <span data-testid="audiobook-player-elapsed" class="text-(--color-text-muted)">
                {elapsedLabel}
              </span>
              <span
                data-testid="audiobook-player-progress"
                class="font-medium text-(--color-text-muted)"
              >
                {t('audiobook.player.bookProgress', { percent: progressPercent })}
              </span>
              <span data-testid="audiobook-player-remaining" class="text-(--color-text-muted)">
                {remainingLabel}
              </span>
            </div>
          </div>

          <div class="flex items-center justify-center gap-4 py-1">
            <button
              type="button"
              onclick={() => player.previousChapter()}
              aria-label={t('audiobook.player.previousChapter')}
              data-testid="audiobook-player-prev-chapter"
              class="inline-flex size-11 cursor-pointer items-center justify-center rounded-full border border-(--color-edge) text-(--color-primary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
            >
              <SkipBack size={18} strokeWidth={2} aria-hidden="true" />
            </button>
            <button
              type="button"
              onclick={() => player.skipBack15s()}
              aria-label={t('audiobook.player.skipBack15')}
              data-testid="audiobook-player-skip-back"
              class="inline-flex size-11 cursor-pointer items-center justify-center rounded-full border border-(--color-edge) text-(--color-primary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
            >
              <RotateCcw size={18} strokeWidth={2} aria-hidden="true" />
            </button>
            <button
              type="button"
              onclick={() => void player.togglePlayPause()}
              aria-label={player.isPlaying
                ? t('audiobook.player.pause')
                : t('audiobook.player.play')}
              data-testid="audiobook-player-toggle"
              class="inline-flex size-14 cursor-pointer items-center justify-center rounded-full bg-(--color-brand) text-(--color-brand-on) shadow-[0_10px_24px_-12px_var(--color-brand-glow)] transition-transform hover:scale-[1.03] focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-background) focus-visible:outline-none"
            >
              {#if player.isPlaying}
                <Pause size={22} strokeWidth={2.2} aria-hidden="true" />
              {:else}
                <Play size={22} strokeWidth={2.2} aria-hidden="true" />
              {/if}
            </button>
            <button
              type="button"
              onclick={() => player.skipForward30s()}
              aria-label={t('audiobook.player.skipForward30')}
              data-testid="audiobook-player-skip-forward"
              class="inline-flex size-11 cursor-pointer items-center justify-center rounded-full border border-(--color-edge) text-(--color-primary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
            >
              <RotateCw size={18} strokeWidth={2} aria-hidden="true" />
            </button>
            <button
              type="button"
              onclick={() => player.nextChapter()}
              aria-label={t('audiobook.player.nextChapter')}
              data-testid="audiobook-player-next-chapter"
              class="inline-flex size-11 cursor-pointer items-center justify-center rounded-full border border-(--color-edge) text-(--color-primary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
            >
              <SkipForward size={18} strokeWidth={2} aria-hidden="true" />
            </button>
          </div>

          <div class="grid gap-3 sm:grid-cols-2">
            <label
              class="flex items-center gap-2.5 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) px-3 py-2 text-xs text-(--color-text-muted)"
            >
              <Gauge size={15} strokeWidth={1.9} class="shrink-0" aria-hidden="true" />
              <span class="shrink-0 font-medium">{t('audiobook.player.speed')}</span>
              <select
                value={String(player.playbackRate)}
                onchange={onSpeedChange}
                aria-label={t('audiobook.player.speed')}
                data-testid="audiobook-player-speed"
                class="ml-auto min-w-16 cursor-pointer rounded-(--radius-sm) border border-(--color-edge) bg-(--color-home-card) px-2 py-1 text-xs font-medium text-(--color-primary) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
              >
                {#each AUDIOBOOK_PLAYBACK_RATES as rate (rate)}
                  <option value={String(rate)}>{paceLabel(rate)}</option>
                {/each}
              </select>
            </label>

            <label
              class="flex items-center gap-2.5 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) px-3 py-2 text-xs text-(--color-text-muted)"
            >
              <Timer size={15} strokeWidth={1.9} class="shrink-0" aria-hidden="true" />
              <span class="shrink-0 font-medium">{t('audiobook.player.sleepTimer')}</span>
              <select
                value={sleepTimerValue}
                onchange={onSleepTimerChange}
                aria-label={t('audiobook.player.sleepTimer')}
                data-testid="audiobook-player-sleep-timer"
                class="ml-auto min-w-24 cursor-pointer rounded-(--radius-sm) border border-(--color-edge) bg-(--color-home-card) px-2 py-1 text-xs font-medium text-(--color-primary) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
              >
                <option value="off">{t('audiobook.player.sleepOff')}</option>
                {#each AUDIOBOOK_SLEEP_TIMER_MINUTES as minutes (minutes)}
                  <option value={String(minutes)}>
                    {t('audiobook.player.sleepMinutes', { minutes })}
                  </option>
                {/each}
                <option value="end_of_chapter">{t('audiobook.player.endOfChapter')}</option>
              </select>
            </label>
          </div>
        {/if}
      </div>

      <aside
        class="flex flex-col rounded-(--radius-lg) border border-(--color-edge) bg-(--color-home-card) p-4"
      >
        <div class="flex items-center justify-between gap-2">
          <h2 class="m-0 flex items-center gap-2 text-base font-bold text-(--color-primary)">
            <ListMusic size={16} strokeWidth={2} aria-hidden="true" />
            {t('audiobook.player.chapters')}
          </h2>
          <button
            type="button"
            onclick={() => (showChapters = !showChapters)}
            aria-expanded={showChapters}
            aria-label={t('audiobook.player.chapters')}
            data-testid="audiobook-player-chapters-toggle"
            class="cursor-pointer rounded-(--radius-sm) px-2 py-1 text-xs font-medium text-(--color-text-muted) hover:bg-(--color-surface-hover) hover:text-(--color-primary) focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
          >
            {showChapters ? '−' : '+'}
          </button>
        </div>

        {#if loading}
          <p role="status" class="mt-3 text-sm text-(--color-text-muted)">
            {t('audiobook.player.loading')}
          </p>
        {:else if player.tracks.length === 0}
          <p class="mt-3 text-sm text-(--color-text-muted)">{t('audiobook.player.empty')}</p>
        {:else if showChapters}
          <ol
            class="m-0 mt-3 flex max-h-96 list-none flex-col gap-1 overflow-y-auto p-0"
            data-testid="audiobook-player-chapters"
          >
            {#each player.tracks as track, index (track.id)}
              {@const active = index === player.currentTrackIndex}
              <li>
                <button
                  type="button"
                  data-testid={`audiobook-player-chapter-${index}`}
                  aria-current={active ? 'true' : undefined}
                  onclick={() => player.seekTo(index, 0)}
                  class="flex w-full cursor-pointer items-center gap-2 rounded-(--radius-sm) px-2 py-2 text-left text-sm transition-colors focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none {active
                    ? 'bg-(--color-brand-soft) text-(--color-primary)'
                    : 'text-(--color-primary) hover:bg-(--color-surface-hover)'}"
                >
                  <span class="shrink-0 tabular-nums text-(--color-text-muted)">
                    {index + 1}.
                  </span>
                  <span class="min-w-0 flex-1 truncate">{track.title}</span>
                  <span class="shrink-0 text-xs tabular-nums text-(--color-text-muted)">
                    {formatTrackDuration(track.durationMs)}
                  </span>
                </button>
              </li>
            {/each}
          </ol>
        {/if}
      </aside>
    </div>
  {/if}
</section>
