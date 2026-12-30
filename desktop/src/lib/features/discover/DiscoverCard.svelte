<script lang="ts">
  import Headphones from 'lucide-svelte/icons/headphones';
  import { focusRing } from '$lib/shared/ui/emberStyles';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import {
    primaryBookFormatLabel,
    primaryBookLanguageBadge,
    type CatalogBook,
  } from '$lib/shared/services/catalog';
  import {
    audiobookChapterCount,
    audiobookDurationSeconds,
    formatAudioDuration,
  } from '$lib/shared/books/audiobookFormat';
  import { cardProviderLabel, providerLabel } from './discoverProviderLabel';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    book,
    onOpen,
    onPrefetch,
    t = (key) => key,
  }: {
    book: CatalogBook;
    onOpen: (book: CatalogBook) => void;
    /** Optional cache warm on pointer/keyboard intent; never runs on render. */
    onPrefetch?: (book: CatalogBook) => void;
    t?: Translate;
  } = $props();

  let coverFailed = $state(false);
  /**
   * A coverless book (or one whose image failed) is not dropped and not left as
   * an empty frame: the cover slot becomes a TEXT CARD — the title and author
   * set on the theme's subtle surface, so the tile reads as a deliberately
   * typographic card rather than a broken image.
   */
  const showCover = $derived(book.coverUrl !== null && book.coverUrl !== '' && !coverFailed);
  const authors = $derived(book.authors.join(', '));
  const isAudiobook = $derived(book.mediaType === 'audiobook');
  const audiobookBadgeText = $derived.by(() => {
    if (!isAudiobook) return null;
    const parts: string[] = [];
    const seconds = audiobookDurationSeconds(book);
    if (seconds > 0) parts.push(formatAudioDuration(seconds));
    const chapters = audiobookChapterCount(book);
    if (chapters > 0) {
      parts.push(
        t(chapters === 1 ? 'audiobook.chapterCountOne' : 'audiobook.chapterCount', {
          count: chapters,
        }),
      );
    }
    return parts.length > 0 ? parts.join(' · ') : t('audiobook.formatLabel');
  });
  const audioNarratorMeta = $derived.by(() => {
    if (!isAudiobook) return null;
    const narrators = (book.narrators ?? []).map((name) => name.trim()).filter(Boolean);
    return narrators.length > 0
      ? t('discover.audiobook.narratedBy', { narrators: narrators.join(', ') })
      : null;
  });
  const langBadge = $derived(primaryBookLanguageBadge(book));
  const metaBadge = $derived.by(() => {
    if (isAudiobook) return null;
    const parts: string[] = [];
    if (langBadge) parts.push(langBadge);
    const fmt = primaryBookFormatLabel(book);
    if (fmt) parts.push(fmt);
    return parts.length > 0 ? parts.join(' · ') : null;
  });
</script>

<button
  type="button"
  class="group/book flex flex-col rounded-(--radius-md) text-left {focusRing}"
  onclick={() => onOpen(book)}
  onpointerenter={() => onPrefetch?.(book)}
  onfocus={() => onPrefetch?.(book)}
>
  <div
    class="relative aspect-2/3 w-full overflow-hidden rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) shadow-[0_16px_32px_-20px_rgba(0,0,0,0.75)] transition-[transform,box-shadow] duration-(--duration-normal) ease-(--ease-smooth) group-hover/book:-translate-y-1 group-hover/book:shadow-[0_22px_40px_-20px_rgba(0,0,0,0.8)]"
  >
    {#if showCover}
      <img
        src={book.coverUrl}
        alt={book.title}
        loading="lazy"
        decoding="async"
        class="h-full w-full bg-[rgb(247_245_240)] object-cover"
        onerror={() => (coverFailed = true)}
      />
    {:else}
      <!-- Top padding clears the provider badge so it never covers the title. -->
      <div
        class="flex h-full w-full flex-col justify-between gap-2 bg-linear-to-b from-(--color-surface-subtle) to-(--color-horizon-fade) px-3 pt-10 pb-3"
        data-testid="discover-text-card"
      >
        <p class="m-0 line-clamp-5 text-sm leading-snug font-semibold text-(--color-primary)">
          {book.title}
        </p>
        <div class="flex min-w-0 flex-col gap-1.5">
          {#if authors}
            <p class="m-0 line-clamp-2 text-xs text-(--color-text-muted)">{authors}</p>
          {/if}
          <span
            class="h-0.5 w-8 shrink-0 rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand)"
            aria-hidden="true"
          ></span>
        </div>
      </div>
    {/if}
    <span
      data-testid="discover-card-provider-badge"
      title={providerLabel(book.provider)}
      class="absolute top-2 left-2 {isAudiobook && langBadge
        ? 'max-w-[calc(100%-3.5rem)]'
        : 'max-w-[calc(100%-1rem)]'} truncate rounded-full border border-(--color-edge) bg-(--color-horizon-fade)/85 px-2 py-0.5 text-[10px] leading-tight font-semibold whitespace-nowrap uppercase tracking-[0.08em] text-(--color-secondary) backdrop-blur-sm"
    >
      {cardProviderLabel(book.provider)}
    </span>
    {#if isAudiobook && langBadge}
      <span
        data-testid="discover-card-lang-badge"
        class="absolute top-2 right-2 rounded-full border border-(--color-edge) bg-(--color-horizon-fade)/85 px-1.5 py-0.5 text-micro font-medium uppercase tracking-[0.08em] text-(--color-secondary) backdrop-blur-sm"
      >
        {langBadge}
      </span>
    {/if}
    {#if audiobookBadgeText}
      <span
        data-testid="discover-card-audiobook-badge"
        class="absolute bottom-2 left-2 inline-flex max-w-[calc(100%-1rem)] items-center gap-1 rounded-full border border-(--color-brand)/40 bg-(--color-horizon-fade)/90 px-2 py-0.5 text-micro font-semibold text-(--color-brand-text) backdrop-blur-sm"
      >
        <Headphones class="size-3 shrink-0" aria-hidden="true" />
        <span class="truncate">{audiobookBadgeText}</span>
      </span>
    {:else if metaBadge}
      <span
        data-testid="discover-card-meta-badge"
        class="absolute right-2 bottom-2 rounded-full border border-(--color-edge) bg-(--color-horizon-fade)/85 px-2 py-0.5 text-micro font-medium uppercase tracking-[0.08em] text-(--color-secondary) backdrop-blur-sm"
      >
        {metaBadge}
      </span>
    {/if}
  </div>
  <div class="mt-3 min-w-0">
    <p class="line-clamp-2 text-sm leading-snug font-semibold text-(--color-primary)">
      {book.title}
    </p>
    <p class="mt-0.5 truncate text-xs text-(--color-text-muted)">
      {authors}
    </p>
    {#if audioNarratorMeta}
      <p
        data-testid="discover-card-audio-meta"
        class="mt-1 truncate text-xs text-(--color-text-muted)"
      >
        {audioNarratorMeta}
      </p>
    {/if}
  </div>
</button>
