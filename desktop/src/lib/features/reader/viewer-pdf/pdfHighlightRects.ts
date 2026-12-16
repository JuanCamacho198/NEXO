/**
 * Codec for the cross-device `rect_json` payload of a PDF highlight.
 *
 * Shape (Android's `HighlightRectCodec` is the reference implementation):
 * ```
 * {"v":1,"rects":[{"left":12.5,"top":40,"width":210.75,"height":14}, …]}
 * ```
 *
 * - Coordinates are page-relative CSS px at **scale 1**, top-left origin, where
 *   scale 1 is PDF.js's 96/72 CSS px per PDF point (what Android's viewer
 *   measures). The desktop renders at 1 px per point, so every read and write
 *   goes through `storedRectToViewport` / `viewportRectToStored`.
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

/** CSS px per PDF point at PDF.js scale 1 (96 dpi / 72 dpi): the unit `rect_json` is stored in. */
export const CSS_PX_PER_PDF_POINT = 96 / 72;

const scaleRect = (rect: HighlightRect, factor: number): HighlightRect => ({
  left: rect.left * factor,
  top: rect.top * factor,
  width: rect.width * factor,
  height: rect.height * factor,
});

/** A rect measured on the desktop page at `scale` (1 px per PDF point × scale) → stored contract units. */
export function viewportRectToStored(rect: HighlightRect, scale: number): HighlightRect {
  return scaleRect(rect, CSS_PX_PER_PDF_POINT / scale);
}

/** A stored contract rect → px on the desktop page rendered at `scale`. */
export function storedRectToViewport(rect: HighlightRect, scale: number): HighlightRect {
  return scaleRect(rect, scale / CSS_PX_PER_PDF_POINT);
}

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

const readNumber = (value: unknown): number | null => {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return value;
  }
  if (typeof value === 'string') {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : null;
  }
  return null;
};

const readRect = (entry: unknown): HighlightRect | null => {
  if (typeof entry !== 'object' || entry === null) {
    return null;
  }
  const candidate = entry as Record<string, unknown>;
  const left = readNumber(candidate.left);
  const top = readNumber(candidate.top);
  const width = readNumber(candidate.width);
  const height = readNumber(candidate.height);
  if (left === null || top === null || width === null || height === null) {
    return null;
  }
  return { left, top, width, height };
};

/**
 * Parses a stored `rect_json`. Tolerant on purpose, like the Android reader: a
 * missing/blank value, a non-object, an unknown `v`, unknown extra keys and
 * malformed entries resolve to whatever can be understood instead of throwing —
 * a row written by a newer client must never break an older one.
 *
 * Returns null when there is no usable geometry; callers render nothing then.
 */
export function decodeRectJson(json: string | null | undefined): HighlightRect[] | null {
  if (typeof json !== 'string') {
    return null;
  }
  const raw = json.trim();
  if (raw.length === 0) {
    return null;
  }

  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return null;
  }
  if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
    return null;
  }

  const list = (parsed as { rects?: unknown }).rects;
  if (!Array.isArray(list)) {
    return null;
  }

  const rects = list.map(readRect).filter((rect): rect is HighlightRect => rect !== null);
  return rects.length > 0 ? rects : null;
}
