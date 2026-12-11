import { untrack } from 'svelte';
import { correctedNowIso } from '$lib/shared/stores/clockOffset.svelte';
import { readerState } from '$lib/shared/stores/ReaderDomainState.svelte';
import { positionCodec } from '../viewer-shared/readingPosition';
import { handleError } from '$lib/shared/utils/errors';
import { captureBreadcrumb } from '$lib/shared/logger/BreadcrumbsStore';
import { BREADCRUMB_LABELS } from '$lib/shared/logger/breadcrumbTypes';
import { logger } from '$lib/shared/logger/Logger';
import { parseBookFormat } from '$lib/shared/books/bookFormat';
import type {
  HighlightDeleteSnapshot,
  HighlightList,
  ResolvedHighlightsDeps,
  SelectionData,
} from './highlightTypes';

export type HighlightMutations = {
  handleColorSelect(color: string, data: SelectionData): Promise<void>;
  updateHighlightColor(id: string, color: string): void;
  updateHighlightNote(id: string, note: string | null): void;
  deleteHighlightById(id: string, snapshot?: HighlightDeleteSnapshot): void;
  activeBookId(): string | null;
  enqueueHighlightUpdate(id: string, changes: { color?: string; note?: string | null }): void;
};

export function createHighlightMutations(
  deps: ResolvedHighlightsDeps,
  list: HighlightList,
): HighlightMutations {
  const { getBook, outbox, viewerPort, getUserId, getDbg } = deps;

  async function handleColorSelect(color: string, data: SelectionData): Promise<void> {
    const dbg = getDbg();
    if (dbg) {
      dbg.epub.colorPickCount++;
      dbg.epub.lastPickedColor = color;
    }
    logger.debug(
      'RW: handleColorSelect',
      {
        pageNumber: data.pageNumber,
        cfi: data.cfi?.slice(0, 40) ?? '(null)',
        text: data.text.slice(0, 30),
      },
      'reader',
    );

    const book = untrack(getBook);
    if (data && book) {
      const highlightId = crypto.randomUUID();
      const bounds = data.bounds;
      const codec = positionCodec(parseBookFormat(book.format));
      const pageNumber = data.pageNumber ?? codec?.firstHighlightPage ?? 1;
      const cfi = data.cfi ?? null;
      logger.debug(
        'RW: push highlight',
        {
          pageNumber,
          cfi: cfi?.slice(0, 60) ?? '(null)',
          id: highlightId.slice(0, 4),
          text: data.text.slice(0, 30),
        },
        'reader',
      );

      list.value = [
        ...list.value,
        {
          id: highlightId,
          color,
          pageNumber,
          rects: data.rects,
          cfi,
          text: data.text,
          note: null,
        },
      ];
      // Journey crumb: ids + text LENGTH only, never highlight text.
      captureBreadcrumb('action', BREADCRUMB_LABELS.HIGHLIGHT_CREATE, {
        bookId: book.id,
        highlightId,
        pageNumber,
        textLength: data.text.length,
      });

      try {
        const dbg2 = getDbg();
        if (dbg2) dbg2.epub.saveHighlightCallCount++;
        // PDF geometry is captured at scale 1 by the viewer, which is exactly
        // what `rect_json` stores.
        const rectJson = codec?.encodeHighlightRects(data.rects) ?? null;
        await viewerPort.saveHighlight({
          id: highlightId,
          bookId: book.id,
          text: data.text,
          color,
          pageNumber,
          rectLeft: bounds.left,
          rectRight: bounds.right,
          rectTop: bounds.top,
          rectBottom: bounds.bottom,
          cfi,
          rectJson,
        });
        const uid = getUserId();
        if (uid) {
          void outbox.add(
            'HIGHLIGHT',
            highlightId,
            'UPSERT',
            JSON.stringify({
              userId: uid,
              bookId: book.id,
              cfiRange: cfi ?? '',
              textContent: data.text,
              color,
              page: pageNumber,
              // The same envelope the row stores, so the push carries the
              // geometry instead of a payload with no rect_json at all.
              rectJson,
              locatorJson: readerState.locatorJson,
              updatedAt: correctedNowIso(),
            }),
          );
        }
      } catch (err) {
        const dbg3 = getDbg();
        if (dbg3) {
          dbg3.epub.saveHighlightLastError = String(err);
          if (!dbg3.epub.failedHighlightIds.includes(highlightId)) {
            dbg3.epub.failedHighlightIds.push(highlightId);
          }
        }
        // PII: pass text LENGTH, never the highlight text.
        handleError(err, 'reader', {
          bookId: book.id,
          highlightId,
          cfi: cfi ?? null,
          pageNumber,
          textLength: data.text.length,
          action: 'save_highlight',
        });
      }
    }

    // 220ms delay before clearing selection — preserves transition and avoids
    // selectionchange race (captured data is used, not global lastSelectionData)
    setTimeout(() => {
      window.getSelection()?.removeAllRanges();
    }, 220);
  }

  function updateHighlightColor(id: string, color: string): void {
    const bookId = untrack(getBook)?.id;
    captureBreadcrumb('action', BREADCRUMB_LABELS.HIGHLIGHT_UPDATE, {
      bookId: bookId ?? null,
      highlightId: id,
    });
    list.value = list.value.map((h) => (h.id === id ? { ...h, color } : h));
    viewerPort.updateHighlight({ id, color }).catch((err) => {
      handleError(err, 'reader', {
        bookId: bookId ?? null,
        highlightId: id,
        attemptedColor: color,
        action: 'update_color',
      });
    });
    enqueueHighlightUpdate(id, { color });
  }

  function updateHighlightNote(id: string, note: string | null): void {
    const bookId = untrack(getBook)?.id;
    // Journey crumb: ids only — never the note content.
    captureBreadcrumb('action', BREADCRUMB_LABELS.HIGHLIGHT_NOTE, {
      bookId: bookId ?? null,
      highlightId: id,
    });
    list.value = list.value.map((h) => (h.id === id ? { ...h, note } : h));
    viewerPort.updateHighlight({ id, note: note ?? undefined }).catch((err) => {
      // PII: pass note LENGTH, never the note content. The scrubber would also
      // redact a `note` key, but length is the safest shape (no embedded PII).
      handleError(err, 'reader', {
        bookId: bookId ?? null,
        highlightId: id,
        noteLength: note?.length ?? 0,
        action: 'update_note',
      });
    });
    enqueueHighlightUpdate(id, { note });
  }

  function activeBookId(): string | null {
    return untrack(getBook)?.id ?? null;
  }

  function deleteHighlightById(id: string, snapshot?: HighlightDeleteSnapshot): void {
    const highlight = snapshot?.highlight ?? list.value.find((item) => item.id === id);
    const bookId = snapshot ? snapshot.bookId : activeBookId();
    captureBreadcrumb('action', BREADCRUMB_LABELS.HIGHLIGHT_DELETE, {
      bookId,
      highlightId: id,
    });
    list.value = list.value.filter((h) => h.id !== id);
    viewerPort.deleteHighlight(id).catch((err) => {
      handleError(err, 'reader', {
        bookId: bookId,
        highlightId: id,
        action: 'delete',
      });
    });
    const uidDel = getUserId();
    if (uidDel && highlight) {
      const updatedAt = correctedNowIso();
      void outbox.add(
        'HIGHLIGHT',
        id,
        'DELETE',
        JSON.stringify({
          userId: uidDel,
          bookId: bookId ?? id,
          cfiRange: highlight.cfi ?? '',
          textContent: highlight.text ?? '',
          color: highlight.color,
          page: highlight.pageNumber,
          locatorJson: readerState.locatorJson,
          deletedAt: updatedAt,
          updatedAt,
        }),
      );
    }
  }

  function enqueueHighlightUpdate(
    id: string,
    changes: { color?: string; note?: string | null },
  ): void {
    const uid = getUserId();
    if (!uid) return;
    const highlight = list.value.find((item) => item.id === id);
    if (!highlight) return;
    const book = untrack(getBook);
    void outbox.add(
      'HIGHLIGHT',
      id,
      'UPSERT',
      JSON.stringify({
        userId: uid,
        bookId: book?.id ?? id,
        cfiRange: highlight.cfi ?? '',
        textContent: highlight.text ?? '',
        color: changes.color ?? highlight.color,
        note: changes.note ?? highlight.note ?? null,
        page: highlight.pageNumber,
        // A colour/note edit re-emits exactly what the create stored for this
        // format: PDF geometry, NULL for EPUB and legacy PDF rows.
        rectJson:
          positionCodec(parseBookFormat(book?.format))?.encodeHighlightRects(highlight.rects) ??
          null,
        locatorJson: readerState.locatorJson,
        updatedAt: correctedNowIso(),
      }),
    );
  }

  return {
    handleColorSelect,
    updateHighlightColor,
    updateHighlightNote,
    deleteHighlightById,
    activeBookId,
    enqueueHighlightUpdate,
  };
}
