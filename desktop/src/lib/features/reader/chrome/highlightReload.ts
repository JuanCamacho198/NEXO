import { untrack } from 'svelte';
import { positionCodec } from '../viewer-shared/readingPosition';
import type { HighlightDto } from '$lib/shared/types/book';
import { handleError } from '$lib/shared/utils/errors';
import { logger } from '$lib/shared/logger/Logger';
import { parseBookFormat } from '$lib/shared/books/bookFormat';
import type { HighlightList, PersistedHighlight, ResolvedHighlightsDeps } from './highlightTypes';

export type HighlightReloader = {
  reloadHighlights(): void;
  runReloadHighlights(): Promise<void>;
  cleanup(): void;
  readonly timer: ReturnType<typeof setTimeout> | null;
  readonly inFlight: boolean;
  readonly queued: boolean;
};

export function createHighlightReloader(
  deps: ResolvedHighlightsDeps,
  list: HighlightList,
): HighlightReloader {
  const { getBook, spine, viewerPort } = deps;

  let highlightReloadTimer: ReturnType<typeof setTimeout> | null = null;
  let highlightReloadInFlight = false;
  let highlightReloadQueued = false;

  function reloadHighlights(): void {
    if (highlightReloadTimer) clearTimeout(highlightReloadTimer);
    highlightReloadTimer = setTimeout(() => {
      highlightReloadTimer = null;
      void runReloadHighlights();
    }, 32);
  }

  async function runReloadHighlights(): Promise<void> {
    if (highlightReloadInFlight) {
      highlightReloadQueued = true;
      return;
    }
    highlightReloadInFlight = true;
    try {
      do {
        highlightReloadQueued = false;
        const book = untrack(getBook);
        if (!book) {
          list.value = [];
          break;
        }
        const bookId = book.id;
        try {
          const rows: HighlightDto[] = await viewerPort.listHighlights(bookId);
          if (untrack(() => getBook()?.id) !== bookId) {
            logger.debug(
              'RW: listHighlights stale bookId ignored',
              { bookId: bookId.slice(0, 4) },
              'reader',
            );
            continue;
          }
          logger.debug(
            'RW: listHighlights loaded',
            {
              count: rows.length,
              rows: rows.map((r) => `${r.pageNumber}:${r.id.slice(0, 4)}`).join(','),
              bookId: bookId.slice(0, 4),
            },
            'reader',
          );
          const rowIds = new Set(rows.map((r) => r.id));
          const optimistic = untrack(() => list.value).filter((h) => !rowIds.has(h.id));
          if (parseBookFormat(book.format) === 'epub' && book.filePath) {
            await spine.ensureSpineHrefs(bookId, book.filePath);
          }
          const codec = positionCodec(parseBookFormat(book.format));
          let merged: PersistedHighlight[] = rows.map((r) => {
            let pageNumber = r.pageNumber;
            if (r.cfi) {
              const cfiTrim = r.cfi.trim();
              const m = /epubcfi\(\/6\/(\d+)!/.exec(cfiTrim);
              if (m) {
                const idx = parseInt(m[1], 10) - 1;
                if (idx >= 0 && idx !== pageNumber) {
                  logger.debug(
                    'RW: fixing page mismatch',
                    { id: r.id.slice(0, 4), from: r.pageNumber, to: idx },
                    'reader',
                  );
                  pageNumber = idx;
                  void viewerPort.updateHighlight({ id: r.id, pageNumber }).catch(() => {});
                }
              } else if (cfiTrim.startsWith('readium:')) {
                const spineIdx = spine.getSpineIndexForHref(cfiTrim, spine.epubSpineHrefs);
                if (spineIdx !== null && spineIdx >= 0 && spineIdx !== pageNumber) {
                  logger.debug(
                    'RW: fixing page mismatch (readium)',
                    {
                      id: r.id.slice(0, 4),
                      from: r.pageNumber,
                      to: spineIdx,
                      href: cfiTrim.slice(0, 40),
                    },
                    'reader',
                  );
                  pageNumber = spineIdx;
                  void viewerPort.updateHighlight({ id: r.id, pageNumber }).catch(() => {});
                } else if (spineIdx === null) {
                  logger.warn(
                    'RW: readium href not in spine',
                    {
                      id: r.id.slice(0, 4),
                      href: cfiTrim.slice(0, 60),
                      spineLen: spine.epubSpineHrefs.length,
                    },
                    'reader',
                  );
                }
              }
            }
            return {
              id: r.id,
              color: r.color,
              pageNumber,
              rects: codec?.decodeHighlightRects(r.rectJson) ?? [],
              cfi: r.cfi ?? null,
              text: r.text,
              note: r.note ?? null,
            };
          });
          if (optimistic.length > 0) {
            logger.debug(
              'RW: preserving optimistic highlights not yet in DB',
              {
                count: optimistic.length,
                entries: optimistic.map((o) => `${o.pageNumber}:${o.id.slice(0, 4)}`).join(','),
              },
              'reader',
            );
            merged = [...merged, ...optimistic];
          }
          list.value = merged;
        } catch (err) {
          handleError(err, 'reader', {
            bookId: bookId,
            format: book.format ?? null,
            action: 'load_highlights',
          });
        }
      } while (highlightReloadQueued);
    } finally {
      highlightReloadInFlight = false;
    }
  }

  function cleanup(): void {
    if (highlightReloadTimer) {
      clearTimeout(highlightReloadTimer);
      highlightReloadTimer = null;
    }
  }

  return {
    reloadHighlights,
    runReloadHighlights,
    cleanup,
    get timer() {
      return highlightReloadTimer;
    },
    get inFlight() {
      return highlightReloadInFlight;
    },
    get queued() {
      return highlightReloadQueued;
    },
  };
}
