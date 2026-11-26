/**
 * Codec for the cross-device `rect_json` payload of a PDF highlight.
 *
 * Shape (Android's `HighlightRectCodec` is the reference implementation):
 * ```
 * {"v":1,"rects":[{"left":12.5,"top":40,"width":210.75,"height":14}, …]}
 * ```
 *
 * - Coordinates are page-relative CSS px at **scale 1**, top-left origin. The
 *   overlay multiplies by the live zoom (`rect.left * scale`) at paint time.
 * - Numbers are rounded to 2 decimals on write, so a float from another client
 *   and a double from this one describing the same box serialise alike.
 * - "No geometry" is `null`, never `{"v":1,"rects":[]}`: EPUB highlights and
 *   legacy PDF rows keep `rect_json` NULL.
 */

export type HighlightRect = {
  left: number;
  top: number;
  width: number;
  height: number;
};

export const RECT_JSON_VERSION = 1;

const DECIMALS = 100;

const round2 = (value: number): number => Math.round(value * DECIMALS) / DECIMALS;

/**
 * Serialises page-scale rects for storage. Null or empty input yields null so
 * nothing describing "no geometry" is ever written.
 */
export function encodeRectJson(rects: readonly HighlightRect[] | null | undefined): string | null {
  if (!rects || rects.length === 0) {
    return null;
  }
  return JSON.stringify({
    v: RECT_JSON_VERSION,
    rects: rects.map((rect) => ({
      left: round2(rect.left),
      top: round2(rect.top),
      width: round2(rect.width),
      height: round2(rect.height),
    })),
  });
}
