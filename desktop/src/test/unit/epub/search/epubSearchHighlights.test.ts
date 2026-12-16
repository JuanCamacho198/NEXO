import { describe, expect, it } from 'vitest';
import {
  paintSearchHighlights,
  SEARCH_HIGHLIGHT,
  SEARCH_HIGHLIGHT_ACTIVE,
} from '$lib/features/reader/viewer-epub/search/epubSearchHighlights';

class FakeHighlight {
  ranges: Range[];
  constructor(...ranges: Range[]) {
    this.ranges = ranges;
  }
}

function frame(
  body: string,
  cfiToRange?: (cfi: string) => Range | null,
): {
  iframe: HTMLIFrameElement;
  registry: Map<string, FakeHighlight>;
} {
  const iframe = document.createElement('iframe');
  document.body.appendChild(iframe);
  const doc = iframe.contentDocument!;
  doc.body.innerHTML = body;
  const registry = new Map<string, FakeHighlight>();
  Object.assign(iframe.contentWindow!, {
    CSS: { highlights: registry },
    Highlight: FakeHighlight,
    __cfiBridge: cfiToRange ? { cfiToRange } : undefined,
  });
  return { iframe, registry };
}

const colors = { all: 'yellow', active: 'orange' };
const chapter = { spineIndex: 2, href: 'c.xhtml' };

describe('paintSearchHighlights', () => {
  it('paints every hit softly and the active one strongly', () => {
    const { iframe, registry } = frame('<p>sol y sol y Sól</p>');
    const active = paintSearchHighlights(
      iframe,
      { query: 'sol', active: { spineIndex: 2, ordinal: 2, cfi: null } },
      chapter,
      colors,
    );
    expect(active?.toString()).toBe('Sól');
    expect(registry.get(SEARCH_HIGHLIGHT)?.ranges).toHaveLength(2);
    expect(registry.get(SEARCH_HIGHLIGHT_ACTIVE)?.ranges).toHaveLength(1);
    expect(iframe.contentDocument!.getElementById('nexo-search-highlight-styles')).toBeTruthy();
  });

  it('prefers the CFI when it resolves to the hit, else falls back to the ordinal', () => {
    const { iframe } = frame('<p>sol y sol</p>', () => {
      const r = iframe.contentDocument!.createRange();
      const text = iframe.contentDocument!.querySelector('p')!.firstChild!;
      r.setStart(text, 2);
      r.setEnd(text, 5);
      return r; // "l y": drifted
    });
    const active = paintSearchHighlights(
      iframe,
      { query: 'sol', active: { spineIndex: 2, ordinal: 1, cfi: 'epubcfi(/6/3!/4/2,/1:6,/1:9)' } },
      chapter,
      colors,
    );
    expect(active?.startOffset).toBe(6);
  });

  it('leaves the active mark off when the hit is in another chapter', () => {
    const { iframe, registry } = frame('<p>sol</p>');
    paintSearchHighlights(
      iframe,
      { query: 'sol', active: { spineIndex: 7, ordinal: 0, cfi: null } },
      chapter,
      colors,
    );
    expect(registry.has(SEARCH_HIGHLIGHT_ACTIVE)).toBe(false);
    expect(registry.get(SEARCH_HIGHLIGHT)?.ranges).toHaveLength(1);
  });

  it('clears both marks when search ends', () => {
    const { iframe, registry } = frame('<p>sol</p>');
    paintSearchHighlights(iframe, { query: 'sol', active: null }, chapter, colors);
    paintSearchHighlights(iframe, null, chapter, colors);
    expect(registry.size).toBe(0);
  });
});
