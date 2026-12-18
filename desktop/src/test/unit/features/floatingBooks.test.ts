import { describe, expect, it } from 'vitest';
import {
  BOOK_CLEARANCE,
  WELCOME_BOOKS,
  bookMotion,
  placeBooks,
  type Rect,
} from '$lib/features/welcome/floatingBooks';

const overlaps = (a: Rect, b: Rect): boolean =>
  a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom;

const stage = { width: 1672, height: 941, unit: 16.72 };

describe('placeBooks', () => {
  it('shows every book when nothing is in the way', () => {
    expect(placeBooks(WELCOME_BOOKS, stage, []).every((book) => book.visible)).toBe(true);
  });

  it('never leaves a visible book on top of an obstacle, whatever the window size', () => {
    for (const [width, height] of [
      [700, 500],
      [900, 600],
      [1200, 800],
      [1672, 941],
      [1920, 1080],
      [2560, 1080],
      [2560, 1440],
    ]) {
      const unit = Math.min(20, Math.max(9, Math.min(width / 100, height / 56.25)));
      const cx = width / 2;
      const cy = height / 2;
      const obstacles: Rect[] = [
        { left: 0, top: 0, right: width, bottom: 36 },
        { left: cx - 39 * unit, top: cy - 19 * unit, right: cx - 6 * unit, bottom: cy + 5 * unit },
        { left: cx - 39 * unit, top: cy + 7 * unit, right: cx, bottom: cy + 22 * unit },
        { left: cx + 6 * unit, top: cy - 20 * unit, right: cx + 43 * unit, bottom: cy + 21 * unit },
      ];
      for (const book of placeBooks(WELCOME_BOOKS, { width, height, unit }, obstacles)) {
        if (!book.visible) continue;
        for (const obstacle of obstacles) {
          expect(overlaps(book.rect, obstacle), `${book.id} at ${width}x${height}`).toBe(false);
        }
      }
    }
  });

  it('slides an edge book out instead of hiding it while enough of it still shows', () => {
    const [resting] = placeBooks(
      WELCOME_BOOKS.filter((book) => book.id === 'front'),
      stage,
      [],
    );
    const obstacle: Rect = {
      left: resting.rect.left,
      right: resting.rect.right,
      top: 0,
      bottom: resting.rect.top + 10,
    };
    const [pushed] = placeBooks(
      WELCOME_BOOKS.filter((book) => book.id === 'front'),
      stage,
      [obstacle],
    );
    expect(pushed.visible).toBe(true);
    expect(pushed.rect.top).toBeGreaterThanOrEqual(obstacle.bottom + BOOK_CLEARANCE);
  });
});

describe('bookMotion', () => {
  it('follows the Android clock: near books bob every 12 s, far ones every 24 s', () => {
    const period = (id: string): number =>
      bookMotion(WELCOME_BOOKS.find((book) => book.id === id)!).period;
    expect(period('front')).toBe(12);
    expect(period('top')).toBe(12);
    expect(period('faint')).toBe(24);
  });

  it('tilts a quarter turn ahead of the bob, as sine and cosine do', () => {
    const motion = bookMotion(WELCOME_BOOKS[0]);
    expect(motion.bobDelay - motion.tiltDelay).toBeCloseTo(motion.period / 4);
    expect(motion.bobDelay).toBeLessThanOrEqual(0);
  });
});
