import { describe, expect, it } from 'vitest';
import {
  encodeRectJson,
  RECT_JSON_VERSION,
  type HighlightRect,
} from '$lib/features/reader/viewer-pdf/pdfHighlightRects';

const decode = (json: string | null): unknown => (json === null ? null : JSON.parse(json));

describe('encodeRectJson', () => {
  it('writes the approved versioned shape with keys in contract order', () => {
    const rects: HighlightRect[] = [{ left: 12.5, top: 40, width: 210.75, height: 14 }];

    const json = encodeRectJson(rects);

    expect(json).toBe('{"v":1,"rects":[{"left":12.5,"top":40,"width":210.75,"height":14}]}');
    expect(decode(json)).toEqual({
      v: RECT_JSON_VERSION,
      rects: [{ left: 12.5, top: 40, width: 210.75, height: 14 }],
    });
  });

  it('rounds every number to 2 decimals', () => {
    const json = encodeRectJson([{ left: 1.23456, top: 2.005, width: 3.999, height: 0.0149 }]);

    expect(decode(json)).toEqual({
      v: 1,
      rects: [{ left: 1.23, top: 2.01, width: 4, height: 0.01 }],
    });
  });

  it('keeps one entry per selection line, in order', () => {
    const json = encodeRectJson([
      { left: 10, top: 20, width: 100, height: 12 },
      { left: 10, top: 36, width: 60, height: 12 },
    ]);

    const parsed = decode(json) as { rects: HighlightRect[] };
    expect(parsed.rects).toHaveLength(2);
    expect(parsed.rects[1]).toEqual({ left: 10, top: 36, width: 60, height: 12 });
  });

  it('returns null for "no geometry" instead of an empty rect list', () => {
    expect(encodeRectJson([])).toBeNull();
    expect(encodeRectJson(null)).toBeNull();
    expect(encodeRectJson(undefined)).toBeNull();
  });
});
