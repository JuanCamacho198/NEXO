/**
 * Ephemeral Read Aloud (TTS) text extraction & active-sentence highlight for
 * the EPUB chapter iframe.
 *
 * Governing rules (docs/READ-ALOUD-CONTRACT.md §1.5, §1.6, §2.3):
 * - Strictly visual and transient: painted via CSS Custom Highlight API
 *   (`::highlight(nexo-tts-active)`), never persisted to highlights DB.
 * - Uses `--tts-highlight-bg` CSS custom property (distinct from user highlight colors).
 * - Scrolls / turns paginated columns smoothly when the active sentence leaves view.
 */
import { isInlineColumnLayout } from './readerPagination';
import { segmentBlocks } from '../tts/sentenceSegmenter';
import type { SpokenSentence } from '../tts/types';

export const TTS_HIGHLIGHT_NAME = 'nexo-tts-active';
const TTS_STYLE_ID = 'nexo-tts-highlight-styles';

type HighlightCtor = new (...ranges: Range[]) => unknown;
type TtsFrameWindow = Window & {
  CSS?: { highlights?: { set(name: string, h: unknown): void; delete(name: string): boolean } };
  Highlight?: HighlightCtor;
};

const BLOCK_SELECTOR = 'p, h1, h2, h3, h4, h5, h6, li, blockquote, figcaption, dt, dd, pre';

interface BlockTextEntry {
  index: number;
  element: Element;
  text: string;
}

function collectReadableBlocks(doc: Document): BlockTextEntry[] {
  const body = doc.body;
  if (!body) return [];

  const candidates = Array.from(body.querySelectorAll(BLOCK_SELECTOR));
  // Keep leaf-most readable blocks so nested `blockquote > p` isn't read twice.
  const leafBlocks = candidates.filter((el) => !el.querySelector(BLOCK_SELECTOR));

  const entries: BlockTextEntry[] = [];
  if (leafBlocks.length > 0) {
    for (let i = 0; i < leafBlocks.length; i++) {
      const el = leafBlocks[i]!;
      if (el.getAttribute('data-nexo-spacer') === 'true') continue;
      const text = (el.textContent ?? '').replace(/\s+/g, ' ').trim();
      if (!text) continue;
      entries.push({ index: entries.length, element: el, text });
    }
  } else {
    const fallbackText = (body.textContent ?? '').replace(/\s+/g, ' ').trim();
    if (fallbackText) {
      entries.push({ index: 0, element: body, text: fallbackText });
    }
  }
  return entries;
}

/**
 * Extract ordered `SpokenSentence` items from the live EPUB chapter iframe,
 * plus the index of the first sentence currently visible on screen.
 */
export function extractChapterSentences(
  iframe: HTMLIFrameElement | null,
  scrollContainer: HTMLElement | null,
): { sentences: SpokenSentence[]; firstVisibleIndex: number } {
  const doc = iframe?.contentDocument ?? null;
  if (!doc || !doc.body) {
    return { sentences: [], firstVisibleIndex: 0 };
  }

  const blocks = collectReadableBlocks(doc);
  if (blocks.length === 0) {
    return { sentences: [], firstVisibleIndex: 0 };
  }

  const sentences = segmentBlocks(
    blocks.map((b) => ({ text: b.text, locatorOrNodeRef: `block:${b.index}` })),
  );

  if (sentences.length === 0) {
    return { sentences: [], firstVisibleIndex: 0 };
  }

  // Determine the first block currently in the visible viewport/page.
  let firstVisibleBlockIdx = 0;
  try {
    const paginated = isInlineColumnLayout(doc);
    if (paginated) {
      const root = doc.documentElement;
      const viewWidth = root.clientWidth || iframe?.clientWidth || 0;
      for (const b of blocks) {
        const rect = b.element.getBoundingClientRect();
        if (rect.width === 0 && rect.height === 0) continue;
        if (rect.right > 4 && rect.left < viewWidth - 4) {
          firstVisibleBlockIdx = b.index;
          break;
        }
      }
    } else if (scrollContainer) {
      const scrollTop = scrollContainer.scrollTop;
      const iframeOffsetTop = iframe?.offsetTop ?? 0;
      for (const b of blocks) {
        const rect = b.element.getBoundingClientRect();
        if (rect.height === 0) continue;
        const absBottom = rect.bottom + iframeOffsetTop;
        if (absBottom > scrollTop + 8) {
          firstVisibleBlockIdx = b.index;
          break;
        }
      }
    }
  } catch {
    firstVisibleBlockIdx = 0;
  }

  const targetRef = `block:${firstVisibleBlockIdx}`;
  const foundIdx = sentences.findIndex((s) => s.locatorOrNodeRef === targetRef);
  return {
    sentences,
    firstVisibleIndex: foundIdx >= 0 ? foundIdx : 0,
  };
}

function ensureTtsHighlightStyle(doc: Document, themeMode: string): void {
  let style = doc.getElementById(TTS_STYLE_ID);
  if (!style) {
    style = doc.createElement('style');
    style.id = TTS_STYLE_ID;
    (doc.head ?? doc.documentElement).appendChild(style);
  }
  const bg =
    themeMode === 'dark' || themeMode === 'night' || themeMode === 'oled'
      ? 'rgba(232, 132, 62, 0.28)'
      : themeMode === 'sepia' || themeMode === 'warm'
        ? 'rgba(217, 119, 6, 0.20)'
        : 'rgba(232, 117, 42, 0.18)';

  style.textContent =
    `:root { --tts-highlight-bg: ${bg}; }\n` +
    `::highlight(${TTS_HIGHLIGHT_NAME}) { background-color: var(--tts-highlight-bg); color: inherit; }`;
}

/**
 * Find the DOM `Range` matching a sentence inside its block element.
 */
function findSentenceRangeInBlock(doc: Document, blockEl: Element, needle: string): Range | null {
  const normalizedNeedle = needle.replace(/\s+/g, ' ').trim();
  if (!normalizedNeedle) return null;

  const walker = doc.createTreeWalker(blockEl, NodeFilter.SHOW_TEXT);
  const slices: Array<{ node: Text; start: number; len: number }> = [];
  let raw = '';
  let node = walker.nextNode();
  while (node) {
    const val = node.nodeValue ?? '';
    if (val.length > 0) {
      slices.push({ node: node as Text, start: raw.length, len: val.length });
      raw += val;
    }
    node = walker.nextNode();
  }
  if (slices.length === 0) return null;

  // Build whitespace-collapsed string with index map back to raw offsets.
  let collapsed = '';
  const map: number[] = [];
  let prevSpace = false;
  for (let i = 0; i < raw.length; i++) {
    const ch = raw[i]!;
    if (/\s/.test(ch)) {
      if (collapsed.length > 0 && !prevSpace) {
        collapsed += ' ';
        map.push(i);
        prevSpace = true;
      }
    } else {
      collapsed += ch;
      map.push(i);
      prevSpace = false;
    }
  }
  if (collapsed.endsWith(' ')) {
    collapsed = collapsed.slice(0, -1);
    map.pop();
  }

  let matchIdx = collapsed.indexOf(normalizedNeedle);
  if (matchIdx === -1) {
    // Fallback: match first 48 chars if punctuation or soft-hyphens differed slightly.
    const prefix = normalizedNeedle.slice(0, Math.min(48, normalizedNeedle.length));
    matchIdx = collapsed.indexOf(prefix);
  }
  if (matchIdx === -1) return null;

  const rawStart = map[matchIdx] ?? 0;
  const endMapIdx = Math.min(matchIdx + normalizedNeedle.length - 1, map.length - 1);
  const rawEnd = Math.min((map[endMapIdx] ?? raw.length - 1) + 1, raw.length);

  const locate = (offset: number): { node: Text; offset: number } | null => {
    for (let i = 0; i < slices.length; i++) {
      const s = slices[i]!;
      if (offset <= s.start + s.len) {
        return { node: s.node, offset: Math.max(0, Math.min(s.len, offset - s.start)) };
      }
    }
    const last = slices[slices.length - 1]!;
    return { node: last.node, offset: last.len };
  };

  const startPos = locate(rawStart);
  const endPos = locate(rawEnd);
  if (!startPos || !endPos) return null;

  const range = doc.createRange();
  range.setStart(startPos.node, startPos.offset);
  range.setEnd(endPos.node, endPos.offset);
  return range.collapsed ? null : range;
}

/**
 * Paint the active spoken sentence in the EPUB iframe and scroll/turn pages
 * smoothly so it stays in view.
 */
export function highlightTtsSentenceInIframe(
  iframe: HTMLIFrameElement | null,
  scrollContainer: HTMLElement | null,
  sentence: SpokenSentence | null,
  themeMode: string,
  onSyncPaginatedScroll?: () => void,
): void {
  const doc = iframe?.contentDocument ?? null;
  const win = (iframe?.contentWindow ?? null) as TtsFrameWindow | null;
  if (!doc || !win) return;

  const registry = win.CSS?.highlights ?? null;
  if (registry) {
    registry.delete(TTS_HIGHLIGHT_NAME);
  }
  if (!sentence) return;

  ensureTtsHighlightStyle(doc, themeMode);

  const blocks = collectReadableBlocks(doc);
  let targetBlock: Element | null = null;
  if (sentence.locatorOrNodeRef?.startsWith('block:')) {
    const idx = Number.parseInt(sentence.locatorOrNodeRef.slice(6), 10);
    if (Number.isFinite(idx) && blocks[idx]) {
      targetBlock = blocks[idx]!.element;
    }
  }

  let range: Range | null = null;
  if (targetBlock) {
    range = findSentenceRangeInBlock(doc, targetBlock, sentence.text);
  }
  if (!range && doc.body) {
    range = findSentenceRangeInBlock(doc, doc.body, sentence.text);
  }

  if (range && registry && win.Highlight) {
    try {
      registry.set(TTS_HIGHLIGHT_NAME, new win.Highlight(range));
    } catch {
      // Ignore if Custom Highlight API rejects range on detached document
    }
  }

  // Ensure the active sentence is visible (auto-scroll or auto-page-turn).
  const rect = range?.getBoundingClientRect() ?? targetBlock?.getBoundingClientRect() ?? null;
  if (!rect || (rect.width === 0 && rect.height === 0)) return;

  try {
    if (isInlineColumnLayout(doc)) {
      const root = doc.documentElement;
      const pageWidth = root.clientWidth || iframe?.clientWidth || 0;
      if (pageWidth > 0 && (rect.left < 0 || rect.right > pageWidth)) {
        const absoluteX = root.scrollLeft + rect.left;
        const targetPage = Math.max(0, Math.floor(absoluteX / pageWidth));
        root.scrollTo({ left: targetPage * pageWidth, behavior: 'smooth' });
        onSyncPaginatedScroll?.();
      }
    } else if (scrollContainer) {
      const containerHeight = scrollContainer.clientHeight;
      const scrollTop = scrollContainer.scrollTop;
      const iframeOffsetTop = iframe?.offsetTop ?? 0;
      const topInContainer = rect.top + iframeOffsetTop;
      const bottomInContainer = rect.bottom + iframeOffsetTop;
      const margin = 72;
      if (
        topInContainer < scrollTop + margin ||
        bottomInContainer > scrollTop + containerHeight - margin
      ) {
        const targetTop = Math.max(0, topInContainer - Math.floor(containerHeight * 0.35));
        scrollContainer.scrollTo({ top: targetTop, behavior: 'smooth' });
      }
    }
  } catch {
    // Ignore scroll errors during chapter swap
  }
}

export function clearTtsHighlightInIframe(iframe: HTMLIFrameElement | null): void {
  const win = (iframe?.contentWindow ?? null) as TtsFrameWindow | null;
  try {
    win?.CSS?.highlights?.delete(TTS_HIGHLIGHT_NAME);
  } catch {
    // ignore
  }
}
