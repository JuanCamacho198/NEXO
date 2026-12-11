import { describe, expect, it } from 'vitest';
import {
  formatRating,
  formatRatingBadge,
  normalizeRating,
  ratingFromStarHalf,
  stepRating,
} from '$lib/shared/utils/rating';

describe('rating utils', () => {
  it('left half of star N is N-0.5, right half is N', () => {
    expect(ratingFromStarHalf(3, false)).toBe(2.5);
    expect(ratingFromStarHalf(3, true)).toBe(3);
    expect(ratingFromStarHalf(1, false)).toBe(0.5);
  });

  it('steps by 0.5 and clamps to 0-5', () => {
    expect(stepRating(2, 1)).toBe(2.5);
    expect(stepRating(0.5, -1)).toBe(0);
    expect(stepRating(0, -1)).toBe(0);
    expect(stepRating(5, 1)).toBe(5);
  });

  it('rounds to the nearest half and rejects out-of-range or non-numeric', () => {
    expect(normalizeRating(4.4)).toBe(4.5);
    expect(normalizeRating(3)).toBe(3);
    expect(normalizeRating('3.0')).toBe(3);
    expect(normalizeRating(4.5)).toBe(4.5);
    expect(normalizeRating(0.2)).toBeNull();
    expect(normalizeRating(0)).toBeNull();
    expect(normalizeRating(5.2)).toBe(5);
    expect(normalizeRating(5.8)).toBeNull();
    expect(normalizeRating(6)).toBeNull();
    expect(normalizeRating(NaN)).toBeNull();
    expect(normalizeRating(null)).toBeNull();
    expect(normalizeRating('abc')).toBeNull();
  });

  it('formats with the locale decimal separator', () => {
    expect(formatRating(4.5, 'es')).toBe('4,5');
    expect(formatRating(4.5, 'en')).toBe('4.5');
    expect(formatRating(4, 'es')).toBe('4');
    expect(formatRatingBadge(4.5, 'es')).toBe('4,5/5');
    expect(formatRatingBadge(3, 'en')).toBe('3/5');
  });
});
