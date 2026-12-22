/**
 * Parent-mounted runtime for EPUB chapter `about:srcdoc` iframes.
 *
 * Why this runs from the parent ES module instead of inline `<script>` tags:
 * Tauri's production CSP (`default-src 'self'`) blocks all inline scripts in
 * `about:srcdoc` iframes because Tauri only hashes inline scripts in
 * `index.html`. Because the chapter iframe is same-origin (`about:srcdoc`
 * without a restrictive sandbox), the parent has direct access to
 * `iframeEl.contentWindow` and `iframeEl.contentDocument` and can mount every
 * bridge/overlay/selection handler directly on `iframe.onload` — with zero
 * inline `<script>` tags and zero CSP weakening.
 */
import { createCfiBridge, type CfiBridgeInstance } from './cfiBridge';
import { isInlineColumnLayout } from './readerPagination';
import { MAX_QUOTE_LENGTH } from '$lib/shared/dictionary/dictionaryKey';
import {
  DICTIONARY_MARK_BASE_CSS,
  DICTIONARY_MARK_BOX_CSS,
  DICTIONARY_MARK_UNDERLINE_CSS,
} from '$lib/shared/dictionary/dictionaryMarkStyle';
import { MAX_DICTIONARY_MARKS } from '$lib/shared/dictionary/dictionaryWordMatcher';
import { logger } from '$lib/shared/logger/Logger';

export interface EpubChapterRuntimeOptions {
  spineHrefs: string[];
  chapterHref: string;
  chapterIndex: number;
  chapterTitle: string | null;
}

type HighlightCtor = new (...ranges: Range[]) => {
  add(range: Range): void;
};

type CssHighlightsRegistry = {
  get(name: string): unknown;
  set(name: string, value: unknown): void;
  clear(): void;
};

export interface ChapterHighlightInput {
  id: string;
  color: string;
  pageNumber: number;
  cfi?: string | null;
  text?: string | null;
}

export interface ChapterHighlightOverlayApi {
  render(
    highlights: ChapterHighlightInput[],
    chapterHref: string,
    currentChapterIndex: number,
  ): void;
  hitTest(x: number, y: number): { id: string; color: string; text: string } | null;
  anchorRect(
    id: string,
    x: number,
    y: number,
  ): { left: number; right: number; top: number; bottom: number } | null;
  rangeOverlapsHighlight(range: Range | null | undefined): boolean;
  isReady(): boolean;
}

export interface ChapterDictionaryMarksApi {
  render(next: { source: string | null; flags?: string; mode: string } | null): void;
}

export interface ChapterQuoteApi {
  extract(
    range: Range | null | undefined,
    doc: Document | null | undefined,
  ): { quote: string | null };
}

export type ChapterFrameWindow = Window & {
  __cfiBridge?: Pick<
    CfiBridgeInstance,
    'rangeToCFI' | 'cfiToRange' | 'getChapterBaseCFI' | 'setSpine'
  >;
  __epubQuote?: ChapterQuoteApi;
  __epubHighlightOverlay?: ChapterHighlightOverlayApi;
  __epubDictionaryMarks?: ChapterDictionaryMarksApi;
  CSS?: { highlights?: CssHighlightsRegistry };
  Highlight?: HighlightCtor;
  Range?: typeof Range;
  NodeFilter?: typeof NodeFilter;
  ResizeObserver?: typeof ResizeObserver;
  performance?: Performance;
};

function postToParent(win: Window, payload: Record<string, unknown>): void {
  try {
    const target = win.parent ?? window;
    target.postMessage(payload, '*');
  } catch {
    // Ignore torn-down window
  }
}

// ─── 1. Error forwarding ───────────────────────────────────────
export function attachIframeErrorForwarding(win: ChapterFrameWindow): () => void {
  const prevOnError = win.onerror;
  win.onerror = (msg, url, line, col) => {
    postToParent(win, {
      type: 'epub-srcdoc-error',
      kind: 'js',
      msg: String(msg),
      line: line ?? 0,
      col: col ?? 0,
      url: String(url ?? ''),
    });
    return false;
  };

  const onRejection = (e: PromiseRejectionEvent): void => {
    const reason = e.reason as { message?: unknown } | unknown;
    const m =
      reason && typeof reason === 'object' && 'message' in reason && reason.message
        ? String(reason.message)
        : String(reason);
    postToParent(win, {
      type: 'epub-srcdoc-error',
      kind: 'rejection',
      msg: m,
      line: 0,
      col: 0,
      url: win.location?.href ?? 'about:srcdoc',
    });
  };
  win.addEventListener('unhandledrejection', onRejection);

  return () => {
    win.onerror = prevOnError;
    win.removeEventListener('unhandledrejection', onRejection);
  };
}

// ─── 2. CFI bridge ─────────────────────────────────────────────
export function mountCfiBridgeOnWindow(win: ChapterFrameWindow, spineHrefs: string[]): void {
  const bridge = createCfiBridge(spineHrefs);
  win.__cfiBridge = {
    rangeToCFI: bridge.rangeToCFI,
    cfiToRange: bridge.cfiToRange,
    getChapterBaseCFI: bridge.getChapterBaseCFI,
    setSpine: bridge.setSpine,
  };
}

// ─── 3. Paragraph quote extractor ──────────────────────────────
const BLOCK_DISPLAYS: Record<string, 1> = {
  block: 1,
  'list-item': 1,
  'table-cell': 1,
};

function displayOf(doc: Document, el: Element): string {
  const view = doc.defaultView;
  if (!view || typeof view.getComputedStyle !== 'function') return '';
  try {
    return view.getComputedStyle(el).display || '';
  } catch {
    return '';
  }
}

function nearestBlock(doc: Document, start: Node | null): Element | null {
  const body = doc.body;
  let node: Node | null = start;
  while (node && node !== body) {
    if (node.nodeType === 1 && BLOCK_DISPLAYS[displayOf(doc, node as Element)]) {
      return node as Element;
    }
    node = node.parentNode;
  }
  return null;
}

export function mountQuoteExtractorOnWindow(win: ChapterFrameWindow): void {
  win.__epubQuote = {
    extract(range, doc) {
      try {
        if (!range || !doc || !doc.body) return { quote: null };
        const startContainer = range.startContainer || null;
        const fromCommonAncestor = nearestBlock(
          doc,
          range.commonAncestorContainer || startContainer,
        );
        const fromStart = nearestBlock(doc, startContainer);

        let block = fromCommonAncestor;
        if (
          fromStart &&
          fromStart !== fromCommonAncestor &&
          !fromStart.contains(range.endContainer)
        ) {
          block = fromStart;
        }
        if (!block) return { quote: null };
        let quote = String(block.textContent ?? '')
          .replace(/\s+/g, ' ')
          .trim();
        if (quote.length > MAX_QUOTE_LENGTH) {
          quote = `${quote.slice(0, MAX_QUOTE_LENGTH)}\u2026`;
        }
        return { quote };
      } catch {
        return { quote: null };
      }
    },
  };
}

// ─── 4. Highlight overlay ──────────────────────────────────────
const CANONICAL_COLORS = [
  { label: 'yellow', hex: '#FACC15', r: 250, g: 204, b: 21 },
  { label: 'green', hex: '#4ADE80', r: 74, g: 222, b: 128 },
  { label: 'blue', hex: '#3B82F6', r: 59, g: 130, b: 246 },
  { label: 'orange', hex: '#F97316', r: 249, g: 115, b: 22 },
  { label: 'red', hex: '#EF4444', r: 239, g: 68, b: 68 },
] as const;

type MappedColor =
  | { status: 'invalid' }
  | {
      status: 'canonical' | 'unknown';
      label: string;
      hex: string;
      rgb: { r: number; g: number; b: number };
    };

function parseHex(hex: unknown): { r: number; g: number; b: number } | null {
  if (typeof hex !== 'string') return null;
  const h = hex.charAt(0) === '#' ? hex.slice(1) : hex;
  if (h.length !== 6) return null;
  const r = Number.parseInt(h.slice(0, 2), 16);
  const g = Number.parseInt(h.slice(2, 4), 16);
  const b = Number.parseInt(h.slice(4, 6), 16);
  if (!Number.isFinite(r) || !Number.isFinite(g) || !Number.isFinite(b)) return null;
  return { r, g, b };
}

function mapHighlightColor(hex: unknown): MappedColor {
  const rgb = parseHex(hex);
  if (!rgb) return { status: 'invalid' };
  let best: (typeof CANONICAL_COLORS)[number] = CANONICAL_COLORS[0];
  let bestDist = Infinity;
  for (const c of CANONICAL_COLORS) {
    const dr = rgb.r - c.r;
    const dg = rgb.g - c.g;
    const db = rgb.b - c.b;
    const dist = dr * dr + dg * dg + db * db;
    if (dist < bestDist) {
      bestDist = dist;
      best = c;
    }
  }
  const isCanonical = String(hex).toLowerCase() === best.hex.toLowerCase();
  return {
    status: isCanonical ? 'canonical' : 'unknown',
    label: best.label,
    hex: best.hex,
    rgb: { r: best.r, g: best.g, b: best.b },
  };
}

function pointInRangeInclusive(range: Range, container: Node, offset: number): boolean {
  const cmp = range.comparePoint(container, offset);
  if (cmp < 0) return false;
  if (cmp === 0) return true;
  return container === range.endContainer && offset === range.endOffset;
}

interface TextNodeSlice {
  node: Text;
  start: number;
  len: number;
}

interface ChapterTextIndex {
  full: string;
  nodes: TextNodeSlice[];
  normalized: string;
  map: number[];
}

function locateTextNode(
  nodes: TextNodeSlice[],
  offset: number,
): { node: Text; offset: number } | null {
  if (nodes.length === 0 || offset < nodes[0]!.start) return null;
  let lo = 0;
  let hi = nodes.length - 1;
  let found = 0;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    if (nodes[mid]!.start <= offset) {
      found = mid;
      lo = mid + 1;
    } else {
      hi = mid - 1;
    }
  }
  const slice = nodes[found]!;
  let local = offset - slice.start;
  if (local > slice.len) local = slice.len;
  return { node: slice.node, offset: local };
}

function normalizeForMatch(str: string): string {
  if (!str) return '';
  let s = String(str);
  s = s.replace(/\uFFFD/g, '');
  try {
    s = s.normalize('NFD').replace(/[\u0300-\u036f]/g, '');
  } catch {
    // ignore
  }
  s = s.toLowerCase();
  s = s.replace(
    /[\u00A1!\u00BF?"\u201C\u201D\u2018\u2019'.,;:()[\]{}<>\u00AB\u00BB\u2014\u2013-]/g,
    ' ',
  );
  s = s.replace(/[^a-z0-9\s]/g, ' ');
  s = s.replace(/\s+/g, ' ').trim();
  return s;
}

function buildNormalizedWithMap(text: string): { normalized: string; map: number[] } {
  let norm = '';
  const map: number[] = [];
  for (let i = 0; i < text.length; i++) {
    const ch = text.charAt(i);
    if (ch === '\uFFFD') {
      norm += '?';
      map.push(i);
      continue;
    }
    let chunk: string;
    try {
      chunk = ch.normalize('NFD').replace(/[\u0300-\u036f]/g, '');
    } catch {
      chunk = ch;
    }
    chunk = chunk.toLowerCase();
    for (let ci = 0; ci < chunk.length; ci++) {
      let c = chunk.charAt(ci);
      if (
        /[\u00A1!\u00BF?"\u201C\u201D\u2018\u2019'.,;:()[\]{}<>\u00AB\u00BB\u2014\u2013-]/.test(
          c,
        ) ||
        /[^a-z0-9\s]/.test(c)
      ) {
        c = ' ';
      }
      if (/\s/.test(c)) {
        if (norm.length === 0 || norm.charAt(norm.length - 1) !== ' ') {
          norm += ' ';
          map.push(i);
        }
      } else if (/[a-z0-9]/.test(c) || c.trim()) {
        norm += c;
        map.push(i);
      }
    }
  }
  norm = norm.replace(/\s+/g, ' ').trim();
  while (map.length > norm.length) map.pop();
  return { normalized: norm, map };
}

function buildChapterTextIndex(
  doc: Document,
  nodeFilter: typeof NodeFilter,
): ChapterTextIndex | null {
  const root = doc.body || doc.documentElement;
  if (!root) return null;
  const walker = doc.createTreeWalker(root, nodeFilter.SHOW_TEXT, {
    acceptNode(n) {
      const parent = n.parentNode;
      if (parent && (parent.nodeName === 'SCRIPT' || parent.nodeName === 'STYLE')) {
        return nodeFilter.FILTER_REJECT;
      }
      if (!n.nodeValue || !n.nodeValue.trim()) return nodeFilter.FILTER_REJECT;
      return nodeFilter.FILTER_ACCEPT;
    },
  });
  let full = '';
  const nodes: TextNodeSlice[] = [];
  let node = walker.nextNode();
  while (node) {
    const val = node.nodeValue ?? '';
    nodes.push({ node: node as Text, start: full.length, len: val.length });
    full += val;
    node = walker.nextNode();
  }
  if (!nodes.length) return null;
  const built = buildNormalizedWithMap(full);
  return { full, nodes, normalized: built.normalized, map: built.map };
}

function indexOfWithWildcard(haystack: string, needle: string): number {
  if (!haystack || !needle || needle.length > haystack.length) return -1;
  if (!haystack.includes('?')) return -1;
  const hLen = haystack.length;
  const nLen = needle.length;
  for (let hi = 0; hi <= hLen - nLen; hi++) {
    let ok = true;
    for (let nj = 0; nj < nLen; nj++) {
      const hc = haystack.charAt(hi + nj);
      const nc = needle.charAt(nj);
      if (hc !== nc && hc !== '?') {
        ok = false;
        break;
      }
    }
    if (ok) return hi;
  }
  return -1;
}

function findTextRange(
  doc: Document,
  index: ChapterTextIndex | null,
  needle: string,
): Range | null {
  try {
    if (!index) return null;
    const raw = String(needle || '');
    const target = raw.replace(/\s+/g, ' ').trim();
    if (target.length < 3) return null;
    const { full, nodes, normalized: normalizedFull, map: normMap } = index;
    const normTarget = normalizeForMatch(target);
    if (!normTarget || normTarget.length < 3) return null;

    const rangeFromNorm = (idx: number, len: number): Range | null => {
      if (idx < 0 || idx >= normMap.length) return null;
      const origStart = normMap[idx]!;
      const lastIdx = idx + len - 1;
      let origEnd = lastIdx < normMap.length ? normMap[lastIdx]! + 1 : full.length;
      try {
        const rawTrim = target.trim();
        let ext = 0;
        while (origEnd + ext < full.length && ext < 3) {
          const ch = full.charAt(origEnd + ext);
          if (/[.,;:!?)"'\u00BB\u00AB]/.test(ch) && rawTrim.indexOf(ch) !== -1) {
            ext++;
          } else {
            break;
          }
        }
        if (ext > 0) origEnd += ext;
      } catch {
        // ignore
      }
      const s = locateTextNode(nodes, origStart);
      const e = locateTextNode(nodes, origEnd);
      if (s && e) {
        const r = doc.createRange();
        r.setStart(s.node, s.offset);
        r.setEnd(e.node, e.offset);
        if (!r.collapsed) return r;
      }
      return null;
    };

    let idx = normalizedFull.indexOf(normTarget);
    if (idx === -1) idx = indexOfWithWildcard(normalizedFull, normTarget);
    if (idx !== -1) {
      const r0 = rangeFromNorm(idx, normTarget.length);
      if (r0) return r0;
    }

    try {
      const words = target.split(/\s+/);
      const parts = words.map((w) => w.replace(/[.*+?^$()[\]{\\]/g, '\\$&'));
      const re = new RegExp(parts.join('\\s+'));
      const m = re.exec(full);
      if (m) {
        const sR = locateTextNode(nodes, m.index);
        const eR = locateTextNode(nodes, m.index + m[0].length);
        if (sR && eR) {
          const rR = doc.createRange();
          rR.setStart(sR.node, sR.offset);
          rR.setEnd(eR.node, eR.offset);
          if (!rR.collapsed) return rR;
        }
      }
    } catch {
      // ignore
    }

    if (normTarget.length > 30) {
      const candidates: string[] = [];
      for (const cutLen of [80, 60, 40, 30]) {
        if (normTarget.length > cutLen) {
          let sub = normTarget.slice(0, cutLen);
          const lastSpace = sub.lastIndexOf(' ');
          if (lastSpace > 20) sub = sub.slice(0, lastSpace);
          sub = sub.trim();
          if (sub.length >= 10) candidates.push(sub);
        }
      }
      const wds = normTarget.split(/\s+/);
      if (wds.length > 6) candidates.push(wds.slice(0, 6).join(' '));
      const seen = new Set<string>();
      for (const cand of candidates) {
        if (seen.has(cand)) continue;
        seen.add(cand);
        let candIdx = normalizedFull.indexOf(cand);
        if (candIdx === -1) candIdx = indexOfWithWildcard(normalizedFull, cand);
        if (candIdx !== -1) {
          if (candIdx + normTarget.length <= normalizedFull.length) {
            const ext = rangeFromNorm(candIdx, normTarget.length);
            if (ext) return ext;
          }
          const shortR = rangeFromNorm(candIdx, cand.length);
          if (shortR) return shortR;
        }
      }
    }
    return null;
  } catch {
    return null;
  }
}

export function mountHighlightOverlayOnWindow(win: ChapterFrameWindow, doc: Document): () => void {
  const cssHighlights = win.CSS?.highlights ?? null;
  const HighlightClass = win.Highlight ?? null;
  const hasCssHighlights = !!cssHighlights && typeof HighlightClass === 'function';
  if (!hasCssHighlights) {
    logger.warn(
      'epub-hl: CSS Custom Highlight API (CSS.highlights) is not supported; highlights will not render',
      {},
      'reader',
    );
  }

  const rangeEndToStart = win.Range?.END_TO_START ?? Range.END_TO_START;
  const nodeFilter = win.NodeFilter ?? NodeFilter;
  const RANGE_CAP = 5000;
  const ANCHOR_MAX_HEIGHT = 96;

  let registered: Array<{ id: string; range: Range; color: string; text: string }> = [];

  function postFailure(id: string, reason: string, pageNumber: number): void {
    postToParent(win, {
      type: 'epub-hl-failed',
      id,
      reason,
      pageNumber,
    });
  }

  function postPlaced(id: string, pageNumber: number): void {
    postToParent(win, {
      type: 'epub-hl-placed',
      id,
      pageNumber,
    });
  }

  function hitTest(x: number, y: number): { id: string; color: string; text: string } | null {
    if (!hasCssHighlights || registered.length === 0) return null;
    if (typeof doc.caretRangeFromPoint !== 'function') return null;
    const caret = doc.caretRangeFromPoint(x, y);
    if (!caret) return null;
    const container = caret.startContainer;
    const offset = caret.startOffset;
    for (const entry of registered) {
      if (pointInRangeInclusive(entry.range, container, offset)) {
        return { id: entry.id, color: entry.color, text: entry.text };
      }
    }
    return null;
  }

  function anchorRect(
    id: string,
    _x: number,
    y: number,
  ): { left: number; right: number; top: number; bottom: number } | null {
    for (const entry of registered) {
      if (entry.id !== id) continue;
      const box = entry.range.getBoundingClientRect();
      if (box.height <= ANCHOR_MAX_HEIGHT) {
        return { left: box.left, right: box.right, top: box.top, bottom: box.bottom };
      }
      const rects = entry.range.getClientRects();
      let best: DOMRect | null = null;
      let bestDistance = Infinity;
      for (let r = 0; r < rects.length; r++) {
        const rect = rects[r]!;
        if (rect.width === 0 || rect.height === 0) continue;
        const distance = y < rect.top ? rect.top - y : y > rect.bottom ? y - rect.bottom : 0;
        if (distance < bestDistance) {
          best = rect;
          bestDistance = distance;
        }
      }
      if (best) return { left: best.left, right: best.right, top: best.top, bottom: best.bottom };
      return { left: box.left, right: box.right, top: box.top, bottom: box.bottom };
    }
    return null;
  }

  function rangeOverlapsHighlight(range: Range | null | undefined): boolean {
    if (!hasCssHighlights || !range || range.collapsed) return false;
    for (const entry of registered) {
      const r = entry.range;
      const rEndsBeforeSel = r.compareBoundaryPoints(rangeEndToStart, range) < 0;
      const selEndsBeforeR = range.compareBoundaryPoints(rangeEndToStart, r) < 0;
      if (!rEndsBeforeSel && !selEndsBeforeR) return true;
    }
    return false;
  }

  function render(
    highlights: ChapterHighlightInput[],
    chapterHref: string,
    currentChapterIndex: number,
  ): void {
    if (!Array.isArray(highlights) || !chapterHref) return;
    if (!hasCssHighlights || !cssHighlights || !HighlightClass) return;

    const byColor: Record<string, Range[]> = Object.create(null);
    const sideTable: Array<{ id: string; range: Range; color: string; text: string }> = [];
    let rangeCount = 0;

    let textIndex: ChapterTextIndex | null = null;
    let textIndexBuilt = false;
    const chapterTextIndex = (): ChapterTextIndex | null => {
      if (!textIndexBuilt) {
        textIndexBuilt = true;
        textIndex = buildChapterTextIndex(doc, nodeFilter);
      }
      return textIndex;
    };

    const mayPlaceByText = (hlObj: ChapterHighlightInput): boolean => {
      const loc = typeof hlObj.cfi === 'string' ? hlObj.cfi : '';
      if (loc.indexOf('epubcfi(') === 0) return false;
      if (loc.indexOf('readium:') === 0) {
        let own = loc.slice(8).split('#')[0] ?? '';
        let here = String(chapterHref).split('#')[0] ?? '';
        try {
          own = decodeURIComponent(own);
          here = decodeURIComponent(here);
        } catch {
          // ignore
        }
        own = own.toLowerCase();
        here = here.toLowerCase();
        while (own.charAt(0) === '/') own = own.slice(1);
        while (here.charAt(0) === '/') here = here.slice(1);
        if (!own || !here) return false;
        const tail = own.length > here.length ? own.slice(-here.length) : own;
        return own === here || here.slice(-tail.length) === tail;
      }
      return true;
    };

    const tryPlaceByText = (hlObj: ChapterHighlightInput): Range | null => {
      if (typeof hlObj.text !== 'string' || !hlObj.text) return null;
      const textRange = findTextRange(doc, chapterTextIndex(), hlObj.text);
      if (textRange && !textRange.collapsed) {
        postPlaced(hlObj.id, currentChapterIndex);
        return textRange;
      }
      return null;
    };

    for (const hl of highlights) {
      let range: Range | null = null;
      if (!hl || hl.pageNumber !== currentChapterIndex) {
        range = hl && mayPlaceByText(hl) ? tryPlaceByText(hl) : null;
        if (!range) continue;
      } else {
        if (hl.cfi) {
          try {
            if (win.__cfiBridge && typeof win.__cfiBridge.cfiToRange === 'function') {
              range = win.__cfiBridge.cfiToRange(hl.cfi, chapterHref, doc);
            }
          } catch {
            range = null;
          }
        }
        if (!range) {
          range = tryPlaceByText(hl);
        }
        if (!range) {
          if (!hl.cfi) continue;
          postFailure(hl.id, 'cfi-unresolved', currentChapterIndex);
          continue;
        }
      }
      if (range.collapsed) continue;

      const mapped = mapHighlightColor(hl.color);
      if (mapped.status === 'invalid') {
        postFailure(hl.id, 'invalid-color', currentChapterIndex);
        continue;
      }
      if (mapped.status === 'unknown') {
        postFailure(hl.id, 'unknown-color', currentChapterIndex);
      }
      let list = byColor[mapped.label];
      if (!list) list = byColor[mapped.label] = [];
      list.push(range);
      rangeCount++;
      sideTable.push({
        id: hl.id,
        range,
        color: mapped.hex,
        text: (range.toString() || '').trim(),
      });
    }

    if (rangeCount > RANGE_CAP) {
      logger.warn(
        'epub-hl: highlight range cap exceeded',
        { rangeCount, cap: RANGE_CAP },
        'reader',
      );
    }

    try {
      const keepSearch = cssHighlights.get('nexo-search');
      const keepSearchActive = cssHighlights.get('nexo-search-active');
      const keepTtsActive = cssHighlights.get('nexo-tts-active');
      cssHighlights.clear();
      if (keepSearch) cssHighlights.set('nexo-search', keepSearch);
      if (keepSearchActive) cssHighlights.set('nexo-search-active', keepSearchActive);
      if (keepTtsActive) cssHighlights.set('nexo-tts-active', keepTtsActive);
      for (const label of Object.keys(byColor)) {
        const ranges = byColor[label]!;
        const hlObj = new HighlightClass();
        for (const r of ranges) hlObj.add(r);
        cssHighlights.set(`epub-hl-${label}`, hlObj);
      }
    } catch (e) {
      logger.warn(
        'epub-hl: failed to register highlights',
        { error: e instanceof Error ? e.message : String(e) },
        'reader',
      );
    }
    registered = sideTable;
    if (registered.length === 0 && doc.body && doc.body.style.cursor === 'pointer') {
      doc.body.style.cursor = '';
    }
  }

  function isReady(): boolean {
    return (
      hasCssHighlights && !!(win.__cfiBridge && typeof win.__cfiBridge.cfiToRange === 'function')
    );
  }

  win.__epubHighlightOverlay = {
    render,
    hitTest,
    anchorRect,
    rangeOverlapsHighlight,
    isReady,
  };

  let cursorRaf = 0;
  const raf =
    typeof win.requestAnimationFrame === 'function'
      ? (cb: FrameRequestCallback) => win.requestAnimationFrame(cb)
      : (cb: FrameRequestCallback) => requestAnimationFrame(cb);
  const cancelRaf =
    typeof win.cancelAnimationFrame === 'function'
      ? (id: number) => win.cancelAnimationFrame(id)
      : (id: number) => cancelAnimationFrame(id);

  const onMouseMove = (ev: MouseEvent): void => {
    if (!hasCssHighlights || registered.length === 0) return;
    if (cursorRaf) return;
    cursorRaf = raf(() => {
      cursorRaf = 0;
      try {
        const over = hitTest(ev.clientX, ev.clientY);
        const want = over ? 'pointer' : '';
        if (doc.body && doc.body.style.cursor !== want) doc.body.style.cursor = want;
      } catch {
        // ignore
      }
    });
  };
  doc.addEventListener('mousemove', onMouseMove, true);

  return () => {
    if (cursorRaf) {
      cancelRaf(cursorRaf);
      cursorRaf = 0;
    }
    doc.removeEventListener('mousemove', onMouseMove, true);
  };
}

// ─── 5. Dictionary marks ───────────────────────────────────────
export function mountDictionaryMarksOnWindow(win: ChapterFrameWindow, doc: Document): () => void {
  const LAYER_ID = '__nexo-dictionary-marks';
  const MODE_CSS: Record<string, string> = {
    box: DICTIONARY_MARK_BOX_CSS,
    underline: DICTIONARY_MARK_UNDERLINE_CSS,
  };
  const SKIP_TAGS: Record<string, 1> = { SCRIPT: 1, STYLE: 1, NOSCRIPT: 1, TEXTAREA: 1 };
  const nodeFilter = win.NodeFilter ?? NodeFilter;

  let current: { source: string | null; flags?: string; mode: string } | null = null;
  let frame = 0;
  let disposed = false;

  const raf =
    typeof win.requestAnimationFrame === 'function'
      ? (cb: FrameRequestCallback) => win.requestAnimationFrame(cb)
      : (cb: FrameRequestCallback) => requestAnimationFrame(cb);
  const cancelRaf =
    typeof win.cancelAnimationFrame === 'function'
      ? (id: number) => win.cancelAnimationFrame(id)
      : (id: number) => cancelAnimationFrame(id);

  function clear(): void {
    const layer = doc.getElementById(LAYER_ID);
    if (layer) layer.remove();
  }

  function paint(): void {
    frame = 0;
    if (disposed) return;
    clear();
    if (!current || !current.source || !MODE_CSS[current.mode] || !doc.body) return;
    let regex: RegExp;
    try {
      regex = new RegExp(current.source, current.flags || 'giu');
    } catch {
      return;
    }

    const offsetX = win.pageXOffset || 0;
    const offsetY = win.pageYOffset || 0;
    const inflate = current.mode === 'box' ? 1 : 0;
    const layer = doc.createElement('div');
    layer.id = LAYER_ID;
    layer.setAttribute('aria-hidden', 'true');
    layer.style.cssText = 'position:absolute;top:0;left:0;width:0;height:0;pointer-events:none;';
    let count = 0;

    const walker = doc.createTreeWalker(doc.body, nodeFilter.SHOW_TEXT);
    let node: Node | null;
    while (count < MAX_DICTIONARY_MARKS && (node = walker.nextNode())) {
      const parent = node.parentElement;
      if (!parent || SKIP_TAGS[parent.tagName]) continue;
      const text = node.nodeValue;
      if (!text) continue;
      regex.lastIndex = 0;
      let match: RegExpExecArray | null;
      while (count < MAX_DICTIONARY_MARKS && (match = regex.exec(text)) !== null) {
        if (match[0].length === 0) {
          regex.lastIndex++;
          continue;
        }
        const range = doc.createRange();
        range.setStart(node, match.index);
        range.setEnd(node, match.index + match[0].length);
        const rects = range.getClientRects();
        for (let i = 0; i < rects.length; i++) {
          const r = rects[i]!;
          if (r.width <= 0 || r.height <= 0) continue;
          const mark = doc.createElement('div');
          mark.style.cssText =
            DICTIONARY_MARK_BASE_CSS +
            MODE_CSS[current.mode]! +
            `left:${r.left + offsetX - inflate}px;` +
            `top:${r.top + offsetY}px;` +
            `width:${r.width + inflate * 2}px;` +
            `height:${r.height}px;`;
          layer.appendChild(mark);
        }
        count++;
      }
    }
    if (layer.firstChild) doc.documentElement.appendChild(layer);
  }

  function schedule(): void {
    if (disposed || frame) return;
    frame = raf(paint);
  }

  win.__epubDictionaryMarks = {
    render(next) {
      current = next || null;
      schedule();
    },
  };

  win.addEventListener('resize', schedule);
  let observer: ResizeObserver | null = null;
  const ResizeObserverCtor =
    win.ResizeObserver ?? (typeof ResizeObserver !== 'undefined' ? ResizeObserver : null);
  if (ResizeObserverCtor && doc.body) {
    observer = new ResizeObserverCtor(schedule);
    observer.observe(doc.body);
  }
  if (doc.fonts?.ready) {
    void doc.fonts.ready.then(schedule);
  }

  return () => {
    disposed = true;
    if (frame) {
      cancelRaf(frame);
      frame = 0;
    }
    win.removeEventListener('resize', schedule);
    observer?.disconnect();
  };
}

// ─── 6. Resize notifier ────────────────────────────────────────
export function attachResizeNotifier(win: ChapterFrameWindow, doc: Document): () => void {
  let rafId = 0;
  let disposed = false;
  const raf =
    typeof win.requestAnimationFrame === 'function'
      ? (cb: FrameRequestCallback) => win.requestAnimationFrame(cb)
      : typeof requestAnimationFrame === 'function'
        ? (cb: FrameRequestCallback) => requestAnimationFrame(cb)
        : null;
  const cancelRaf =
    typeof win.cancelAnimationFrame === 'function'
      ? (id: number) => win.cancelAnimationFrame(id)
      : typeof cancelAnimationFrame === 'function'
        ? (id: number) => cancelAnimationFrame(id)
        : null;

  const emit = (): void => {
    rafId = 0;
    if (disposed || isInlineColumnLayout(doc)) return;
    postToParent(win, { type: 'epub-resize' });
  };

  const notifyResize = (): void => {
    if (disposed || isInlineColumnLayout(doc)) return;
    if (!raf) {
      emit();
      return;
    }
    if (rafId) return;
    rafId = raf(emit);
  };

  if (!isInlineColumnLayout(doc)) {
    postToParent(win, { type: 'epub-resize' });
  }

  let observer: ResizeObserver | null = null;
  const ResizeObserverCtor =
    win.ResizeObserver ?? (typeof ResizeObserver !== 'undefined' ? ResizeObserver : null);
  if (ResizeObserverCtor && doc.body) {
    observer = new ResizeObserverCtor(notifyResize);
    observer.observe(doc.body);
  }
  return () => {
    disposed = true;
    if (rafId && cancelRaf) {
      cancelRaf(rafId);
      rafId = 0;
    }
    observer?.disconnect();
  };
}

// ─── 7. Selection & pagination key routing ─────────────────────
export function attachChapterSelectionAndKeys(
  win: ChapterFrameWindow,
  doc: Document,
  opts: {
    chapterHref: string;
    chapterIndex: number;
    chapterTitle: string | null;
  },
): () => void {
  let timer: ReturnType<typeof setTimeout> | null = null;
  let mouseupDebounceTimer: ReturnType<typeof setTimeout> | null = null;
  let dragIdleTimer: ReturnType<typeof setTimeout> | null = null;
  let scrollDismissTimer: ReturnType<typeof setTimeout> | null = null;
  let dragState: 'idle' | 'dragging' | 'settled' = 'idle';
  const DRAG_IDLE_MS = 1500;
  const SELF_COLLAPSE_MS = 400;
  let selfCollapseUntil = 0;

  const CHAPTER_HREF = opts.chapterHref;
  const CHAPTER_INDEX = opts.chapterIndex;
  const CHAPTER_TITLE = opts.chapterTitle ?? null;

  function nowMs(): number {
    return typeof win.performance !== 'undefined' && typeof win.performance.now === 'function'
      ? win.performance.now()
      : Date.now();
  }

  function suppressOwnCollapse(ms: number): void {
    selfCollapseUntil = nowMs() + ms;
  }

  function ownCollapsePending(): boolean {
    if (!selfCollapseUntil) return false;
    if (nowMs() >= selfCollapseUntil) {
      selfCollapseUntil = 0;
      return false;
    }
    return true;
  }

  function postClear(reason: string): void {
    postToParent(win, {
      type: 'epub-selection',
      text: '',
      pageNumber: CHAPTER_INDEX,
      reason,
    });
  }

  function beginDrag(): void {
    dragState = 'dragging';
    if (dragIdleTimer) clearTimeout(dragIdleTimer);
    dragIdleTimer = null;
    if (timer) {
      clearTimeout(timer);
      timer = null;
    }
  }

  function endDrag(): void {
    dragState = 'settled';
    if (dragIdleTimer) clearTimeout(dragIdleTimer);
    dragIdleTimer = setTimeout(() => {
      dragIdleTimer = null;
      dragState = 'idle';
    }, DRAG_IDLE_MS);
  }

  const onMouseDown = (): void => {
    beginDrag();
  };
  const onMouseLeave = (): void => {
    if (dragState === 'dragging') endDrag();
  };

  const onClick = (ev: MouseEvent): void => {
    let hit: { id: string; color: string; text: string } | null = null;
    try {
      if (win.__epubHighlightOverlay && typeof win.__epubHighlightOverlay.hitTest === 'function') {
        hit = win.__epubHighlightOverlay.hitTest(ev.clientX, ev.clientY);
      }
    } catch {
      hit = null;
    }
    if (hit) {
      ev.stopPropagation();
      ev.preventDefault?.();
      if (mouseupDebounceTimer) {
        clearTimeout(mouseupDebounceTimer);
        mouseupDebounceTimer = null;
      }
      if (timer) {
        clearTimeout(timer);
        timer = null;
      }
      suppressOwnCollapse(SELF_COLLAPSE_MS);
      const selHit = win.getSelection();
      if (selHit) selHit.removeAllRanges();
      let hitRect: { left: number; right: number; top: number; bottom: number } | null = null;
      try {
        if (typeof win.__epubHighlightOverlay?.anchorRect === 'function') {
          hitRect = win.__epubHighlightOverlay.anchorRect(hit.id, ev.clientX, ev.clientY);
        }
      } catch {
        hitRect = null;
      }
      postToParent(win, {
        type: 'epub-highlight-click',
        id: hit.id,
        x: ev.clientX,
        y: ev.clientY,
        rect: hitRect,
        color: hit.color,
        text: hit.text,
        pageNumber: CHAPTER_INDEX,
      });
      return;
    }
    setTimeout(() => {
      try {
        const sel = win.getSelection?.();
        if (!sel || sel.isCollapsed || !sel.toString().trim()) postClear('inside-click');
      } catch {
        // Ignore torn-down frame after chapter swap or unmount
      }
    }, 0);
  };

  function appWindowHasFocus(): boolean {
    try {
      const topDoc = win.top && win.top.document;
      if (topDoc) return topDoc.hasFocus();
    } catch {
      // ignore
    }
    return true;
  }

  const onBlur = (): void => {
    if (dragState === 'dragging') return;
    if (appWindowHasFocus()) return;
    postClear('iframe-blur');
  };

  const onKeyDown = (ev: KeyboardEvent): void => {
    if (ev.key === 'Escape') {
      postClear('escape');
      return;
    }
    if (
      ev.key === 'ArrowLeft' &&
      ev.altKey &&
      !ev.ctrlKey &&
      !ev.metaKey &&
      !ev.shiftKey &&
      !ev.repeat
    ) {
      const target = ev.target as Element | null;
      if (
        target &&
        typeof target.closest === 'function' &&
        target.closest(
          'input, textarea, select, button, [contenteditable], [role="textbox"], [role="searchbox"], [role="combobox"]',
        )
      ) {
        return;
      }
      ev.preventDefault();
      postToParent(win, {
        type: 'epub-jump-back-key',
        pageNumber: CHAPTER_INDEX,
      });
      return;
    }
    if (ev.key !== 'ArrowRight' && ev.key !== 'ArrowLeft') return;
    if (ev.ctrlKey || ev.metaKey || ev.altKey) return;
    const html = doc.documentElement;
    const rootStyle = win.getComputedStyle(html);
    const inlineColumns =
      (rootStyle.overflowX === 'auto' || rootStyle.overflowX === 'scroll') &&
      rootStyle.overflowY !== 'auto' &&
      rootStyle.overflowY !== 'scroll';
    if (!inlineColumns) return;
    const target = ev.target as Element | null;
    if (
      target &&
      typeof target.closest === 'function' &&
      target.closest(
        'input, textarea, select, button, [contenteditable], [role="textbox"], [role="searchbox"], [role="combobox"]',
      )
    ) {
      return;
    }
    ev.preventDefault();
    postToParent(win, {
      type: 'epub-pagination-key',
      direction: ev.key === 'ArrowRight' ? 'next' : 'prev',
      pageNumber: CHAPTER_INDEX,
    });
  };

  function buildSelectionPayload(): Record<string, unknown> | null {
    const sel = win.getSelection();
    if (!sel || sel.isCollapsed || !sel.toString().trim()) return null;
    const range = sel.getRangeAt(0);
    let overlapsHl = false;
    try {
      if (
        win.__epubHighlightOverlay &&
        typeof win.__epubHighlightOverlay.rangeOverlapsHighlight === 'function'
      ) {
        overlapsHl = win.__epubHighlightOverlay.rangeOverlapsHighlight(range);
      }
    } catch {
      overlapsHl = false;
    }
    if (overlapsHl) return null;

    const frameRect =
      win.frameElement && typeof win.frameElement.getBoundingClientRect === 'function'
        ? win.frameElement.getBoundingClientRect()
        : { left: 0, top: 0, right: 0, bottom: 0, width: 0, height: 0 };
    const rect = range.getBoundingClientRect();
    const bounds = {
      left: rect.left,
      top: rect.top,
      right: rect.right,
      bottom: rect.bottom,
    };
    const containerRect = {
      left: frameRect.left,
      top: frameRect.top,
      width: frameRect.width,
      height: frameRect.height,
    };
    const clientRects = range.getClientRects();
    const rects: Array<{ left: number; top: number; width: number; height: number }> = [];
    for (let i = 0; i < clientRects.length; i++) {
      const r = clientRects[i]!;
      rects.push({
        left: r.left,
        top: r.top,
        width: r.width,
        height: r.height,
      });
    }
    let cfi: string | null = null;
    try {
      if (win.__cfiBridge && typeof win.__cfiBridge.rangeToCFI === 'function') {
        cfi = win.__cfiBridge.rangeToCFI(range, CHAPTER_HREF, doc);
      }
    } catch (eCfi) {
      logger.warn(
        'epub-cfi: rangeToCFI threw',
        { error: eCfi instanceof Error ? eCfi.message : String(eCfi) },
        'reader',
      );
    }
    let quote: string | null = null;
    try {
      if (win.__epubQuote && typeof win.__epubQuote.extract === 'function') {
        quote = win.__epubQuote.extract(range, doc).quote;
      }
    } catch {
      quote = null;
    }
    return {
      type: 'epub-selection',
      text: sel.toString().trim(),
      bounds,
      container: containerRect,
      rects,
      pageNumber: CHAPTER_INDEX,
      cfi,
      quote,
      chapterTitle: CHAPTER_TITLE,
    };
  }

  const onMouseUp = (): void => {
    if (timer) clearTimeout(timer);
    if (mouseupDebounceTimer) clearTimeout(mouseupDebounceTimer);
    const payload = buildSelectionPayload();
    endDrag();
    if (!payload) {
      postClear('mouseup-collapsed');
      return;
    }
    postToParent(win, { ...payload, fast: true, rects: [] });
    mouseupDebounceTimer = setTimeout(() => {
      mouseupDebounceTimer = null;
      postToParent(win, payload);
    }, 100);
  };

  const onSelectionChange = (): void => {
    if (dragState === 'dragging') return;
    if (ownCollapsePending()) return;
    const sel = win.getSelection();
    if (!sel || sel.isCollapsed) {
      if (timer) clearTimeout(timer);
      timer = setTimeout(() => {
        postClear('selection-collapsed');
      }, 200);
    }
  };

  const dismissOnScroll = (): void => {
    if (dragState === 'dragging') return;
    if (scrollDismissTimer) clearTimeout(scrollDismissTimer);
    scrollDismissTimer = setTimeout(() => {
      postClear('scroll');
    }, 50);
  };

  const onPageHide = (): void => {
    postClear('pagehide');
  };

  doc.addEventListener('mousedown', onMouseDown, true);
  doc.addEventListener('mouseleave', onMouseLeave, true);
  doc.addEventListener('click', onClick, true);
  win.addEventListener('blur', onBlur);
  doc.addEventListener('keydown', onKeyDown, true);
  doc.addEventListener('mouseup', onMouseUp);
  doc.addEventListener('selectionchange', onSelectionChange);
  win.addEventListener('scroll', dismissOnScroll, true);
  doc.addEventListener('scroll', dismissOnScroll, true);
  win.addEventListener('pagehide', onPageHide);
  win.addEventListener('beforeunload', onPageHide);

  return () => {
    if (timer) clearTimeout(timer);
    if (mouseupDebounceTimer) clearTimeout(mouseupDebounceTimer);
    if (dragIdleTimer) clearTimeout(dragIdleTimer);
    if (scrollDismissTimer) clearTimeout(scrollDismissTimer);
    doc.removeEventListener('mousedown', onMouseDown, true);
    doc.removeEventListener('mouseleave', onMouseLeave, true);
    doc.removeEventListener('click', onClick, true);
    win.removeEventListener('blur', onBlur);
    doc.removeEventListener('keydown', onKeyDown, true);
    doc.removeEventListener('mouseup', onMouseUp);
    doc.removeEventListener('selectionchange', onSelectionChange);
    win.removeEventListener('scroll', dismissOnScroll, true);
    doc.removeEventListener('scroll', dismissOnScroll, true);
    win.removeEventListener('pagehide', onPageHide);
    win.removeEventListener('beforeunload', onPageHide);
  };
}

// ─── Unified mounter ───────────────────────────────────────────
/**
 * Mount the full EPUB chapter runtime onto a loaded same-origin `about:srcdoc`
 * iframe without injecting any inline `<script>` elements into the chapter HTML.
 */
export function mountEpubChapterRuntime(
  iframeEl: HTMLIFrameElement,
  opts: EpubChapterRuntimeOptions,
): () => void {
  const win = iframeEl.contentWindow as ChapterFrameWindow | null;
  const doc = iframeEl.contentDocument;
  if (!win || !doc) return () => {};

  const cleanups: Array<() => void> = [];
  cleanups.push(attachIframeErrorForwarding(win));
  mountCfiBridgeOnWindow(win, opts.spineHrefs);
  mountQuoteExtractorOnWindow(win);
  cleanups.push(mountHighlightOverlayOnWindow(win, doc));
  cleanups.push(mountDictionaryMarksOnWindow(win, doc));
  cleanups.push(attachResizeNotifier(win, doc));
  cleanups.push(
    attachChapterSelectionAndKeys(win, doc, {
      chapterHref: opts.chapterHref,
      chapterIndex: opts.chapterIndex,
      chapterTitle: opts.chapterTitle,
    }),
  );

  return () => {
    for (const fn of cleanups) {
      try {
        fn();
      } catch {
        // Ignore teardown errors on unloaded iframe
      }
    }
  };
}
