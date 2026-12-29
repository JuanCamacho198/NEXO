<script lang="ts">
  import ArrowRight from 'lucide-svelte/icons/arrow-right';
  import X from 'lucide-svelte/icons/x';
  import { untrack } from 'svelte';
  import type { CbzComicInfo } from '$lib/shared/api/cbzApi';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { ReaderSettings } from '$lib/shared/types';
  import type { FitMode } from '../chrome/fitZoom';
  import { getReaderStageTheme } from '../chrome/readerStageTheme';
  import PageBookmarkRibbon from '../chrome/PageBookmarkRibbon.svelte';
  import { hasEditableContext } from '../viewer-epub/keyboardNav';
  import {
    analyzeImageAutoCrop,
    combineCropWithSplitHalf,
    computeCroppedFrameLayout,
    hasMeaningfulCrop,
    type CroppedFrameLayout,
  } from './cbzAutoCrop';
  import {
    buildSinglePageSteps,
    buildSpreads,
    findSpreadIndexForPage,
    findStepIndexForPage,
    isWideSplashPage,
    orderedSpreadPages,
    resolveHorizontalNavigation,
    resolveTapZoneNavigation,
    type CbzSplitHalf,
  } from './cbzLayout';
  import {
    buildCbzImageFilterCss,
    DEFAULT_CBZ_PREFS,
    hasSavedCbzPrefs,
    type CbzBookPrefs,
  } from './cbzPrefs';
  import { createCbzArchiveState } from './useCbzArchive.svelte';

  const MIN_SCALE = 0.5;
  const MAX_SCALE = 4.0;
  const DOUBLE_CLICK_ZOOM = 2.0;
  const WEBTOON_WINDOW_RADIUS = 6;

  type Props = {
    filePath: string;
    bookId: string;
    initialPage?: number;
    pageBookmarked?: boolean;
    bookmarkLabel?: string;
    prefs?: CbzBookPrefs;
    onPrefsAutoDetected?: (partial: Partial<CbzBookPrefs>) => void;
    onComicInfoLoaded?: (info: CbzComicInfo | null) => void;
    nextVolume?: { id: string; title: string } | null;
    onOpenNextVolume?: () => void;
    onPageChange?: (page: number, total: number) => void;
    onSessionProgress?: (event: {
      startedAt: string;
      endedAt?: string;
      durationSeconds: number;
      startPercentage?: number;
      endPercentage?: number;
    }) => void;
    readerSettings?: ReaderSettings;
    isFullscreen?: boolean;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let {
    filePath,
    bookId,
    initialPage = 1,
    pageBookmarked = false,
    bookmarkLabel = '',
    prefs = DEFAULT_CBZ_PREFS,
    onPrefsAutoDetected = undefined,
    onComicInfoLoaded = undefined,
    nextVolume = null,
    onOpenNextVolume = undefined,
    onPageChange = undefined,
    onSessionProgress = undefined,
    readerSettings = undefined,
    isFullscreen = false,
    t,
  }: Props = $props();

  let currentPage = $state(1);
  let currentSplitHalf = $state<CbzSplitHalf | null>(null);
  let dismissedNextVolume = $state(false);
  let scale = $state(1.0);
  let fitMode = $state<FitMode>('page');
  let panX = $state(0);
  let panY = $state(0);
  let isDragging = $state(false);
  let dragStartX = 0;
  let dragStartY = 0;
  let dragOriginX = 0;
  let dragOriginY = 0;
  let didDrag = false;
  let awaitingFirstMove = $state(false);

  let stageEl: HTMLDivElement | undefined = $state();
  let webtoonContainer: HTMLDivElement | undefined = $state();
  let sessionStartAt = new Date().toISOString();
  let sessionStartPercent = 0;

  // Keep references to mounted <img> nodes so toggling `autoCrop` on analyzes
  // already-loaded pages immediately without waiting for another load event.
  const loadedImageNodes = new Map<number, HTMLImageElement>();

  const archive = createCbzArchiveState({
    getBookId: () => bookId,
    getFilePath: () => filePath,
    onOpened: ({ pageCount, isManga, comicInfo }) => {
      onComicInfoLoaded?.(comicInfo);
      if (isManga && !hasSavedCbzPrefs(bookId)) {
        onPrefsAutoDetected?.({ direction: 'rtl' });
      }
      const clamped = clampPage(initialPage, pageCount);
      currentPage = clamped;
      currentSplitHalf = null;
      dismissedNextVolume = false;
      awaitingFirstMove = true;
      sessionStartAt = new Date().toISOString();
      sessionStartPercent = pageCount > 0 ? (clamped / pageCount) * 100 : 0;
      onPageChange?.(clamped, pageCount);
      archive.preloadAround(clamped - 1, 2);
    },
  });

  const stageTheme = $derived(getReaderStageTheme(readerSettings?.themeMode));
  const visualFilterStyle = $derived(
    buildCbzImageFilterCss({
      colorFilter: prefs.colorFilter,
      contrastBoost: prefs.contrastBoost,
      readerBrightness: readerSettings?.brightness,
      readerContrast: readerSettings?.contrast,
    }),
  );

  const spreads = $derived.by(() => {
    const dims = archive.getDimensionsMap();
    return buildSpreads(archive.pageCount, {
      mode: prefs.mode,
      coverAlone: prefs.coverAlone,
      dimensions: dims,
    });
  });

  const singleSteps = $derived.by(() => {
    const dims = archive.getDimensionsMap();
    return buildSinglePageSteps(archive.pageCount, {
      autoSplitSpreads: prefs.autoSplitSpreads,
      direction: prefs.direction,
      dimensions: dims,
    });
  });

  const activeSplitHalf = $derived.by<CbzSplitHalf | null>(() => {
    if (prefs.mode !== 'single' || !prefs.autoSplitSpreads) return null;
    const dim = archive.getDimensions(currentPage - 1);
    if (!isWideSplashPage(dim)) return null;
    return currentSplitHalf ?? (prefs.direction === 'rtl' ? 'right' : 'left');
  });

  const currentSpreadIndex = $derived(findSpreadIndexForPage(spreads, currentPage - 1));
  const currentSpread = $derived(spreads[currentSpreadIndex] ?? null);
  const visibleSpreadPages = $derived(
    currentSpread ? orderedSpreadPages(currentSpread, prefs.direction) : [],
  );

  const isOnFinalStep = $derived.by(() => {
    if (archive.pageCount <= 0) return false;
    if (prefs.mode === 'double') {
      return currentSpreadIndex >= spreads.length - 1;
    }
    if (prefs.mode === 'single' && prefs.autoSplitSpreads) {
      const idx = findStepIndexForPage(singleSteps, currentPage - 1, activeSplitHalf);
      return idx >= singleSteps.length - 1;
    }
    return currentPage >= archive.pageCount;
  });

  const showNextVolumeBanner = $derived(
    !archive.loading &&
      !archive.error &&
      isOnFinalStep &&
      nextVolume !== null &&
      typeof onOpenNextVolume === 'function' &&
      !dismissedNextVolume,
  );

  const formattedError = $derived.by(() => {
    if (!archive.error) return null;
    if (archive.error.includes('CBR_RAR_UNSUPPORTED')) {
      return t('reader.cbz.cbrRarUnsupported');
    }
    return archive.error;
  });

  // Webtoon virtualized window around currentPage (0-based indices).
  const webtoonRange = $derived.by(() => {
    if (prefs.mode !== 'webtoon' || archive.pageCount === 0) return { start: 0, end: -1 };
    const center = currentPage - 1;
    const start = Math.max(0, center - WEBTOON_WINDOW_RADIUS);
    const end = Math.min(archive.pageCount - 1, center + WEBTOON_WINDOW_RADIUS);
    return { start, end };
  });

  function clampPage(page: number, total: number): number {
    if (total <= 0) return 1;
    return Math.max(1, Math.min(total, Math.trunc(page)));
  }

  function clampScale(next: number): number {
    if (!Number.isFinite(next)) return 1.0;
    return Math.min(MAX_SCALE, Math.max(MIN_SCALE, Math.round(next * 100) / 100));
  }

  function flushReadingSession(): void {
    const endedAt = new Date().toISOString();
    const durationSeconds = Math.max(
      0,
      Math.round((Date.parse(endedAt) - Date.parse(sessionStartAt)) / 1000),
    );
    const endPercentage =
      archive.pageCount > 0 ? Math.min(100, (currentPage / archive.pageCount) * 100) : 0;
    if (durationSeconds > 0 && archive.pageCount > 0) {
      onSessionProgress?.({
        startedAt: sessionStartAt,
        endedAt,
        durationSeconds,
        startPercentage: sessionStartPercent,
        endPercentage,
      });
    }
    sessionStartAt = endedAt;
    sessionStartPercent = endPercentage;
  }

  function commitPage(
    nextPage: number,
    userInitiated = true,
    nextSplitHalf: CbzSplitHalf | null = null,
  ): boolean {
    if (archive.pageCount <= 0) return false;
    const clamped = clampPage(nextPage, archive.pageCount);
    if (userInitiated) awaitingFirstMove = false;
    const changed = clamped !== currentPage;
    currentPage = clamped;
    currentSplitHalf = nextSplitHalf;
    if (changed) {
      panX = 0;
      panY = 0;
      dismissedNextVolume = false;
      onPageChange?.(clamped, archive.pageCount);
    }
    archive.preloadAround(clamped - 1, 2);
    return changed || clamped === currentPage;
  }

  function getFrameLayout(
    pageIndex: number,
    splitHalf: CbzSplitHalf | null,
  ): CroppedFrameLayout | null {
    const dim = archive.getDimensions(pageIndex);
    if (!dim) return null;
    const rawCrop = prefs.autoCrop ? archive.getCropBox(pageIndex) : undefined;
    const effectiveCrop = combineCropWithSplitHalf(rawCrop, splitHalf);
    if (!hasMeaningfulCrop(effectiveCrop)) return null;
    return computeCroppedFrameLayout(dim, effectiveCrop);
  }

  function framedBoxStyle(layout: CroppedFrameLayout, spreadCount: number): string {
    if (fitMode === 'width') {
      const widthCss = spreadCount === 2 ? '50%' : '100%';
      return `width: ${widthCss}; aspect-ratio: ${layout.aspectRatio};`;
    }
    const maxCqw = spreadCount === 2 ? '49cqw' : '100cqw';
    return `width: min(${maxCqw}, calc(100cqh * ${layout.aspectRatio})); height: min(100cqh, calc(${maxCqw} / ${layout.aspectRatio}));`;
  }

  function framedImgStyle(layout: CroppedFrameLayout): string {
    return `width: ${layout.imgWidthPct}%; height: ${layout.imgHeightPct}%; max-width: none; max-height: none; transform: translate(${layout.translateXPct}%, ${layout.translateYPct}%);`;
  }

  // Open archive whenever bookId or filePath changes; clean up on unmount.
  $effect(() => {
    void bookId;
    void filePath;
    untrack(() => {
      scale = 1.0;
      panX = 0;
      panY = 0;
      currentSplitHalf = null;
      dismissedNextVolume = false;
      loadedImageNodes.clear();
      fitMode = prefs.fitMode;
      void archive.open();
    });
    return () => {
      flushReadingSession();
      loadedImageNodes.clear();
      archive.dispose();
    };
  });

  // Sync fitMode from persisted preferences when switching books or settings.
  $effect(() => {
    fitMode = prefs.fitMode;
  });

  // Reset manual split-half override when mode/autoSplit/direction changes.
  $effect(() => {
    void prefs.mode;
    void prefs.autoSplitSpreads;
    void prefs.direction;
    currentSplitHalf = null;
  });

  // Analyze already-loaded visible images immediately when autoCrop is toggled on.
  $effect(() => {
    if (!prefs.autoCrop) return;
    for (const [pageIdx, img] of loadedImageNodes.entries()) {
      if (img.complete && img.naturalWidth > 0 && !archive.getCropBox(pageIdx)) {
        archive.recordCropBox(pageIdx, analyzeImageAutoCrop(img));
      }
    }
  });

  // Apply late remote progress restore while user has not yet moved.
  $effect(() => {
    const target = initialPage;
    if (!awaitingFirstMove || archive.pageCount <= 0) return;
    const clamped = clampPage(target, archive.pageCount);
    if (clamped !== currentPage) {
      currentPage = clamped;
      currentSplitHalf = null;
      archive.preloadAround(clamped - 1, 2);
      onPageChange?.(clamped, archive.pageCount);
    }
  });

  // Ensure all visible pages in the current spread or webtoon window are loaded.
  $effect(() => {
    if (archive.pageCount <= 0) return;
    if (prefs.mode === 'webtoon') {
      const { start, end } = webtoonRange;
      for (let i = start; i <= end; i += 1) {
        void archive.ensurePage(i);
      }
    } else {
      for (const idx of visibleSpreadPages) {
        void archive.ensurePage(idx);
      }
      archive.preloadAround(currentPage - 1, 2);
    }
  });

  // Keyboard navigation (RTL/LTR aware).
  $effect(() => {
    const handleKeydown = (e: KeyboardEvent): void => {
      if (hasEditableContext(e.target as Element | null)) return;
      if (e.ctrlKey || e.metaKey || e.altKey) return;

      if (e.key === 'ArrowLeft' || e.key === 'ArrowRight') {
        if (prefs.mode === 'webtoon') return;
        e.preventDefault();
        const intent = resolveHorizontalNavigation(e.key, prefs.direction);
        if (intent === 'next') void navigateNext();
        else void navigatePrev();
        return;
      }
      if (e.key === 'PageDown' || (e.key === ' ' && !e.shiftKey)) {
        if (prefs.mode === 'webtoon') return;
        e.preventDefault();
        void navigateNext();
        return;
      }
      if (e.key === 'PageUp' || (e.key === ' ' && e.shiftKey)) {
        if (prefs.mode === 'webtoon') return;
        e.preventDefault();
        void navigatePrev();
        return;
      }
      if (e.key === 'Home') {
        e.preventDefault();
        void navigateToPage(1);
        return;
      }
      if (e.key === 'End' && archive.pageCount > 0) {
        e.preventDefault();
        void navigateToPage(archive.pageCount);
      }
    };

    window.addEventListener('keydown', handleKeydown);
    return () => window.removeEventListener('keydown', handleKeydown);
  });

  function scrollToWebtoonPage(pageOneBased: number): void {
    const container = webtoonContainer;
    if (!container) return;
    const el = container.querySelector<HTMLElement>(`[data-cbz-page="${pageOneBased - 1}"]`);
    el?.scrollIntoView({ behavior: 'auto', block: 'start' });
  }

  function handleWebtoonScroll(): void {
    const container = webtoonContainer;
    if (!container || archive.pageCount <= 0) return;
    const containerRect = container.getBoundingClientRect();
    const probeY = containerRect.top + containerRect.height * 0.35;
    const nodes = container.querySelectorAll<HTMLElement>('[data-cbz-page]');
    let bestPage: number | null = null;
    for (const node of nodes) {
      const rect = node.getBoundingClientRect();
      if (rect.bottom >= probeY && rect.top <= probeY) {
        bestPage = Number(node.dataset.cbzPage) + 1;
        break;
      }
    }
    if (bestPage !== null && bestPage !== currentPage) {
      awaitingFirstMove = false;
      currentPage = bestPage;
      onPageChange?.(bestPage, archive.pageCount);
      archive.preloadAround(bestPage - 1, 2);
    }
  }

  function handleStagePointerDown(e: PointerEvent): void {
    if (scale <= 1.0 || e.button !== 0) return;
    isDragging = true;
    didDrag = false;
    dragStartX = e.clientX;
    dragStartY = e.clientY;
    dragOriginX = panX;
    dragOriginY = panY;
    (e.currentTarget as HTMLElement).setPointerCapture(e.pointerId);
  }

  function handleStagePointerMove(e: PointerEvent): void {
    if (!isDragging) return;
    const dx = e.clientX - dragStartX;
    const dy = e.clientY - dragStartY;
    if (Math.abs(dx) > 4 || Math.abs(dy) > 4) didDrag = true;
    panX = dragOriginX + dx;
    panY = dragOriginY + dy;
  }

  function handleStagePointerUp(e: PointerEvent): void {
    if (!isDragging) return;
    isDragging = false;
    try {
      (e.currentTarget as HTMLElement).releasePointerCapture(e.pointerId);
    } catch {}
  }

  function handleStageClick(e: MouseEvent): void {
    if (prefs.mode === 'webtoon') return;
    if (didDrag) {
      didDrag = false;
      return;
    }
    if (scale > 1.0) return;
    const el = stageEl;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    if (rect.width <= 0) return;
    const normalizedX = (e.clientX - rect.left) / rect.width;
    const intent = resolveTapZoneNavigation(normalizedX, prefs.direction);
    if (intent === 'next') void navigateNext();
    else if (intent === 'prev') void navigatePrev();
  }

  function handleStageDoubleClick(): void {
    if (scale > 1.05) {
      resetZoom();
    } else {
      scale = DOUBLE_CLICK_ZOOM;
      panX = 0;
      panY = 0;
    }
  }

  function handleImageLoad(pageIndex: number, event: Event): void {
    const img = event.currentTarget as HTMLImageElement | null;
    if (!img) return;
    loadedImageNodes.set(pageIndex, img);
    if (img.naturalWidth > 0 && img.naturalHeight > 0) {
      archive.recordDimensions(pageIndex, img.naturalWidth, img.naturalHeight);
      if (prefs.autoCrop && !archive.getCropBox(pageIndex)) {
        archive.recordCropBox(pageIndex, analyzeImageAutoCrop(img));
      }
    }
  }

  // ─── Exported Viewer API (consumed by cbzViewerHandle & ReaderWorkspace) ───

  export async function navigateToPage(page: number): Promise<boolean> {
    const ok = commitPage(page, true, null);
    if (ok && prefs.mode === 'webtoon') {
      requestAnimationFrame(() => scrollToWebtoonPage(currentPage));
    }
    return ok;
  }

  export async function navigatePrev(): Promise<boolean> {
    if (archive.pageCount <= 0) return false;
    if (prefs.mode === 'double') {
      const prevIdx = currentSpreadIndex - 1;
      if (prevIdx < 0) return false;
      const targetPage = (spreads[prevIdx]?.pages[0] ?? 0) + 1;
      return commitPage(targetPage, true, null);
    }
    if (prefs.mode === 'single' && prefs.autoSplitSpreads) {
      const stepIdx = findStepIndexForPage(singleSteps, currentPage - 1, activeSplitHalf);
      if (stepIdx <= 0) return false;
      const target = singleSteps[stepIdx - 1]!;
      if (target.pageIndex + 1 === currentPage) {
        awaitingFirstMove = false;
        currentSplitHalf = target.half;
        panX = 0;
        panY = 0;
        return true;
      }
      return commitPage(target.pageIndex + 1, true, target.half);
    }
    if (currentPage <= 1) return false;
    const ok = commitPage(currentPage - 1, true, null);
    if (ok && prefs.mode === 'webtoon') {
      requestAnimationFrame(() => scrollToWebtoonPage(currentPage));
    }
    return ok;
  }

  export async function navigateNext(): Promise<boolean> {
    if (archive.pageCount <= 0) return false;
    if (prefs.mode === 'double') {
      const nextIdx = currentSpreadIndex + 1;
      if (nextIdx >= spreads.length) return false;
      const targetPage = (spreads[nextIdx]?.pages[0] ?? 0) + 1;
      return commitPage(targetPage, true, null);
    }
    if (prefs.mode === 'single' && prefs.autoSplitSpreads) {
      const stepIdx = findStepIndexForPage(singleSteps, currentPage - 1, activeSplitHalf);
      if (stepIdx + 1 >= singleSteps.length) return false;
      const target = singleSteps[stepIdx + 1]!;
      if (target.pageIndex + 1 === currentPage) {
        awaitingFirstMove = false;
        currentSplitHalf = target.half;
        panX = 0;
        panY = 0;
        return true;
      }
      return commitPage(target.pageIndex + 1, true, target.half);
    }
    if (currentPage >= archive.pageCount) return false;
    const ok = commitPage(currentPage + 1, true, null);
    if (ok && prefs.mode === 'webtoon') {
      requestAnimationFrame(() => scrollToWebtoonPage(currentPage));
    }
    return ok;
  }

  export function getCurrentPage(): number {
    return currentPage;
  }

  export function getTotalPages(): number {
    return archive.pageCount;
  }

  export function setScale(nextScale: number): void {
    scale = clampScale(nextScale);
    if (scale <= 1.0) {
      panX = 0;
      panY = 0;
    }
  }

  export function getScale(): number {
    return scale;
  }

  export function applyFit(mode: FitMode): void {
    fitMode = mode;
    scale = 1.0;
    panX = 0;
    panY = 0;
  }

  export function resetZoom(): void {
    scale = 1.0;
    panX = 0;
    panY = 0;
  }
</script>

<div
  class="relative flex h-full min-h-0 w-full flex-col overflow-hidden select-none"
  style:background-color={stageTheme.stageBg}
  data-testid="cbz-viewer"
  data-cbz-mode={prefs.mode}
  data-cbz-direction={prefs.direction}
  data-cbz-filter={prefs.colorFilter}
  data-cbz-split-half={activeSplitHalf ?? ''}
>
  <PageBookmarkRibbon
    visible={pageBookmarked}
    label={bookmarkLabel}
    placement={isFullscreen ? 'top-0 right-8' : 'top-2 right-6'}
  />

  {#if archive.loading}
    <div
      class="flex flex-1 flex-col items-center justify-center gap-3 text-(--color-text-muted)"
      role="status"
      aria-live="polite"
    >
      <div
        class="size-9 animate-spin rounded-full border-2 border-(--color-edge) border-t-(--color-brand)"
        aria-hidden="true"
      ></div>
      <span class="text-sm">{t('reader.cbz.loading')}</span>
    </div>
  {:else if formattedError}
    <div
      class="flex flex-1 flex-col items-center justify-center gap-2 px-6 text-center text-(--color-text-muted)"
      role="alert"
    >
      <p class="text-sm font-medium text-(--color-primary)">{t('reader.cbz.loadError')}</p>
      <p class="max-w-md text-xs opacity-80">{formattedError}</p>
    </div>
  {:else if prefs.mode === 'webtoon'}
    <!-- Webtoon continuous vertical scroll (0 px gap between panels) -->
    <!-- svelte-ignore a11y_no_static_element_interactions -->
    <div
      bind:this={webtoonContainer}
      class="flex-1 overflow-y-auto overflow-x-hidden"
      onscroll={handleWebtoonScroll}
      ondblclick={handleStageDoubleClick}
      data-testid="cbz-webtoon-scroll"
    >
      <div
        class="mx-auto flex flex-col items-center"
        style="gap: 0px; width: {Math.round(scale * 100)}%; max-width: {scale > 1
          ? 'none'
          : '920px'}; {visualFilterStyle}"
      >
        {#each Array.from({ length: archive.pageCount }, (_, i) => i) as pageIdx (pageIdx)}
          {@const inWindow = pageIdx >= webtoonRange.start && pageIdx <= webtoonRange.end}
          {@const pageUrl = inWindow ? archive.getPageUrl(pageIdx) : null}
          {@const frameLayout = pageUrl ? getFrameLayout(pageIdx, null) : null}
          <div
            data-cbz-page={pageIdx}
            class="flex w-full items-center justify-center"
            style="min-height: {pageUrl ? 'auto' : '640px'};"
          >
            {#if pageUrl && frameLayout}
              <div
                class="relative w-full overflow-hidden"
                style="aspect-ratio: {frameLayout.aspectRatio};"
              >
                <img
                  src={pageUrl}
                  alt={t('reader.cbz.pageAlt', { page: pageIdx + 1, total: archive.pageCount })}
                  class="block select-none"
                  style={framedImgStyle(frameLayout)}
                  draggable="false"
                  decoding="async"
                  onload={(e) => handleImageLoad(pageIdx, e)}
                />
              </div>
            {:else if pageUrl}
              <img
                src={pageUrl}
                alt={t('reader.cbz.pageAlt', { page: pageIdx + 1, total: archive.pageCount })}
                class="block h-auto w-full select-none"
                draggable="false"
                decoding="async"
                onload={(e) => handleImageLoad(pageIdx, e)}
              />
            {:else if inWindow}
              <div
                class="flex h-[640px] w-full items-center justify-center bg-black/5 text-xs text-(--color-text-muted)"
              >
                {pageIdx + 1} / {archive.pageCount}
              </div>
            {/if}
          </div>
        {/each}
      </div>
    </div>
  {:else}
    <!-- Single LTR, Manga RTL, Auto-split Spread, or Double-page spread viewport -->
    <!-- svelte-ignore a11y_click_events_have_key_events -->
    <!-- svelte-ignore a11y_no_static_element_interactions -->
    <div
      bind:this={stageEl}
      class="flex flex-1 min-h-0 items-center justify-center overflow-auto {scale > 1
        ? isDragging
          ? 'cursor-grabbing'
          : 'cursor-grab'
        : 'cursor-pointer'}"
      style="container-type: size;"
      onclick={handleStageClick}
      ondblclick={handleStageDoubleClick}
      onpointerdown={handleStagePointerDown}
      onpointermove={handleStagePointerMove}
      onpointerup={handleStagePointerUp}
      onpointercancel={handleStagePointerUp}
      data-testid="cbz-stage"
    >
      <div
        class="flex items-center justify-center transition-transform duration-75 ease-out {visibleSpreadPages.length ===
        2
          ? 'gap-1'
          : ''}"
        style="transform: translate({panX}px, {panY}px) scale({scale}); transform-origin: center center; {visualFilterStyle}"
        class:h-full={fitMode === 'page'}
        class:w-full={fitMode === 'width'}
      >
        {#each visibleSpreadPages as pageIdx (pageIdx)}
          {@const pageUrl = archive.getPageUrl(pageIdx)}
          {@const splitForPage = visibleSpreadPages.length === 1 ? activeSplitHalf : null}
          {@const frameLayout = pageUrl ? getFrameLayout(pageIdx, splitForPage) : null}
          {#if pageUrl && frameLayout}
            <div
              class="relative shrink-0 overflow-hidden shadow-sm"
              style={framedBoxStyle(frameLayout, visibleSpreadPages.length)}
              data-testid="cbz-framed-page"
            >
              <img
                src={pageUrl}
                alt={t('reader.cbz.pageAlt', { page: pageIdx + 1, total: archive.pageCount })}
                class="block select-none"
                style={framedImgStyle(frameLayout)}
                draggable="false"
                decoding="async"
                onload={(e) => handleImageLoad(pageIdx, e)}
              />
            </div>
          {:else if pageUrl}
            <img
              src={pageUrl}
              alt={t('reader.cbz.pageAlt', { page: pageIdx + 1, total: archive.pageCount })}
              class="block select-none object-contain shadow-sm {fitMode === 'width'
                ? visibleSpreadPages.length === 2
                  ? 'h-auto w-1/2'
                  : 'h-auto w-full'
                : visibleSpreadPages.length === 2
                  ? 'max-h-full max-w-[49vw]'
                  : 'max-h-full max-w-full'}"
              draggable="false"
              decoding="async"
              onload={(e) => handleImageLoad(pageIdx, e)}
            />
          {:else}
            <div
              class="flex h-96 w-72 items-center justify-center rounded-lg bg-black/10 text-xs text-(--color-text-muted)"
            >
              <div
                class="size-6 animate-spin rounded-full border-2 border-(--color-edge) border-t-(--color-brand)"
                aria-hidden="true"
              ></div>
            </div>
          {/if}
        {/each}
      </div>
    </div>
  {/if}

  {#if showNextVolumeBanner && nextVolume}
    <div
      class="pointer-events-none absolute inset-x-0 bottom-5 z-20 flex justify-center px-4"
      data-testid="cbz-next-volume-banner"
    >
      <div
        class="pointer-events-auto flex max-w-md items-center gap-1 rounded-full border border-(--color-edge) bg-(--color-reader-chrome)/95 py-1.5 pr-1.5 pl-4 shadow-lg backdrop-blur-md"
      >
        <button
          type="button"
          class="flex min-w-0 cursor-pointer items-center gap-2 text-sm font-medium text-(--color-primary) transition-colors hover:text-(--color-brand-text) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
          data-testid="cbz-next-volume-button"
          onclick={(e) => {
            e.stopPropagation();
            onOpenNextVolume?.();
          }}
        >
          <span class="truncate">
            {t('reader.cbz.nextVolume', { title: nextVolume.title })}
          </span>
          <ArrowRight size={15} strokeWidth={2} class="shrink-0" aria-hidden="true" />
        </button>
        <button
          type="button"
          class="flex size-7 shrink-0 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--color-surface-hover) hover:text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
          aria-label={t('reader.cbz.dismissNextVolume')}
          onclick={(e) => {
            e.stopPropagation();
            dismissedNextVolume = true;
          }}
        >
          <X size={14} strokeWidth={2} aria-hidden="true" />
        </button>
      </div>
    </div>
  {/if}
</div>
