/**
 * Where on the page a PDF was left, and at what zoom.
 *
 * The book row keeps only the page number, so a PDF reopened on the right page
 * but at the default zoom and scrolled to the top: reading the bottom half of a
 * tall page (a 100 % scan is taller than the window) meant scrolling back down
 * every time. The zoom and the offset depend on this screen, so they are kept
 * on this device, not synced. The offset is only restored on the page it was
 * measured on: if the page moved elsewhere, an old offset means nothing.
 */
const STORAGE_KEY = 'nexo.pdfView.v1';
const MAX_BOOKS = 200;
const SAVE_DELAY_MS = 300;

export type PdfView = { page: number; scale: number; scrollRatio: number; at: number };
type Store = Record<string, PdfView>;

function read(storage: Pick<Storage, 'getItem'> | null): Store {
  try {
    const parsed: unknown = JSON.parse(storage?.getItem(STORAGE_KEY) ?? '{}');
    return parsed && typeof parsed === 'object' ? (parsed as Store) : {};
  } catch {
    return {};
  }
}

const isView = (v: unknown): v is PdfView =>
  !!v &&
  typeof v === 'object' &&
  Number.isFinite((v as PdfView).page) &&
  Number.isFinite((v as PdfView).scale) &&
  Number.isFinite((v as PdfView).scrollRatio);

export function loadPdfView(
  bookId: string,
  storage: Pick<Storage, 'getItem'> | null = globalThis.localStorage ?? null,
): PdfView | null {
  const view = read(storage)[bookId];
  return isView(view) ? view : null;
}

export function savePdfView(
  bookId: string,
  view: Omit<PdfView, 'at'>,
  storage: Pick<Storage, 'getItem' | 'setItem'> | null = globalThis.localStorage ?? null,
  now = Date.now(),
): void {
  const store = read(storage);
  store[bookId] = { ...view, scrollRatio: Math.min(1, Math.max(0, view.scrollRatio)), at: now };
  const ids = Object.keys(store);
  if (ids.length > MAX_BOOKS) {
    ids.sort((a, b) => store[a]!.at - store[b]!.at);
    for (const id of ids.slice(0, ids.length - MAX_BOOKS)) delete store[id];
  }
  try {
    storage?.setItem(STORAGE_KEY, JSON.stringify(store));
  } catch {
    /* storage full: the view is a convenience, not data */
  }
}

export function scrollRatioOf(el: HTMLElement): number {
  const range = el.scrollHeight - el.clientHeight;
  return range > 0 ? el.scrollTop / range : 0;
}

export function applyScrollRatio(el: HTMLElement, ratio: number): void {
  const range = el.scrollHeight - el.clientHeight;
  if (range > 0) el.scrollTop = Math.round(ratio * range);
}

/** Saves the view a beat after the reader stops moving; nothing is saved until the restore has run. */
export function createPdfViewMemory(deps: {
  getBookId: () => string | undefined;
  getContainer: () => HTMLElement | undefined;
  getPage: () => number;
  getScale: () => number;
}): {
  /** The zoom to open at, and the offset to apply once `targetPage` has painted. */
  begin(targetPage: number): { scale: number | null; restore: () => void };
  /** The reader scrolled, turned a page or zoomed. */
  touch(): void;
  /** Cancels any pending deferred save on unmount. */
  cleanup(): void;
} {
  let ready = false;
  let timer: ReturnType<typeof setTimeout> | null = null;

  function persist(): void {
    timer = null;
    const bookId = deps.getBookId();
    const el = deps.getContainer();
    if (!ready || !bookId || !el) return;
    savePdfView(bookId, {
      page: deps.getPage(),
      scale: deps.getScale(),
      scrollRatio: scrollRatioOf(el),
    });
  }

  return {
    begin(targetPage) {
      ready = false;
      const bookId = deps.getBookId();
      const view = bookId ? loadPdfView(bookId) : null;
      return {
        scale: view ? view.scale : null,
        restore: () => {
          const el = deps.getContainer();
          if (view && el && view.page === targetPage) applyScrollRatio(el, view.scrollRatio);
          ready = true;
        },
      };
    },
    touch() {
      if (!ready) return;
      if (timer) clearTimeout(timer);
      timer = setTimeout(persist, SAVE_DELAY_MS);
    },
    cleanup() {
      if (timer) {
        clearTimeout(timer);
        timer = null;
      }
    },
  };
}
