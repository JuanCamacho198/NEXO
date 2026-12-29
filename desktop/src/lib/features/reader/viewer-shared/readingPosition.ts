/**
 * Where a bookmark or highlight sits in a book, typed per format, and the one
 * place each format turns it into the columns it is stored and synced under.
 * A new format adds its position kind to `ReadingPosition`; `POSITION_CODECS`
 * and every exhaustive switch over a position then fail to compile until it is
 * handled. The stored values are the ones both clients already write.
 */
import type { BookFormat } from '$lib/shared/books/bookFormat';
import {
  cbzBookmarkLocation,
  cbzPageOfBookmark,
  pdfBookmarkLocation,
  pdfPageOfBookmark,
} from '$lib/shared/sync/bookmarkLocation';
import { audioBookmarkLocation, parseAudioPosition } from '$lib/shared/sync/audiobookProgress';
import {
  decodeRectJson,
  encodeRectJson,
  type HighlightRect,
} from '$lib/features/reader/viewer-pdf/pdfHighlightRects';

/** A one-based PDF page. */
export type PdfPosition = { readonly format: 'pdf'; readonly page: number };

/**
 * An EPUB place: the stored locator verbatim (an `epubcfi(…)`, another
 * client's form, or none) and the one-based chapter saved beside it.
 */
export type EpubPosition = {
  readonly format: 'epub';
  readonly cfi: string | null;
  readonly chapter: number;
};

/** An audiobook place: which track, and how far into it in milliseconds. */
export type AudiobookPosition = {
  readonly format: 'audiobook';
  readonly trackIndex: number;
  readonly positionMs: number;
};

/** A one-based CBZ page. */
export type CbzPosition = { readonly format: 'cbz'; readonly page: number };

export type ReadingPosition = PdfPosition | EpubPosition | AudiobookPosition | CbzPosition;

export type PositionOf<F extends BookFormat> = Extract<ReadingPosition, { format: F }>;

/** A bookmark's place as its row stores it. */
export type StoredBookmarkPlace = { pageNumber: number; cfiLocation: string | null };

export type PositionCodec<F extends BookFormat> = {
  encodeBookmark(position: PositionOf<F>): StoredBookmarkPlace;
  decodeBookmark(stored: { pageNumber: number; cfiLocation?: string | null }): PositionOf<F>;
  /** The page a new highlight takes when the selection names none. */
  readonly firstHighlightPage: number;
  /** A highlight's `rect_json`: geometry where the format keeps it, NULL otherwise. */
  encodeHighlightRects(rects: readonly HighlightRect[]): string | null;
  decodeHighlightRects(rectJson: string | null | undefined): HighlightRect[];
};

export const POSITION_CODECS: { readonly [F in BookFormat]: PositionCodec<F> } = {
  pdf: {
    encodeBookmark: ({ page }) => ({ pageNumber: page, cfiLocation: pdfBookmarkLocation(page) }),
    // Legacy `page:N` rows read back too; they re-encode in Android's form.
    decodeBookmark: ({ pageNumber, cfiLocation }) => ({
      format: 'pdf',
      page: pdfPageOfBookmark(cfiLocation) ?? pageNumber,
    }),
    firstHighlightPage: 1,
    encodeHighlightRects: encodeRectJson,
    // Legacy rows with no rect_json load with no geometry and paint nothing.
    decodeHighlightRects: (rectJson) => decodeRectJson(rectJson) ?? [],
  },
  epub: {
    encodeBookmark: ({ cfi, chapter }) => ({ pageNumber: chapter, cfiLocation: cfi }),
    decodeBookmark: ({ pageNumber, cfiLocation }) => ({
      format: 'epub',
      cfi: cfiLocation ?? null,
      chapter: pageNumber,
    }),
    firstHighlightPage: 0,
    // EPUB paints highlights from its own layer: no rect list is stored.
    encodeHighlightRects: () => null,
    decodeHighlightRects: () => [],
  },
  audiobook: {
    encodeBookmark: ({ trackIndex, positionMs }) => ({
      pageNumber: trackIndex,
      cfiLocation: audioBookmarkLocation(trackIndex, positionMs),
    }),
    decodeBookmark: ({ pageNumber, cfiLocation }) => {
      const position = parseAudioPosition(cfiLocation);
      // A row whose locator does not name an audio place falls back to its
      // numeric column as the track, at the start of it.
      return position
        ? { format: 'audiobook', ...position }
        : { format: 'audiobook', trackIndex: Math.max(0, pageNumber), positionMs: 0 };
    },
    firstHighlightPage: 0,
    // The player paints its own highlights when it exists (WU4A); no rect list.
    encodeHighlightRects: () => null,
    decodeHighlightRects: () => [],
  },
  cbz: {
    encodeBookmark: ({ page }) => ({ pageNumber: page, cfiLocation: cbzBookmarkLocation(page) }),
    decodeBookmark: ({ pageNumber, cfiLocation }) => ({
      format: 'cbz',
      page: cbzPageOfBookmark(cfiLocation) ?? pageNumber,
    }),
    firstHighlightPage: 1,
    encodeHighlightRects: () => null,
    decodeHighlightRects: () => [],
  },
};

export type AnyPositionCodec = (typeof POSITION_CODECS)[BookFormat];

export function positionCodec(format: BookFormat | null): AnyPositionCodec | null {
  return format ? POSITION_CODECS[format] : null;
}

export function encodeBookmarkPlace(position: ReadingPosition): StoredBookmarkPlace {
  switch (position.format) {
    case 'pdf':
      return POSITION_CODECS.pdf.encodeBookmark(position);
    case 'epub':
      return POSITION_CODECS.epub.encodeBookmark(position);
    case 'audiobook':
      return POSITION_CODECS.audiobook.encodeBookmark(position);
    case 'cbz':
      return POSITION_CODECS.cbz.encodeBookmark(position);
    default:
      return unreachable(position);
  }
}

export function decodeBookmarkPlace<F extends BookFormat>(
  format: F,
  stored: { pageNumber: number; cfiLocation?: string | null },
): PositionOf<F> {
  const codec: PositionCodec<F> = POSITION_CODECS[format];
  return codec.decodeBookmark(stored);
}

export function unreachable(value: never): never {
  throw new Error(`Unhandled reading position: ${JSON.stringify(value)}`);
}
