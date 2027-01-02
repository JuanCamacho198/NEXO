<script lang="ts">
  import { onDestroy } from 'svelte';
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import ExternalLink from 'lucide-svelte/icons/external-link';
  import FolderOpen from 'lucide-svelte/icons/folder-open';
  import ImagePlus from 'lucide-svelte/icons/image-plus';
  import SquarePen from 'lucide-svelte/icons/square-pen';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import { revealItemInDir } from '@tauri-apps/plugin-opener';
  import { getWebArticleSourceUrl, openOriginalSourceUrl } from '$lib/shared/books/webArticleMeta';
  import { isAudiobookBook } from '$lib/shared/books/audiobookFormat';
  import { invoke } from '$lib/shared/api/invokeWrapper';
  import BookSynopsis from '$lib/shared/ui/books/BookSynopsis.svelte';
  import CoverLightboxModal from '$lib/shared/ui/books/CoverLightboxModal.svelte';
  import ShelfDetailCollections from './components/ShelfDetailCollections.svelte';
  import ShelfDetailProgress from './components/ShelfDetailProgress.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import StarRating from '$lib/shared/ui/forms/StarRating.svelte';
  import Heart from 'lucide-svelte/icons/heart';
  import { bookUserState } from '$lib/shared/services/BookUserStateService.svelte';
  import { effectiveReadingStatus, type ReadingStatus } from '$lib/shared/books/readingStatus';
  import SafeCover from '$lib/features/library/components/SafeCover.svelte';
  import { hasRealBookCover } from '$lib/shared/services/catalog/openLibraryCoverEnrichment';
  import { getSafeProgressPercentage } from '$lib/shared/stores/HomeState';
  import { FAVORITES_COLLECTION_ID } from '$lib/features/library/utils';
  import {
    formatChapterProgress,
    formatFileSize,
    formatFullDate,
    getLanguageName,
    splitGenres,
  } from './shelfDetailFormat';
  import type { LibraryBookDto } from '$lib/shared/types';
  import type { MessageKey } from '$lib/shared/i18n';
  type Props = {
    open: boolean;
    book: LibraryBookDto | null;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onClose: () => void;
    onStartReading: (book: LibraryBookDto) => void | Promise<void>;
    /** Opens the shared metadata editor (EditMetadataModal) over this view. */
    onEdit: (book: LibraryBookDto) => void;
    onStatusChange: (book: LibraryBookDto, status: string | null) => void | Promise<void>;
    onToggleFavorite: (book: LibraryBookDto) => void | Promise<void>;
    onRemove: (book: LibraryBookDto) => void;
    onFindCover?: (book: LibraryBookDto) => Promise<'updated' | 'not_found' | 'error' | void>;
  };
  let {
    open = $bindable(),
    book,
    t,
    onClose,
    onStartReading,
    onEdit,
    onStatusChange,
    onToggleFavorite,
    onRemove,
    onFindCover,
  }: Props = $props();
  let isFindingCover = $state(false);
  let coverLightboxOpen = $state(false);
  let favAnim = $state<'idle' | 'pop' | 'unpop'>('idle');
  let favAnimTimer: ReturnType<typeof setTimeout> | undefined;
  let milestoneFlash = $state(false);
  let milestoneTimer: ReturnType<typeof setTimeout> | undefined;

  onDestroy(() => {
    clearTimeout(favAnimTimer);
    clearTimeout(milestoneTimer);
  });

  function triggerFavoriteAnim(kind: 'pop' | 'unpop'): void {
    clearTimeout(favAnimTimer);
    favAnim = 'idle';
    queueMicrotask(() => {
      favAnim = kind;
      favAnimTimer = setTimeout(
        () => {
          favAnim = 'idle';
        },
        kind === 'pop' ? 280 : 180,
      );
    });
  }

  function triggerMilestoneCelebration(): void {
    clearTimeout(milestoneTimer);
    milestoneFlash = false;
    queueMicrotask(() => {
      milestoneFlash = true;
      milestoneTimer = setTimeout(() => {
        milestoneFlash = false;
      }, 480);
    });
  }
  const canFindCover = $derived(Boolean(onFindCover && book && !hasRealBookCover(book)));
  async function handleFindCover(target: LibraryBookDto): Promise<void> {
    if (!onFindCover || isFindingCover) return;
    isFindingCover = true;
    try {
      await onFindCover(target);
    } finally {
      isFindingCover = false;
    }
  }
  const progressPct = $derived(book ? Math.round(getSafeProgressPercentage(book)) : 0);
  const userState = $derived(book ? bookUserState.states[book.id] : undefined);
  const effective = $derived(
    effectiveReadingStatus(
      userState ? userState.readingStatus : (book?.readingStatus ?? null),
      progressPct,
    ),
  );
  const isFavorite = $derived(
    userState
      ? userState.isFavorite
      : Boolean(book?.collectionIds?.includes(FAVORITES_COLLECTION_ID)),
  );
  const rating = $derived(userState?.rating ?? null);
  const STATUS_OPTIONS: Array<{ value: ReadingStatus; key: MessageKey }> = [
    { value: 'to_read', key: 'shelf.statusToRead' },
    { value: 'reading', key: 'shelf.statusReading' },
    { value: 'completed', key: 'shelf.statusCompleted' },
  ];
  $effect(() => {
    if (!open) coverLightboxOpen = false;
    if (open && book) void bookUserState.loadState(book.id);
  });
  function setRating(next: number | null): void {
    if (book) void bookUserState.setRating(book.id, next);
  }
  let fileSize = $state('');
  $effect(() => {
    fileSize = '';
    const filePath = open ? book?.filePath : undefined;
    if (!filePath) return;
    let stale = false;
    invoke<number>('getFileSize', { filePath })
      .then((bytes) => {
        if (!stale) fileSize = formatFileSize(bytes);
      })
      .catch(() => {});
    return () => {
      stale = true;
    };
  });
  function revealFile(target: LibraryBookDto): void {
    if (target.filePath) void revealItemInDir(target.filePath).catch(() => {});
  }
</script>

{#if book}
  {@const shelfDetail = book}
  {@const genres = splitGenres(shelfDetail.genre)}
  {@const chapterShown = progressPct > 0 && formatChapterProgress(shelfDetail, t) !== null}
  {@const details = [
    { label: 'shelf.fieldFormat', value: shelfDetail.format.toUpperCase() },
    {
      label: 'shelf.fieldLanguage',
      value: shelfDetail.language ? getLanguageName(shelfDetail.language, t) : '',
    },
    {
      label: 'shelf.fieldPages',
      value: shelfDetail.totalPages > 0 ? String(shelfDetail.totalPages) : '',
    },
    { label: 'shelf.fieldFileSize', value: fileSize },
    { label: 'shelf.fieldPublisher', value: shelfDetail.publisher?.trim() ?? '' },
    { label: 'shelf.fieldPublished', value: formatFullDate(shelfDetail.publicationDate ?? '') },
    {
      label: 'shelf.fieldChapters',
      value:
        shelfDetail.chapterCount && shelfDetail.chapterCount > 0 && !chapterShown
          ? String(shelfDetail.chapterCount)
          : '',
    },
    { label: 'shelf.fieldAdded', value: formatFullDate(shelfDetail.createdAt) },
  ].filter((row) => row.value)}
  <Modal bind:open title={shelfDetail.title} size="xl">
    {#snippet children()}
      <div class="mx-auto flex max-w-2xl flex-col gap-6">
        <section class="flex flex-col items-center gap-3 text-center" aria-label="hero">
          {#if shelfDetail.coverPath}
            <button
              type="button"
              onclick={() => (coverLightboxOpen = true)}
              aria-label={t('cover.lightbox.open', { title: shelfDetail.title })}
              data-testid="shelf-detail-cover-button"
              class="cursor-zoom-in rounded-lg border-0 bg-transparent p-0 transition-transform duration-150 hover:scale-[1.02] focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none"
            >
              <SafeCover
                path={shelfDetail.coverPath}
                alt={shelfDetail.title}
                className="w-40 h-56 object-cover rounded-lg shadow-md border border-(--color-border)"
              >
                {#snippet fallback()}<div
                    class="flex h-56 w-40 items-center justify-center rounded-lg border border-(--color-border) bg-gradient-to-br from-(--color-primary)/8 to-(--color-primary)/3 shadow-md"
                  >
                    <span class="text-4xl font-bold text-(--color-primary)/30"
                      >{shelfDetail.title.trim()[0]?.toUpperCase() || '?'}</span
                    >
                  </div>{/snippet}
              </SafeCover>
            </button>
          {:else}
            <div
              class="flex h-56 w-40 items-center justify-center rounded-lg border border-(--color-border) bg-gradient-to-br from-(--color-primary)/8 to-(--color-primary)/3 shadow-md"
            >
              <span class="text-4xl font-bold text-(--color-primary)/30"
                >{shelfDetail.title.trim()[0]?.toUpperCase() || '?'}</span
              >
            </div>
          {/if}
          {#if canFindCover}
            <Button
              size="sm"
              variant="ghost"
              loading={isFindingCover}
              loadingLabel={t('shelf.findingCover' as MessageKey)}
              onclick={() => void handleFindCover(shelfDetail)}
            >
              {#snippet leadingIcon()}<ImagePlus size={14} strokeWidth={1.8} />{/snippet}
              {t('shelf.findCover' as MessageKey)}
            </Button>
          {/if}
          <h2 class="text-lg font-semibold text-(--color-primary)">{shelfDetail.title}</h2>
          <p class="text-sm text-(--color-text-muted)">
            {shelfDetail.author || t('shelf.unknownAuthor' as MessageKey)}
          </p>
          <StarRating
            value={rating}
            onChange={setRating}
            label={t('rating.label' as MessageKey)}
            valueText={(n) => t('rating.valueText' as MessageKey, { n })}
          />
          <Button
            variant="accent"
            onclick={() => {
              open = false;
              void onStartReading(shelfDetail);
            }}
            >{isAudiobookBook(shelfDetail)
              ? progressPct > 0
                ? t('shelf.continueListening' as MessageKey)
                : t('shelf.startListening' as MessageKey)
              : progressPct > 0
                ? t('shelf.continueReading' as MessageKey)
                : t('shelf.startReading' as MessageKey)}</Button
          >
        </section>
        <div class="flex flex-wrap items-center justify-center gap-2">
          <div
            role="radiogroup"
            aria-label={t('shelf.statusLabel' as MessageKey)}
            class="relative inline-flex rounded-full border border-(--color-border) bg-(--color-surface-subtle) p-0.5"
          >
            {#each STATUS_OPTIONS as option (option.value)}
              {@const active = effective.status === option.value}
              <button
                type="button"
                role="radio"
                aria-checked={active}
                title={active && effective.automatic
                  ? t('shelf.statusAutomatic' as MessageKey)
                  : undefined}
                class="relative rounded-full px-3 py-0.5 text-xs font-medium transition-[background-color,color,border-color,transform] duration-[180ms] ease-(--ease-out) active:scale-[0.97] {active
                  ? effective.automatic
                    ? 'border border-dashed border-(--color-brand)/50 text-(--color-brand)'
                    : 'bg-(--color-brand) text-white'
                  : 'text-(--color-text-muted) hover:text-(--color-primary)'}"
                onclick={() => {
                  const nextStatus = active && !effective.automatic ? null : option.value;
                  if (nextStatus === 'completed') {
                    triggerMilestoneCelebration();
                    playUiSound('milestone');
                  } else {
                    playUiSound('pill');
                  }
                  void onStatusChange(shelfDetail, nextStatus);
                }}
              >
                {t(option.key as MessageKey)}
                {#if option.value === 'completed' && milestoneFlash}
                  <span class="milestone-burst" aria-hidden="true"></span>
                {/if}
              </button>
            {/each}
          </div>
          <button
            type="button"
            class="fav-btn relative inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs font-medium transition-[background-color,color,border-color,transform] duration-150 ease-(--ease-out) active:scale-[0.97] {isFavorite
              ? 'bg-(--color-warning)/15 text-(--color-warning) border-(--color-warning)/25'
              : 'bg-(--color-surface-subtle) text-(--color-text-muted) border-(--color-border) hover:border-(--color-warning)/25'}"
            aria-pressed={isFavorite}
            onclick={async () => {
              const willFavorite = !isFavorite;
              triggerFavoriteAnim(willFavorite ? 'pop' : 'unpop');
              playUiSound(willFavorite ? 'favorite' : 'toggleOff');
              await onToggleFavorite(shelfDetail);
              await bookUserState.loadState(shelfDetail.id);
            }}
            aria-label={isFavorite
              ? t('shelf.removeFavorite' as MessageKey)
              : t('shelf.markFavorite' as MessageKey)}
          >
            <span
              class="fav-heart relative inline-flex items-center justify-center"
              class:fav-pop={favAnim === 'pop'}
              class:fav-unpop={favAnim === 'unpop'}
            >
              <Heart
                size={14}
                strokeWidth={1.8}
                fill={isFavorite ? 'currentColor' : 'none'}
                aria-hidden="true"
              />
              {#if favAnim === 'pop'}
                <span class="fav-ring" aria-hidden="true"></span>
              {/if}
            </span>
            {t('shelf.favorite' as MessageKey)}
          </button>
        </div>
        <ShelfDetailProgress
          book={shelfDetail}
          percent={progressPct}
          celebrating={milestoneFlash}
          {t}
        />
        <BookSynopsis text={shelfDetail.description} {t} />
        <ShelfDetailCollections
          bookId={shelfDetail.id}
          initialIds={shelfDetail.collectionIds ?? []}
          {t}
        />
        <dl class="grid grid-cols-2 gap-x-6 gap-y-2 text-xs sm:grid-cols-3">
          {#each details as row (row.label)}
            <div>
              <dt class="font-medium text-(--color-primary)">{t(row.label as MessageKey)}</dt>
              <dd class="text-(--color-text-muted)">{row.value}</dd>
            </div>
          {/each}
        </dl>
        {#if genres.length > 0}
          <ul class="flex flex-wrap gap-1.5" aria-label={t('shelf.genres' as MessageKey)}>
            {#each genres as genre (genre)}
              <li
                class="rounded-full border border-(--color-border) bg-(--color-surface-subtle) px-2.5 py-0.5 text-xs text-(--color-text-muted)"
              >
                {genre}
              </li>
            {/each}
          </ul>
        {/if}
        {#if shelfDetail.tags && shelfDetail.tags.length > 0}
          <ul class="flex flex-wrap gap-1.5" aria-label={t('shelf.tags' as MessageKey)}>
            {#each shelfDetail.tags as tag (tag)}
              <li
                class="rounded-full border border-(--color-border) bg-(--color-surface-subtle) px-2.5 py-0.5 text-xs text-(--color-text-muted)"
              >
                {tag}
              </li>
            {/each}
          </ul>
        {/if}
      </div>
    {/snippet}
    {#snippet footer()}
      <Button size="sm" variant="ghost" onclick={() => onEdit(shelfDetail)}>
        {#snippet leadingIcon()}<SquarePen size={14} strokeWidth={1.8} />{/snippet}
        {t('shelf.editMetadata' as MessageKey)}
      </Button>
      {#if getWebArticleSourceUrl(shelfDetail)}
        <Button
          size="sm"
          variant="ghost"
          onclick={() =>
            void openOriginalSourceUrl(getWebArticleSourceUrl(shelfDetail)).catch(() => {})}
        >
          {#snippet leadingIcon()}<ExternalLink size={14} strokeWidth={1.8} />{/snippet}
          {t('reader.openOriginalSource' as MessageKey)}
        </Button>
      {/if}
      {#if shelfDetail.filePath}
        <Button size="sm" variant="ghost" onclick={() => revealFile(shelfDetail)}>
          {#snippet leadingIcon()}<FolderOpen size={14} strokeWidth={1.8} />{/snippet}
          {t('shelf.showInFolder' as MessageKey)}
        </Button>
      {/if}
      <Button size="sm" variant="ghost" onclick={() => onRemove(shelfDetail)}>
        {#snippet leadingIcon()}<Trash2 size={14} strokeWidth={1.8} />{/snippet}
        {t('shelf.removeLibrary' as MessageKey)}
      </Button>
      <Button size="sm" variant="ghost" onclick={onClose}>{t('common.close' as MessageKey)}</Button>
    {/snippet}
  </Modal>
  <CoverLightboxModal
    bind:open={coverLightboxOpen}
    coverPath={shelfDetail.coverPath}
    title={shelfDetail.title}
    {t}
  />
{/if}

<style>
  .fav-heart.fav-pop {
    animation: heart-pop 240ms var(--ease-bounce);
  }

  .fav-heart.fav-unpop {
    animation: heart-unpop 140ms var(--ease-out);
  }

  .fav-ring {
    position: absolute;
    inset: -3px;
    border-radius: 9999px;
    border: 1.5px solid var(--color-warning);
    pointer-events: none;
    animation: heart-ring 240ms var(--ease-out) forwards;
  }

  .milestone-burst {
    position: absolute;
    inset: -8px;
    border-radius: 9999px;
    pointer-events: none;
    background: radial-gradient(
      circle,
      color-mix(in srgb, var(--color-brand) 36%, transparent) 0%,
      transparent 70%
    );
    animation: milestone-radial 450ms var(--ease-out) forwards;
  }

  @keyframes heart-pop {
    0% {
      transform: scale(1);
    }
    50% {
      transform: scale(1.24);
    }
    100% {
      transform: scale(1);
    }
  }

  @keyframes heart-unpop {
    0% {
      transform: scale(0.92);
    }
    100% {
      transform: scale(1);
    }
  }

  @keyframes heart-ring {
    0% {
      transform: scale(0.8);
      opacity: 0.6;
    }
    100% {
      transform: scale(1.65);
      opacity: 0;
    }
  }

  @keyframes milestone-radial {
    0% {
      transform: scale(0.65);
      opacity: 0.85;
    }
    100% {
      transform: scale(1.7);
      opacity: 0;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .fav-heart.fav-pop,
    .fav-heart.fav-unpop,
    .fav-ring,
    .milestone-burst {
      animation: none;
    }
  }
</style>
