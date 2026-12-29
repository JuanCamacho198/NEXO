/**
 * One-click Open Library cover enrichment for library books without a real cover.
 *
 * Uses `catalogFeedFetch` (Rust `fetchCatalogFeed`) for Open Library's JSON search
 * API and Rust's `fetchRemoteCover` command for binary cover downloads so CORS,
 * CSP redirects (`covers.openlibrary.org` → `archive.org`), and magic-byte image
 * validation are all handled natively without exposing webview `fetch`.
 */
import { invoke } from '$lib/shared/api/invokeWrapper';
import type { LibraryPort } from '$lib/shared/ports/LibraryPort';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import type { LibraryBookDto } from '$lib/shared/types';
import { catalogFeedFetch } from './catalogFeedTransport';
import { OpenLibraryDataSource } from './OpenLibraryDataSource';

export type RemoteCoverPayload = {
  data: number[];
  mimeType: string;
};

export type OpenLibraryCoverLookupBook = Pick<LibraryBookDto, 'id' | 'title' | 'author' | 'isbn13'>;

export type OpenLibraryCoverEnrichResult =
  { status: 'updated'; coverUrl: string; mimeType: string } | { status: 'not_found' };

export type OpenLibraryCoverEnrichDeps = {
  /** Feed-compatible fetch for Open Library JSON queries (defaults to `catalogFeedFetch`). */
  feedFetch?: typeof fetch;
  /** Binary cover fetcher (defaults to Tauri's `fetchRemoteCover` command). */
  downloadCover?: (url: string) => Promise<RemoteCoverPayload | null>;
  /** Library persistence port (defaults to `TauriLibraryAdapter`). */
  libraryPort?: Pick<LibraryPort, 'upsertBookCover'>;
  /** Max candidate cover URLs to attempt before reporting `not_found`. */
  maxAttempts?: number;
};

const DEFAULT_MAX_COVER_ATTEMPTS = 4;

/**
 * True when the book already has a real raster cover on disk. Books with no
 * cover OR with an auto-generated typographic `.svg` placeholder cover return
 * `false` so the 1-click "Find cover" button is offered.
 */
export function hasRealBookCover(
  book: Pick<LibraryBookDto, 'coverPath'> | null | undefined,
): boolean {
  if (!book || typeof book.coverPath !== 'string') return false;
  const trimmed = book.coverPath.trim();
  if (trimmed.length === 0) return false;
  const withoutQuery = trimmed.split(/[?#]/, 1)[0] ?? trimmed;
  return !withoutQuery.toLowerCase().endsWith('.svg');
}

export async function fetchRemoteCoverViaTauri(url: string): Promise<RemoteCoverPayload | null> {
  try {
    const res = await invoke<RemoteCoverPayload>('fetchRemoteCover', { url });
    if (!res || !Array.isArray(res.data) || res.data.length === 0 || !res.mimeType) {
      return null;
    }
    return res;
  } catch {
    return null;
  }
}

/**
 * Search Open Library by ISBN / title + author, download the first valid cover
 * image, and persist it with `upsertBookCover`.
 */
export async function findAndSaveOpenLibraryCover(
  book: OpenLibraryCoverLookupBook,
  deps: OpenLibraryCoverEnrichDeps = {},
): Promise<OpenLibraryCoverEnrichResult> {
  const dataSource = new OpenLibraryDataSource(deps.feedFetch ?? catalogFeedFetch);
  const downloadCover = deps.downloadCover ?? fetchRemoteCoverViaTauri;
  const libraryPort = deps.libraryPort ?? new TauriLibraryAdapter();
  const maxAttempts = Math.max(1, deps.maxAttempts ?? DEFAULT_MAX_COVER_ATTEMPTS);

  const candidates = await dataSource.searchCoverCandidates({
    title: book.title,
    author: book.author || null,
    isbn13: book.isbn13 ?? null,
  });

  if (candidates.length === 0) {
    return { status: 'not_found' };
  }

  for (const coverUrl of candidates.slice(0, maxAttempts)) {
    const payload = await downloadCover(coverUrl);
    if (!payload || payload.data.length === 0) {
      continue;
    }
    await libraryPort.upsertBookCover({
      bookId: book.id,
      data: payload.data,
      mimeType: payload.mimeType,
    });
    return { status: 'updated', coverUrl, mimeType: payload.mimeType };
  }

  return { status: 'not_found' };
}
