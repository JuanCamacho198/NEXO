import type * as pdfjsLib from 'pdfjs-dist';

/**
 * Pages are drawn into an off-screen canvas and copied onto the visible one in
 * a single step. Drawing straight into the visible canvas meant resizing it
 * first, which clears it: every page turn and zoom showed a blank page until
 * pdf.js finished. A few finished pages are kept so the next page is ready
 * before the reader turns to it.
 */
export type Raster = { canvas: HTMLCanvasElement; cssWidth: number; cssHeight: number };
type RenderablePage = Pick<pdfjsLib.PDFPageProxy, 'getViewport' | 'render'>;
type PageSource = { getPage(n: number): Promise<RenderablePage> };

const MAX_RASTERS = 3;

export function isRenderCancelled(err: unknown): boolean {
  return (
    typeof err === 'object' &&
    err !== null &&
    'name' in err &&
    String((err as { name?: string }).name) === 'RenderingCancelledException'
  );
}

export function startRasterRender(
  page: RenderablePage,
  scale: number,
  dpr: number,
): { task: pdfjsLib.RenderTask; promise: Promise<Raster> } | null {
  const viewport = page.getViewport({ scale });
  const canvas = document.createElement('canvas');
  canvas.width = Math.round(viewport.width * dpr);
  canvas.height = Math.round(viewport.height * dpr);
  const canvasContext = canvas.getContext('2d');
  if (!canvasContext) return null;
  const transform = dpr !== 1 ? [dpr, 0, 0, dpr, 0, 0] : undefined;
  const task = page.render({ canvasContext, viewport, canvas, transform });
  const promise = task.promise.then(() => ({
    canvas,
    cssWidth: viewport.width,
    cssHeight: viewport.height,
  }));
  return { task, promise };
}

export function presentRaster(target: HTMLCanvasElement, raster: Raster): void {
  target.width = raster.canvas.width;
  target.height = raster.canvas.height;
  target.style.width = `${raster.cssWidth}px`;
  target.style.height = `${raster.cssHeight}px`;
  const ctx = target.getContext('2d');
  if (!ctx) return;
  ctx.setTransform(1, 0, 0, 1, 0, 0);
  ctx.drawImage(raster.canvas, 0, 0);
}

export const rasterKey = (page: number, scale: number, dpr: number): string =>
  `${page}@${scale.toFixed(4)}@${dpr}`;

export function createRasterCache(): {
  take(key: string): Raster | null;
  remember(key: string, raster: Raster): void;
  pendingPrefetch(key: string): Promise<Raster | null> | null;
  prefetch(doc: PageSource, page: number, scale: number, dpr: number): Promise<void>;
  cancelPrefetch(): void;
  clear(): void;
} {
  const rasters = new Map<string, Raster>();
  let inFlight: { key: string; cancel: () => void; promise: Promise<Raster | null> } | null = null;

  function remember(key: string, raster: Raster): void {
    rasters.delete(key);
    rasters.set(key, raster);
    while (rasters.size > MAX_RASTERS) {
      const oldest = rasters.keys().next().value as string;
      rasters.delete(oldest);
    }
  }

  function take(key: string): Raster | null {
    const raster = rasters.get(key);
    if (raster) remember(key, raster);
    return raster ?? null;
  }

  function cancelPrefetch(): void {
    inFlight?.cancel();
    inFlight = null;
  }

  async function prefetch(
    doc: PageSource,
    page: number,
    scale: number,
    dpr: number,
  ): Promise<void> {
    const key = rasterKey(page, scale, dpr);
    if (rasters.has(key) || inFlight?.key === key) return;
    cancelPrefetch();
    let cancelled = false;
    let task: pdfjsLib.RenderTask | null = null;
    const promise = (async (): Promise<Raster | null> => {
      const pageProxy = await doc.getPage(page);
      if (cancelled) return null;
      const started = startRasterRender(pageProxy, scale, dpr);
      if (!started) return null;
      task = started.task;
      const raster = await started.promise;
      remember(key, raster);
      return raster;
    })().catch(() => null);
    const entry = {
      key,
      promise,
      cancel: () => {
        cancelled = true;
        (task as pdfjsLib.RenderTask | null)?.cancel();
      },
    };
    inFlight = entry;
    await promise;
    if (inFlight === entry) inFlight = null;
  }

  return {
    take,
    remember,
    pendingPrefetch: (key) => (inFlight?.key === key ? inFlight.promise : null),
    prefetch,
    cancelPrefetch,
    clear(): void {
      cancelPrefetch();
      rasters.clear();
    },
  };
}
