import { describe, expect, it } from 'vitest';
import {
  ZERO_CROP_BOX,
  combineCropWithSplitHalf,
  computeCroppedFrameLayout,
  detectContentCropFromRgba,
  hasMeaningfulCrop,
} from '$lib/features/reader/viewer-cbz/cbzAutoCrop';
import {
  extractSeriesInfo,
  findNextVolumeInSeries,
  groupBooksBySeries,
  type SeriesBookCandidate,
} from '$lib/features/reader/viewer-cbz/cbzSeries';
import {
  DEFAULT_CBZ_PREFS,
  buildCbzImageFilterCss,
  sanitizeCbzPrefs,
} from '$lib/features/reader/viewer-cbz/cbzPrefs';

function makeRgbaCanvas(
  width: number,
  height: number,
  bg: [number, number, number, number],
  rect?: {
    x0: number;
    y0: number;
    x1: number;
    y1: number;
    color: [number, number, number, number];
  },
): Uint8ClampedArray {
  const buf = new Uint8ClampedArray(width * height * 4);
  for (let i = 0; i < width * height; i += 1) {
    buf[i * 4] = bg[0];
    buf[i * 4 + 1] = bg[1];
    buf[i * 4 + 2] = bg[2];
    buf[i * 4 + 3] = bg[3];
  }
  if (rect) {
    for (let y = rect.y0; y <= rect.y1; y += 1) {
      for (let x = rect.x0; x <= rect.x1; x += 1) {
        const idx = (y * width + x) * 4;
        buf[idx] = rect.color[0];
        buf[idx + 1] = rect.color[1];
        buf[idx + 2] = rect.color[2];
        buf[idx + 3] = rect.color[3];
      }
    }
  }
  return buf;
}

describe('cbzAutoCrop', () => {
  it('detects white margins and retains ~2% safety padding around artwork', () => {
    // 100x100 white image with black artwork in [10..89] x [15..84]
    // Raw margins: left=10%, right=10%, top=15%, bottom=15%
    // After 2% safety margin: left=8%, right=8%, top=13%, bottom=13%
    const rgba = makeRgbaCanvas(100, 100, [255, 255, 255, 255], {
      x0: 10,
      y0: 15,
      x1: 89,
      y1: 84,
      color: [20, 20, 20, 255],
    });
    const crop = detectContentCropFromRgba(rgba, 100, 100);
    expect(crop).toEqual({ top: 13, right: 8, bottom: 13, left: 8 });
    expect(hasMeaningfulCrop(crop)).toBe(true);
  });

  it('returns zero crop for blank white pages or full-bleed dark pages', () => {
    const blank = makeRgbaCanvas(64, 64, [252, 252, 252, 255]);
    expect(detectContentCropFromRgba(blank, 64, 64)).toEqual(ZERO_CROP_BOX);
    expect(hasMeaningfulCrop(ZERO_CROP_BOX)).toBe(false);

    const fullBleed = makeRgbaCanvas(64, 64, [30, 30, 30, 255]);
    expect(detectContentCropFromRgba(fullBleed, 64, 64)).toEqual(ZERO_CROP_BOX);
  });

  it('combines auto-crop margins with active split half while preserving the center gutter', () => {
    const base = { top: 4, right: 6, bottom: 5, left: 8 };
    expect(combineCropWithSplitHalf(base, 'left')).toEqual({
      top: 4,
      right: 50,
      bottom: 5,
      left: 8,
    });
    expect(combineCropWithSplitHalf(base, 'right')).toEqual({
      top: 4,
      right: 6,
      bottom: 5,
      left: 50,
    });

    const layout = computeCroppedFrameLayout(
      { width: 2400, height: 1600 },
      combineCropWithSplitHalf(null, 'right'),
    );
    expect(layout).toEqual({
      aspectRatio: 0.75,
      imgWidthPct: 200,
      imgHeightPct: 100,
      translateXPct: -50,
      translateYPct: -0,
    });
  });
});

describe('cbzSeries (findNextVolumeInSeries & grouping)', () => {
  const mkBook = (
    overrides: Partial<SeriesBookCandidate> & { id: string; title: string },
  ): SeriesBookCandidate => ({
    format: 'cbz',
    filePath: `/books/${overrides.id}.cbz`,
    tags: [],
    ...overrides,
  });

  it('resolves next volume using ComicInfo, explicit series fields, Rust series tags, or titles', () => {
    const v1 = mkBook({ id: 'b1', title: 'Awakening', tags: ['Blade of Wind #1'] });
    const v2 = mkBook({ id: 'b2', title: 'Storm', tags: ['Blade of Wind #2'] });
    const v3 = mkBook({ id: 'b3', title: 'Tempest', series: 'Blade of Wind', seriesIndex: 3 });
    const otherSeries = mkBook({ id: 'b4', title: 'Another Tale #2' });
    const stubNext = mkBook({
      id: 'b5',
      title: 'Blade of Wind #1.5',
      filePath: '',
      tags: ['Blade of Wind #1.5'],
    });
    const epubSameSeries = mkBook({
      id: 'b6',
      title: 'Blade of Wind #2',
      format: 'epub',
      tags: ['Blade of Wind #2'],
    });

    const library = [v3, otherSeries, v1, stubNext, epubSameSeries, v2];
    expect(findNextVolumeInSeries(v1, library)?.id).toBe('b2');
    expect(findNextVolumeInSeries(v2, library)?.id).toBe('b3');
    expect(findNextVolumeInSeries(v3, library)).toBeNull();

    // ComicInfo.xml overrides untagged current book title
    const untaggedCurrent = mkBook({ id: 'b0', title: 'Chapter Zero' });
    const nextFromComicInfo = findNextVolumeInSeries(untaggedCurrent, library, {
      series: 'Blade of Wind',
      number: '0',
      manga: true,
    });
    expect(nextFromComicInfo?.id).toBe('b1');
  });

  it('extracts volume numbers from common title formats and ignores years', () => {
    expect(extractSeriesInfo(mkBook({ id: '1', title: 'One Piece Vol. 04' }))).toMatchObject({
      series: 'One Piece',
      index: 4,
    });
    expect(extractSeriesInfo(mkBook({ id: '2', title: 'Berserk Tomo 12' }))).toMatchObject({
      series: 'Berserk',
      index: 12,
    });
    expect(extractSeriesInfo(mkBook({ id: '3', title: 'Nineteen Eighty-Four 1984' }))).toBeNull();

    const grouped = groupBooksBySeries([
      mkBook({ id: 'a', title: 'Akira Vol. 3' }),
      mkBook({ id: 'b', title: 'Akira Vol. 1' }),
      mkBook({ id: 'c', title: 'Akira Vol. 2' }),
    ]);
    expect(grouped.get('akira')?.map((b) => b.id)).toEqual(['b', 'c', 'a']);
  });
});

describe('cbzPrefs night filters & contrast boost', () => {
  it('sanitizes all comic pro prefs with safe bounds', () => {
    const clean = sanitizeCbzPrefs({
      autoSplitSpreads: true,
      autoCrop: true,
      colorFilter: 'invert-bw',
      contrastBoost: 180,
    });
    expect(clean.autoSplitSpreads).toBe(true);
    expect(clean.autoCrop).toBe(true);
    expect(clean.colorFilter).toBe('invert-bw');
    expect(clean.contrastBoost).toBe(150);

    const fallback = sanitizeCbzPrefs({
      colorFilter: 'invalid' as never,
      contrastBoost: 20,
    });
    expect(fallback.colorFilter).toBe(DEFAULT_CBZ_PREFS.colorFilter);
    expect(fallback.contrastBoost).toBe(100);
  });

  it('builds accurate CSS filters for Normal, Soft ink, Night dim, Invert B&W, and contrast boost', () => {
    expect(buildCbzImageFilterCss({ colorFilter: 'none', contrastBoost: 100 })).toBe('');
    expect(buildCbzImageFilterCss({ colorFilter: 'none', contrastBoost: 130 })).toBe(
      'filter: contrast(130%);',
    );
    expect(buildCbzImageFilterCss({ colorFilter: 'soft-ink', contrastBoost: 115 })).toBe(
      'filter: sepia(22%) brightness(96%) contrast(115%);',
    );
    expect(buildCbzImageFilterCss({ colorFilter: 'night-dim', contrastBoost: 120 })).toBe(
      'filter: sepia(8%) brightness(78%) contrast(120%);',
    );
    expect(buildCbzImageFilterCss({ colorFilter: 'invert-bw', contrastBoost: 125 })).toBe(
      'filter: invert(92%) hue-rotate(180deg) contrast(125%);',
    );
  });
});
