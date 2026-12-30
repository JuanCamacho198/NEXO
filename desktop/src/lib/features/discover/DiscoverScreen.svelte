<script lang="ts">
  import BookOpen from 'lucide-svelte/icons/book-open';
  import Headphones from 'lucide-svelte/icons/headphones';
  import Shuffle from 'lucide-svelte/icons/shuffle';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import FilterChip from '$lib/shared/ui/forms/FilterChip.svelte';
  import { coverGrid, focusRing, railGrid } from '$lib/shared/ui/emberStyles';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import { i18n } from '$lib/shared/i18n';
  import { discoverState, filterBooksByChip } from './DiscoverDomainState.svelte';
  import { discoverErrorKey } from './discoverErrorCopy';
  import {
    DISCOVER_RAIL_LIMIT,
    railMediaTypeOf,
    selectAndOrderVisibleRails,
    type DiscoverRailSpec,
  } from './railPlan';
  import type { DiscoverMediaFilter } from './discoverMediaFilter';
  import { TOPIC_ROTATION, type TopicRailEntry } from './railRotation';
  import { collectOwnedCatalogIds, rankRailBooksForUser } from './discoverRailRanking';
  import type { DiscoverRailState } from './DiscoverRailsDomainState.svelte';
  import {
    BUILTIN_GUTENDEX,
    BUILTIN_INTERNET_ARCHIVE,
    BUILTIN_INTERNET_ARCHIVE_EBOOKS,
    addonSourceIdOf,
    type CatalogBook,
    type CatalogErrorCode,
    type CatalogLanguageCode,
    type CatalogSourceInfo,
  } from '$lib/shared/services/catalog';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
  import type { ReaderBook } from '$lib/shared/types';
  import { openableCatalogBook } from './discoverLibraryMatch';
  import { addonsState } from '$lib/features/addons/addonsStore.svelte';
  import { createDiscoverAddonReadSheet } from './discoverAddonAccess';
  import DiscoverCard from './DiscoverCard.svelte';
  import DiscoverDetail from './DiscoverDetail.svelte';
  import DiscoverFilterBar from './DiscoverFilterBar.svelte';
  import DiscoverHero from './DiscoverHero.svelte';
  import DiscoverOfflineState from './DiscoverOfflineState.svelte';
  import DiscoverRailSection from './DiscoverRailSection.svelte';
  import DiscoverSkeletonCard from './DiscoverSkeletonCard.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  /** Read model of the rail-scoped browse view (`DiscoverRailState` re-exported). */
  type ScopeView = {
    titleKey: MessageKey;
    kind: 'term';
    books: CatalogBook[];
    error: CatalogErrorCode | null;
    atDepthCap: boolean;
  };

  let {
    t,
    onOpenBook,
    onGoToLibrary,
  }: { t: Translate; onOpenBook?: (book: ReaderBook) => void; onGoToLibrary?: () => void } =
    $props();

  /** Live source count for the hero pill (`En línea · N fuentes`). */
  let sourceCount = $state(0);
  /**
   * Build-dependent source set (key-gated built-ins, runtime addons), read once
   * here and shared by the hero pill count and the source filter row — the row
   * never issues a second `listSources()`.
   */
  let sources = $state<CatalogSourceInfo[]>([]);
  /** Selected trending chip; filters loaded rails client-side only (no catalog call). */
  let selectedChip = $state<string | null>(null);

  /**
   * Library row holding the open catalog detail, if any. A row with no usable
   * file path (the file vanished) does not count, so the Download CTA stays
   * available instead of offering "Open book" on a missing file. Reacts to both
   * the open detail and `libraryState.books`, so the CTA flips to the in-library
   * state as soon as a post-import refresh lands.
   */
  const libraryBook = $derived(
    discoverState.detail ? openableCatalogBook(libraryState.books, discoverState.detail.id) : null,
  );

  function openLibraryBook(): void {
    if (libraryBook) onOpenBook?.(libraryBook);
  }

  async function startListeningNow(): Promise<void> {
    const bookId = await discoverState.listenNow();
    if (!bookId) return;
    const book = libraryState.getBookById(bookId);
    if (book) onOpenBook?.(book);
  }

  const addonReadSheet = createDiscoverAddonReadSheet((key) => t(key));
  let openedAddonDetailKey: string | null = null;

  $effect(() => {
    const detail = discoverState.detail;
    const status = discoverState.detailStatus;
    const addonId = detail !== null ? addonSourceIdOf(detail.provider) : null;
    if (status !== 'loaded' || detail === null || addonId === null) {
      if (openedAddonDetailKey !== null) {
        openedAddonDetailKey = null;
        addonReadSheet.close();
      }
      return;
    }
    const key = `${detail.id}::${addonId}`;
    if (key === openedAddonDetailKey) return;
    openedAddonDetailKey = key;
    void addonReadSheet.open(detail, addonId);
  });

  async function loadRails(): Promise<void> {
    await discoverState.ensureRailsLoaded();
    sources = discoverState.refreshSources();
    sourceCount = sources.length;
  }

  const MEDIA_TABS: ReadonlyArray<{ value: DiscoverMediaFilter; labelKey: MessageKey }> = [
    { value: 'all', labelKey: 'discover.filter.mediaAll' },
    { value: 'book', labelKey: 'discover.filter.mediaBooks' },
    { value: 'audiobook', labelKey: 'discover.filter.mediaAudiobooks' },
  ];

  // Keep the app-language audiobook rail synced to the UI locale (ES / EN).
  $effect(() => {
    const appLang: CatalogLanguageCode = $localeStore === 'es' ? 'es' : 'en';
    discoverState.setAppLanguage(appLang);
  });

  // Cold start: the read sheet's addon-name port reads `addonsState.installed`,
  // otherwise refreshed only when the Addons screen mounts. One startup read
  // here keeps the sheet header showing the real addon name. The effect reads
  // no reactive state, so it runs once.
  $effect(() => {
    void addonsState.refresh();
  });

  // Browse-first load: every rail resolves through an explicit featured ordering
  // or a non-empty term search, and each rail fails without affecting the others.
  $effect(() => {
    void loadRails();
  });

  // Search pagination and term-scope paging follow the main-content scroller
  // (this screen owns no internal scroll container — `#main-content` is the
  // single scroller).
  $effect(() => {
    const scroller = document.getElementById('main-content');
    if (!scroller) return;
    const onScroll = (): void => {
      if (scroller.scrollTop + scroller.clientHeight < scroller.scrollHeight - 240) return;
      const scope = discoverState.railsState.scope;
      if (scope && scope.kind === 'term') {
        void discoverState.loadRailScopeNextPage();
        return;
      }
      if (discoverState.query.trim() === '') return;
      void discoverState.loadNextPage();
    };
    scroller.addEventListener('scroll', onScroll);
    return () => scroller.removeEventListener('scroll', onScroll);
  });

  /** Search branch is active once a query produced non-idle search state. */
  const searchActive = $derived(
    discoverState.query.trim() !== '' && discoverState.status !== 'idle',
  );
  const resultsBranchActive = $derived(searchActive);

  const showSearchGrid = $derived(
    resultsBranchActive &&
      (discoverState.status === 'loaded' || discoverState.status === 'loadingMore'),
  );

  const localeStore = i18n.locale;

  /**
   * App language preference for rail ranking: active only when the user has
   * not chosen an explicit language filter (an explicit filter already narrows
   * to that language).
   */
  const preferredRailLanguage = $derived(
    discoverState.languageFilter === 'all' ? $localeStore : null,
  );

  /** Catalog ids already downloaded in the user's library (pushed to rail end). */
  const ownedCatalogIds = $derived(collectOwnedCatalogIds(libraryState.books));

  /** Active topic terms currently displayed on the rotating shelves. */
  const activeTopicTerms = $derived(
    new Set(
      discoverState.railsState.specs
        .filter((spec): spec is Extract<typeof spec, { kind: 'topic' }> => spec.kind === 'topic')
        .map((spec) => spec.term),
    ),
  );

  /** i18n titles parallel to the index-stable rail plan (en + es resolve here). */
  const railTitles = $derived(discoverState.railsState.specs.map((spec) => t(spec.titleKey)));

  /**
   * Per-rail render is never gated on an all-rails-settled condition: fast
   * rails render while slow ones are still `Loading`, eBook rails cap at 5
   * (2 Gutendex + 3 others, with automatic silent promotion when Gutendex fails
   * or lags), and in `Todos` view eBook and audiobook rails interleave for
   * variety.
   */
  const evaluatedRails = $derived(
    discoverState.rails.map((rail, index) => {
      const spec = discoverState.railsState.specs[index]!;
      if (rail.kind !== 'Loaded') return { index, spec, state: rail, books: [] as CatalogBook[] };
      const chipFiltered = filterBooksByChip(rail.books, selectedChip);
      const filtered = discoverState.applyClientFilters(chipFiltered);
      if (filtered.length === 0) {
        return { index, spec, state: { kind: 'Hidden' } as DiscoverRailState, books: [] };
      }
      return {
        index,
        spec,
        state: rail,
        books: rankRailBooksForUser(filtered, preferredRailLanguage, ownedCatalogIds),
      };
    }),
  );

  const visibleRails = $derived(
    selectAndOrderVisibleRails(evaluatedRails, discoverState.mediaFilter),
  );

  const filteredSearchBooks = $derived(discoverState.applyClientFilters(discoverState.books));

  const totalActiveFilters = $derived(
    discoverState.activeFilterCount + (selectedChip !== null ? 1 : 0),
  );

  const activeMediaRails = $derived(
    discoverState.rails.filter((_, idx) => {
      const spec = discoverState.railsState.specs[idx];
      if (!spec) return false;
      return (
        discoverState.mediaFilter === 'all' || railMediaTypeOf(spec) === discoverState.mediaFilter
      );
    }),
  );

  const allRailsHiddenByFilters = $derived(
    totalActiveFilters > 0 &&
      activeMediaRails.length > 0 &&
      activeMediaRails.every((rail) => rail.kind !== 'Loading' && rail.kind !== 'Error') &&
      visibleRails.length === 0,
  );

  const isInitialRailsLoading = $derived(
    discoverState.railsState.isInitialRailsLoadingFor(discoverState.mediaFilter),
  );

  const allRailsFailed = $derived(
    discoverState.railsState.allRailsFailedFor(discoverState.mediaFilter),
  );

  function openRailScope(index: number): void {
    const spec = discoverState.railsState.specs[index];
    if (!spec) return;
    if (spec.kind === 'topic') {
      void discoverState.openRailScope({
        kind: 'term',
        term: spec.term,
        titleKey: spec.titleKey,
        sourceId: BUILTIN_GUTENDEX,
        // The shelf was built from `?topic=`; "Ver todo" must keep asking that.
        topic: true,
      });
      return;
    }
    if (spec.kind === 'source' && spec.sourceId === BUILTIN_INTERNET_ARCHIVE_EBOOKS) {
      void discoverState.openRailScope({
        kind: 'term',
        term: '',
        titleKey: spec.titleKey,
        sourceId: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
      });
      return;
    }
    if (spec.kind === 'audiobook') {
      const appLang: CatalogLanguageCode = $localeStore === 'es' ? 'es' : 'en';
      void discoverState.openRailScope({
        kind: 'term',
        term: spec.term ?? '',
        titleKey: spec.titleKey,
        sourceId: spec.sourceId,
        ...(spec.audiobookKind === 'topic' ? { fallbackSourceId: BUILTIN_INTERNET_ARCHIVE } : {}),
        ...(spec.audiobookKind === 'language' ? { languageOverride: appLang } : {}),
      });
    }
  }

  function openTopicGenre(entry: TopicRailEntry): void {
    void discoverState.openRailScope({
      kind: 'term',
      term: entry.term,
      titleKey: entry.titleKey,
      sourceId: BUILTIN_GUTENDEX,
      topic: true,
    });
  }

  function railHasScope(spec: DiscoverRailSpec): boolean {
    if (spec.kind === 'topic') return true;
    if (spec.kind === 'source' && spec.sourceId === BUILTIN_INTERNET_ARCHIVE_EBOOKS) return true;
    return spec.kind === 'audiobook';
  }

  const scopeView = $derived.by<ScopeView | null>(() => {
    const scope = discoverState.railsState.scope;
    if (!scope) return null;
    return {
      titleKey: scope.titleKey,
      kind: scope.kind,
      books: discoverState.applyClientFilters(discoverState.railsState.scopeBooks),
      error: discoverState.railsState.scopeError,
      atDepthCap: discoverState.railsState.scopeAtDepthCap,
    };
  });

  const showOffline = $derived(
    !discoverState.isOnline && discoverState.rails.every((rail) => rail.kind !== 'Loaded'),
  );

  function clearAllFilters(): void {
    selectedChip = null;
    discoverState.clearFilters();
  }

  function submitSearch(query: string): void {
    // A search supersedes the scoped view; hero/search/chips behavior is unchanged.
    discoverState.closeRailScope();
    discoverState.setQuery(query);
    void discoverState.searchFirstPage();
  }

  function retryRails(): void {
    void discoverState.refreshRails();
  }
</script>

<!--
  Flow layout (`h-auto`, no `overflow-y-auto`): the AppRouter `#main-content`
  is the single scroller for the rail page; titlebar/sidebar stay fixed.
-->
<section aria-labelledby="discover-heading" class="flex h-auto flex-col gap-6">
  <DiscoverHero
    {t}
    {sourceCount}
    isOnline={discoverState.isOnline}
    {selectedChip}
    onSelectChip={(chip) => (selectedChip = chip)}
    onSearchSubmit={submitSearch}
  />

  <!-- Direct format pills: All · Books · Audiobooks -->
  <div
    role="tablist"
    aria-label={t('discover.filter.mediaLabel')}
    data-testid="discover-media-tabs"
    class="inline-flex w-fit flex-wrap items-center gap-1 rounded-full border border-(--color-edge) bg-(--color-surface-subtle) p-1"
  >
    {#each MEDIA_TABS as tab (tab.value)}
      {@const active = discoverState.mediaFilter === tab.value}
      <button
        type="button"
        role="tab"
        aria-selected={active}
        data-testid={`discover-media-tab-${tab.value}`}
        onclick={() => {
          if (discoverState.mediaFilter !== tab.value) {
            playUiSound('pill');
          }
          discoverState.setMediaFilter(tab.value);
        }}
        class="inline-flex cursor-pointer items-center gap-1.5 rounded-full px-3.5 py-1.5 text-xs font-semibold transition-[background-color,color,box-shadow,transform] duration-[180ms] ease-(--ease-out) active:scale-[0.97] {focusRing} {active
          ? 'bg-(--color-brand) text-white shadow-sm'
          : 'text-(--color-text-muted) hover:text-(--color-primary)'}"
      >
        {#if tab.value === 'book'}
          <BookOpen class="size-3.5 shrink-0" aria-hidden="true" />
        {:else if tab.value === 'audiobook'}
          <Headphones class="size-3.5 shrink-0" aria-hidden="true" />
        {/if}
        {t(tab.labelKey)}
      </button>
    {/each}
  </div>

  <DiscoverFilterBar
    {t}
    {sources}
    mediaFilter={discoverState.mediaFilter}
    showMediaFilter={false}
    language={discoverState.languageFilter}
    selectedSource={discoverState.selectedSource}
    downloadableOnly={discoverState.downloadableOnly}
    format={discoverState.formatFilter}
    sort={discoverState.sortOrder}
    showSort={searchActive || scopeView !== null}
    activeFilterCount={totalActiveFilters}
    onMediaChange={(media) => discoverState.setMediaFilter(media)}
    onLanguageChange={(lang) => discoverState.setLanguageFilter(lang)}
    onSourceChange={(source) => discoverState.selectSource(source)}
    onDownloadableOnlyChange={(enabled) => discoverState.setDownloadableOnly(enabled)}
    onFormatChange={(fmt) => discoverState.setFormatFilter(fmt)}
    onSortChange={(sort) => discoverState.setSortOrder(sort)}
    onClearFilters={clearAllFilters}
  />

  {#if discoverState.detailStatus !== 'closed'}
    <DiscoverDetail
      detail={discoverState.detail}
      detailStatus={discoverState.detailStatus}
      detailEnriching={discoverState.detailEnriching}
      downloadState={discoverState.downloadState}
      downloadError={discoverState.downloadError}
      progressBytes={discoverState.progressBytes}
      progressTotal={discoverState.progressTotal}
      progressFraction={discoverState.progressFraction}
      progressChaptersCompleted={discoverState.progressChaptersCompleted}
      progressChaptersTotal={discoverState.progressChaptersTotal}
      {t}
      onDismiss={() => discoverState.dismissDetail()}
      onDownload={(option) => void discoverState.startDownload(option)}
      onListenNow={() => void startListeningNow()}
      listenNowInFlight={discoverState.listenNowInFlight}
      listenNowError={discoverState.listenNowError}
      onCancelDownload={() => discoverState.cancelDownload()}
      onRetryDownload={() => void discoverState.retryDownload()}
      onRetryDetail={() => void discoverState.retryDetail()}
      inLibrary={libraryBook !== null}
      onOpenBook={openLibraryBook}
      addonState={addonReadSheet.state}
      onAddonClose={() => addonReadSheet.close()}
      onAddonRetry={() => void addonReadSheet.retry()}
      onAddonAllow={() => void addonReadSheet.allow()}
      onAddonDeny={() => void addonReadSheet.deny()}
      onAddonCancel={() => addonReadSheet.cancelDownload()}
      onAddonDownloadOption={(url) => void addonReadSheet.downloadOption(url)}
      onAddonStartTorrent={(option) => void addonReadSheet.startTorrent(option)}
    />
  {/if}

  {#if resultsBranchActive}
    <div class="flex flex-col gap-3">
      <h2 class="m-0 text-xl font-bold tracking-[-0.01em] text-(--color-primary)">
        {searchActive ? t('discover.searchResults') : t('discover.audiobooksTitle')}
      </h2>
      {#if discoverState.status === 'loading'}
        <div class={coverGrid}>
          {#each Array.from({ length: DISCOVER_RAIL_LIMIT }, (_, i) => i) as i (i)}
            <DiscoverSkeletonCard />
          {/each}
        </div>
      {:else if discoverState.status === 'empty' || (showSearchGrid && filteredSearchBooks.length === 0)}
        <div class="flex max-w-2xl flex-col items-start gap-3">
          <p class="m-0 text-sm text-(--color-text-muted)">
            {totalActiveFilters > 0 ? t('discover.filter.emptyHint') : t('discover.empty')}
          </p>
          {#if totalActiveFilters > 0}
            <Button variant="secondary" size="sm" onclick={clearAllFilters}>
              {t('discover.filter.clearAll')}
            </Button>
          {/if}
        </div>
      {:else if discoverState.status === 'offline' || discoverState.status === 'error'}
        <div class="flex max-w-2xl flex-col items-start gap-2">
          <p class="text-sm text-(--color-text-muted)">
            {#if discoverState.errorCode === 'INVALID_PAGE'}{t('discover.errorInvalidPage')}
            {:else if discoverState.errorCode === 'NOT_FOUND'}{t('discover.errorNotFound')}
            {:else}{t(discoverErrorKey(discoverState.errorCode))}{/if}
          </p>
          <Button variant="secondary" size="sm" onclick={() => void discoverState.retry()}>
            {t('discover.retry')}
          </Button>
        </div>
      {:else if showSearchGrid}
        <div class={coverGrid}>
          {#each filteredSearchBooks as book (book.id)}
            <DiscoverCard
              {book}
              {t}
              onOpen={(book) => void discoverState.openDetail(book)}
              onPrefetch={(book) => discoverState.prefetchDetail(book)}
            />
          {/each}
        </div>
        {#if discoverState.status === 'loadingMore'}
          <p class="mt-3 max-w-2xl text-xs text-(--color-text-muted)">
            {t('discover.loadingMore')}
          </p>
        {:else if discoverState.nextPage === null}
          <p class="mt-3 max-w-2xl text-xs text-(--color-text-muted)">
            {t('discover.endOfResults')}
          </p>
        {/if}
      {/if}
    </div>
  {:else if scopeView}
    <div class="flex flex-col gap-3">
      <div class="flex items-baseline justify-between gap-3">
        <h2 class="m-0 text-xl font-bold tracking-[-0.01em] text-(--color-primary)">
          {t(scopeView.titleKey)}
        </h2>
        <Button variant="link" size="sm" onclick={() => discoverState.closeRailScope()}>
          {t('discover.railScope.back')}
        </Button>
      </div>
      {#if scopeView.error}
        <div class="flex max-w-2xl flex-col items-start gap-2">
          <p class="m-0 text-sm text-(--color-text-muted)">
            {t(discoverErrorKey(scopeView.error))}
          </p>
          <Button
            variant="secondary"
            size="sm"
            onclick={() => void discoverState.loadRailScopeNextPage()}
          >
            {t('discover.retry')}
          </Button>
        </div>
      {:else if scopeView.books.length === 0}
        <div class="flex max-w-2xl flex-col items-start gap-3">
          <p class="m-0 text-sm text-(--color-text-muted)">
            {totalActiveFilters > 0 ? t('discover.filter.emptyHint') : t('discover.empty')}
          </p>
          {#if totalActiveFilters > 0}
            <Button variant="secondary" size="sm" onclick={clearAllFilters}>
              {t('discover.filter.clearAll')}
            </Button>
          {/if}
        </div>
      {:else}
        <div class={coverGrid}>
          {#each scopeView.books as book (book.id)}
            <DiscoverCard
              {book}
              {t}
              onOpen={(book) => void discoverState.openDetail(book)}
              onPrefetch={(book) => discoverState.prefetchDetail(book)}
            />
          {/each}
        </div>
        {#if scopeView.atDepthCap}
          <p class="max-w-2xl text-xs text-(--color-text-muted)">
            {t('discover.railScope.singlePage', { count: scopeView.books.length })}
          </p>
        {/if}
      {/if}
    </div>
  {:else if showOffline}
    <DiscoverOfflineState {t} onRetry={retryRails} {onGoToLibrary} />
  {:else if isInitialRailsLoading}
    <div aria-busy="true" class={railGrid}>
      {#each Array.from({ length: DISCOVER_RAIL_LIMIT }, (_, i) => i) as slot (slot)}
        <DiscoverSkeletonCard />
      {/each}
    </div>
  {:else if allRailsFailed}
    <div
      role="status"
      aria-live="polite"
      class="flex flex-col items-center justify-center gap-3 py-12 text-center"
    >
      <p class="m-0 max-w-md text-sm text-(--color-text-muted)">
        {t('discover.errorUpstream')}
      </p>
      <Button variant="secondary" size="sm" onclick={retryRails}>
        {t('discover.retry')}
      </Button>
    </div>
  {:else}
    {#if discoverState.mediaFilter !== 'audiobook'}
      <div
        role="region"
        aria-label={t('discover.genreBar.aria')}
        data-testid="discover-genre-bar"
        class="flex flex-wrap items-center justify-between gap-2"
      >
        <div class="flex min-w-0 flex-1 flex-wrap items-center gap-1.5">
          {#each TOPIC_ROTATION as entry (entry.slug)}
            <FilterChip
              selected={activeTopicTerms.has(entry.term)}
              onclick={() => openTopicGenre(entry)}
              data-testid={`discover-genre-chip-${entry.slug}`}
              class="px-3! text-xs!"
            >
              {t(entry.titleKey)}
            </FilterChip>
          {/each}
        </div>
        <Button
          variant="ghost"
          size="sm"
          onclick={() => void discoverState.rotateTopics()}
          data-testid="discover-genre-shuffle"
          class="h-8 shrink-0 px-2.5! text-xs! text-(--color-text-muted) hover:text-(--color-primary)"
        >
          {#snippet leadingIcon()}
            <Shuffle class="size-3.5 shrink-0" aria-hidden="true" />
          {/snippet}
          {t('discover.genreBar.shuffle')}
        </Button>
      </div>
    {/if}
    {#if allRailsHiddenByFilters}
      <div class="flex max-w-2xl flex-col items-start gap-3">
        <p class="m-0 text-sm text-(--color-text-muted)">
          {t('discover.filter.emptyHint')}
        </p>
        <Button variant="secondary" size="sm" onclick={clearAllFilters}>
          {t('discover.filter.clearAll')}
        </Button>
      </div>
    {/if}
    {#each visibleRails as rail (rail.index)}
      <DiscoverRailSection
        title={railTitles[rail.index] ?? ''}
        state={rail.state}
        books={rail.books}
        canViewAll={railHasScope(rail.spec)}
        {t}
        onOpen={(book) => void discoverState.openDetail(book)}
        onPrefetch={(book) => discoverState.prefetchDetail(book)}
        onViewAll={() => openRailScope(rail.index)}
      />
    {/each}
  {/if}
</section>
