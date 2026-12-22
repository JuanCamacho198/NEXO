/**
 * Deterministic, pure Spanish & English sentence segmenter for Read Aloud.
 * Matches `docs/READ-ALOUD-CONTRACT.md` §4.1.
 */
import type { SpokenSentence } from './types';

export const MAX_SENTENCE_LENGTH = 320;

const ABBREVIATIONS = new Set([
  'sr',
  'sra',
  'srta',
  'dr',
  'dra',
  'prof',
  'profa',
  'etc',
  'vs',
  'pag',
  'pág',
  'pags',
  'págs',
  'num',
  'núm',
  'mr',
  'mrs',
  'ms',
  'st',
  'ud',
  'uds',
  'ej',
  'fig',
  'cap',
  'vol',
  'no',
  'inc',
  'ltd',
  'jr',
  'ave',
  'av',
  'tel',
  'approx',
  'aprox',
]);

const CLOSING_DELIMITERS = new Set(['"', "'", '”', '’', '»', ')', ']', '}', '—']);
const SENTENCE_TERMINATORS = new Set(['.', '!', '?', '…']);

function isLetterOrDigit(ch: string): boolean {
  return /[\p{L}\p{N}]/u.test(ch);
}

function isDigit(ch: string): boolean {
  return ch >= '0' && ch <= '9';
}

function isWhitespace(ch: string): boolean {
  return /\s/.test(ch);
}

function hasSpeakableContent(text: string): boolean {
  return /[\p{L}\p{N}]/u.test(text);
}

/**
 * Extract the token immediately preceding a `.` at `dotIndex`.
 */
function precedingWord(text: string, dotIndex: number): string {
  let start = dotIndex - 1;
  while (start >= 0 && /[\p{L}\p{N}]/u.test(text[start]!)) {
    start--;
  }
  return text.slice(start + 1, dotIndex);
}

function isDecimalDot(text: string, dotIndex: number): boolean {
  if (dotIndex <= 0 || dotIndex + 1 >= text.length) return false;
  return isDigit(text[dotIndex - 1]!) && isDigit(text[dotIndex + 1]!);
}

/**
 * Detect single-letter initials such as `J. K. Rowling` or `U.S.A.`.
 */
function isInitialDot(text: string, dotIndex: number): boolean {
  if (dotIndex <= 0) return false;
  const prev = text[dotIndex - 1]!;
  if (!/^\p{Lu}$/u.test(prev)) return false;
  const beforePrev = dotIndex >= 2 ? text[dotIndex - 2]! : ' ';
  if (isLetterOrDigit(beforePrev)) return false;

  // Look ahead past optional whitespace: if followed by another uppercase initial
  // or a capitalized proper noun, treat as an initial rather than sentence end.
  let nextIdx = dotIndex + 1;
  while (nextIdx < text.length && isWhitespace(text[nextIdx]!)) nextIdx++;
  if (nextIdx >= text.length) return false;

  const nextChar = text[nextIdx]!;
  // Another single-letter initial like `K.`
  if (/^\p{Lu}$/u.test(nextChar) && text[nextIdx + 1] === '.') {
    return true;
  }
  // Followed directly by a capitalized surname after an initial (`J. Rowling`)
  if (
    /^\p{Lu}$/u.test(nextChar) &&
    dotIndex + 1 < text.length &&
    isWhitespace(text[dotIndex + 1]!)
  ) {
    // Only if preceded by another initial or at start of phrase
    const prevSlice = text.slice(Math.max(0, dotIndex - 4), dotIndex - 1);
    if (/\p{Lu}\.\s*$/u.test(prevSlice) || dotIndex === 1) {
      return true;
    }
  }
  return false;
}

const CLAUSE_END_ABBREVIATIONS = new Set(['etc']);

function isAbbreviationDot(text: string, dotIndex: number): boolean {
  const word = precedingWord(text, dotIndex);
  if (!word) return false;
  const lower = word.toLowerCase();
  if (CLAUSE_END_ABBREVIATIONS.has(lower)) {
    let nextIdx = dotIndex + 1;
    while (nextIdx < text.length && isWhitespace(text[nextIdx]!)) nextIdx++;
    if (nextIdx >= text.length) return false;
    const nextChar = text[nextIdx]!;
    // `etc.` followed by a capitalized sentence starter or Spanish opening mark ends the sentence.
    if (/^\p{Lu}$/u.test(nextChar) || nextChar === '¿' || nextChar === '¡' || nextChar === '—') {
      return false;
    }
    return true;
  }
  return ABBREVIATIONS.has(lower);
}

/**
 * Split a raw span `[spanStart, spanEnd)` that exceeds `MAX_SENTENCE_LENGTH`
 * cleanly at `;`, `:`, or `,` boundaries (falling back to whitespace).
 */
function splitLongSpan(
  source: string,
  spanStart: number,
  spanEnd: number,
  maxLen: number,
): Array<{ start: number; end: number }> {
  const result: Array<{ start: number; end: number }> = [];
  let cursor = spanStart;

  while (cursor < spanEnd) {
    while (cursor < spanEnd && isWhitespace(source[cursor]!)) cursor++;
    if (cursor >= spanEnd) break;

    let sliceEnd = spanEnd;
    while (sliceEnd > cursor && isWhitespace(source[sliceEnd - 1]!)) sliceEnd--;
    if (sliceEnd - cursor <= maxLen) {
      result.push({ start: cursor, end: sliceEnd });
      break;
    }

    const windowEnd = Math.min(cursor + maxLen, sliceEnd);
    const minBreak = cursor + Math.floor(maxLen * 0.35);

    let breakAt = -1;
    // Priority 1: `;` or `:`
    for (let i = windowEnd - 1; i >= minBreak; i--) {
      const ch = source[i]!;
      if ((ch === ';' || ch === ':') && (i + 1 >= sliceEnd || isWhitespace(source[i + 1]!))) {
        breakAt = i + 1;
        break;
      }
    }
    // Priority 2: `,` or `—`
    if (breakAt === -1) {
      for (let i = windowEnd - 1; i >= minBreak; i--) {
        const ch = source[i]!;
        if ((ch === ',' || ch === '—') && (i + 1 >= sliceEnd || isWhitespace(source[i + 1]!))) {
          breakAt = i + 1;
          break;
        }
      }
    }
    // Priority 3: last whitespace within window
    if (breakAt === -1) {
      for (let i = windowEnd - 1; i > cursor; i--) {
        if (isWhitespace(source[i]!)) {
          breakAt = i;
          break;
        }
      }
    }
    // Priority 4: hard cut (single token > maxLen)
    if (breakAt === -1 || breakAt <= cursor) {
      breakAt = windowEnd;
    }

    let trimmedEnd = breakAt;
    while (trimmedEnd > cursor && isWhitespace(source[trimmedEnd - 1]!)) trimmedEnd--;
    if (trimmedEnd > cursor) {
      result.push({ start: cursor, end: trimmedEnd });
    }
    cursor = breakAt;
  }

  return result;
}

/**
 * Segment a single text string into ordered `SpokenSentence` entries.
 */
export function segmentText(
  text: string,
  options?: {
    maxLength?: number;
    locatorOrNodeRef?: string | null;
    startIndex?: number;
    baseCharOffset?: number;
  },
): SpokenSentence[] {
  if (!text) return [];

  const maxLen = options?.maxLength ?? MAX_SENTENCE_LENGTH;
  const locatorOrNodeRef = options?.locatorOrNodeRef ?? null;
  const baseCharOffset = options?.baseCharOffset ?? 0;
  let nextIndex = options?.startIndex ?? 0;

  const rawSpans: Array<{ start: number; end: number }> = [];
  const len = text.length;
  let segStart = 0;

  const pushSegment = (start: number, end: number): void => {
    let s = start;
    let e = end;
    while (s < e && isWhitespace(text[s]!)) s++;
    while (e > s && isWhitespace(text[e - 1]!)) e--;
    if (s >= e) return;

    const pieces = e - s > maxLen ? splitLongSpan(text, s, e, maxLen) : [{ start: s, end: e }];
    for (const p of pieces) {
      rawSpans.push(p);
    }
  };

  let i = 0;
  while (i < len) {
    const ch = text[i]!;

    // Paragraph break (`\n\n` or single newline in structured blocks) splits sentences cleanly.
    if (ch === '\n') {
      pushSegment(segStart, i);
      while (i < len && (text[i] === '\n' || text[i] === '\r')) i++;
      segStart = i;
      continue;
    }

    if (SENTENCE_TERMINATORS.has(ch)) {
      // Handle ellipsis written as `...`
      if (ch === '.' && text[i + 1] === '.' && text[i + 2] === '.') {
        let end = i + 3;
        while (end < len && text[end] === '.') end++;
        while (end < len && CLOSING_DELIMITERS.has(text[end]!)) end++;
        if (
          end >= len ||
          isWhitespace(text[end]!) ||
          text[end] === '¿' ||
          text[end] === '¡' ||
          text[end] === '—'
        ) {
          pushSegment(segStart, end);
          segStart = end;
          i = end;
          continue;
        }
        i = end;
        continue;
      }

      if (ch === '.') {
        if (isDecimalDot(text, i) || isAbbreviationDot(text, i) || isInitialDot(text, i)) {
          i++;
          continue;
        }
      }

      // Consume consecutive terminal punctuation (`?!`, `!!`) and closing quotes/parens.
      let end = i + 1;
      while (end < len && SENTENCE_TERMINATORS.has(text[end]!)) end++;
      while (end < len && CLOSING_DELIMITERS.has(text[end]!)) end++;

      const atEnd = end >= len;
      const nextChar = atEnd ? '' : text[end]!;
      const validBoundary =
        atEnd || isWhitespace(nextChar) || nextChar === '¿' || nextChar === '¡' || nextChar === '—';

      if (validBoundary) {
        pushSegment(segStart, end);
        segStart = end;
        i = end;
        continue;
      }
    }

    i++;
  }

  if (segStart < len) {
    pushSegment(segStart, len);
  }

  const sentences: SpokenSentence[] = [];
  for (const span of rawSpans) {
    const rawSlice = text.slice(span.start, span.end);
    const normalized = rawSlice.replace(/\s+/g, ' ').trim();
    if (!normalized || !hasSpeakableContent(normalized)) continue;
    sentences.push({
      index: nextIndex++,
      text: normalized,
      charStart: baseCharOffset + span.start,
      charEnd: baseCharOffset + span.end,
      locatorOrNodeRef,
    });
  }

  return sentences;
}

/**
 * Segment an ordered list of text blocks (e.g., paragraphs extracted from an EPUB chapter).
 */
export function segmentBlocks(
  blocks: Array<{ text: string; locatorOrNodeRef?: string | null }>,
  options?: { maxLength?: number },
): SpokenSentence[] {
  const result: SpokenSentence[] = [];
  let charCursor = 0;

  for (const block of blocks) {
    const blockSentences = segmentText(block.text, {
      maxLength: options?.maxLength,
      locatorOrNodeRef: block.locatorOrNodeRef ?? null,
      startIndex: result.length,
      baseCharOffset: charCursor,
    });
    result.push(...blockSentences);
    charCursor += block.text.length + 1;
  }

  return result;
}
