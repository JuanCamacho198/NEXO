/**
 * The NEXO ribbon's shape and colour, after Android's `RibbonShape`: a band
 * with a V-notched tail 0.55 of its width deep, darker at the top where it
 * tucks under the page edge.
 */
const NOTCH_DEPTH_RATIO = 0.55;

export function ribbonClipPath(widthPx: number): string {
  const notch = (widthPx * NOTCH_DEPTH_RATIO).toFixed(1);
  return `polygon(0 0, 100% 0, 100% 100%, 50% calc(100% - ${notch}px), 0 100%)`;
}

export const RIBBON_GRADIENT =
  'linear-gradient(to bottom, color-mix(in oklab, var(--color-brand) 58%, black) 0%, var(--color-brand-start) 16%, var(--color-brand-end) 100%)';
