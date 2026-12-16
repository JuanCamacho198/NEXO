import { paintSearchHighlights, type EpubSearchHighlight } from './epubSearchHighlights';

const FALLBACK_BRAND = '#f7781a';

function searchColors(): { all: string; active: string } {
  const brand =
    (typeof document !== 'undefined'
      ? getComputedStyle(document.documentElement).getPropertyValue('--color-brand').trim()
      : '') || FALLBACK_BRAND;
  return {
    all: `color-mix(in srgb, ${brand} 22%, transparent)`,
    active: `color-mix(in srgb, ${brand} 55%, transparent)`,
  };
}

/**
 * Repaints the search hits whenever the chapter on screen, the query or the
 * active hit changes. A new chapter render replaces the frame's document, so
 * keying on the committed render is what brings the hits back after a jump.
 */
export function createEpubSearchHighlights(deps: {
  getIframeEl: () => HTMLIFrameElement | null;
  getSearchHighlight: () => EpubSearchHighlight | null;
  getRenderedSpineIndex: () => number;
  getSpineHrefs: () => string[];
  getIsLoading: () => boolean;
}): void {
  $effect(() => {
    const iframe = deps.getIframeEl();
    const state = deps.getSearchHighlight();
    const spineIndex = deps.getRenderedSpineIndex();
    const href = deps.getSpineHrefs()[spineIndex];
    if (!iframe || deps.getIsLoading() || spineIndex < 0 || !href) return;
    paintSearchHighlights(iframe, state, { spineIndex, href }, searchColors());
  });
}
