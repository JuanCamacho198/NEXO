<script lang="ts">
  import Download from 'lucide-svelte/icons/download';
  import X from 'lucide-svelte/icons/x';
  import { i18n } from '$lib/shared/i18n';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import FilterChip from '$lib/shared/ui/forms/FilterChip.svelte';
  import Dropdown, { type Option } from '$lib/shared/ui/navigation/Dropdown.svelte';
  import type {
    CatalogLanguageCode,
    CatalogSortOrder,
    CatalogSourceInfo,
    DiscoverFormatFilter,
    DiscoverLanguageFilter,
  } from '$lib/shared/services/catalog';
  import {
    ALL_SOURCES,
    canonicalSourceFilterId,
    unifyCatalogSources,
    type DiscoverSourceFilter,
  } from './discoverSourceFilter';
  import { ALL_MEDIA, type DiscoverMediaFilter } from './discoverMediaFilter';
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
    mediaFilter = ALL_MEDIA,
    showMediaFilter = true,
    language,
    selectedSource,
    downloadableOnly,
    format,
    sort,
    showSort = false,
    activeFilterCount = 0,
    onMediaChange = () => {},
    onLanguageChange,
    onSourceChange,
    onDownloadableOnlyChange,
    onFormatChange,
    onSortChange,
    onClearFilters,
  }: {
    t: Translate;
    sources: readonly CatalogSourceInfo[];
    mediaFilter?: DiscoverMediaFilter;
    /** Hide the inline media dropdown when DiscoverScreen renders the top media pill tabs. */
    showMediaFilter?: boolean;
    language: DiscoverLanguageFilter;
    selectedSource: DiscoverSourceFilter;
    downloadableOnly: boolean;
    format: DiscoverFormatFilter;
    sort: CatalogSortOrder;
    showSort?: boolean;
    activeFilterCount?: number;
    onMediaChange?: (media: DiscoverMediaFilter) => void;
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

  const mediaOptions: Option[] = $derived([
    { value: 'all', label: t('discover.filter.mediaAll') },
    { value: 'book', label: t('discover.filter.mediaBooks') },
    { value: 'audiobook', label: t('discover.filter.mediaAudiobooks') },
  ]);

  const languageOptions: Option[] = $derived([
    { value: 'all', label: t('discover.filter.languageAll') },
    ...orderedLanguages.map((opt) => ({ value: opt.code, label: opt.label })),
  ]);

  const unifiedSources = $derived(unifyCatalogSources(sources));
  const normalizedSelectedSource = $derived(
    selectedSource ? canonicalSourceFilterId(selectedSource) : '',
  );

  const sourceOptions: Option[] = $derived([
    { value: '', label: t('discover.sourceFilter.all') },
    ...unifiedSources.map((source) => ({
      value: source.sourceId,
      label: providerLabel(source.sourceId),
    })),
  ]);

  const formatOptions: Option[] = $derived([
    { value: 'all', label: t('discover.filter.formatAll') },
    ...FORMAT_OPTIONS.map((opt) => ({ value: opt.value, label: opt.label })),
  ]);

  const sortOptions: Option[] = $derived([
    { value: 'relevance', label: t('discover.filter.sortRelevance') },
    { value: 'popular', label: t('discover.filter.sortPopular') },
    { value: 'newest', label: t('discover.filter.sortNewest') },
  ]);
</script>

<div
  role="region"
  aria-label={t('discover.filter.barAria')}
  class="flex flex-wrap items-center gap-2"
>
  <!-- Media type dropdown (All / Books / Audiobooks) — hidden when top pills are shown -->
  {#if showMediaFilter}
    <Dropdown
      variant="pill"
      active={mediaFilter !== ALL_MEDIA}
      aria-label={t('discover.filter.mediaLabel')}
      data-testid="discover-filter-media"
      options={mediaOptions}
      value={mediaFilter}
      onchange={({ value }) => onMediaChange(value as DiscoverMediaFilter)}
    />
  {/if}

  <!-- Language dropdown -->
  <Dropdown
    variant="pill"
    active={language !== 'all'}
    aria-label={t('discover.filter.languageLabel')}
    data-testid="discover-filter-language"
    options={languageOptions}
    value={language}
    onchange={({ value }) => onLanguageChange(value as DiscoverLanguageFilter)}
  />

  <!-- Source dropdown -->
  {#if unifiedSources.length > 0}
    <Dropdown
      variant="pill"
      active={selectedSource !== ALL_SOURCES}
      aria-label={t('discover.filter.sourceLabel')}
      data-testid="discover-filter-source"
      options={sourceOptions}
      value={normalizedSelectedSource}
      onchange={({ value }) => onSourceChange(value === '' ? ALL_SOURCES : value)}
    />
  {/if}

  <!-- Downloadable-only 1-click toggle pill -->
  <FilterChip
    selected={downloadableOnly}
    onclick={() => onDownloadableOnlyChange(!downloadableOnly)}
    data-testid="discover-filter-downloadable"
    class="inline-flex cursor-pointer items-center gap-1.5 px-3! text-xs!"
  >
    <Download class="size-3.5 shrink-0" aria-hidden="true" />
    {t('discover.filter.downloadableOnly')}
  </FilterChip>

  <!-- Format dropdown (eBooks only; hidden when browsing Audiobooks) -->
  {#if mediaFilter !== 'audiobook'}
    <Dropdown
      variant="pill"
      active={format !== 'all'}
      aria-label={t('discover.filter.formatLabel')}
      data-testid="discover-filter-format"
      options={formatOptions}
      value={format}
      onchange={({ value }) => onFormatChange(value as DiscoverFormatFilter)}
    />
  {/if}

  <!-- Sort dropdown (search results and opened sections only, never home rails) -->
  {#if showSort}
    <Dropdown
      variant="pill"
      active={sort !== 'relevance'}
      aria-label={t('discover.filter.sortLabel')}
      data-testid="discover-filter-sort"
      options={sortOptions}
      value={sort}
      onchange={({ value }) => onSortChange(value as CatalogSortOrder)}
    />
  {/if}

  <!-- Discreet Clear button shown only when at least one filter is active -->
  {#if activeFilterCount > 0}
    <Button
      variant="ghost"
      size="sm"
      onclick={onClearFilters}
      data-testid="discover-filter-clear"
      class="h-8 px-2.5! text-xs! text-(--color-text-muted) hover:text-(--color-primary)"
    >
      {#snippet leadingIcon()}
        <X class="size-3.5 shrink-0" aria-hidden="true" />
      {/snippet}
      {t('discover.filter.clear')}
    </Button>
  {/if}
</div>
