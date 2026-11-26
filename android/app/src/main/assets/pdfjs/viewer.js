import * as pdfjsLib from './build/pdf.min.mjs';
import { EventBus, FindState, PDFFindController, PDFLinkService, PDFViewer } from './web/pdf_viewer.mjs';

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
const findController = new PDFFindController({ eventBus, linkService });
const viewer = new PDFViewer({
  container,
  viewer: document.getElementById('viewer'),
  eventBus,
  linkService,
  findController,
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
// Characters of prose kept either side of a hit: enough for the row to place the
// match in its sentence, short enough that 300 rows stay a list.
const SNIPPET_CONTEXT_CHARS = 48;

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

const excerpt = (text, start, length) => {
  if (!text) return '';
  const from = Math.max(0, start - SNIPPET_CONTEXT_CHARS);
  const to = Math.min(text.length, start + length + SNIPPET_CONTEXT_CHARS);
  const body = text.slice(from, to).replace(/\s+/g, ' ').trim();
  if (!body) return '';
  return (from > 0 ? '…' : '') + body + (to < text.length ? '…' : '');
};

// The rows, in page order then text order, capped. `pageIndex` is 0-based — the
// same index Kotlin stores as `pdfpage:N` — and `pageLabel` is left empty because
// the page label is the sheet's to translate, not the viewer's to write in
// English.
const collectRows = async () => {
  const matches = findController.pageMatches || [];
  const lengths = findController.pageMatchesLength || [];
  const items = [];
  for (let pageIndex = 0; pageIndex < matches.length && items.length < SEARCH_RESULT_LIMIT; pageIndex++) {
    const offsets = matches[pageIndex];
    if (!offsets || offsets.length === 0) continue;
    const text = await pageText(pageIndex);
    const pageLengths = lengths[pageIndex] || [];
    for (let i = 0; i < offsets.length && items.length < SEARCH_RESULT_LIMIT; i++) {
      items.push({ pageIndex, pageLabel: '', snippet: excerpt(text, offsets[i], pageLengths[i] || 0) });
    }
  }
  return items;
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
  const items = await collectRows();
  // A newer query (or a clear) started while the excerpts were being read.
  if (token !== buildToken || query !== searchQuery) return;
  // The document moved under the excerpts: post nothing rather than a list that
  // contradicts the count.
  if (matchedPageTotal() !== total) {
    settleSearchRows();
    return;
  }
  postedTotal = total;
  post({ type: 'searchResults', query, total, current: searchCounts.current, page: selectedPage(), pending: false, items });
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
  post({
    type: 'searchResults',
    query: searchQuery,
    total: pending ? 0 : searchCounts.total,
    current: pending ? 0 : searchCounts.current,
    page: pending ? 0 : selectedPage(),
    pending,
  });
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
