/**
 * Discover source filter — the second client-side dimension beside the genre
 * chips: loaded books are narrowed by catalog source instead of subject.
 *
 * Mirrors the Android `DiscoverSourceFilter` sealed interface: the selection is
 * either all sources or one concrete source id. `builtin:internet-archive` and
 * `builtin:internet-archive-ebooks` are unified under a single canonical
 * `"Internet Archive"` option so readers never see duplicate entries and
 * filtering matches both eBooks and audiobooks from Internet Archive.
 */
import {
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
  type CatalogBook,
  type CatalogSourceInfo,
} from '$lib/shared/services/catalog';

/** Selected catalog source; `null` means every source is in scope. */
export type DiscoverSourceFilter = string | null;

/** Sentinel for "all sources": the label is i18n, this value is not a source id. */
export const ALL_SOURCES: DiscoverSourceFilter = null;

/** Both Internet Archive built-in ids unified under one user-facing source. */
export const INTERNET_ARCHIVE_SOURCE_IDS: ReadonlySet<string> = new Set([
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
]);

/** True when `sourceId` belongs to either Internet Archive provider (audio or eBooks). */
export function isInternetArchiveSource(sourceId: string | null | undefined): boolean {
  return typeof sourceId === 'string' && INTERNET_ARCHIVE_SOURCE_IDS.has(sourceId);
}

/**
 * Canonical filter value for a source id. Both Internet Archive providers
 * collapse to `builtin:internet-archive`.
 */
export function canonicalSourceFilterId(sourceId: string): string {
  return isInternetArchiveSource(sourceId) ? BUILTIN_INTERNET_ARCHIVE : sourceId;
}

/**
 * Deduplicate the source list for the filter dropdown, merging
 * `builtin:internet-archive` and `builtin:internet-archive-ebooks` into one
 * `"Internet Archive"` option.
 */
export function unifyCatalogSources(sources: readonly CatalogSourceInfo[]): CatalogSourceInfo[] {
  const out: CatalogSourceInfo[] = [];
  const seen = new Set<string>();
  for (const source of sources) {
    const canonicalId = canonicalSourceFilterId(source.sourceId);
    if (seen.has(canonicalId)) continue;
    seen.add(canonicalId);
    if (isInternetArchiveSource(source.sourceId)) {
      out.push({
        sourceId: BUILTIN_INTERNET_ARCHIVE,
        name: 'Internet Archive',
        kind: source.kind,
      });
    } else {
      out.push(source);
    }
  }
  return out;
}

/** True when a book belongs to the selected source; "all" matches every book. */
export function matchesSource(book: CatalogBook, filter: DiscoverSourceFilter): boolean {
  if (filter === ALL_SOURCES) return true;
  if (isInternetArchiveSource(filter)) {
    return isInternetArchiveSource(book.provider);
  }
  return book.provider === filter;
}

/** Client-side source filter; an "all" selection returns the slice untouched. */
export function filterBooksBySource(
  books: CatalogBook[],
  filter: DiscoverSourceFilter,
): CatalogBook[] {
  if (filter === ALL_SOURCES) return books;
  return books.filter((book) => matchesSource(book, filter));
}

/**
 * Degrade honestly: the source set is build-dependent (Google Books is
 * key-gated, addons register at runtime), so a selection that no longer appears
 * in `listSources()` falls back to "all" instead of rendering a stuck chip row
 * or an empty grid. An "all" selection is already valid.
 */
export function reconcileSourceFilter(
  filter: DiscoverSourceFilter,
  sources: readonly CatalogSourceInfo[],
): DiscoverSourceFilter {
  if (filter === ALL_SOURCES) return ALL_SOURCES;
  if (isInternetArchiveSource(filter)) {
    return sources.some((source) => isInternetArchiveSource(source.sourceId))
      ? BUILTIN_INTERNET_ARCHIVE
      : ALL_SOURCES;
  }
  return sources.some((source) => source.sourceId === filter) ? filter : ALL_SOURCES;
}
