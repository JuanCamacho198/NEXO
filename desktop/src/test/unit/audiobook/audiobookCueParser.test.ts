import { describe, expect, it } from 'vitest';
import {
  findActiveCueIndex,
  parseAudiobookCues,
  parseCueTimestampMs,
  parsePlainTextCues,
  parseWebVttCues,
} from '$lib/features/audiobook/audiobookCueParser';

describe('audiobookCueParser', () => {
  it('parses WebVTT timestamps, cue identifiers, settings and markup', () => {
    expect(parseCueTimestampMs('00:01.500')).toBe(1500);
    expect(parseCueTimestampMs('01:02:03.250')).toBe(3_723_250);

    const cues = parseWebVttCues(`WEBVTT

intro
00:00:01.000 --> 00:00:04.500 line:90%
<v Narrator>Chapter one <b>begins</b>.

00:05.000 --> 00:08.000
Second sentence &amp; more.

NOTE ignored note
`);
    expect(cues).toEqual([
      { startMs: 1000, endMs: 4500, text: 'Chapter one begins.' },
      { startMs: 5000, endMs: 8000, text: 'Second sentence & more.' },
    ]);
  });

  it('parses JSON cue arrays ({ startMs, endMs, text })', () => {
    const cues = parseAudiobookCues(
      JSON.stringify([
        { startMs: 0, endMs: 2000, text: 'First' },
        { startMs: 2000, endMs: 5000, text: 'Second' },
      ]),
    );
    expect(cues).toHaveLength(2);
    expect(cues[1]).toEqual({ startMs: 2000, endMs: 5000, text: 'Second' });
  });

  it('falls back to proportional paragraphs when plain text has no timestamps', () => {
    const cues = parsePlainTextCues('Short.\n\nA much longer paragraph here.', 10_000);
    expect(cues).toHaveLength(2);
    expect(cues[0]!.startMs).toBe(0);
    expect(cues[0]!.endMs).toBeLessThan(cues[1]!.endMs);
    expect(cues[1]!.endMs).toBe(10_000);
    expect(cues[0]!.endMs / 10_000).toBeLessThan(0.4);
  });

  it('splits a single plain-text block into sentence cues', () => {
    const cues = parseAudiobookCues('One sentence. Two sentences! Three?', { durationMs: 9000 });
    expect(cues.map((cue) => cue.text)).toEqual(['One sentence.', 'Two sentences!', 'Three?']);
    expect(cues[0]!.startMs).toBe(0);
    expect(cues[2]!.endMs).toBe(9000);
  });

  it('finds the active cue and keeps the last started cue through gaps', () => {
    const cues = [
      { startMs: 0, endMs: 1000, text: 'a' },
      { startMs: 2000, endMs: 3000, text: 'b' },
    ];
    expect(findActiveCueIndex(cues, 500)).toBe(0);
    expect(findActiveCueIndex(cues, 1500)).toBe(0);
    expect(findActiveCueIndex(cues, 2500)).toBe(1);
    expect(findActiveCueIndex(cues, 4000)).toBe(1);
  });
});
