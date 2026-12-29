import { openUrl } from '@tauri-apps/plugin-opener';
import type { LibraryBookDto } from '$lib/shared/types';
import { validateWebArticleUrl } from '$lib/shared/validation/webArticleUrl';

export const WEB_ARTICLE_SOURCE_ADDON_PREFIX = 'web-article';
export const WEB_ARTICLE_WORDS_PER_MINUTE = 200;

export type WebArticleBookLike = Pick<
  LibraryBookDto,
  'sourceAddonId' | 'sourceItemId' | 'sourceUrl' | 'estimatedReadMinutes' | 'tags'
>;

export function estimateReadMinutesFromWordCount(wordCount: number): number | null {
  if (!Number.isFinite(wordCount) || wordCount <= 0) return null;
  return Math.max(1, Math.ceil(wordCount / WEB_ARTICLE_WORDS_PER_MINUTE));
}

export function estimateReadMinutesFromText(text: string): number | null {
  const trimmed = text.trim();
  if (!trimmed) return null;
  const words = trimmed.split(/\s+/).filter((token) => token.length > 0).length;
  return estimateReadMinutesFromWordCount(words);
}

function normalizeSafeHttpsUrl(raw: string | null | undefined): string | null {
  if (typeof raw !== 'string') return null;
  const result = validateWebArticleUrl(raw);
  return result.ok ? result.url : null;
}

function hasWebArticleProvenance(book: WebArticleBookLike | null | undefined): boolean {
  const addonId = book?.sourceAddonId?.trim();
  if (!addonId) return false;
  return (
    addonId === WEB_ARTICLE_SOURCE_ADDON_PREFIX ||
    addonId.startsWith(`${WEB_ARTICLE_SOURCE_ADDON_PREFIX}:`)
  );
}

/**
 * Returns the validated public HTTPS source URL for a saved web article, or null
 * when the book has no valid web article source URL.
 */
export function getWebArticleSourceUrl(book: WebArticleBookLike | null | undefined): string | null {
  if (!book) return null;
  const explicit = normalizeSafeHttpsUrl(book.sourceUrl);
  if (explicit) return explicit;
  if (hasWebArticleProvenance(book)) {
    return normalizeSafeHttpsUrl(book.sourceItemId);
  }
  return null;
}

/**
 * Returns the clean display hostname (without leading `www.`) for a web article's
 * source URL, or null when unavailable.
 */
export function getWebArticleSourceDomain(
  bookOrUrl: WebArticleBookLike | string | null | undefined,
): string | null {
  const url =
    typeof bookOrUrl === 'string'
      ? normalizeSafeHttpsUrl(bookOrUrl)
      : getWebArticleSourceUrl(bookOrUrl);
  if (!url) return null;
  try {
    const host = new URL(url).hostname.toLowerCase();
    return host.startsWith('www.') ? host.slice(4) : host;
  } catch {
    return null;
  }
}

/**
 * Identifies whether a library book was saved from the web (HTML article or direct PDF URL).
 */
export function isWebArticleBook(book: WebArticleBookLike | null | undefined): boolean {
  if (!book) return false;
  if (hasWebArticleProvenance(book)) return true;
  if (getWebArticleSourceUrl(book) !== null) return true;
  if (book.tags?.some((tag) => tag.trim().toLowerCase() === WEB_ARTICLE_SOURCE_ADDON_PREFIX)) {
    return true;
  }
  return false;
}

/**
 * Resolves the estimated reading time in minutes for a saved web article.
 */
export function getEstimatedReadMinutes(
  book: WebArticleBookLike | null | undefined,
): number | null {
  if (!book) return null;
  if (
    typeof book.estimatedReadMinutes === 'number' &&
    Number.isFinite(book.estimatedReadMinutes) &&
    book.estimatedReadMinutes > 0
  ) {
    return Math.max(1, Math.round(book.estimatedReadMinutes));
  }
  const addonId = book.sourceAddonId?.trim();
  if (addonId?.startsWith(`${WEB_ARTICLE_SOURCE_ADDON_PREFIX}:`)) {
    const raw = addonId.slice(WEB_ARTICLE_SOURCE_ADDON_PREFIX.length + 1);
    const parsed = Number.parseInt(raw, 10);
    if (Number.isFinite(parsed) && parsed > 0) {
      return parsed;
    }
  }
  return null;
}

export function formatEstimatedReadMinutes(minutes: number): string {
  return `~${Math.max(1, Math.round(minutes))} min`;
}

/**
 * Opens an article's original source URL in the external browser strictly after
 * verifying it is a public HTTPS URL (blocks http:, javascript:, file:, private hosts).
 */
export async function openOriginalSourceUrl(
  rawUrl: string | null | undefined,
  opener: (url: string) => Promise<void> = openUrl,
): Promise<boolean> {
  const safeUrl = normalizeSafeHttpsUrl(rawUrl);
  if (!safeUrl) return false;
  await opener(safeUrl);
  return true;
}
