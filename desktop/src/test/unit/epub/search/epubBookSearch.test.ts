import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  searchBook,
  type BookSearchHit,
  type EpubSearchSource,
} from '$lib/features/reader/viewer-epub/search/epubBookSearch';
import { createEpubLiveSearch } from '$lib/features/reader/viewer-epub/search/useEpubLiveSearch.svelte';
import { chapterTitleFor } from '$lib/features/reader/viewer-epub/search/epubSearchSource';

const doc = (body: string): Document =>
  new DOMParser().parseFromString(`<html><body>${body}</body></html>`, 'text/html');

function fakeSource(bodies: string[]): EpubSearchSource & { loads: number[] } {
  const loads: number[] = [];
  return {
    loads,
    chapters: bodies.map((_, i) => ({ spineIndex: i, number: i + 1, title: `Cap ${i + 1}` })),
    loadChapter: async (spineIndex) => {
      loads.push(spineIndex);
      return doc(bodies[spineIndex]!);
    },
    rangeToCfi: (_range, spineIndex) => `epubcfi(/6/${spineIndex + 1}!/4/2)`,
  };
}

describe('searchBook', () => {
  it('streams hits chapter by chapter with progress', async () => {
    const source = fakeSource(['<p>gato</p>', '<p>nada</p>', '<p>Gato y gato</p>']);
    const batches: Array<{ ids: string[]; done: number }> = [];
    await searchBook(source, 'gato', {
      signal: new AbortController().signal,
      onHits: (hits, p) => batches.push({ ids: hits.map((h) => h.id), done: p.done }),
    });
    expect(batches).toEqual([
      { ids: ['0:0'], done: 1 },
      { ids: [], done: 2 },
      { ids: ['2:0', '2:1'], done: 3 },
    ]);
  });

  it('carries chapter name, ordinal and CFI on every hit', async () => {
    const hits: BookSearchHit[] = [];
    await searchBook(fakeSource(['<p>x</p>', '<p>uno dos uno</p>']), 'uno', {
      signal: new AbortController().signal,
      onHits: (h) => hits.push(...h),
    });
    expect(hits.map((h) => [h.chapterTitle, h.ordinal, h.cfi])).toEqual([
      ['Cap 2', 0, 'epubcfi(/6/2!/4/2)'],
      ['Cap 2', 1, 'epubcfi(/6/2!/4/2)'],
    ]);
  });

  it('stops reading chapters once aborted and reports nothing after', async () => {
    const source = fakeSource(['<p>gato</p>', '<p>gato</p>', '<p>gato</p>']);
    const controller = new AbortController();
    const onHits = vi.fn(() => controller.abort());
    await searchBook(source, 'gato', { signal: controller.signal, onHits });
    expect(onHits).toHaveBeenCalledTimes(1);
    expect(source.loads).toEqual([0]);
  });

  it('stops at the cap and says so', async () => {
    const hits: BookSearchHit[] = [];
    const source = fakeSource(['<p>a a a</p>', '<p>a a</p>', '<p>a</p>']);
    const outcome = await searchBook(source, 'a', {
      signal: new AbortController().signal,
      cap: 4,
      onHits: (h) => hits.push(...h),
    });
    expect(hits).toHaveLength(4);
    expect(outcome.capped).toBe(true);
    expect(source.loads).toEqual([0, 1]);
  });
});

describe('chapterTitleFor', () => {
  const toc = [
    { index: 1, id: 'a', label: 'Uno', href: 'a.xhtml' },
    { index: 4, id: 'b', label: 'Dos', href: 'b.xhtml' },
  ];
  it('names a spine document by its own entry or the one it sits under', () => {
    expect(chapterTitleFor(toc, 1)).toBe('Uno');
    expect(chapterTitleFor(toc, 3)).toBe('Uno');
    expect(chapterTitleFor(toc, 4)).toBe('Dos');
    expect(chapterTitleFor(toc, 0)).toBeNull();
  });
});

describe('createEpubLiveSearch', () => {
  afterEach(() => vi.useRealTimers());

  it('debounces typing and searches only the last query', async () => {
    vi.useFakeTimers();
    const source = fakeSource(['<p>canción y cantar</p>']);
    const getSource = vi.fn(() => source);
    const live = createEpubLiveSearch({ getSource, debounceMs: 250 });
    live.setQuery('ca');
    await vi.advanceTimersByTimeAsync(100);
    live.setQuery('canc');
    await vi.advanceTimersByTimeAsync(249);
    expect(getSource).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    await vi.runAllTimersAsync();
    expect(getSource).toHaveBeenCalledTimes(1);
    expect(live.searchedQuery).toBe('canc');
    expect(live.status).toBe('done');
    expect(live.results.map((h) => h.match)).toEqual(['canc']);
  });

  it('cancels a running search when the query changes', async () => {
    vi.useFakeTimers();
    const bodies = Array.from({ length: 6 }, () => '<p>gato perro</p>');
    const source = fakeSource(bodies);
    const live = createEpubLiveSearch({ getSource: () => source, debounceMs: 250 });
    live.setQuery('gato');
    await vi.advanceTimersByTimeAsync(250);
    expect(live.status).toBe('searching');
    const loadsBefore = source.loads.length;
    expect(loadsBefore).toBeLessThan(bodies.length);
    live.setQuery('perro');
    await vi.runAllTimersAsync();
    expect(live.results.every((h) => h.match === 'perro')).toBe(true);
    expect(live.results).toHaveLength(bodies.length);
    // The first run read no further chapter after the change: every later
    // load belongs to the second run.
    expect(source.loads.length - loadsBefore).toBe(bodies.length);
  });

  it('asks for two letters before searching', () => {
    const live = createEpubLiveSearch({ getSource: () => null });
    live.setQuery('a');
    expect(live.status).toBe('tooShort');
  });

  it('steps next and previous with wrap-around and reports the active hit', async () => {
    vi.useFakeTimers();
    const onActivate = vi.fn();
    const live = createEpubLiveSearch({
      getSource: () => fakeSource(['<p>uno uno</p>', '<p>uno</p>']),
      onActivate,
    });
    live.setQuery('uno');
    await vi.runAllTimersAsync();
    live.next();
    expect(live.activeIndex).toBe(0);
    live.prev();
    expect(live.activeIndex).toBe(2);
    live.next();
    expect(live.activeIndex).toBe(0);
    expect(onActivate).toHaveBeenLastCalledWith(expect.objectContaining({ id: '0:0' }));
    live.reset();
    expect(live.results).toEqual([]);
    expect(live.status).toBe('idle');
  });
});
