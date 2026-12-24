import { describe, expect, it } from 'vitest';
import {
  findActiveCueIndex,
  findActiveWordIndex,
  parseAudiobookCues,
  parseCueTimestampMs,
  parsePlainTextCues,
  parseWebVttCues,
  resolveCueWords,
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

  it('parses inline WebVTT word timestamps into clean text and exact word offsets', () => {
    const cues = parseWebVttCues(`WEBVTT

00:00:01.000 --> 00:00:05.000
La <00:00:01.350>mayoría <00:00:01.900>de <00:00:02.100>las <00:00:02.450>personas
`);
    expect(cues).toHaveLength(1);
    const cue = cues[0]!;
    expect(cue.text).toBe('La mayoría de las personas');
    expect(cue.words).toEqual([
      { text: 'La', startMs: 1000, endMs: 1350, charStart: 0, charEnd: 2 },
      { text: 'mayoría', startMs: 1350, endMs: 1900, charStart: 3, charEnd: 10 },
      { text: 'de', startMs: 1900, endMs: 2100, charStart: 11, charEnd: 13 },
      { text: 'las', startMs: 2100, endMs: 2450, charStart: 14, charEnd: 17 },
      { text: 'personas', startMs: 2450, endMs: 5000, charStart: 18, charEnd: 26 },
    ]);
  });

  it('keeps inline word timing when markup and entities coexist', () => {
    const cues = parseWebVttCues(`WEBVTT

00:00:00.000 --> 00:00:03.000
<v Narrator>Rock &amp; <00:00:01.000><b>roll</b> <00:00:02.000>now
`);
    const cue = cues[0]!;
    expect(cue.text).toBe('Rock & roll now');
    expect(cue.words?.map((word) => [word.text, word.startMs, word.endMs])).toEqual([
      ['Rock', 0, 800],
      ['&', 800, 1000],
      ['roll', 1000, 2000],
      ['now', 2000, 3000],
    ]);
  });

  it('resolves proportional words with punctuation pause weights when no inline tags exist', () => {
    const cue = { startMs: 0, endMs: 10_000, text: 'Hi, there. Longer word!' };
    const words = resolveCueWords(cue);
    expect(words).toEqual([
      { text: 'Hi,', startMs: 0, endMs: 1600, charStart: 0, charEnd: 3 },
      { text: 'there.', startMs: 1600, endMs: 4800, charStart: 4, charEnd: 10 },
      { text: 'Longer', startMs: 4800, endMs: 7200, charStart: 11, charEnd: 17 },
      { text: 'word!', startMs: 7200, endMs: 10_000, charStart: 18, charEnd: 23 },
    ]);
    expect(resolveCueWords({ startMs: 0, endMs: 1000, text: '   ' })).toEqual([]);
    expect(
      resolveCueWords({
        startMs: 0,
        endMs: 1000,
        text: 'One two',
        words: [{ text: 'One', startMs: 10, endMs: 20, charStart: 0, charEnd: 3 }],
      }),
    ).toHaveLength(1);
  });

  it('finds the active word for a position and returns -1 outside word ranges', () => {
    const words = resolveCueWords({
      startMs: 1000,
      endMs: 5000,
      text: 'La mayoría de las personas',
      words: [
        { text: 'La', startMs: 1000, endMs: 1350, charStart: 0, charEnd: 2 },
        { text: 'mayoría', startMs: 1350, endMs: 1900, charStart: 3, charEnd: 10 },
        { text: 'de', startMs: 1900, endMs: 2100, charStart: 11, charEnd: 13 },
        { text: 'las', startMs: 2100, endMs: 2450, charStart: 14, charEnd: 17 },
        { text: 'personas', startMs: 2450, endMs: 5000, charStart: 18, charEnd: 26 },
      ],
    });
    expect(findActiveWordIndex(words, 999)).toBe(-1);
    expect(findActiveWordIndex(words, 1000)).toBe(0);
    expect(findActiveWordIndex(words, 1349)).toBe(0);
    expect(findActiveWordIndex(words, 1350)).toBe(1);
    expect(findActiveWordIndex(words, 2450)).toBe(4);
    expect(findActiveWordIndex(words, 4999)).toBe(4);
    expect(findActiveWordIndex(words, 5000)).toBe(-1);
    expect(findActiveWordIndex([], 1000)).toBe(-1);
  });
});
