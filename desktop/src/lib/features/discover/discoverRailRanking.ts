import { BUILTIN_STANDARD_EBOOKS, type CatalogBook } from '$lib/shared/services/catalog';
import type { ReaderBook } from '$lib/shared/types';

const ISO_639_2_TO_1: Readonly<Record<string, string>> = {
  spa: 'es',
  esl: 'es',
  eng: 'en',
  fre: 'fr',
  fra: 'fr',
  ger: 'de',
  deu: 'de',
  por: 'pt',
  ita: 'it',
};

function normalizeLang(raw: string | null | undefined): string | null {
  if (!raw) return null;
  const base = raw.trim().toLowerCase().split(/[-_]/)[0] ?? '';
  if (base === '') return null;
  return ISO_639_2_TO_1[base] ?? base;
}

function bookMatchesPreferredLang(book: CatalogBook, preferredLang: string): boolean {
  if (book.provider === BUILTIN_STANDARD_EBOOKS) {
    return preferredLang === 'en';
  }
  if (book.languages.length === 0) return false;
  return book.languages.some((tag) => normalizeLang(tag) === preferredLang);
}

/**
 * Collect catalog item identifiers that are already downloaded and openable in
 * the user's library (non-empty `filePath`, matching either `sourceItemId` or
 * the legacy `id` key used by older Discover imports).
 */
export function collectOwnedCatalogIds(
  libraryBooks: readonly Pick<ReaderBook, 'id' | 'sourceItemId' | 'filePath'>[],
): Set<string> {
  const owned = new Set<string>();
  for (const book of libraryBooks) {
    if (book.filePath.trim().length === 0) continue;
    const sourceId = book.sourceItemId?.trim();
    if (sourceId) owned.add(sourceId);
    const id = book.id.trim();
    if (id) owned.add(id);
  }
  return owned;
}

function normalizeText(value: string): string {
  return value
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^\p{L}\p{N}\s]+/gu, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function normalizeTitle(title: string): string {
  return normalizeText(title);
}

/**
 * Strip parenthetical/bracketed edition markers so duplicate editions by the
 * same author (e.g. `"Historia de Roma (Vol. 1)"` vs `"Historia de Roma"`)
 * collapse onto a single card in a rail without merging distinct titles that
 * share a colon prefix.
 */
function normalizeBaseTitle(title: string): string {
  const withoutBrackets = title.replace(/\s*[([][^)\]]*[)\]]\s*/g, ' ');
  return normalizeText(withoutBrackets) || normalizeTitle(title);
}

function normalizeAuthorsKey(authors: readonly string[]): string {
  return authors
    .map((author) => normalizeText(author))
    .filter((author) => author !== '')
    .sort()
    .join(',');
}

/**
 * Collapse duplicate catalog editions sharing the same `id`, normalized title,
 * or normalized `(baseTitle, authors)` pair while preserving relevance order.
 * If an earlier duplicate has no cover and a later duplicate has one (with
 * matching ownership when `ownedSourceIds` is provided), the covered edition
 * replaces it in place.
 */
export function deduplicateCatalogBooksByTitle(
  books: readonly CatalogBook[],
  ownedSourceIds: ReadonlySet<string> = new Set(),
): CatalogBook[] {
  if (books.length <= 1) return [...books];
  const deduped: CatalogBook[] = [];
  const seenIds = new Set<string>();
  const indexByKey = new Map<string, number>();

  for (const book of books) {
    if (seenIds.has(book.id)) continue;
    seenIds.add(book.id);

    const titleKey = normalizeTitle(book.title) || book.id;
    const authorsKey = normalizeAuthorsKey(book.authors);
    const authorTitleKey =
      authorsKey !== '' ? `${normalizeBaseTitle(book.title)}::${authorsKey}` : null;

    const existingIdx =
      indexByKey.get(`t:${titleKey}`) ??
      (authorTitleKey !== null ? indexByKey.get(`at:${authorTitleKey}`) : undefined);

    if (existingIdx === undefined) {
      const nextIdx = deduped.length;
      indexByKey.set(`t:${titleKey}`, nextIdx);
      if (authorTitleKey !== null) indexByKey.set(`at:${authorTitleKey}`, nextIdx);
      deduped.push(book);
    } else {
      const existing = deduped[existingIdx];
      const existingHasCover = Boolean(existing?.coverUrl?.trim());
      const candidateHasCover = Boolean(book.coverUrl?.trim());
      if (
        existing &&
        !existingHasCover &&
        candidateHasCover &&
        ownedSourceIds.has(existing.id) === ownedSourceIds.has(book.id)
      ) {
        deduped[existingIdx] = book;
      }
    }
  }

  return deduped;
}

/**
 * Rank books on a Discover rail for the current reader:
 * 1. Books NOT already in the user's library come first; within them, books
 *    matching `preferredLang` (the app's active language when no explicit
 *    language filter is set) are prioritized while preserving relative order.
 * 2. Books already in the user's library are pushed to the end (never dropped
 *    so a rail is never emptied even if the user owns all titles on it).
 * 3. Duplicate editions of the same normalized title within a rail are
 *    collapsed, keeping the highest-ranked (and covered) edition.
 */
export function rankRailBooksForUser(
  books: readonly CatalogBook[],
  preferredLang: string | null | undefined,
  ownedSourceIds: ReadonlySet<string>,
): CatalogBook[] {
  if (books.length <= 1) return [...books];
  const lang = normalizeLang(preferredLang);

  const unownedPreferred: CatalogBook[] = [];
  const unownedOther: CatalogBook[] = [];
  const ownedPreferred: CatalogBook[] = [];
  const ownedOther: CatalogBook[] = [];

  for (const book of books) {
    const owned = ownedSourceIds.has(book.id);
    const matchesLang = lang !== null && bookMatchesPreferredLang(book, lang);
    if (!owned) {
      if (matchesLang) unownedPreferred.push(book);
      else unownedOther.push(book);
    } else if (matchesLang) {
      ownedPreferred.push(book);
    } else {
      ownedOther.push(book);
    }
  }

  const ranked = [...unownedPreferred, ...unownedOther, ...ownedPreferred, ...ownedOther];
  return deduplicateCatalogBooksByTitle(ranked, ownedSourceIds);
}
