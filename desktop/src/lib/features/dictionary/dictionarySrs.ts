import type { DictionaryWordDto } from '$lib/shared/types';
import { isComplete, type CompletenessInput } from '$lib/features/dictionary/dictionaryEntry';

export type ReviewRating = 'again' | 'good' | 'easy';
export type ReviewMode = 'standard' | 'cloze' | 'reverse';

export const SRS_MAX_STAGE = 5;

/** Leitner 0-5 intervals in days by target stage (shared with Android & Supabase). */
export const SRS_INTERVAL_DAYS: Readonly<Record<number, number>> = {
  0: 0,
  1: 1,
  2: 3,
  3: 7,
  4: 14,
  5: 30,
};

const DAY_MS = 24 * 60 * 60 * 1000;

export interface NextReviewResult {
  srsStage: number;
  nextReviewAt: string;
  lastReviewedAt: string;
  intervalDays: number;
}

function clampStage(stage: number | null | undefined): number {
  if (typeof stage !== 'number' || !Number.isFinite(stage)) return 0;
  return Math.max(0, Math.min(SRS_MAX_STAGE, Math.trunc(stage)));
}

/**
 * Pure Leitner 0-5 transition for a single review rating.
 * - `'again'`: stage resets to 0, due immediately (`nowIso`).
 * - `'good'`: stage advances by +1 (clamped to 5), due in `SRS_INTERVAL_DAYS[newStage]` days.
 * - `'easy'`: stage advances by +2 (clamped to 5), due in `SRS_INTERVAL_DAYS[newStage]` days.
 */
export function computeNextReview(
  currentStage: number | null | undefined,
  rating: ReviewRating,
  nowMs: number = Date.now(),
): NextReviewResult {
  const base = clampStage(currentStage);
  const nowIso = new Date(nowMs).toISOString();

  if (rating === 'again') {
    return {
      srsStage: 0,
      nextReviewAt: nowIso,
      lastReviewedAt: nowIso,
      intervalDays: SRS_INTERVAL_DAYS[0],
    };
  }

  const delta = rating === 'easy' ? 2 : 1;
  const srsStage = Math.min(base + delta, SRS_MAX_STAGE);
  const intervalDays = SRS_INTERVAL_DAYS[srsStage];
  const nextReviewAt = new Date(nowMs + intervalDays * DAY_MS).toISOString();

  return {
    srsStage,
    nextReviewAt,
    lastReviewedAt: nowIso,
    intervalDays,
  };
}

/**
 * A word is due for review when `nextReviewAt` is null/absent, unparseable, or `<= nowMs`.
 */
export function isDueForReview(
  word: Pick<DictionaryWordDto, 'nextReviewAt'>,
  nowMs: number = Date.now(),
): boolean {
  if (word.nextReviewAt == null) return true;
  const parsed = Date.parse(word.nextReviewAt);
  if (!Number.isFinite(parsed)) return true;
  return parsed <= nowMs;
}

export function countDueWords(
  words: readonly Pick<DictionaryWordDto, 'nextReviewAt'>[],
  nowMs: number = Date.now(),
): number {
  let count = 0;
  for (const word of words) {
    if (isDueForReview(word, nowMs)) count += 1;
  }
  return count;
}

function parseTimestampOrNull(iso: string | null | undefined): number | null {
  if (iso == null) return null;
  const parsed = Date.parse(iso);
  return Number.isFinite(parsed) ? parsed : null;
}

/**
 * Builds the Leitner review queue.
 * - When `includeAll` is false (default), includes only words due at `nowMs`.
 * - When `bookIdFilter` is a non-empty string, restricts the queue to words captured from that book.
 * - Sorted by `srsStage ?? 0` ASC, then `nextReviewAt` ASC (nulls first), then `createdAt` ASC.
 */
export function buildReviewQueue<
  T extends Pick<DictionaryWordDto, 'srsStage' | 'nextReviewAt' | 'createdAt'> &
    Partial<Pick<DictionaryWordDto, 'sourceBookId'>>,
>(
  words: readonly T[],
  nowMs: number = Date.now(),
  includeAll = false,
  bookIdFilter?: string | null,
): T[] {
  const activeBookFilter =
    typeof bookIdFilter === 'string' && bookIdFilter.trim().length > 0 ? bookIdFilter.trim() : null;

  const byBook = activeBookFilter
    ? words.filter((word) => word.sourceBookId === activeBookFilter)
    : words;

  const filtered = includeAll ? [...byBook] : byBook.filter((word) => isDueForReview(word, nowMs));

  return filtered.sort((a, b) => {
    const stageDiff = clampStage(a.srsStage) - clampStage(b.srsStage);
    if (stageDiff !== 0) return stageDiff;

    const aNext = parseTimestampOrNull(a.nextReviewAt);
    const bNext = parseTimestampOrNull(b.nextReviewAt);
    if (aNext === null && bNext !== null) return -1;
    if (aNext !== null && bNext === null) return 1;
    if (aNext !== null && bNext !== null && aNext !== bNext) return aNext - bNext;

    const aCreated = parseTimestampOrNull(a.createdAt);
    const bCreated = parseTimestampOrNull(b.createdAt);
    if (aCreated !== null && bCreated !== null && aCreated !== bCreated) {
      return aCreated - bCreated;
    }
    return (a.createdAt ?? '').localeCompare(b.createdAt ?? '');
  });
}

/** Preview interval in days if the user picks `rating` from `currentStage`. */
export function nextIntervalDaysForRating(
  currentStage: number | null | undefined,
  rating: ReviewRating,
): number {
  return computeNextReview(currentStage, rating, 0).intervalDays;
}

/** Short interval label for review action buttons (e.g. `0d` / custom `nowLabel`, `1d`, `3d`, `30d`). */
export function formatNextIntervalLabel(days: number, nowLabel = '0d'): string {
  if (!Number.isFinite(days) || days <= 0) return nowLabel;
  return `${Math.trunc(days)}d`;
}

// ─── Cloze masking (accent-aware & Unicode-aware) ─────────────────────────

const COMBINING_MARKS = /[\u0300-\u036f]/g;
const WORD_CHAR = /[\p{L}\p{N}]/u;
const CLOZE_BLANK = '______';

function normalizeForMatch(text: string): string {
  return text.normalize('NFD').replace(COMBINING_MARKS, '').toLowerCase();
}

interface IndexedChar {
  norm: string;
  origStart: number;
  origEnd: number;
}

/**
 * Splits `text` into base-character spans (grouping any trailing combining
 * diacritical marks with their base character) and pairs each span with its
 * accent-stripped lowercase representation.
 */
function buildNormalizedIndex(text: string): IndexedChar[] {
  const out: IndexedChar[] = [];
  let i = 0;
  while (i < text.length) {
    const start = i;
    const cp = text.codePointAt(i)!;
    const step = cp > 0xffff ? 2 : 1;
    i += step;

    // Group trailing combining marks (U+0300..U+036F) into the same span.
    while (i < text.length) {
      const nextCp = text.codePointAt(i)!;
      if (nextCp >= 0x0300 && nextCp <= 0x036f) {
        i += 1;
      } else {
        break;
      }
    }

    const slice = text.slice(start, i);
    const norm = normalizeForMatch(slice);
    // A single precomposed character normally produces 1 normalized char;
    // handle multi-char lowercasing (e.g. 'ß' or 'İ') by emitting each char
    // mapped to the same original span.
    for (const ch of norm) {
      out.push({ norm: ch, origStart: start, origEnd: i });
    }
  }
  return out;
}

function findWordMatchRanges(quote: string, word: string): Array<[number, number]> {
  const normWord = normalizeForMatch(word.trim());
  if (!quote || normWord.length === 0) return [];

  const indexed = buildNormalizedIndex(quote);
  const normQuote = indexed.map((entry) => entry.norm).join('');
  const wordLen = normWord.length;

  const ranges: Array<[number, number]> = [];
  let pos = 0;
  while (pos <= normQuote.length - wordLen) {
    const found = normQuote.indexOf(normWord, pos);
    if (found === -1) break;

    const beforeOk = found === 0 || !WORD_CHAR.test(indexed[found - 1].norm);
    const afterIdx = found + wordLen;
    const afterOk = afterIdx >= indexed.length || !WORD_CHAR.test(indexed[afterIdx].norm);

    if (beforeOk && afterOk) {
      ranges.push([indexed[found].origStart, indexed[afterIdx - 1].origEnd]);
      pos = afterIdx;
    } else {
      pos = found + 1;
    }
  }

  return ranges;
}

export interface QuoteSegment {
  text: string;
  matched: boolean;
}

/**
 * Splits `quote` into plain and matched segments for highlighting every
 * whole-word occurrence of `word` using case-insensitive, diacritic-aware
 * Unicode matching.
 */
export function splitQuoteByWord(quote: string, word: string): QuoteSegment[] {
  const ranges = findWordMatchRanges(quote, word);
  if (ranges.length === 0) {
    return [{ text: quote, matched: false }];
  }

  const segments: QuoteSegment[] = [];
  let cursor = 0;
  for (const [start, end] of ranges) {
    if (start < cursor) continue;
    if (start > cursor) {
      segments.push({ text: quote.slice(cursor, start), matched: false });
    }
    segments.push({ text: quote.slice(start, end), matched: true });
    cursor = end;
  }
  if (cursor < quote.length) {
    segments.push({ text: quote.slice(cursor), matched: false });
  }
  return segments;
}

/**
 * Replaces every whole-word occurrence of `word` inside `quote` with `'______'`
 * using case-insensitive, accent-insensitive Unicode matching.
 */
export function maskWordInQuote(quote: string, word: string): string {
  const ranges = findWordMatchRanges(quote, word);
  if (ranges.length === 0) return quote;

  let result = '';
  let cursor = 0;
  for (const [start, end] of ranges) {
    if (start < cursor) continue;
    result += quote.slice(cursor, start) + CLOZE_BLANK;
    cursor = end;
  }
  result += quote.slice(cursor);
  return result;
}

/**
 * Returns `true` when the word has a captured `quote` containing at least one
 * matchable occurrence of `word` suitable for cloze review mode.
 */
export function canUseCloze(entry: Pick<DictionaryWordDto, 'word' | 'quote'>): boolean {
  if (!entry.quote || !entry.word) return false;
  const trimmedQuote = entry.quote.trim();
  const trimmedWord = entry.word.trim();
  if (trimmedQuote.length === 0 || trimmedWord.length === 0) return false;
  return maskWordInQuote(trimmedQuote, trimmedWord) !== trimmedQuote;
}

// ─── Vocabulary mastery & review streak ───────────────────────────────────

export interface VocabularyMasteryStats {
  total: number;
  newCount: number;
  learningCount: number;
  masteredCount: number;
  dueCount: number;
  incompleteCount: number;
}

export type MasteryInput = Pick<DictionaryWordDto, 'srsStage' | 'nextReviewAt'> & CompletenessInput;

/**
 * Computes mastery stage distribution, due count, and incomplete entry count.
 * - `newCount`: stage 0
 * - `learningCount`: stages 1..3
 * - `masteredCount`: stages 4..5
 */
export function computeVocabularyMastery(
  words: readonly MasteryInput[],
  nowMs: number = Date.now(),
): VocabularyMasteryStats {
  let newCount = 0;
  let learningCount = 0;
  let masteredCount = 0;
  let dueCount = 0;
  let incompleteCount = 0;

  for (const word of words) {
    const stage = clampStage(word.srsStage);
    if (stage === 0) {
      newCount += 1;
    } else if (stage <= 3) {
      learningCount += 1;
    } else {
      masteredCount += 1;
    }

    if (isDueForReview(word, nowMs)) {
      dueCount += 1;
    }
    if (!isComplete(word)) {
      incompleteCount += 1;
    }
  }

  return {
    total: words.length,
    newCount,
    learningCount,
    masteredCount,
    dueCount,
    incompleteCount,
  };
}

function toLocalCalendarKey(date: Date): string {
  const y = date.getFullYear();
  const m = String(date.getMonth() + 1).padStart(2, '0');
  const d = String(date.getDate()).padStart(2, '0');
  return `${y}-${m}-${d}`;
}

/**
 * Counts consecutive local calendar days ending today or yesterday that have
 * at least one word with a valid `lastReviewedAt` timestamp.
 */
export function computeReviewStreakDays(
  words: readonly Pick<DictionaryWordDto, 'lastReviewedAt'>[],
  nowMs: number = Date.now(),
): number {
  const reviewedDays = new Set<string>();
  for (const word of words) {
    const parsed = parseTimestampOrNull(word.lastReviewedAt);
    if (parsed === null) continue;
    reviewedDays.add(toLocalCalendarKey(new Date(parsed)));
  }

  if (reviewedDays.size === 0) return 0;

  const now = new Date(nowMs);
  // Anchor at local noon so stepping back by 1 calendar day is immune to DST shifts.
  const cursor = new Date(now.getFullYear(), now.getMonth(), now.getDate(), 12, 0, 0, 0);

  if (!reviewedDays.has(toLocalCalendarKey(cursor))) {
    cursor.setDate(cursor.getDate() - 1);
    if (!reviewedDays.has(toLocalCalendarKey(cursor))) {
      return 0;
    }
  }

  let streak = 0;
  while (reviewedDays.has(toLocalCalendarKey(cursor))) {
    streak += 1;
    cursor.setDate(cursor.getDate() - 1);
  }
  return streak;
}
