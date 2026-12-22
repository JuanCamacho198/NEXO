<script lang="ts">
  import { ChevronDown, Download, X } from 'lucide-svelte';
  import { i18n } from '$lib/shared/i18n';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type {
    CatalogLanguageCode,
    CatalogSortOrder,
    CatalogSourceInfo,
    DiscoverFormatFilter,
    DiscoverLanguageFilter,
  } from '$lib/shared/services/catalog';
  import { ALL_SOURCES, type DiscoverSourceFilter } from './discoverSourceFilter';
  import { providerLabel } from './discoverProviderLabel';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  const LANGUAGE_OPTIONS: ReadonlyArray<{ code: CatalogLanguageCode; label: string }> = [
    { code: 'es', label: 'Español' },
    { code: 'en', label: 'English' },
    { code: 'fr', label: 'Français' },
    { code: 'de', label: 'Deutsch' },
    { code: 'pt', label: 'Português' },
    { code: 'it', label: 'Italiano' },
  ];

  const FORMAT_OPTIONS: ReadonlyArray<{
    value: Exclude<DiscoverFormatFilter, 'all'>;
    label: string;
  }> = [
    { value: 'epub', label: 'EPUB' },
    { value: 'pdf', label: 'PDF' },
    { value: 'html', label: 'HTML' },
    { value: 'txt', label: 'TXT' },
  ];

  let {
    t,
    sources,
    language,
    selectedSource,
    downloadableOnly,
    format,
    sort,
    showSort = false,
    activeFilterCount = 0,
    onLanguageChange,
    onSourceChange,
    onDownloadableOnlyChange,
    onFormatChange,
    onSortChange,
    onClearFilters,
  }: {
    t: Translate;
    sources: readonly CatalogSourceInfo[];
    language: DiscoverLanguageFilter;
    selectedSource: DiscoverSourceFilter;
    downloadableOnly: boolean;
    format: DiscoverFormatFilter;
    sort: CatalogSortOrder;
    showSort?: boolean;
    activeFilterCount?: number;
    onLanguageChange: (language: DiscoverLanguageFilter) => void;
    onSourceChange: (source: DiscoverSourceFilter) => void;
    onDownloadableOnlyChange: (enabled: boolean) => void;
    onFormatChange: (format: DiscoverFormatFilter) => void;
    onSortChange: (sort: CatalogSortOrder) => void;
    onClearFilters: () => void;
  } = $props();

  const localeStore = i18n.locale;

  /** Put the app's current locale language first so the reader's primary language is one click away. */
  const orderedLanguages = $derived.by(() => {
    const current = $localeStore;
    const primary = LANGUAGE_OPTIONS.find((opt) => opt.code === current);
    if (!primary) return LANGUAGE_OPTIONS;
    return [primary, ...LANGUAGE_OPTIONS.filter((opt) => opt.code !== current)];
  });

  const selectBase =
    'h-8 appearance-none rounded-full border pl-3 pr-7 text-xs font-medium transition-[background-color,border-color,color] duration-(--duration-fast) ease-(--ease-smooth) cursor-pointer focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-background)';
  const selectIdle =
    'border-(--color-edge) bg-(--color-home-card) text-(--color-secondary) hover:border-(--color-edge-strong) hover:text-(--color-primary)';
  const selectActive = 'border-(--color-brand)/60 bg-(--color-brand-soft) text-(--color-primary)';

  function handleLanguageSelect(event: Event): void {
    const value = (event.currentTarget as HTMLSelectElement).value as DiscoverLanguageFilter;
    onLanguageChange(value);
  }

  function handleSourceSelect(event: Event): void {
    const value = (event.currentTarget as HTMLSelectElement).value;
    onSourceChange(value === '' ? ALL_SOURCES : value);
  }

  function handleFormatSelect(event: Event): void {
    const value = (event.currentTarget as HTMLSelectElement).value as DiscoverFormatFilter;
    onFormatChange(value);
  }

  function handleSortSelect(event: Event): void {
    const value = (event.currentTarget as HTMLSelectElement).value as CatalogSortOrder;
    onSortChange(value);
  }
</script>

<div
  role="region"
  aria-label={t('discover.filter.barAria')}
  class="flex flex-wrap items-center gap-2"
>
  <!-- Language dropdown -->
  <div class="relative inline-flex items-center">
    <select
      aria-label={t('discover.filter.languageLabel')}
      value={language}
      onchange={handleLanguageSelect}
      class="{selectBase} {language !== 'all' ? selectActive : selectIdle}"
    >
      <option value="all">{t('discover.filter.languageAll')}</option>
      {#each orderedLanguages as option (option.code)}
        <option value={option.code}>{option.label}</option>
      {/each}
    </select>
    <ChevronDown
      class="pointer-events-none absolute right-2.5 size-3.5 text-(--color-text-muted)"
      aria-hidden="true"
    />
  </div>

  <!-- Source dropdown -->
  {#if sources.length > 0}
    <div class="relative inline-flex items-center">
      <select
        aria-label={t('discover.filter.sourceLabel')}
        value={selectedSource ?? ''}
        onchange={handleSourceSelect}
        class="{selectBase} {selectedSource !== ALL_SOURCES ? selectActive : selectIdle}"
      >
        <option value="">{t('discover.sourceFilter.all')}</option>
        {#each sources as source (source.sourceId)}
          <option value={source.sourceId}>{providerLabel(source.sourceId)}</option>
        {/each}
      </select>
      <ChevronDown
        class="pointer-events-none absolute right-2.5 size-3.5 text-(--color-text-muted)"
        aria-hidden="true"
      />
    </div>
  {/if}

  <!-- Downloadable-only 1-click toggle pill -->
  <button
    type="button"
    aria-pressed={downloadableOnly}
    onclick={() => onDownloadableOnlyChange(!downloadableOnly)}
    class="inline-flex h-8 shrink-0 cursor-pointer items-center gap-1.5 rounded-full border px-3 text-xs font-medium whitespace-nowrap transition-[background-color,border-color,color] duration-(--duration-fast) ease-(--ease-smooth) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-background) {downloadableOnly
      ? selectActive
      : selectIdle}"
  >
    <Download class="size-3.5 shrink-0" aria-hidden="true" />
    {t('discover.filter.downloadableOnly')}
  </button>

  <!-- Format dropdown -->
  <div class="relative inline-flex items-center">
    <select
      aria-label={t('discover.filter.formatLabel')}
      value={format}
      onchange={handleFormatSelect}
      class="{selectBase} {format !== 'all' ? selectActive : selectIdle}"
    >
      <option value="all">{t('discover.filter.formatAll')}</option>
      {#each FORMAT_OPTIONS as option (option.value)}
        <option value={option.value}>{option.label}</option>
      {/each}
    </select>
    <ChevronDown
      class="pointer-events-none absolute right-2.5 size-3.5 text-(--color-text-muted)"
      aria-hidden="true"
    />
  </div>

  <!-- Sort dropdown (search results and opened sections only, never home rails) -->
  {#if showSort}
    <div class="relative inline-flex items-center">
      <select
        aria-label={t('discover.filter.sortLabel')}
        value={sort}
        onchange={handleSortSelect}
        class="{selectBase} {sort !== 'relevance' ? selectActive : selectIdle}"
      >
        <option value="relevance">{t('discover.filter.sortRelevance')}</option>
        <option value="popular">{t('discover.filter.sortPopular')}</option>
        <option value="newest">{t('discover.filter.sortNewest')}</option>
      </select>
      <ChevronDown
        class="pointer-events-none absolute right-2.5 size-3.5 text-(--color-text-muted)"
        aria-hidden="true"
      />
    </div>
  {/if}

  <!-- Discreet Clear button shown only when at least one filter is active -->
  {#if activeFilterCount > 0}
    <button
      type="button"
      onclick={onClearFilters}
      class="inline-flex h-8 shrink-0 cursor-pointer items-center gap-1 rounded-full px-2.5 text-xs font-medium text-(--color-text-muted) transition-colors duration-(--duration-fast) hover:bg-(--color-surface-subtle) hover:text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-background)"
    >
      <X class="size-3.5 shrink-0" aria-hidden="true" />
      {t('discover.filter.clear')}
    </button>
  {/if}
</div>
