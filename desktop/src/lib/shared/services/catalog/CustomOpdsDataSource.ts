/**
 * Custom OPDS 1.2 DataSource for self-hosted servers (Komga, Kavita, Calibre-Web).
 *
 * Uses the native Rust `fetchCustomOpdsFeed` command (bypassing webview CORS,
 * supporting HTTPS + LAN HTTP + optional Basic Auth) and parses Atom XML via
 * the shared `OpdsCatalogParser` with `allowLocalHttp: true`.
 */
import { invoke } from '$lib/shared/api/invokeWrapper';
import { discardRemoteDownload, downloadCustomOpdsBook } from '$lib/shared/api/downloadApi';
import { TauriLibraryAdapter } from '$lib/shared/ports/adapters/tauri/TauriLibraryAdapter';
import type { LibraryPort } from '$lib/shared/ports/LibraryPort';
import { opdsXmlParser, parseOpdsFeed, type OpdsEntry, type OpdsLink } from './OpdsCatalogParser';
import type { CustomOpdsServer } from './CustomOpdsStore';

export type CustomOpdsDownloadFormat = 'cbz' | 'cb7' | 'cbr' | 'epub' | 'pdf';

export interface CustomOpdsDownloadOption {
  readonly format: CustomOpdsDownloadFormat;
  readonly label: string;
  readonly url: string;
  readonly mimeType: string;
}

export interface CustomOpdsNavigationItem {
  readonly id: string;
  readonly title: string;
  readonly summary: string | null;
  readonly href: string;
}

export interface CustomOpdsBook {
  readonly id: string;
  readonly title: string;
  readonly authors: readonly string[];
  readonly summary: string | null;
  readonly coverUrl: string | null;
  readonly downloads: readonly CustomOpdsDownloadOption[];
  readonly primaryDownload: CustomOpdsDownloadOption;
}

export interface CustomOpdsBrowseResult {
  readonly feedTitle: string;
  readonly feedUrl: string;
  readonly navigation: readonly CustomOpdsNavigationItem[];
  readonly books: readonly CustomOpdsBook[];
  readonly nextUrl: string | null;
  readonly searchUrl: string | null;
}

export interface CustomOpdsConnectionResult {
  readonly ok: boolean;
  readonly title: string | null;
  readonly entryCount: number;
  readonly error: string | null;
}

export type CustomOpdsFetchFn = (
  url: string,
  auth?: { username?: string | null; password?: string | null },
) => Promise<string>;

const FORMAT_PRIORITY: readonly CustomOpdsDownloadFormat[] = ['cbz', 'cb7', 'epub', 'pdf', 'cbr'];

const FORMAT_LABELS: Readonly<Record<CustomOpdsDownloadFormat, string>> = {
  cbz: 'CBZ',
  cb7: 'CB7',
  cbr: 'CBR',
  epub: 'EPUB',
  pdf: 'PDF',
};

function classifyOpdsDownloadFormat(link: OpdsLink): CustomOpdsDownloadFormat | null {
  const mime = (link.type ?? '').split(';', 1)[0]!.trim().toLowerCase();
  if (mime === 'application/vnd.comicbook+zip' || mime === 'application/x-cbz') return 'cbz';
  if (mime === 'application/x-cb7' || mime === 'application/x-7z-compressed') return 'cb7';
  if (mime === 'application/vnd.comicbook-rar' || mime === 'application/x-cbr') return 'cbr';
  if (mime === 'application/epub+zip') return 'epub';
  if (mime === 'application/pdf') return 'pdf';

  const cleanPath = (link.href.split(/[?#]/, 1)[0] ?? '').toLowerCase();
  if (cleanPath.endsWith('.cbz')) return 'cbz';
  if (cleanPath.endsWith('.cb7')) return 'cb7';
  if (cleanPath.endsWith('.cbr')) return 'cbr';
  if (cleanPath.endsWith('.epub')) return 'epub';
  if (cleanPath.endsWith('.pdf')) return 'pdf';
  return null;
}

/** Extracts supported comic & ebook acquisitions (`cbz`, `cb7`, `epub`, `pdf`, `cbr`). */
export function extractCustomOpdsDownloads(
  acquisitions: readonly OpdsLink[],
): CustomOpdsDownloadOption[] {
  const byFormat = new Map<CustomOpdsDownloadFormat, CustomOpdsDownloadOption>();
  for (const link of acquisitions) {
    const format = classifyOpdsDownloadFormat(link);
    if (!format || byFormat.has(format)) continue;
    byFormat.set(format, {
      format,
      label: FORMAT_LABELS[format],
      url: link.href,
      mimeType: link.type ?? '',
    });
  }
  const ordered: CustomOpdsDownloadOption[] = [];
  for (const format of FORMAT_PRIORITY) {
    const option = byFormat.get(format);
    if (option) ordered.push(option);
  }
  return ordered;
}

function findNavigationHref(entry: OpdsEntry): string | null {
  const navLink = entry.links.find((link) => {
    const rel = link.rel.toLowerCase();
    const type = (link.type ?? '').toLowerCase();
    if (rel.startsWith('http://opds-spec.org/acquisition') || rel === 'enclosure') return false;
    if (rel.includes('image') || rel.includes('thumbnail')) return false;
    if (
      type.includes('application/atom+xml') ||
      rel === 'subsection' ||
      rel === 'http://opds-spec.org/sort/new' ||
      rel === 'http://opds-spec.org/sort/popular' ||
      rel === 'http://opds-spec.org/crawlable'
    ) {
      return true;
    }
    return false;
  });
  return navLink?.href ?? null;
}

/**
 * Resolves an OPDS search URL for Komga, Kavita, Calibre-Web, or OpenSearch
 * templates (`{searchTerms}`).
 */
export function buildCustomOpdsSearchUrl(
  baseFeedUrl: string,
  query: string,
  searchTemplateUrl?: string | null,
): string {
  const encoded = encodeURIComponent(query.trim());
  const template = searchTemplateUrl?.trim();
  if (template) {
    if (/\{searchTerms\}|%7BsearchTerms%7D/i.test(template)) {
      return template.replace(/\{searchTerms\}|%7BsearchTerms%7D/gi, encoded);
    }
    try {
      const parsed = new URL(template, baseFeedUrl);
      parsed.searchParams.set('search', query.trim());
      return parsed.toString();
    } catch {
      // fall through to base URL
    }
  }
  const fallback = new URL(baseFeedUrl);
  fallback.searchParams.set('search', query.trim());
  return fallback.toString();
}

export async function tauriCustomOpdsFetch(
  url: string,
  auth?: { username?: string | null; password?: string | null },
): Promise<string> {
  return invoke<string>('fetchCustomOpdsFeed', {
    payload: {
      url,
      ...(auth?.username ? { username: auth.username } : {}),
      ...(auth?.password ? { password: auth.password } : {}),
    },
  });
}

export class CustomOpdsDataSource {
  constructor(
    private readonly fetchFeed: CustomOpdsFetchFn = tauriCustomOpdsFetch,
    private readonly parserFactory: () => DOMParser = opdsXmlParser,
  ) {}

  async browse(server: CustomOpdsServer, feedUrl?: string): Promise<CustomOpdsBrowseResult> {
    const targetUrl = feedUrl?.trim() || server.url;
    const xml = await this.fetchFeed(targetUrl, {
      username: server.username,
      password: server.password,
    });
    return this.parseBrowseXml(xml, targetUrl, server.name);
  }

  async search(
    server: CustomOpdsServer,
    query: string,
    searchTemplateUrl?: string | null,
  ): Promise<CustomOpdsBrowseResult> {
    const trimmed = query.trim();
    if (!trimmed) return this.browse(server);

    let template = searchTemplateUrl ?? null;
    if (!template) {
      try {
        const root = await this.browse(server);
        template = root.searchUrl;
      } catch {
        template = null;
      }
    }

    // If searchUrl points to an OpenSearch XML description, resolve its Atom template URL.
    if (
      template &&
      !template.includes('{searchTerms}') &&
      template.toLowerCase().includes('opensearch')
    ) {
      try {
        const osXml = await this.fetchFeed(template, {
          username: server.username,
          password: server.password,
        });
        const match = /<Url\b[^>]*template=["']([^"']+)["']/i.exec(osXml);
        if (match?.[1]) {
          template = new URL(match[1].replace(/&amp;/g, '&'), template).toString();
        }
      } catch {
        // Fallback to `?search=` query parameter on the search URL.
      }
    }

    const searchUrl = buildCustomOpdsSearchUrl(server.url, trimmed, template);
    const xml = await this.fetchFeed(searchUrl, {
      username: server.username,
      password: server.password,
    });
    return this.parseBrowseXml(xml, searchUrl, server.name);
  }

  async testConnection(server: CustomOpdsServer): Promise<CustomOpdsConnectionResult> {
    try {
      const result = await this.browse(server);
      return {
        ok: true,
        title: result.feedTitle || server.name,
        entryCount: result.books.length + result.navigation.length,
        error: null,
      };
    } catch (err) {
      return {
        ok: false,
        title: null,
        entryCount: 0,
        error: err instanceof Error ? err.message : String(err),
      };
    }
  }

  parseBrowseXml(xml: string, baseUrl: string, fallbackTitle: string): CustomOpdsBrowseResult {
    const feed = parseOpdsFeed(xml, baseUrl, this.parserFactory(), { allowLocalHttp: true });
    const navigation: CustomOpdsNavigationItem[] = [];
    const books: CustomOpdsBook[] = [];

    for (const entry of feed.entries) {
      const downloads = extractCustomOpdsDownloads(entry.acquisitions);
      if (downloads.length > 0) {
        books.push({
          id: entry.id,
          title: entry.title,
          authors: entry.authors,
          summary: entry.summary,
          coverUrl: entry.thumbnailUrl ?? entry.coverUrl,
          downloads,
          primaryDownload: downloads[0]!,
        });
        continue;
      }
      const navHref = findNavigationHref(entry);
      if (navHref) {
        navigation.push({
          id: entry.id,
          title: entry.title,
          summary: entry.summary,
          href: navHref,
        });
      }
    }

    return {
      feedTitle: feed.title ?? fallbackTitle,
      feedUrl: baseUrl,
      navigation,
      books,
      nextUrl: feed.nextUrl,
      searchUrl: feed.searchUrl,
    };
  }
}

export async function downloadCustomOpdsBookToLibrary(
  server: CustomOpdsServer,
  book: CustomOpdsBook,
  option: CustomOpdsDownloadOption = book.primaryDownload,
  libraryPort: LibraryPort = new TauriLibraryAdapter(),
): Promise<{ bookId: string }> {
  const transferId = `opds-${crypto.randomUUID()}`;
  const downloaded = await downloadCustomOpdsBook({
    transferId,
    url: option.url,
    format: option.format,
    ...(server.username ? { username: server.username } : {}),
    ...(server.password ? { password: server.password } : {}),
  });

  try {
    const bytes = await libraryPort.getFileBytes(downloaded.filePath);
    const bookId = crypto.randomUUID();
    await libraryPort.saveBookFile(bookId, Array.from(bytes), {
      title: book.title,
      author: book.authors[0] ?? '',
      format: option.format,
      sourceItemId: `opds:${server.id}:${book.id}`,
    });
    return { bookId };
  } finally {
    void discardRemoteDownload(downloaded.filePath).catch(() => {});
  }
}
