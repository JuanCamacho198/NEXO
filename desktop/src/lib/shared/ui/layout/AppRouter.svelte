<script lang="ts">
  import { appState } from '$lib/shared/stores/AppState.svelte';
  import { navigationState } from '$lib/shared/stores/NavigationDomainState.svelte';
  import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
  import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';
  import { getLinkedAudiobookForEpub } from '$lib/shared/api/audiobookLinksApi';
  import { searchState } from '$lib/shared/stores/SearchDomainState.svelte';
  import { bulkImportState } from '$lib/shared/stores/BulkImportDomainState.svelte';
  import { statsState } from '$lib/shared/stores/StatsDomainState.svelte';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import { settingsState } from '$lib/shared/stores/SettingsDomainState.svelte';
  import { debugState } from '$lib/shared/debug/debugState.svelte';
  import { getNavItems, getDataNavItems } from '$lib/shared/stores/NavigationState.svelte';
  import {
    resolveRouteLayout,
    routeLayoutClass,
    routeUsesPadding,
    routeShowsShell,
  } from '$lib/shared/ui/layout/routeLayout';
  import { titlebarState } from '$lib/stores/titlebarState.svelte';
  import { connectionStatus } from '$lib/stores/connectionStatus.svelte';
  import { SyncService } from '$lib/shared/services/SyncService';
  import { fly } from 'svelte/transition';

  import { ContinueReadingSection, AppSidebar } from '$lib/shared/ui';
  import ShelfSection from '$lib/features/library/ShelfSection.svelte';
  import GradientImportButton from '$lib/features/home/components/GradientImportButton.svelte';
  import DeferredSkeleton from '$lib/shared/ui/feedback/DeferredSkeleton.svelte';
  import HomeContinueSkeleton from '$lib/features/home/components/HomeContinueSkeleton.svelte';
  import HomeShelfSkeleton from '$lib/features/home/components/HomeShelfSkeleton.svelte';
  import HomeWelcome from '$lib/features/home/components/HomeWelcome.svelte';
  import { openSampleBook } from '$lib/features/tours/openSampleBook';
  import HomeDesktopView from '$lib/features/home/components/HomeDesktopView.svelte';

  // Route-level code splitting: secondary screens and the reader engines stay
  // out of the initial V8 heap until the user actually navigates to them.
  type LibraryShelfModule =
    typeof import('$lib/features/library/components/LibraryShelfScreen.svelte');
  type ReaderWorkspaceModule = typeof import('$lib/features/reader/chrome/ReaderWorkspace.svelte');
  type AudiobookPlayerModule = typeof import('$lib/features/audiobook/AudiobookPlayerShell.svelte');
  type HighlightsViewModule =
    typeof import('$lib/features/highlights/components/HighlightsView.svelte');
  type StatsViewModule =
    typeof import('$lib/features/stats/components/ReadingStatisticsView.svelte');
  type WelcomeScreenModule = typeof import('$lib/features/welcome/WelcomeScreen.svelte');
  type DictionaryViewModule =
    typeof import('$lib/features/dictionary/components/DictionaryView.svelte');
  type DiscoverScreenModule = typeof import('$lib/features/discover/DiscoverScreen.svelte');
  type AddonsScreenModule = typeof import('$lib/features/addons/AddonsScreen.svelte');
  type SettingsPanelModule =
    typeof import('$lib/features/settings/components/SettingsPanel.svelte');

  let libraryShelfPromise: Promise<LibraryShelfModule> | null = null;
  let readerWorkspacePromise: Promise<ReaderWorkspaceModule> | null = null;
  let audiobookPlayerPromise: Promise<AudiobookPlayerModule> | null = null;
  let highlightsViewPromise: Promise<HighlightsViewModule> | null = null;
  let statsViewPromise: Promise<StatsViewModule> | null = null;
  let welcomeScreenPromise: Promise<WelcomeScreenModule> | null = null;
  let dictionaryViewPromise: Promise<DictionaryViewModule> | null = null;
  let discoverScreenPromise: Promise<DiscoverScreenModule> | null = null;
  let addonsScreenPromise: Promise<AddonsScreenModule> | null = null;
  let settingsPanelPromise: Promise<SettingsPanelModule> | null = null;

  const loadLibraryShelf = (): Promise<LibraryShelfModule> =>
    (libraryShelfPromise ??= import('$lib/features/library/components/LibraryShelfScreen.svelte'));
  const loadReaderWorkspace = (): Promise<ReaderWorkspaceModule> =>
    (readerWorkspacePromise ??= import('$lib/features/reader/chrome/ReaderWorkspace.svelte'));
  const loadAudiobookPlayer = (): Promise<AudiobookPlayerModule> =>
    (audiobookPlayerPromise ??= import('$lib/features/audiobook/AudiobookPlayerShell.svelte'));
  const loadHighlightsView = (): Promise<HighlightsViewModule> =>
    (highlightsViewPromise ??= import('$lib/features/highlights/components/HighlightsView.svelte'));
  const loadStatsView = (): Promise<StatsViewModule> =>
    (statsViewPromise ??= import('$lib/features/stats/components/ReadingStatisticsView.svelte'));
  const loadWelcomeScreen = (): Promise<WelcomeScreenModule> =>
    (welcomeScreenPromise ??= import('$lib/features/welcome/WelcomeScreen.svelte'));
  const loadDictionaryView = (): Promise<DictionaryViewModule> =>
    (dictionaryViewPromise ??= import('$lib/features/dictionary/components/DictionaryView.svelte'));
  const loadDiscoverScreen = (): Promise<DiscoverScreenModule> =>
    (discoverScreenPromise ??= import('$lib/features/discover/DiscoverScreen.svelte'));
  const loadAddonsScreen = (): Promise<AddonsScreenModule> =>
    (addonsScreenPromise ??= import('$lib/features/addons/AddonsScreen.svelte'));
  const loadSettingsPanel = (): Promise<SettingsPanelModule> =>
    (settingsPanelPromise ??= import('$lib/features/settings/components/SettingsPanel.svelte'));

  const showSidebar = $derived(routeShowsShell(navigationState.route));

  let linkedAudiobookForReader = $state<{ id: string; title: string } | null>(null);
  $effect(() => {
    const route = navigationState.route;
    const activeId = readerState.activeReadingBookId;
    if (route !== 'reader' || !activeId) {
      linkedAudiobookForReader = null;
      return;
    }
    let cancelled = false;
    linkedAudiobookForReader = null;
    void getLinkedAudiobookForEpub(activeId)
      .then((audiobookId) => {
        if (cancelled) return;
        const book = audiobookId ? libraryState.getBookById(audiobookId) : null;
        linkedAudiobookForReader = book ? { id: book.id, title: book.title } : null;
      })
      .catch(() => {
        if (!cancelled) linkedAudiobookForReader = null;
      });
    return () => {
      cancelled = true;
    };
  });

  function handleSwitchToAudiobook(audiobookId: string): void {
    const book = libraryState.getBookById(audiobookId);
    if (book) void appState.startReading(book);
  }
  // The floating titlebar owns the window's top band over the content column;
  // the column starts below it while the sidebar runs to the top edge.
  const clearsFloatingTitlebar = $derived(titlebarState.isCustomTitlebar);

  // Loading is not empty: until the first library read lands, Home shows a
  // placeholder instead of the "no books" copy.
  const libraryPending = $derived(
    libraryState.books.length === 0 && !libraryState.hasLoadedLibrary,
  );
  const libraryEmpty = $derived(libraryState.books.length === 0 && libraryState.hasLoadedLibrary);

  const contentLayoutClass = $derived(routeLayoutClass(resolveRouteLayout(navigationState.route)));
  const mainUsesPadding = $derived(routeUsesPadding(navigationState.route));

  // A reading session ends however the reader is left (back button, sidebar,
  // sign-out) and while the window is in the background.
  $effect(() => {
    if (navigationState.route !== 'reader') appState.endReadingSession();
  });
  $effect(() =>
    connectionStatus.start(() => void SyncService.flushThenCatchUp().catch(() => undefined)),
  );
  $effect(() => {
    const onVisibility = (): void => {
      if (document.visibilityState === 'hidden') appState.endReadingSession();
      else appState.resumeReadingSession();
    };
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('pagehide', appState.endReadingSession);
    return () => {
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('pagehide', appState.endReadingSession);
    };
  });

  const navItems = $derived(
    getNavItems({
      onNavigateHome: () => navigationState.navigateToHome(),
      onNavigateLibrary: () => navigationState.navigateToLibrary(),
      onNavigateDiscover: () => navigationState.navigateToDiscover(),
      onNavigateAddons: () => navigationState.navigateToAddons(),
      onNavigateStats: () => navigationState.navigateToStats(),
      onNavigateHighlights: () => navigationState.navigateToHighlights(),
      onNavigateSettings: () => navigationState.navigateToSettings(),
    }),
  );

  const dataNavItems = $derived(
    getDataNavItems({
      onNavigateHome: () => navigationState.navigateToHome(),
      onNavigateLibrary: () => navigationState.navigateToLibrary(),
      onNavigateStats: () => navigationState.navigateToStats(),
      onNavigateHighlights: () => navigationState.navigateToHighlights(),
      onNavigateSettings: () => navigationState.navigateToSettings(),
      onNavigateDictionary: () => navigationState.navigateToDictionary(),
    }),
  );
</script>

{#if !appState.isInitialized}
  <!--
    Brief loader: shown while the persisted auth cache is read. Prevents
    a flash of the welcome screen for returning users. ~150ms on a Tauri
    cold start; imperceptible.
  -->
  <main
    id="main-content"
    tabindex="-1"
    class="flex-1 overflow-y-auto relative flex items-center justify-center bg-(--color-background)"
  >
    <div
      role="status"
      aria-live="polite"
      class="flex flex-col items-center gap-3 text-(--color-text-muted)"
    >
      <div
        class="size-10 rounded-full border-2 border-(--color-border) border-t-(--color-primary) animate-spin"
        aria-hidden="true"
      ></div>
      <p class="m-0 text-sm">{appState.t('app.start')}...</p>
    </div>
  </main>
{:else if navigationState.route === 'welcome'}
  <!--
    Standalone welcome screen — no sidebar, no main wrapper, no fly
    transition. The screen is itself the entire viewport.
  -->
  {#await loadWelcomeScreen() then { default: WelcomeScreen }}
    <WelcomeScreen t={appState.t} />
  {/await}
{:else if showSidebar}
  <div class="flex h-full min-w-0 flex-1 bg-(--color-shell-ground)">
    <AppSidebar
      activeRoute={navigationState.route}
      {navItems}
      {dataNavItems}
      t={appState.t}
      onNavigateSettings={() => navigationState.navigateToSettings()}
    />
    <!-- The library owns `#main-content` as its scroll surface and asks it to
      paint no bar (see `.scrollbar-hidden`): a system scrollbar sat outside
      the shelf panel's rounded corners, against the window edge. Scrolling
      itself is untouched, so wheel and keyboard still reach the last row. The
      other routes keep the bar — this is the library's layout decision, not a
      global one. -->
    <main
      id="main-content"
      tabindex="-1"
      class="flex-1 overflow-y-auto relative flex flex-col min-h-0"
      class:scrollbar-hidden={navigationState.route === 'library'}
      class:mt-9={clearsFloatingTitlebar}
      class:p-4={mainUsesPadding}
      class:md:p-6={mainUsesPadding}
    >
      <!-- aria-live region for screen reader announcements of dynamic content -->
      <div aria-live="polite" aria-atomic="true" class="sr-only">
        {#if bulkImportState.importProgress}
          {bulkImportState.importProgress.message}
        {/if}
        {#if libraryState.readerError}
          {libraryState.readerError}
        {/if}
      </div>
      <div class={contentLayoutClass}>
        {#if libraryState.readerError}
          <p class="mb-3 rounded-lg border border-red-300 bg-red-50 px-3 py-2 text-sm text-red-900">
            {libraryState.readerError}
          </p>
        {/if}

        {#key navigationState.route}
          {#if navigationState.route === 'home'}
            {@const previewBook = libraryState.getBookById(navigationState.previewBookId)}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              <HomeDesktopView
                isLoadingStats={statsState.isLoadingStats}
                statsUnavailableReason={navigationState.statsUnavailableReason}
                streakDays={statsState.streakDays}
                isLoadingStreak={statsState.isLoadingStreak}
                selectedBookTitle={previewBook?.title ?? null}
                continueCount={libraryState.continueReadingBooks.length}
                shelfCount={libraryState.myShelfBooks.length}
                showWelcome={libraryEmpty}
                statsMinutes={statsState.stats?.totalMinutesRead ?? 0}
                activeRoute="home"
                onNavigateHome={() => navigationState.navigateToHome()}
                onNavigateHighlights={() => navigationState.navigateToHighlights()}
                onNavigateSettings={() => navigationState.navigateToSettings()}
                onNavigateLibrary={() => navigationState.navigateToLibrary()}
                onRefreshStats={() => {
                  void statsState.loadStats(
                    navigationState.previewBookId ?? undefined,
                    authState.userId ?? '',
                  );
                  void statsState.loadStreak(undefined, authState.userId ?? '');
                }}
                t={appState.t}
              >
                {#snippet navbarActions()}
                  <GradientImportButton
                    label={appState.t('home.greetingImport')}
                    onclick={() => bulkImportState.openBulkImportModal()}
                  />
                {/snippet}

                {#snippet welcomeSection()}
                  <HomeWelcome
                    t={appState.t}
                    onImport={() => bulkImportState.openBulkImportModal()}
                    onOpenSample={() =>
                      void openSampleBook({
                        locale: settingsState.locale,
                        t: appState.t,
                        onOpenBook: (book) => void appState.startReading(book),
                      })}
                  />
                {/snippet}

                {#snippet continueSection()}
                  {#if libraryPending}
                    <DeferredSkeleton
                      testId="home-loading"
                      label={appState.t('library.loading')}
                      minHeight="16rem"
                    >
                      <HomeContinueSkeleton />
                    </DeferredSkeleton>
                  {:else}
                    <ContinueReadingSection />
                  {/if}
                {/snippet}

                {#snippet shelfSection()}
                  {#if libraryPending}
                    <DeferredSkeleton
                      testId="home-shelf-loading"
                      label={appState.t('library.loading')}
                      minHeight="7rem"
                    >
                      <HomeShelfSkeleton />
                    </DeferredSkeleton>
                  {:else}
                    <ShelfSection
                      myShelfBooks={libraryState.myShelfBooks}
                      previewBookId={navigationState.previewBookId}
                      t={appState.t}
                      onOpenDetails={(book) => navigationState.openShelfDetails(book.id)}
                      onStartReading={(book) => void appState.startReading(book)}
                      onEditBook={(book) => libraryState.handleEditBook(book)}
                      onRemoveBook={(book) => {
                        libraryState.pendingRemoveBook = book;
                      }}
                      onToggleFavorite={(book) => libraryState.handleToggleFavorite(book)}
                    />
                  {/if}
                {/snippet}
              </HomeDesktopView>
            </div>
          {:else if navigationState.route === 'library'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              {#await loadLibraryShelf() then { default: LibraryShelfScreen }}
                <LibraryShelfScreen
                  books={libraryState.books}
                  isImporting={bulkImportState.isImporting}
                  t={appState.t}
                  onOpenSyncStatus={() => navigationState.navigateToSync()}
                  onImportBook={() => bulkImportState.handleImportFile()}
                  onSaveWebArticle={() => libraryState.openSaveWebArticleModal()}
                  onOpenBook={(book: Parameters<typeof appState.startReading>[0]) => {
                    void appState.startReading(book);
                  }}
                  onContinueReading={(book: Parameters<typeof appState.startReading>[0]) => {
                    void appState.startReading(book);
                  }}
                  onToggleFavorite={(
                    book: Parameters<typeof libraryState.handleToggleFavorite>[0],
                  ) => {
                    void libraryState.handleToggleFavorite(book);
                  }}
                  onStatusChange={(
                    book: Parameters<typeof libraryState.handleStatusChange>[0],
                    status: string,
                  ) => {
                    void libraryState.handleStatusChange(
                      book,
                      status as 'to_read' | 'reading' | 'completed',
                    );
                  }}
                  onViewDetails={(book) => navigationState.openShelfDetails(book.id)}
                  onEdit={(book) => libraryState.handleEditBook(book)}
                  onRemoveBook={(book) => {
                    libraryState.pendingRemoveBook = book;
                  }}
                  onDownloaded={() => {
                    void appState.loadLibrary();
                  }}
                />
              {/await}
            </div>
          {:else if navigationState.route === 'discover'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              {#await loadDiscoverScreen() then { default: DiscoverScreen }}
                <DiscoverScreen
                  t={appState.t}
                  onGoToLibrary={() => navigationState.navigateToLibrary()}
                  onOpenBook={(book) => void appState.startReading(book)}
                />
              {/await}
            </div>
          {:else if navigationState.route === 'addons'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              {#await loadAddonsScreen() then { default: AddonsScreen }}
                <AddonsScreen t={appState.t} />
              {/await}
            </div>
          {:else if navigationState.route === 'stats'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              {#await loadStatsView() then { default: ReadingStatisticsView }}
                <ReadingStatisticsView {appState} t={appState.t} />
              {/await}
            </div>
          {:else if navigationState.route === 'highlights'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              {#await loadHighlightsView() then { default: HighlightsView }}
                <HighlightsView books={libraryState.books} t={appState.t} />
              {/await}
            </div>
          {:else if navigationState.route === 'dictionary'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              {#await loadDictionaryView() then { default: DictionaryView }}
                <DictionaryView t={appState.t} />
              {/await}
            </div>
          {:else if navigationState.route === 'storage' || navigationState.route === 'sync'}
            <div
              transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}
              class="w-full h-full flex-1 flex flex-col min-h-0"
            >
              <section class="w-full h-full flex-1 flex flex-col min-h-0">
                {#await loadSettingsPanel() then { default: SettingsPanel }}
                  <SettingsPanel
                    isOpen={true}
                    initialTab={navigationState.route === 'storage'
                      ? 'almacenamiento'
                      : 'sincronizacion'}
                    onRequestClose={() => navigationState.navigateToHome()}
                    t={appState.t}
                    locale={settingsState.locale}
                    onLocaleChange={settingsState.handleLocaleChange}
                    books={libraryState.books}
                    collections={libraryState.collections}
                  />
                {/await}
              </section>
            </div>
          {:else if navigationState.route === 'settings'}
            <div
              transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}
              class="w-full h-full flex-1 flex flex-col min-h-0"
            >
              <section class="w-full h-full flex-1 flex flex-col min-h-0">
                {#await loadSettingsPanel() then { default: SettingsPanel }}
                  <SettingsPanel
                    isOpen={true}
                    initialTab={navigationState.settingsTab ?? undefined}
                    onRequestClose={() => navigationState.navigateToHome()}
                    t={appState.t}
                    locale={settingsState.locale}
                    onLocaleChange={settingsState.handleLocaleChange}
                    books={libraryState.books}
                    collections={libraryState.collections}
                  />
                {/await}
              </section>
            </div>
          {:else if navigationState.route === 'audiobook'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              {#await loadAudiobookPlayer() then { default: AudiobookPlayerShell }}
                <AudiobookPlayerShell
                  book={libraryState.getBookById(navigationState.audiobookBookId ?? '') ?? null}
                  t={appState.t}
                  initialPosition={navigationState.audiobookStartPosition}
                  onBack={() => navigationState.closeAudiobook()}
                  onOpenTranscriptionSettings={() =>
                    navigationState.navigateToSettings('almacenamiento')}
                  onOpenReader={(epubBookId: string) => {
                    const linkedBook = libraryState.getBookById(epubBookId);
                    if (linkedBook) void appState.startReading(linkedBook);
                  }}
                />
              {/await}
            </div>
          {:else}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              {#await loadReaderWorkspace() then { default: ReaderWorkspace }}
                <ReaderWorkspace
                  activeReadingBook={libraryState.getBookById(readerState.activeReadingBookId)}
                  readerSettings={settingsState.readerSettings}
                  onReaderSettingsChange={settingsState.handleReaderSettingsChange}
                  percentage={readerState.percentage}
                  searchResponse={searchState.searchResponse}
                  searchTargetLocator={searchState.searchTargetLocator}
                  isSearching={searchState.isSearching}
                  searchUnavailableReason={searchState.searchUnavailableReason}
                  showDiagnostics={debugState.enabled}
                  t={appState.t}
                  onBackToHome={() => navigationState.backToHome()}
                  linkedAudiobook={linkedAudiobookForReader}
                  onSwitchToAudiobook={handleSwitchToAudiobook}
                  onRedirectToAudiobook={(audiobookId) =>
                    navigationState.openAudiobook(audiobookId)}
                  libraryBooks={libraryState.books}
                  onOpenBook={(book) => {
                    const target = libraryState.getBookById(book.id);
                    if (target) void appState.startReading(target);
                  }}
                  onPdfPageChange={appState.handlePdfPageChange}
                  onPdfSessionProgress={appState.handlePdfSessionProgress}
                  onEpubLocationChange={appState.handleEpubLocationChange}
                  onReaderLocationContext={appState.handleReaderLocationContext}
                  onSearch={(query: string, page: number) =>
                    void appState.handleSearch(query, page)}
                  onSearchJump={(target: unknown) =>
                    void searchState.handleSearchJump(
                      target as Parameters<typeof searchState.handleSearchJump>[0],
                    )}
                />
              {/await}
            </div>
          {/if}
        {/key}
      </div>
    </main>
  </div>
{:else}
  <main id="main-content" tabindex="-1" class="flex-1 overflow-y-auto relative">
    {#await loadReaderWorkspace() then { default: ReaderWorkspace }}
      <ReaderWorkspace
        activeReadingBook={libraryState.getBookById(readerState.activeReadingBookId)}
        readerSettings={settingsState.readerSettings}
        onReaderSettingsChange={settingsState.handleReaderSettingsChange}
        percentage={readerState.percentage}
        searchResponse={searchState.searchResponse}
        searchTargetLocator={searchState.searchTargetLocator}
        isSearching={searchState.isSearching}
        searchUnavailableReason={searchState.searchUnavailableReason}
        showDiagnostics={debugState.enabled}
        t={appState.t}
        onBackToHome={() => navigationState.backToHome()}
        linkedAudiobook={linkedAudiobookForReader}
        onSwitchToAudiobook={handleSwitchToAudiobook}
        onRedirectToAudiobook={(audiobookId) => navigationState.openAudiobook(audiobookId)}
        libraryBooks={libraryState.books}
        onOpenBook={(book) => {
          const target = libraryState.getBookById(book.id);
          if (target) void appState.startReading(target);
        }}
        onPdfPageChange={appState.handlePdfPageChange}
        onPdfSessionProgress={appState.handlePdfSessionProgress}
        onEpubLocationChange={appState.handleEpubLocationChange}
        onReaderLocationContext={appState.handleReaderLocationContext}
        onSearch={(query: string, page: number) => void appState.handleSearch(query, page)}
        onSearchJump={(target: unknown) =>
          void searchState.handleSearchJump(
            target as Parameters<typeof searchState.handleSearchJump>[0],
          )}
      />
    {/await}
  </main>
{/if}
