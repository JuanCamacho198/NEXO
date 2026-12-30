<script lang="ts">
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import FilterChip from '$lib/shared/ui/forms/FilterChip.svelte';
  import SearchBar from '$lib/shared/ui/navigation/SearchBar.svelte';
  import { sanitizeCloudBookTitle } from '$lib/stores/cloudCatalogListing';
  import type { AvailableDriveBook } from '$lib/stores/downloadableCatalog.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import RemoteBookCard from './RemoteBookCard.svelte';

  const FORMAT_PRIORITY: readonly string[] = ['epub', 'pdf', 'cbz'];

  type Props = {
    open: boolean;
    books: readonly AvailableDriveBook[];
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    isDownloading: ReadonlySet<string>;
    offline?: boolean;
    downloadError?: string | null;
    onSelectBook: (book: AvailableDriveBook) => void;
    onDownload: (bookId: string) => void | Promise<void>;
    onClose?: () => void;
  };

  let {
    open = $bindable(),
    books,
    t,
    isDownloading,
    offline = false,
    downloadError = null,
    onSelectBook,
    onDownload,
    onClose,
  }: Props = $props();

  let searchQuery = $state('');
  let selectedFormat = $state<string>('all');

  function normalizeSearchText(value: string): string {
    return value
      .normalize('NFD')
      .replace(/[\u0300-\u036f]/g, '')
      .toLowerCase();
  }

  const availableFormats = $derived.by<string[]>(() => {
    const present = new Set<string>();
    for (const book of books) {
      const normalized = book.ext.trim().toLowerCase();
      if (normalized) present.add(normalized);
    }
    return [...present].sort((a, b) => {
      const ia = FORMAT_PRIORITY.indexOf(a);
      const ib = FORMAT_PRIORITY.indexOf(b);
      if (ia !== -1 && ib !== -1) return ia - ib;
      if (ia !== -1) return -1;
      if (ib !== -1) return 1;
      return a.localeCompare(b);
    });
  });

  const showFormatChips = $derived(availableFormats.length > 1);

  const filteredBooks = $derived.by<AvailableDriveBook[]>(() => {
    const needle = normalizeSearchText(searchQuery.trim());
    return books.filter((book) => {
      const ext = book.ext.trim().toLowerCase();
      if (selectedFormat !== 'all' && ext !== selectedFormat) return false;
      if (!needle) return true;
      const title = normalizeSearchText(sanitizeCloudBookTitle(book.displayTitle));
      const author = normalizeSearchText(book.author ?? '');
      const device = normalizeSearchText(book.sourceDevice ?? '');
      return title.includes(needle) || author.includes(needle) || device.includes(needle);
    });
  });

  const isFiltered = $derived(searchQuery.trim().length > 0 || selectedFormat !== 'all');

  $effect(() => {
    if (!open) {
      searchQuery = '';
      selectedFormat = 'all';
    }
  });

  $effect(() => {
    if (selectedFormat !== 'all' && !availableFormats.includes(selectedFormat)) {
      selectedFormat = 'all';
    }
  });

  function clearFilters(): void {
    searchQuery = '';
    selectedFormat = 'all';
  }

  function handleClose(): void {
    open = false;
    onClose?.();
  }
</script>

<Modal
  bind:open
  title={t('shelf.availableDevices')}
  size="xl"
  onOpenChange={(nextOpen) => {
    if (!nextOpen) onClose?.();
  }}
>
  {#snippet children()}
    <div class="flex flex-col gap-4" data-testid="remote-catalog-modal-body">
      <div class="flex flex-col gap-3">
        <SearchBar
          bind:value={searchQuery}
          placeholder={t('shelf.remoteCatalogSearchPlaceholder')}
          ariaLabel={t('shelf.remoteCatalogSearchAria')}
          clearLabel={t('shelf.remoteCatalogClearSearch')}
          data-testid="remote-catalog-search"
        />

        <div class="flex flex-wrap items-center justify-between gap-2">
          {#if showFormatChips}
            <div
              class="flex flex-wrap items-center gap-2"
              role="group"
              aria-label={t('shelf.remoteCatalogFilterAria')}
              data-testid="remote-catalog-format-filters"
            >
              <FilterChip
                selected={selectedFormat === 'all'}
                data-testid="remote-catalog-filter-all"
                onclick={() => {
                  selectedFormat = 'all';
                }}
              >
                {t('shelf.remoteCatalogFilterAll')}
              </FilterChip>
              {#each availableFormats as fmt (fmt)}
                <FilterChip
                  selected={selectedFormat === fmt}
                  data-testid={`remote-catalog-filter-${fmt}`}
                  onclick={() => {
                    selectedFormat = fmt;
                  }}
                >
                  {fmt.toUpperCase()}
                </FilterChip>
              {/each}
            </div>
          {/if}

          <p
            class="m-0 ml-auto text-xs text-(--color-text-muted) tabular-nums"
            data-testid="remote-catalog-count"
          >
            {t('shelf.remoteCatalogShowing', {
              shown: filteredBooks.length,
              total: books.length,
            })}
          </p>
        </div>
      </div>

      {#if offline}
        <p class="m-0 text-xs text-(--color-text-muted)">
          {t('shelf.downloadNeedsConnection')}
        </p>
      {/if}

      {#if downloadError}
        <p
          role="alert"
          class="m-0 rounded-lg border border-(--color-error)/30 bg-(--color-error)/10 px-3 py-2 text-xs text-(--color-error)"
        >
          {downloadError}
        </p>
      {/if}

      {#if filteredBooks.length === 0}
        <div
          class="rounded-(--radius-xl) border border-(--color-edge) bg-(--color-surface-subtle) px-6 py-10 text-center"
          data-testid="remote-catalog-empty"
        >
          <p class="m-0 text-sm font-semibold text-(--color-primary)">
            {t('shelf.remoteCatalogNoResults')}
          </p>
          <p class="mt-1 mb-0 text-xs text-(--color-text-muted)">
            {t('shelf.remoteCatalogNoResultsHint')}
          </p>
          {#if isFiltered}
            <Button variant="secondary" size="sm" class="mt-4" onclick={clearFilters}>
              {t('library.clearFilters')}
            </Button>
          {/if}
        </div>
      {:else}
        <ul
          class="m-0 grid list-none grid-cols-1 gap-3 p-0 md:grid-cols-2"
          data-testid="remote-catalog-list"
        >
          {#each filteredBooks as row (row.id)}
            <li>
              <RemoteBookCard
                book={row}
                {t}
                isDownloading={isDownloading.has(row.id)}
                {offline}
                testIdPrefix="remote-catalog-card"
                onSelect={onSelectBook}
                {onDownload}
              />
            </li>
          {/each}
        </ul>
      {/if}
    </div>
  {/snippet}

  {#snippet footer()}
    <Button size="sm" variant="ghost" onclick={handleClose}>
      {t('common.close')}
    </Button>
  {/snippet}
</Modal>
