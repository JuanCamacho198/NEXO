import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

vi.mock('$lib/shared/services/blankImage', async (importOriginal) => {
  const actual = await importOriginal<typeof import('$lib/shared/services/blankImage')>();
  return { ...actual, isBlankImageBytes: vi.fn() };
});

import { isBlankImageBytes, isBlankPixels } from '$lib/shared/services/blankImage';
import { repairBlankPdfCovers } from '$lib/shared/stores/pdfCoverRepair';
import type { ReaderBook } from '$lib/shared/types';

const rgba = (...pixels: Array<[number, number, number, number]>): Uint8ClampedArray =>
  new Uint8ClampedArray(pixels.flat());

describe('isBlankPixels', () => {
  it('treats an all-white picture as blank', () => {
    expect(isBlankPixels(rgba([255, 255, 255, 255], [250, 251, 249, 255]))).toBe(true);
  });

  it('ignores fully transparent pixels', () => {
    expect(isBlankPixels(rgba([0, 0, 0, 0], [255, 255, 255, 255]))).toBe(true);
  });

  it('treats a single dark pixel as painted', () => {
    expect(isBlankPixels(rgba([255, 255, 255, 255], [20, 30, 40, 255]))).toBe(false);
  });
});

const book = (id: string, format: string, coverPath: string | null): ReaderBook =>
  ({ id, format, coverPath, filePath: `/b/${id}` }) as unknown as ReaderBook;

const memoryStorage = (): Pick<Storage, 'getItem' | 'setItem'> => {
  const map = new Map<string, string>();
  return {
    getItem: (k) => map.get(k) ?? null,
    setItem: (k, v) => void map.set(k, v),
  };
};

describe('repairBlankPdfCovers', () => {
  beforeEach(() => {
    vi.stubGlobal('createImageBitmap', vi.fn());
  });
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.mocked(isBlankImageBytes).mockReset();
  });

  it('regenerates only PDF covers that decode blank', async () => {
    vi.mocked(isBlankImageBytes).mockImplementation(async (b) => b[0] === 1);
    const readCover = vi.fn(async (path: string) => new Uint8Array([path === 'blank' ? 1 : 0]));
    const regenerate = vi.fn(async () => {});
    const books = [
      book('a', 'pdf', 'blank'),
      book('b', 'pdf', 'ok'),
      book('c', 'epub', 'blank'),
      book('d', 'pdf', null),
    ];

    const repaired = await repairBlankPdfCovers(books, {
      readCover,
      regenerate,
      storage: memoryStorage(),
    });

    expect(repaired).toBe(1);
    expect(regenerate).toHaveBeenCalledTimes(1);
    expect(regenerate).toHaveBeenCalledWith(books[0]);
    expect(readCover).toHaveBeenCalledTimes(2);
  });

  it('checks each book once across launches', async () => {
    vi.mocked(isBlankImageBytes).mockResolvedValue(true);
    const storage = memoryStorage();
    const regenerate = vi.fn(async () => {});
    const deps = { readCover: async () => new Uint8Array([1]), regenerate, storage };

    await repairBlankPdfCovers([book('a', 'pdf', 'x')], deps);
    await repairBlankPdfCovers([book('a', 'pdf', 'x')], deps);

    expect(regenerate).toHaveBeenCalledTimes(1);
  });

  it('does not re-enter while a regeneration reloads the library', async () => {
    vi.mocked(isBlankImageBytes).mockResolvedValue(true);
    const storage = memoryStorage();
    const books = [book('a', 'pdf', 'x'), book('b', 'pdf', 'y')];
    let nested = -1;
    const regenerate = vi.fn(async () => {
      nested = await repairBlankPdfCovers(books, deps);
    });
    const deps = { readCover: async () => new Uint8Array([1]), regenerate, storage };

    await repairBlankPdfCovers(books, deps);

    expect(nested).toBe(0);
    expect(regenerate).toHaveBeenCalledTimes(2);
  });
});
