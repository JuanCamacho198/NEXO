import { pdfBookmarkLocation, pdfPageOfBookmark } from './bookmarkLocation';

/**
 * A PDF reading position as Android writes it to `reading_progress`
 * (`ReadingProgressTracker.updatePdfProgress` / `pdfLocatorJson`):
 *   - `cfiLocation`: `pdfpage:N`, N the zero-based page;
 *   - `percentage`: (N + 1) / total × 100;
 *   - `locatorJson`: `{href, type, locations: {position: N + 1, totalProgression: N / total}}`.
 * Contract `pdf-progress.json`.
 */
export type PdfProgress = {
  cfiLocation: string;
  percentage: number;
  locatorJson: string;
};

/** Where the reader is on a one-based `page` of `total`; null when the document has no pages. */
export function pdfProgressOf(page: number, total: number, fileName: string): PdfProgress | null {
  if (!Number.isFinite(total) || total <= 0) return null;
  const cfiLocation = pdfBookmarkLocation(Math.min(page, total));
  const index = Number(cfiLocation.slice('pdfpage:'.length));
  return {
    cfiLocation,
    percentage: Math.min(100, Math.max(0, ((index + 1) / total) * 100)),
    locatorJson: JSON.stringify({
      href: fileName,
      type: 'application/pdf',
      locations: { position: index + 1, totalProgression: index / total },
    }),
  };
}

/** The one-based page a progress row names, or null when it is not a PDF page. */
export function pdfPageOfProgress(cfiLocation: string | null | undefined): number | null {
  return cfiLocation?.startsWith('pdfpage:') ? pdfPageOfBookmark(cfiLocation) : null;
}

type TimedProgress = { cfiLocation: string; updatedAt: string } | null | undefined;

/**
 * The page to open at: the remote row only when it is strictly newer than the local
 * one (equal times keep local, as the EPUB open path does), and only if it names a page.
 */
export function pdfOpenPage(
  local: TimedProgress,
  remote: TimedProgress,
): { page: number; from: 'local' | 'remote' } | null {
  const localPage = pdfPageOfProgress(local?.cfiLocation);
  const remotePage = pdfPageOfProgress(remote?.cfiLocation);
  const fromLocal = localPage === null ? null : { page: localPage, from: 'local' as const };
  if (remotePage === null) return fromLocal;
  const fromRemote = { page: remotePage, from: 'remote' as const };
  if (!local || localPage === null) return fromRemote;
  return Date.parse(remote!.updatedAt) > Date.parse(local.updatedAt) ? fromRemote : fromLocal;
}

export function fileNameOf(filePath: string): string {
  return filePath.split(/[\\/]/).pop() ?? filePath;
}
