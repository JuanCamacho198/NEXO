import { render, screen, fireEvent } from '@testing-library/svelte';
import { describe, expect, it, vi, beforeEach } from 'vitest';
import { get } from 'svelte/store';
import { errorState } from '$lib/shared/stores/ErrorState';
import EpubNativeViewer from '$lib/features/reader/viewer-epub/EpubNativeViewer.svelte';
import EpubViewerBookHost from '../../stubs/EpubViewerBookHost.svelte';
import {
  createEpubViewerHandle,
  type EpubViewerApi,
} from '$lib/features/reader/viewer-epub/epubViewerHandle';

// Mock Tauri invoke & opener
const mockInvoke = vi.fn();
const mockOpenUrl = vi.fn();
vi.mock('@tauri-apps/api/core', () => ({
  invoke: (...args: unknown[]) => mockInvoke(...args),
  convertFileSrc: vi.fn(
    (path: string) => `tauri://asset.localhost/${String(path).replace(/\\/g, '/')}`,
  ),
}));
vi.mock('@tauri-apps/plugin-opener', () => ({
  openUrl: (...args: unknown[]) => mockOpenUrl(...args),
}));

const t = (key: string) => key;

describe('EpubNativeViewer', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    // Make parse_epub return minimal metadata quickly for loading state testing
    mockInvoke.mockImplementation((cmd: string) => {
      if (cmd === 'parse_epub') {
        return Promise.resolve({
          title: 'Test Book',
          author: 'Test Author',
          language: 'en',
          publisher: null,
          chapters: [{ index: 0, id: '0', label: 'Chapter 1', href: 'chap1.xhtml' }],
          totalChapters: 1,
          resourcesPath: '/tmp/resources',
        });
      }
      if (cmd === 'get_epub_chapter') {
        return Promise.resolve({
          index: 0,
          html: `<!DOCTYPE html><html><head>
            <link rel="stylesheet" href="../css/book.css">
            <style>p.title { font-weight: 700; }</style>
          </head><body><p class="title">Hello</p><p>World</p></body></html>`,
          mime: 'application/xhtml+xml',
          chapterBasePath: 'OEBPS/Text',
          chapterPath: 'OEBPS/Text/chapter1.xhtml',
        });
      }
      if (cmd === 'index_epub_text') {
        return Promise.resolve();
      }
      return Promise.reject(new Error(`Unknown command: ${cmd}`));
    });
  });

  it('a failed text index never shows an error to the reader', async () => {
    errorState.reset();
    const base = mockInvoke.getMockImplementation()!;
    let indexed = false;
    mockInvoke.mockImplementation((cmd: string, ...rest: unknown[]) => {
      if (cmd === 'index_epub_text') {
        indexed = true;
        return Promise.reject(
          'Failed to parse spine cache: EOF while parsing a list at line 1 column 0',
        );
      }
      return base(cmd, ...rest);
    });

    render(EpubNativeViewer, { filePath: '/test/book.epub', bookId: 'test-book', t });

    await vi.waitFor(() => expect(indexed).toBe(true));
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(get(errorState).currentError).toBeNull();
  });

  // ─── Task 1.3: Loading progress indicator ────────────────
  describe('Loading Progress (1.3)', () => {
    it('shows animated progress bar during loading state', async () => {
      // Delay invoke to keep loading state active
      mockInvoke.mockImplementation(
        () =>
          new Promise(() => {
            /* never resolves - keeps loading */
          }),
      );

      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });

      // Should show the progress bar container div while loading
      const progressContainer = document.querySelector('.h-1.w-full');
      expect(progressContainer).toBeTruthy();
      expect(progressContainer?.classList.contains('bg-(--color-border)/20')).toBe(true);
      expect(progressContainer?.classList.contains('overflow-hidden')).toBe(true);
    });

    it('replaces progress bar with iframe after loading completes', async () => {
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });

      // After loading, the iframe should appear
      const iframe = await screen.findByTitle('chapter');
      expect(iframe).toBeInTheDocument();
      // Progress bar should be gone
      const progressBar = document.querySelector('.h-1.w-full');
      expect(progressBar).toBeFalsy();
    });
  });

  // ─── Task 1.2: Fullscreen props ──────────────────────────
  describe('Fullscreen Support (1.2)', () => {
    it('renders container with fullscreen classes when isFullscreen is true', async () => {
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        isFullscreen: true,
        t,
      });

      // Wait for loading to complete
      await screen.findByTitle('chapter');

      // The iframe container div should exist
      const chapterDiv = document.querySelector('.flex-1');
      expect(chapterDiv).toBeTruthy();
    });
  });

  // ─── Task 1.1: Text Selection via postMessage ────────────
  describe('Text Selection (1.1)', () => {
    it('fires onselection when epub-selection postMessage arrives', async () => {
      const onselection = vi.fn();

      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onselection,
      });

      // Wait for component to mount
      await screen.findByTitle('chapter');

      // Simulate postMessage from iframe
      const selectionEvent = {
        type: 'epub-selection' as const,
        text: 'selected text',
        bounds: { left: 10, top: 20, right: 100, bottom: 40 },
        container: { left: 0, top: 0, width: 800, height: 600 },
        rects: [{ left: 10, top: 20, width: 90, height: 20 }],
        pageNumber: 0,
        cfi: null as string | null,
      };

      window.dispatchEvent(
        new MessageEvent('message', {
          data: selectionEvent,
          origin: window.origin,
        }),
      );

      expect(onselection).toHaveBeenCalledTimes(1);
      expect(onselection).toHaveBeenCalledWith({
        text: 'selected text',
        bounds: { left: 10, top: 20, right: 100, bottom: 40 },
        container: { left: 0, top: 0, width: 800, height: 600 },
        placement: 'epub-chapter',
        rects: [{ left: 10, top: 20, width: 90, height: 20 }],
        pageNumber: 0,
        cfi: null,
        quote: null,
        chapterTitle: null,
      });
    });

    it('ignores non-selection postMessage events', async () => {
      const onselection = vi.fn();

      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onselection,
      });

      await screen.findByTitle('chapter');

      // Dispatch a non-selection message
      window.dispatchEvent(
        new MessageEvent('message', {
          data: { type: 'some-other-event', payload: 'irrelevant' },
          origin: window.origin,
        }),
      );

      expect(onselection).not.toHaveBeenCalled();
    });

    it('ignores messages with empty text selection', async () => {
      const onselection = vi.fn();

      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onselection,
      });

      await screen.findByTitle('chapter');

      // Dispatch selection message with empty text
      window.dispatchEvent(
        new MessageEvent('message', {
          data: { type: 'epub-selection', text: '', bounds: {} },
          origin: window.origin,
        }),
      );

      expect(onselection).not.toHaveBeenCalled();
    });
  });

  // ─── Chapter srcdoc CSP hygiene ──────────────────────────
  describe('Chapter srcdoc CSP hygiene (1.1)', () => {
    it('renders CSP-clean srcdoc with zero inline scripts and preserves book styles', async () => {
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });

      await screen.findByTitle('chapter');

      const iframe = document.querySelector('iframe');
      expect(iframe).toBeTruthy();

      const srcdoc = iframe?.getAttribute('srcdoc') || '';
      expect(srcdoc).not.toMatch(/<script\b/i);
      expect(srcdoc).toContain('nexo-reader-overrides');
      expect(srcdoc).toContain('OEBPS/css/book.css');
      expect(srcdoc).toContain('font-weight: 700');
    });

    it('pins the ::highlight() style element in srcdoc, separate from nexo-reader-overrides', async () => {
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });

      await screen.findByTitle('chapter');

      const iframe = document.querySelector('iframe');
      expect(iframe).toBeTruthy();
      const srcdoc = iframe?.getAttribute('srcdoc') || '';

      // REQ-STYLING / design D4: a dedicated style element carries the
      // ::highlight() rules. The default (yellow) canonical color must
      // render at alpha 0.4.
      expect(srcdoc).toContain('<style id="nexo-highlight-styles">');
      expect(srcdoc).toContain(
        '::highlight(epub-hl-yellow) { background-color: rgba(250, 204, 21, 0.4); }',
      );

      // The rules must NOT live inside nexo-reader-overrides:
      // refreshReaderStyles() rewrites that element's textContent on
      // settings change and would wipe them. Parse the srcdoc to check
      // element-level containment instead of relying on string order.
      const parsed = new DOMParser().parseFromString(srcdoc, 'text/html');
      const highlightStyle = parsed.getElementById('nexo-highlight-styles');
      expect(highlightStyle).toBeTruthy();
      expect(highlightStyle?.textContent ?? '').toContain('::highlight(epub-hl-yellow)');
      const overrides = parsed.getElementById('nexo-reader-overrides');
      expect(overrides?.textContent ?? '').not.toContain('::highlight(');
    });
  });

  // ─── Task 5.2: Floating pill removed, EpubControls present ─────
  describe('EpubControls Integration (5.2)', () => {
    it('does NOT render floating pill overlay div', async () => {
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });

      await screen.findByTitle('chapter');

      // The old floating pill was an overlay div at absolute bottom-4
      const pillContainer = document.querySelector('.absolute.bottom-4');
      expect(pillContainer).toBeFalsy();
    });

    it('renders EpubControls without TOC/fullscreen (the header owns them)', async () => {
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });

      await screen.findByTitle('chapter');

      expect(screen.queryByTestId('epub-toc')).toBeNull();
      expect(screen.queryByTestId('epub-fullscreen')).toBeNull();
    });

    // INVERSION (U3.7): this test previously asserted that the VIEWER rendered
    // paging controls. The viewer now renders none — the reader-level bottom bar
    // owns prev/next/fit/zoom for both formats. Asserting the absence is the
    // contract: a viewer that grows its own controls again is a regression.
    it('renders no paging controls of its own (the reader bottom bar owns them)', async () => {
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });

      await screen.findByTitle('chapter');

      expect(screen.queryByTestId('epub-prev')).toBeNull();
      expect(screen.queryByTestId('epub-next')).toBeNull();
      expect(screen.queryByTestId('zoom-dropdown-trigger')).toBeNull();
    });
  });

  // ─── Menu 2: highlight click postMessage ──────────────
  describe('Menu 2 (highlight click) postMessage', () => {
    it('translates epub-highlight-click coords to parent-viewport and calls onHighlightAction', async () => {
      const onHighlightAction = vi.fn();

      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onHighlightAction,
      });

      const iframe = (await screen.findByTitle('chapter')) as HTMLIFrameElement;
      expect(iframe).toBeTruthy();

      // The test book has chapter index 0 (0-based). We dispatch a
      // click from the iframe at iframe-local (50, 80) and verify the
      // parent translates it to parent-viewport by adding the iframe
      // element's bounding rect.
      const frameRect = iframe.getBoundingClientRect();
      const iframeLocalX = 50;
      const iframeLocalY = 80;

      window.dispatchEvent(
        new MessageEvent('message', {
          data: {
            type: 'epub-highlight-click',
            id: 'hl-123',
            x: iframeLocalX,
            y: iframeLocalY,
            color: '#4ADE80',
            pageNumber: 0,
          },
          origin: window.origin,
        }),
      );

      expect(onHighlightAction).toHaveBeenCalledTimes(1);
      expect(onHighlightAction).toHaveBeenCalledWith('open', 'hl-123', {
        color: '#4ADE80',
        x: iframeLocalX + frameRect.left,
        y: iframeLocalY + frameRect.top,
      });
    });
  });

  // ─── SEL-4: chapter guard drops stale postMessages ─────────
  describe('SEL-4 (stale chapter guard)', () => {
    it('drops an epub-selection postMessage whose pageNumber is not the current chapter', async () => {
      const onselection = vi.fn();

      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onselection,
      });

      await screen.findByTitle('chapter');

      // The test book has 1 chapter so currentChapterIndex is 0.
      // Send a selection with pageNumber=2 -- must be dropped.
      window.dispatchEvent(
        new MessageEvent('message', {
          data: {
            type: 'epub-selection',
            text: 'some text',
            bounds: { left: 0, top: 0, right: 100, bottom: 20 },
            container: { left: 0, top: 0, width: 800, height: 600 },
            rects: [{ left: 0, top: 0, width: 100, height: 20 }],
            pageNumber: 2,
            cfi: null,
          },
          origin: window.origin,
        }),
      );

      expect(onselection).not.toHaveBeenCalled();
    });

    it('drops an epub-highlight-click postMessage whose pageNumber is not the current chapter', async () => {
      const onHighlightAction = vi.fn();

      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onHighlightAction,
      });

      await screen.findByTitle('chapter');

      window.dispatchEvent(
        new MessageEvent('message', {
          data: {
            type: 'epub-highlight-click',
            id: 'hl-stale',
            x: 10,
            y: 20,
            color: '#FACC15',
            pageNumber: 99,
          },
          origin: window.origin,
        }),
      );

      expect(onHighlightAction).not.toHaveBeenCalled();
    });
  });

  // ─── NFR-2: smoke test for iframe + frameElement ────────────
  describe('NFR-2 (iframe smoke)', () => {
    // jsdom does not fully implement srcdoc-loaded iframes: the
    // `frameElement` property on the iframe's contentWindow is not
    // populated synchronously after `srcdoc` is set, and the `load`
    // event does not fire from srcdoc-initialized documents. The
    // `EpubHighlightOverlay` render path is exercised in production by
    // Tauri's WebView2 / WKWebView (where srcdoc + frameElement work
    // as expected). The unit test below asserts the parent side:
    // the iframe element is rendered, has a non-empty srcdoc, and is
    // queryable. This is a defensive smoke test for the parent wiring
    // only; the iframe-internal CFI bridge round-trip is covered
    // exhaustively by `cfiBridge.test.ts`.
    it('renders the iframe with a non-empty srcdoc (parent-side smoke)', async () => {
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });

      const iframe = (await screen.findByTitle('chapter')) as HTMLIFrameElement;
      expect(iframe).toBeTruthy();
      expect(iframe.tagName).toBe('IFRAME');
      const srcdoc = iframe.getAttribute('srcdoc');
      expect(srcdoc).toBeTruthy();
      expect(srcdoc!.length).toBeGreaterThan(0);
      // The srcdoc must include the reader override style id, the
      // chapter content, and the base element pointing to the
      // resources path. (We do NOT assert on the inlined script
      // content here: `buildChapterSrcdoc` strips the <script> tags
      // it appends to the doc before serialising, so the inlined JS
      // does not appear in the srcdoc attribute. The scripts run from
      // the iframe's parsed document in production.)
      expect(srcdoc).toContain('nexo-reader-overrides');
      expect(srcdoc).toContain('Hello');
    });

    it('rewrites SVG image xlink:href cover paths into asset URLs (fixes 403 cover)', async () => {
      mockInvoke.mockImplementation((cmd: string) => {
        if (cmd === 'parse_epub') {
          return Promise.resolve({
            title: 'Cover Book',
            author: 'Author',
            language: 'es',
            publisher: null,
            chapters: [{ index: 0, id: '0', label: 'Cubierta', href: 'OEBPS/Text/cubierta.xhtml' }],
            totalChapters: 1,
            resourcesPath: '/tmp/resources',
          });
        }
        if (cmd === 'get_epub_chapter') {
          return Promise.resolve({
            index: 0,
            html: `<!DOCTYPE html><html><head><title>Cubierta</title></head>
              <body><div class="cubierta"><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"><image height="900" width="600" xlink:href="../Images/cover.jpg"/></svg></div></body></html>`,
            mime: 'application/xhtml+xml',
            chapterBasePath: 'OEBPS/Text',
            chapterPath: 'OEBPS/Text/cubierta.xhtml',
          });
        }
        if (cmd === 'index_epub_text') return Promise.resolve();
        return Promise.reject(new Error(`Unknown: ${cmd}`));
      });

      render(EpubNativeViewer, {
        filePath: '/test/cover.epub',
        bookId: 'cover-book',
        t,
      });

      const iframe = (await screen.findByTitle('chapter')) as HTMLIFrameElement;
      const srcdoc = iframe.getAttribute('srcdoc');
      expect(srcdoc).toBeTruthy();
      // chapterPath dir 'OEBPS/Text/' + '../Images/cover.jpg' resolves to
      // 'OEBPS/Images/cover.jpg', then convertFileSrc maps it to a tauri URL.
      expect(srcdoc).toContain('OEBPS/Images/cover.jpg');
      // The xlink:href must have been rewritten to the asset URL (not left
      // as the relative ../Images/cover.jpg which 403s).
      expect(srcdoc).not.toContain('xlink:href="../Images/cover.jpg"');
    });

    it.todo(
      'iframe.contentWindow.frameElement is the iframe element and getBoundingClientRect returns finite numbers (Tauri webview smoke)',
    );
  });

  // ─── U2: scroll dismisses the selection menu ──────────────
  describe('Selection menu dismissal (U2)', () => {
    it('calls onselectionclear when the chapter container scrolls with an open menu', async () => {
      const onselectionclear = vi.fn();
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onselectionclear,
        hasSelectionMenu: true,
      });

      await screen.findByTitle('chapter');
      await fireEvent.scroll(screen.getByTestId('epub-scroll-container'));
      expect(onselectionclear).toHaveBeenCalledTimes(1);
    });

    it('ignores scroll without an open menu or active selection', async () => {
      const onselectionclear = vi.fn();
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onselectionclear,
      });

      await screen.findByTitle('chapter');
      await fireEvent.scroll(screen.getByTestId('epub-scroll-container'));
      expect(onselectionclear).not.toHaveBeenCalled();
    });
  });

  // ─── U4: Escape consumes one layer ──────────────
  describe('Selection menu Escape (U4)', () => {
    function pressEscape(): void {
      window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    }

    it('clears the selection menu on Escape when open', async () => {
      const onselectionclear = vi.fn();
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onselectionclear,
        hasSelectionMenu: true,
      });

      await screen.findByTitle('chapter');
      pressEscape();
      expect(onselectionclear).toHaveBeenCalledTimes(1);
    });

    it('ignores Escape without an open menu', async () => {
      const onselectionclear = vi.fn();
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
        onselectionclear,
      });

      await screen.findByTitle('chapter');
      pressEscape();
      expect(onselectionclear).not.toHaveBeenCalled();
    });
  });

  describe('turn bounds', () => {
    it('disables Prev on the first document and Next on the last', async () => {
      const base = mockInvoke.getMockImplementation()!;
      mockInvoke.mockImplementation((cmd: string, ...rest: unknown[]) => {
        if (cmd === 'parse_epub') {
          return Promise.resolve({
            title: 'Two Chapters',
            author: 'Author',
            language: 'en',
            publisher: null,
            chapters: [
              { index: 0, id: '0', label: 'One', href: 'chap1.xhtml' },
              { index: 1, id: '1', label: 'Two', href: 'chap2.xhtml' },
            ],
            totalChapters: 2,
            resourcesPath: '/tmp/resources',
          });
        }
        return base(cmd, ...rest);
      });
      const { component } = render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });
      await screen.findByTitle('chapter');
      const viewer = component as unknown as EpubViewerApi;
      const handle = createEpubViewerHandle(() => viewer);

      expect(handle.getCanGoPrev()).toBe(false);
      expect(handle.getCanGoNext()).toBe(true);

      viewer.goToNext?.();
      await vi.waitFor(() => expect(handle.getCanGoNext()).toBe(false));
      expect(handle.getCanGoPrev()).toBe(true);
    });
  });

  describe('EPUB link & cross-chapter footnote interception', () => {
    function mockCrossChapterBook(): void {
      mockInvoke.mockImplementation((cmd: string, args?: { chapterIndex?: number }) => {
        if (cmd === 'parse_epub') {
          return Promise.resolve({
            title: 'El gen',
            author: 'Siddhartha Mukherjee',
            language: 'es',
            publisher: null,
            chapters: [
              { index: 0, id: '0', label: 'Capítulo 1', href: 'index_split_010.html' },
              { index: 1, id: '1', label: 'Notas', href: 'index_split_056.html' },
            ],
            spineHrefs: ['index_split_010.html', 'index_split_056.html'],
            totalChapters: 2,
            resourcesPath: '/tmp/resources',
          });
        }
        if (cmd === 'get_epub_chapter' && args?.chapterIndex === 0) {
          return Promise.resolve({
            index: 0,
            html: '<!DOCTYPE html><html><body><p>Texto principal <a id="fn-link" href="index_split_056.html#filepos1507590">[1]</a></p></body></html>',
            mime: 'application/xhtml+xml',
            chapterBasePath: '',
            chapterPath: 'index_split_010.html',
          });
        }
        if (cmd === 'get_epub_chapter' && args?.chapterIndex === 1) {
          return Promise.resolve({
            index: 1,
            html: '<!DOCTYPE html><html><body><p><a id="filepos1507590"></a>[1] Philip Larkin, poema citado en el prólogo.</p></body></html>',
            mime: 'application/xhtml+xml',
            chapterBasePath: '',
            chapterPath: 'index_split_056.html',
          });
        }
        if (cmd === 'index_epub_text') return Promise.resolve();
        return Promise.reject(new Error(`Unknown command: ${cmd}`));
      });
    }

    async function goToCrossChapterNote(): Promise<void> {
      const iframe = (await screen.findByTitle('chapter')) as HTMLIFrameElement;
      const doc = iframe.contentDocument!;
      doc.open();
      doc.write(
        '<!DOCTYPE html><html><body><p>Texto principal <a id="fn-link" href="index_split_056.html#filepos1507590">[1]</a></p></body></html>',
      );
      doc.close();
      iframe.dispatchEvent(new Event('load'));

      const anchor = doc.getElementById('fn-link') as HTMLAnchorElement;
      const clickEvent = new MouseEvent('click', {
        bubbles: true,
        cancelable: true,
        clientX: 40,
        clientY: 60,
      });
      anchor.dispatchEvent(clickEvent);

      // Must prevent default so the iframe NEVER navigates natively
      expect(clickEvent.defaultPrevented).toBe(true);

      // Popover opens and resolves the cross-chapter Calibre footnote text
      const popover = await screen.findByTestId('epub-link-popover');
      expect(popover).toBeInTheDocument();
      await vi.waitFor(() => {
        expect(popover.textContent).toContain('[1] Philip Larkin, poema citado en el prólogo.');
      });

      // Has "Go to note" and "Back to text" buttons
      const goToBtn = screen.getByRole('button', { name: 'reader.footnoteGoTo' });
      expect(goToBtn).toBeInTheDocument();
      expect(screen.getByRole('button', { name: 'reader.footnoteBack' })).toBeInTheDocument();

      // Clicking "Go to note" closes the popover and navigates to target chapter (index 1)
      await fireEvent.click(goToBtn);
      expect(screen.queryByTestId('epub-link-popover')).toBeNull();
    }

    it('intercepts cross-chapter footnote clicks, prevents navigation, and shows note popover', async () => {
      mockCrossChapterBook();
      render(EpubNativeViewer, {
        filePath: '/test/el-gen.epub',
        bookId: 'el-gen-book',
        t,
      });
      await goToCrossChapterNote();
    });

    it('keeps the jump-back pill when the book object is replaced with the same id, clears it for another id', async () => {
      mockCrossChapterBook();
      const book = { id: 'el-gen-book', filePath: '/test/el-gen.epub' };
      const { rerender } = render(EpubViewerBookHost, { book, t });

      await goToCrossChapterNote();
      expect(await screen.findByTestId('reader-jump-back-pill')).toBeInTheDocument();

      await rerender({ book: { ...book }, t });
      await new Promise((resolve) => setTimeout(resolve, 50));
      expect(screen.getByTestId('reader-jump-back-pill')).toBeInTheDocument();

      await rerender({ book: { ...book, id: 'other-book' }, t });
      await vi.waitFor(() => expect(screen.queryByTestId('reader-jump-back-pill')).toBeNull());
    });

    it('intercepts external links and opens them via plugin-opener on confirmation', async () => {
      render(EpubNativeViewer, {
        filePath: '/test/book.epub',
        bookId: 'test-book',
        t,
      });

      const iframe = (await screen.findByTitle('chapter')) as HTMLIFrameElement;
      const doc = iframe.contentDocument!;
      doc.open();
      doc.write(
        '<!DOCTYPE html><html><body><p><a id="ext-link" href="https://example.com/paper">Paper</a></p></body></html>',
      );
      doc.close();
      iframe.dispatchEvent(new Event('load'));

      const anchor = doc.getElementById('ext-link') as HTMLAnchorElement;
      const clickEvent = new MouseEvent('click', { bubbles: true, cancelable: true });
      anchor.dispatchEvent(clickEvent);

      expect(clickEvent.defaultPrevented).toBe(true);
      const popover = await screen.findByTestId('epub-link-popover');
      expect(popover.textContent).toContain('https://example.com/paper');

      const openBtn = screen.getByRole('button', { name: 'reader.linkOpenExternal' });
      await fireEvent.click(openBtn);
      expect(mockOpenUrl).toHaveBeenCalledWith('https://example.com/paper');
      expect(screen.queryByTestId('epub-link-popover')).toBeNull();
    });
  });
});
