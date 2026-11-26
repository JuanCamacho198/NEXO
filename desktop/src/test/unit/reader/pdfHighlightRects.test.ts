import { describe, expect, it } from 'vitest';
import {
  decodeRectJson,
  encodeRectJson,
  RECT_JSON_VERSION,
  type HighlightRect,
} from '$lib/features/reader/viewer-pdf/pdfHighlightRects';

const parse = (json: string | null): unknown => (json === null ? null : JSON.parse(json));

describe('encodeRectJson', () => {
  it('writes the approved versioned shape with keys in contract order', () => {
    const rects: HighlightRect[] = [{ left: 12.5, top: 40, width: 210.75, height: 14 }];

    const json = encodeRectJson(rects);

    expect(json).toBe('{"v":1,"rects":[{"left":12.5,"top":40,"width":210.75,"height":14}]}');
    expect(parse(json)).toEqual({
      v: RECT_JSON_VERSION,
      rects: [{ left: 12.5, top: 40, width: 210.75, height: 14 }],
    });
  });

  it('rounds every number to 2 decimals', () => {
    const json = encodeRectJson([{ left: 1.23456, top: 2.005, width: 3.999, height: 0.0149 }]);

    expect(parse(json)).toEqual({
      v: 1,
      rects: [{ left: 1.23, top: 2.01, width: 4, height: 0.01 }],
    });
  });

  it('keeps one entry per selection line, in order', () => {
    const json = encodeRectJson([
      { left: 10, top: 20, width: 100, height: 12 },
      { left: 10, top: 36, width: 60, height: 12 },
    ]);

    const parsed = parse(json) as { rects: HighlightRect[] };
    expect(parsed.rects).toHaveLength(2);
    expect(parsed.rects[1]).toEqual({ left: 10, top: 36, width: 60, height: 12 });
  });

  it('returns null for "no geometry" instead of an empty rect list', () => {
    expect(encodeRectJson([])).toBeNull();
    expect(encodeRectJson(null)).toBeNull();
    expect(encodeRectJson(undefined)).toBeNull();
  });
});

describe('decodeRectJson', () => {
  it('returns exactly the rects that were encoded (both directions)', () => {
    const rects: HighlightRect[] = [
      { left: 10.12, top: 20.01, width: 151, height: 12 },
      { left: 10.12, top: 36, width: 90.5, height: 12 },
    ];

    expect(decodeRectJson(encodeRectJson(rects))).toEqual(rects);
  });

  it('returns null for a missing, blank or unusable value', () => {
    expect(decodeRectJson(null)).toBeNull();
    expect(decodeRectJson(undefined)).toBeNull();
    expect(decodeRectJson('')).toBeNull();
    expect(decodeRectJson('   ')).toBeNull();
    expect(decodeRectJson('not json')).toBeNull();
    expect(decodeRectJson('[]')).toBeNull();
    expect(decodeRectJson('"a string"')).toBeNull();
    expect(decodeRectJson('{"v":1}')).toBeNull();
    expect(decodeRectJson('{"v":1,"rects":[]}')).toBeNull();
    expect(decodeRectJson('{"v":1,"rects":[{"left":1,"top":2}]}')).toBeNull();
  });

  it('tolerates an unknown version, unknown keys and numeric strings', () => {
    const json = JSON.stringify({
      v: 99,
      note: 'written by a newer client',
      rects: [{ left: '1.5', top: 2, width: 3, height: 4, extra: true }],
    });

    expect(decodeRectJson(json)).toEqual([{ left: 1.5, top: 2, width: 3, height: 4 }]);
  });

  it('drops malformed entries but keeps the ones it understands', () => {
    const json = JSON.stringify({
      v: 1,
      rects: [
        { left: 1, top: 2, width: 3, height: 4 },
        'garbage',
        { left: 5, top: 6 },
        { left: 7, top: 8, width: 9, height: 10 },
      ],
    });

    expect(decodeRectJson(json)).toEqual([
      { left: 1, top: 2, width: 3, height: 4 },
      { left: 7, top: 8, width: 9, height: 10 },
    ]);
  });
});
