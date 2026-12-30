<script lang="ts">
  import ArrowRight from 'lucide-svelte/icons/arrow-right';
  import DriveConnectPrompt from '$lib/shared/ui/feedback/DriveConnectPrompt.svelte';
  import { focusRing, headingMarker } from '$lib/shared/ui/emberStyles';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import RemoteBookCard from './RemoteBookCard.svelte';
  import ShelfRemoteCatalogModal from './ShelfRemoteCatalogModal.svelte';
  import ShelfRemoteDetailModal from './ShelfRemoteDetailModal.svelte';
  import {
    downloadableCatalog,
    downloadBook,
    type AvailableDriveBook,
  } from '$lib/stores/downloadableCatalog.svelte';
  import type { MessageKey } from '$lib/shared/i18n';

  const PREVIEW_LIMIT = 4;

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onDownloaded?: () => void;
  };

  let { t, onDownloaded }: Props = $props();

  let downloadErrorDismissed = $state(false);
  let selectedBook = $state<AvailableDriveBook | null>(null);
  let modalOpen = $state(false);
  let catalogModalOpen = $state(false);

  const previewBooks = $derived(downloadableCatalog.books.slice(0, PREVIEW_LIMIT));
  const hasMoreBooks = $derived(downloadableCatalog.count > PREVIEW_LIMIT);

  $effect(() => {
    if (downloadableCatalog.error) downloadErrorDismissed = false;
    if (downloadableCatalog.loadError) downloadErrorDismissed = false;
  });

  $effect(() => {
    void downloadableCatalog.loadAvailableFromDrive();
  });

  $effect(() => {
    const relist = (): void => void downloadableCatalog.loadAvailableFromDrive();
    window.addEventListener('online', relist);
    return () => window.removeEventListener('online', relist);
  });

  $effect(() => {
    if (downloadableCatalog.count === 0 && catalogModalOpen) {
      catalogModalOpen = false;
    }
  });

  function openBookDetail(row: AvailableDriveBook): void {
    selectedBook = row;
    modalOpen = true;
  }

  function closeBookDetail(): void {
    modalOpen = false;
    selectedBook = null;
  }

  function openCatalogModal(): void {
    catalogModalOpen = true;
  }

  async function handleDownload(bookId: string): Promise<void> {
    try {
      await downloadBook(bookId);
    } catch {
      return;
    }
    if (downloadableCatalog.error || downloadableCatalog.books.some((b) => b.id === bookId)) return;
    if (selectedBook?.id === bookId) {
      closeBookDetail();
    }
    playUiSound('milestone');
    onDownloaded?.();
  }
</script>

{#if downloadableCatalog.loadError && downloadableCatalog.books.length === 0}
  <!--
    The failure banner must be reachable when the load failed and the list is
    EMPTY. It used to render inside the `books.length > 0` block below, which the
    empty case by definition skips — so the error the store stored could never be
    shown, and the section simply vanished. This is the contract's governing rule
    (READER-AND-SYNC-CONTRACT.md §3.1): a failure is stored and never shown.

    It reads `loadError` (a listing failure), not `error`: the latter also carries
    the "not connected" copy, and a user who never connected Drive must not be
    told the library is broken.
  -->
  <section
    class="mt-6 rounded-(--radius-2xl) border border-(--color-error)/30 bg-(--color-error)/10 p-4"
  >
    <div class="flex items-start gap-2 text-xs text-(--color-error)">
      <span class="flex-1">{downloadableCatalog.loadError}</span>
      <button
        type="button"
        class="shrink-0 text-(--color-error) transition-opacity hover:opacity-80"
        onclick={() => {
          downloadErrorDismissed = true;
          downloadableCatalog.clearLoadError();
        }}
        aria-label={t('shelf.closeAria')}
      >
        <svg
          class="h-3.5 w-3.5"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          stroke-width="2"
        >
          <path d="M18 6L6 18M6 6l12 12"></path>
        </svg>
      </button>
    </div>
  </section>
{/if}

{#if downloadableCatalog.books.length > 0}
  <section
    class="mt-6 rounded-(--radius-2xl) border border-(--color-border) bg-(--color-bg-panel) p-4 shadow-(--shadow-section)"
  >
    <header class="mb-3 flex flex-wrap items-center justify-between gap-2">
      <div class="flex min-w-0 items-center gap-2.5">
        <span class={`h-4 ${headingMarker}`} aria-hidden="true"></span>
        <h2 class="m-0 flex items-center gap-2 text-sm font-semibold text-(--color-primary)">
          <span>{t('shelf.availableDevices')}</span>
          <span
            class="rounded-full bg-(--color-accent-soft) px-2 py-0.5 text-micro font-semibold text-(--color-accent) tabular-nums"
          >
            {downloadableCatalog.count}
          </span>
        </h2>
      </div>

      <button
        type="button"
        data-testid="shelf-downloads-see-all"
        onclick={openCatalogModal}
        class={`inline-flex items-center gap-1.5 rounded-full px-3 py-1.5 text-xs font-semibold transition-colors duration-150 ${focusRing} ${
          hasMoreBooks
            ? 'border border-(--color-brand)/35 bg-(--color-brand-soft) text-(--color-brand-text) hover:border-(--color-brand)/60 hover:bg-(--color-brand)/20'
            : 'border border-transparent text-(--color-text-muted) hover:bg-(--color-surface-hover) hover:text-(--color-primary)'
        }`}
      >
        <span>{t('shelf.seeAllRemote', { count: downloadableCatalog.count })}</span>
        <ArrowRight class="size-3.5 shrink-0" aria-hidden="true" />
      </button>
    </header>

    {#if downloadableCatalog.offline}
      <p class="-mt-1 mb-3 text-xs text-(--color-text-muted)">
        {t('shelf.downloadNeedsConnection')}
      </p>
    {/if}

    {#if downloadableCatalog.error && !downloadErrorDismissed}
      <div
        class="mb-3 flex items-start gap-2 rounded-lg border border-(--color-error)/30 bg-(--color-error)/10 px-3 py-2 text-xs text-(--color-error)"
      >
        <span class="flex-1">{downloadableCatalog.error}</span>
        <button
          type="button"
          class="shrink-0 text-(--color-error) transition-opacity hover:opacity-80"
          onclick={() => {
            downloadErrorDismissed = true;
            downloadableCatalog.clearDownloadError();
          }}
          aria-label={t('shelf.closeAria')}
        >
          <svg
            class="h-3.5 w-3.5"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
          >
            <path d="M18 6L6 18M6 6l12 12"></path>
          </svg>
        </button>
      </div>
    {/if}

    <ul
      class="m-0 grid list-none grid-cols-1 gap-3 p-0 md:grid-cols-2"
      data-testid="shelf-downloads-preview"
    >
      {#each previewBooks as row (row.id)}
        <li>
          <RemoteBookCard
            book={row}
            {t}
            isDownloading={downloadableCatalog.isDownloading.has(row.id)}
            offline={downloadableCatalog.offline}
            testIdPrefix="remote-book-card"
            onSelect={openBookDetail}
            onDownload={handleDownload}
          />
        </li>
      {/each}
    </ul>
  </section>
{/if}

<ShelfRemoteCatalogModal
  bind:open={catalogModalOpen}
  books={downloadableCatalog.books}
  {t}
  isDownloading={downloadableCatalog.isDownloading}
  offline={downloadableCatalog.offline}
  downloadError={downloadErrorDismissed ? null : downloadableCatalog.error}
  onSelectBook={openBookDetail}
  onDownload={handleDownload}
/>

<ShelfRemoteDetailModal
  bind:open={modalOpen}
  book={selectedBook}
  {t}
  isDownloading={selectedBook ? downloadableCatalog.isDownloading.has(selectedBook.id) : false}
  offline={downloadableCatalog.offline}
  downloadError={downloadableCatalog.error}
  onClose={closeBookDetail}
  onDownload={handleDownload}
/>

<DriveConnectPrompt {t} />
