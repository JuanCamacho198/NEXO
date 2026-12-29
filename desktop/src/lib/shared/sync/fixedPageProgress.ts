import {
  cbzBookmarkLocation,
  cbzPageOfBookmark,
  pdfBookmarkLocation,
  pdfPageOfBookmark,
} from './bookmarkLocation';

export type FixedPageFormat = 'pdf' | 'cbz';

export type FixedPageProgress = {
  cfiLocation: string;
  percentage: number;
  locatorJson: string;
};

type TimedProgress = { cfiLocation: string; updatedAt: string } | null | undefined;

const FORMAT_META: Record<
  FixedPageFormat,
  {
    prefix: string;
    mimeType: string;
    encode: (page: number) => string;
    decode: (cfi: string | null | undefined) => number | null;
  }
> = {
  pdf: {
    prefix: 'pdfpage:',
    mimeType: 'application/pdf',
    encode: pdfBookmarkLocation,
    decode: (cfi) => (cfi?.startsWith('pdfpage:') ? pdfPageOfBookmark(cfi) : null),
  },
  cbz: {
    prefix: 'cbzpage:',
    mimeType: 'application/vnd.comicbook+zip',
    encode: cbzBookmarkLocation,
    decode: (cfi) => (cfi?.startsWith('cbzpage:') ? cbzPageOfBookmark(cfi) : null),
  },
};

/** Encodes a 1-based page position for a fixed-page format (`pdf` or `cbz`). */
export function fixedPageProgressOf(
  format: FixedPageFormat,
  page: number,
  total: number,
  fileName: string,
): FixedPageProgress | null {
  if (!Number.isFinite(total) || total <= 0) return null;
  const meta = FORMAT_META[format];
  const cfiLocation = meta.encode(Math.min(page, total));
  const index = Number(cfiLocation.slice(meta.prefix.length));
  return {
    cfiLocation,
    percentage: Math.min(100, Math.max(0, ((index + 1) / total) * 100)),
    locatorJson: JSON.stringify({
      href: fileName,
      type: meta.mimeType,
      locations: { position: index + 1, totalProgression: index / total },
    }),
  };
}

/** Reads a 1-based page from a fixed-page progress `cfiLocation`, or null. */
export function fixedPageOfProgress(
  format: FixedPageFormat,
  cfiLocation: string | null | undefined,
): number | null {
  return FORMAT_META[format].decode(cfiLocation);
}

/** Builds the local progress candidate for LWW comparison at open time. */
export function fixedPageLocalProgress(
  format: FixedPageFormat,
  progress: TimedProgress,
  book: { currentPage: number; updatedAt?: string | null },
): TimedProgress {
  if (fixedPageOfProgress(format, progress?.cfiLocation) !== null) return progress;
  if (!(book.currentPage >= 1)) return null;
  return {
    cfiLocation: FORMAT_META[format].encode(book.currentPage),
    updatedAt: book.updatedAt ?? '',
  };
}

/** Picks the page to open at: remote wins only when strictly newer than local. */
export function fixedPageOpenPage(
  format: FixedPageFormat,
  local: TimedProgress,
  remote: TimedProgress,
): { page: number; from: 'local' | 'remote' } | null {
  const localPage = fixedPageOfProgress(format, local?.cfiLocation);
  const remotePage = fixedPageOfProgress(format, remote?.cfiLocation);
  const fromLocal = localPage === null ? null : { page: localPage, from: 'local' as const };
  if (remotePage === null) return fromLocal;
  const fromRemote = { page: remotePage, from: 'remote' as const };
  if (!local || localPage === null) return fromRemote;
  const localTime = Date.parse(local.updatedAt);
  if (Number.isNaN(localTime)) return fromLocal;
  return Date.parse(remote!.updatedAt) > localTime ? fromRemote : fromLocal;
}

export function cbzProgressOf(
  page: number,
  total: number,
  fileName: string,
): FixedPageProgress | null {
  return fixedPageProgressOf('cbz', page, total, fileName);
}

export function cbzPageOfProgress(cfiLocation: string | null | undefined): number | null {
  return fixedPageOfProgress('cbz', cfiLocation);
}

export function cbzLocalProgress(
  progress: TimedProgress,
  book: { currentPage: number; updatedAt?: string | null },
): TimedProgress {
  return fixedPageLocalProgress('cbz', progress, book);
}

export function cbzOpenPage(
  local: TimedProgress,
  remote: TimedProgress,
): { page: number; from: 'local' | 'remote' } | null {
  return fixedPageOpenPage('cbz', local, remote);
}
