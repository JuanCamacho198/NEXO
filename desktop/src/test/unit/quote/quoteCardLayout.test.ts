import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  QUOTE_MAX_CHARS,
  QUOTE_MIN_SIZE,
  QUOTE_START_SIZE,
  computeLayout,
  fitQuote,
  isQuoteTooLong,
  loadQuotePrefs,
  maxQuoteHeight,
  mulberry32,
  normalizeQuote,
  saveQuotePrefs,
  cardTextWidth,
} from '$lib/features/reader/quote/quoteCardLayout';

const measure = (text: string, size: number): number => text.length * size * 0.5;

describe('normalizeQuote', () => {
  it('trims and collapses newlines and runs of spaces', () => {
    expect(normalizeQuote('  uno\n\ndos \t tres  ')).toBe('uno dos tres');
  });

  it('flags text over 600 characters only', () => {
    expect(isQuoteTooLong('a'.repeat(QUOTE_MAX_CHARS))).toBe(false);
    expect(isQuoteTooLong('a'.repeat(QUOTE_MAX_CHARS + 1))).toBe(true);
    expect(isQuoteTooLong(`  ${'a'.repeat(QUOTE_MAX_CHARS)}  \n`)).toBe(false);
  });
});

describe('fitQuote', () => {
  it('keeps the start size when the quote fits', () => {
    const fit = fitQuote('hola mundo', 800, 600, measure);
    expect(fit.size).toBe(QUOTE_START_SIZE);
    expect(fit.truncated).toBe(false);
    expect(fit.lines).toEqual(['hola mundo']);
  });

  it('steps the size down until it fits', () => {
    const text = Array.from({ length: 40 }, () => 'palabra').join(' ');
    const fit = fitQuote(text, 800, 400, measure);
    expect(fit.size).toBeLessThan(QUOTE_START_SIZE);
    expect(fit.size).toBeGreaterThanOrEqual(QUOTE_MIN_SIZE);
    expect(fit.height).toBeLessThanOrEqual(400);
    expect(fit.truncated).toBe(false);
  });

  it('ellipsizes at a word boundary past the minimum size', () => {
    const text = Array.from({ length: 200 }, () => 'palabra').join(' ');
    const fit = fitQuote(text, 800, 200, measure);
    expect(fit.size).toBe(QUOTE_MIN_SIZE);
    expect(fit.truncated).toBe(true);
    expect(fit.lines.at(-1)?.endsWith('palabra…')).toBe(true);
    expect(fit.height).toBeLessThanOrEqual(200);
  });
});

describe('mulberry32', () => {
  it('is deterministic per seed and in [0, 1)', () => {
    const a = mulberry32(42);
    const b = mulberry32(42);
    const seqA = Array.from({ length: 5 }, a);
    expect(seqA).toEqual(Array.from({ length: 5 }, b));
    expect(seqA.every((n) => n >= 0 && n < 1)).toBe(true);
    expect(mulberry32(43)()).not.toBe(seqA[0]);
  });
});

describe('computeLayout', () => {
  it('centers the post card with a 4% upward bias and a footer 48px from the bottom', () => {
    const layout = computeLayout('post', true, 400);
    expect(layout.width).toBe(1080);
    expect(layout.height).toBe(1350);
    expect(layout.card.w).toBe(907);
    expect(layout.card.x).toBe(Math.round((1080 - 907) / 2));
    expect(layout.card.y).toBe(Math.round((1350 - layout.card.h) / 2 - 54));
    expect(layout.footerBaseline).toBe(1302);
    expect(layout.textWidth).toBe(cardTextWidth('post'));
  });

  it('centers the story card vertically', () => {
    const layout = computeLayout('story', true, 400);
    expect(layout.height).toBe(1920);
    expect(layout.card.y).toBe(Math.round((1920 - layout.card.h) / 2));
    expect(layout.footerBaseline).toBe(1872);
  });

  it('caps the card at 80% (post) and 70% (story) of the canvas', () => {
    for (const [format, height, ratio] of [
      ['post', 1350, 0.8],
      ['story', 1920, 0.7],
    ] as const) {
      const full = computeLayout(format, true, maxQuoteHeight(format, true));
      expect(full.card.h).toBeLessThanOrEqual(height * ratio + 1);
    }
  });

  it('is shorter without a cover thumbnail', () => {
    expect(computeLayout('post', false, 300).card.h).toBeLessThan(
      computeLayout('post', true, 300).card.h,
    );
  });
});

describe('quote prefs', () => {
  beforeEach(() => {
    const store = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => store.get(k) ?? null,
      setItem: (k: string, v: string) => void store.set(k, v),
    });
  });

  it('defaults to ivory + post', () => {
    expect(loadQuotePrefs()).toEqual({ paper: 'ivory', format: 'post' });
  });

  it('remembers the last paper and format', () => {
    saveQuotePrefs({ paper: 'night', format: 'story' });
    expect(loadQuotePrefs()).toEqual({ paper: 'night', format: 'story' });
  });

  it('ignores corrupt values', () => {
    localStorage.setItem('nexo.quoteCard.prefs', '{"paper":"neon","format":"x"}');
    expect(loadQuotePrefs()).toEqual({ paper: 'ivory', format: 'post' });
  });
});
