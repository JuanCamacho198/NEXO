import { describe, expect, it, vi } from 'vitest';
import { createEpubHighlights } from '$lib/features/reader/viewer-epub/useEpubHighlights.svelte';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';

/**
 * Every highlight the overlay paints reports "placed". Writing each report back
 * to Rust sent 580 `updateHighlight` calls for one open of a book with 168
 * highlights (measured over CDP); as synchronous commands they held the IPC
 * queue for 11 s, so the reader waited ~5 s for its own chapter. Only a real
 * page change is worth a write.
 */
function setup(highlights: Array<{ id: string; color: string; pageNumber: number }>) {
  const updateHighlight = vi.fn().mockResolvedValue(undefined);
  let state = highlights;
  let api!: ReturnType<typeof createEpubHighlights>;
  const destroy = $effect.root(() => {
    api = createEpubHighlights({
      getMetadata: () => null,
      getIframeEl: () => null,
      getSpineHrefs: () => [],
      getToc: () => [],
      getCurrentChapterIndex: () => 0,
      getCurrentSpineIndex: () => 0,
      getPersistedHighlights: () => state,
      setPersistedHighlights: (v) => (state = v),
      getIsLoading: () => false,
      getLastRenderedChapter: () => 0,
      viewerPort: { updateHighlight } as unknown as ViewerPort,
    });
  });
  return { api, updateHighlight, destroy, current: () => state };
}

describe('EPUB highlight placement', () => {
  it('writes nothing when a highlight is painted on the page it already has', () => {
    const t = setup([{ id: 'h1', color: '#ff0', pageNumber: 4 }]);

    for (let i = 0; i < 3; i += 1) t.api.handleEpubHighlightPlaced({ id: 'h1', pageNumber: 4 });

    expect(t.updateHighlight).not.toHaveBeenCalled();
    t.destroy();
  });

  it('writes once when the highlight turns out to be on another page', () => {
    const t = setup([{ id: 'h1', color: '#ff0', pageNumber: 4 }]);

    t.api.handleEpubHighlightPlaced({ id: 'h1', pageNumber: 6 });
    t.api.handleEpubHighlightPlaced({ id: 'h1', pageNumber: 6 });

    expect(t.updateHighlight).toHaveBeenCalledTimes(1);
    expect(t.updateHighlight).toHaveBeenCalledWith({ id: 'h1', pageNumber: 6 });
    expect(t.current()[0]?.pageNumber).toBe(6);
    t.destroy();
  });
});
