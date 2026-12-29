/**
 * Reusable OPDS 1.2 Atom XML catalog parser.
 *
 * Parses standard OPDS 1.2 Acquisition Feeds (Atom 1.0 + Dublin Core +
 * OpenSearch extensions) using the platform `DOMParser` with zero external
 * XML dependencies. Used by Project Gutenberg OPDS and OAPEN OPDS datasources.
 */
import { catalogError } from './errors';
import { normalizeLanguageTag, resolveDownloadOptions, resolveDownloadUrl } from './mappers';

export const ATOM_NS = 'http://www.w3.org/2005/Atom';
export const DCTERMS_NS = 'http://purl.org/dc/terms/';
export const DC_NS = 'http://purl.org/dc/elements/1.1/';
export const OPENSEARCH_NS = 'http://a9.com/-/spec/opensearch/1.1/';

export const OPDS_REL_ACQUISITION = 'http://opds-spec.org/acquisition';
export const OPDS_REL_OPEN_ACCESS = 'http://opds-spec.org/acquisition/open-access';
export const OPDS_REL_IMAGE = 'http://opds-spec.org/image';
export const OPDS_REL_THUMBNAIL = 'http://opds-spec.org/image/thumbnail';

const EXCLUDED_ACQUISITION_RELS = new Set([
  'http://opds-spec.org/acquisition/buy',
  'http://opds-spec.org/acquisition/borrow',
  'http://opds-spec.org/acquisition/subscribe',
  'http://opds-spec.org/acquisition/sample',
]);

const DRM_MIME_FRAGMENTS = ['adobe.adept', 'drm', 'lcp+json'];

export interface OpdsLink {
  rel: string;
  href: string;
  type: string | null;
  title: string | null;
}

export interface OpdsEntry {
  id: string;
  title: string;
  authors: string[];
  summary: string | null;
  languages: string[];
  subjects: string[];
  coverUrl: string | null;
  thumbnailUrl: string | null;
  acquisitions: OpdsLink[];
  links: OpdsLink[];
  updated: string | null;
  publisher: string | null;
  identifiers: string[];
}

export interface OpdsFeed {
  id: string | null;
  title: string | null;
  totalResults: number | null;
  itemsPerPage: number | null;
  startIndex: number | null;
  nextUrl: string | null;
  searchUrl: string | null;
  entries: OpdsEntry[];
}

/**
 * `DOMParser` from the host realm, read lazily so importing this module in a
 * non-DOM build context never throws at module load.
 */
export function opdsXmlParser(): DOMParser {
  const Parser = (globalThis as { DOMParser?: typeof DOMParser }).DOMParser;
  if (typeof Parser !== 'function') {
    throw catalogError('UPSTREAM_ERROR', 'DOMParser unavailable for OPDS feed');
  }
  return new Parser();
}

/** True when a hostname is loopback, RFC-1918 LAN, `.local`/`.lan`, or a single-label host. */
export function isLocalOrLanOpdsHost(hostname: string): boolean {
  const host = hostname
    .trim()
    .replace(/^\[|\]$/g, '')
    .toLowerCase();
  if (!host) return false;
  if (host === 'localhost' || host === '::1' || host.endsWith('.local') || host.endsWith('.lan')) {
    return true;
  }
  if (!host.includes('.') && !host.includes(':')) {
    return true;
  }
  const ipv4 = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(host);
  if (ipv4) {
    const a = Number(ipv4[1]);
    const b = Number(ipv4[2]);
    const c = Number(ipv4[3]);
    const d = Number(ipv4[4]);
    if ([a, b, c, d].some((oct) => oct > 255)) return false;
    if (a === 127 || a === 10) return true;
    if (a === 192 && b === 168) return true;
    if (a === 172 && b >= 16 && b <= 31) return true;
    if (a === 169 && b === 254) return true;
    return false;
  }
  if (host.startsWith('fc') || host.startsWith('fd') || host.startsWith('fe80:')) {
    return true;
  }
  return false;
}

/**
 * Resolve a possibly-relative OPDS href against `baseUrl`.
 * By default only `https://` URLs are accepted; when `allowLocalHttp` is true
 * (for self-hosted Komga / Kavita / Calibre-Web servers), plain `http://` is
 * also accepted for loopback and private LAN hosts.
 */
export function resolveOpdsHref(
  rawHref: string | null | undefined,
  baseUrl?: string,
  allowLocalHttp = false,
): string | null {
  const trimmed = (rawHref ?? '').trim();
  if (trimmed === '') return null;
  try {
    const parsed = baseUrl ? new URL(trimmed, baseUrl) : new URL(trimmed);
    if (parsed.protocol === 'https:') return parsed.toString();
    if (allowLocalHttp && parsed.protocol === 'http:' && isLocalOrLanOpdsHost(parsed.hostname)) {
      return parsed.toString();
    }
    return null;
  } catch {
    return null;
  }
}

function decodeHtmlEntities(text: string): string {
  return text
    .replace(/&nbsp;/gi, ' ')
    .replace(/&amp;/gi, '&')
    .replace(/&lt;/gi, '<')
    .replace(/&gt;/gi, '>')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'")
    .replace(/&#x27;/gi, "'");
}

function cleanText(raw: string | null | undefined, stripHtml = false): string | null {
  if (raw == null) return null;
  const text = stripHtml
    ? decodeHtmlEntities(
        raw
          .replace(/<br\s*\/?>/gi, '\n')
          .replace(/<\/p>/gi, '\n\n')
          .replace(/<[^>]+>/g, ''),
      )
    : raw;
  const normalized = text
    .replace(/[ \t]+\n/g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .replace(/[ \t]{2,}/g, ' ')
    .trim();
  return normalized === '' ? null : normalized;
}

function isAtomElement(el: Element, localName: string): boolean {
  if (el.localName !== localName) return false;
  return el.namespaceURI === ATOM_NS || el.namespaceURI === null || el.namespaceURI === '';
}

function isDcElement(el: Element, localName: string): boolean {
  if (el.localName !== localName) return false;
  return (
    el.namespaceURI === DCTERMS_NS ||
    el.namespaceURI === DC_NS ||
    el.tagName.toLowerCase() === `dcterms:${localName}` ||
    el.tagName.toLowerCase() === `dc:${localName}`
  );
}

function isOpenSearchElement(el: Element, localName: string): boolean {
  if (el.localName !== localName) return false;
  return (
    el.namespaceURI === OPENSEARCH_NS || el.tagName.toLowerCase() === `opensearch:${localName}`
  );
}

function directChildren(parent: Element): Element[] {
  return Array.from(parent.children);
}

function firstAtomText(parent: Element, localName: string): string | null {
  for (const child of directChildren(parent)) {
    if (isAtomElement(child, localName)) {
      const type = (child.getAttribute('type') ?? '').toLowerCase();
      const text = cleanText(child.textContent, type === 'html' || type === 'xhtml');
      if (text !== null) return text;
    }
  }
  return null;
}

function firstDcText(parent: Element, localName: string): string | null {
  for (const child of directChildren(parent)) {
    if (isDcElement(child, localName)) {
      const text = cleanText(child.textContent);
      if (text !== null) return text;
    }
  }
  return null;
}

function parseNonNegativeInt(raw: string | null): number | null {
  if (raw === null) return null;
  const n = Number.parseInt(raw, 10);
  return Number.isInteger(n) && n >= 0 ? n : null;
}

function isFreeAcquisitionLink(link: OpdsLink): boolean {
  const rel = link.rel.toLowerCase();
  if (EXCLUDED_ACQUISITION_RELS.has(rel)) return false;
  const isAcqRel =
    rel === OPDS_REL_ACQUISITION ||
    rel === OPDS_REL_OPEN_ACCESS ||
    rel === 'http://opds-spec.org/acquisition/free' ||
    rel.startsWith(`${OPDS_REL_ACQUISITION}/`) ||
    rel === 'enclosure';
  if (!isAcqRel) return false;
  const mime = (link.type ?? '').toLowerCase();
  if (DRM_MIME_FRAGMENTS.some((frag) => mime.includes(frag))) return false;
  return true;
}

function parseLinks(parent: Element, baseUrl?: string, allowLocalHttp = false): OpdsLink[] {
  const links: OpdsLink[] = [];
  for (const child of directChildren(parent)) {
    if (!isAtomElement(child, 'link')) continue;
    const href = resolveOpdsHref(child.getAttribute('href'), baseUrl, allowLocalHttp);
    if (href === null) continue;
    const rel = (child.getAttribute('rel') ?? '').trim();
    const type = cleanText(child.getAttribute('type'));
    const title = cleanText(child.getAttribute('title'));
    links.push({ rel, href, type, title });
  }
  return links;
}

function parseLanguages(entry: Element, feedLang: string | null): string[] {
  const langs: string[] = [];
  const add = (raw: string | null | undefined): void => {
    const cleaned = cleanText(raw);
    if (!cleaned) return;
    const norm = normalizeLanguageTag(cleaned);
    if (norm !== '' && !langs.includes(norm)) langs.push(norm);
  };

  for (const child of directChildren(entry)) {
    if (isDcElement(child, 'language')) {
      add(child.textContent);
    }
  }
  const xmlLang = entry.getAttribute('xml:lang') ?? entry.getAttribute('lang');
  if (langs.length === 0 && xmlLang) add(xmlLang);
  if (langs.length === 0 && feedLang) add(feedLang);
  return langs;
}

function parseSubjects(entry: Element): string[] {
  const subjects: string[] = [];
  for (const child of directChildren(entry)) {
    if (!isAtomElement(child, 'category')) continue;
    const label = cleanText(child.getAttribute('label')) ?? cleanText(child.getAttribute('term'));
    if (label && !subjects.includes(label)) {
      subjects.push(label);
      if (subjects.length >= 8) break;
    }
  }
  return subjects;
}

function parseIdentifiers(entry: Element): string[] {
  const ids: string[] = [];
  for (const child of directChildren(entry)) {
    if (isDcElement(child, 'identifier')) {
      const value = cleanText(child.textContent);
      if (value && !ids.includes(value)) ids.push(value);
    }
  }
  return ids;
}

export interface ParseOpdsFeedOptions {
  /** Allow plain `http://` links pointing to localhost or private LAN hosts. */
  allowLocalHttp?: boolean;
}

/**
 * Parse an OPDS 1.2 Atom XML string into a structured `OpdsFeed`.
 * Returns an empty feed when the document is malformed or not an Atom `<feed>`.
 */
export function parseOpdsFeed(
  xml: string,
  baseUrl?: string,
  parser: DOMParser = opdsXmlParser(),
  options: ParseOpdsFeedOptions = {},
): OpdsFeed {
  const allowLocalHttp = options.allowLocalHttp === true;
  const empty: OpdsFeed = {
    id: null,
    title: null,
    totalResults: null,
    itemsPerPage: null,
    startIndex: null,
    nextUrl: null,
    searchUrl: null,
    entries: [],
  };
  if (xml.trim() === '') return empty;

  const doc = parser.parseFromString(xml, 'application/xml');
  if (doc.getElementsByTagName('parsererror').length > 0) return empty;

  const feed = doc.documentElement;
  if (feed === null || feed.localName !== 'feed') return empty;

  const feedLang = cleanText(feed.getAttribute('xml:lang') ?? feed.getAttribute('lang'));
  const feedLinks = parseLinks(feed, baseUrl, allowLocalHttp);
  const nextLink = feedLinks.find((l) => l.rel.toLowerCase() === 'next');
  const searchLink = feedLinks.find((l) => l.rel.toLowerCase() === 'search');

  let totalResults: number | null = null;
  let itemsPerPage: number | null = null;
  let startIndex: number | null = null;
  for (const child of directChildren(feed)) {
    if (isOpenSearchElement(child, 'totalResults')) {
      totalResults = parseNonNegativeInt(cleanText(child.textContent));
    } else if (isOpenSearchElement(child, 'itemsPerPage')) {
      itemsPerPage = parseNonNegativeInt(cleanText(child.textContent));
    } else if (isOpenSearchElement(child, 'startIndex')) {
      startIndex = parseNonNegativeInt(cleanText(child.textContent));
    }
  }

  const entries: OpdsEntry[] = [];
  for (const child of directChildren(feed)) {
    if (!isAtomElement(child, 'entry')) continue;
    const title = firstAtomText(child, 'title');
    const id = firstAtomText(child, 'id');
    if (title === null || id === null) continue;

    const authors = directChildren(child)
      .filter((el) => isAtomElement(el, 'author'))
      .map((authorEl) => firstAtomText(authorEl, 'name'))
      .filter((name): name is string => name !== null);

    const summary = firstAtomText(child, 'summary') ?? firstAtomText(child, 'content');
    const links = parseLinks(child, baseUrl, allowLocalHttp);
    const acquisitions = links.filter(isFreeAcquisitionLink);

    const imageLink =
      links.find((l) => l.rel === OPDS_REL_IMAGE) ??
      links.find((l) => l.rel === 'x-stanza-cover-image');
    const thumbLink =
      links.find((l) => l.rel === OPDS_REL_THUMBNAIL) ??
      links.find((l) => l.rel === 'x-stanza-cover-image-thumbnail');

    entries.push({
      id,
      title,
      authors,
      summary,
      languages: parseLanguages(child, feedLang),
      subjects: parseSubjects(child),
      coverUrl: imageLink?.href ?? null,
      thumbnailUrl: thumbLink?.href ?? null,
      acquisitions,
      links,
      updated: firstAtomText(child, 'updated'),
      publisher: firstDcText(child, 'publisher'),
      identifiers: parseIdentifiers(child),
    });
  }

  return {
    id: firstAtomText(feed, 'id'),
    title: firstAtomText(feed, 'title'),
    totalResults,
    itemsPerPage,
    startIndex,
    nextUrl: nextLink?.href ?? null,
    searchUrl: searchLink?.href ?? null,
    entries,
  };
}

function epubVariantScore(href: string): number {
  const lower = href.toLowerCase();
  if (lower.includes('noimages')) return 1;
  if (lower.includes('epub3') && lower.includes('images')) return 4;
  if (lower.includes('.images')) return 3;
  return 2;
}

/**
 * Build a canonical `formats` map (`mimeType -> httpsUrl`) and primary
 * `downloadUrl` (EPUB preferred, PDF fallback) from an OPDS entry's
 * DRM-free acquisition links.
 */
export function extractOpdsFormats(acquisitions: readonly OpdsLink[]): {
  formats: Record<string, string>;
  downloadUrl: string | null;
} {
  const formats: Record<string, string> = {};
  for (const link of acquisitions) {
    const mime = (link.type ?? '').trim();
    if (mime === '') continue;
    // Prefer illustrated EPUB3/EPUB over noimages when both share `application/epub+zip`.
    const lowerMime = mime.toLowerCase();
    const isEpub = lowerMime.startsWith('application/epub+zip');
    const existing = formats[mime];
    if (existing === undefined) {
      formats[mime] = link.href;
    } else if (isEpub && epubVariantScore(link.href) > epubVariantScore(existing)) {
      formats[mime] = link.href;
    }
  }

  let downloadUrl: string | null = null;
  if (resolveDownloadOptions(formats).length > 0) {
    try {
      downloadUrl = resolveDownloadUrl(formats, true);
    } catch {
      downloadUrl = null;
    }
  }
  return { formats, downloadUrl };
}
