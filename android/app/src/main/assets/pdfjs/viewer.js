// @ts-check
//
// DOM wiring only: the event bus, the bridge, and the calls into pdf.js. Every
// payload is built in `./messages.mjs` and every outline in `./outline.mjs`, so
// this file is the one that cannot be tested in Node.
//
// Type-checked by `android/tools/viewer` (`bun run check`). The imports below are
// browser paths; `tsconfig.json` sets `noResolve` and declares them in
// `types/vendored-pdfjs.d.ts`.

performance.mark('nexo:viewer-start');

import * as pdfjsLib from './build/pdf.min.mjs';
import { EventBus, FindState, PDFFindController, PDFLinkService, PDFViewer, ScrollMode } from './web/pdf_viewer.mjs';
import {
  clampZoom,
  collectRows,
  emptySelectionMessage,
  errorMessage,
  loadedMessage,
  outlineMessage,
  pageMessage,
  pageRects,
  pageSizeOf,
  parseViewParams,
  sanitizeView,
  searchCountsMessage,
  searchResultsMessage,
  selectionMessage,
  TEXT_FIT_MARGIN_PX,
  textExtent,
  textFitScale,
  unionExtent,
  viewportMessage,
  zoomMessage,
} from './messages.mjs';
import { resolveOutline } from './outline.mjs';

const bridge = window.nexoPdf;
const post = (obj) => {
  try {
    bridge.postMessage(JSON.stringify(obj));
  } catch (e) {}
};

window.addEventListener('error', (e) => post(errorMessage(e.message)));
window.addEventListener('unhandledrejection', (e) =>
  post(errorMessage(e.reason && e.reason.message ? e.reason.message : e.reason)),
);

const base = new URL('.', location.href).href;
pdfjsLib.GlobalWorkerOptions.workerSrc = base + 'build/pdf.worker.min.mjs';
// `viewer.html` starts the worker before this module graph is fetched, so its
// 1.3 MB download overlaps the module loading instead of following it.
if (window.nexoEarlyWorker) pdfjsLib.GlobalWorkerOptions.workerPort = window.nexoEarlyWorker;

// `?hwa=0` turns hardware-accelerated canvas off so one build can be measured both ways.
const enableHWA = new URLSearchParams(location.search).get('hwa') !== '0';

// Both ids are in `viewer.html` — this document is ours to define, so the lookup
// is asserted once here instead of guarded at every use.
const container = /** @type {HTMLElement} */ (document.getElementById('container'));
const viewerEl = /** @type {HTMLElement} */ (document.getElementById('viewer'));
const eventBus = new EventBus();
const linkService = new PDFLinkService({ eventBus });
const findController = new PDFFindController({ eventBus, linkService });
const viewer = new PDFViewer({
  container,
  viewer: viewerEl,
  eventBus,
  linkService,
  findController,
  textLayerMode: 1,
  removePageBorders: true,
  // PDF.js 6 paints its own selection layer over the canvas. In WebView 124 that
  // layer draws a second, offset copy of the selected glyphs (measured on the
  // emulator: hiding `.canvasWrapper .selection` alone removes it), so the
  // native `::selection` styled in viewer.html is used instead.
  enableSelectionRendering: false,
  // No scripting switch is passed on purpose: `enableScripting` is not a `PDFViewer`
  // option (it belongs to `AnnotationLayerBuilder`, and the viewer's own layer default
  // is already false). A PDF's JavaScript runs only if a `PDFScriptingManager` is
  // constructed and handed to the viewer — there is none here, so `/OpenAction
  // /S /JavaScript` is inert. Proven with a probe PDF, not by this comment.
});
linkService.setViewer(viewer);

const ROUND_FN = /round\(down,\s*(.+?),\s*var\(--scale-round-[xy]\)\)/g;
const ROUND_CONTAINER_SELECTOR = '.page, .canvasWrapper, .textLayer, .annotationLayer';
const unwrapRound = (el) => {
  const s = el.getAttribute('style');
  if (s && s.includes('round(')) el.setAttribute('style', s.replace(ROUND_FN, 'calc($1)'));
};
// Chromium 125+ supports CSS `round()` natively and needs zero observer overhead.
if (typeof CSS === 'undefined' || !CSS.supports('width', 'round(down, 10px, 1px)')) {
  new MutationObserver((records) => {
    for (const r of records) {
      if (r.type === 'attributes') {
        if (r.target instanceof Element && r.target.matches(ROUND_CONTAINER_SELECTOR)) unwrapRound(r.target);
      } else {
        for (const n of r.addedNodes) {
          if (!(n instanceof Element)) continue;
          if (n.matches(ROUND_CONTAINER_SELECTOR)) unwrapRound(n);
          // Skip descending into text-layer spans and dictionary mark divs.
          if (n.classList.contains('page') || !n.closest('.textLayer, .nexoDictionaryMarks')) {
            n.querySelectorAll(ROUND_CONTAINER_SELECTOR).forEach(unwrapRound);
          }
        }
      }
    }
  }).observe(viewerEl, {
    subtree: true,
    childList: true,
    attributes: true,
    attributeFilter: ['style'],
  });
}

const startPage = parseInt(new URLSearchParams(location.search).get('page') ?? '', 10) || 1;
let reporting = false;

const postPage = () => post(pageMessage(viewer.currentPageNumber, viewer.pagesCount));

// How often at most a `viewport` message is posted. Scroll and zoom fire far
// more often than the page's box can change meaningfully, and every message
// crosses the bridge into a Compose state write.
const VIEWPORT_THROTTLE_MS = 100;

const currentPageDiv = () => {
  const pageView = viewer.getPageView(viewer.currentPageNumber - 1);
  if (pageView && pageView.div) return pageView.div;
  return document.querySelector('.page[data-page-number="' + viewer.currentPageNumber + '"]');
};

// Where the current page sits inside the WebView's viewport, in CSS px, plus
// the scale its page-relative rects are drawn at. Kotlin cannot derive either
// from a highlight: `rects` are page-relative and `currentScale` is whatever
// `page-width` resolved to, so painting needs both numbers.
const VISIBLE_PAGE_WINDOW = 3;
const visiblePages = () => {
  const box = container.getBoundingClientRect();
  const pages = [];
  const from = Math.max(1, viewer.currentPageNumber - VISIBLE_PAGE_WINDOW);
  const to = Math.min(viewer.pagesCount, viewer.currentPageNumber + VISIBLE_PAGE_WINDOW);
  for (let n = from; n <= to; n++) {
    const div = viewer.getPageView(n - 1)?.div;
    if (!div) continue;
    const r = div.getBoundingClientRect();
    if (!(r.width > 0 && r.height > 0)) continue;
    if (r.bottom <= box.top || r.top >= box.bottom || r.right <= box.left || r.left >= box.right) continue;
    pages.push({ page: n, pageRect: { left: r.left, top: r.top, width: r.width, height: r.height } });
  }
  return pages;
};

// Only emit viewport geometry when the book has paintable highlights; books with
// zero highlights skip `getBoundingClientRect()` queries and bridge traffic on scroll.
let hasHighlights = false;

const postViewport = () => {
  if (!hasHighlights || !viewer.pagesCount || !viewer.currentScale) return;
  const el = currentPageDiv();
  if (!el) return;
  const r = el.getBoundingClientRect();
  if (!(r.width > 0 && r.height > 0)) return;
  post(
    viewportMessage(
      viewer.currentPageNumber,
      { left: r.left, top: r.top, width: r.width, height: r.height },
      viewer.currentScale,
      visiblePages(),
    ),
  );
};

let viewportTimer = null;
const scheduleViewport = () => {
  if (!hasHighlights || viewportTimer !== null) return;
  viewportTimer = setTimeout(() => {
    viewportTimer = null;
    postViewport();
  }, VIEWPORT_THROTTLE_MS);
};

/** @type {any} */ (window).nexoSetHasHighlights = (enabled) => {
  const next = Boolean(enabled);
  if (next === hasHighlights) return;
  hasHighlights = next;
  if (!hasHighlights) {
    if (viewportTimer !== null) {
      clearTimeout(viewportTimer);
      viewportTimer = null;
    }
    return;
  }
  postViewport();
};

let loadedDoc = null;
let outlinePosted = false;

// Once per document, after `loaded` and never before: the page count in that
// message is what Kotlin falls back to when the outline is missing or unusable.
const postOutline = async (doc) => {
  if (!doc || outlinePosted) return;
  outlinePosted = true;
  post(outlineMessage(await resolveOutline(doc)));
};

// ── Search ───────────────────────────────────────────────────────────────
// PDFFindController is pdf.js's own matcher: it normalizes case and diacritics,
// paints every hit through the text layer (`TextHighlighter` is not exported, so
// this is the only way a match is ever painted) and scrolls the selected hit into
// view. Kotlin drives it the same way it drives navigation — an
// `evaluateJavascript` call into a window global — and reads the answer off the
// bridge.

const FIND_STATE = {
  caseSensitive: false,
  entireWord: false,
  highlightAll: true,
  findPrevious: false,
  matchDiacritics: false,
};

// One row per hit, so a row's position in the list is the hit's position in the
// document; a tap jumps to that hit's page. Same number the reader caps EPUB
// results at, and the sheet switches to its "showing the first N" notice there.
const SEARCH_RESULT_LIMIT = 300;
// The controller reports a count as each page finishes matching, so the last
// event is not "every page matched". Rebuilding a moment after the noise stops is
// what makes the rows cover the whole document instead of its first pages.
const SEARCH_SETTLE_MS = 500;

let searchQuery = '';
let searchCounts = { current: 0, total: 0 };
let observedTotal = -1;
let postedTotal = -1;
let settleTimer = null;
let buildToken = 0;
const pageTextCache = new Map();

// `type` is the find controller's own vocabulary: '' is passed explicitly because
// a missing type would be a request to resume the previous search, while ''
// restarts the walk from the page the reader is on.
const dispatchFind = (type) => {
  eventBus.dispatch('find', { source: null, ...FIND_STATE, type, query: searchQuery });
};

// The page the viewer has selected, 1-based, or 0 when no hit is selected yet —
// never the current page standing in for a match that was not found.
const selectedPage = () => {
  const selected = findController.selected;
  return selected && Number.isInteger(selected.pageIdx) && selected.pageIdx >= 0 ? selected.pageIdx + 1 : 0;
};

const matchedPageTotal = () => {
  let total = 0;
  for (const offsets of findController.pageMatches || []) if (offsets) total += offsets.length;
  return total;
};

// The same string PDFFindController matched against — text items concatenated
// with a newline after every `hasEOL` item (`#extractText` in pdf_viewer.mjs) —
// so its recorded offsets index straight into this and an excerpt needs no second
// matcher, which would disagree with it on accents and ligatures.
const pageText = async (pageIndex) => {
  const cached = pageTextCache.get(pageIndex);
  if (cached !== undefined) return cached;
  let text = '';
  try {
    const page = await loadedDoc.getPage(pageIndex + 1);
    const content = await page.getTextContent({ disableNormalization: true });
    for (const item of content.items) {
      text += item.str;
      if (item.hasEOL) text += '\n';
    }
  } catch (e) {}
  pageTextCache.set(pageIndex, text);
  return text;
};

// Built once matching has gone quiet, and only from an answer the controller has
// finished: `pageMatches` fills page by page, so building it mid-search posts a
// list shorter than the count printed beside it. Two waits are needed — one to see
// the count stop moving, one to be sure no further page is still matching.
const buildSearchRows = async () => {
  settleTimer = null;
  if (!searchQuery) return;
  const total = matchedPageTotal();
  if (total !== searchCounts.total) {
    settleSearchRows();
    return;
  }
  if (total !== observedTotal) {
    observedTotal = total;
    settleSearchRows();
    return;
  }
  if (total === postedTotal) return;
  const token = ++buildToken;
  const query = searchQuery;
  const items = await collectRows({
    matches: findController.pageMatches || [],
    pageLengths: findController.pageMatchesLength || [],
    textOf: pageText,
    limit: SEARCH_RESULT_LIMIT,
  });
  // A newer query (or a clear) started while the excerpts were being read.
  if (token !== buildToken || query !== searchQuery) return;
  // The document moved under the excerpts: post nothing rather than a list that
  // contradicts the count.
  if (matchedPageTotal() !== total) {
    settleSearchRows();
    return;
  }
  postedTotal = total;
  post(
    searchResultsMessage({
      query,
      total,
      current: searchCounts.current,
      page: selectedPage(),
      items,
    }),
  );
};

const settleSearchRows = () => {
  clearTimeout(settleTimer);
  settleTimer = setTimeout(buildSearchRows, SEARCH_SETTLE_MS);
};

const postFindCounts = (event, pending) => {
  if (!searchQuery) return;
  if (event && event.matchesCount) searchCounts = event.matchesCount;
  // A PENDING answer is not a result: it carries the previous query's counts, so
  // it is posted with zeros and no rows. Its only job is to tell the reader the
  // viewer is answering at all, which is what keeps "no matches" apart from a
  // format that cannot be searched.
  post(
    searchCountsMessage({
      query: searchQuery,
      total: pending ? 0 : searchCounts.total,
      current: pending ? 0 : searchCounts.current,
      page: pending ? 0 : selectedPage(),
      pending,
    }),
  );
  if (!pending) settleSearchRows();
};

eventBus.on('updatefindcontrolstate', (event) => postFindCounts(event, event.state === FindState.PENDING));
eventBus.on('updatefindmatchescount', (event) => postFindCounts(event, false));

window.nexoFind = (query) => {
  const text = query == null ? '' : String(query);
  if (!text.trim()) {
    window.nexoFindClear();
    return;
  }
  searchQuery = text;
  searchCounts = { current: 0, total: 0 };
  observedTotal = -1;
  postedTotal = -1;
  // A query can arrive before the document does; `pagesinit` replays it, because
  // the controller drops a find request that has no document behind it.
  if (loadedDoc) dispatchFind('');
};

window.nexoFindClear = () => {
  searchQuery = '';
  searchCounts = { current: 0, total: 0 };
  observedTotal = -1;
  postedTotal = -1;
  clearTimeout(settleTimer);
  settleTimer = null;
  buildToken++;
  // `findbarclose` is what drops the paint: it clears `highlightMatches` and
  // repaints every text layer without it.
  eventBus.dispatch('findbarclose', { source: null });
};

eventBus.on('pagesinit', () => {
  if (searchQuery) dispatchFind('');
});

// ── Initial page ─────────────────────────────────────────────────────────
// `pagesinit` fires while pages 2..N are still being fetched, and a page view
// has no box until its `pdfPage` arrives: the jump made there can only scroll to
// offset 0, which leaves the reader reporting the saved page while showing the
// cover. A page's box comes from its `pdfPage`, and `pagesPromise` is pdf.js's
// own signal that every page view holds one, so the jump is replayed on it. No
// timeout stands in for that signal — the wait is the cost of fetching the
// pages, not a fixed delay.
const START_PAGE_ATTEMPTS = 3;

const startPageInView = (target) => {
  const el = viewer.getPageView(target - 1)?.div;
  if (!el) return false;
  const page = el.getBoundingClientRect();
  const box = container.getBoundingClientRect();
  return page.bottom > box.top && page.top < box.bottom;
};

const landStartPage = (target, attempt = 1) => {
  // A document already scrolled away from the top holds the reader's position,
  // not the one this run was asked to restore.
  if (container.scrollTop > 0) return;
  // Re-assigning replays `scrollIntoView`, which can now compute a real offset.
  viewer.currentPageNumber = target;
  if (startPageInView(target)) {
    scheduleViewport();
    return;
  }
  if (attempt >= START_PAGE_ATTEMPTS) {
    // Failing silently here is the defect this guards: the chrome would claim
    // the saved page while the cover is on screen. Kotlin logs `error` payloads.
    post(errorMessage(`initial page ${target} did not come into view`));
    return;
  }
  requestAnimationFrame(() => landStartPage(target, attempt + 1));
};

// ── Reading view: fit, zoom, scroll mode, theme ───────────────────────────
// `view` is what the reader asked for; the scale actually drawn is
// fit × zoom / 100, where the fit depends on the container and the text.

const view = parseViewParams(location.search);
const PDF_TO_CSS = 96 / 72;
const FIT_SAMPLE_RADIUS = 2;
const PINCH_END_MS = 400;
const PINCH_DRAWING_DELAY_MS = 400;
const ZOOM_ECHO_TOLERANCE = 1;
const RESIZE_SETTLE_MS = 150;
const PINCH_MIN_FACTOR = 0.5;
const PINCH_MAX_FACTOR = 4;
const SAME_SCALE_RATIO = 0.002;
const PINCH_DEAD_ZONE = 0.005;

let viewReady = false;
let currentFit = 0;
// undefined: not measured yet. null: measured, no text (a scanned book).
/** @type {{ min: number, max: number } | null | undefined} */
let textUnion;

const applyTheme = () => {
  for (const c of Array.from(document.body.classList)) if (c.startsWith('theme-')) document.body.classList.remove(c);
  document.body.classList.add('theme-' + view.theme);
};
applyTheme();

const applyScrollMode = () => {
  viewer.scrollMode = view.scroll === 'page' ? ScrollMode.PAGE : ScrollMode.VERTICAL;
};

const widthFitOf = async (pageNumber) => {
  const page = await loadedDoc.getPage(pageNumber);
  return container.clientWidth / page.getViewport({ scale: PDF_TO_CSS }).width;
};

const samplePageTextExtent = async (pageNumber) => {
  try {
    const page = await loadedDoc.getPage(pageNumber);
    const vp = page.getViewport({ scale: PDF_TO_CSS });
    const content = await page.getTextContent();
    return textExtent(content.items, (x, y) => vp.convertToViewportPoint(x, y));
  } catch (e) {
    return null;
  }
};

const sampleTextUnion = async (centerPage) => {
  const first = Math.max(1, centerPage - FIT_SAMPLE_RADIUS);
  const last = Math.min(loadedDoc.numPages, centerPage + FIT_SAMPLE_RADIUS);
  const pages = [];
  for (let n = first; n <= last; n++) pages.push(n);
  const extents = await Promise.all(pages.map(samplePageTextExtent));
  return unionExtent(extents);
};

const computeFit = async () => {
  const page = viewer.currentPageNumber || 1;
  const widthFit = await widthFitOf(page);
  if (view.fit === 'width') return widthFit;
  if (textUnion === undefined) {
    performance.mark('nexo:text-fit-start');
    textUnion = await sampleTextUnion(page);
    performance.mark('nexo:text-fit-end');
  }
  return textFitScale(container.clientWidth, widthFit, textUnion);
};

// Puts the text block's left edge a fixed gutter from the screen edge. Pages share
// the horizontal scroll, and the union covers mirrored odd/even margins.
const alignHorizontal = () => {
  if (view.fit !== 'text' || !textUnion) {
    container.scrollLeft = 0;
    return;
  }
  const el = currentPageDiv();
  if (!el) return;
  const left = el.getBoundingClientRect().left + textUnion.min * viewer.currentScale;
  container.scrollLeft += left - TEXT_FIT_MARGIN_PX;
};

const currentZoom = () => (viewReady && currentFit > 0 ? (viewer.currentScale / currentFit) * 100 : view.zoom);

const drawScale = async (align) => {
  if (!loadedDoc || !viewer.pagesCount) return;
  const page = viewer.currentPageNumber;
  currentFit = await computeFit();
  const target = (currentFit * view.zoom) / 100;
  if (Math.abs(viewer.currentScale / target - 1) > SAME_SCALE_RATIO) viewer.currentScale = target;
  if (viewer.currentPageNumber !== page) viewer.currentPageNumber = page;
  if (align) alignHorizontal();
};

let drawChain = Promise.resolve();
const queueDrawScale = (align) => {
  drawChain = drawChain.then(() => drawScale(align)).catch((e) => post(errorMessage(e && e.message ? e.message : e)));
  return drawChain;
};

window.nexoApplyView = (input) => {
  const next = sanitizeView(input);
  if (next.theme && next.theme !== view.theme) {
    view.theme = next.theme;
    applyTheme();
  }
  // A scroll-mode switch rebuilds the page layout and drops the horizontal offset
  // the text fit set (measured: text clipped ~29 px on the right in page mode).
  const scrollChanged = next.scroll !== undefined && next.scroll !== view.scroll;
  if (scrollChanged && next.scroll) {
    view.scroll = next.scroll;
    if (viewReady) applyScrollMode();
  }
  const fitChanged = next.fit !== undefined && next.fit !== view.fit;
  // Kotlin echoes the persisted zoom back after every pinch; a value the viewer is
  // already showing must not rescale.
  const zoomChanged = next.zoom !== undefined && Math.abs(next.zoom - Math.round(currentZoom())) > ZOOM_ECHO_TOLERANCE;
  if (fitChanged && next.fit) view.fit = next.fit;
  if (zoomChanged && next.zoom !== undefined) view.zoom = next.zoom;
  if ((fitChanged || zoomChanged || scrollChanged) && viewReady) queueDrawScale(true);
};

window.nexoPageStep = (delta) => {
  const steps = Math.trunc(Number(delta));
  if (!viewer.pagesCount || !Number.isFinite(steps)) return;
  for (let i = 0; i < Math.abs(steps); i++) {
    if (!(steps > 0 ? viewer.nextPage() : viewer.previousPage())) break;
  }
};

window.nexoScrollScreen = (direction) => {
  const d = Math.sign(Number(direction));
  if (!d) return;
  container.scrollTop += d * container.clientHeight;
};

window.nexoTapKind = (x, y) => {
  const px = Number(x);
  const py = Number(y);
  if (!Number.isFinite(px) || !Number.isFinite(py)) return 'page';
  for (const el of document.elementsFromPoint(px, py)) {
    if (el.closest('.annotationLayer .linkAnnotation, .annotationLayer a')) return 'link';
  }
  return 'page';
};

// Pinch: two fingers scale around their midpoint through pdf.js's own origin
// handling. Only a two-finger move is cancelled, so one-finger scroll and the
// long-press selection never see this code.
/** @type {{ distance: number, scale: number } | null} */
let pinch = null;
let pinchEndTimer = null;
const touchDistance = (touches) =>
  Math.hypot(touches[0].clientX - touches[1].clientX, touches[0].clientY - touches[1].clientY);

container.addEventListener(
  'touchmove',
  (e) => {
    if (e.touches.length !== 2 || !viewReady || !(currentFit > 0)) return;
    if (e.cancelable) e.preventDefault();
    clearTimeout(pinchEndTimer);
    pinchEndTimer = null;
    const distance = touchDistance(e.touches);
    if (!pinch) {
      pinch = { distance, scale: viewer.currentScale };
      return;
    }
    const wanted = pinch.scale * (distance / pinch.distance);
    const target = Math.min(currentFit * PINCH_MAX_FACTOR, Math.max(currentFit * PINCH_MIN_FACTOR, wanted));
    const scaleFactor = target / viewer.currentScale;
    if (Math.abs(scaleFactor - 1) < PINCH_DEAD_ZONE) return;
    viewer.updateScale({
      scaleFactor,
      origin: [(e.touches[0].clientX + e.touches[1].clientX) / 2, (e.touches[0].clientY + e.touches[1].clientY) / 2],
      drawingDelay: PINCH_DRAWING_DELAY_MS,
    });
  },
  { passive: false },
);

const endPinch = (e) => {
  if (!pinch || e.touches.length >= 2) return;
  pinch = null;
  clearTimeout(pinchEndTimer);
  pinchEndTimer = setTimeout(() => {
    pinchEndTimer = null;
    if (!(currentFit > 0)) return;
    view.zoom = clampZoom(currentZoom());
    post(zoomMessage(view.zoom));
  }, PINCH_END_MS);
};
container.addEventListener('touchend', endPinch, { passive: true });
container.addEventListener('touchcancel', endPinch, { passive: true });

let lastContainerWidth = 0;
let resizeTimer = null;
window.addEventListener('resize', () => {
  clearTimeout(resizeTimer);
  resizeTimer = setTimeout(() => {
    if (!viewReady || pinch || container.clientWidth === lastContainerWidth) return;
    lastContainerWidth = container.clientWidth;
    queueDrawScale(true);
  }, RESIZE_SETTLE_MS);
});

const applyScaleTarget = (fitScale, page, align) => {
  currentFit = fitScale;
  const targetScale = (currentFit * view.zoom) / 100;
  if (Math.abs(viewer.currentScale / targetScale - 1) > SAME_SCALE_RATIO) viewer.currentScale = targetScale;
  if (viewer.currentPageNumber !== page) viewer.currentPageNumber = page;
  if (align) alignHorizontal();
};

eventBus.on('pagesinit', () => {
  performance.mark('nexo:pagesinit');
  const target = Math.min(Math.max(startPage, 1), viewer.pagesCount);
  applyScrollMode();
  viewer.currentPageNumber = target;
  startPageTarget = target;

  // Compute initial widthFit synchronously from page 1 (already loaded before
  // `pagesinit` fires) so PDF.js renders immediately at the right scale instead
  // of rendering at 1.0 and throwing it away when async fit finishes.
  const firstPageView = /** @type {any} */ (viewer.getPageView(0));
  const firstPdfPage = firstPageView && firstPageView.pdfPage;
  let syncWidthFit = 0;
  if (firstPdfPage && container.clientWidth > 0) {
    syncWidthFit = container.clientWidth / firstPdfPage.getViewport({ scale: PDF_TO_CSS }).width;
    if (Number.isFinite(syncWidthFit) && syncWidthFit > 0) {
      applyScaleTarget(syncWidthFit, target, false);
    }
  }

  performance.mark('nexo:fit-applied');
  viewReady = true;
  lastContainerWidth = container.clientWidth;
  performance.mark('nexo:loaded-post');
  post(loadedMessage(viewer.pagesCount));
  // `postOutline(loadedDoc)` is deferred until after the first `pagerendered`
  // so outline resolution does not compete with page 1 on the single worker thread.
  scheduleViewport();
  setTimeout(() => {
    reporting = true;
    post(pageMessage(target, viewer.pagesCount));
    postViewport();
  }, 250);

  // Refine fit without blocking startup with 5 pages of `getTextContent()`:
  // sample only the target page first (1 page instead of 5), and avoid awaiting
  // `viewer.pagesPromise` which eagerly fetches metadata for all pages 2..N.
  if (view.fit === 'text') {
    drawChain = drawChain
      .then(async () => {
        if (!loadedDoc || !viewer.pagesCount || view.fit !== 'text') return;
        const page = viewer.currentPageNumber || target;
        const widthFit = syncWidthFit > 0 && page === 1 ? syncWidthFit : await widthFitOf(page);
        performance.mark('nexo:text-fit-start');
        const extent = await samplePageTextExtent(page);
        performance.mark('nexo:text-fit-end');
        if (extent) {
          textUnion = extent;
          applyScaleTarget(textFitScale(container.clientWidth, widthFit, textUnion), page, true);
        } else {
          applyScaleTarget(widthFit, page, true);
        }
      })
      .catch((e) => post(errorMessage(e && e.message ? e.message : e)));
  } else if (!(syncWidthFit > 0)) {
    queueDrawScale(true);
  }

  if (target > 1 && loadedDoc) {
    loadedDoc
      .getPage(target)
      .then((targetPdfPage) => {
        if (view.fit === 'width' && container.clientWidth > 0) {
          const targetWidthFit = container.clientWidth / targetPdfPage.getViewport({ scale: PDF_TO_CSS }).width;
          if (Number.isFinite(targetWidthFit) && targetWidthFit > 0 && Math.abs(targetWidthFit / (currentFit || 1) - 1) > SAME_SCALE_RATIO) {
            applyScaleTarget(targetWidthFit, target, false);
          }
        }
        requestAnimationFrame(() => {
          landStartPage(target);
          alignHorizontal();
        });
      })
      .catch(() => {
        requestAnimationFrame(() => {
          landStartPage(target);
          alignHorizontal();
        });
      });
  } else {
    requestAnimationFrame(alignHorizontal);
  }
});

let startPageTarget = 0;
let startPageMarked = false;
eventBus.on('pagerendered', (event) => {
  if (!outlinePosted && loadedDoc) {
    // Defer off the paint callback so the rendered page hits the screen first.
    setTimeout(() => postOutline(loadedDoc), 0);
  }
  if (startPageMarked || event.pageNumber !== startPageTarget) return;
  startPageMarked = true;
  performance.mark('nexo:start-page-rendered');
});

let pageTimer = null;
eventBus.on('pagechanging', () => {
  // Page mode swaps the one visible page; each new page starts at its text edge.
  if (viewReady && view.scroll === 'page') requestAnimationFrame(alignHorizontal);
  if (!reporting) return;
  clearTimeout(pageTimer);
  pageTimer = setTimeout(postPage, 200);
  scheduleViewport();
});

// Zoom and rotation move and resize the page inside the viewport, and a scroll
// changes its offset; both invalidate the painted overlay's origin.
eventBus.on('scalechanging', scheduleViewport);
eventBus.on('pagerendered', scheduleViewport);
container.addEventListener('scroll', scheduleViewport, { passive: true });
window.addEventListener('resize', scheduleViewport);

// Saved dictionary words painted over each rendered page. The layer is a
// sibling of the text layer, positioned in percent of the page so zoom and
// re-render never drift it, and inert so selection, taps and highlights work.
const MARK_LIMIT_PER_PAGE = 400;
const MARK_LAYER_CLASS = 'nexoDictionaryMarks';
const MARK_PILL_PAD_PX = 1;
const MARK_FRAME_BUDGET_MS = 7;
const MARK_TOKEN_RE = /[\p{L}\p{N}]+/gu;
/** @type {NexoDictionaryMarks} */
let dictionaryMarks = { style: 'OFF', words: [] };
let dictionaryMarkRegex = null;
/** @type {Set<string> | null} */
let dictionaryWordSet = null;
let dictionaryHasNonWordEntry = false;
let markPaintGeneration = 0;
const pageMarkTokens = new WeakMap();

const scheduleMarkChunk = (fn) => {
  if (typeof requestIdleCallback === 'function') {
    requestIdleCallback(fn, { timeout: 100 });
  } else {
    requestAnimationFrame(fn);
  }
};

function escapeRegex(text) {
  return text.replace(/[.*+?^${}()|[\]\\/-]/g, '\$&');
}

function buildMarkMatcher(words) {
  const unique = [...new Set(words.filter((w) => typeof w === 'string' && w.length > 0))];
  if (unique.length === 0) return { regex: null, wordSet: null, hasNonWord: false };
  unique.sort((a, b) => b.length - a.length);
  const wordSet = new Set();
  let hasNonWord = false;
  for (const w of unique) {
    MARK_TOKEN_RE.lastIndex = 0;
    const firstToken = MARK_TOKEN_RE.exec(w.toLowerCase());
    if (firstToken) wordSet.add(firstToken[0]);
    else hasNonWord = true;
  }
  const body = unique.map(escapeRegex).join('|');
  return {
    regex: new RegExp('(?<![\\p{L}\\p{N}])(?:' + body + ')(?![\\p{L}\\p{N}])', 'giu'),
    wordSet,
    hasNonWord,
  };
}

function textMayContainMark(text) {
  if (dictionaryHasNonWordEntry || !dictionaryWordSet) return true;
  const lower = text.toLowerCase();
  MARK_TOKEN_RE.lastIndex = 0;
  let m;
  while ((m = MARK_TOKEN_RE.exec(lower)) !== null) {
    if (dictionaryWordSet.has(m[0])) return true;
  }
  return false;
}

function clearMarkLayer(pageEl) {
  pageEl.querySelectorAll('.' + MARK_LAYER_CLASS).forEach((el) => el.remove());
}

function markStyleCss(style) {
  return style === 'UNDERLINE'
    ? 'border-bottom:2px dotted rgba(224,168,74,0.9);'
    : 'background:rgba(224,168,74,0.18);border:1px solid rgba(224,168,74,0.75);border-radius:4px;box-sizing:border-box;';
}

function paintMarks(pageEl) {
  const pageToken = (pageMarkTokens.get(pageEl) || 0) + 1;
  pageMarkTokens.set(pageEl, pageToken);
  clearMarkLayer(pageEl);
  const textLayer = pageEl.querySelector('.textLayer');
  const active = dictionaryMarks.style === 'BOX' || dictionaryMarks.style === 'UNDERLINE';
  if (!active || !dictionaryMarkRegex || !textLayer) return;

  const gen = markPaintGeneration;
  const regex = dictionaryMarkRegex;
  const style = dictionaryMarks.style;
  const css = markStyleCss(style);
  const pad = style === 'BOX' ? MARK_PILL_PAD_PX : 0;
  const layer = document.createElement('div');
  layer.className = MARK_LAYER_CLASS;
  layer.style.cssText = 'position:absolute;inset:0;pointer-events:none;overflow:hidden;';
  const walker = document.createTreeWalker(textLayer, NodeFilter.SHOW_TEXT);
  let node = walker.nextNode();
  let count = 0;

  const processChunk = () => {
    if (
      gen !== markPaintGeneration ||
      pageMarkTokens.get(pageEl) !== pageToken ||
      !pageEl.isConnected ||
      !textLayer.isConnected
    ) {
      return;
    }
    const width = pageEl.clientWidth;
    const height = pageEl.clientHeight;
    if (!width || !height) return;
    const origin = pageEl.getBoundingClientRect();
    const left0 = origin.left + pageEl.clientLeft;
    const top0 = origin.top + pageEl.clientTop;
    const chunkStart = performance.now();

    while (node && count < MARK_LIMIT_PER_PAGE) {
      const text = node.nodeValue;
      if (text && textMayContainMark(text)) {
        regex.lastIndex = 0;
        let match;
        while (count < MARK_LIMIT_PER_PAGE && (match = regex.exec(text)) !== null) {
          if (match[0].length === 0) {
            regex.lastIndex++;
            continue;
          }
          const range = document.createRange();
          range.setStart(node, match.index);
          range.setEnd(node, match.index + match[0].length);
          for (const r of range.getClientRects()) {
            if (r.width <= 0 || r.height <= 0 || count >= MARK_LIMIT_PER_PAGE) continue;
            const mark = document.createElement('div');
            const x = r.left - left0 - pad;
            const y = r.top - top0;
            mark.style.cssText =
              'position:absolute;pointer-events:none;' +
              css +
              'left:' + (x / width) * 100 + '%;top:' + (y / height) * 100 + '%;' +
              'width:' + ((r.width + 2 * pad) / width) * 100 + '%;height:' + (r.height / height) * 100 + '%;';
            layer.appendChild(mark);
            count++;
          }
        }
      }
      node = walker.nextNode();
      if (node && count < MARK_LIMIT_PER_PAGE && performance.now() - chunkStart >= MARK_FRAME_BUDGET_MS) {
        scheduleMarkChunk(processChunk);
        return;
      }
    }

    if (count > 0 && pageEl.isConnected && gen === markPaintGeneration && pageMarkTokens.get(pageEl) === pageToken) {
      pageEl.appendChild(layer);
    }
  };

  scheduleMarkChunk(processChunk);
}

function paintAllMarks() {
  document.querySelectorAll('.page').forEach((pageEl) => {
    if (pageEl.querySelector('.textLayer')) paintMarks(pageEl);
  });
}

eventBus.on('textlayerrendered', (event) => {
  const pageEl = document.querySelector('.page[data-page-number="' + event.pageNumber + '"]');
  if (pageEl) paintMarks(pageEl);
});

window.nexoSetDictionaryMarks = (input) => {
  const words = input && Array.isArray(input.words) ? input.words : [];
  const style = input && (input.style === 'BOX' || input.style === 'UNDERLINE') ? input.style : 'OFF';
  dictionaryMarks = { style, words };
  const matcher = buildMarkMatcher(words);
  dictionaryMarkRegex = matcher.regex;
  dictionaryWordSet = matcher.wordSet;
  dictionaryHasNonWordEntry = matcher.hasNonWord;
  markPaintGeneration++;
  paintAllMarks();
};

window.nexoGoToPage = (n) => {
  const page = Math.trunc(Number(n));
  if (!viewer.pagesCount || !(page >= 1 && page <= viewer.pagesCount)) return;
  viewer.currentPageNumber = page;
};

const bookUrl = new URL('/book/current.pdf', location.origin).href;
pdfjsLib
  .getDocument(
    /** @type {any} */ ({
      url: bookUrl,
      isEvalSupported: false,
      enableHWA,
      disableAutoFetch: true,
      rangeChunkSize: 262144,
      cMapUrl: base + 'cmaps/',
      cMapPacked: true,
      standardFontDataUrl: base + 'standard_fonts/',
      wasmUrl: base + 'wasm/',
    }),
  )
  .promise.then((doc) => {
    performance.mark('nexo:document-loaded');
    loadedDoc = doc;
    viewer.setDocument(doc);
    linkService.setDocument(doc, null);
  })
  .catch((e) => post(errorMessage(e && e.message ? e.message : e)));

let timer = null;
document.addEventListener('selectionchange', () => {
  clearTimeout(timer);
  timer = setTimeout(reportSelection, 150);
});

function reportSelection() {
  const sel = window.getSelection();
  if (!sel || sel.rangeCount === 0 || sel.isCollapsed) {
    post(emptySelectionMessage());
    return;
  }
  const range = sel.getRangeAt(0);
  const text = sel.toString();
  if (!text.trim()) {
    post(emptySelectionMessage());
    return;
  }
  const startNode = range.startContainer instanceof Element ? range.startContainer : range.startContainer.parentElement;
  const pageEl = startNode && startNode.closest('.page');
  if (!(pageEl instanceof HTMLElement)) {
    post(emptySelectionMessage());
    return;
  }
  const pageNumber = parseInt(pageEl.dataset.pageNumber ?? '', 10);
  const scale = viewer.currentScale || 1;
  const pageRect = pageEl.getBoundingClientRect();
  const rects = pageRects(range.getClientRects(), pageRect, scale);
  const b = range.getBoundingClientRect();
  post(
    selectionMessage({
      pageNumber,
      text,
      rects,
      bounds: { left: b.left, top: b.top, right: b.right, bottom: b.bottom },
      pageSize: pageSizeOf(pageRect, scale),
      scale,
    }),
  );
}
