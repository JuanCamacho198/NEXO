<script lang="ts">
  import { onMount } from 'svelte';
  import { debugState } from './lib/shared/debug/debugState.svelte';
  import DebugToggle from '$lib/shared/debug/DebugToggle.svelte';
  import { loadDebugEnabled } from '$lib/shared/services/debugPreferences';
  import DebugPanel from '$lib/shared/debug/DebugPanel.svelte';
  import { appState } from '$lib/shared/stores/AppState.svelte';
  import AppRouter from '$lib/shared/ui/layout/AppRouter.svelte';
  import AppModals from '$lib/shared/ui/layout/AppModals.svelte';
  import AudiobookMiniPlayer from '$lib/features/audiobook/AudiobookMiniPlayer.svelte';
  import { audiobookPlayerStore } from '$lib/features/audiobook/audiobookPlayerStore.svelte';
  import ImportProgressBanner from '$lib/shared/ui/feedback/ImportProgressBanner.svelte';
  import BackgroundDownloadsPill from '$lib/shared/ui/feedback/BackgroundDownloadsPill.svelte';
  import SyncAuthBanner from '$lib/shared/ui/feedback/SyncAuthBanner.svelte';
  import CustomTitlebar from '$lib/shared/ui/layout/CustomTitlebar.svelte';
  import { routeShowsShell } from '$lib/shared/ui/layout/routeLayout';
  import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';
  import { navigationState } from '$lib/shared/stores/NavigationDomainState.svelte';
  import { settingsState } from '$lib/shared/stores/SettingsDomainState.svelte';
  import { titlebarState } from '$lib/stores/titlebarState.svelte';
  import {
    installGlobalShortcuts,
    installMenuCommands,
    ShortcutHelpModal,
    CommandPalette,
  } from '$lib/shared/shortcuts';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import { logger } from '$lib/shared/logger/Logger';
  import { isBenignBrowserError } from '$lib/shared/utils/errorHygiene';
  import {
    defaultUpdateCheckDeps,
    resolveUpdateFeedUrl,
  } from '$lib/features/settings/update/updateChecker';
  import {
    startUpdateChecks,
    updatePrompt,
  } from '$lib/features/settings/update/updatePrompt.svelte';
  import UpdateDialog from '$lib/features/settings/update/UpdateDialog.svelte';
  import { scheduleAfterFirstPaint } from '$lib/features/settings/update/startupScheduling';
  import { checkSecretProtectionAtStartup } from '$lib/shared/services/secretProtectionNotice';
  import LaunchSplash from '$lib/features/splash/LaunchSplash.svelte';
  import TourHost from '$lib/features/tours/TourHost.svelte';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import { bulkImportState } from '$lib/shared/stores/BulkImportDomainState.svelte';
  import {
    installFileDropImport,
    type DragDropOverlayState,
  } from '$lib/shared/services/fileDropImport';

  let dragDropState = $state<DragDropOverlayState>({
    active: false,
    supported: true,
    fileCount: 0,
  });

  // The platform gate that decides whether the custom titlebar renders is
  // resolved inside `titlebarState` at module load, so the first paint is
  // already correct. See `$lib/stores/titlebarState.svelte` for why it must not
  // wait for a mount effect: the window runs with `decorations: false`, so a
  // gate stuck at `false` leaves a window with no controls at all.

  onMount(() => {
    appState.init();

    // Restore the persisted debug flag so the toggle survives a restart.
    // Default off: no debug chrome renders until Settings turns it on.
    void loadDebugEnabled().then((enabled) => {
      debugState.enabled = enabled;
    });

    // Secrets audit #08: on macOS/Linux the backend cannot seal secrets, so the
    // Supabase session is never persisted. Ask once, after first paint, and let
    // the notice reach the tray — never a modal, never a blocked boot.
    scheduleAfterFirstPaint(() => {
      void checkSecretProtectionAtStartup((message) => logger.warn(message));
    });

    // Global error handler (replaces Svelte 5's missing ErrorBoundary).
    // Benign browser layout/abort warnings are ignored silently. Real uncaught
    // errors and unhandled rejections route through the leveled logger for
    // Debug/Sentry diagnostics only — never surfaced as raw English toasts or
    // pushed into the user Notification Center.
    const handleError = (event: ErrorEvent | PromiseRejectionEvent): void => {
      const isRejection = event instanceof PromiseRejectionEvent;
      const message = isRejection
        ? (event.reason?.message ?? event.reason?.toString() ?? 'Unhandled Promise rejection')
        : event.message;
      const errorName = isRejection
        ? event.reason instanceof Error
          ? event.reason.name
          : typeof event.reason?.name === 'string'
            ? event.reason.name
            : null
        : event.error instanceof Error
          ? event.error.name
          : null;

      if (isBenignBrowserError(message, errorName)) {
        if (typeof event.preventDefault === 'function') {
          try {
            event.preventDefault();
          } catch {}
        }
        return;
      }

      logger.error(
        message,
        isRejection
          ? {
              kind: 'unhandledrejection',
              reason:
                event.reason instanceof Error
                  ? { name: event.reason.name, stack: event.reason.stack }
                  : String(event.reason),
            }
          : {
              kind: 'uncaught_error',
              filename: event.filename,
              lineno: event.lineno,
              colno: event.colno,
            },
        'app_shell',
      );
      if (isRejection && typeof event.preventDefault === 'function') {
        try {
          event.preventDefault();
        } catch {}
      }
    };

    window.addEventListener('error', handleError);
    window.addEventListener('unhandledrejection', handleError);
    const uninstallShortcuts = installGlobalShortcuts();
    // Native menu clicks arrive as event ids; this runs them through the same
    // command registry the palette and the keyboard use. Subscription is async
    // (it crosses IPC), so the cleanup is latched and awaited on teardown.
    let uninstallMenu: (() => void) | null = null;
    let uninstallFileDrop: (() => void) | null = null;
    let disposed = false;
    void installMenuCommands().then((unlisten) => {
      if (disposed) unlisten();
      else uninstallMenu = unlisten;
    });
    void installFileDropImport({
      onStateChange: (next) => {
        dragDropState = next;
      },
      onDropPaths: (paths) => {
        void bulkImportState.handleDroppedPaths(paths);
      },
    }).then((unlisten) => {
      if (disposed) unlisten();
      else uninstallFileDrop = unlisten;
    });

    return () => {
      disposed = true;
      window.removeEventListener('error', handleError);
      window.removeEventListener('unhandledrejection', handleError);
      uninstallShortcuts();
      uninstallMenu?.();
      uninstallFileDrop?.();
    };
  });

  $effect(() => {
    debugState.currentRoute = navigationState.route;
  });

  // Update checks: once after launch, then every few hours while the app stays
  // open (a desktop app can run for days). Deliberately last: the scheduler does
  // not even start its delay until the window has loaded and the main thread is
  // idle, so the feed round-trip never competes with first paint. A new version
  // is announced once, with a toast whose action opens the update dialog;
  // "remind me later" keeps a version quiet for a week.
  onMount(() => {
    let stopChecks: (() => void) | null = null;
    const cancelSchedule = scheduleAfterFirstPaint(() => {
      stopChecks = startUpdateChecks(
        () => defaultUpdateCheckDeps(resolveUpdateFeedUrl()),
        (state) => {
          updatePrompt.present(state);
          if (!updatePrompt.claimAnnouncement(state.feedVersion)) return;
          pushToast('info', appState.t('update.availableToast', { version: state.feedVersion }), {
            label: appState.t('update.view'),
            run: () => updatePrompt.show(),
          });
        },
        { isEnabled: () => updatePrompt.autoCheck },
      );
    });
    return () => {
      cancelSchedule();
      stopChecks?.();
    };
  });

  // Track viewport for debug panel (deferred to rAF to avoid ResizeObserver loop warnings)
  $effect(() => {
    if (typeof window === 'undefined') return;
    debugState.updateViewport();
    let frameId: number | null = null;
    const ro = new ResizeObserver(() => {
      if (typeof requestAnimationFrame !== 'function') {
        debugState.updateViewport();
        return;
      }
      if (frameId !== null) cancelAnimationFrame(frameId);
      frameId = requestAnimationFrame(() => {
        frameId = null;
        debugState.updateViewport();
      });
    });
    ro.observe(document.body);
    return () => {
      if (frameId !== null && typeof cancelAnimationFrame === 'function') {
        cancelAnimationFrame(frameId);
      }
      ro.disconnect();
    };
  });

  // Dynamically update HTML lang attribute when locale changes
  $effect(() => {
    document.documentElement.lang = settingsState.locale;
  });
</script>

<div class="flex flex-col h-screen bg-(--color-background) text-(--color-primary)">
  {#if titlebarState.isCustomTitlebar}
    <CustomTitlebar
      hidden={readerState.isFullscreen}
      floating={appState.isInitialized && routeShowsShell(navigationState.route)}
      overArtwork={appState.isInitialized && navigationState.route === 'welcome'}
    />
  {/if}
  <main class="flex flex-1 overflow-hidden">
    <!-- Skip link: visible only on keyboard focus for keyboard/screen reader users -->
    <a
      href="#main-content"
      class="sr-only focus:not-sr-only focus:fixed focus:top-3 focus:left-1/2 focus:-translate-x-1/2 focus:z-100 focus:px-4 focus:py-2.5 focus:rounded-lg focus:bg-(--color-accent-blue) focus:text-(--color-background) focus:text-sm focus:font-semibold focus:shadow-lg focus:outline-none focus:ring-2 focus:ring-white/50"
    >
      {appState.t('app.skipToContent')}
    </a>
    <AppRouter />
    <AppModals />
    <ImportProgressBanner />
    <BackgroundDownloadsPill
      t={appState.t}
      lifted={appState.isInitialized &&
        navigationState.route !== 'audiobook' &&
        audiobookPlayerStore.bookId !== null}
    />
    <SyncAuthBanner />
    {#if debugState.enabled}
      <DebugToggle />
      <DebugPanel />
    {/if}
    <ShortcutHelpModal t={appState.t} />
    <UpdateDialog t={appState.t} />
    <CommandPalette t={appState.t} />
    <TourHost
      ready={appState.isInitialized}
      route={navigationState.route}
      userId={authState.userId}
      accountSession={authState.isAuthenticated}
      locale={settingsState.locale}
      t={appState.t}
      onOpenBook={(book) => void appState.startReading(book)}
    />
  </main>
  {#if appState.isInitialized && navigationState.route !== 'audiobook' && audiobookPlayerStore.bookId !== null}
    <AudiobookMiniPlayer
      t={appState.t}
      onOpen={() => {
        const id = audiobookPlayerStore.bookId;
        if (id !== null) navigationState.openAudiobook(id);
      }}
    />
  {/if}
</div>
<LaunchSplash appReady={appState.isInitialized} />
{#if dragDropState.active}
  <div
    class="fixed inset-0 z-120 flex items-center justify-center bg-black/65 backdrop-blur-sm pointer-events-none p-8"
    role="status"
    aria-live="polite"
    data-testid="file-drop-overlay"
  >
    <div
      class={`flex max-w-md flex-col items-center gap-3 rounded-2xl border-2 border-dashed px-10 py-8 text-center shadow-2xl transition-colors ${
        dragDropState.supported
          ? 'border-(--color-accent-blue) bg-(--color-surface)'
          : 'border-red-400 bg-red-950/80'
      }`}
    >
      <p class="text-lg font-semibold text-(--color-primary)">
        {dragDropState.supported
          ? appState.t('import.dropOverlayTitle')
          : appState.t('import.dropOverlayUnsupported')}
      </p>
      <p class="text-sm text-(--color-secondary)">
        {appState.t('import.dropOverlaySubtitle')}
      </p>
    </div>
  </div>
{/if}
