import { describe, expect, it, vi } from 'vitest';
import { flushSync } from 'svelte';

const { loadPdfOutline } = vi.hoisted(() => ({ loadPdfOutline: vi.fn() }));
vi.mock('$lib/features/reader/viewer-pdf/pdfStreaming', () => ({ loadPdfOutline }));

import { createPdfOutlineState } from '$lib/features/reader/viewer-pdf/usePdfOutline.svelte';

const settle = (): Promise<void> => new Promise((resolve) => setTimeout(resolve, 0));

// Mirrors PdfViewer: `$effect(() => { if (tocOpen) void outlineState.ensureOutlineLoaded(tocOpen) })`.
function mountOutline(getDoc: () => object | null): {
  state: ReturnType<typeof createPdfOutlineState>;
  setTocOpen: (v: boolean) => void;
  destroy: () => void;
} {
  let tocOpen = $state(false);
  let state!: ReturnType<typeof createPdfOutlineState>;
  const destroy = $effect.root(() => {
    state = createPdfOutlineState({
      getPdfDoc: getDoc as never,
      getFilePath: () => '/book.pdf',
      getTotalPages: () => 10,
      t: (k) => k,
    });
    $effect(() => {
      if (tocOpen) void state.ensureOutlineLoaded(tocOpen);
    });
  });
  return {
    state,
    setTocOpen: (v) => {
      tocOpen = v;
      flushSync();
    },
    destroy,
  };
}

describe('PDF outline loading', () => {
  it('loads an empty outline once instead of re-asking forever (froze the app)', async () => {
    // With the bug each answer re-triggered the effect through microtasks only,
    // which starves the event loop. Stop answering after a few calls so a
    // regression fails the assertion instead of hanging the test run.
    loadPdfOutline.mockReset();
    loadPdfOutline.mockImplementation(() =>
      loadPdfOutline.mock.calls.length > 5 ? new Promise(() => {}) : Promise.resolve([]),
    );
    const doc = {};
    const view = mountOutline(() => doc);

    view.setTocOpen(true);
    await settle();
    await settle();

    expect(loadPdfOutline).toHaveBeenCalledTimes(1);
    expect(view.state.tocLoading).toBe(false);
    view.destroy();
  });

  it('loads the outline again for a different document', async () => {
    loadPdfOutline.mockReset();
    loadPdfOutline.mockResolvedValue([]);
    let doc: object = {};
    let docSignal = $state(0);
    const view = mountOutline(() => {
      void docSignal;
      return doc;
    });

    view.setTocOpen(true);
    await settle();
    doc = {};
    docSignal += 1;
    flushSync();
    await settle();

    expect(loadPdfOutline).toHaveBeenCalledTimes(2);
    view.destroy();
  });

  it('retries after a failed load the next time the contents are opened', async () => {
    loadPdfOutline.mockReset();
    loadPdfOutline.mockRejectedValueOnce(new Error('worker gone')).mockResolvedValueOnce([]);
    const view = mountOutline(() => doc);
    const doc = {};

    view.setTocOpen(true);
    await settle();
    expect(view.state.tocError).toBe('pdf.tocLoadFailed');

    view.setTocOpen(false);
    view.setTocOpen(true);
    await settle();

    expect(loadPdfOutline).toHaveBeenCalledTimes(2);
    expect(view.state.tocError).toBeNull();
    view.destroy();
  });
});
