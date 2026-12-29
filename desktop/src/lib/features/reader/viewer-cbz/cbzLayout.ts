export type CbzViewMode = 'single' | 'double' | 'webtoon';

export type CbzReadingDirection = 'ltr' | 'rtl';

export type CbzSplitHalf = 'left' | 'right';

export type PageDimensions = {
  readonly width: number;
  readonly height: number;
};

/**
 * A single navigable reading step in `single` page mode.
 * When `autoSplitSpreads` is active on a wide panoramic page (`width > height * 1.15`),
 * that page expands into two consecutive virtual steps:
 * - LTR comic: `'left'` → `'right'`
 * - RTL manga: `'right'` → `'left'`
 */
export type CbzVirtualStep = {
  /** Zero-based page index in the archive. */
  readonly pageIndex: number;
  /** Active half when auto-split is active on a panoramic spread, else `null`. */
  readonly half: CbzSplitHalf | null;
};

export type BuildSinglePageStepsOptions = {
  autoSplitSpreads: boolean;
  direction: CbzReadingDirection;
  dimensions?: ReadonlyMap<number, PageDimensions>;
};

export type CbzSpread = {
  /** Zero-based page indices belonging to this spread (1 or 2 pages). */
  readonly pages: readonly number[];
  /** True when the spread holds a single landscape splash page (`width > height * 1.15`). */
  readonly isWideSplash: boolean;
  /** True when this spread is the solo cover page (page 0). */
  readonly isCover: boolean;
};

/** Aspect-ratio threshold above which a page is treated as a wide double-page splash. */
export const WIDE_SPLASH_ASPECT_RATIO = 1.15;

/** True when a page's natural dimensions indicate a wide/panoramic splash spread. */
export function isWideSplashPage(dim: PageDimensions | undefined): boolean {
  if (!dim) return false;
  if (!Number.isFinite(dim.width) || !Number.isFinite(dim.height)) return false;
  if (dim.width <= 0 || dim.height <= 0) return false;
  return dim.width > dim.height * WIDE_SPLASH_ASPECT_RATIO;
}

export type BuildSpreadsOptions = {
  mode: CbzViewMode;
  coverAlone: boolean;
  dimensions?: ReadonlyMap<number, PageDimensions>;
};

/**
 * Partitions `0..pageCount-1` into logical spreads:
 * - `single` and `webtoon`: 1 page per spread.
 * - `double`: pairs adjacent portrait pages while keeping page 0 alone when
 *   `coverAlone` is enabled, and keeping any wide splash page (`width > height * 1.15`)
 *   solo so panoramic spreads are never paired beside another page.
 */
export function buildSpreads(pageCount: number, options: BuildSpreadsOptions): CbzSpread[] {
  if (!Number.isFinite(pageCount) || pageCount <= 0) return [];
  const total = Math.floor(pageCount);
  const { mode, coverAlone, dimensions } = options;

  if (mode !== 'double') {
    const spreads: CbzSpread[] = [];
    for (let i = 0; i < total; i += 1) {
      spreads.push({
        pages: [i],
        isWideSplash: isWideSplashPage(dimensions?.get(i)),
        isCover: i === 0,
      });
    }
    return spreads;
  }

  const spreads: CbzSpread[] = [];
  let i = 0;
  while (i < total) {
    const currentWide = isWideSplashPage(dimensions?.get(i));
    if (i === 0 && coverAlone) {
      spreads.push({ pages: [0], isWideSplash: currentWide, isCover: true });
      i += 1;
      continue;
    }
    if (currentWide) {
      spreads.push({ pages: [i], isWideSplash: true, isCover: i === 0 });
      i += 1;
      continue;
    }
    if (i + 1 < total && !isWideSplashPage(dimensions?.get(i + 1))) {
      spreads.push({ pages: [i, i + 1], isWideSplash: false, isCover: false });
      i += 2;
      continue;
    }
    spreads.push({ pages: [i], isWideSplash: false, isCover: i === 0 });
    i += 1;
  }

  return spreads;
}

/**
 * Visual left-to-right order of pages inside a spread for rendering:
 * - LTR: `[first, second]`
 * - RTL (Manga): `[second, first]` so the first page sits on the right.
 */
export function orderedSpreadPages(spread: CbzSpread, direction: CbzReadingDirection): number[] {
  if (spread.pages.length === 2 && direction === 'rtl') {
    return [spread.pages[1], spread.pages[0]];
  }
  return [...spread.pages];
}

/** Finds the spread index containing a 0-based `pageIndex` (clamped safely). */
export function findSpreadIndexForPage(spreads: readonly CbzSpread[], pageIndex: number): number {
  if (spreads.length === 0) return 0;
  const clamped = Math.max(0, Math.floor(pageIndex));
  const found = spreads.findIndex((spread) => spread.pages.includes(clamped));
  if (found >= 0) return found;
  return clamped >= (spreads[spreads.length - 1]?.pages[0] ?? 0) ? spreads.length - 1 : 0;
}

/**
 * Translates horizontal arrow keys according to reading direction:
 * - LTR: `ArrowLeft` → prev, `ArrowRight` → next
 * - RTL (Manga): `ArrowLeft` → next, `ArrowRight` → prev
 */
export function resolveHorizontalNavigation(
  key: 'ArrowLeft' | 'ArrowRight',
  direction: CbzReadingDirection,
): 'prev' | 'next' {
  if (direction === 'rtl') {
    return key === 'ArrowLeft' ? 'next' : 'prev';
  }
  return key === 'ArrowLeft' ? 'prev' : 'next';
}

/**
 * Resolves a tap/click horizontal fraction (`0..1`) into navigation intent,
 * respecting LTR vs RTL reading direction.
 */
export function resolveTapZoneNavigation(
  normalizedX: number,
  direction: CbzReadingDirection,
): 'prev' | 'next' | 'center' {
  if (normalizedX < 0.3) {
    return direction === 'rtl' ? 'next' : 'prev';
  }
  if (normalizedX > 0.7) {
    return direction === 'rtl' ? 'prev' : 'next';
  }
  return 'center';
}

/**
 * Builds the sequence of navigable reading steps for `single` page mode.
 * When `autoSplitSpreads` is enabled and a page's natural dimensions are
 * panoramic (`width > height * 1.15`), the page is split into 2 virtual steps
 * ordered by reading direction (`'right'` → `'left'` in RTL manga, `'left'` →
 * `'right'` in LTR comics).
 */
export function buildSinglePageSteps(
  pageCount: number,
  options: BuildSinglePageStepsOptions,
): CbzVirtualStep[] {
  if (!Number.isFinite(pageCount) || pageCount <= 0) return [];
  const total = Math.floor(pageCount);
  const { autoSplitSpreads, direction, dimensions } = options;
  const steps: CbzVirtualStep[] = [];
  const firstHalf: CbzSplitHalf = direction === 'rtl' ? 'right' : 'left';
  const secondHalf: CbzSplitHalf = direction === 'rtl' ? 'left' : 'right';

  for (let i = 0; i < total; i += 1) {
    if (autoSplitSpreads && isWideSplashPage(dimensions?.get(i))) {
      steps.push({ pageIndex: i, half: firstHalf });
      steps.push({ pageIndex: i, half: secondHalf });
    } else {
      steps.push({ pageIndex: i, half: null });
    }
  }
  return steps;
}

/**
 * Finds the virtual step index corresponding to a 0-based `pageIndex` and
 * optional `half` (falling back to the first step for that page, clamped safely).
 */
export function findStepIndexForPage(
  steps: readonly CbzVirtualStep[],
  pageIndex: number,
  preferHalf?: CbzSplitHalf | null,
): number {
  if (steps.length === 0) return 0;
  const clamped = Math.max(0, Math.floor(pageIndex));
  if (preferHalf === 'left' || preferHalf === 'right') {
    const exact = steps.findIndex((step) => step.pageIndex === clamped && step.half === preferHalf);
    if (exact >= 0) return exact;
  }
  const byPage = steps.findIndex((step) => step.pageIndex === clamped);
  if (byPage >= 0) return byPage;
  return clamped >= (steps[steps.length - 1]?.pageIndex ?? 0) ? steps.length - 1 : 0;
}

/**
 * Returns page indices to preload around `currentPageIndex` ordered by
 * priority (`current`, `+1`, `-1`, `+2`, `-2`, ...), bounded to `[0, pageCount - 1]`.
 */
export function getPreloadIndices(
  currentPageIndex: number,
  pageCount: number,
  radius = 2,
): number[] {
  if (pageCount <= 0) return [];
  const center = Math.max(0, Math.min(pageCount - 1, Math.floor(currentPageIndex)));
  const result: number[] = [center];
  for (let offset = 1; offset <= radius; offset += 1) {
    if (center + offset < pageCount) result.push(center + offset);
    if (center - offset >= 0) result.push(center - offset);
  }
  return result;
}
