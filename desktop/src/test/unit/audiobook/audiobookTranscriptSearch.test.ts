import { describe, expect, it } from 'vitest';
import type { AudiobookCue } from '$lib/features/audiobook/audiobookCueParser';
import {
  findMatchingCueIndices,
  splitTextBySearchQuery,
} from '$lib/features/audiobook/audiobookTranscriptSearch';

const CUES: AudiobookCue[] = [
  { startMs: 0, endMs: 5_000, text: 'Call me Ishmael.' },
  { startMs: 5_000, endMs: 10_000, text: 'Some years ago, never mind how long.' },
  { startMs: 10_000, endMs: 15_000, text: 'Ishmael went to sea once more.' },
];

describe('audiobookTranscriptSearch', () => {
  it('finds matching cue indices case-insensitively and ignores blank queries', () => {
    expect(findMatchingCueIndices(CUES, 'ishmael')).toEqual([0, 2]);
    expect(findMatchingCueIndices(CUES, 'YEARS')).toEqual([1]);
    expect(findMatchingCueIndices(CUES, '   ')).toEqual([]);
    expect(findMatchingCueIndices(CUES, 'whale')).toEqual([]);
  });

  it('splits cue text into highlighted and non-highlighted segments', () => {
    expect(splitTextBySearchQuery('Call me Ishmael.', 'ishmael')).toEqual([
      { text: 'Call me ', match: false },
      { text: 'Ishmael', match: true },
      { text: '.', match: false },
    ]);
    expect(splitTextBySearchQuery('One two one', 'one')).toEqual([
      { text: 'One', match: true },
      { text: ' two ', match: false },
      { text: 'one', match: true },
    ]);
  });
});
