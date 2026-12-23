<script lang="ts">
  import ArrowLeft from 'lucide-svelte/icons/arrow-left';
  import Headphones from 'lucide-svelte/icons/headphones';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import SafeCover from '$lib/features/library/components/SafeCover.svelte';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type { ReaderBook } from '$lib/shared/types';
  import { getAudiobookTracks, type AudiobookTrackDto } from '$lib/shared/api/audiobookApi';
  import {
    audiobookBadgeKey,
    formatFileSize,
    formatTrackDuration,
  } from '$lib/shared/books/audiobookFormat';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    book,
    t,
    onBack,
    loadTracks = getAudiobookTracks,
  }: {
    book: ReaderBook | null;
    t: Translate;
    onBack: () => void;
    loadTracks?: (bookId: string) => Promise<AudiobookTrackDto[]>;
  } = $props();

  let tracks = $state<AudiobookTrackDto[]>([]);
  let tracksStatus = $state<'idle' | 'loading' | 'loaded' | 'error'>('idle');

  $effect(() => {
    const bookId = book?.id ?? null;
    if (bookId === null) {
      tracks = [];
      tracksStatus = 'idle';
      return;
    }
    let cancelled = false;
    tracks = [];
    tracksStatus = 'loading';
    void loadTracks(bookId)
      .then((loaded) => {
        if (cancelled) return;
        tracks = loaded;
        tracksStatus = 'loaded';
      })
      .catch(() => {
        if (cancelled) return;
        tracksStatus = 'error';
      });
    return () => {
      cancelled = true;
    };
  });

  const totalDurationMs = $derived(
    tracks.reduce((total, track) => total + Math.max(0, track.durationMs), 0),
  );
  const totalSizeBytes = $derived(
    tracks.reduce((total, track) => total + Math.max(0, track.byteSize), 0),
  );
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
    <div class="flex flex-col gap-6 sm:flex-row sm:items-start">
      <div
        class="aspect-2/3 w-40 shrink-0 overflow-hidden rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) shadow-[0_18px_36px_-16px_rgba(0,0,0,0.7)]"
      >
        <SafeCover
          path={book.coverPath ?? ''}
          alt={`Cover for ${book.title}`}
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
        <p class="m-0 text-xs font-semibold tracking-[0.12em] text-(--color-text-muted) uppercase">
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
        <p
          data-testid="audiobook-player-badge"
          class="mt-3 inline-flex items-center gap-1.5 rounded-full border border-(--color-edge) px-2.5 py-0.5 text-xs font-medium text-(--color-brand-text)"
        >
          <Headphones size={14} strokeWidth={1.8} aria-hidden="true" />
          {t(audiobookBadgeKey(book.chapterCount), { count: book.chapterCount ?? tracks.length })}
        </p>
        {#if tracksStatus === 'loaded' && tracks.length > 0}
          <p class="mt-2 text-xs text-(--color-text-muted) tabular-nums">
            {formatTrackDuration(totalDurationMs)} · {formatFileSize(totalSizeBytes)}
          </p>
        {/if}
        <p class="mt-4 text-sm text-(--color-text-muted)">{t('audiobook.player.placeholder')}</p>
      </div>
    </div>

    <div class="rounded-(--radius-lg) border border-(--color-edge) bg-(--color-home-card) p-4">
      <h2 class="m-0 text-lg font-bold tracking-[-0.01em] text-(--color-primary)">
        {t('audiobook.player.chapters')}
      </h2>
      {#if tracksStatus === 'loading' || tracksStatus === 'idle'}
        <p role="status" class="mt-3 text-sm text-(--color-text-muted)">
          {t('audiobook.player.loading')}
        </p>
      {:else if tracksStatus === 'error'}
        <p role="alert" class="mt-3 text-sm text-(--color-text-muted)">
          {t('audiobook.player.error')}
        </p>
      {:else if tracks.length === 0}
        <p class="mt-3 text-sm text-(--color-text-muted)">{t('audiobook.player.empty')}</p>
      {:else}
        <ol
          class="m-0 mt-3 flex list-none flex-col gap-1.5 p-0"
          data-testid="audiobook-player-chapters"
        >
          {#each tracks as track (track.id)}
            <li
              class="flex items-baseline justify-between gap-3 rounded-(--radius-sm) px-2 py-1.5 text-sm"
            >
              <span class="min-w-0 truncate text-(--color-primary)">
                <span class="mr-2 tabular-nums text-(--color-text-muted)"
                  >{track.trackIndex + 1}.</span
                >
                {track.title}
              </span>
              <span class="shrink-0 text-xs tabular-nums text-(--color-text-muted)">
                {formatTrackDuration(track.durationMs)}
              </span>
            </li>
          {/each}
        </ol>
      {/if}
    </div>
  {/if}
</section>
