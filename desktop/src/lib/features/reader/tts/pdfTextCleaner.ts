/**
 * Pure, deterministic PDF text cleanup filter for Read Aloud (Phase 3).
 *
 * Responsibilities (`docs/READ-ALOUD-CONTRACT.md` §6 Phase 3):
 * 1. Strip optional repeating running headers/footers detected across pages.
 * 2. Remove standalone page number lines (digits, `- 42 -`, `Página 42`, `Page 42`,
 *    `42 / 300`, and isolated Roman numerals at the top/bottom of a page).
 * 3. Rejoin soft-hyphenated line breaks (`"pala-\nbra"` → `"palabra"`) while
 *    preserving real compound hyphens (e.g. `Madrid-Barcelona`, `COVID-19`,
 *    `self-esteem`, `up-to-date`).
 * 4. Collapse awkward mid-sentence line wraps into single spaces while preserving
 *    paragraph breaks (`\n\n`).
 */

export interface CleanPdfTextOptions {
  /** Optional running header lines (raw or normalized) to strip from the top of the page. */
  runningHeaders?: Iterable<string>;
  /** Optional running footer lines (raw or normalized) to strip from the bottom of the page. */
  runningFooters?: Iterable<string>;
}

export interface DetectRunningLinesOptions {
  /**
   * Minimum number of pages a normalized top/bottom line must appear on to be
   * treated as a repeating running header or footer. Defaults to `2`.
   */
  minOccurrences?: number;
  /** Maximum character length of a line eligible to be a running header/footer. Defaults to `120`. */
  maxLineLength?: number;
}

export interface CleanPdfPagesOptions extends DetectRunningLinesOptions {
  /** Whether to auto-detect and strip repeating headers/footers across pages. Defaults to `true`. */
  stripRunningHeadersFooters?: boolean;
}

/**
 * Curated compound prefixes whose hyphen should be preserved even when the
 * compound wraps across a line break (e.g. `self-\nesteem` → `self-esteem`).
 */
const COMPOUND_HYPHEN_PREFIXES = new Set([
  'self',
  'well',
  'twenty',
  'thirty',
  'forty',
  'fifty',
  'sixty',
  'seventy',
  'eighty',
  'ninety',
]);

const STANDALONE_PAGE_NUMBER_PATTERNS: readonly RegExp[] = [
  // Plain digits: "42"
  /^\d{1,5}$/,
  // Decorated digits: "- 42 -", "– 42 –", "— 42 —", "| 42 |", "• 42 •"
  /^[-–—|•·]\s*\d{1,5}\s*[-–—|•·]$/,
  // Fraction / ratio: "42 / 300", "42/300", "42 de 300", "42 of 300"
  /^\d{1,5}\s*(?:\/|de|of)\s*\d{1,5}$/i,
  // Labeled page numbers: "Página 42", "Pág. 42", "Page 42", "p. 42", "pp. 42", "Página 42 de 300"
  /^(?:p[aá]gina|p[aá]g\.?|page|pp?\.?)\s*\d{1,5}(?:\s*(?:\/|de|of)\s*\d{1,5})?$/i,
];

const ROMAN_NUMERAL_REGEX = /^M{0,3}(?:CM|CD|D?C{0,3})(?:XC|XL|L?X{0,3})(?:IX|IV|V?I{0,3})$/i;

/**
 * Returns true if `line` is a standalone page number (digits, decorated digits,
 * `Page 42`, `Página 42`, `42 / 300`, etc.).
 * When `isEdgeLine` is true (first or last non-empty line on a page), isolated
 * Roman numerals (e.g. `iv`, `xii`, `XLII`) are also treated as page numbers.
 */
export function isStandalonePageNumber(line: string, isEdgeLine = false): boolean {
  const trimmed = line.trim();
  if (!trimmed) return false;

  for (const pattern of STANDALONE_PAGE_NUMBER_PATTERNS) {
    if (pattern.test(trimmed)) return true;
  }

  if (isEdgeLine) {
    // Strip optional symmetric dashes around Roman numerals: "- iv -"
    const unwrapped = trimmed
      .replace(/^[-–—|•·]\s*/, '')
      .replace(/\s*[-–—|•·]$/, '')
      .trim();
    if (unwrapped.length > 0 && unwrapped.length <= 12 && ROMAN_NUMERAL_REGEX.test(unwrapped)) {
      return true;
    }
  }

  return false;
}

/**
 * Normalize a candidate running header/footer line so variants that include
 * changing page numbers (e.g. `"12   CAPÍTULO 1"` and `"CAPÍTULO 1   13"`)
 * compare equal.
 */
export function normalizeRunningLine(line: string): string {
  const collapsed = line.replace(/\s+/g, ' ').trim();
  if (!collapsed) return '';
  // Strip leading or trailing page numbers and optional dividers.
  const withoutEdgeNums = collapsed
    .replace(/^\d{1,5}\s*[-–—|•·]?\s+/, '')
    .replace(/\s+[-–—|•·]?\s*\d{1,5}$/, '')
    .trim();
  return withoutEdgeNums.toLowerCase();
}

function getEdgeNonEmptyLines(pageText: string): { first: string | null; last: string | null } {
  const lines = pageText.replace(/\r\n?/g, '\n').split('\n');
  let first: string | null = null;
  let last: string | null = null;

  for (let i = 0; i < lines.length; i++) {
    const trimmed = lines[i]!.trim();
    if (trimmed) {
      first = trimmed;
      break;
    }
  }
  for (let i = lines.length - 1; i >= 0; i--) {
    const trimmed = lines[i]!.trim();
    if (trimmed) {
      last = trimmed;
      break;
    }
  }

  return { first, last };
}

/**
 * Detect repeating running headers (first non-empty line) and running footers
 * (last non-empty line) across an array of PDF page texts.
 */
export function detectRunningHeadersAndFooters(
  pages: readonly string[],
  options?: DetectRunningLinesOptions,
): { headers: Set<string>; footers: Set<string> } {
  const minOccurrences = Math.max(2, options?.minOccurrences ?? 2);
  const maxLineLength = options?.maxLineLength ?? 120;

  const headerCounts = new Map<string, number>();
  const footerCounts = new Map<string, number>();

  for (const page of pages) {
    const { first, last } = getEdgeNonEmptyLines(page);

    if (first && first.length <= maxLineLength && !isStandalonePageNumber(first, true)) {
      const norm = normalizeRunningLine(first);
      if (norm) {
        headerCounts.set(norm, (headerCounts.get(norm) ?? 0) + 1);
      }
    }

    if (
      last &&
      last !== first &&
      last.length <= maxLineLength &&
      !isStandalonePageNumber(last, true)
    ) {
      const norm = normalizeRunningLine(last);
      if (norm) {
        footerCounts.set(norm, (footerCounts.get(norm) ?? 0) + 1);
      }
    }
  }

  const headers = new Set<string>();
  for (const [norm, count] of headerCounts) {
    if (count >= minOccurrences) headers.add(norm);
  }

  const footers = new Set<string>();
  for (const [norm, count] of footerCounts) {
    if (count >= minOccurrences) footers.add(norm);
  }

  return { headers, footers };
}

/**
 * Decide whether a hyphen at a line break (`leftToken` + `-` + `\n` + `rightToken`)
 * should be preserved as a real compound hyphen rather than stripped as a soft wrap.
 */
function shouldPreserveCompoundHyphen(leftToken: string, rightToken: string): boolean {
  if (!leftToken || !rightToken) return true;

  // Multi-part compound already containing a hyphen (e.g. "up-to-\ndate" → "up-to-date")
  if (leftToken.includes('-')) return true;

  // Digit on either side of the break (e.g. "COVID-\n19", "2020-\n2025", "3-\ndimensional")
  if (/\d$/.test(leftToken) || /^\d/.test(rightToken)) return true;

  // Right token begins with an uppercase letter (e.g. "Madrid-\nBarcelona", "ex-\nPresident")
  if (/^\p{Lu}/u.test(rightToken)) return true;

  // Known compound prefixes (e.g. "self-\nesteem", "well-\nknown", "twenty-\none")
  if (COMPOUND_HYPHEN_PREFIXES.has(leftToken.toLowerCase())) return true;

  return false;
}

/**
 * Rejoin hyphenated line breaks within a paragraph while preserving real compound hyphens.
 */
function rejoinHyphenatedLineBreaks(paragraph: string): string {
  // 1. Always strip Unicode soft hyphen (\u00AD) across line breaks.
  let result = paragraph.replace(/\u00AD[ \t]*\n[ \t]*/g, '');

  // 2. Handle ASCII hyphen (-) and Unicode hyphen (\u2010) at end of line.
  result = result.replace(
    /([\p{L}\p{N}]+(?:-[\p{L}\p{N}]+)*)[-\u2010][ \t]*\n[ \t]*([\p{L}\p{N}]+)/gu,
    (_match, left: string, right: string) => {
      if (shouldPreserveCompoundHyphen(left, right)) {
        return `${left}-${right}`;
      }
      return `${left}${right}`;
    },
  );

  // Also strip any remaining stray soft hyphens inside words.
  result = result.replace(/\u00AD/g, '');

  return result;
}

function buildNormalizedSet(items?: Iterable<string>): Set<string> | null {
  if (!items) return null;
  const set = new Set<string>();
  for (const item of items) {
    const norm = normalizeRunningLine(item);
    if (norm) set.add(norm);
  }
  return set.size > 0 ? set : null;
}

/**
 * Clean raw extracted text from a single PDF page for Read Aloud.
 */
export function cleanPdfPageText(rawText: string, options?: CleanPdfTextOptions): string {
  if (!rawText) return '';

  const normalizedNewlines = rawText.replace(/\r\n?/g, '\n');
  const rawLines = normalizedNewlines.split('\n');

  const headerSet = buildNormalizedSet(options?.runningHeaders);
  const footerSet = buildNormalizedSet(options?.runningFooters);

  // Locate first and last non-empty line indices for edge-specific rules
  // (running headers/footers and isolated Roman numeral page numbers).
  let firstNonEmpty = -1;
  let lastNonEmpty = -1;
  for (let i = 0; i < rawLines.length; i++) {
    if (rawLines[i]!.trim()) {
      firstNonEmpty = i;
      break;
    }
  }
  if (firstNonEmpty === -1) return '';

  for (let i = rawLines.length - 1; i >= 0; i--) {
    if (rawLines[i]!.trim()) {
      lastNonEmpty = i;
      break;
    }
  }

  const filteredLines: string[] = [];
  for (let i = 0; i < rawLines.length; i++) {
    const line = rawLines[i]!;
    const trimmed = line.trim();

    if (!trimmed) {
      filteredLines.push('');
      continue;
    }

    const isFirst = i === firstNonEmpty;
    const isLast = i === lastNonEmpty;

    if (isFirst && headerSet && headerSet.has(normalizeRunningLine(trimmed))) {
      filteredLines.push('');
      continue;
    }
    if (isLast && footerSet && footerSet.has(normalizeRunningLine(trimmed))) {
      filteredLines.push('');
      continue;
    }
    if (isStandalonePageNumber(trimmed, isFirst || isLast)) {
      filteredLines.push('');
      continue;
    }

    filteredLines.push(trimmed);
  }

  // Split into paragraphs on one or more blank lines.
  const paragraphs: string[] = [];
  let currentLines: string[] = [];

  const flushParagraph = (): void => {
    if (currentLines.length === 0) return;
    const joinedRaw = currentLines.join('\n');
    const dehyphenated = rejoinHyphenatedLineBreaks(joinedRaw);
    const collapsed = dehyphenated
      .replace(/\n+/g, ' ')
      .replace(/[ \t]+/g, ' ')
      .trim();
    if (collapsed) {
      paragraphs.push(collapsed);
    }
    currentLines = [];
  };

  for (const line of filteredLines) {
    if (!line) {
      flushParagraph();
    } else {
      currentLines.push(line);
    }
  }
  flushParagraph();

  return paragraphs.join('\n\n');
}

/**
 * Clean an array of PDF pages, optionally auto-detecting and stripping repeating
 * running headers and footers across pages.
 */
export function cleanPdfPages(pages: readonly string[], options?: CleanPdfPagesOptions): string[] {
  if (pages.length === 0) return [];
  const shouldStrip = options?.stripRunningHeadersFooters !== false && pages.length >= 2;
  const detected = shouldStrip ? detectRunningHeadersAndFooters(pages, options) : null;

  return pages.map((page) =>
    cleanPdfPageText(page, {
      runningHeaders: detected?.headers,
      runningFooters: detected?.footers,
    }),
  );
}
