// @ts-check
//
// Outbound payloads for the PDF.js viewer.
//
// Every object here is the exact shape `PdfJsMessage.kt` parses, field for field:
// Kotlin reads these by hand, so a renamed or dropped field is a reader bug, not
// a refactor. Nothing in this module may touch `document`, `window` or the bridge.
//
// The return types come from `android/tools/viewer/types/nexo-bridge.d.ts`, the
// JS mirror of `PdfJsMessage.kt`; `bun run check` in `android/tools/viewer`
// fails the moment one of these builders stops matching what Kotlin parses.

/** @param {unknown} message @returns {NexoPdfErrorMessage} */
export const errorMessage = (message) => ({ type: 'error', message: String(message) });

/** @param {number} numPages @returns {NexoPdfLoadedMessage} */
export const loadedMessage = (numPages) => ({ type: 'loaded', numPages });

/** @param {number} page @param {number} total @returns {NexoPdfPageMessage} */
export const pageMessage = (page, total) => ({ type: 'page', page, total });

/**
 * @param {number} page 1-based, as PDF.js reports it
 * @param {NexoPdfPageRect} pageRect
 * @param {number} scale
 * @param {NexoPdfVisiblePage[]} [pages] every page intersecting the container
 * @returns {NexoPdfViewportMessage}
 */
export const viewportMessage = (page, pageRect, scale, pages = [{ page, pageRect }]) => ({
  type: 'viewport',
  page,
  pageRect,
  scale,
  pages,
});

/** @param {number} zoom whole percent relative to the current fit scale @returns {NexoPdfZoomMessage} */
export const zoomMessage = (zoom) => ({ type: 'zoom', zoom });

/** @returns {NexoPdfEmptySelectionMessage} */
export const emptySelectionMessage = () => ({ type: 'selection', empty: true });

// Page-relative, scale-1 CSS px: the page element's box is subtracted and the
// viewer's `currentScale` divided out, so the rect survives a zoom or a rotation.
// Zero-area client rects are dropped here; Kotlin drops the rest. An entry that
// carries no numeric size fails the same comparison and is dropped alone, so one
// malformed rect cannot cost the whole selection.
/**
 * @param {ArrayLike<{ left: number; top: number; width: number; height: number }>} clientRects
 * @param {{ left: number; top: number }} pageRect
 * @param {number} scale
 * @returns {NexoPdfRect[]}
 */
export const pageRects = (clientRects, pageRect, scale) =>
  Array.from(clientRects)
    .filter((r) => r.width > 0 && r.height > 0)
    .map((r) => ({
      x: (r.left - pageRect.left) / scale,
      y: (r.top - pageRect.top) / scale,
      width: r.width / scale,
      height: r.height / scale,
    }));

/**
 * @param {{ width: number; height: number }} pageRect
 * @param {number} scale
 * @returns {NexoPdfPageSize}
 */
export const pageSizeOf = (pageRect, scale) => ({ width: pageRect.width / scale, height: pageRect.height / scale });

/**
 * @param {{
 *   pageNumber: number,
 *   text: string,
 *   rects: NexoPdfRect[],
 *   bounds: NexoPdfBounds,
 *   pageSize: NexoPdfPageSize,
 *   scale: number,
 * }} selection
 * @returns {NexoPdfFilledSelectionMessage}
 */
export const selectionMessage = ({ pageNumber, text, rects, bounds, pageSize, scale }) => ({
  type: 'selection',
  empty: false,
  pageNumber,
  text,
  rects,
  bounds,
  pageSize,
  scale,
});

/** @param {NexoPdfOutlineItem[]} items @returns {NexoPdfOutlineMessage} */
export const outlineMessage = (items) => ({ type: 'outline', items });

// A count-only answer: `items` is absent on purpose, which Kotlin reads as "keep
// the rows you have". A pending answer carries zeros, because the controller's
// counts still belong to the previous query.
/**
 * @param {{ query: string, total: number, current: number, page: number, pending: boolean }} counts
 * @returns {NexoPdfSearchCountsMessage}
 */
export const searchCountsMessage = ({ query, total, current, page, pending }) => ({
  type: 'searchResults',
  query,
  total,
  current,
  page,
  pending,
});

/**
 * @param {{
 *   query: string,
 *   total: number,
 *   current: number,
 *   page: number,
 *   items: NexoPdfSearchRow[],
 * }} results
 * @returns {NexoPdfSearchRowsMessage}
 */
export const searchResultsMessage = ({ query, total, current, page, items }) => ({
  type: 'searchResults',
  query,
  total,
  current,
  page,
  pending: false,
  items,
});

// Characters of prose kept either side of a hit: enough for the row to place the
// match in its sentence, short enough that 300 rows stay a list.
export const SNIPPET_CONTEXT_CHARS = 48;

/** @param {string} text @param {number} start @param {number} length @returns {string} */
export const excerpt = (text, start, length) => {
  if (!text) return '';
  const from = Math.max(0, start - SNIPPET_CONTEXT_CHARS);
  const to = Math.min(text.length, start + length + SNIPPET_CONTEXT_CHARS);
  const body = text.slice(from, to).replace(/\s+/g, ' ').trim();
  if (!body) return '';
  return (from > 0 ? '…' : '') + body + (to < text.length ? '…' : '');
};

// `pageLabel` stays empty: the page label is the sheet's to translate, not the
// viewer's to write in English. `pageIndex` is 0-based, the same index Kotlin
// stores as `pdfpage:N`.
/** @param {number} pageIndex @param {string} snippet @returns {NexoPdfSearchRow} */
export const searchRow = (pageIndex, snippet) => ({ pageIndex, pageLabel: '', snippet });

// One row per hit, in page order then text order, capped. `textOf(pageIndex)`
// returns the page's text exactly as PDFFindController matched it, so its
// recorded offsets index straight into it.
/**
 * @param {{
 *   matches: ReadonlyArray<number[] | null>,
 *   pageLengths: ReadonlyArray<number[] | null>,
 *   textOf: (pageIndex: number) => Promise<string> | string,
 *   limit: number,
 * }} source
 * @returns {Promise<NexoPdfSearchRow[]>}
 */
export const collectRows = async ({ matches, pageLengths, textOf, limit }) => {
  const items = [];
  for (let pageIndex = 0; pageIndex < matches.length && items.length < limit; pageIndex++) {
    const offsets = matches[pageIndex];
    if (!offsets || offsets.length === 0) continue;
    const text = await textOf(pageIndex);
    const lengths = pageLengths[pageIndex] || [];
    for (let i = 0; i < offsets.length && items.length < limit; i++) {
      items.push(searchRow(pageIndex, excerpt(text, offsets[i], lengths[i] || 0)));
    }
  }
  return items;
};

// ── View settings ────────────────────────────────────────────────────────
// Pure parsing and arithmetic behind the viewer's initial view, `nexoApplyView`
// and the text fit. No DOM: viewer.js feeds in measurements.

export const ZOOM_MIN = 50;
export const ZOOM_MAX = 400;
export const ZOOM_DEFAULT = 100;
// Gap kept between the text block and the screen edge by the text fit.
export const TEXT_FIT_MARGIN_PX = 12;
// A page with less text than this (cover, blank, scan) says nothing about margins.
export const TEXT_FIT_MIN_CHARS = 200;

const FITS = ['text', 'width'];
const SCROLLS = ['vertical', 'page'];
const THEMES = ['light', 'sepia', 'dark', 'oled'];

/** @param {unknown} value @returns {number} */
export const clampZoom = (value) => {
  const zoom = Math.round(Number(value));
  if (!Number.isFinite(zoom)) return ZOOM_DEFAULT;
  return Math.min(ZOOM_MAX, Math.max(ZOOM_MIN, zoom));
};

// Keeps only the members that are valid, so a bad value falls back to the
// caller's current setting instead of poisoning it.
/** @param {unknown} view @returns {NexoViewSettings} */
export const sanitizeView = (view) => {
  /** @type {NexoViewSettings} */
  const out = {};
  if (!view || typeof view !== 'object') return out;
  const v = /** @type {Record<string, unknown>} */ (view);
  if (typeof v.fit === 'string' && FITS.includes(v.fit)) out.fit = /** @type {'text' | 'width'} */ (v.fit);
  if (typeof v.scroll === 'string' && SCROLLS.includes(v.scroll)) out.scroll = /** @type {'vertical' | 'page'} */ (v.scroll);
  if (typeof v.theme === 'string' && THEMES.includes(v.theme)) {
    out.theme = /** @type {'light' | 'sepia' | 'dark' | 'oled'} */ (v.theme);
  }
  if (v.zoom !== undefined && v.zoom !== null && Number.isFinite(Number(v.zoom))) out.zoom = clampZoom(v.zoom);
  return out;
};

/** @param {string} search a `location.search` string @returns {Required<NexoViewSettings>} */
export const parseViewParams = (search) => {
  const q = new URLSearchParams(search);
  const raw = { fit: q.get('fit'), zoom: q.get('zoom'), scroll: q.get('scroll'), theme: q.get('theme') };
  return { fit: 'text', zoom: ZOOM_DEFAULT, scroll: 'vertical', theme: 'light', ...sanitizeView(raw) };
};

// Horizontal extent of the text of one page, in the units `toViewport` returns.
// Items without a visible glyph are ignored, and so is any page below
// TEXT_FIT_MIN_CHARS.
/**
 * @param {ReadonlyArray<{ str: string, transform?: number[], width?: number }>} items
 * @param {(x: number, y: number) => number[]} toViewport PDF user space to viewport space
 * @returns {{ min: number, max: number } | null}
 */
export const textExtent = (items, toViewport) => {
  let min = Infinity;
  let max = -Infinity;
  let chars = 0;
  for (const item of items) {
    const glyphs = item.str ? item.str.replace(/\s+/g, '').length : 0;
    const width = item.width ?? 0;
    if (glyphs === 0 || !item.transform || !(width > 0)) continue;
    chars += glyphs;
    const [a, b, , , e, f] = item.transform;
    const norm = Math.hypot(a, b) || 1;
    const start = toViewport(e, f)[0];
    const end = toViewport(e + (a / norm) * width, f + (b / norm) * width)[0];
    min = Math.min(min, start, end);
    max = Math.max(max, start, end);
  }
  return chars >= TEXT_FIT_MIN_CHARS && max > min ? { min, max } : null;
};

/** @param {ReadonlyArray<{ min: number, max: number } | null>} extents @returns {{ min: number, max: number } | null} */
export const unionExtent = (extents) => {
  let union = null;
  for (const e of extents) {
    if (!e) continue;
    union = union ? { min: Math.min(union.min, e.min), max: Math.max(union.max, e.max) } : { ...e };
  }
  return union;
};

// The scale at which the text block, margin to margin, fills the container minus
// the gutter on both sides; never narrower than the width fit and never more than
// twice it. `extent` is at scale 1 and null (scanned book) means the width fit.
/**
 * @param {number} containerWidth
 * @param {number} widthFit
 * @param {{ min: number, max: number } | null} extent
 * @returns {number}
 */
export const textFitScale = (containerWidth, widthFit, extent) => {
  if (!extent) return widthFit;
  const scale = (containerWidth - 2 * TEXT_FIT_MARGIN_PX) / (extent.max - extent.min);
  if (!Number.isFinite(scale)) return widthFit;
  return Math.min(2 * widthFit, Math.max(widthFit, scale));
};
