import type { LibraryBookDto } from '$lib/shared/types';
import type { MessageKey } from '$lib/shared/i18n';
import {
  getSafeProgressPercentage as getCanonicalProgress,
  hasBookFile,
} from '$lib/shared/stores/HomeState';

// ─── View mode ───

export const LIBRARY_VIEW_MODE = {
  LIST: 'list',
  GRID: 'grid',
} as const;
export type LibraryViewMode = (typeof LIBRARY_VIEW_MODE)[keyof typeof LIBRARY_VIEW_MODE];

// ─── Bulk import status ───

export const BULK_IMPORT_STATUS = {
  QUEUED: 'queued',
  IMPORTING: 'importing',
  SUCCESS: 'success',
  SKIPPED: 'skipped',
  FAILED: 'failed',
  CANCELLED: 'cancelled',
} as const;

// ─── Shelf menu ID generator ───

export function getShelfMenuId(bookId: string): string {
  return `shelf-actions-menu-${bookId}`;
}

// ─── Formatting utilities ───

export function formatUpdatedAt(iso: string, unknownLabel: string): string {
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return unknownLabel;
  return parsed.toLocaleDateString();
}

export function formatProgress(progress: number): string {
  return `${Math.round(progress)}%`;
}

export function getBulkImportStatusKey(status: string): string {
  const map: Record<string, string> = {
    importing: 'library.bulkImport.status.importing',
    success: 'library.bulkImport.status.success',
    skipped: 'library.bulkImport.status.skipped',
    failed: 'library.bulkImport.status.failed',
    cancelled: 'library.bulkImport.status.cancelled',
  };
  return map[status] || 'library.bulkImport.status.queued';
}

export function getBulkImportStatusClass(status: string): string {
  const map: Record<string, string> = {
    success: 'text-(--color-success)',
    failed: 'text-(--color-error)',
    importing: 'text-(--color-accent)',
    cancelled: 'text-(--color-warning)',
  };
  return map[status] || 'text-(--color-text-muted)';
}

// ─── Shelf helpers ───

export type ShelfBook = LibraryBookDto & {
  filePath: string;
};

export type ShelfFilter = 'all' | 'reading' | 'pending' | 'completed' | 'favorites' | 'articles';
// `author` and `file_size` are not offered by the visible sort control; they
// exist so a `sort:` token can reach the same engine (see useLibraryShelf).
export type ShelfSort = 'date_added' | 'last_read' | 'progress' | 'title' | 'author' | 'file_size';
export type ShelfView = 'grid' | 'list';

export const FILTER_OPTIONS: Array<{ key: ShelfFilter; labelKey: MessageKey }> = [
  { key: 'all', labelKey: 'shelf.filterAll' },
  { key: 'reading', labelKey: 'shelf.statusReading' },
  { key: 'pending', labelKey: 'shelf.statusToRead' },
  { key: 'completed', labelKey: 'shelf.statusCompleted' },
  { key: 'favorites', labelKey: 'shelf.filterFavorites' },
  { key: 'articles', labelKey: 'shelf.filterArticles' },
];

export const SORT_OPTIONS: Array<{ key: ShelfSort; label: string }> = [
  { key: 'date_added', label: 'Fecha agregada' },
  { key: 'last_read', label: 'Ultima lectura' },
  { key: 'progress', label: 'Progreso' },
  { key: 'title', label: 'Titulo' },
];

export function getSafeProgressPercentage(book: LibraryBookDto): number {
  return getCanonicalProgress(book);
}

export const FAVORITES_COLLECTION_ID = 1;

export function getStateLabel(book: ShelfBook, t: (key: MessageKey) => string): string {
  const progress = getSafeProgressPercentage(book);
  if (book.readingStatus === 'completed' || progress >= 100) return t('shelf.statusCompleted');
  if (progress > 0) return t('shelf.statusReading');
  if (book.collectionIds?.includes(FAVORITES_COLLECTION_ID)) return t('shelf.favorite');
  return t('shelf.statusToRead');
}

export function getTimestamp(book: ShelfBook): number {
  const parsed = Date.parse(book.updatedAt);
  return Number.isFinite(parsed) ? parsed : 0;
}

export function formatPercent(book: ShelfBook): string {
  return `${Math.round(getSafeProgressPercentage(book))}%`;
}

// ─── Book presence ───

/**
 * True when the book is actually present on this device rather than a sync
 * stub. The highlights FK guard used to create placeholder `books` rows with an
 * empty `file_path` for books that had never been downloaded here; those rows
 * have no file to open and render as "Página 0". A missing `filePath` (older
 * payloads) counts as absent so the caller fails closed.
 *
 * Delegates to `hasBookFile` in the shared HomeState leaf module so the home
 * partition and the library shelf apply the same rule from one definition.
 */
export function isRealBook(book: Pick<LibraryBookDto, 'filePath'> | undefined | null): boolean {
  return hasBookFile(book);
}
