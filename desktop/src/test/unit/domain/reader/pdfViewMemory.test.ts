import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  applyScrollRatio,
  createPdfViewMemory,
  loadPdfView,
  savePdfView,
  scrollRatioOf,
} from '$lib/features/reader/viewer-pdf/pdfViewMemory';

const memoryStorage = (): Pick<Storage, 'getItem' | 'setItem'> => {
  const map = new Map<string, string>();
  return { getItem: (k) => map.get(k) ?? null, setItem: (k, v) => void map.set(k, v) };
};

const scroller = (scrollHeight: number, clientHeight: number, scrollTop = 0): HTMLElement =>
  ({ scrollHeight, clientHeight, scrollTop }) as unknown as HTMLElement;

describe('PDF view memory', () => {
  it('keeps zoom and offset per book, clamped', () => {
    const storage = memoryStorage();
    savePdfView('b1', { page: 40, scale: 2, scrollRatio: 1.4 }, storage, 1);
    expect(loadPdfView('b1', storage)).toEqual({ page: 40, scale: 2, scrollRatio: 1, at: 1 });
    expect(loadPdfView('other', storage)).toBeNull();
  });

  it('forgets the least recently read books past 200', () => {
    const storage = memoryStorage();
    for (let i = 0; i < 201; i += 1)
      savePdfView(`b${i}`, { page: 1, scale: 1, scrollRatio: 0 }, storage, i);
    expect(loadPdfView('b0', storage)).toBeNull();
    expect(loadPdfView('b200', storage)).not.toBeNull();
  });

  it('measures and applies the offset as a share of the scrollable range', () => {
    expect(scrollRatioOf(scroller(1687, 1000, 687))).toBe(1);
    const el = scroller(2000, 1000);
    applyScrollRatio(el, 0.5);
    expect(el.scrollTop).toBe(500);
  });
});

describe('createPdfViewMemory', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    localStorage.clear();
  });
  afterEach(() => vi.useRealTimers());

  const make = (el: HTMLElement, page = { n: 40 }, scale = { v: 2 }) =>
    createPdfViewMemory({
      getBookId: () => 'b1',
      getContainer: () => el,
      getPage: () => page.n,
      getScale: () => scale.v,
    });

  it('opens at the saved zoom and restores the offset on the page it was measured on', () => {
    savePdfView('b1', { page: 40, scale: 2, scrollRatio: 0.5 }, localStorage);
    const el = scroller(2000, 1000);
    const view = make(el).begin(40);
    expect(view.scale).toBe(2);
    view.restore();
    expect(el.scrollTop).toBe(500);
  });

  it('does not apply an offset measured on another page', () => {
    savePdfView('b1', { page: 12, scale: 1.5, scrollRatio: 0.9 }, localStorage);
    const el = scroller(2000, 1000);
    const view = make(el).begin(40);
    expect(view.scale).toBe(1.5);
    view.restore();
    expect(el.scrollTop).toBe(0);
  });

  it('saves nothing before the restore has run, then saves once the reader stops', () => {
    const el = scroller(2000, 1000, 0);
    const memory = make(el);
    const view = memory.begin(40);

    memory.touch();
    vi.advanceTimersByTime(500);
    expect(loadPdfView('b1', localStorage)).toBeNull();

    view.restore();
    el.scrollTop = 250;
    memory.touch();
    memory.touch();
    vi.advanceTimersByTime(300);
    expect(loadPdfView('b1', localStorage)).toMatchObject({
      page: 40,
      scale: 2,
      scrollRatio: 0.25,
    });
  });

  it('cancels a pending debounced save on cleanup()', () => {
    const el = scroller(2000, 1000, 0);
    const memory = make(el);
    const view = memory.begin(40);
    view.restore();
    el.scrollTop = 500;
    memory.touch();
    memory.cleanup();
    vi.advanceTimersByTime(500);
    expect(loadPdfView('b1', localStorage)).toBeNull();
  });
});
