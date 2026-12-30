<script lang="ts">
  import Cloud from 'lucide-svelte/icons/cloud';
  import Download from 'lucide-svelte/icons/download';
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import BookSynopsis from '$lib/shared/ui/books/BookSynopsis.svelte';
  import SafeCover from './SafeCover.svelte';
  import { getRemoteCoverInitial, getRemoteCoverPalette } from './remoteBookCover';
  import { formatRelativeDate } from '../shelfDetailFormat';
  import { sanitizeCloudBookTitle } from '$lib/stores/cloudCatalogListing';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
  import { SupabaseProgressSync } from '$lib/shared/sync/SupabaseProgressSync';
  import type { AvailableDriveBook } from '$lib/stores/downloadableCatalog.svelte';
  import type { MessageKey } from '$lib/shared/i18n';

  type SyncedProgressInfo = {
    percentage: number;
    currentPage: number | null;
    updatedAt: string | null;
  };

  type Props = {
    open: boolean;
    book: AvailableDriveBook | null;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    isDownloading?: boolean;
    offline?: boolean;
    downloadError?: string | null;
    onClose: () => void;
    onDownload: (bookId: string) => void | Promise<void>;
    /** Optional test/caller seam for fetching synced cloud reading progress. */
    fetchProgress?: (bookId: string) => Promise<SyncedProgressInfo | null>;
  };

  let {
    open = $bindable(),
    book,
    t,
    isDownloading = false,
    offline = false,
    downloadError = null,
    onClose,
    onDownload,
    fetchProgress,
  }: Props = $props();

  let remoteProgress = $state<SyncedProgressInfo | null>(null);

  $effect(() => {
    remoteProgress = null;
    const target = open ? book : null;
    if (!target) return;
    // Already carried on the cloud catalog row: no extra network call needed.
    if (
      typeof target.progressPercentage === 'number' &&
      Number.isFinite(target.progressPercentage)
    ) {
      return;
    }
    const loader =
      fetchProgress ??
      (authState.userId
        ? async (bookId: string): Promise<SyncedProgressInfo | null> => {
            const row = await new SupabaseProgressSync(authState.userId!).fetchProgressForBook(
              bookId,
            );
            if (!row) return null;
            return {
              percentage: row.percentage,
              currentPage: row.currentPage ?? null,
              updatedAt: row.updatedAt ?? null,
            };
          }
        : null);
    if (!loader) return;
    let stale = false;
    loader(target.id)
      .then((result) => {
        if (!stale && result) remoteProgress = result;
      })
      .catch(() => undefined);
    return () => {
      stale = true;
    };
  });

  const syncedStub = $derived(
    book ? (libraryState.books.find((entry) => entry.id === book.id) ?? null) : null,
  );

  const effectiveProgress = $derived.by<SyncedProgressInfo | null>(() => {
    if (!book) return null;
    if (typeof book.progressPercentage === 'number' && Number.isFinite(book.progressPercentage)) {
      return {
        percentage: Math.max(0, Math.min(100, Math.round(book.progressPercentage))),
        currentPage: book.currentPage ?? null,
        updatedAt: book.progressUpdatedAt ?? null,
      };
    }
    if (remoteProgress) {
      return {
        percentage: Math.max(0, Math.min(100, Math.round(remoteProgress.percentage))),
        currentPage: remoteProgress.currentPage,
        updatedAt: remoteProgress.updatedAt,
      };
    }
    if (syncedStub && syncedStub.progressPercentage > 0) {
      return {
        percentage: Math.max(0, Math.min(100, Math.round(syncedStub.progressPercentage))),
        currentPage: syncedStub.currentPage > 0 ? syncedStub.currentPage : null,
        updatedAt: syncedStub.progressUpdatedAt ?? null,
      };
    }
    return null;
  });

  const formatLabel = $derived(book ? book.ext.toUpperCase() : '');
  const hasProgress = $derived(
    effectiveProgress !== null &&
      (effectiveProgress.percentage > 0 || (effectiveProgress.currentPage ?? 0) > 0),
  );
  const effectiveTotalPages = $derived(
    book?.totalPages && book.totalPages > 0
      ? book.totalPages
      : syncedStub && syncedStub.totalPages > 0
        ? syncedStub.totalPages
        : null,
  );

  const details = $derived(
    book
      ? [
          { label: 'shelf.fieldFormat', value: formatLabel },
          {
            label: 'shelf.fieldPages',
            value: effectiveTotalPages ? String(effectiveTotalPages) : '',
          },
          {
            label: 'shelf.fieldSourceDevice',
            value: book.sourceDevice?.trim() ?? '',
          },
        ].filter((row) => row.value)
      : [],
  );

  $effect(() => {
    if (!open && book !== null) onClose();
  });
</script>

{#if book}
  {@const remoteBook = book}
  {@const cleanTitle = sanitizeCloudBookTitle(remoteBook.displayTitle)}
  {@const coverPalette = getRemoteCoverPalette(cleanTitle)}
  {@const coverInitial = getRemoteCoverInitial(cleanTitle)}
  <Modal bind:open title={cleanTitle} size="xl">
    {#snippet children()}
      <div class="mx-auto flex max-w-2xl flex-col gap-6">
        <section class="flex flex-col items-center gap-3 text-center" aria-label="hero">
          <div
            class="h-56 w-40 overflow-hidden rounded-lg border border-(--color-border) bg-(--color-surface-subtle) shadow-md"
          >
            <SafeCover
              path={remoteBook.coverUrl ?? ''}
              alt={cleanTitle}
              className="h-full w-full object-cover"
            >
              {#snippet fallback()}
                <div
                  class={`relative flex h-full w-full flex-col items-center justify-between overflow-hidden border px-5 py-6 select-none ${coverPalette.surfaceClass} ${coverPalette.borderClass} ${coverPalette.inkClass}`}
                  aria-hidden="true"
                >
                  <span
                    class="pointer-events-none absolute inset-y-0 left-0 w-2.5 border-r border-white/10 bg-black/25"
                  ></span>
                  <span class={`h-px w-14 rounded-full ${coverPalette.ruleClass}`}></span>
                  <span class="pl-1 font-serif text-4xl leading-none font-semibold tracking-tight">
                    {coverInitial}
                  </span>
                  <div class="flex w-full flex-col items-center gap-1.5 pl-1">
                    <span class={`h-0.5 w-14 rounded-full ${coverPalette.ruleClass}`}></span>
                    <span class={`h-0.5 w-8 rounded-full opacity-60 ${coverPalette.ruleClass}`}
                    ></span>
                  </div>
                </div>
              {/snippet}
            </SafeCover>
          </div>

          <span
            data-testid="remote-detail-badge"
            class="inline-flex items-center gap-1.5 rounded-full border border-(--color-brand)/30 bg-(--color-brand-soft) px-3 py-1 text-xs font-medium text-(--color-brand-text)"
          >
            <Cloud class="size-3.5 shrink-0" aria-hidden="true" />
            {t('shelf.availableOnOtherDevice')}
          </span>

          <h2 class="m-0 text-lg font-semibold text-(--color-primary)">
            {cleanTitle}
          </h2>
          <p class="m-0 text-sm text-(--color-text-muted)">
            {remoteBook.author || t('shelf.unknownAuthor')}
          </p>

          <div class="flex flex-wrap items-center justify-center gap-2">
            <span
              data-testid="remote-detail-format"
              class="rounded-full border border-(--color-border) bg-(--color-surface-subtle) px-2.5 py-0.5 text-micro font-semibold uppercase tracking-[0.08em] text-(--color-secondary)"
            >
              {formatLabel}
            </span>
            {#if remoteBook.sourceDevice}
              <span class="text-xs text-(--color-text-muted)">
                {t('shelf.fromDevice', { device: remoteBook.sourceDevice })}
              </span>
            {/if}
          </div>

          <Button
            variant="accent"
            loading={isDownloading}
            loadingLabel={t('shelf.downloading')}
            disabled={offline || isDownloading}
            title={offline ? t('shelf.downloadNeedsConnection') : undefined}
            data-testid="remote-detail-download"
            onclick={() => void onDownload(remoteBook.id)}
          >
            {#snippet leadingIcon()}
              <Download size={16} strokeWidth={2} aria-hidden="true" />
            {/snippet}
            {t('shelf.downloadToThisDevice')}
          </Button>

          {#if offline}
            <p class="m-0 text-xs text-(--color-text-muted)">
              {t('shelf.downloadNeedsConnection')}
            </p>
          {/if}

          {#if downloadError}
            <p
              role="alert"
              data-testid="remote-detail-error"
              class="m-0 max-w-md rounded-lg border border-(--color-error)/30 bg-(--color-error)/10 px-3 py-2 text-xs text-(--color-error)"
            >
              {downloadError}
            </p>
          {/if}
        </section>

        {#if hasProgress && effectiveProgress}
          <section
            class="space-y-2 rounded-(--radius-lg) border border-(--color-border) bg-(--color-surface-subtle) p-4"
            aria-label={t('shelf.syncedProgress')}
            data-testid="remote-detail-progress"
          >
            <div class="flex items-center justify-between gap-2">
              <span class="text-xs font-medium text-(--color-primary)">
                {t('shelf.syncedProgress')}
              </span>
              <span class="text-xs font-semibold tabular-nums text-(--color-primary)">
                {effectiveProgress.percentage}%
              </span>
            </div>
            <div
              class="h-1.5 w-full rounded-full bg-(--color-edge)"
              role="progressbar"
              aria-valuenow={effectiveProgress.percentage}
              aria-valuemin={0}
              aria-valuemax={100}
            >
              <div
                class="h-1.5 rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) transition-all"
                style="width: {effectiveProgress.percentage}%"
              ></div>
            </div>
            <ul
              class="m-0 flex list-none flex-wrap gap-x-4 gap-y-1 p-0 text-xs text-(--color-text-muted)"
            >
              {#if effectiveProgress.currentPage && effectiveTotalPages}
                <li>
                  {t('shelf.pageOf', {
                    current: effectiveProgress.currentPage,
                    total: effectiveTotalPages,
                  })}
                </li>
              {/if}
              {#if effectiveProgress.updatedAt}
                <li>
                  {t('shelf.lastRead')}
                  {formatRelativeDate(effectiveProgress.updatedAt, new Date(), t)}
                </li>
              {/if}
            </ul>
          </section>
        {/if}

        {#if remoteBook.description}
          <BookSynopsis text={remoteBook.description} {t} />
        {/if}

        {#if details.length > 0}
          <dl class="grid grid-cols-2 gap-x-6 gap-y-2 text-xs sm:grid-cols-3">
            {#each details as row (row.label)}
              <div>
                <dt class="font-medium text-(--color-primary)">{t(row.label as MessageKey)}</dt>
                <dd class="m-0 text-(--color-text-muted)">{row.value}</dd>
              </div>
            {/each}
          </dl>
        {/if}
      </div>
    {/snippet}

    {#snippet footer()}
      <Button size="sm" variant="ghost" onclick={onClose}>
        {t('common.close')}
      </Button>
    {/snippet}
  </Modal>
{/if}
