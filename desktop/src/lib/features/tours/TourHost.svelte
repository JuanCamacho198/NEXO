<script lang="ts">
  import { untrack } from 'svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { ReaderBook } from '$lib/shared/types';
  import { metricsStore } from '$lib/shared/logger/MetricsStore';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
  import { discoverState } from '$lib/features/discover/DiscoverDomainState.svelte';
  import { openableLibraryBook } from '$lib/features/discover/discoverLibraryMatch';
  import { tourState } from './tourState.svelte';
  import {
    FIRST_HIGHLIGHT_TIP,
    LIBRARY_TOUR,
    READER_TOUR,
    TourRun,
    sampleBookFor,
    type TourDefinition,
  } from './tourSteps';
  import { readerTourSignals } from './readerTourSignals.svelte';
  import TourOverlay from './TourOverlay.svelte';

  type Props = {
    /** App initialized; the splash and open dialogs are detected in the DOM. */
    ready: boolean;
    route: string;
    userId: string | null;
    accountSession: boolean;
    locale: string;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onOpenBook: (book: ReaderBook) => void;
  };

  let { ready, route, userId, accountSession, locale, t, onOpenBook }: Props = $props();

  // Anything that must never sit under a tour: the launch splash, dialogs,
  // sheets and open menus. The tour's own bubble is a dialog too.
  const BLOCKER_SELECTOR =
    '[data-testid="launch-splash"], [role="dialog"]:not([data-tour-bubble]), [role="alertdialog"], [role="menu"]';
  // The library screen flies in; wait for it to settle before measuring.
  const SETTLE_MS = 350;

  let run = $state<TourRun | null>(null);
  let stepIndex = $state(0);
  let clear = $state(false);

  $effect(() => {
    const id = userId;
    const account = accountSession;
    untrack(() => {
      run = null;
      void tourState.activate(id, account);
    });
  });

  // The reader tour wins over the tip: the tip only follows a finished tour.
  const pendingTour = $derived.by((): TourDefinition | null => {
    if (run) return run.tour;
    if (!ready || !tourState.loaded) return null;
    if (route === 'library') return tourState.isCompleted(LIBRARY_TOUR.id) ? null : LIBRARY_TOUR;
    if (route !== 'reader' || !readerTourSignals.contentReady) return null;
    if (!tourState.isCompleted(READER_TOUR.id)) return READER_TOUR;
    if (readerTourSignals.highlightSaved && !tourState.isCompleted(FIRST_HIGHLIGHT_TIP.id)) {
      return FIRST_HIGHLIGHT_TIP;
    }
    return null;
  });

  const candidate = $derived(
    ready && tourState.loaded && pendingTour !== null && route === pendingTour.route,
  );

  const activeTour = $derived(pendingTour ?? LIBRARY_TOUR);
  const step = $derived(activeTour.steps[stepIndex] ?? activeTour.steps[0]);

  // A tour left half-way (back to the library) starts over next time.
  $effect(() => {
    if (run && run.tour.route !== route) {
      untrack(() => {
        run = null;
        stepIndex = 0;
      });
    }
  });

  // Pauses while something blocks the screen or the step's anchor is missing,
  // and resumes on the same step once it is clear again.
  $effect(() => {
    if (!candidate) {
      clear = false;
      return;
    }
    const target = step.target;
    let frame = 0;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const check = (): void => {
      frame = 0;
      const ok =
        !document.querySelector(BLOCKER_SELECTOR) &&
        !!document.querySelector(`[data-tour="${target}"]`);
      if (!ok) {
        clearTimeout(timer);
        timer = undefined;
        clear = false;
      } else if (!clear && timer === undefined) {
        timer = setTimeout(() => {
          timer = undefined;
          clear = true;
        }, SETTLE_MS);
      }
    };
    const schedule = (): void => {
      if (frame === 0) frame = requestAnimationFrame(check);
    };
    const observer = new MutationObserver(schedule);
    observer.observe(document.body, { childList: true, subtree: true });
    check();
    return () => {
      observer.disconnect();
      cancelAnimationFrame(frame);
      clearTimeout(timer);
    };
  });

  const visible = $derived(candidate && clear);

  $effect(() => {
    if (visible && !run) {
      untrack(() => {
        run = new TourRun(activeTour, (event) => metricsStore.record(event));
        stepIndex = 0;
      });
    }
  });

  $effect(() => {
    void stepIndex;
    if (visible) untrack(() => run?.showCurrent());
  });

  function finish(): void {
    if (!run) return;
    const id = run.tour.id;
    run = null;
    stepIndex = 0;
    void tourState.complete(id);
  }

  function handleNext(): void {
    if (!run) return;
    if (run.next()) finish();
    else stepIndex = run.index;
  }

  function handleSkip(): void {
    run?.skip();
    finish();
  }

  function handleSampleBook(): void {
    run?.completeEarly();
    finish();
    void openSampleBook();
  }

  async function openSampleBook(): Promise<void> {
    const book = sampleBookFor(locale);
    const existing = openableLibraryBook(libraryState.getBookById(book.id));
    if (existing) {
      onOpenBook(existing);
      return;
    }
    const offline = (): void => pushToast('info', t('tour_sample_book_offline'));
    if (typeof navigator !== 'undefined' && navigator.onLine === false) {
      offline();
      return;
    }
    // The tour has already closed; without this the download runs silently.
    pushToast('info', t('discover.downloading'));
    try {
      await discoverState.startDownloadUrl(book, book.downloadUrl ?? '');
    } catch {
      offline();
      return;
    }
    const imported = openableLibraryBook(libraryState.getBookById(book.id));
    if (discoverState.downloadState === 'imported' && imported) onOpenBook(imported);
    else offline();
  }
</script>

{#if visible && run}
  <TourOverlay
    targetId={step.target}
    title={t(step.titleKey)}
    body={t(step.bodyKey)}
    {stepIndex}
    stepCount={activeTour.steps.length}
    stepLabel={t('tour_step_of', { current: stepIndex + 1, total: activeTour.steps.length })}
    nextLabel={stepIndex === activeTour.steps.length - 1 ? t('tour_done') : t('tour_next')}
    skipLabel={t('tour_skip')}
    extraLabel={step.sampleBook ? t('tour_sample_book') : undefined}
    onExtra={step.sampleBook ? handleSampleBook : undefined}
    onNext={handleNext}
    onSkip={handleSkip}
  />
{/if}
