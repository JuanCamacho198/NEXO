/**
 * The book formats NEXO can open, and the one place a stored or picked string
 * becomes one of them. Persisted and synced values stay the lowercase names
 * ("epub", "pdf"); an unknown value parses to null instead of falling into a
 * default viewer.
 */
export const BOOK_FORMATS = ['epub', 'pdf'] as const;

export type BookFormat = (typeof BOOK_FORMATS)[number];

export const BOOK_FORMAT_INFO: Readonly<
  Record<BookFormat, { readonly extension: string; readonly mimeType: string }>
> = {
  epub: { extension: 'epub', mimeType: 'application/epub+zip' },
  pdf: { extension: 'pdf', mimeType: 'application/pdf' },
};

/**
 * What a format can do, asked by the reader chrome instead of "is it a PDF?",
 * so a new format declares its behaviour here rather than in every branch.
 */
export type FormatCapabilities = {
  /** `scale` zooms a fixed page (and offers fit modes); `fontSize` resizes reflowable text. */
  readonly zoomKind: 'scale' | 'fontSize';
  /** How a place in the book is stored: a page number, or an EPUB CFI. */
  readonly positionScheme: 'page' | 'cfi';
  /**
   * Whether the reading position maps to a table-of-contents entry. A PDF
   * outline has no reliable page-to-entry mapping, so it does not.
   */
  readonly knowsCurrentChapter: boolean;
};

export const BOOK_FORMAT_CAPABILITIES: Readonly<Record<BookFormat, FormatCapabilities>> = {
  epub: { zoomKind: 'fontSize', positionScheme: 'cfi', knowsCurrentChapter: true },
  pdf: { zoomKind: 'scale', positionScheme: 'page', knowsCurrentChapter: false },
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

export function bookFormatFromFileName(name: string | null | undefined): BookFormat | null {
  if (typeof name !== 'string') return null;
  const dot = name.lastIndexOf('.');
  if (dot < 0) return null;
  const extension = name.slice(dot + 1).toLowerCase();
  return BOOK_FORMATS.find((format) => BOOK_FORMAT_INFO[format].extension === extension) ?? null;
}

export function bookFormatFromMimeType(mime: string | null | undefined): BookFormat | null {
  if (typeof mime !== 'string') return null;
  const essence = mime.split(';')[0].trim().toLowerCase();
  return BOOK_FORMATS.find((format) => BOOK_FORMAT_INFO[format].mimeType === essence) ?? null;
}

/** The file name without a recognised book extension. */
export function stripBookExtension(name: string): string {
  const format = bookFormatFromFileName(name);
  if (!format) return name;
  return name.slice(0, name.length - BOOK_FORMAT_INFO[format].extension.length - 1);
}

/**
 * Simple text and markup extensions accepted on import and packaged into
 * canonical EPUB 3 archives by the desktop backend. Stored/synced formats
 * remain strictly `BOOK_FORMATS` (`epub`, `pdf`).
 */
export const SIMPLE_IMPORT_EXTENSIONS = ['txt', 'md', 'markdown', 'html', 'htm'] as const;

export type SimpleImportExtension = (typeof SIMPLE_IMPORT_EXTENSIONS)[number];

export const IMPORTABLE_BOOK_EXTENSIONS: readonly string[] = [
  ...BOOK_FILE_EXTENSIONS,
  ...SIMPLE_IMPORT_EXTENSIONS,
];

export function importableExtensionFromFileName(name: string | null | undefined): string | null {
  if (typeof name !== 'string') return null;
  const dot = name.lastIndexOf('.');
  if (dot < 0) return null;
  const extension = name.slice(dot + 1).toLowerCase();
  return IMPORTABLE_BOOK_EXTENSIONS.includes(extension) ? extension : null;
}

export function isImportableBookFileName(name: string | null | undefined): boolean {
  return importableExtensionFromFileName(name) !== null;
}

/**
 * Maps any importable file name to the stored `BookFormat` it will become
 * (`epub` for `.epub`, `.txt`, `.md`, `.markdown`, `.html`, `.htm`; `pdf` for `.pdf`).
 */
export function importSourceFormatFromFileName(name: string | null | undefined): BookFormat | null {
  const direct = bookFormatFromFileName(name);
  if (direct) return direct;
  return isImportableBookFileName(name) ? 'epub' : null;
}

/** True when the file is a simple format packaged into EPUB on import. */
export function isPackagedOnImportFileName(name: string | null | undefined): boolean {
  const ext = importableExtensionFromFileName(name);
  return ext !== null && (SIMPLE_IMPORT_EXTENSIONS as readonly string[]).includes(ext);
}

/** The file name without any recognised importable book extension. */
export function stripImportableBookExtension(name: string): string {
  const ext = importableExtensionFromFileName(name);
  if (!ext) return name;
  return name.slice(0, name.length - ext.length - 1);
}
