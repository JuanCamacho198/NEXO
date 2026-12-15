import { findChapterMatches } from './chapterMatcher';
import { foldForSearch, foldQuery } from './searchText';

export type EpubSearchHighlight = {
  query: string;
  active: { spineIndex: number; ordinal: number; cfi: string | null } | null;
};

/** CSS highlight names. The saved-highlight overlay keeps these when it repaints. */
export const SEARCH_HIGHLIGHT = 'nexo-search';
export const SEARCH_HIGHLIGHT_ACTIVE = 'nexo-search-active';
const STYLE_ID = 'nexo-search-highlight-styles';

type HighlightCtor = new (...ranges: Range[]) => unknown;
type SearchFrameWindow = Window & {
  CSS?: { highlights?: { set(name: string, h: unknown): void; delete(name: string): boolean } };
  Highlight?: HighlightCtor;
  __cfiBridge?: { cfiToRange: (cfi: string, href: string, doc: Document) => Range | null };
};

function ensureStyles(doc: Document, colors: { all: string; active: string }): void {
  let style = doc.getElementById(STYLE_ID);
  if (!style) {
    style = doc.createElement('style');
    style.id = STYLE_ID;
    (doc.head ?? doc.documentElement).appendChild(style);
  }
  style.textContent =
    `::highlight(${SEARCH_HIGHLIGHT}) { background-color: ${colors.all}; }\n` +
    `::highlight(${SEARCH_HIGHLIGHT_ACTIVE}) { background-color: ${colors.active}; color: inherit; }`;
}

/**
 * The active hit's range in the live chapter. Its CFI is tried first; when the
 * frame's tree drifted from the parsed copy the CFI was computed on, the hit's
 * position among the chapter's hits finds it instead.
 */
export function resolveActiveRange(
  doc: Document,
  win: SearchFrameWindow | null,
  chapterHref: string,
  foldedQuery: string,
  active: NonNullable<EpubSearchHighlight['active']>,
  matches: Range[],
): Range | null {
  if (active.cfi && win?.__cfiBridge) {
    try {
      const range = win.__cfiBridge.cfiToRange(active.cfi, chapterHref, doc);
      if (range && foldForSearch(range.toString()).text.trim() === foldedQuery) return range;
    } catch {
      // Fall through to the ordinal.
    }
  }
  return matches[active.ordinal] ?? null;
}

/**
 * Paints the search hits of the chapter on screen: every hit softly, the
 * active one strongly. Temporary — nothing is saved. `null` clears them.
 * Returns the active range when it is in this chapter.
 */
export function paintSearchHighlights(
  iframe: HTMLIFrameElement | null,
  state: EpubSearchHighlight | null,
  chapter: { spineIndex: number; href: string },
  colors: { all: string; active: string },
): Range | null {
  const doc = iframe?.contentDocument ?? null;
  const win = (iframe?.contentWindow ?? null) as SearchFrameWindow | null;
  const registry = win?.CSS?.highlights;
  if (!doc || !win || !registry || !win.Highlight) return null;
  registry.delete(SEARCH_HIGHLIGHT);
  registry.delete(SEARCH_HIGHLIGHT_ACTIVE);
  const folded = state ? foldQuery(state.query) : '';
  if (!state || !folded) return null;
  ensureStyles(doc, colors);
  const ranges = findChapterMatches(doc, folded).map((m) => m.range);
  let activeRange: Range | null = null;
  if (state.active && state.active.spineIndex === chapter.spineIndex) {
    activeRange = resolveActiveRange(doc, win, chapter.href, folded, state.active, ranges);
  }
  const others = activeRange
    ? ranges.filter((r) => r.compareBoundaryPoints(Range.START_TO_START, activeRange!) !== 0)
    : ranges;
  if (others.length > 0) registry.set(SEARCH_HIGHLIGHT, new win.Highlight(...others));
  if (activeRange) registry.set(SEARCH_HIGHLIGHT_ACTIVE, new win.Highlight(activeRange));
  return activeRange;
}
