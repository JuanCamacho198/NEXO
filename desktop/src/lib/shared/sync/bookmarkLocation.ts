import type { SaveBookmarkInput } from '$lib/shared/types';
import type { SupabaseBookmarkRow } from './SupabaseProgressSync';

/**
 * Where a synced bookmark points, in the forms each client writes:
 *   - `pdfpage:N` — the synced form, zero-based page (Android's `BookmarkSpots.PDF_PREFIX`);
 *   - `page:N`    — this desktop app before it wrote the synced form, one-based;
 *   - `epubcfi(…)` — EPUB, both clients.
 * A page index must fit Android's 32-bit Int; signs and larger numbers name no page
 * (contract `bookmark-location.json`).
 */
const ANDROID_PDF_PAGE = /^pdfpage:(\d+)$/;
const DESKTOP_PAGE = /^page:(\d+)$/;
const MAX_PAGE_INDEX = 2_147_483_647;

/** The one-based PDF page a bookmark location names, or null for an EPUB/unknown one. */
export function pdfPageOfBookmark(cfiLocation: string | null | undefined): number | null {
  if (!cfiLocation) return null;
  const android = ANDROID_PDF_PAGE.exec(cfiLocation);
  if (android) {
    const index = Number(android[1]);
    return index <= MAX_PAGE_INDEX ? index + 1 : null;
  }
  const desktop = DESKTOP_PAGE.exec(cfiLocation);
  if (desktop) {
    const page = Number(desktop[1]);
    return page >= 1 && page <= MAX_PAGE_INDEX ? page : null;
  }
  return null;
}

/** The location a one-based PDF page is synced under; a page before the first is the first. */
export function pdfBookmarkLocation(page: number): string {
  const index = Number.isFinite(page) ? Math.trunc(page) - 1 : 0;
  return `pdfpage:${Math.min(Math.max(0, index), MAX_PAGE_INDEX)}`;
}

/** A pulled bookmark as the local store saves it: same id, same place in the book. */
export function localBookmarkFromRemote(row: SupabaseBookmarkRow): SaveBookmarkInput {
  return {
    id: row.id ?? crypto.randomUUID(),
    bookId: row.bookId,
    pageNumber: pdfPageOfBookmark(row.cfiLocation) ?? 1,
    title: row.titleSnippet ?? undefined,
    createdAt: row.updatedAt,
    cfiLocation: row.cfiLocation || null,
    locatorJson: row.locatorJson ?? null,
  };
}
