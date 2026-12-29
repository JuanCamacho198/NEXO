import {
  cbzLocalProgress,
  cbzOpenPage,
  cbzPageOfProgress,
  cbzProgressOf,
  fixedPageLocalProgress,
  fixedPageOfProgress,
  fixedPageOpenPage,
  fixedPageProgressOf,
  type FixedPageProgress,
} from './fixedPageProgress';

/**
 * A PDF reading position as Android writes it to `reading_progress`
 * (`ReadingProgressTracker.updatePdfProgress` / `pdfLocatorJson`):
 *   - `cfiLocation`: `pdfpage:N`, N the zero-based page;
 *   - `percentage`: (N + 1) / total × 100;
 *   - `locatorJson`: `{href, type, locations: {position: N + 1, totalProgression: N / total}}`.
 * Contract `pdf-progress.json`.
 */
export type PdfProgress = FixedPageProgress;

/** Where the reader is on a one-based `page` of `total`; null when the document has no pages. */
export function pdfProgressOf(page: number, total: number, fileName: string): PdfProgress | null {
  return fixedPageProgressOf('pdf', page, total, fileName);
}

/** The one-based page a progress row names, or null when it is not a PDF page. */
export function pdfPageOfProgress(cfiLocation: string | null | undefined): number | null {
  return fixedPageOfProgress('pdf', cfiLocation);
}

type TimedProgress = { cfiLocation: string; updatedAt: string } | null | undefined;

/**
 * The desktop's own page to weigh against the phone's: the progress row when it names
 * a page, else the page the book row kept before PDF progress was synced, stamped
 * with that row's `updatedAt` (which the page write bumps). An empty time keeps local.
 */
export function pdfLocalProgress(
  progress: TimedProgress,
  book: { currentPage: number; updatedAt?: string | null },
): TimedProgress {
  return fixedPageLocalProgress('pdf', progress, book);
}

/**
 * The page to open at: the remote row only when it is strictly newer than the local
 * one (equal times keep local, as the EPUB open path does), and only if it names a page.
 */
export function pdfOpenPage(
  local: TimedProgress,
  remote: TimedProgress,
): { page: number; from: 'local' | 'remote' } | null {
  return fixedPageOpenPage('pdf', local, remote);
}

export function fileNameOf(filePath: string): string {
  return filePath.split(/[\\/]/).pop() ?? filePath;
}

export { cbzLocalProgress, cbzOpenPage, cbzPageOfProgress, cbzProgressOf };
