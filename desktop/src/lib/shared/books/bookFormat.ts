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
