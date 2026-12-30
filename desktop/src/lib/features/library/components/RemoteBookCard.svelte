<script lang="ts">
  import Download from 'lucide-svelte/icons/download';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import { focusRing } from '$lib/shared/ui/emberStyles';
  import { sanitizeCloudBookTitle } from '$lib/stores/cloudCatalogListing';
  import type { AvailableDriveBook } from '$lib/stores/downloadableCatalog.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import SafeCover from './SafeCover.svelte';
  import { getRemoteCoverInitial, getRemoteCoverPalette } from './remoteBookCover';

  type Props = {
    book: AvailableDriveBook;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    isDownloading?: boolean;
    offline?: boolean;
    testIdPrefix?: string;
    onSelect: (book: AvailableDriveBook) => void;
    onDownload: (bookId: string) => void | Promise<void>;
  };

  let {
    book,
    t,
    isDownloading = false,
    offline = false,
    testIdPrefix = 'remote-book-card',
    onSelect,
    onDownload,
  }: Props = $props();

  const cleanTitle = $derived(sanitizeCloudBookTitle(book.displayTitle));
  const palette = $derived(getRemoteCoverPalette(cleanTitle));
  const initial = $derived(getRemoteCoverInitial(cleanTitle));
  const formatLabel = $derived(book.ext.toUpperCase());
</script>

<article
  class="flex items-center gap-3 rounded-(--radius-xl) border border-(--color-border) bg-(--color-surface) p-3 shadow-(--shadow-panel) transition-colors hover:border-(--color-brand)/40"
>
  <button
    type="button"
    data-testid={`${testIdPrefix}-${book.id}`}
    onclick={() => onSelect(book)}
    class="flex min-w-0 flex-1 cursor-pointer items-center gap-3 rounded-(--radius-lg) text-left transition-transform duration-150 ease-(--ease-out) active:scale-[0.98] {focusRing}"
  >
    <div
      class="h-20 w-14 shrink-0 overflow-hidden rounded-(--radius-md) bg-(--color-surface-subtle) shadow-xs"
    >
      <SafeCover path={book.coverUrl ?? ''} alt={cleanTitle} className="h-full w-full object-cover">
        {#snippet fallback()}
          <div
            data-testid="remote-book-typographic-cover"
            data-palette={palette.id}
            class={`relative flex h-full w-full flex-col items-center justify-between overflow-hidden border px-2 py-2.5 select-none ${palette.surfaceClass} ${palette.borderClass} ${palette.inkClass}`}
            aria-hidden="true"
          >
            <span
              class="pointer-events-none absolute inset-y-0 left-0 w-1.5 border-r border-white/10 bg-black/25"
            ></span>
            <span class={`h-px w-6 rounded-full ${palette.ruleClass}`}></span>
            <span class="pl-0.5 font-serif text-xl leading-none font-semibold tracking-tight">
              {initial}
            </span>
            <div class="flex w-full flex-col items-center gap-1 pl-0.5">
              <span class={`h-0.5 w-6 rounded-full ${palette.ruleClass}`}></span>
              <span class={`h-0.5 w-3.5 rounded-full opacity-60 ${palette.ruleClass}`}></span>
            </div>
          </div>
        {/snippet}
      </SafeCover>
    </div>

    <div class="min-w-0 flex-1">
      <h3 class="m-0 line-clamp-1 text-sm font-semibold text-(--color-primary)" title={cleanTitle}>
        {cleanTitle}
      </h3>
      <p class="mt-0.5 mb-0 line-clamp-1 text-xs text-(--color-text-muted)">
        {book.author || t('shelf.unknownAuthor')}
      </p>
      <div class="mt-1.5 flex flex-wrap items-center gap-1.5">
        <span
          class="rounded-full border border-(--color-border) bg-(--color-surface-subtle) px-2 py-0.5 text-micro font-medium uppercase tracking-[0.08em] text-(--color-text-muted)"
        >
          {formatLabel}
        </span>
        {#if book.sourceDevice}
          <span class="truncate text-micro text-(--color-text-muted)">
            {book.sourceDevice}
          </span>
        {/if}
      </div>
    </div>
  </button>

  <div class="shrink-0">
    <Button
      variant="secondary"
      size="sm"
      class="whitespace-nowrap hover:bg-(--color-brand-soft)/50"
      loading={isDownloading}
      loadingLabel={t('shelf.downloading')}
      disabled={offline || isDownloading}
      title={offline ? t('shelf.downloadNeedsConnection') : undefined}
      data-testid={`${testIdPrefix}-download-${book.id}`}
      onclick={() => void onDownload(book.id)}
    >
      {#snippet leadingIcon()}
        <Download size={14} strokeWidth={2} aria-hidden="true" />
      {/snippet}
      {t('shelf.download')}
    </Button>
  </div>
</article>
