import {
  closeCbz,
  getCbzPage,
  openCbz,
  type CbzComicInfo,
  type CbzPageInfo,
} from '$lib/shared/api/cbzApi';
import type { CbzCropBox } from './cbzAutoCrop';
import { getPreloadIndices, type PageDimensions } from './cbzLayout';

const MAX_OBJECT_URL_CACHE = 24;

export type CbzArchiveDeps = {
  getBookId: () => string;
  getFilePath: () => string;
  onOpened?: (result: {
    pageCount: number;
    isManga: boolean;
    comicInfo: CbzComicInfo | null;
  }) => void;
};

export type CbzArchiveState = {
  readonly loading: boolean;
  readonly error: string | null;
  readonly pageCount: number;
  readonly pages: CbzPageInfo[];
  readonly comicInfo: CbzComicInfo | null;
  readonly isManga: boolean;
  readonly cacheVersion: number;
  readonly dimensionsVersion: number;
  readonly cropVersion: number;
  open: () => Promise<boolean>;
  getPageUrl: (pageIndex: number) => string | null;
  ensurePage: (pageIndex: number) => Promise<string | null>;
  preloadAround: (pageIndex: number, radius?: number) => void;
  recordDimensions: (pageIndex: number, width: number, height: number) => void;
  getDimensions: (pageIndex: number) => PageDimensions | undefined;
  getDimensionsMap: () => ReadonlyMap<number, PageDimensions>;
  recordCropBox: (pageIndex: number, crop: CbzCropBox) => void;
  getCropBox: (pageIndex: number) => CbzCropBox | undefined;
  dispose: () => void;
};

export function createCbzArchiveState(deps: CbzArchiveDeps): CbzArchiveState {
  let loading = $state(false);
  let error = $state<string | null>(null);
  let pageCount = $state(0);
  let pages = $state<CbzPageInfo[]>([]);
  let comicInfo = $state<CbzComicInfo | null>(null);
  let isManga = $state(false);
  let cacheVersion = $state(0);
  let dimensionsVersion = $state(0);
  let cropVersion = $state(0);

  // Ordered Map (insertion order = LRU: oldest first, most recently used last).
  const urlCache = new Map<number, string>();
  const inFlight = new Map<number, Promise<string | null>>();
  const dimensions = new Map<number, PageDimensions>();
  const cropBoxes = new Map<number, CbzCropBox>();

  let activeEpoch = 0;
  let openBookId: string | null = null;

  function revokeAllUrls(): void {
    for (const url of urlCache.values()) {
      URL.revokeObjectURL(url);
    }
    urlCache.clear();
    inFlight.clear();
    cacheVersion += 1;
  }

  function touchCache(index: number): string | null {
    const existing = urlCache.get(index);
    if (!existing) return null;
    urlCache.delete(index);
    urlCache.set(index, existing);
    return existing;
  }

  function putCache(index: number, url: string): void {
    const previous = urlCache.get(index);
    if (previous && previous !== url) {
      URL.revokeObjectURL(previous);
    }
    urlCache.delete(index);
    urlCache.set(index, url);
    while (urlCache.size > MAX_OBJECT_URL_CACHE) {
      const oldest = urlCache.keys().next().value;
      if (oldest === undefined) break;
      const oldestUrl = urlCache.get(oldest);
      if (oldestUrl) URL.revokeObjectURL(oldestUrl);
      urlCache.delete(oldest);
    }
    cacheVersion += 1;
  }

  async function open(): Promise<boolean> {
    const epoch = ++activeEpoch;
    const bookId = deps.getBookId();
    const filePath = deps.getFilePath();

    if (openBookId && openBookId !== bookId) {
      void closeCbz(openBookId).catch(() => {});
      openBookId = null;
    }

    revokeAllUrls();
    dimensions.clear();
    dimensionsVersion += 1;
    cropBoxes.clear();
    cropVersion += 1;
    loading = true;
    error = null;
    pageCount = 0;
    pages = [];
    comicInfo = null;
    isManga = false;

    try {
      const result = await openCbz(bookId, filePath);
      if (epoch !== activeEpoch) return false;
      openBookId = bookId;
      pageCount = result.pageCount;
      pages = result.pages;
      comicInfo = result.comicInfo ?? null;
      isManga = result.isManga;
      loading = false;
      deps.onOpened?.({
        pageCount: result.pageCount,
        isManga: result.isManga,
        comicInfo: result.comicInfo ?? null,
      });
      return true;
    } catch (err) {
      if (epoch !== activeEpoch) return false;
      loading = false;
      error = err instanceof Error ? err.message : String(err);
      return false;
    }
  }

  function getPageUrl(pageIndex: number): string | null {
    // Subscribe to reactive cache updates.
    void cacheVersion;
    return urlCache.get(pageIndex) ?? null;
  }

  async function ensurePage(pageIndex: number): Promise<string | null> {
    if (pageIndex < 0 || pageIndex >= pageCount) return null;
    const cached = touchCache(pageIndex);
    if (cached) return cached;

    const pending = inFlight.get(pageIndex);
    if (pending) return pending;

    const epoch = activeEpoch;
    const bookId = deps.getBookId();
    const filePath = deps.getFilePath();
    const mimeType = pages[pageIndex]?.mimeType ?? 'image/jpeg';

    const task = getCbzPage(bookId, pageIndex, filePath)
      .then((bytes) => {
        inFlight.delete(pageIndex);
        if (epoch !== activeEpoch) return null;
        const copy = new Uint8Array(bytes.byteLength);
        copy.set(bytes);
        const blob = new Blob([copy], { type: mimeType });
        const url = URL.createObjectURL(blob);
        putCache(pageIndex, url);
        return url;
      })
      .catch(() => {
        inFlight.delete(pageIndex);
        return null;
      });

    inFlight.set(pageIndex, task);
    return task;
  }

  function preloadAround(pageIndex: number, radius = 2): void {
    const targets = getPreloadIndices(pageIndex, pageCount, radius);
    for (const idx of targets) {
      void ensurePage(idx);
    }
  }

  function recordDimensions(pageIndex: number, width: number, height: number): void {
    if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) return;
    const existing = dimensions.get(pageIndex);
    if (existing && existing.width === width && existing.height === height) return;
    dimensions.set(pageIndex, { width, height });
    dimensionsVersion += 1;
  }

  function getDimensions(pageIndex: number): PageDimensions | undefined {
    void dimensionsVersion;
    return dimensions.get(pageIndex);
  }

  function getDimensionsMap(): ReadonlyMap<number, PageDimensions> {
    void dimensionsVersion;
    return dimensions;
  }

  function recordCropBox(pageIndex: number, crop: CbzCropBox): void {
    const existing = cropBoxes.get(pageIndex);
    if (
      existing &&
      existing.top === crop.top &&
      existing.right === crop.right &&
      existing.bottom === crop.bottom &&
      existing.left === crop.left
    ) {
      return;
    }
    cropBoxes.set(pageIndex, crop);
    cropVersion += 1;
  }

  function getCropBox(pageIndex: number): CbzCropBox | undefined {
    void cropVersion;
    return cropBoxes.get(pageIndex);
  }

  function dispose(): void {
    activeEpoch += 1;
    revokeAllUrls();
    dimensions.clear();
    cropBoxes.clear();
    if (openBookId) {
      const closing = openBookId;
      openBookId = null;
      void closeCbz(closing).catch(() => {});
    }
  }

  return {
    get loading() {
      return loading;
    },
    get error() {
      return error;
    },
    get pageCount() {
      return pageCount;
    },
    get pages() {
      return pages;
    },
    get comicInfo() {
      return comicInfo;
    },
    get isManga() {
      return isManga;
    },
    get cacheVersion() {
      return cacheVersion;
    },
    get dimensionsVersion() {
      return dimensionsVersion;
    },
    get cropVersion() {
      return cropVersion;
    },
    open,
    getPageUrl,
    ensurePage,
    preloadAround,
    recordDimensions,
    getDimensions,
    getDimensionsMap,
    recordCropBox,
    getCropBox,
    dispose,
  };
}
