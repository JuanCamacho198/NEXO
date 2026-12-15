<script lang="ts">
  import { appState } from '$lib/shared/stores/AppState.svelte';
  import { navigationState } from '$lib/shared/stores/NavigationDomainState.svelte';
  import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
  import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';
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
  import { SettingsPanel } from '$lib/features/settings';
  import DeferredSkeleton from '$lib/shared/ui/feedback/DeferredSkeleton.svelte';
  import HomeContinueSkeleton from '$lib/features/home/components/HomeContinueSkeleton.svelte';
  import HomeShelfSkeleton from '$lib/features/home/components/HomeShelfSkeleton.svelte';
  import HomeWelcome from '$lib/features/home/components/HomeWelcome.svelte';
  import { openSampleBook } from '$lib/features/tours/openSampleBook';
  import HomeDesktopView from '$lib/features/home/components/HomeDesktopView.svelte';
  import LibraryShelfScreen from '$lib/features/library/components/LibraryShelfScreen.svelte';
  import { ReaderWorkspace } from '$lib/features/reader';
  import HighlightsView from '$lib/features/highlights/components/HighlightsView.svelte';
  import { ReadingStatisticsView } from '$lib/features/stats';
  import WelcomeScreen from '$lib/features/welcome/WelcomeScreen.svelte';
  import DictionaryView from '$lib/features/dictionary/components/DictionaryView.svelte';
  import DiscoverScreen from '$lib/features/discover/DiscoverScreen.svelte';
  import AddonsScreen from '$lib/features/addons/AddonsScreen.svelte';

  const showSidebar = $derived(routeShowsShell(navigationState.route));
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
  <WelcomeScreen t={appState.t} />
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
              <LibraryShelfScreen
                books={libraryState.books}
                isImporting={bulkImportState.isImporting}
                t={appState.t}
                onOpenSyncStatus={() => navigationState.navigateToSync()}
                onImportBook={() => bulkImportState.handleImportFile()}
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
            </div>
          {:else if navigationState.route === 'discover'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              <DiscoverScreen
                t={appState.t}
                onGoToLibrary={() => navigationState.navigateToLibrary()}
                onOpenBook={(book) => void appState.startReading(book)}
              />
            </div>
          {:else if navigationState.route === 'addons'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              <AddonsScreen t={appState.t} />
            </div>
          {:else if navigationState.route === 'stats'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              <ReadingStatisticsView {appState} t={appState.t} />
            </div>
          {:else if navigationState.route === 'highlights'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              <HighlightsView books={libraryState.books} t={appState.t} />
            </div>
          {:else if navigationState.route === 'dictionary'}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
              <DictionaryView t={appState.t} />
            </div>
          {:else if navigationState.route === 'storage' || navigationState.route === 'sync'}
            <div
              transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}
              class="w-full h-full flex-1 flex flex-col min-h-0"
            >
              <section class="w-full h-full flex-1 flex flex-col min-h-0">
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
              </section>
            </div>
          {:else if navigationState.route === 'settings'}
            <div
              transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}
              class="w-full h-full flex-1 flex flex-col min-h-0"
            >
              <section class="w-full h-full flex-1 flex flex-col min-h-0">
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
              </section>
            </div>
          {:else}
            <div transition:fly={{ x: 0, y: 20, duration: 200, opacity: 0 }}>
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
            </div>
          {/if}
        {/key}
      </div>
    </main>
  </div>
{:else}
  <main id="main-content" tabindex="-1" class="flex-1 overflow-y-auto relative">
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
  </main>
{/if}
