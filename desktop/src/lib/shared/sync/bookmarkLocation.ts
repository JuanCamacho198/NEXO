import type { SaveBookmarkInput } from '$lib/shared/types';
import type { SupabaseBookmarkRow } from './SupabaseProgressSync';

/**
 * Where a synced bookmark points, in the forms each client writes:
 *   - `pdfpage:N` — Android, zero-based page (`BookmarkSpots.PDF_PREFIX`);
 *   - `page:N`    — this desktop app before it wrote the Android form, one-based;
 *   - `epubcfi(…)` — EPUB, both clients.
 */
const ANDROID_PDF_PAGE = /^pdfpage:(\d+)$/;
const DESKTOP_PAGE = /^page:(\d+)$/;

/** The one-based PDF page a bookmark location names, or null for an EPUB/unknown one. */
export function pdfPageOfBookmark(cfiLocation: string | null | undefined): number | null {
  if (!cfiLocation) return null;
  const android = ANDROID_PDF_PAGE.exec(cfiLocation);
  if (android) return Number(android[1]) + 1;
  const desktop = DESKTOP_PAGE.exec(cfiLocation);
  if (desktop) return Number(desktop[1]);
  return null;
}

/** The location a PDF bookmark is synced under: Android's form, so both clients read it. */
export const pdfBookmarkLocation = (page: number): string => `pdfpage:${Math.max(0, page - 1)}`;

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
