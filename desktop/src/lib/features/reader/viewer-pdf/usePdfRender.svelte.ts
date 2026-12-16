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
  startRasterRender,
  type Raster,
} from '$lib/features/reader/viewer-pdf/pdfPageRaster';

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
  cleanup(): void;
} {
  let currentPageObj: pdfjsLib.PDFPageProxy | null = null;
  let activeRenderTask: pdfjsLib.RenderTask | null = null;
  let textLayerInstance: SafeTextLayer | null = null;
  let activeNavigationRequestId = 0;
  const rasters = createRasterCache();
  let rasterDoc: pdfjsLib.PDFDocumentProxy | null = null;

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

      // Preserve pdfViewer's letter-spacing handling only; line-height stays
      // at pdfjs default (1) to avoid rect inflation — see PdfViewer comment.
      for (const span of textLayer.querySelectorAll('span')) {
        span.style.pointerEvents = 'auto';
      }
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

  function prefetchAfter(pageNum: number, scale: number, dpr: number): void {
    const pdfDoc = deps.getPdfDoc();
    if (!pdfDoc || pageNum + 1 > pdfDoc.numPages) return;
    setTimeout(() => {
      if (deps.getPdfDoc() !== pdfDoc) return;
      void rasters.prefetch(pdfDoc, pageNum + 1, scale, dpr);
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
    if (rasterDoc !== pdfDoc) {
      rasters.clear();
      rasterDoc = pdfDoc;
    }

    if (typeof document !== 'undefined') await document.fonts.ready;

    const requestId = options.requestId ?? activeNavigationRequestId;
    const renderScale = options.renderScale ?? deps.getScale();

    const page = await pdfDoc.getPage(pageNum);
    if (isStaleNavigation(requestId)) return false;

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

    const raster = await rasterize(page, pageNum, renderScale, outputScale);
    if (raster === false || isStaleNavigation(requestId)) return false;
    if (!raster) return;
    presentRaster(canvas, raster);

    const textContent = await page.getTextContent();
    if (isStaleNavigation(requestId)) return false;

    await renderTextLayer(
      textContent as {
        items: Array<{ str: string; transform: number[]; width: number; height: number }>;
      },
      viewport,
      requestId,
    );
    prefetchAfter(pageNum, renderScale, outputScale);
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
    const viewport = page.getViewport({ scale });
    canvas.style.width = `${viewport.width}px`;
    canvas.style.height = `${viewport.height}px`;
    const outputScale = window.devicePixelRatio || 1;
    const raster = await rasterize(page, deps.getCurrentPage(), scale, outputScale);
    if (!raster || isStaleNavigation(requestId)) return null;
    presentRaster(canvas, raster);
    prefetchAfter(deps.getCurrentPage(), scale, outputScale);
    return viewport;
  }

  function cleanup(): void {
    activeNavigationRequestId += 1;
    rasters.clear();
    rasterDoc = null;
    cancelTextLayer();
    void cancelActiveRenderTask();
    currentPageObj = null;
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
    cleanup,
  };
}

export type PdfRenderState = ReturnType<typeof createPdfRenderState>;
