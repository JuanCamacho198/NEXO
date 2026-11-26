import * as pdfjsLib from './build/pdf.min.mjs';
import { EventBus, PDFLinkService, PDFViewer } from './web/pdf_viewer.mjs';

const bridge = window.nexoPdf;
const post = (obj) => {
  try {
    bridge.postMessage(JSON.stringify(obj));
  } catch (e) {}
};

window.addEventListener('error', (e) => post({ type: 'error', message: String(e.message) }));
window.addEventListener('unhandledrejection', (e) =>
  post({ type: 'error', message: String(e.reason && e.reason.message ? e.reason.message : e.reason) }),
);

const base = new URL('.', location.href).href;
pdfjsLib.GlobalWorkerOptions.workerSrc = base + 'build/pdf.worker.min.mjs';

const container = document.getElementById('container');
const eventBus = new EventBus();
const linkService = new PDFLinkService({ eventBus });
const viewer = new PDFViewer({
  container,
  viewer: document.getElementById('viewer'),
  eventBus,
  linkService,
  textLayerMode: 1,
  removePageBorders: true,
});
linkService.setViewer(viewer);

const ROUND_FN = /round\(down,\s*(.+?),\s*var\(--scale-round-[xy]\)\)/g;
const unwrapRound = (el) => {
  const s = el.getAttribute('style');
  if (s && s.includes('round(')) el.setAttribute('style', s.replace(ROUND_FN, 'calc($1)'));
};
new MutationObserver((records) => {
  for (const r of records) {
    if (r.type === 'attributes') unwrapRound(r.target);
    else r.addedNodes.forEach((n) => n.nodeType === 1 && (unwrapRound(n), n.querySelectorAll('[style*="round("]').forEach(unwrapRound)));
  }
}).observe(document.getElementById('viewer'), {
  subtree: true,
  childList: true,
  attributes: true,
  attributeFilter: ['style'],
});

const startPage = parseInt(new URLSearchParams(location.search).get('page'), 10) || 1;
let reporting = false;

const postPage = () =>
  post({ type: 'page', page: viewer.currentPageNumber, total: viewer.pagesCount });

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
const postViewport = () => {
  if (!viewer.pagesCount || !viewer.currentScale) return;
  const el = currentPageDiv();
  if (!el) return;
  const r = el.getBoundingClientRect();
  if (!(r.width > 0 && r.height > 0)) return;
  post({
    type: 'viewport',
    page: viewer.currentPageNumber,
    pageRect: { left: r.left, top: r.top, width: r.width, height: r.height },
    scale: viewer.currentScale,
  });
};

let viewportTimer = null;
const scheduleViewport = () => {
  if (viewportTimer !== null) return;
  viewportTimer = setTimeout(() => {
    viewportTimer = null;
    postViewport();
  }, VIEWPORT_THROTTLE_MS);
};

let loadedDoc = null;
let outlinePosted = false;

// One outline entry's destination as a 1-based page number, or null when there is
// nothing to jump to: a named destination the file does not define, an entry that
// points at a URL instead of a page, or a page reference that will not resolve.
const outlinePageOf = async (doc, dest) => {
  try {
    const explicit = typeof dest === 'string' ? await doc.getDestination(dest) : dest;
    if (!Array.isArray(explicit) || explicit.length === 0) return null;
    const ref = explicit[0];
    let pageIndex;
    if (Number.isInteger(ref)) pageIndex = ref;
    else if (ref && typeof ref === 'object') pageIndex = await doc.getPageIndex(ref);
    else return null;
    return Number.isInteger(pageIndex) && pageIndex >= 0 ? pageIndex + 1 : null;
  } catch (e) {
    return null;
  }
};

// Depth is the entry's own nesting level in the outline, not how many ancestors
// survived: a parent whose destination cannot be resolved is skipped alone and its
// children stay one level deeper than it was.
const collectOutline = async (doc, items, depth, out) => {
  for (const item of items) {
    const page = await outlinePageOf(doc, item.dest);
    if (page !== null) out.push({ title: typeof item.title === 'string' ? item.title : '', depth, page });
    if (Array.isArray(item.items) && item.items.length) {
      await collectOutline(doc, item.items, depth + 1, out);
    }
  }
};

// Once per document. An empty list is a real answer — Kotlin turns it into the
// "Page N" list — and a failed outline must still produce it instead of leaving the
// TOC on whatever the loader guessed.
const postOutline = async (doc) => {
  if (!doc || outlinePosted) return;
  outlinePosted = true;
  const items = [];
  try {
    const outline = await doc.getOutline();
    if (Array.isArray(outline)) await collectOutline(doc, outline, 0, items);
  } catch (e) {}
  post({ type: 'outline', items });
};

eventBus.on('pagesinit', () => {
  viewer.currentScaleValue = 'page-width';
  const target = Math.min(Math.max(startPage, 1), viewer.pagesCount);
  viewer.currentPageNumber = target;
  post({ type: 'loaded', numPages: viewer.pagesCount });
  // After `loaded`, never before: the page count in that message is what Kotlin
  // falls back to when the outline is missing or unusable.
  postOutline(loadedDoc);
  // The page divs exist but have no box yet at `pagesinit`; the first
  // `pagerendered` schedules the viewport that can actually be painted with.
  scheduleViewport();
  setTimeout(() => {
    reporting = true;
    post({ type: 'page', page: target, total: viewer.pagesCount });
    postViewport();
  }, 250);
});

let pageTimer = null;
eventBus.on('pagechanging', () => {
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

window.nexoGoToPage = (n) => {
  const page = Math.trunc(Number(n));
  if (!viewer.pagesCount || !(page >= 1 && page <= viewer.pagesCount)) return;
  viewer.currentPageNumber = page;
};

const bookUrl = new URL('/book/current.pdf', location.origin).href;
pdfjsLib
  .getDocument({
    url: bookUrl,
    isEvalSupported: false,
    enableScripting: false,
    cMapUrl: base + 'cmaps/',
    cMapPacked: true,
    standardFontDataUrl: base + 'standard_fonts/',
    wasmUrl: base + 'wasm/',
  })
  .promise.then((doc) => {
    loadedDoc = doc;
    viewer.setDocument(doc);
    linkService.setDocument(doc, null);
  })
  .catch((e) => post({ type: 'error', message: String(e && e.message ? e.message : e) }));

let timer = null;
document.addEventListener('selectionchange', () => {
  clearTimeout(timer);
  timer = setTimeout(reportSelection, 150);
});

function reportSelection() {
  const sel = window.getSelection();
  if (!sel || sel.rangeCount === 0 || sel.isCollapsed) {
    post({ type: 'selection', empty: true });
    return;
  }
  const range = sel.getRangeAt(0);
  const text = sel.toString();
  if (!text.trim()) {
    post({ type: 'selection', empty: true });
    return;
  }
  const startNode = range.startContainer.nodeType === 1 ? range.startContainer : range.startContainer.parentElement;
  const pageEl = startNode && startNode.closest('.page');
  if (!pageEl) {
    post({ type: 'selection', empty: true });
    return;
  }
  const pageNumber = parseInt(pageEl.dataset.pageNumber, 10);
  const scale = viewer.currentScale || 1;
  const pageRect = pageEl.getBoundingClientRect();
  const rects = Array.from(range.getClientRects())
    .filter((r) => r.width > 0 && r.height > 0)
    .map((r) => ({
      x: (r.left - pageRect.left) / scale,
      y: (r.top - pageRect.top) / scale,
      width: r.width / scale,
      height: r.height / scale,
    }));
  const b = range.getBoundingClientRect();
  post({
    type: 'selection',
    empty: false,
    pageNumber,
    text,
    rects,
    bounds: { left: b.left, top: b.top, right: b.right, bottom: b.bottom },
    pageSize: { width: pageRect.width / scale, height: pageRect.height / scale },
    scale,
  });
}
