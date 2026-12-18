/**
 * usePdfRender — canvas / SafeTextLayer lifecycle + renderPage stale guard (PR-P2-3).
 * Extracts render cancellation, text-layer lifecycle and device-pixel canvas
 * sizing from PdfViewer while preserving requestId / isStaleNavigation guards.
 */
import * as pdfjsLib from 'pdfjs-dist';
import { SafeTextLayer } from '$lib/features/reader/viewer-pdf/safeTextLayer';
import { debugState } from '$lib/shared/debug/debugState.svelte';
import { handleError } from '$lib/shared/utils/errors';
import {
  createRasterCache,
  isRenderCancelled,
  presentRaster,
  rasterKey,
  releaseCanvas,
  startRasterRender,
  type Raster,
} from '$lib/features/reader/viewer-pdf/pdfPageRaster';

let fontsReadyDone = false;

async function ensureFontsReady(): Promise<void> {
  if (fontsReadyDone || typeof document === 'undefined' || !document.fonts?.ready) return;
  await document.fonts.ready;
  fontsReadyDone = true;
}

export type PdfRenderDeps = {
  getPdfDoc: () => pdfjsLib.PDFDocumentProxy | null;
  getScale: () => number;
  getCanvas: () => HTMLCanvasElement | undefined;
  getTextLayer: () => HTMLDivElement | undefined;
  getCanvasContainer: () => HTMLDivElement | undefined;
  getCurrentPage: () => number;
  getTotalPages: () => number;
  getShowToc: () => boolean;
  getIsFullscreen: () => boolean;
  onTextLayerRendered?: () => void;
};

export function createPdfRenderState(deps: PdfRenderDeps): {
  currentPageObj: pdfjsLib.PDFPageProxy | null;
  readonly activeNavigationRequestId: number;
  activeRenderTask: pdfjsLib.RenderTask | null;
  readonly textLayerInstance: SafeTextLayer | null;
  isStaleNavigation(requestId: number): boolean;
  nextNavigationRequestId(): number;
  bumpNavigationId(): number;
  cancelTextLayer(): void;
  cancelActiveRenderTask(): Promise<void>;
  renderPage(
    pageNum: number,
    options?: { requestId?: number; renderScale?: number },
  ): Promise<boolean | void>;
  redrawAtScale(scale: number, requestId: number): Promise<pdfjsLib.PageViewport | null>;
  renderTextLayer(
    textContent: {
      items: Array<{ str: string; transform: number[]; width: number; height: number }>;
    },
    viewport: pdfjsLib.PageViewport,
    requestId?: number,
  ): Promise<void>;
  clearRasterCache(): void;
  cleanup(): void;
} {
  let currentPageObj: pdfjsLib.PDFPageProxy | null = null;
  let activeRenderTask: pdfjsLib.RenderTask | null = null;
  let textLayerInstance: SafeTextLayer | null = null;
  let activeNavigationRequestId = 0;
  const rasters = createRasterCache();
  let rasterDoc: pdfjsLib.PDFDocumentProxy | null = null;
  let prefetchTimer: ReturnType<typeof setTimeout> | null = null;
  let lastRenderedPage: number | null = null;

  function clearPrefetchTimer(): void {
    if (prefetchTimer !== null) {
      clearTimeout(prefetchTimer);
      prefetchTimer = null;
    }
  }

  const isStaleNavigation = (requestId: number): boolean => requestId !== activeNavigationRequestId;

  function nextNavigationRequestId(): number {
    return ++activeNavigationRequestId;
  }

  function bumpNavigationId(): number {
    return ++activeNavigationRequestId;
  }

  const cancelTextLayer = (): void => {
    textLayerInstance?.cancel();
    textLayerInstance = null;
  };

  const cancelActiveRenderTask = async (): Promise<void> => {
    if (!activeRenderTask) return;
    const task = activeRenderTask;
    activeRenderTask = null;
    task.cancel();
    try {
      await task.promise;
    } catch {
      /* expected */
    }
  };

  async function renderTextLayer(
    textContent: {
      items: Array<{ str: string; transform: number[]; width: number; height: number }>;
    },
    viewport: pdfjsLib.PageViewport,
    requestId = activeNavigationRequestId,
  ): Promise<void> {
    const textLayer = deps.getTextLayer();
    if (!textLayer) return;
    if (isStaleNavigation(requestId)) return;

    textLayerInstance?.cancel();
    textLayerInstance = null;

    textLayer.innerHTML = '';
    textLayer.style.pointerEvents = 'auto';

    try {
      if (pdfjsLib.TextLayer) {
        textLayerInstance = new SafeTextLayer({
          container: textLayer,
          viewport,
          textContentSource:
            textContent as unknown as import('$lib/features/reader/viewer-pdf/safeTextLayer').SafeTextLayerParams['textContentSource'],
        });
        await textLayerInstance.render();
      } else {
        const task = (
          pdfjsLib as unknown as {
            renderTextLayer?: (opts: Record<string, unknown>) => { promise: Promise<void> };
          }
        ).renderTextLayer?.({
          container: textLayer,
          viewport,
          textDivs: [],
          enhanceTextSelection: true,
          textContentSource: textContent,
        });
        if (task?.promise) await task.promise;
      }

      // Span pointer-events are styled via CSS (:global(.pdf-viewer .textLayer span)).
      deps.onTextLayerRendered?.();
    } catch (err) {
      handleError(err, 'reader', {
        format: 'pdf',
        pageNumber: deps.getCurrentPage(),
        action: 'render_text_layer',
      });
      textLayerInstance = null;
    }
  }

  async function rasterize(
    page: pdfjsLib.PDFPageProxy,
    pageNum: number,
    scale: number,
    dpr: number,
  ): Promise<Raster | null | false> {
    const key = rasterKey(pageNum, scale, dpr);
    const cached = rasters.take(key) ?? (await rasters.pendingPrefetch(key));
    if (cached) return cached;
    rasters.cancelPrefetch();
    await cancelActiveRenderTask();
    const started = startRasterRender(page, scale, dpr);
    if (!started) return null;
    activeRenderTask = started.task;
    try {
      const raster = await started.promise;
      rasters.remember(key, raster);
      return raster;
    } catch (err) {
      if (isRenderCancelled(err)) return false;
      throw err;
    } finally {
      if (activeRenderTask === started.task) activeRenderTask = null;
    }
  }

  function prefetchAfter(
    pageNum: number,
    scale: number,
    dpr: number,
    requestId: number,
    goingBackward: boolean,
  ): void {
    clearPrefetchTimer();
    const pdfDoc = deps.getPdfDoc();
    if (!pdfDoc) return;
    const candidates = (
      goingBackward ? [pageNum - 1, pageNum + 1] : [pageNum + 1, pageNum - 1]
    ).filter((p) => p >= 1 && p <= pdfDoc.numPages);
    if (candidates.length === 0) return;
    prefetchTimer = setTimeout(() => {
      prefetchTimer = null;
      void (async () => {
        for (const candidate of candidates) {
          if (deps.getPdfDoc() !== pdfDoc || isStaleNavigation(requestId)) return;
          await rasters.prefetch(pdfDoc, candidate, scale, dpr);
        }
      })();
    }, 0);
  }

  async function renderPage(
    pageNum: number,
    options: { requestId?: number; renderScale?: number } = {},
  ): Promise<boolean | void> {
    const pdfDoc = deps.getPdfDoc();
    const canvas = deps.getCanvas();
    const textLayer = deps.getTextLayer();
    if (!pdfDoc || !canvas || !textLayer) return;
    clearPrefetchTimer();
    if (rasterDoc !== pdfDoc) {
      rasters.clear();
      rasterDoc = pdfDoc;
      lastRenderedPage = null;
    }

    await ensureFontsReady();

    const requestId = options.requestId ?? activeNavigationRequestId;
    const renderScale = options.renderScale ?? deps.getScale();

    const page = await pdfDoc.getPage(pageNum);
    if (isStaleNavigation(requestId)) return false;

    const goingBackward = lastRenderedPage !== null && pageNum < lastRenderedPage;
    lastRenderedPage = pageNum;

    currentPageObj = page;
    const viewport = page.getViewport({ scale: renderScale });
    const outputScale = window.devicePixelRatio || 1;

    if (debugState.enabled) {
      debugState.readerInfo = {
        format: 'pdf',
        isTocOpen: deps.getShowToc(),
        isSearchOpen: false,
        isFullscreen: deps.getIsFullscreen(),
        pageInfo: `${deps.getCurrentPage()} / ${deps.getTotalPages()}`,
        scale: deps.getScale(),
      };
    }

    // Start text extraction concurrently with page rasterization so text-layer
    // rendering begins as soon as the bitmap paints instead of waiting serially.
    const textContentPromise = page.getTextContent().then(
      (value) => ({ ok: true as const, value }),
      (error: unknown) => ({ ok: false as const, error }),
    );

    const raster = await rasterize(page, pageNum, renderScale, outputScale);
    if (raster === false || isStaleNavigation(requestId)) return false;
    if (!raster) return;
    presentRaster(canvas, raster);

    const textResult = await textContentPromise;
    if (isStaleNavigation(requestId)) return false;
    if (!textResult.ok) throw textResult.error;

    await renderTextLayer(
      textResult.value as {
        items: Array<{ str: string; transform: number[]; width: number; height: number }>;
      },
      viewport,
      requestId,
    );
    prefetchAfter(pageNum, renderScale, outputScale, requestId, goingBackward);
    return true;
  }

  /** Re-draws the current page at a new zoom. The old bitmap stays on screen, stretched, until the new one is ready. */
  async function redrawAtScale(
    scale: number,
    requestId: number,
  ): Promise<pdfjsLib.PageViewport | null> {
    const page = currentPageObj;
    const canvas = deps.getCanvas();
    if (!page || !canvas) return null;
    clearPrefetchTimer();
    const viewport = page.getViewport({ scale });
    canvas.style.width = `${viewport.width}px`;
    canvas.style.height = `${viewport.height}px`;
    const outputScale = window.devicePixelRatio || 1;
    const raster = await rasterize(page, deps.getCurrentPage(), scale, outputScale);
    if (!raster || isStaleNavigation(requestId)) return null;
    presentRaster(canvas, raster);
    prefetchAfter(deps.getCurrentPage(), scale, outputScale, requestId, false);
    return viewport;
  }

  function cleanup(): void {
    activeNavigationRequestId += 1;
    clearPrefetchTimer();
    rasters.clear();
    rasterDoc = null;
    lastRenderedPage = null;
    cancelTextLayer();
    void cancelActiveRenderTask();
    releaseCanvas(deps.getCanvas());
    currentPageObj = null;
  }

  function clearRasterCache(): void {
    clearPrefetchTimer();
    rasters.clear();
  }

  return {
    get currentPageObj(): pdfjsLib.PDFPageProxy | null {
      return currentPageObj;
    },
    set currentPageObj(v: pdfjsLib.PDFPageProxy | null) {
      currentPageObj = v;
    },
    get activeNavigationRequestId(): number {
      return activeNavigationRequestId;
    },
    get activeRenderTask(): pdfjsLib.RenderTask | null {
      return activeRenderTask;
    },
    set activeRenderTask(v: pdfjsLib.RenderTask | null) {
      activeRenderTask = v;
    },
    get textLayerInstance(): SafeTextLayer | null {
      return textLayerInstance;
    },
    isStaleNavigation,
    nextNavigationRequestId,
    bumpNavigationId,
    cancelTextLayer,
    cancelActiveRenderTask,
    renderPage,
    redrawAtScale,
    renderTextLayer,
    clearRasterCache,
    cleanup,
  };
}

export type PdfRenderState = ReturnType<typeof createPdfRenderState>;
