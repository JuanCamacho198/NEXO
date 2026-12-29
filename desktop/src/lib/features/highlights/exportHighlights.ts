import { save } from '@tauri-apps/plugin-dialog';
import { writeTextFile } from '@tauri-apps/plugin-fs';
import {
  HIGHLIGHT_COLORS,
  nearestHighlightHex,
  type HighlightColorId,
} from '$lib/features/reader/highlight/highlightColors';
import type { HighlightDto, LibraryBookDto } from '$lib/shared/types';
import type { MessageKey } from '$lib/shared/i18n';
import {
  getWebArticleSourceDomain,
  getWebArticleSourceUrl,
} from '$lib/shared/books/webArticleMeta';

export type HighlightExportFormat = 'markdown' | 'plain_text';

export type HighlightExportOptions = {
  format: HighlightExportFormat;
  includeNotes: boolean;
  includeColors: boolean;
  includeTags: boolean;
};

export type ExportableHighlightItem = {
  text: string;
  note?: string | null;
  colorLabel?: string | null;
  tags?: string[];
  locationLabel?: string | null;
  pageNumber?: number | null;
  createdAt?: string;
};

export type ExportableBookHighlights = {
  bookId: string;
  bookTitle: string;
  author?: string | null;
  sourceUrl?: string | null;
  highlights: ExportableHighlightItem[];
};

export type HighlightExportStrings = {
  exportTitle?: string;
  noteLabel?: string;
  pagePrefix?: string;
  sourceLabel?: string;
  highlightCount?: (count: number) => string;
  bookCount?: (count: number) => string;
  exportDate?: string;
};

export type SaveExportResult = { status: 'saved'; path: string | null } | { status: 'cancelled' };

export const DEFAULT_HIGHLIGHT_EXPORT_OPTIONS: HighlightExportOptions = {
  format: 'markdown',
  includeNotes: true,
  includeColors: true,
  includeTags: true,
};

function todayIsoDate(): string {
  return new Date().toISOString().slice(0, 10);
}

function defaultHighlightCount(count: number): string {
  return count === 1 ? '1 subrayado' : `${count} subrayados`;
}

function defaultBookCount(count: number): string {
  return count === 1 ? '1 libro' : `${count} libros`;
}

function formatLocation(item: ExportableHighlightItem, pagePrefix: string): string | null {
  const explicit = item.locationLabel?.trim();
  if (explicit) return explicit;
  if (typeof item.pageNumber === 'number' && item.pageNumber > 0) {
    return `${pagePrefix} ${item.pageNumber}`;
  }
  return null;
}

function formatTags(tags?: string[]): string | null {
  if (!tags || tags.length === 0) return null;
  const normalized = tags
    .map((raw) => raw.trim())
    .filter((tag) => tag.length > 0)
    .map((tag) => (tag.startsWith('#') ? tag : `#${tag}`));
  return normalized.length > 0 ? normalized.join(' ') : null;
}

function buildMetadataParts(
  item: ExportableHighlightItem,
  options: HighlightExportOptions,
  pagePrefix: string,
): string[] {
  const parts: string[] = [];
  const location = formatLocation(item, pagePrefix);
  if (location) parts.push(location);
  if (options.includeColors) {
    const color = item.colorLabel?.trim();
    if (color) parts.push(color);
  }
  if (options.includeTags) {
    const tags = formatTags(item.tags);
    if (tags) parts.push(tags);
  }
  return parts;
}

function formatMarkdownItem(
  item: ExportableHighlightItem,
  options: HighlightExportOptions,
  noteLabel: string,
  pagePrefix: string,
): string {
  const quoteLines = item.text
    .trim()
    .replace(/\r\n?/g, '\n')
    .split('\n')
    .map((line) => (line.length > 0 ? `> ${line}` : '>'))
    .join('\n');

  const blocks: string[] = [quoteLines];

  const trimmedNote = item.note?.trim();
  if (options.includeNotes && trimmedNote) {
    blocks.push(`**${noteLabel}:** ${trimmedNote}`);
  }

  const metaParts = buildMetadataParts(item, options, pagePrefix);
  if (metaParts.length > 0) {
    blocks.push(`*${metaParts.join(' · ')}*`);
  }

  return blocks.join('\n\n');
}

function formatPlainTextItem(
  item: ExportableHighlightItem,
  options: HighlightExportOptions,
  noteLabel: string,
  pagePrefix: string,
): string {
  const normalizedText = item.text.trim().replace(/\r\n?/g, '\n');
  const lines: string[] = [`"${normalizedText}"`];

  const trimmedNote = item.note?.trim();
  if (options.includeNotes && trimmedNote) {
    lines.push(`${noteLabel}: ${trimmedNote}`);
  }

  const metaParts = buildMetadataParts(item, options, pagePrefix);
  if (metaParts.length > 0) {
    lines.push(`[${metaParts.join(' | ')}]`);
  }

  return lines.join('\n');
}

function underline(text: string, char: '=' | '-'): string {
  const len = Math.min(Math.max(text.length, 3), 60);
  return char.repeat(len);
}

/**
 * Formats one or more books' highlights into Markdown or Plain Text following
 * the shared NEXO export contract (matching Android).
 */
export function formatHighlightsForExport(
  books: ExportableBookHighlights[],
  options: HighlightExportOptions = DEFAULT_HIGHLIGHT_EXPORT_OPTIONS,
  strings: HighlightExportStrings = {},
): string {
  const nonEmptyBooks = books
    .map((book) => ({
      ...book,
      highlights: book.highlights.filter((item) => item.text.trim().length > 0),
    }))
    .filter((book) => book.highlights.length > 0);

  if (nonEmptyBooks.length === 0) return '';

  const exportTitle = strings.exportTitle?.trim() || 'Subrayados y notas';
  const noteLabel = strings.noteLabel?.trim() || 'Nota';
  const pagePrefix = strings.pagePrefix?.trim() || 'Pág.';
  const sourceLabel = strings.sourceLabel?.trim() || 'Fuente';
  const highlightCountFn = strings.highlightCount ?? defaultHighlightCount;
  const bookCountFn = strings.bookCount ?? defaultBookCount;
  const date = strings.exportDate?.trim() || todayIsoDate();

  const totalHighlights = nonEmptyBooks.reduce((sum, b) => sum + b.highlights.length, 0);

  const formatMarkdownSourceLine = (sourceUrl?: string | null): string | null => {
    const safeUrl = getWebArticleSourceUrl({ sourceUrl });
    if (!safeUrl) return null;
    const domain = getWebArticleSourceDomain(safeUrl) ?? safeUrl;
    return `**${sourceLabel}:** [${domain}](${safeUrl})`;
  };

  const formatPlainSourceLine = (sourceUrl?: string | null): string | null => {
    const safeUrl = getWebArticleSourceUrl({ sourceUrl });
    if (!safeUrl) return null;
    const domain = getWebArticleSourceDomain(safeUrl);
    return domain ? `${sourceLabel}: ${safeUrl} (${domain})` : `${sourceLabel}: ${safeUrl}`;
  };

  if (options.format === 'markdown') {
    if (nonEmptyBooks.length === 1) {
      const book = nonEmptyBooks[0];
      const author = book.author?.trim();
      const metaLine = [
        author ? `*${author}*` : null,
        highlightCountFn(book.highlights.length),
        date,
      ]
        .filter((part): part is string => Boolean(part))
        .join(' · ');
      const sourceLine = formatMarkdownSourceLine(book.sourceUrl);

      const items = book.highlights
        .map((item) => formatMarkdownItem(item, options, noteLabel, pagePrefix))
        .join('\n\n---\n\n');

      return [`# ${book.bookTitle.trim()}`, metaLine, sourceLine, '---', items]
        .filter((part): part is string => Boolean(part))
        .join('\n\n');
    }

    const summaryLine = [
      highlightCountFn(totalHighlights),
      bookCountFn(nonEmptyBooks.length),
      date,
    ].join(' · ');

    const bookSections = nonEmptyBooks.map((book) => {
      const author = book.author?.trim();
      const sourceLine = formatMarkdownSourceLine(book.sourceUrl);
      const header = [`## ${book.bookTitle.trim()}`, author ? `*${author}*` : null, sourceLine]
        .filter((part): part is string => Boolean(part))
        .join('\n\n');
      const items = book.highlights
        .map((item) => formatMarkdownItem(item, options, noteLabel, pagePrefix))
        .join('\n\n---\n\n');
      return `${header}\n\n${items}`;
    });

    return [`# ${exportTitle}`, summaryLine, '---', bookSections.join('\n\n---\n\n')].join('\n\n');
  }

  // Plain text
  if (nonEmptyBooks.length === 1) {
    const book = nonEmptyBooks[0];
    const title = book.bookTitle.trim();
    const author = book.author?.trim();
    const metaLine = [author || null, highlightCountFn(book.highlights.length), date]
      .filter((part): part is string => Boolean(part))
      .join(' | ');
    const sourceLine = formatPlainSourceLine(book.sourceUrl);
    const headerBlock = sourceLine
      ? `${title}\n${underline(title, '=')}\n${metaLine}\n${sourceLine}`
      : `${title}\n${underline(title, '=')}\n${metaLine}`;

    const items = book.highlights
      .map((item) => formatPlainTextItem(item, options, noteLabel, pagePrefix))
      .join('\n\n---\n\n');

    return `${headerBlock}\n\n${items}`;
  }

  const summaryLine = [
    highlightCountFn(totalHighlights),
    bookCountFn(nonEmptyBooks.length),
    date,
  ].join(' | ');

  const bookSections = nonEmptyBooks.map((book) => {
    const author = book.author?.trim();
    const heading = author ? `${book.bookTitle.trim()} — ${author}` : book.bookTitle.trim();
    const sourceLine = formatPlainSourceLine(book.sourceUrl);
    const sectionHeader = sourceLine
      ? `${heading}\n${underline(heading, '-')}\n${sourceLine}`
      : `${heading}\n${underline(heading, '-')}`;
    const items = book.highlights
      .map((item) => formatPlainTextItem(item, options, noteLabel, pagePrefix))
      .join('\n\n---\n\n');
    return `${sectionHeader}\n\n${items}`;
  });

  return `${exportTitle}\n${underline(exportTitle, '=')}\n${summaryLine}\n\n${bookSections.join('\n\n')}`;
}

/**
 * Strips filesystem-invalid characters, collapses whitespace, caps length at 80
 * characters, and returns `fallback` when the result would be empty.
 */
export function sanitizeExportFilename(raw: string, fallback = 'subrayados'): string {
  const cleaned = raw
    .replace(/[\\/:*?"<>|\u0000-\u001f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 80)
    .replace(/[\s.]+$/g, '')
    .trim();

  return cleaned || fallback;
}

export function buildExportFilename(
  books: ExportableBookHighlights[],
  format: HighlightExportFormat,
  fallback = 'subrayados',
  exportDate?: string,
): string {
  const ext = format === 'markdown' ? 'md' : 'txt';
  const nonEmpty = books.filter((b) => b.highlights.some((h) => h.text.trim().length > 0));
  if (nonEmpty.length === 1) {
    return `${sanitizeExportFilename(nonEmpty[0].bookTitle, fallback)}.${ext}`;
  }
  const stamp = exportDate?.trim() || todayIsoDate();
  return `${sanitizeExportFilename(`${fallback}-${stamp}`, fallback)}.${ext}`;
}

/**
 * Resolves any stored highlight color (canonical hex, legacy hex, or legacy
 * key such as `yellow`) to its canonical `HighlightColorId`.
 */
export function resolveHighlightColorId(color: string): HighlightColorId {
  const normalized = color.trim().toLowerCase();
  const byKey = HIGHLIGHT_COLORS.find((c) => c.label === normalized);
  if (byKey) return byKey.label;
  const canonicalHex = nearestHighlightHex(normalized).toLowerCase();
  const byHex = HIGHLIGHT_COLORS.find((c) => c.hex.toLowerCase() === canonicalHex);
  return byHex ? byHex.label : 'yellow';
}

export function localizedColorLabel(
  color: string,
  t: (key: MessageKey, params?: Record<string, string | number>) => string,
): string {
  const colorId = resolveHighlightColorId(color);
  return t(`highlight.color.${colorId}`);
}

export function groupHighlightsByBook(
  highlights: HighlightDto[],
  books: LibraryBookDto[],
  tagsByHighlight: Map<string, string[]>,
  t: (key: MessageKey, params?: Record<string, string | number>) => string,
): ExportableBookHighlights[] {
  const bookMap = new Map(books.map((b) => [b.id, b]));
  const grouped = new Map<string, ExportableBookHighlights>();

  for (const h of highlights) {
    if (!h.text.trim()) continue;
    let entry = grouped.get(h.bookId);
    if (!entry) {
      const book = bookMap.get(h.bookId);
      const sourceUrl = getWebArticleSourceUrl(book);
      entry = {
        bookId: h.bookId,
        bookTitle: book?.title || t('settings.unknownBook'),
        author: book?.author || null,
        ...(sourceUrl ? { sourceUrl } : {}),
        highlights: [],
      };
      grouped.set(h.bookId, entry);
    }
    entry.highlights.push({
      text: h.text,
      note: h.note ?? null,
      colorLabel: localizedColorLabel(h.color, t),
      tags: tagsByHighlight.get(h.id) ?? [],
      pageNumber: h.pageNumber > 0 ? h.pageNumber : null,
      createdAt: h.createdAt,
    });
  }

  return Array.from(grouped.values());
}

function downloadBlobFallback(content: string, filename: string, mime: string): void {
  const blob = new Blob([content], { type: mime });
  const url = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  anchor.href = url;
  anchor.download = filename;
  anchor.click();
  URL.revokeObjectURL(url);
}

function hasTauriRuntime(): boolean {
  return (
    typeof window !== 'undefined' &&
    Boolean(
      (window as unknown as { __TAURI_INTERNALS__?: unknown }).__TAURI_INTERNALS__ ||
      (window as unknown as { isTauri?: boolean }).isTauri,
    )
  );
}

/**
 * Saves exported text via Tauri's native Save dialog + fs writeTextFile when
 * running in Tauri, and falls back to a browser Blob download in non-Tauri
 * environments or dev browser shims where the dialog plugin is unavailable.
 */
export async function saveExportedHighlightsFile(
  content: string,
  filename: string,
  format: HighlightExportFormat,
): Promise<SaveExportResult> {
  const isMarkdown = format === 'markdown';
  const ext = isMarkdown ? 'md' : 'txt';
  const mime = isMarkdown ? 'text/markdown;charset=utf-8' : 'text/plain;charset=utf-8';

  if (hasTauriRuntime()) {
    try {
      const targetPath = await save({
        defaultPath: filename,
        filters: [
          {
            name: isMarkdown ? 'Markdown' : 'Text',
            extensions: [ext],
          },
        ],
      });
      if (!targetPath) {
        return { status: 'cancelled' };
      }
      await writeTextFile(targetPath, content);
      return { status: 'saved', path: targetPath };
    } catch {
      // In browser dev shim or headless preview, plugin:dialog is absent;
      // fall through to browser download so the action still succeeds.
    }
  }

  downloadBlobFallback(content, filename, mime);
  return { status: 'saved', path: null };
}
