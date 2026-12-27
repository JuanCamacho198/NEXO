<script lang="ts">
  import Shuffle from 'lucide-svelte/icons/shuffle';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import FilterChip from '$lib/shared/ui/forms/FilterChip.svelte';
  import { coverGrid, railGrid } from '$lib/shared/ui/emberStyles';
  import { i18n } from '$lib/shared/i18n';
  import { discoverState, filterBooksByChip } from './DiscoverDomainState.svelte';
  import { discoverErrorKey } from './discoverErrorCopy';
  import { DISCOVER_RAIL_LIMIT } from './railPlan';
  import { TOPIC_ROTATION, type TopicRailEntry } from './railRotation';
  import { collectOwnedCatalogIds, rankRailBooksForUser } from './discoverRailRanking';
  import type { DiscoverRailState } from './DiscoverRailsDomainState.svelte';
  import {
    BUILTIN_GUTENDEX,
    addonSourceIdOf,
    type CatalogBook,
    type CatalogErrorCode,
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
      if (discoverState.query.trim() === '' && discoverState.mediaFilter !== 'audiobook') return;
      void discoverState.loadNextPage();
    };
    scroller.addEventListener('scroll', onScroll);
    return () => scroller.removeEventListener('scroll', onScroll);
  });

  /** Search branch is active once a query produced non-idle search state. */
  const searchActive = $derived(
    discoverState.query.trim() !== '' && discoverState.status !== 'idle',
  );
  /** Audiobook filter browses LibriVox directly, even with an empty query. */
  const audiobookBrowse = $derived(discoverState.mediaFilter === 'audiobook');
  const resultsBranchActive = $derived(searchActive || audiobookBrowse);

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
   * Per-rail render is never gated on an all-rails-settled condition: each index
   * hands its own state to `DiscoverRailSection`, so a fast rail renders while a
   * slow one is still `Loading` and rail order never changes. Chip + source
   * filtering and user-aware ranking (app language priority + owned books pushed
   * to the end) are pure `$derived` work over already-loaded books — zero
   * catalog calls.
   *
   * Android-parity source narrowing: each rail is mapped through
   * `filterBooksBySource`. A `Loaded` rail whose books all belong to other
   * sources becomes `Hidden` (silent hide, no bare header), while `Hidden` /
   * `Loading` / `Error` rails pass through untouched. Selecting "all" leaves
   * every rail exactly as the rail plan published it.
   */
  const visibleRails = $derived(
    discoverState.rails.map((rail): { state: DiscoverRailState; books: CatalogBook[] } => {
      if (rail.kind !== 'Loaded') return { state: rail, books: [] };
      const chipFiltered = filterBooksByChip(rail.books, selectedChip);
      const filtered = discoverState.applyClientFilters(chipFiltered);
      if (filtered.length === 0) return { state: { kind: 'Hidden' }, books: [] };
      return {
        state: rail,
        books: rankRailBooksForUser(filtered, preferredRailLanguage, ownedCatalogIds),
      };
    }),
  );

  const filteredSearchBooks = $derived(discoverState.applyClientFilters(discoverState.books));

  const totalActiveFilters = $derived(
    discoverState.activeFilterCount + (selectedChip !== null ? 1 : 0),
  );

  const allRailsHiddenByFilters = $derived(
    totalActiveFilters > 0 &&
      discoverState.rails.length > 0 &&
      discoverState.rails.every((rail) => rail.kind !== 'Loading' && rail.kind !== 'Error') &&
      visibleRails.every((rail) => rail.state.kind === 'Hidden'),
  );

  /**
   * "Ver todo" is only expressible for a shelf that carries a term the source
   * can page. The two fixed-source shelves (`popular`, `opds`) have no query, so
   * opening a scope for them could only ever reopen the same page.
   */
  function openRailScope(index: number): void {
    const spec = discoverState.railsState.specs[index];
    if (!spec || spec.kind !== 'topic') return;
    void discoverState.openRailScope({
      kind: 'term',
      term: spec.term,
      titleKey: spec.titleKey,
      sourceId: BUILTIN_GUTENDEX,
      // The shelf was built from `?topic=`; "Ver todo" must keep asking that.
      topic: true,
    });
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

  /** Only a `topic` rail has a term to page through; the fixed shelves do not. */
  function railHasScope(index: number): boolean {
    return discoverState.railsState.specs[index]?.kind === 'topic';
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

  <DiscoverFilterBar
    {t}
    {sources}
    mediaFilter={discoverState.mediaFilter}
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
  {:else if discoverState.railsState.isInitialRailsLoading}
    <div aria-busy="true" class={railGrid}>
      {#each Array.from({ length: DISCOVER_RAIL_LIMIT }, (_, i) => i) as slot (slot)}
        <DiscoverSkeletonCard />
      {/each}
    </div>
  {:else if discoverState.railsState.allRailsFailed}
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
    {#each visibleRails as rail, index (index)}
      <DiscoverRailSection
        title={railTitles[index] ?? ''}
        state={rail.state}
        books={rail.books}
        canViewAll={railHasScope(index)}
        {t}
        onOpen={(book) => void discoverState.openDetail(book)}
        onPrefetch={(book) => discoverState.prefetchDetail(book)}
        onViewAll={() => openRailScope(index)}
      />
    {/each}
  {/if}
</section>
