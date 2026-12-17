/**
 * Cache hints contract, driven by the shared conformance fixture so the Android
 * port can run the exact same table.
 */

import { describe, expect, it } from 'vitest';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { MAX_CACHE_HINT_SECONDS, readCacheHints, type CacheHints } from '../src/cacheHints';

interface CacheHintsCase {
  name: string;
  raw: unknown;
  cacheMaxAge: number | null;
  staleRevalidate: number | null;
}

const FIXTURE_PATH = fileURLToPath(
  new URL('./fixtures/conformance/cache-hints.json', import.meta.url),
);

describe('readCacheHints', () => {
  const corpus = JSON.parse(readFileSync(FIXTURE_PATH, 'utf8')) as { cases: CacheHintsCase[] };

  it('fixture has cases with unique names', () => {
    expect(corpus.cases.length).toBeGreaterThan(0);
    const names = corpus.cases.map((testCase) => testCase.name);
    expect(new Set(names).size).toBe(names.length);
  });

  it('every fixture case matches its expected hints', () => {
    for (const testCase of corpus.cases) {
      const expected: CacheHints = {
        cacheMaxAge: testCase.cacheMaxAge,
        staleRevalidate: testCase.staleRevalidate,
      };
      expect(readCacheHints(testCase.raw), testCase.name).toEqual(expected);
    }
  });

  it('rejects non-finite numbers', () => {
    expect(readCacheHints({ cacheMaxAge: Number.NaN, staleRevalidate: Number.POSITIVE_INFINITY })).toEqual({
      cacheMaxAge: null,
      staleRevalidate: null,
    });
    expect(readCacheHints({ cacheMaxAge: Number.NEGATIVE_INFINITY })).toEqual({
      cacheMaxAge: null,
      staleRevalidate: null,
    });
  });

  it('clamps to the shared maximum', () => {
    expect(MAX_CACHE_HINT_SECONDS).toBe(86400);
    expect(readCacheHints({ cacheMaxAge: MAX_CACHE_HINT_SECONDS + 1 })).toEqual({
      cacheMaxAge: 86400,
      staleRevalidate: null,
    });
  });

  it('ignores inherited prototype properties', () => {
    const raw = Object.create({ cacheMaxAge: 60 }) as Record<string, unknown>;
    expect(readCacheHints(raw)).toEqual({ cacheMaxAge: null, staleRevalidate: null });
  });
});
