/**
 * Automatic white-margin cropping for comic & manga pages.
 *
 * Samples a downscaled canvas (longest edge <= 256 px for instant < 2 ms
 * analysis) and computes the bounding box of non-white ink pixels
 * (`luma < 245`) with a ~2 % safety margin so panel borders and speech
 * bubbles are never clipped.
 */
import type { CbzSplitHalf, PageDimensions } from './cbzLayout';

export type CbzCropBox = {
  /** Percentage of total height trimmed from the top edge (`0..35`). */
  readonly top: number;
  /** Percentage of total width trimmed from the right edge (`0..35`). */
  readonly right: number;
  /** Percentage of total height trimmed from the bottom edge (`0..35`). */
  readonly bottom: number;
  /** Percentage of total width trimmed from the left edge (`0..35`). */
  readonly left: number;
};

export const ZERO_CROP_BOX: CbzCropBox = { top: 0, right: 0, bottom: 0, left: 0 };

/** Maximum longest-edge pixel size used for downscaled canvas scanning. */
export const AUTO_CROP_MAX_DIM = 256;

/** Rec.601 luminance threshold below which a pixel counts as visible artwork. */
export const AUTO_CROP_LUMA_THRESHOLD = 245;

/** Safety buffer (in percent of page size) kept around detected artwork. */
export const AUTO_CROP_SAFETY_MARGIN_PCT = 2;

/** Per-edge maximum crop percentage to prevent over-zooming sparse title pages. */
export const AUTO_CROP_MAX_EDGE_PCT = 35;

/** Minimum visible span (%) retained along either axis after cropping. */
const MIN_VISIBLE_SPAN_PCT = 30;

export type AutoCropOptions = {
  lumaThreshold?: number;
  safetyMarginPct?: number;
  maxEdgePct?: number;
};

function round2(n: number): number {
  return Math.round(n * 100) / 100;
}

function clampEdge(rawPct: number, safetyMarginPct: number, maxEdgePct: number): number {
  const adjusted = rawPct - safetyMarginPct;
  if (!Number.isFinite(adjusted) || adjusted <= 0) return 0;
  return round2(Math.min(maxEdgePct, adjusted));
}

/**
 * Pure RGBA pixel analyzer — detects non-white content bounds (`luma < 245`)
 * and returns safe crop margin percentages `{ top, right, bottom, left }`.
 */
export function detectContentCropFromRgba(
  rgba: Uint8ClampedArray | Uint8Array,
  width: number,
  height: number,
  options: AutoCropOptions = {},
): CbzCropBox {
  const w = Math.floor(width);
  const h = Math.floor(height);
  if (!Number.isFinite(w) || !Number.isFinite(h) || w <= 0 || h <= 0) {
    return ZERO_CROP_BOX;
  }
  if (rgba.length < w * h * 4) {
    return ZERO_CROP_BOX;
  }

  const lumaThreshold = options.lumaThreshold ?? AUTO_CROP_LUMA_THRESHOLD;
  const safetyMarginPct = options.safetyMarginPct ?? AUTO_CROP_SAFETY_MARGIN_PCT;
  const maxEdgePct = options.maxEdgePct ?? AUTO_CROP_MAX_EDGE_PCT;

  let minX = w;
  let maxX = -1;
  let minY = h;
  let maxY = -1;

  for (let y = 0; y < h; y += 1) {
    const rowOffset = y * w * 4;
    for (let x = 0; x < w; x += 1) {
      const idx = rowOffset + x * 4;
      const a = rgba[idx + 3]!;
      if (a < 16) continue;
      const r = rgba[idx]!;
      const g = rgba[idx + 1]!;
      const b = rgba[idx + 2]!;
      const luma = 0.299 * r + 0.587 * g + 0.114 * b;
      if (luma < lumaThreshold) {
        if (x < minX) minX = x;
        if (x > maxX) maxX = x;
        if (y < minY) minY = y;
        if (y > maxY) maxY = y;
      }
    }
  }

  // Blank white or transparent page: do not crop.
  if (maxX < minX || maxY < minY) {
    return ZERO_CROP_BOX;
  }

  const rawTop = (minY / h) * 100;
  const rawBottom = ((h - 1 - maxY) / h) * 100;
  const rawLeft = (minX / w) * 100;
  const rawRight = ((w - 1 - maxX) / w) * 100;

  let top = clampEdge(rawTop, safetyMarginPct, maxEdgePct);
  let bottom = clampEdge(rawBottom, safetyMarginPct, maxEdgePct);
  let left = clampEdge(rawLeft, safetyMarginPct, maxEdgePct);
  let right = clampEdge(rawRight, safetyMarginPct, maxEdgePct);

  if (100 - left - right < MIN_VISIBLE_SPAN_PCT) {
    left = 0;
    right = 0;
  }
  if (100 - top - bottom < MIN_VISIBLE_SPAN_PCT) {
    top = 0;
    bottom = 0;
  }

  return { top, right, bottom, left };
}

/** True when any edge has a non-zero crop percentage. */
export function hasMeaningfulCrop(crop: CbzCropBox | null | undefined): boolean {
  if (!crop) return false;
  return crop.top > 0 || crop.right > 0 || crop.bottom > 0 || crop.left > 0;
}

/**
 * Combines an optional auto-crop box with an active half-spread split
 * (`'left'` or `'right'`) into a single effective crop rectangle over the full
 * source image. Keeps the center gutter intact (`50%`) when splitting spreads.
 */
export function combineCropWithSplitHalf(
  crop: CbzCropBox | null | undefined,
  splitHalf: CbzSplitHalf | null,
): CbzCropBox {
  const base = crop ?? ZERO_CROP_BOX;
  if (splitHalf === 'left') {
    return {
      top: base.top,
      bottom: base.bottom,
      left: Math.min(base.left, 40),
      right: 50,
    };
  }
  if (splitHalf === 'right') {
    return {
      top: base.top,
      bottom: base.bottom,
      left: 50,
      right: Math.min(base.right, 40),
    };
  }
  return base;
}

export type CroppedFrameLayout = {
  /** Aspect ratio (`width / height`) of the visible cropped region. */
  readonly aspectRatio: number;
  /** CSS width percentage for the inner `<img>` relative to the clipping wrapper. */
  readonly imgWidthPct: number;
  /** CSS height percentage for the inner `<img>` relative to the clipping wrapper. */
  readonly imgHeightPct: number;
  /** Horizontal CSS `translateX` percentage (negative) applied to the inner `<img>`. */
  readonly translateXPct: number;
  /** Vertical CSS `translateY` percentage (negative) applied to the inner `<img>`. */
  readonly translateYPct: number;
};

/**
 * Computes exact CSS geometry so an `overflow-hidden` wrapper frames ONLY the
 * visible cropped / split region of an image with zero aspect-ratio distortion.
 */
export function computeCroppedFrameLayout(
  dim: PageDimensions,
  effectiveCrop: CbzCropBox,
): CroppedFrameLayout | null {
  if (
    !Number.isFinite(dim.width) ||
    !Number.isFinite(dim.height) ||
    dim.width <= 0 ||
    dim.height <= 0
  ) {
    return null;
  }
  const visW = Math.max(10, 100 - effectiveCrop.left - effectiveCrop.right);
  const visH = Math.max(10, 100 - effectiveCrop.top - effectiveCrop.bottom);
  const aspectRatio = (dim.width * (visW / 100)) / (dim.height * (visH / 100));
  return {
    aspectRatio: Math.round(aspectRatio * 10000) / 10000,
    imgWidthPct: Math.round((10000 / visW) * 1000) / 1000,
    imgHeightPct: Math.round((10000 / visH) * 1000) / 1000,
    translateXPct: -effectiveCrop.left,
    translateYPct: -effectiveCrop.top,
  };
}

/**
 * Analyses a loaded `HTMLImageElement` on a downscaled canvas (<= 256 px) to
 * detect white margins instantaneously. Never throws; returns `ZERO_CROP_BOX`
 * when canvas rendering is unavailable or tainted.
 */
export function analyzeImageAutoCrop(
  img: HTMLImageElement,
  options: AutoCropOptions = {},
): CbzCropBox {
  if (typeof document === 'undefined') return ZERO_CROP_BOX;
  const natW = img.naturalWidth;
  const natH = img.naturalHeight;
  if (!Number.isFinite(natW) || !Number.isFinite(natH) || natW <= 0 || natH <= 0) {
    return ZERO_CROP_BOX;
  }
  const longest = Math.max(natW, natH);
  const scale = longest > AUTO_CROP_MAX_DIM ? AUTO_CROP_MAX_DIM / longest : 1;
  const sampleW = Math.max(1, Math.round(natW * scale));
  const sampleH = Math.max(1, Math.round(natH * scale));

  try {
    const canvas = document.createElement('canvas');
    canvas.width = sampleW;
    canvas.height = sampleH;
    const ctx = canvas.getContext('2d', { willReadFrequently: true });
    if (!ctx) return ZERO_CROP_BOX;
    ctx.drawImage(img, 0, 0, sampleW, sampleH);
    const data = ctx.getImageData(0, 0, sampleW, sampleH).data;
    return detectContentCropFromRgba(data, sampleW, sampleH, options);
  } catch {
    return ZERO_CROP_BOX;
  }
}
