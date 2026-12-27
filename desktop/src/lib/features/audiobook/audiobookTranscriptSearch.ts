import type { AudiobookCue } from './audiobookCueParser';

export type TranscriptSearchSegment = {
  text: string;
  match: boolean;
};

/**
 * Returns the 0-based indices of cues whose text contains `query` (case-insensitive).
 */
export function findMatchingCueIndices(
  cues: ReadonlyArray<Pick<AudiobookCue, 'text'>>,
  query: string,
): number[] {
  const needle = query.trim().toLowerCase();
  if (needle === '') return [];
  const matches: number[] = [];
  for (let index = 0; index < cues.length; index += 1) {
    if ((cues[index]?.text ?? '').toLowerCase().includes(needle)) {
      matches.push(index);
    }
  }
  return matches;
}

/**
 * Splits `text` into contiguous non-matching and matching segments for highlighting.
 */
export function splitTextBySearchQuery(text: string, query: string): TranscriptSearchSegment[] {
  const needle = query.trim();
  if (needle === '' || text === '') {
    return text === '' ? [] : [{ text, match: false }];
  }
  const lowerText = text.toLowerCase();
  const lowerNeedle = needle.toLowerCase();
  const segments: TranscriptSearchSegment[] = [];
  let cursor = 0;
  while (cursor < text.length) {
    const found = lowerText.indexOf(lowerNeedle, cursor);
    if (found === -1) {
      segments.push({ text: text.slice(cursor), match: false });
      break;
    }
    if (found > cursor) {
      segments.push({ text: text.slice(cursor, found), match: false });
    }
    segments.push({ text: text.slice(found, found + needle.length), match: true });
    cursor = found + needle.length;
  }
  return segments;
}
