import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createRasterCache,
  presentRaster,
  rasterKey,
  type Raster,
} from '$lib/features/reader/viewer-pdf/pdfPageRaster';

const fakeCtx = { setTransform: vi.fn(), drawImage: vi.fn() };

const makePage = (): {
  getViewport: ReturnType<typeof vi.fn>;
  render: ReturnType<typeof vi.fn>;
  cancel: ReturnType<typeof vi.fn>;
} => {
  const cancel = vi.fn();
  return {
    getViewport: vi.fn(({ scale }: { scale: number }) => ({
      width: 100 * scale,
      height: 150 * scale,
    })),
    render: vi.fn(() => ({ promise: Promise.resolve(), cancel })),
    cancel,
  };
};

const docOf = (page: ReturnType<typeof makePage>) => ({
  getPage: vi.fn(async () => page as never),
});

describe('pdfPageRaster', () => {
  beforeEach(() => {
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(fakeCtx as never);
  });
  afterEach(() => {
    vi.restoreAllMocks();
    fakeCtx.drawImage.mockClear();
  });

  it('keeps a prefetched page so turning to it needs no second render', async () => {
    const page = makePage();
    const cache = createRasterCache();

    await cache.prefetch(docOf(page), 2, 1.5, 2);

    expect(cache.take(rasterKey(2, 1.5, 2))).not.toBeNull();
    expect(page.render).toHaveBeenCalledTimes(1);
  });

  it('does not prefetch the same page twice', async () => {
    const page = makePage();
    const cache = createRasterCache();
    const doc = docOf(page);
    await cache.prefetch(doc, 2, 1, 1);
    await cache.prefetch(doc, 2, 1, 1);
    expect(page.render).toHaveBeenCalledTimes(1);
  });

  it('keeps at most three pages, dropping the least recently used', () => {
    const cache = createRasterCache();
    const raster = {} as Raster;
    for (const p of [1, 2, 3]) cache.remember(rasterKey(p, 1, 1), raster);
    cache.take(rasterKey(1, 1, 1));
    cache.remember(rasterKey(4, 1, 1), raster);

    expect(cache.take(rasterKey(2, 1, 1))).toBeNull();
    expect(cache.take(rasterKey(1, 1, 1))).not.toBeNull();
    expect(cache.take(rasterKey(4, 1, 1))).not.toBeNull();
  });

  it('cancels an in-flight prefetch when asked', async () => {
    const page = makePage();
    let finish: () => void = () => {};
    page.render.mockReturnValue({
      promise: new Promise<void>((resolve) => (finish = resolve)),
      cancel: page.cancel,
    });
    const cache = createRasterCache();
    const done = cache.prefetch(docOf(page), 5, 1, 1);
    await vi.waitFor(() => expect(page.render).toHaveBeenCalled());

    cache.cancelPrefetch();
    finish();
    await done;

    expect(page.cancel).toHaveBeenCalled();
  });

  it('copies a finished page onto the visible canvas at its CSS size', () => {
    const target = document.createElement('canvas');
    const source = document.createElement('canvas');
    source.width = 300;
    source.height = 450;

    presentRaster(target, { canvas: source, cssWidth: 150, cssHeight: 225 });

    expect([target.width, target.height]).toEqual([300, 450]);
    expect(target.style.width).toBe('150px');
    expect(fakeCtx.drawImage).toHaveBeenCalledWith(source, 0, 0);
  });
});
