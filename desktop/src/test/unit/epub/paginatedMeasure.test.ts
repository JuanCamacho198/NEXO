import { describe, expect, it } from 'vitest';
import {
  buildReaderOverrideCss,
  type ReaderCssOptions,
} from '$lib/features/reader/viewer-epub/readerCssBuilder';
import {
  derivePageCount,
  isAtMaxScroll,
  pageFromScrollLeft,
  resolveColumnCount,
  resolveTurnOrigin,
  TWO_COLUMN_MIN_WIDTH_PX,
} from '$lib/features/reader/viewer-epub/readerPagination';

const base: ReaderCssOptions = {
  fontSize: 100,
  zoomLevel: 100,
  themeMode: 'paper',
  lineHeight: 1.8,
  letterSpacing: 0,
  paragraphSpacing: 1,
  textAlign: 'left',
  direction: 'ltr',
  hyphenation: false,
  margins: { top: 2.5, bottom: 2.5, left: 2, right: 3 },
};

const MEASURE = /padding-left: max\(2rem, calc\(\(1120px - 65ch\) \/ 2\)\) !important;/;

describe('paginated mode keeps the prose measure', () => {
  it('pads a wide page so a line stays ~65 characters, never below the margins', () => {
    const css = buildReaderOverrideCss({ ...base, pagination: { width: 1120, height: 583 } });
    expect(css).toMatch(MEASURE);
    expect(css).toContain('padding-right: max(3rem, calc((1120px - 65ch) / 2)) !important;');
    // Emitted after the pagination block, so it wins over its body rule.
    expect(css.lastIndexOf('padding-left: max(')).toBeGreaterThan(css.indexOf('column-width'));
  });

  it('leaves scrolling mode and image documents alone', () => {
    expect(buildReaderOverrideCss(base)).not.toMatch(/65ch\) \/ 2/);
    const plate = buildReaderOverrideCss({
      ...base,
      layout: 'image-only',
      pagination: { width: 1120, height: 583 },
    });
    expect(plate).not.toMatch(/65ch\) \/ 2/);
  });
});

describe('paginated columns resolution & layout', () => {
  it('resolves column count from preference and reading-area width (>1000px vs <=1000px)', () => {
    expect(TWO_COLUMN_MIN_WIDTH_PX).toBe(1000);
    expect(resolveColumnCount('one', 1400)).toBe(1);
    expect(resolveColumnCount('two', 700)).toBe(2);
    expect(resolveColumnCount('auto', 1000)).toBe(1);
    expect(resolveColumnCount('auto', 1001)).toBe(2);
    expect(resolveColumnCount('auto', 1200)).toBe(2);
    expect(resolveColumnCount('auto', 800)).toBe(1);
  });

  it('emits 2-column CSS in paginated mode when resolved to 2 columns, and 1-column otherwise', () => {
    const twoCol = buildReaderOverrideCss({
      ...base,
      pagination: { width: 1200, height: 600 },
      columns: 'auto',
    });
    expect(twoCol).toContain('column-count: 2 !important;');
    expect(twoCol).toContain('column-width: auto !important;');
    expect(twoCol).toContain('column-gap: 0 !important;');
    expect(twoCol).toContain(
      'padding-left: max(2rem, 1.25rem, calc((600px - 65ch) / 2)) !important;',
    );

    const oneColNarrow = buildReaderOverrideCss({
      ...base,
      pagination: { width: 1000, height: 600 },
      columns: 'auto',
    });
    expect(oneColNarrow).toContain('column-width: 1000px !important;');
    expect(oneColNarrow).not.toContain('column-count: 2');

    const forcedOne = buildReaderOverrideCss({
      ...base,
      pagination: { width: 1400, height: 600 },
      columns: 'one',
    });
    expect(forcedOne).toContain('column-width: 1400px !important;');
    expect(forcedOne).not.toContain('column-count: 2');

    const forcedTwo = buildReaderOverrideCss({
      ...base,
      pagination: { width: 800, height: 600 },
      columns: 'two',
    });
    expect(forcedTwo).toContain('column-count: 2 !important;');
  });

  it('keeps scroll mode and image-only plates single-column even when columns is two', () => {
    const scrollCss = buildReaderOverrideCss({ ...base, columns: 'two' });
    expect(scrollCss).not.toContain('column-count: 2');

    const plateCss = buildReaderOverrideCss({
      ...base,
      layout: 'image-only',
      pagination: { width: 1200, height: 600 },
      columns: 'two',
    });
    expect(plateCss).not.toContain('column-count: 2');
    expect(plateCss).toContain('column-width: 1200px !important;');
  });

  it('handles odd trailing column clamping on the final 2-column spread', () => {
    // 3 columns at 600px each inside a 1200px viewport -> scrollWidth = 1800, 2 spreads.
    const pageWidth = 1200;
    const scrollWidth = 1800;
    const pageCount = derivePageCount(scrollWidth, pageWidth);
    expect(pageCount).toBe(2);

    // Browser clamps scrollLeft to scrollWidth - pageWidth = 600 on spread 2.
    expect(isAtMaxScroll(600, pageWidth, scrollWidth)).toBe(true);
    expect(isAtMaxScroll(0, pageWidth, scrollWidth)).toBe(false);
    expect(pageFromScrollLeft(600, pageWidth, pageCount, scrollWidth)).toBe(2);
    expect(resolveTurnOrigin(600, pageWidth, pageCount, 1, scrollWidth)).toBe(2);
  });
});
