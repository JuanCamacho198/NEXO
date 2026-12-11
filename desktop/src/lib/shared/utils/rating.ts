export const RATING_MAX = 5;
export const RATING_STEP = 0.5;

export function normalizeRating(value: unknown): number | null {
  const n = typeof value === 'string' ? Number(value) : value;
  if (typeof n !== 'number' || !Number.isFinite(n)) return null;
  const rounded = Math.round(n / RATING_STEP) * RATING_STEP;
  return rounded >= RATING_STEP && rounded <= RATING_MAX ? rounded : null;
}

export function ratingFromStarHalf(star: number, rightHalf: boolean): number {
  return rightHalf ? star : star - RATING_STEP;
}

export function stepRating(current: number, direction: 1 | -1): number {
  return Math.max(0, Math.min(RATING_MAX, current + direction * RATING_STEP));
}

export function formatRating(value: number, locale: string): string {
  return new Intl.NumberFormat(locale, {
    minimumFractionDigits: 0,
    maximumFractionDigits: 1,
  }).format(value);
}

export function formatRatingBadge(value: number, locale: string): string {
  return `${formatRating(value, locale)}/${RATING_MAX}`;
}
