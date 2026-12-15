// @vitest-environment jsdom
import { describe, expect, it, vi, afterEach } from 'vitest';

vi.mock('@tauri-apps/api/core', () => ({
  invoke: vi.fn(),
  convertFileSrc: vi.fn((path: string) => `asset://localhost/${String(path).replace(/\\/g, '/')}`),
}));

import { buildChapterSrcdoc } from '$lib/features/reader/viewer-epub/useEpubRender.svelte';
import {
  mountEpubChapterRuntime,
  type ChapterFrameWindow,
} from '$lib/features/reader/viewer-epub/epubChapterRuntime';
import { stripScriptsForMeasure } from '$lib/features/reader/viewer-epub/epubPageMeasurer';

function createChapterIframe(bodyHtml: string): {
  iframe: HTMLIFrameElement;
  win: ChapterFrameWindow;
  doc: Document;
  posted: Array<Record<string, unknown>>;
  cssHighlights: Map<string, Set<Range>>;
  cleanupDom: () => void;
} {
  const iframe = document.createElement('iframe');
  document.body.appendChild(iframe);
  const doc = iframe.contentDocument!;
  doc.open();
  doc.write(`<!DOCTYPE html><html><head></head><body>${bodyHtml}</body></html>`);
  doc.close();

  const win = iframe.contentWindow as unknown as ChapterFrameWindow;
  const posted: Array<Record<string, unknown>> = [];
  Object.defineProperty(win, 'parent', {
    configurable: true,
    value: {
      postMessage: (msg: Record<string, unknown>) => posted.push(msg),
    },
  });

  const cssHighlights = new Map<string, Set<Range>>();
  class FakeHighlight extends Set<Range> {}
  win.CSS = {
    highlights: {
      get: (k: string) => cssHighlights.get(k),
      set: (k: string, v: unknown) => {
        cssHighlights.set(k, v as Set<Range>);
      },
      clear: () => cssHighlights.clear(),
    },
  };
  win.Highlight = FakeHighlight as unknown as ChapterFrameWindow['Highlight'];

  return {
    iframe,
    win,
    doc,
    posted,
    cssHighlights,
    cleanupDom: () => iframe.remove(),
  };
}

describe('epubChapterRuntime — CSP-compliant parent-mounted chapter runtime', () => {
  const cleanups: Array<() => void> = [];

  afterEach(() => {
    while (cleanups.length > 0) {
      cleanups.pop()?.();
    }
    vi.useRealTimers();
  });

  it('buildChapterSrcdoc emits zero <script> tags even when EPUB HTML contains scripts', () => {
    const srcdoc = buildChapterSrcdoc(
      {
        index: 0,
        html: `<!DOCTYPE html><html><head><script>evil()</script></head><body><p>Hello world</p><script src="x.js"></script></body></html>`,
        mime: 'application/xhtml+xml',
        chapterBasePath: 'OEBPS/Text',
        chapterPath: 'OEBPS/Text/ch1.xhtml',
      },
      '/tmp/resources',
      ['OEBPS/Text/ch1.xhtml'],
      'OEBPS/Text/ch1.xhtml',
      0,
    );
    const parsed = new DOMParser().parseFromString(srcdoc, 'text/html');
    expect(parsed.querySelectorAll('script')).toHaveLength(0);
    expect(srcdoc).not.toMatch(/<script\b/i);
    expect(srcdoc).toContain('Hello world');
  });

  it('stripScriptsForMeasure removes inline and external <script> tags defensively', () => {
    const raw =
      '<html><head><script>console.log(1)</script><script src="a.js" /></head><body><p>Keep</p><SCRIPT type="text/javascript">bad()</SCRIPT></body></html>';
    const stripped = stripScriptsForMeasure(raw);
    expect(stripped).not.toMatch(/<script\b/i);
    expect(stripped).toContain('<p>Keep</p>');
  });

  it('mounts __cfiBridge, __epubQuote, __epubHighlightOverlay, __epubDictionaryMarks, and posts epub-resize', () => {
    const env = createChapterIframe('<p id="p1">First paragraph of the chapter.</p>');
    cleanups.push(env.cleanupDom);

    const detach = mountEpubChapterRuntime(env.iframe, {
      spineHrefs: ['OEBPS/Text/ch1.xhtml', 'OEBPS/Text/ch2.xhtml'],
      chapterHref: 'OEBPS/Text/ch1.xhtml',
      chapterIndex: 0,
      chapterTitle: 'Chapter 1',
    });
    cleanups.push(detach);

    // Resize notification emitted on mount
    expect(env.posted).toContainEqual({ type: 'epub-resize' });

    // CFI bridge round-trip
    expect(env.win.__cfiBridge).toBeDefined();
    const p = env.doc.getElementById('p1')!;
    const textNode = p.firstChild as Text;
    const range = env.doc.createRange();
    range.setStart(textNode, 0);
    range.setEnd(textNode, 15);
    const cfi = env.win.__cfiBridge!.rangeToCFI(range, 'OEBPS/Text/ch1.xhtml', env.doc);
    expect(cfi).toMatch(/^epubcfi\(\/6\/1!/);
    const resolved = env.win.__cfiBridge!.cfiToRange(cfi!, 'OEBPS/Text/ch1.xhtml', env.doc);
    expect(resolved?.toString()).toBe('First paragraph');

    // Quote extraction
    expect(env.win.__epubQuote).toBeDefined();
    vi.spyOn(env.win, 'getComputedStyle').mockReturnValue({
      display: 'block',
    } as CSSStyleDeclaration);
    expect(env.win.__epubQuote!.extract(range, env.doc)).toEqual({
      quote: 'First paragraph of the chapter.',
    });

    // Highlight overlay renders into iframe's own CSS.highlights
    expect(env.win.__epubHighlightOverlay?.isReady()).toBe(true);
    env.win.__epubHighlightOverlay!.render(
      [{ id: 'hl-1', color: '#FACC15', pageNumber: 0, cfi, text: 'First paragraph' }],
      'OEBPS/Text/ch1.xhtml',
      0,
    );
    const yellowSet = env.cssHighlights.get('epub-hl-yellow');
    expect(yellowSet?.size).toBe(1);

    // Dictionary marks API mounted
    expect(typeof env.win.__epubDictionaryMarks?.render).toBe('function');
  });

  it('handles selection release (immediate + debounced), Escape clear, and pagination arrow keys', () => {
    vi.useFakeTimers();
    const env = createChapterIframe('<p id="p1">Selectable sentence here.</p>');
    cleanups.push(env.cleanupDom);

    const detach = mountEpubChapterRuntime(env.iframe, {
      spineHrefs: ['OEBPS/Text/ch1.xhtml'],
      chapterHref: 'OEBPS/Text/ch1.xhtml',
      chapterIndex: 0,
      chapterTitle: 'Intro',
    });
    cleanups.push(detach);
    env.posted.length = 0;

    // Selection release
    const textNode = env.doc.getElementById('p1')!.firstChild as Text;
    const range = env.doc.createRange();
    range.setStart(textNode, 0);
    range.setEnd(textNode, 10);
    range.getBoundingClientRect = () =>
      ({ left: 10, top: 20, right: 110, bottom: 40, width: 100, height: 20 }) as DOMRect;
    range.getClientRects = () =>
      [{ left: 10, top: 20, width: 100, height: 20 }] as unknown as DOMRectList;
    vi.spyOn(env.win, 'getSelection').mockReturnValue({
      isCollapsed: false,
      toString: () => 'Selectable',
      getRangeAt: () => range,
      removeAllRanges: vi.fn(),
    } as unknown as Selection);
    vi.spyOn(env.win, 'getComputedStyle').mockReturnValue({
      display: 'block',
      overflowX: 'auto',
      overflowY: 'hidden',
    } as CSSStyleDeclaration);

    env.doc.dispatchEvent(new MouseEvent('mouseup', { bubbles: true }));
    expect(env.posted).toHaveLength(1);
    expect(env.posted[0]).toMatchObject({
      type: 'epub-selection',
      text: 'Selectable',
      pageNumber: 0,
      chapterTitle: 'Intro',
      fast: true,
    });
    expect(String(env.posted[0]?.cfi)).toMatch(/^epubcfi\(\/6\/1!/);

    vi.advanceTimersByTime(110);
    expect(env.posted).toHaveLength(2);
    expect(env.posted[1]).toMatchObject({
      type: 'epub-selection',
      text: 'Selectable',
      pageNumber: 0,
      chapterTitle: 'Intro',
    });
    expect(env.posted[1]?.fast).toBeUndefined();

    // Escape clears selection
    env.doc.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    expect(env.posted[env.posted.length - 1]).toEqual({
      type: 'epub-selection',
      text: '',
      pageNumber: 0,
      reason: 'escape',
    });

    // ArrowRight in inline-column layout posts epub-pagination-key
    env.doc.dispatchEvent(
      new KeyboardEvent('keydown', { key: 'ArrowRight', bubbles: true, cancelable: true }),
    );
    expect(env.posted[env.posted.length - 1]).toEqual({
      type: 'epub-pagination-key',
      direction: 'next',
      pageNumber: 0,
    });
  });
});
