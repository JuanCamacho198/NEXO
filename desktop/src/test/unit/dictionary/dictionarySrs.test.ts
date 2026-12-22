import { describe, expect, it } from 'vitest';
import {
  SRS_INTERVAL_DAYS,
  SRS_MAX_STAGE,
  buildReviewQueue,
  canUseCloze,
  computeNextReview,
  computeReviewStreakDays,
  computeVocabularyMastery,
  countDueWords,
  formatNextIntervalLabel,
  isDueForReview,
  maskWordInQuote,
  nextIntervalDaysForRating,
  splitQuoteByWord,
} from '$lib/features/dictionary/dictionarySrs';

const BASE_NOW_ISO = '2026-09-19T12:00:00.000Z';
const BASE_NOW_MS = Date.parse(BASE_NOW_ISO);
const DAY_MS = 24 * 60 * 60 * 1000;

describe('dictionarySrs — Leitner 0-5 constants', () => {
  it('matches the shared 0-5 interval table in days', () => {
    expect(SRS_MAX_STAGE).toBe(5);
    expect(SRS_INTERVAL_DAYS).toEqual({
      0: 0,
      1: 1,
      2: 3,
      3: 7,
      4: 14,
      5: 30,
    });
  });
});

describe('computeNextReview', () => {
  it('resets stage to 0 and schedules immediately on "again"', () => {
    const result = computeNextReview(4, 'again', BASE_NOW_MS);
    expect(result).toEqual({
      srsStage: 0,
      nextReviewAt: BASE_NOW_ISO,
      lastReviewedAt: BASE_NOW_ISO,
      intervalDays: 0,
    });
  });

  it('advances stage by +1 on "good" and schedules by target stage interval', () => {
    const cases: Array<[number | null | undefined, number, number]> = [
      [null, 1, 1],
      [undefined, 1, 1],
      [0, 1, 1],
      [1, 2, 3],
      [2, 3, 7],
      [3, 4, 14],
      [4, 5, 30],
      [5, 5, 30],
    ];

    for (const [start, expectedStage, expectedDays] of cases) {
      const result = computeNextReview(start, 'good', BASE_NOW_MS);
      expect(result).toEqual({
        srsStage: expectedStage,
        nextReviewAt: new Date(BASE_NOW_MS + expectedDays * DAY_MS).toISOString(),
        lastReviewedAt: BASE_NOW_ISO,
        intervalDays: expectedDays,
      });
    }
  });

  it('advances stage by +2 on "easy" (clamped at 5) and schedules by target stage interval', () => {
    const cases: Array<[number | null | undefined, number, number]> = [
      [null, 2, 3],
      [0, 2, 3],
      [1, 3, 7],
      [2, 4, 14],
      [3, 5, 30],
      [4, 5, 30],
      [5, 5, 30],
    ];

    for (const [start, expectedStage, expectedDays] of cases) {
      const result = computeNextReview(start, 'easy', BASE_NOW_MS);
      expect(result).toEqual({
        srsStage: expectedStage,
        nextReviewAt: new Date(BASE_NOW_MS + expectedDays * DAY_MS).toISOString(),
        lastReviewedAt: BASE_NOW_ISO,
        intervalDays: expectedDays,
      });
    }
  });

  it('clamps negative, out-of-range, and NaN stages safely', () => {
    expect(computeNextReview(-3, 'good', BASE_NOW_MS).srsStage).toBe(1);
    expect(computeNextReview(99, 'good', BASE_NOW_MS).srsStage).toBe(5);
    expect(computeNextReview(Number.NaN, 'easy', BASE_NOW_MS).srsStage).toBe(2);
  });
});

describe('isDueForReview & countDueWords', () => {
  it('treats null, undefined, invalid dates, and timestamps <= now as due', () => {
    expect(isDueForReview({ nextReviewAt: null }, BASE_NOW_MS)).toBe(true);
    expect(isDueForReview({ nextReviewAt: undefined }, BASE_NOW_MS)).toBe(true);
    expect(isDueForReview({ nextReviewAt: 'not-a-date' }, BASE_NOW_MS)).toBe(true);
    expect(isDueForReview({ nextReviewAt: BASE_NOW_ISO }, BASE_NOW_MS)).toBe(true);
    expect(
      isDueForReview({ nextReviewAt: new Date(BASE_NOW_MS - 1000).toISOString() }, BASE_NOW_MS),
    ).toBe(true);
    expect(
      isDueForReview({ nextReviewAt: new Date(BASE_NOW_MS + 1000).toISOString() }, BASE_NOW_MS),
    ).toBe(false);
  });

  it('counts only due words', () => {
    const words = [
      { nextReviewAt: null },
      { nextReviewAt: BASE_NOW_ISO },
      { nextReviewAt: new Date(BASE_NOW_MS + DAY_MS).toISOString() },
      { nextReviewAt: 'invalid' },
    ];
    expect(countDueWords(words, BASE_NOW_MS)).toBe(3);
  });
});

describe('buildReviewQueue', () => {
  const mk = (
    id: string,
    srsStage: number | null | undefined,
    nextReviewAt: string | null | undefined,
    createdAt: string,
  ) => ({ id, srsStage, nextReviewAt, createdAt });

  it('filters to due words by default and sorts by srsStage ASC, nextReviewAt ASC (nulls first), createdAt ASC', () => {
    const words = [
      mk('future', 0, new Date(BASE_NOW_MS + DAY_MS).toISOString(), '2026-09-01T00:00:00.000Z'),
      mk('stage2-due', 2, '2026-09-18T00:00:00.000Z', '2026-09-01T00:00:00.000Z'),
      mk('stage0-dated', 0, '2026-09-17T00:00:00.000Z', '2026-09-01T00:00:00.000Z'),
      mk('stage0-null-later', null, null, '2026-09-05T00:00:00.000Z'),
      mk('stage0-null-earlier', 0, null, '2026-09-02T00:00:00.000Z'),
      mk('stage1-earlier', 1, '2026-09-18T00:00:00.000Z', '2026-09-01T00:00:00.000Z'),
      mk('stage1-later', 1, '2026-09-19T00:00:00.000Z', '2026-09-01T00:00:00.000Z'),
    ];

    const queue = buildReviewQueue(words, BASE_NOW_MS);
    expect(queue.map((w) => w.id)).toEqual([
      'stage0-null-earlier',
      'stage0-null-later',
      'stage0-dated',
      'stage1-earlier',
      'stage1-later',
      'stage2-due',
    ]);
  });

  it('includes non-due words when includeAll is true', () => {
    const words = [
      mk('future', 0, new Date(BASE_NOW_MS + DAY_MS).toISOString(), '2026-09-01T00:00:00.000Z'),
      mk('due', 0, null, '2026-09-02T00:00:00.000Z'),
    ];

    const queue = buildReviewQueue(words, BASE_NOW_MS, true);
    expect(queue.map((w) => w.id)).toEqual(['due', 'future']);
  });
});

describe('nextIntervalDaysForRating & formatNextIntervalLabel', () => {
  it('previews interval days for each rating and formats compact labels', () => {
    expect(nextIntervalDaysForRating(0, 'again')).toBe(0);
    expect(nextIntervalDaysForRating(0, 'good')).toBe(1);
    expect(nextIntervalDaysForRating(0, 'easy')).toBe(3);
    expect(nextIntervalDaysForRating(4, 'easy')).toBe(30);

    expect(formatNextIntervalLabel(0)).toBe('0d');
    expect(formatNextIntervalLabel(0, 'Now')).toBe('Now');
    expect(formatNextIntervalLabel(1)).toBe('1d');
    expect(formatNextIntervalLabel(14)).toBe('14d');
  });
});

describe('buildReviewQueue — bookIdFilter', () => {
  it('filters queue by sourceBookId when bookIdFilter is provided', () => {
    const words = [
      {
        id: 'w1',
        srsStage: 0,
        nextReviewAt: null,
        createdAt: '2026-09-01T00:00:00.000Z',
        sourceBookId: 'book-a',
      },
      {
        id: 'w2',
        srsStage: 0,
        nextReviewAt: null,
        createdAt: '2026-09-02T00:00:00.000Z',
        sourceBookId: 'book-b',
      },
      {
        id: 'w3',
        srsStage: 1,
        nextReviewAt: null,
        createdAt: '2026-09-03T00:00:00.000Z',
        sourceBookId: 'book-a',
      },
      {
        id: 'w4',
        srsStage: 0,
        nextReviewAt: null,
        createdAt: '2026-09-04T00:00:00.000Z',
        sourceBookId: null,
      },
    ];

    expect(buildReviewQueue(words, BASE_NOW_MS, false, 'book-a').map((w) => w.id)).toEqual([
      'w1',
      'w3',
    ]);
    expect(buildReviewQueue(words, BASE_NOW_MS, false, null).map((w) => w.id)).toEqual([
      'w1',
      'w2',
      'w4',
      'w3',
    ]);
  });
});

describe('maskWordInQuote & canUseCloze', () => {
  it('masks case-insensitively and accent-insensitively on whole-word boundaries', () => {
    expect(maskWordInQuote('Era un amor efímero y breve.', 'efimero')).toBe(
      'Era un amor ______ y breve.',
    );
    expect(maskWordInQuote('¡EFÍMERO! Todo lo efimero pasa.', 'Efímero')).toBe(
      '¡______! Todo lo ______ pasa.',
    );
  });

  it('handles decomposed NFD accents without corrupting surrounding text', () => {
    const decomposedQuote = 'El cafe\u0301 estaba caliente.';
    expect(maskWordInQuote(decomposedQuote, 'café')).toBe('El ______ estaba caliente.');
  });

  it('does not mask substrings inside larger words', () => {
    const quote = 'El árbol crecía cerca del arroyo.';
    expect(maskWordInQuote(quote, 'ar')).toBe(quote);
    expect(canUseCloze({ word: 'ar', quote })).toBe(false);
  });

  it('reports canUseCloze accurately', () => {
    expect(canUseCloze({ word: 'efímero', quote: 'Un destello efimero en la noche.' })).toBe(true);
    expect(canUseCloze({ word: 'efímero', quote: null })).toBe(false);
    expect(canUseCloze({ word: 'efímero', quote: 'Sin coincidencia alguna.' })).toBe(false);
  });

  it('splits quotes into plain and matched segments case- and diacritic-insensitively', () => {
    expect(splitQuoteByWord('Era un amor efímero y breve.', 'efimero')).toEqual([
      { text: 'Era un amor ', matched: false },
      { text: 'efímero', matched: true },
      { text: ' y breve.', matched: false },
    ]);
    expect(splitQuoteByWord('Sin coincidencia.', 'efímero')).toEqual([
      { text: 'Sin coincidencia.', matched: false },
    ]);
  });
});

describe('computeVocabularyMastery', () => {
  it('tallies stage buckets, due words, and incomplete entries', () => {
    const completeFields = {
      definition: 'def',
      partOfSpeech: 'noun',
      phonetic: 'f',
      example: 'ex',
      quote: 'q',
    };
    const incompleteFields = {
      definition: 'def',
      partOfSpeech: null,
      phonetic: null,
      example: null,
      quote: null,
    };

    const words = [
      { srsStage: 0, nextReviewAt: null, ...incompleteFields },
      { srsStage: 1, nextReviewAt: BASE_NOW_ISO, ...completeFields },
      {
        srsStage: 3,
        nextReviewAt: new Date(BASE_NOW_MS + DAY_MS).toISOString(),
        ...completeFields,
      },
      {
        srsStage: 4,
        nextReviewAt: new Date(BASE_NOW_MS + 5 * DAY_MS).toISOString(),
        ...completeFields,
      },
      {
        srsStage: 5,
        nextReviewAt: new Date(BASE_NOW_MS + 20 * DAY_MS).toISOString(),
        ...incompleteFields,
      },
    ];

    expect(computeVocabularyMastery(words, BASE_NOW_MS)).toEqual({
      total: 5,
      newCount: 1,
      learningCount: 2,
      masteredCount: 2,
      dueCount: 2,
      incompleteCount: 2,
    });
  });
});

describe('computeReviewStreakDays', () => {
  function localIso(year: number, monthIndex: number, day: number, hour = 10): string {
    return new Date(year, monthIndex, day, hour, 0, 0, 0).toISOString();
  }

  it('counts consecutive local calendar days ending today', () => {
    const now = new Date(2026, 8, 19, 15, 0, 0, 0).getTime();
    const words = [
      { lastReviewedAt: localIso(2026, 8, 19, 9) },
      { lastReviewedAt: localIso(2026, 8, 19, 11) }, // same day deduplicated
      { lastReviewedAt: localIso(2026, 8, 18, 20) },
      { lastReviewedAt: localIso(2026, 8, 17, 8) },
      { lastReviewedAt: localIso(2026, 8, 15, 8) }, // gap on 16th breaks streak
    ];

    expect(computeReviewStreakDays(words, now)).toBe(3);
  });

  it('counts consecutive days ending yesterday when nothing was reviewed today yet', () => {
    const now = new Date(2026, 8, 19, 15, 0, 0, 0).getTime();
    const words = [
      { lastReviewedAt: localIso(2026, 8, 18, 22) },
      { lastReviewedAt: localIso(2026, 8, 17, 14) },
    ];

    expect(computeReviewStreakDays(words, now)).toBe(2);
  });

  it('returns 0 when the last review was 2+ days ago or there are no reviews', () => {
    const now = new Date(2026, 8, 19, 15, 0, 0, 0).getTime();
    expect(computeReviewStreakDays([], now)).toBe(0);
    expect(computeReviewStreakDays([{ lastReviewedAt: localIso(2026, 8, 17, 14) }], now)).toBe(0);
  });
});
