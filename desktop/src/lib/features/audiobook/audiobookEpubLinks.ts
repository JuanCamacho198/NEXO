import { parseBookFormat } from '$lib/shared/books/bookFormat';

export type EpubCandidateBook = {
  id: string;
  title: string;
  author?: string | null;
  filePath?: string | null;
  format?: string | null;
};

export type RankedEpubCandidate = {
  id: string;
  title: string;
  author?: string | null;
};

function normalizeTitle(value: string): string {
  return value
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9\s]+/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function titleTokens(value: string): string[] {
  return normalizeTitle(value)
    .split(' ')
    .filter((token) => token.length > 0);
}

/** Jaccard token overlap with a containment bonus for subtitle/edition suffixes. */
export function titleSimilarityScore(first: string, second: string): number {
  const a = titleTokens(first);
  const b = titleTokens(second);
  if (a.length === 0 || b.length === 0) return 0;
  const left = new Set(a);
  const right = new Set(b);
  let shared = 0;
  for (const token of left) {
    if (right.has(token)) shared += 1;
  }
  const union = new Set([...left, ...right]).size;
  const jaccard = union > 0 ? shared / union : 0;
  const normalizedA = normalizeTitle(first);
  const normalizedB = normalizeTitle(second);
  const containment =
    normalizedA.length > 0 &&
    normalizedB.length > 0 &&
    (normalizedA.includes(normalizedB) || normalizedB.includes(normalizedA))
      ? 1
      : 0;
  return jaccard + containment * 0.5;
}

export function isEpubBook(book: EpubCandidateBook): boolean {
  const raw = (book.format ?? '').trim().toLowerCase();
  if (raw !== '') return parseBookFormat(raw) === 'epub';
  return /\.epub$/i.test(book.filePath ?? '');
}

/**
 * EPUB books in the user's library ranked by title similarity to the
 * audiobook; ties keep the original library order so the picker is stable.
 */
export function rankEpubCandidates(
  books: readonly EpubCandidateBook[],
  audiobookTitle: string,
  excludeBookId?: string | null,
): RankedEpubCandidate[] {
  const candidates = books
    .filter((book) => book.id !== excludeBookId && isEpubBook(book))
    .map((book, index) => ({
      id: book.id,
      title: book.title,
      author: book.author ?? null,
      score: titleSimilarityScore(book.title, audiobookTitle),
      index,
    }));
  candidates.sort((first, second) => second.score - first.score || first.index - second.index);
  return candidates.map(({ id, title, author }) => ({ id, title, author }));
}

export type LinkedEpubChapterInput = {
  audioTrackIndex: number;
  audioTrackCount: number;
  positionMs: number;
  durationMs: number;
  totalElapsedMs: number;
  totalDurationMs: number;
  epubChapterCount: number;
  hasCues: boolean;
};

function clampChapter(value: number, count: number): number {
  if (!Number.isFinite(value) || count <= 0) return 0;
  return Math.min(Math.max(0, Math.floor(value)), count - 1);
}

/**
 * Maps the current audio position onto an EPUB spine chapter. Synchronized
 * transcript cues anchor the audio chapter directly ("matching chapter
 * index"); without cues (or when track counts diverge) the book's overall
 * progress fraction selects the proportional chapter.
 */
export function computeLinkedEpubChapterIndex(input: LinkedEpubChapterInput): number {
  const count = Math.max(1, Math.floor(input.epubChapterCount));
  if (!input.hasCues) {
    const total = Math.max(0, input.totalDurationMs);
    if (total > 0) {
      const fraction = Math.min(1, Math.max(0, input.totalElapsedMs / total));
      return clampChapter(fraction * count, count);
    }
    const trackDuration = Math.max(0, input.durationMs);
    const trackFraction =
      trackDuration > 0 ? Math.min(1, Math.max(0, input.positionMs / trackDuration)) : 0;
    const trackCount = Math.max(1, input.audioTrackCount);
    const overall = (Math.max(0, input.audioTrackIndex) + trackFraction) / trackCount;
    return clampChapter(overall * count, count);
  }
  const clampedTrack = clampChapter(Math.max(0, input.audioTrackIndex), count);
  if (input.audioTrackCount > 0 && input.epubChapterCount > 0) {
    const proportional = Math.floor((input.audioTrackIndex / input.audioTrackCount) * count);
    if (input.audioTrackCount > count && input.audioTrackIndex >= count) {
      return clampChapter(proportional, count);
    }
  }
  return clampedTrack;
}

function decodeHtmlEntities(value: string): string {
  return value
    .replace(/&nbsp;/gi, ' ')
    .replace(/&amp;/gi, '&')
    .replace(/&lt;/gi, '<')
    .replace(/&gt;/gi, '>')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;|&apos;/gi, "'")
    .replace(/&#x([0-9a-f]+);/gi, (_, hex: string) => {
      const code = Number.parseInt(hex, 16);
      return Number.isFinite(code) ? String.fromCodePoint(code) : '';
    })
    .replace(/&#(\d+);/g, (_, dec: string) => {
      const code = Number.parseInt(dec, 10);
      return Number.isFinite(code) ? String.fromCodePoint(code) : '';
    });
}

/** Converts an XHTML chapter into readable plain text, keeping paragraph breaks. */
export function epubChapterHtmlToText(html: string, maxChars = 20_000): string {
  const withoutNonProse = html
    .replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/<(script|style|noscript|template|head|title)\b[\s\S]*?<\/\1>/gi, ' ');
  const withBreaks = withoutNonProse
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<\/(p|div|h[1-6]|li|blockquote|section|article|tr)>/gi, '\n\n')
    .replace(/<[^>]+>/g, ' ');
  const collapsed = decodeHtmlEntities(withBreaks)
    .replace(/[ \t]+\n/g, '\n')
    .replace(/\n[ \t]+/g, '\n')
    .replace(/[ \t]{2,}/g, ' ')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
  return collapsed.length > maxChars ? collapsed.slice(0, maxChars) : collapsed;
}
