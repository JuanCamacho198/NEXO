import { describe, expect, it } from 'vitest';
import {
  buildCueHighlightSegments,
  decodeAudiobookHighlightRange,
  encodeAudiobookHighlightRange,
  formatAudiobookHighlightTimestamp,
} from '$lib/features/audiobook/audiobookHighlightRange';

describe('audiobookHighlightRange encode/decode', () => {
  it('encodes and decodes a whole-cue range', () => {
    const range = { trackIndex: 2, startMs: 10_000, endMs: 25_000 };
    const encoded = encodeAudiobookHighlightRange(range);
    expect(encoded).toBe('audio:2:10000-25000');
    expect(decodeAudiobookHighlightRange(encoded)).toEqual(range);
  });

  it('encodes and decodes a sub-cue range with character offsets', () => {
    const range = { trackIndex: 0, startMs: 1_500, endMs: 4_200, charStart: 6, charEnd: 14 };
    const encoded = encodeAudiobookHighlightRange(range);
    expect(encoded).toBe('audio:0:1500-4200:6-14');
    expect(decodeAudiobookHighlightRange(encoded)).toEqual(range);
  });

  it('omits the character suffix when only one side is present', () => {
    expect(
      encodeAudiobookHighlightRange({
        trackIndex: 1,
        startMs: 0,
        endMs: 500,
        charStart: 3,
      }),
    ).toBe('audio:1:0-500');
    expect(decodeAudiobookHighlightRange('audio:1:0-500:3')).toBeNull();
  });

  it('normalizes negative, fractional and inverted values when encoding', () => {
    expect(
      encodeAudiobookHighlightRange({
        trackIndex: -2.9,
        startMs: 900.7,
        endMs: 100.2,
        charStart: 12.8,
        charEnd: 4.1,
      }),
    ).toBe('audio:0:100-900:4-12');
  });

  it('returns null for malformed or non-audio values', () => {
    expect(decodeAudiobookHighlightRange(null)).toBeNull();
    expect(decodeAudiobookHighlightRange(undefined)).toBeNull();
    expect(decodeAudiobookHighlightRange('')).toBeNull();
    expect(decodeAudiobookHighlightRange('epubcfi(/6/4!32/2/4:0)')).toBeNull();
    expect(decodeAudiobookHighlightRange('audio:0:100')).toBeNull();
    expect(decodeAudiobookHighlightRange('audio:0:100-')).toBeNull();
    expect(decodeAudiobookHighlightRange('audio:-1:0-100')).toBeNull();
    expect(decodeAudiobookHighlightRange('audio:0:1.5-100')).toBeNull();
    expect(decodeAudiobookHighlightRange('audio:0:200-100')).toBeNull();
    expect(decodeAudiobookHighlightRange('audio:0:100-200:10-5')).toBeNull();
    expect(decodeAudiobookHighlightRange('audio:0:100-200:5-')).toBeNull();
    expect(decodeAudiobookHighlightRange('audio:0:100-200:5-6:7')).toBeNull();
    expect(decodeAudiobookHighlightRange(' audio:0:100-200 ')).toEqual({
      trackIndex: 0,
      startMs: 100,
      endMs: 200,
    });
  });

  it('formats timestamps as mm:ss and h:mm:ss', () => {
    expect(formatAudiobookHighlightTimestamp(0)).toBe('00:00');
    expect(formatAudiobookHighlightTimestamp(252_000)).toBe('04:12');
    expect(formatAudiobookHighlightTimestamp(3_723_000)).toBe('1:02:03');
    expect(formatAudiobookHighlightTimestamp(-50)).toBe('00:00');
    expect(formatAudiobookHighlightTimestamp(Number.NaN)).toBe('00:00');
  });
});

describe('buildCueHighlightSegments', () => {
  const cueText = 'The quick brown fox jumps';
  const highlightId = 'h1';
  const baseHighlight = {
    id: highlightId,
    text: 'brown',
    color: '#4ADE80',
    range: { trackIndex: 0, startMs: 1_000, endMs: 2_000, charStart: 10, charEnd: 15 },
  };

  it('splits a cue around a saved sub-range highlight', () => {
    const segments = buildCueHighlightSegments(cueText, [baseHighlight], 0, 1_000);
    expect(segments.map((segment) => segment.text).join('')).toBe(cueText);
    expect(segments.find((segment) => segment.highlightId === highlightId)).toMatchObject({
      text: 'brown',
      color: '#4ADE80',
    });
  });

  it('highlights the whole cue when the range has no character offsets', () => {
    const segments = buildCueHighlightSegments(
      cueText,
      [
        {
          ...baseHighlight,
          text: cueText,
          range: { trackIndex: 0, startMs: 1_000, endMs: 2_000 },
        },
      ],
      0,
      1_000,
    );
    expect(segments).toEqual([
      { key: 'hl-h1-0', text: cueText, highlightId: highlightId, color: '#4ADE80' },
    ]);
  });

  it('ignores highlights from another track or cue and coalesces overlaps', () => {
    const segments = buildCueHighlightSegments(
      cueText,
      [
        { ...baseHighlight, id: 'other-track', range: { ...baseHighlight.range, trackIndex: 1 } },
        { ...baseHighlight, id: 'other-cue', range: { ...baseHighlight.range, startMs: 99_000 } },
        {
          ...baseHighlight,
          id: 'first',
          range: { ...baseHighlight.range, charStart: 4, charEnd: 20 },
        },
        {
          ...baseHighlight,
          id: 'overlap',
          range: { ...baseHighlight.range, charStart: 10, charEnd: 15 },
        },
      ],
      0,
      1_000,
    );
    expect(segments.map((segment) => segment.text).join('')).toBe(cueText);
    expect(
      segments.filter((segment) => segment.highlightId).map((segment) => segment.highlightId),
    ).toEqual(['first']);
  });
});
