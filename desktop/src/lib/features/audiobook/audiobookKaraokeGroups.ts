import type { AudiobookWordTiming } from './audiobookCueParser';
import type { AudiobookHighlightRangeLike } from './audiobookHighlightRange';

export type KaraokePart = {
  key: string;
  text: string;
  charStart: number;
  charEnd: number;
  wordIndex: number | null;
  isWholeWord: boolean;
};

export type KaraokeGroup = {
  key: string;
  highlight: AudiobookHighlightRangeLike | null;
  parts: KaraokePart[];
};

type HighlightSpan = {
  start: number;
  end: number;
  highlight: AudiobookHighlightRangeLike;
};

function highlightSpans(
  cueText: string,
  highlights: ReadonlyArray<AudiobookHighlightRangeLike>,
  trackIndex: number,
  cueStartMs: number,
): HighlightSpan[] {
  const length = cueText.length;
  const spans: HighlightSpan[] = [];
  for (const highlight of highlights) {
    if (highlight.range.trackIndex !== trackIndex) continue;
    if (highlight.range.startMs !== cueStartMs) continue;
    let start = 0;
    let end = length;
    if (
      typeof highlight.range.charStart === 'number' &&
      typeof highlight.range.charEnd === 'number'
    ) {
      start = Math.min(length, Math.max(0, Math.trunc(highlight.range.charStart)));
      end = Math.min(length, Math.max(0, Math.trunc(highlight.range.charEnd)));
    }
    if (start > end) {
      const swap = start;
      start = end;
      end = swap;
    }
    if (end > start) spans.push({ start, end, highlight });
  }
  spans.sort((first, second) => first.start - second.start || second.end - first.end);
  const nonOverlapping: HighlightSpan[] = [];
  let cursor = 0;
  for (const span of spans) {
    if (span.start < cursor) continue;
    nonOverlapping.push(span);
    cursor = span.end;
  }
  return nonOverlapping;
}

function wordIndexAt(words: ReadonlyArray<AudiobookWordTiming>, charPos: number): number | null {
  for (let index = 0; index < words.length; index += 1) {
    const word = words[index]!;
    if (charPos >= word.charStart && charPos < word.charEnd) return index;
  }
  return null;
}

function splitParts(
  text: string,
  intervalStart: number,
  intervalEnd: number,
  words: ReadonlyArray<AudiobookWordTiming>,
  keyPrefix: string,
): KaraokePart[] {
  const cuts = new Set<number>([intervalStart, intervalEnd]);
  for (const word of words) {
    if (word.charStart > intervalStart && word.charStart < intervalEnd) cuts.add(word.charStart);
    if (word.charEnd > intervalStart && word.charEnd < intervalEnd) cuts.add(word.charEnd);
  }
  const sorted = Array.from(cuts).sort((a, b) => a - b);
  const parts: KaraokePart[] = [];
  for (let index = 0; index < sorted.length - 1; index += 1) {
    const start = sorted[index]!;
    const end = sorted[index + 1]!;
    if (end <= start) continue;
    const wordIndex = wordIndexAt(words, start);
    const word = wordIndex !== null ? words[wordIndex]! : null;
    parts.push({
      key: `${keyPrefix}-${index}-${start}`,
      text: text.slice(start, end),
      charStart: start,
      charEnd: end,
      wordIndex,
      isWholeWord: Boolean(
        word && word.charStart >= start && word.charEnd <= end && word.charStart === start,
      ),
    });
  }
  return parts;
}

export function buildKaraokeGroups(
  cueText: string,
  highlights: ReadonlyArray<AudiobookHighlightRangeLike>,
  trackIndex: number,
  cueStartMs: number,
  words: ReadonlyArray<AudiobookWordTiming>,
): KaraokeGroup[] {
  if (cueText.length === 0) return [];
  const spans = highlightSpans(cueText, highlights, trackIndex, cueStartMs);
  const intervals: Array<{
    start: number;
    end: number;
    highlight: AudiobookHighlightRangeLike | null;
  }> = [];
  let cursor = 0;
  for (const span of spans) {
    if (span.start > cursor) {
      intervals.push({ start: cursor, end: span.start, highlight: null });
    }
    intervals.push({ start: span.start, end: span.end, highlight: span.highlight });
    cursor = span.end;
  }
  if (cursor < cueText.length) {
    intervals.push({ start: cursor, end: cueText.length, highlight: null });
  }
  return intervals.map((interval, intervalIndex) => ({
    key: `group-${intervalIndex}-${interval.start}`,
    highlight: interval.highlight,
    parts: splitParts(cueText, interval.start, interval.end, words, `part-${intervalIndex}`),
  }));
}
