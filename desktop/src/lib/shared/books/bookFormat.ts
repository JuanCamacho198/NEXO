/**
 * The book formats NEXO can open, and the one place a stored or picked string
 * becomes one of them. Persisted and synced values stay the lowercase names
 * ("epub", "pdf", "audiobook", "cbz"); an unknown value parses to null instead of
 * falling into a default viewer.
 */
export const BOOK_FORMATS = ['epub', 'pdf', 'audiobook', 'cbz'] as const;

export type BookFormat = (typeof BOOK_FORMATS)[number];

export const BOOK_FORMAT_INFO: Readonly<
  Record<BookFormat, { readonly extension: string; readonly mimeType: string }>
> = {
  epub: { extension: 'epub', mimeType: 'application/epub+zip' },
  pdf: { extension: 'pdf', mimeType: 'application/pdf' },
  // The stored container for a downloaded audiobook (an M4B bundle). The mime
  // type is the audio essence the tracks are encoded with, matching the
  // `audio/mpeg` the progress locator carries for every track.
  audiobook: { extension: 'm4b', mimeType: 'audio/mpeg' },
  cbz: { extension: 'cbz', mimeType: 'application/vnd.comicbook+zip' },
};

/**
 * What a format can do, asked by the reader chrome instead of "is it a PDF?",
 * so a new format declares its behaviour here rather than in every branch.
 */
export type FormatCapabilities = {
  /** `scale` zooms a fixed page (and offers fit modes); `fontSize` resizes reflowable text. */
  readonly zoomKind: 'scale' | 'fontSize' | 'none';
  /** How a place in the book is stored: a page number, an EPUB CFI, or an audio offset. */
  readonly positionScheme: 'page' | 'cfi' | 'audio';
  /**
   * Whether the reading position maps to a table-of-contents entry. A PDF
   * outline has no reliable page-to-entry mapping, so it does not; an
   * audiobook's track list does.
   */
  readonly knowsCurrentChapter: boolean;
};

export const BOOK_FORMAT_CAPABILITIES: Readonly<Record<BookFormat, FormatCapabilities>> = {
  epub: { zoomKind: 'fontSize', positionScheme: 'cfi', knowsCurrentChapter: true },
  pdf: { zoomKind: 'scale', positionScheme: 'page', knowsCurrentChapter: false },
  audiobook: { zoomKind: 'none', positionScheme: 'audio', knowsCurrentChapter: true },
  cbz: { zoomKind: 'scale', positionScheme: 'page', knowsCurrentChapter: false },
};

export function getFormatCapabilities(format: BookFormat): FormatCapabilities;
export function getFormatCapabilities(
  format: BookFormat | null | undefined,
): FormatCapabilities | null;
export function getFormatCapabilities(
  format: BookFormat | null | undefined,
): FormatCapabilities | null {
  return format ? BOOK_FORMAT_CAPABILITIES[format] : null;
}

export const BOOK_FILE_EXTENSIONS: readonly string[] = BOOK_FORMATS.map(
  (format) => BOOK_FORMAT_INFO[format].extension,
);

export function isBookFormat(value: unknown): value is BookFormat {
  return typeof value === 'string' && (BOOK_FORMATS as readonly string[]).includes(value);
}

export function parseBookFormat(value: string | null | undefined): BookFormat | null {
  if (typeof value !== 'string') return null;
  const normalized = value.trim().toLowerCase();
  return isBookFormat(normalized) ? normalized : null;
}

export const AUDIOBOOK_EXTENSIONS = ['m4b', 'mp3'] as const;
export const COMIC_ARCHIVE_EXTENSIONS = ['cbz', 'cb7', 'cbr'] as const;

export function isAudiobookFileName(name: string | null | undefined): boolean {
  if (typeof name !== 'string') return false;
  const dot = name.lastIndexOf('.');
  if (dot < 0) return false;
  const extension = name.slice(dot + 1).toLowerCase();
  return (AUDIOBOOK_EXTENSIONS as readonly string[]).includes(extension);
}

export function isComicArchiveFileName(name: string | null | undefined): boolean {
  if (typeof name !== 'string') return false;
  const dot = name.lastIndexOf('.');
  if (dot < 0) return false;
  const extension = name.slice(dot + 1).toLowerCase();
  return (COMIC_ARCHIVE_EXTENSIONS as readonly string[]).includes(extension);
}

export function bookFormatFromFileName(name: string | null | undefined): BookFormat | null {
  if (typeof name !== 'string') return null;
  if (isAudiobookFileName(name)) return 'audiobook';
  if (isComicArchiveFileName(name)) return 'cbz';
  const dot = name.lastIndexOf('.');
  if (dot < 0) return null;
  const extension = name.slice(dot + 1).toLowerCase();
  return BOOK_FORMATS.find((format) => BOOK_FORMAT_INFO[format].extension === extension) ?? null;
}

export function bookFormatFromMimeType(mime: string | null | undefined): BookFormat | null {
  if (typeof mime !== 'string') return null;
  const essence = mime.split(';')[0].trim().toLowerCase();
  if (
    essence === 'application/x-cbz' ||
    essence === 'application/vnd.comicbook+zip' ||
    essence === 'application/x-cb7' ||
    essence === 'application/x-7z-compressed' ||
    essence === 'application/vnd.comicbook-rar' ||
    essence === 'application/x-cbr'
  ) {
    return 'cbz';
  }
  return BOOK_FORMATS.find((format) => BOOK_FORMAT_INFO[format].mimeType === essence) ?? null;
}

/** The file name without a recognised book extension. */
export function stripBookExtension(name: string): string {
  const format = bookFormatFromFileName(name);
  if (!format) return name;
  const dot = name.lastIndexOf('.');
  return dot > 0 ? name.slice(0, dot) : name;
}

/**
 * Simple text and markup extensions accepted on import and packaged into
 * canonical EPUB 3 archives by the desktop backend. Stored/synced formats
 * remain strictly `BOOK_FORMATS` (`epub`, `pdf`, `audiobook`).
 */
export const SIMPLE_IMPORT_EXTENSIONS = ['txt', 'md', 'markdown', 'html', 'htm'] as const;

export type SimpleImportExtension = (typeof SIMPLE_IMPORT_EXTENSIONS)[number];

/**
 * Non-EPUB e-book container formats converted into canonical EPUB 3 archives
 * on import (FictionBook 2 and DRM-free MOBI / AZW3 / KF8 / PalmDOC).
 */
export const PACKAGED_EBOOK_EXTENSIONS = ['fb2', 'fb2.zip', 'mobi', 'azw3', 'prc'] as const;

export type PackagedEbookExtension = (typeof PACKAGED_EBOOK_EXTENSIONS)[number];

const PACKAGED_IMPORT_EXTENSIONS: readonly string[] = [
  ...SIMPLE_IMPORT_EXTENSIONS,
  ...PACKAGED_EBOOK_EXTENSIONS,
];

export const IMPORTABLE_BOOK_EXTENSIONS: readonly string[] = [
  BOOK_FORMAT_INFO.epub.extension,
  BOOK_FORMAT_INFO.pdf.extension,
  ...COMIC_ARCHIVE_EXTENSIONS,
  ...AUDIOBOOK_EXTENSIONS,
  ...SIMPLE_IMPORT_EXTENSIONS,
  ...PACKAGED_EBOOK_EXTENSIONS,
];

export function importableExtensionFromFileName(name: string | null | undefined): string | null {
  if (typeof name !== 'string') return null;
  const trimmed = name.trim();
  const lower = trimmed.toLowerCase();
  if (lower.endsWith('.fb2.zip') && trimmed.length > '.fb2.zip'.length) {
    return 'fb2.zip';
  }
  const dot = trimmed.lastIndexOf('.');
  if (dot <= 0) return null;
  const extension = lower.slice(dot + 1);
  return IMPORTABLE_BOOK_EXTENSIONS.includes(extension) ? extension : null;
}

export function isImportableBookFileName(name: string | null | undefined): boolean {
  return importableExtensionFromFileName(name) !== null;
}

/**
 * Maps any importable file name to the stored `BookFormat` it will become
 * (`epub` for `.epub`, `.txt`, `.md`, `.markdown`, `.html`, `.htm`, `.fb2`,
 * `.fb2.zip`, `.mobi`, `.azw3`, `.prc`; `pdf` for `.pdf`; `audiobook` for
 * `.m4b` and `.mp3`). An unknown extension maps to null.
 */
export function importSourceFormatFromFileName(name: string | null | undefined): BookFormat | null {
  if (!isImportableBookFileName(name)) return null;
  return bookFormatFromFileName(name) ?? 'epub';
}

/** True when the file is packaged into canonical EPUB 3 on import. */
export function isPackagedOnImportFileName(name: string | null | undefined): boolean {
  const ext = importableExtensionFromFileName(name);
  return ext !== null && PACKAGED_IMPORT_EXTENSIONS.includes(ext);
}

/** The file name without any recognised importable book extension. */
export function stripImportableBookExtension(name: string): string {
  const trimmed = name.trim();
  const ext = importableExtensionFromFileName(trimmed);
  if (!ext) return name;
  return trimmed.slice(0, trimmed.length - ext.length - 1);
}
