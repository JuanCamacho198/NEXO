import { describe, expect, it } from 'vitest';
import {
  WIDE_SPLASH_ASPECT_RATIO,
  buildSinglePageSteps,
  buildSpreads,
  findSpreadIndexForPage,
  findStepIndexForPage,
  getPreloadIndices,
  isWideSplashPage,
  orderedSpreadPages,
  resolveHorizontalNavigation,
  resolveTapZoneNavigation,
  type PageDimensions,
} from '$lib/features/reader/viewer-cbz/cbzLayout';

describe('isWideSplashPage', () => {
  it('flags landscape pages wider than height * 1.15', () => {
    expect(WIDE_SPLASH_ASPECT_RATIO).toBe(1.15);
    expect(isWideSplashPage({ width: 2400, height: 1600 })).toBe(true);
    expect(isWideSplashPage({ width: 1151, height: 1000 })).toBe(true);
    expect(isWideSplashPage({ width: 1150, height: 1000 })).toBe(false);
    expect(isWideSplashPage({ width: 800, height: 1200 })).toBe(false);
    expect(isWideSplashPage(undefined)).toBe(false);
    expect(isWideSplashPage({ width: 0, height: 1000 })).toBe(false);
    expect(isWideSplashPage({ width: 1000, height: 0 })).toBe(false);
  });
});

describe('buildSpreads', () => {
  it('creates one spread per page in single and webtoon modes', () => {
    const single = buildSpreads(4, { mode: 'single', coverAlone: true });
    expect(single.map((s) => s.pages)).toEqual([[0], [1], [2], [3]]);
    expect(single[0]?.isCover).toBe(true);
    expect(single[1]?.isCover).toBe(false);

    const webtoon = buildSpreads(3, { mode: 'webtoon', coverAlone: false });
    expect(webtoon.map((s) => s.pages)).toEqual([[0], [1], [2]]);
  });

  it('pairs pages in double mode with cover alone enabled vs disabled', () => {
    const withCover = buildSpreads(6, { mode: 'double', coverAlone: true });
    expect(withCover.map((s) => s.pages)).toEqual([[0], [1, 2], [3, 4], [5]]);
    expect(withCover[0]?.isCover).toBe(true);

    const withoutCover = buildSpreads(6, { mode: 'double', coverAlone: false });
    expect(withoutCover.map((s) => s.pages)).toEqual([
      [0, 1],
      [2, 3],
      [4, 5],
    ]);
  });

  it('isolates wide splash pages in double mode so they never pair with neighbors', () => {
    const dims = new Map<number, PageDimensions>([
      [0, { width: 800, height: 1200 }],
      [1, { width: 800, height: 1200 }],
      [2, { width: 2400, height: 1200 }], // wide splash
      [3, { width: 800, height: 1200 }],
      [4, { width: 800, height: 1200 }],
    ]);

    const spreads = buildSpreads(5, { mode: 'double', coverAlone: true, dimensions: dims });
    expect(spreads.map((s) => s.pages)).toEqual([[0], [1], [2], [3, 4]]);
    expect(spreads[2]?.isWideSplash).toBe(true);
    expect(spreads[1]?.isWideSplash).toBe(false);
  });

  it('returns empty array for non-positive page counts', () => {
    expect(buildSpreads(0, { mode: 'double', coverAlone: true })).toEqual([]);
    expect(buildSpreads(-3, { mode: 'single', coverAlone: true })).toEqual([]);
  });
});

describe('orderedSpreadPages', () => {
  it('reverses 2-page spreads for RTL manga reading and keeps LTR intact', () => {
    const spread = { pages: [1, 2], isWideSplash: false, isCover: false };
    expect(orderedSpreadPages(spread, 'ltr')).toEqual([1, 2]);
    expect(orderedSpreadPages(spread, 'rtl')).toEqual([2, 1]);

    const solo = { pages: [0], isWideSplash: false, isCover: true };
    expect(orderedSpreadPages(solo, 'rtl')).toEqual([0]);
  });
});

describe('findSpreadIndexForPage', () => {
  it('maps any 0-based page to its containing spread index', () => {
    const spreads = buildSpreads(6, { mode: 'double', coverAlone: true });
    expect(findSpreadIndexForPage(spreads, 0)).toBe(0);
    expect(findSpreadIndexForPage(spreads, 1)).toBe(1);
    expect(findSpreadIndexForPage(spreads, 2)).toBe(1);
    expect(findSpreadIndexForPage(spreads, 5)).toBe(3);
    expect(findSpreadIndexForPage(spreads, 99)).toBe(3);
  });
});

describe('RTL/LTR keyboard and tap navigation', () => {
  it('flips ArrowLeft and ArrowRight in RTL manga mode', () => {
    expect(resolveHorizontalNavigation('ArrowLeft', 'ltr')).toBe('prev');
    expect(resolveHorizontalNavigation('ArrowRight', 'ltr')).toBe('next');
    expect(resolveHorizontalNavigation('ArrowLeft', 'rtl')).toBe('next');
    expect(resolveHorizontalNavigation('ArrowRight', 'rtl')).toBe('prev');
  });

  it('flips left/right tap zones in RTL mode while keeping center neutral', () => {
    expect(resolveTapZoneNavigation(0.1, 'ltr')).toBe('prev');
    expect(resolveTapZoneNavigation(0.9, 'ltr')).toBe('next');
    expect(resolveTapZoneNavigation(0.5, 'ltr')).toBe('center');

    expect(resolveTapZoneNavigation(0.1, 'rtl')).toBe('next');
    expect(resolveTapZoneNavigation(0.9, 'rtl')).toBe('prev');
    expect(resolveTapZoneNavigation(0.5, 'rtl')).toBe('center');
  });
});

describe('getPreloadIndices', () => {
  it('prioritizes current page followed by ±1..2 bounded to archive size', () => {
    expect(getPreloadIndices(5, 10, 2)).toEqual([5, 6, 4, 7, 3]);
    expect(getPreloadIndices(0, 10, 2)).toEqual([0, 1, 2]);
    expect(getPreloadIndices(9, 10, 2)).toEqual([9, 8, 7]);
    expect(getPreloadIndices(0, 0, 2)).toEqual([]);
  });
});

describe('buildSinglePageSteps (autoSplitSpreads)', () => {
  const dims = new Map<number, PageDimensions>([
    [0, { width: 800, height: 1200 }],
    [1, { width: 2400, height: 1600 }], // wide double-page splash
    [2, { width: 800, height: 1200 }],
  ]);

  it('splits panoramic pages left -> right in LTR comic mode', () => {
    const steps = buildSinglePageSteps(3, {
      autoSplitSpreads: true,
      direction: 'ltr',
      dimensions: dims,
    });
    expect(steps).toEqual([
      { pageIndex: 0, half: null },
      { pageIndex: 1, half: 'left' },
      { pageIndex: 1, half: 'right' },
      { pageIndex: 2, half: null },
    ]);
    expect(findStepIndexForPage(steps, 1)).toBe(1);
    expect(findStepIndexForPage(steps, 1, 'right')).toBe(2);
    expect(findStepIndexForPage(steps, 2)).toBe(3);
  });

  it('splits panoramic pages right -> left in RTL manga mode', () => {
    const steps = buildSinglePageSteps(3, {
      autoSplitSpreads: true,
      direction: 'rtl',
      dimensions: dims,
    });
    expect(steps).toEqual([
      { pageIndex: 0, half: null },
      { pageIndex: 1, half: 'right' },
      { pageIndex: 1, half: 'left' },
      { pageIndex: 2, half: null },
    ]);
    expect(findStepIndexForPage(steps, 1, 'right')).toBe(1);
    expect(findStepIndexForPage(steps, 1, 'left')).toBe(2);
  });

  it('keeps one unsplit step per page when autoSplitSpreads is disabled', () => {
    const steps = buildSinglePageSteps(3, {
      autoSplitSpreads: false,
      direction: 'rtl',
      dimensions: dims,
    });
    expect(steps).toEqual([
      { pageIndex: 0, half: null },
      { pageIndex: 1, half: null },
      { pageIndex: 2, half: null },
    ]);
  });
});
