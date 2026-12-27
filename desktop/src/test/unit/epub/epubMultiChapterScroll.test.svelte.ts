import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('svelte', () => ({
  onMount: vi.fn(),
  untrack: <T>(fn: () => T) => fn(),
}));

vi.mock('@tauri-apps/api/core', () => ({
  invoke: vi.fn(),
  convertFileSrc: vi.fn((path: string) => `asset://localhost/${String(path).replace(/\\/g, '/')}`),
}));

vi.mock('$lib/features/reader/viewer-epub/epubChapterRuntime', () => ({
  mountEpubChapterRuntime: vi.fn(() => () => {}),
}));

import { invoke } from '@tauri-apps/api/core';
import { createEpubRender } from '$lib/features/reader/viewer-epub/useEpubRender.svelte';
import { createEpubBridge } from '$lib/features/reader/viewer-epub/useEpubBridge.svelte';

describe('EPUB multi-chapter spine regressions (Pride and Prejudice)', () => {
  let rafQueue: FrameRequestCallback[] = [];

  beforeEach(() => {
    rafQueue = [];
    vi.stubGlobal('requestAnimationFrame', (cb: FrameRequestCallback) => {
      rafQueue.push(cb);
      return rafQueue.length;
    });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.clearAllMocks();
  });

  function flushRafs(maxRounds = 6): void {
    for (let i = 0; i < maxRounds && rafQueue.length > 0; i++) {
      const batch = rafQueue.splice(0, rafQueue.length);
      for (const cb of batch) cb(performance.now());
    }
  }

  it('runChapterRender does not overwrite pendingCfiScroll with first TOC entry fragment', async () => {
    vi.mocked(invoke).mockResolvedValue({
      index: 1,
      html: '<html><body><a id="Chapter_I"/><h2>Chapter I</h2><p>Text</p></body></html>',
      mime: 'application/xhtml+xml',
      chapterBasePath: 'OEBPS',
      chapterPath: 'OEBPS/part1.xhtml',
    });

    const iframeEl = document.createElement('iframe');
    const onloadRef: { current: (() => void) | null } = { current: null };
    Object.defineProperty(iframeEl, 'onload', {
      get: () => onloadRef.current,
      set: (fn: (() => void) | null) => {
        onloadRef.current = fn;
      },
      configurable: true,
    });
    Object.defineProperty(iframeEl, 'contentWindow', {
      value: {
        __cfiBridge: { setSpine: vi.fn() },
        __epubHighlightOverlay: { render: vi.fn() },
      },
      configurable: true,
    });
    Object.defineProperty(iframeEl, 'contentDocument', {
      value: document.implementation.createHTMLDocument('ch'),
      configurable: true,
    });

    let pendingCfi: string | null = 'epubcfi(/6/2!/4/20/1:0)';
    let pendingFragment: string | null = null;
    const scrollToCfi = vi.fn();
    const scrollToFragment = vi.fn();
    const emitPreciseLocation = vi.fn();

    let render!: ReturnType<typeof createEpubRender>;
    const cleanup = $effect.root(() => {
      render = createEpubRender({
        getIframeEl: () => iframeEl,
        getZoomContainerEl: () => null,
        getMetadata: () => ({
          title: 'Pride and Prejudice',
          author: 'Jane Austen',
          language: 'en',
          publisher: null,
          toc: [
            { index: 1, id: 'ch-1', label: 'Chapter I', href: 'OEBPS/part1.xhtml#Chapter_I' },
            { index: 1, id: 'ch-2', label: 'Chapter II', href: 'OEBPS/part1.xhtml#Chapter_II' },
          ],
          spineHrefs: ['OEBPS/cover.xhtml', 'OEBPS/part1.xhtml'],
          totalChapters: 2,
          resourcesPath: '/tmp/book',
        }),
        getSpineHrefs: () => ['OEBPS/cover.xhtml', 'OEBPS/part1.xhtml'],
        getToc: () => [
          { index: 1, id: 'ch-1', label: 'Chapter I', href: 'OEBPS/part1.xhtml#Chapter_I' },
          { index: 1, id: 'ch-2', label: 'Chapter II', href: 'OEBPS/part1.xhtml#Chapter_II' },
        ],
        spineIndexForOrder: (i) => i,
        getBookId: () => 'book-pnp',
        getResourcesPath: () => '/tmp/book',
        getZoomLevel: () => 100,
        getFontSize: () => 100,
        getFontFamily: () => '',
        getThemeMode: () => 'paper',
        getLineHeight: () => 1.8,
        getLetterSpacing: () => 0,
        getParagraphSpacing: () => 0.5,
        getTextAlign: () => 'left',
        getDirection: () => 'ltr',
        getHyphenation: () => false,
        getMargins: () => ({ top: 2, bottom: 2, left: 2, right: 2 }),
        getCurrentChapterIndex: () => 1,
        setCurrentChapterIndex: vi.fn(),
        getCurrentSpineIndex: () => 1,
        getPendingFragment: () => pendingFragment,
        setPendingFragment: (v) => {
          pendingFragment = v;
        },
        getPendingCfiScroll: () => pendingCfi,
        setPendingCfiScroll: (v) => {
          pendingCfi = v;
        },
        getLastRenderedChapter: () => -1,
        setLastRenderedChapter: vi.fn(),
        getTotalChapters: () => 2,
        getIframeContentHeight: () => 0,
        setIframeContentHeight: vi.fn(),
        getPageText: () => '',
        setPageText: vi.fn(),
        scrollToCfi,
        scrollToFragment,
        emitPreciseLocation,
        setError: vi.fn(),
      });
    });

    try {
      await render.renderChapter(1);
      // runChapterRender must NOT inject #Chapter_I from the first TOC entry
      expect(pendingFragment).toBeNull();

      // Simulate iframe load completing
      onloadRef.current?.();
      flushRafs();

      expect(scrollToCfi).toHaveBeenCalledWith('epubcfi(/6/2!/4/20/1:0)');
      expect(scrollToFragment).not.toHaveBeenCalled();
      expect(emitPreciseLocation).toHaveBeenCalled();
    } finally {
      cleanup();
    }
  });

  it('scrollToFragment in paginated mode syncs pagination and emits location after landing', () => {
    const doc = document.implementation.createHTMLDocument('chapter');
    doc.body.innerHTML = '<div id="Chapter_II">Chapter II</div>';
    const target = doc.getElementById('Chapter_II')!;
    target.getBoundingClientRect = () =>
      ({ left: 2400, top: 0, right: 2600, bottom: 30, width: 200, height: 30 }) as DOMRect;

    // Simulate CSS multicolumn paginated layout on doc.documentElement
    doc.documentElement.style.columnWidth = '800px';
    Object.defineProperty(doc, 'defaultView', {
      value: {
        getComputedStyle: () => ({ overflowX: 'auto', overflowY: 'hidden' }),
      },
      configurable: true,
    });
    Object.defineProperty(doc.documentElement, 'clientWidth', { value: 800, configurable: true });
    let scrollLeftVal = 0;
    Object.defineProperty(doc.documentElement, 'scrollLeft', {
      get: () => scrollLeftVal,
      set: (v: number) => {
        scrollLeftVal = v;
      },
      configurable: true,
    });

    const iframeEl = document.createElement('iframe');
    Object.defineProperty(iframeEl, 'contentDocument', { value: doc, configurable: true });
    Object.defineProperty(iframeEl, 'contentWindow', {
      value: {
        getComputedStyle: () => ({ columnWidth: '800px', columnCount: 'auto', direction: 'ltr' }),
      },
      configurable: true,
    });

    const syncPaginationFromScroll = vi.fn();
    let pendingFragment: string | null = 'Chapter_II';

    let bridge!: ReturnType<typeof createEpubBridge>;
    const cleanup = $effect.root(() => {
      bridge = createEpubBridge({
        getMetadata: () => null,
        setMetadata: vi.fn(),
        getIsLoading: () => false,
        setIsLoading: vi.fn(),
        getError: () => null,
        setError: vi.fn(),
        getIframeEl: () => iframeEl,
        getZoomContainerEl: () => null,
        getScrollContainerEl: () => null,
        getSpineHrefs: () => ['part1.xhtml'],
        getToc: () => [],
        getBookId: () => 'book-pnp',
        getFilePath: () => '/tmp/pnp.epub',
        getInitialLocation: () => '',
        getInitialPercentage: () => 0,
        getSearchTargetLocator: () => null,
        getExternalTocNavigate: () => null,
        getTotalChapters: () => 1,
        setTotalChapters: vi.fn(),
        getCurrentChapterIndex: () => 0,
        setCurrentChapterIndex: vi.fn(),
        getCurrentSpineIndex: () => 0,
        getPendingFragment: () => pendingFragment,
        setPendingFragment: (v) => {
          pendingFragment = v;
        },
        getPendingCfiScroll: () => null,
        setPendingCfiScroll: vi.fn(),
        getLastRenderedChapter: () => 0,
        setLastRenderedChapter: vi.fn(),
        getLastContinueLocation: () => null,
        setLastContinueLocation: vi.fn(),
        handleEpubHighlightClick: vi.fn(),
        handleEpubHighlightFailed: vi.fn(),
        handleEpubHighlightPlaced: vi.fn(),
        syncIframeHeight: vi.fn(),
        syncPaginationFromScroll,
        handleExternalTocNavigate: vi.fn(() => true),
        orderForSpine: (i) => i,
        handleSearchTargetLocator: vi.fn(() => null),
      });
    });

    try {
      bridge.scrollToFragment('Chapter_II');
      expect(pendingFragment).toBeNull();
      flushRafs();

      expect(scrollLeftVal).toBe(2400);
      expect(syncPaginationFromScroll).toHaveBeenCalledTimes(1);
    } finally {
      cleanup();
    }
  });
});
