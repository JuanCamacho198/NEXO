/**
 * Ephemeral Read Aloud (TTS) text extraction & active-sentence highlight for
 * the PDF text layer (`PdfViewer.svelte`).
 *
 * Governing rules (docs/READ-ALOUD-CONTRACT.md §1.5, §1.6, §2.3, §6 Phase 3):
 * - Strictly visual and transient: painted via CSS Custom Highlight API
 *   (`::highlight(nexo-tts-pdf-active)`) with a DOM attribute fallback
 *   (`data-nexo-tts-active="true"`), never persisted to the highlights DB.
 * - Uses `--tts-highlight-bg` CSS custom property (distinct from user highlight colors).
 * - Cleans extracted PDF page text via `cleanPdfPageText` before sentence segmentation.
 * - Scrolls the PDF scroll container smoothly when the active sentence leaves view.
 */
import { cleanPdfPageText } from '../tts/pdfTextCleaner';
import { segmentBlocks } from '../tts/sentenceSegmenter';
import type { SpokenSentence } from '../tts/types';

export const TTS_PDF_HIGHLIGHT_NAME = 'nexo-tts-pdf-active';
const TTS_PDF_STYLE_ID = 'nexo-tts-pdf-highlight-styles';
const TTS_SPAN_ATTR = 'data-nexo-tts-active';

type HighlightCtor = new (...ranges: Range[]) => unknown;
type TtsWindow = Window & {
  CSS?: { highlights?: { set(name: string, h: unknown): void; delete(name: string): boolean } };
  Highlight?: HighlightCtor;
};

interface SpanMetric {
  el: HTMLElement;
  text: string;
  top: number;
  bottom: number;
  left: number;
  right: number;
  height: number;
}

interface VisualLine {
  top: number;
  bottom: number;
  height: number;
  spans: SpanMetric[];
  text: string;
}

function collectSpanMetrics(textLayer: HTMLElement): SpanMetric[] {
  const spans = Array.from(textLayer.querySelectorAll('span'));
  const metrics: SpanMetric[] = [];

  for (const el of spans) {
    const text = el.textContent ?? '';
    if (!text.trim()) continue;
    const rect = el.getBoundingClientRect();
    if (rect.width === 0 && rect.height === 0) {
      // Fallback for JSDOM or unlaid-out spans: still include with 0 geometry
      metrics.push({
        el,
        text,
        top: 0,
        bottom: 0,
        left: 0,
        right: 0,
        height: 0,
      });
    } else {
      metrics.push({
        el,
        text,
        top: rect.top,
        bottom: rect.bottom,
        left: rect.left,
        right: rect.right,
        height: rect.height,
      });
    }
  }
  return metrics;
}

function groupSpansIntoVisualLines(metrics: SpanMetric[]): VisualLine[] {
  if (metrics.length === 0) return [];

  const hasGeometry = metrics.some((m) => m.height > 0);
  if (!hasGeometry) {
    // Fallback when layout metrics are unavailable (e.g. headless DOM tests)
    return metrics.map((m) => ({
      top: 0,
      bottom: 0,
      height: 0,
      spans: [m],
      text: m.text.trim(),
    }));
  }

  const lines: VisualLine[] = [];
  for (const m of metrics) {
    const prev = lines[lines.length - 1];
    const tolerance = prev ? Math.max(4, Math.min(prev.height, m.height) * 0.45) : 0;
    if (prev && Math.abs(m.top - prev.top) <= tolerance) {
      const prevSpan = prev.spans[prev.spans.length - 1]!;
      const needsSpace =
        !/\s$/.test(prevSpan.text) &&
        !/^\s/.test(m.text) &&
        m.left - prevSpan.right > Math.max(1.5, Math.min(prevSpan.height, m.height) * 0.12);
      prev.text += (needsSpace ? ' ' : '') + m.text;
      prev.spans.push(m);
      prev.bottom = Math.max(prev.bottom, m.bottom);
      prev.height = Math.max(prev.height, m.height);
    } else {
      lines.push({
        top: m.top,
        bottom: m.bottom,
        height: m.height,
        spans: [m],
        text: m.text,
      });
    }
  }

  return lines;
}

function assembleRawPageText(lines: VisualLine[]): string {
  if (lines.length === 0) return '';
  const hasGeometry = lines.some((l) => l.height > 0);
  if (!hasGeometry) {
    return lines.map((l) => l.text).join('\n');
  }

  const parts: string[] = [lines[0]!.text];
  for (let i = 1; i < lines.length; i++) {
    const prev = lines[i - 1]!;
    const curr = lines[i]!;
    const verticalGap = curr.top - prev.bottom;
    const baseHeight = Math.max(prev.height, curr.height, 10);
    // A vertical gap larger than ~0.75× line height indicates a paragraph break.
    if (verticalGap > baseHeight * 0.75) {
      parts.push('\n\n', curr.text);
    } else {
      parts.push('\n', curr.text);
    }
  }
  return parts.join('');
}

/**
 * Extract ordered `SpokenSentence` items from the live PDF text layer,
 * cleaned through `cleanPdfPageText`, plus the index of the first sentence
 * visible in `scrollContainer`.
 */
export function extractPdfPageSentences(
  textLayer: HTMLElement | null | undefined,
  scrollContainer: HTMLElement | null | undefined,
  pageNumber: number,
): { sentences: SpokenSentence[]; firstVisibleIndex: number } {
  if (!textLayer) {
    return { sentences: [], firstVisibleIndex: 0 };
  }

  const metrics = collectSpanMetrics(textLayer);
  if (metrics.length === 0) {
    return { sentences: [], firstVisibleIndex: 0 };
  }

  const lines = groupSpansIntoVisualLines(metrics);
  const rawPageText = assembleRawPageText(lines);
  const cleaned = cleanPdfPageText(rawPageText);
  if (!cleaned) {
    return { sentences: [], firstVisibleIndex: 0 };
  }

  const paragraphs = cleaned
    .split(/\n{2,}/)
    .map((p) => p.trim())
    .filter(Boolean);

  const sentences = segmentBlocks(
    paragraphs.map((text, idx) => ({
      text,
      locatorOrNodeRef: `pdf-page:${pageNumber}:block:${idx}`,
    })),
  );

  if (sentences.length === 0) {
    return { sentences: [], firstVisibleIndex: 0 };
  }

  // Determine the first sentence visible inside the scroll container.
  let firstVisibleIndex = 0;
  try {
    if (scrollContainer && scrollContainer.scrollTop > 16) {
      const containerRect = scrollContainer.getBoundingClientRect();
      const firstVisibleLine = lines.find((l) => l.height > 0 && l.bottom > containerRect.top + 8);
      if (firstVisibleLine) {
        const probe = firstVisibleLine.text.replace(/\s+/g, ' ').trim().slice(0, 24).toLowerCase();
        if (probe.length >= 4) {
          const found = sentences.findIndex((s) => s.text.toLowerCase().includes(probe));
          if (found >= 0) firstVisibleIndex = found;
        }
      }
    }
  } catch {
    firstVisibleIndex = 0;
  }

  return { sentences, firstVisibleIndex };
}

function ensurePdfTtsHighlightStyle(themeMode: string): void {
  if (typeof document === 'undefined') return;
  let style = document.getElementById(TTS_PDF_STYLE_ID);
  if (!style) {
    style = document.createElement('style');
    style.id = TTS_PDF_STYLE_ID;
    (document.head ?? document.documentElement).appendChild(style);
  }

  const bg =
    themeMode === 'dark' || themeMode === 'night' || themeMode === 'oled'
      ? 'rgba(232, 132, 62, 0.32)'
      : themeMode === 'sepia' || themeMode === 'warm'
        ? 'rgba(217, 119, 6, 0.24)'
        : 'rgba(232, 117, 42, 0.22)';

  style.textContent =
    `:root { --tts-highlight-bg: ${bg}; }\n` +
    `::highlight(${TTS_PDF_HIGHLIGHT_NAME}) { background-color: var(--tts-highlight-bg); }\n` +
    `.pdf-viewer .textLayer span[${TTS_SPAN_ATTR}="true"] { background-color: var(--tts-highlight-bg); border-radius: 2px; }`;
}

/**
 * Find the DOM `Range` matching `sentence.text` inside the PDF `textLayer`.
 * Handles soft hyphens and line-wrap hyphens that were rejoined during cleanup.
 */
function findSentenceRangeInTextLayer(textLayer: HTMLElement, needle: string): Range | null {
  const normalizedNeedle = needle.replace(/\s+/g, ' ').trim();
  if (!normalizedNeedle) return null;

  const walker = document.createTreeWalker(textLayer, NodeFilter.SHOW_TEXT);
  const textNodes: Text[] = [];
  let node = walker.nextNode();
  while (node) {
    if ((node.nodeValue ?? '').length > 0) {
      textNodes.push(node as Text);
    }
    node = walker.nextNode();
  }
  if (textNodes.length === 0) return null;

  // Build a collapsed searchable string mapped back to `(Text, offset)` positions.
  interface CharPos {
    node: Text;
    offset: number;
  }
  let searchable = '';
  const map: CharPos[] = [];
  let prevSpace = true;

  for (let nIdx = 0; nIdx < textNodes.length; nIdx++) {
    const textNode = textNodes[nIdx]!;
    const val = textNode.nodeValue ?? '';
    const nextNode = textNodes[nIdx + 1];
    const nextVal = nextNode?.nodeValue ?? '';

    // Insert a space between distinct text nodes when needed (e.g. across line wraps),
    // unless the previous node ended with a soft-rejoinable hyphen and this node starts
    // with a lowercase letter.
    if (nIdx > 0 && !prevSpace && searchable.length > 0 && !/^\s/.test(val)) {
      const prevChar = searchable[searchable.length - 1]!;
      const currChar = val[0]!;
      const prevEl = textNodes[nIdx - 1]!.parentElement;
      const currEl = textNode.parentElement;
      const sameSpan = prevEl && currEl && prevEl === currEl;

      if (!sameSpan) {
        // Check if previous node ended with a soft line-wrap hyphen that should be dropped
        if (
          (prevChar === '-' || prevChar === '\u2010') &&
          searchable.length >= 2 &&
          /\p{Ll}/u.test(searchable[searchable.length - 2]!) &&
          /^\p{Ll}/u.test(currChar)
        ) {
          searchable = searchable.slice(0, -1);
          map.pop();
        } else {
          // Check visual gap to decide whether to insert a space between spans
          let insertSpace = true;
          if (prevEl && currEl) {
            const rPrev = prevEl.getBoundingClientRect();
            const rCurr = currEl.getBoundingClientRect();
            if (rPrev.height > 0 && rCurr.height > 0) {
              const sameLine = Math.abs(rCurr.top - rPrev.top) <= Math.max(4, rPrev.height * 0.45);
              if (sameLine && rCurr.left - rPrev.right <= Math.max(1.5, rPrev.height * 0.12)) {
                insertSpace = false;
              }
            }
          }
          if (insertSpace) {
            searchable += ' ';
            map.push({ node: textNode, offset: 0 });
            prevSpace = true;
          }
        }
      }
    }

    for (let i = 0; i < val.length; i++) {
      const ch = val[i]!;
      if (ch === '\u00AD') continue; // skip soft hyphens
      if (/\s/.test(ch)) {
        if (!prevSpace && searchable.length > 0) {
          searchable += ' ';
          map.push({ node: textNode, offset: i });
          prevSpace = true;
        }
      } else {
        // Skip trailing soft hyphen inside a single text node before newline
        if (
          (ch === '-' || ch === '\u2010') &&
          i > 0 &&
          /\p{Ll}/u.test(val[i - 1]!) &&
          val[i + 1] === '\n' &&
          i + 2 < val.length &&
          /\p{Ll}/u.test(val[i + 2]!)
        ) {
          i++; // skip both hyphen and newline
          continue;
        }
        // Skip trailing hyphen at end of node if next node begins with lowercase on next line
        if (
          (ch === '-' || ch === '\u2010') &&
          i === val.length - 1 &&
          i > 0 &&
          /\p{Ll}/u.test(val[i - 1]!) &&
          /^\p{Ll}/u.test(nextVal.trimStart())
        ) {
          // Push it for now; the inter-node check above will drop it cleanly if needed.
          searchable += ch;
          map.push({ node: textNode, offset: i });
          prevSpace = false;
          continue;
        }
        searchable += ch;
        map.push({ node: textNode, offset: i });
        prevSpace = false;
      }
    }
  }

  if (searchable.endsWith(' ')) {
    searchable = searchable.slice(0, -1);
    map.pop();
  }

  let matchIdx = searchable.indexOf(normalizedNeedle);
  let matchLen = normalizedNeedle.length;

  if (matchIdx === -1 && normalizedNeedle.length > 36) {
    const prefix = normalizedNeedle.slice(0, 36);
    matchIdx = searchable.indexOf(prefix);
    matchLen = Math.min(normalizedNeedle.length, searchable.length - matchIdx);
  }
  if (matchIdx === -1 && normalizedNeedle.length > 18) {
    const prefix = normalizedNeedle.slice(0, 18);
    matchIdx = searchable.indexOf(prefix);
    matchLen = Math.min(normalizedNeedle.length, searchable.length - matchIdx);
  }
  if (matchIdx === -1) return null;

  const startPos = map[matchIdx];
  const endMapIdx = Math.min(matchIdx + matchLen - 1, map.length - 1);
  const endPos = map[endMapIdx];
  if (!startPos || !endPos) return null;

  const range = document.createRange();
  range.setStart(startPos.node, startPos.offset);
  const endOffset = Math.min((endPos.node.nodeValue ?? '').length, endPos.offset + 1);
  range.setEnd(endPos.node, endOffset);
  return range.collapsed ? null : range;
}

function clearSpanHighlights(textLayer: HTMLElement | null | undefined): void {
  if (!textLayer) return;
  const marked = textLayer.querySelectorAll(`[${TTS_SPAN_ATTR}]`);
  for (const el of marked) {
    el.removeAttribute(TTS_SPAN_ATTR);
  }
}

/**
 * Paint the active spoken sentence on the PDF text layer and scroll smoothly
 * so it stays in view. Strictly ephemeral — never persisted to highlights DB.
 */
export function highlightTtsSentenceInPdf(
  textLayer: HTMLElement | null | undefined,
  scrollContainer: HTMLElement | null | undefined,
  sentence: SpokenSentence | null,
  themeMode: string,
): void {
  clearTtsHighlightInPdf(textLayer);
  if (!textLayer || !sentence) return;

  ensurePdfTtsHighlightStyle(themeMode);

  const range = findSentenceRangeInTextLayer(textLayer, sentence.text);
  if (!range) return;

  const win = typeof window !== 'undefined' ? (window as TtsWindow) : null;
  const registry = win?.CSS?.highlights ?? null;

  if (registry && win?.Highlight) {
    try {
      registry.set(TTS_PDF_HIGHLIGHT_NAME, new win.Highlight(range));
    } catch {
      markSpansInRange(textLayer, range);
    }
  } else {
    markSpansInRange(textLayer, range);
  }

  // Smoothly scroll the PDF scroll container if the sentence is outside view.
  if (scrollContainer) {
    try {
      const rect = range.getBoundingClientRect();
      const containerRect = scrollContainer.getBoundingClientRect();
      if (rect.width > 0 || rect.height > 0) {
        const margin = 72;
        if (rect.top < containerRect.top + margin || rect.bottom > containerRect.bottom - margin) {
          const offsetFromTop = rect.top - containerRect.top + scrollContainer.scrollTop;
          const targetTop = Math.max(
            0,
            offsetFromTop - Math.floor(scrollContainer.clientHeight * 0.35),
          );
          scrollContainer.scrollTo({ top: targetTop, behavior: 'smooth' });
        }
      }
    } catch {
      // ignore scroll errors during page swap
    }
  }
}

function markSpansInRange(textLayer: HTMLElement, range: Range): void {
  const spans = Array.from(textLayer.querySelectorAll('span'));
  for (const span of spans) {
    try {
      if (range.intersectsNode(span)) {
        span.setAttribute(TTS_SPAN_ATTR, 'true');
      }
    } catch {
      // ignore detached node errors
    }
  }
}

export function clearTtsHighlightInPdf(textLayer?: HTMLElement | null): void {
  const win = typeof window !== 'undefined' ? (window as TtsWindow) : null;
  try {
    win?.CSS?.highlights?.delete(TTS_PDF_HIGHLIGHT_NAME);
  } catch {
    // ignore
  }
  clearSpanHighlights(textLayer);
}
