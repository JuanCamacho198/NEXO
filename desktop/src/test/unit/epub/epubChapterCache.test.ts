import { describe, expect, it, vi } from 'vitest';
import {
  createChapterCache,
  createFontProbeMemo,
} from '$lib/features/reader/viewer-epub/epubChapterCache';

describe('createChapterCache', () => {
  it('asks the backend for a chapter once, however often it is rendered or measured', async () => {
    const fetchChapter = vi.fn(async (book: string, i: number) => `${book}:${i}`);
    const cache = createChapterCache(fetchChapter);

    await Promise.all([cache.get('b', 3), cache.get('b', 3)]);
    await cache.get('b', 3);

    expect(fetchChapter).toHaveBeenCalledTimes(1);
  });

  it('keeps chapters of different books apart', async () => {
    const cache = createChapterCache(async (book: string, i: number) => `${book}:${i}`);
    await expect(cache.get('a', 1)).resolves.toBe('a:1');
    await expect(cache.get('b', 1)).resolves.toBe('b:1');
  });

  it('asks again after a failed fetch instead of caching the failure', async () => {
    const fetchChapter = vi
      .fn<(book: string, i: number) => Promise<string>>()
      .mockRejectedValueOnce(new Error('io'))
      .mockResolvedValueOnce('ok');
    const cache = createChapterCache(fetchChapter);

    await expect(cache.get('b', 1)).rejects.toThrow('io');
    await expect(cache.get('b', 1)).resolves.toBe('ok');
  });

  it('forgets the least recently used chapter past eight', async () => {
    const fetchChapter = vi.fn(async (_b: string, i: number) => i);
    const cache = createChapterCache(fetchChapter);
    for (let i = 0; i < 9; i += 1) await cache.get('b', i);

    await cache.get('b', 0);

    expect(fetchChapter).toHaveBeenCalledTimes(10);
  });
});

describe('createFontProbeMemo', () => {
  it('probes each font URL once and keeps both answers', async () => {
    const probe = vi.fn(async (urls: string[]) => new Set(urls.filter((u) => u.includes('gone'))));
    const probeFonts = createFontProbeMemo(probe);

    expect(await probeFonts(['a.ttf', 'gone.ttf'])).toEqual(new Set(['gone.ttf']));
    expect(await probeFonts(['gone.ttf', 'a.ttf', 'b.ttf'])).toEqual(new Set(['gone.ttf']));

    expect(probe).toHaveBeenCalledTimes(2);
    expect(probe).toHaveBeenLastCalledWith(['b.ttf']);
  });
});
