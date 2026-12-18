import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  MAX_CANVAS_PIXELS,
  MAX_RASTER_DPR,
  createRasterCache,
  presentRaster,
  rasterKey,
  resolveEffectiveDpr,
  startRasterRender,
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

  it('caps DPR at MAX_RASTER_DPR and enforces MAX_CANVAS_PIXELS budget', () => {
    expect(resolveEffectiveDpr(600, 800, 3)).toBe(MAX_RASTER_DPR);

    // Huge page at 300% zoom: 3000x4000 CSS px * dpr^2 would exceed 4096*4096
    const effective = resolveEffectiveDpr(3000, 4000, 2);
    expect(effective).toBeLessThan(2);
    expect(3000 * effective * (4000 * effective)).toBeLessThanOrEqual(MAX_CANVAS_PIXELS + 1);

    const page = {
      getViewport: vi.fn(() => ({ width: 3000, height: 4000 })),
      render: vi.fn(() => ({ promise: Promise.resolve(), cancel: vi.fn() })),
    };
    const started = startRasterRender(page as never, 3, 3);
    expect(started).not.toBeNull();
    const renderArg = (page.render.mock.calls[0] as unknown as [{ canvas: HTMLCanvasElement }])[0];
    expect(renderArg.canvas.width * renderArg.canvas.height).toBeLessThanOrEqual(
      MAX_CANVAS_PIXELS + 10000,
    );
  });

  it('zeros canvas backing stores on eviction and clear()', () => {
    const cache = createRasterCache();
    const canvases = [1, 2, 3, 4].map(() => {
      const c = document.createElement('canvas');
      c.width = 200;
      c.height = 300;
      return c;
    });

    cache.remember(rasterKey(1, 1, 1), { canvas: canvases[0], cssWidth: 200, cssHeight: 300 });
    cache.remember(rasterKey(2, 1, 1), { canvas: canvases[1], cssWidth: 200, cssHeight: 300 });
    cache.remember(rasterKey(3, 1, 1), { canvas: canvases[2], cssWidth: 200, cssHeight: 300 });
    // Evicts page 1
    cache.remember(rasterKey(4, 1, 1), { canvas: canvases[3], cssWidth: 200, cssHeight: 300 });

    expect([canvases[0].width, canvases[0].height]).toEqual([0, 0]);
    expect(canvases[1].width).toBe(200);

    cache.clear();
    expect([canvases[1].width, canvases[1].height]).toEqual([0, 0]);
    expect([canvases[2].width, canvases[2].height]).toEqual([0, 0]);
    expect([canvases[3].width, canvases[3].height]).toEqual([0, 0]);
  });
});
