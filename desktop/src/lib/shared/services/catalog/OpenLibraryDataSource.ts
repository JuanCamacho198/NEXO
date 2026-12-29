/**
 * Open Library datasource — relevance enrichment + cover fallback.
 * Enforces the 1s anonymous courtesy gap between calls via a rate limiter.
 */
import { isCatalogError } from './errors';
import {
  DESKTOP_USER_AGENT,
  OL_MIN_GAP_MS,
  SEARCH_DEADLINE_MS,
  clampPageSize,
  createRateLimiter,
  fetchWithRetry,
  toCatalogError,
} from './policy';
import { mapOpenLibraryDoc, matchesBookLanguage, toIso639_2, type OpenLibraryDoc } from './mappers';
import type { CatalogBook, CatalogFilterOptions } from './CatalogProvider';

export const OPEN_LIBRARY_BASE_URL = 'https://openlibrary.org';

/**
 * `fields` projection for the ISBN-scoped identity lookup (DISC-04c). The
 * unprojected `search.json` response measured 23–386 KB; request only the
 * fields the lazy resolver reads. `ebook_access` is requested alongside the
 * identity fields as the documented minimum projection.
 */
export const OPEN_LIBRARY_ISBN_FIELDS = 'key,ia,ebook_access';

export interface OpenLibrarySearchResponse {
  numFound: number;
  docs: OpenLibraryDoc[];
}

export interface OpenLibraryCoverSearchQuery {
  title: string;
  author?: string | null;
  isbn13?: string | null;
}

export const OPEN_LIBRARY_COVER_FIELDS = 'key,title,author_name,cover_i,isbn';

function normalizeCoverMatchToken(value: string): string {
  return value
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

function scoreCoverDoc(doc: OpenLibraryDoc, title: string, author: string | null): number {
  let score = 0;
  const targetTitle = normalizeCoverMatchToken(title);
  const docTitle = normalizeCoverMatchToken(doc.title ?? '');
  if (targetTitle && docTitle) {
    if (docTitle === targetTitle) score += 100;
    else if (docTitle.includes(targetTitle) || targetTitle.includes(docTitle)) score += 50;
  }
  const targetAuthor = author ? normalizeCoverMatchToken(author) : '';
  if (targetAuthor && Array.isArray(doc.author_name)) {
    const authorWords = targetAuthor.split(' ').filter(Boolean);
    const matched = doc.author_name.some((candidate) => {
      const norm = normalizeCoverMatchToken(candidate);
      if (!norm) return false;
      return (
        norm === targetAuthor ||
        norm.includes(targetAuthor) ||
        authorWords.every((word) => norm.includes(word))
      );
    });
    if (matched) score += 60;
  }
  return score;
}

export class OpenLibraryDataSource {
  private readonly limiter = createRateLimiter(OL_MIN_GAP_MS);

  constructor(
    private readonly fetchFn: typeof fetch = fetch,
    private readonly userAgent: string = DESKTOP_USER_AGENT,
  ) {}

  /** Search usable-public docs only; borrow-restricted docs are dropped. */
  async search(
    query: string,
    page: number,
    pageSize = 24,
    filters?: CatalogFilterOptions,
  ): Promise<{
    books: CatalogBook[];
    totalCount: number;
  }> {
    const size = clampPageSize(pageSize);
    await this.limiter.waitForSlot();
    try {
      const params = new URLSearchParams({ q: query, page: String(page), limit: String(size) });
      if (filters?.language) params.set('language', toIso639_2(filters.language));
      if (filters?.sort === 'newest') params.set('sort', 'new');
      else if (filters?.sort === 'popular') params.set('sort', 'rating');
      const res = await fetchWithRetry(
        `${OPEN_LIBRARY_BASE_URL}/search.json?${params.toString()}`,
        { headers: { 'User-Agent': this.userAgent, Accept: 'application/json' } },
        this.fetchFn,
        SEARCH_DEADLINE_MS,
      );
      const data = (await res.json()) as OpenLibrarySearchResponse;
      const books = (data.docs ?? [])
        .map(mapOpenLibraryDoc)
        .filter((b): b is CatalogBook => b !== null)
        .filter((b) => matchesBookLanguage(b, filters?.language))
        .slice(0, size);
      return {
        books,
        totalCount: typeof data.numFound === 'number' ? data.numFound : books.length,
      };
    } catch (err) {
      if (isCatalogError(err)) throw err;
      toCatalogError(err, 'openlibrary request failed');
    }
  }

  /**
   * ISBN-scoped identity lookup (DISC-04c): a single `search.json` doc under
   * the `isbn:<isbn>` query, with a `fields` projection. The percent-encoded
   * colon `URLSearchParams` produces is accepted by Open Library (`isbn%3A…`
   * and `isbn:…` return the same `ia` list) — the opposite of Google Books,
   * where every colon operator answers `totalItems: 0`.
   */
  async searchByIsbn(isbn: string): Promise<OpenLibraryDoc[]> {
    await this.limiter.waitForSlot();
    try {
      const params = new URLSearchParams({
        q: `isbn:${isbn}`,
        limit: '1',
        fields: OPEN_LIBRARY_ISBN_FIELDS,
      });
      const res = await fetchWithRetry(
        `${OPEN_LIBRARY_BASE_URL}/search.json?${params.toString()}`,
        { headers: { 'User-Agent': this.userAgent, Accept: 'application/json' } },
        this.fetchFn,
        SEARCH_DEADLINE_MS,
      );
      const data = (await res.json()) as OpenLibrarySearchResponse;
      return data.docs ?? [];
    } catch (err) {
      if (isCatalogError(err)) throw err;
      toCatalogError(err, 'openlibrary request failed');
    }
  }

  /**
   * Look up candidate Open Library cover URLs for a book in the user's library
   * by ISBN and/or title + author. Unlike `search()`, this does not filter by
   * `ebook_access === 'public'` because copyrighted library books still have
   * official Open Library covers.
   */
  async searchCoverCandidates(query: OpenLibraryCoverSearchQuery): Promise<string[]> {
    const candidates: string[] = [];
    const pushUnique = (url: string): void => {
      if (!candidates.includes(url)) candidates.push(url);
    };

    const rawIsbn = (query.isbn13 ?? '').replace(/[^0-9Xx]/g, '');
    if (rawIsbn.length === 13 || rawIsbn.length === 10) {
      pushUnique(`https://covers.openlibrary.org/b/isbn/${rawIsbn}-L.jpg?default=false`);
      pushUnique(`https://covers.openlibrary.org/b/isbn/${rawIsbn}-M.jpg?default=false`);
    }

    const title = query.title.trim();
    const author = query.author?.trim() || null;

    const querySearch = async (params: URLSearchParams): Promise<OpenLibraryDoc[]> => {
      await this.limiter.waitForSlot();
      const res = await fetchWithRetry(
        `${OPEN_LIBRARY_BASE_URL}/search.json?${params.toString()}`,
        { headers: { 'User-Agent': this.userAgent, Accept: 'application/json' } },
        this.fetchFn,
        SEARCH_DEADLINE_MS,
      );
      const data = (await res.json()) as OpenLibrarySearchResponse;
      return data.docs ?? [];
    };

    try {
      let docs: OpenLibraryDoc[] = [];
      if (title.length > 0) {
        const params = new URLSearchParams({
          title,
          limit: '5',
          fields: OPEN_LIBRARY_COVER_FIELDS,
        });
        if (author) params.set('author', author);
        docs = await querySearch(params);

        // If title + author yielded no covered doc, broaden to title only.
        if (author && !docs.some((doc) => typeof doc.cover_i === 'number' && doc.cover_i > 0)) {
          const titleOnly = new URLSearchParams({
            title,
            limit: '5',
            fields: OPEN_LIBRARY_COVER_FIELDS,
          });
          docs = await querySearch(titleOnly);
        }
      } else if (rawIsbn.length === 13 || rawIsbn.length === 10) {
        const isbnParams = new URLSearchParams({
          q: `isbn:${rawIsbn}`,
          limit: '3',
          fields: OPEN_LIBRARY_COVER_FIELDS,
        });
        docs = await querySearch(isbnParams);
      }

      const withCovers = docs
        .filter((doc): doc is OpenLibraryDoc & { cover_i: number } => {
          return (
            typeof doc.cover_i === 'number' && Number.isInteger(doc.cover_i) && doc.cover_i > 0
          );
        })
        .sort((a, b) => scoreCoverDoc(b, title, author) - scoreCoverDoc(a, title, author));

      for (const doc of withCovers.slice(0, 3)) {
        pushUnique(`https://covers.openlibrary.org/b/id/${doc.cover_i}-L.jpg?default=false`);
        pushUnique(`https://covers.openlibrary.org/b/id/${doc.cover_i}-M.jpg?default=false`);
      }
    } catch (err) {
      // If we already have ISBN cover candidates, let the caller still try them.
      if (candidates.length === 0) {
        if (isCatalogError(err)) throw err;
        toCatalogError(err, 'openlibrary cover search failed');
      }
    }

    return candidates;
  }
}
