import {
  BUILTIN_DOAB_OAPEN,
  BUILTIN_GUTENBERG_OPDS,
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
  BUILTIN_LIBRIVOX,
  BUILTIN_STANDARD_EBOOKS,
  BUILTIN_WIKISOURCE,
  catalogError,
  normalizeLanguageTag,
  type CatalogBook,
  type CatalogFilterOptions,
  type CatalogLanguageCode,
  type CatalogProvider,
  type CatalogSource,
  type PagedResult,
} from '$lib/shared/services/catalog';
import type { MessageKey } from '$lib/shared/i18n/messages.en';
import type { DiscoverMediaFilter } from './discoverMediaFilter';
import { audiobookTopicEntryFor, topicEntriesFor } from './railRotation';

/**
 * One rail, as a discriminated union so each source is reached through the
 * resolution its upstream actually supports:
 *
 * - `topic` — a Gutendex `?topic=` search of a curated, closed topic term.
 * - `popular` — the Gutendex all-time download ordering (`?sort=popular`).
 * - `opds` — the Standard Ebooks newest-releases OPDS/Atom shelf.
 * - `source` — a dedicated DRM-free eBook catalog shelf.
 * - `audiobook` — one of the four curated public-domain audiobook shelves
 *   (app language, popular classics, Internet Archive audio collection, or the
 *   daily rotating narrated genre).
 *
 * The union is the reason `loadRail` needs no capability probing at the call
 * site: the spec already names the source that can answer it.
 *
 * Google Books LEFT the rail plan (its `author` kind is gone) but stays a
 * registered provider: it is still a search source, still detail-routable, and
 * still what a rail scope browses. Deleting the provider would break search.
 */
export type DiscoverRailSpec =
  | { kind: 'topic'; term: string; titleKey: MessageKey }
  | { kind: 'popular'; titleKey: MessageKey }
  | { kind: 'opds'; titleKey: MessageKey }
  | {
      kind: 'source';
      sourceId: CatalogSource;
      source: DiscoverRailSource;
      titleKey: MessageKey;
    }
  | {
      kind: 'audiobook';
      audiobookKind: 'language' | 'classics' | 'archive' | 'topic';
      sourceId: CatalogSource;
      source: DiscoverRailSource;
      titleKey: MessageKey;
      /** Closed-table narrated genre term, present when `audiobookKind === 'topic'`. */
      term?: string;
    };

/**
 * The upstream a rail is served from. Rails of one source share that source's
 * quota and outage, so they are reported together: when every rail of a source
 * fails the page shows ONE notice naming it, instead of one identical sentence
 * per shelf.
 */
export type DiscoverRailSource =
  | 'googlebooks'
  | 'gutendex'
  | 'standard-ebooks'
  | 'internet-archive-ebooks'
  | 'gutenberg-opds'
  | 'wikisource'
  | 'doab-oapen'
  | 'librivox'
  | 'internet-archive';

/** Source of a rail spec; the fixed-source shelves are one rail each. */
export function railSourceOf(spec: DiscoverRailSpec): DiscoverRailSource {
  switch (spec.kind) {
    case 'topic':
      return 'gutendex';
    case 'popular':
      return 'gutendex';
    case 'opds':
      return 'standard-ebooks';
    case 'source':
      return spec.source;
    case 'audiobook':
      return spec.source;
  }
}

/** Media family owned by a rail spec (`book` for eBook shelves, `audiobook` for audio shelves). */
export function railMediaTypeOf(spec: DiscoverRailSpec): 'book' | 'audiobook' {
  return spec.kind === 'audiobook' ? 'audiobook' : 'book';
}

/**
 * The source a rail is fetched THROUGH. It is the same as `railSourceOf`
 * except on a degraded build: when Google Books is absent, the topic and
 * popular shelves are served by the provider's in-memory Gutendex fallback,
 * whose identifier carries that fallback's own tag. Reporting it honestly keeps
 * a grouped notice from naming a source the build did not actually call.
 */
export function railServingSourceOf(spec: DiscoverRailSpec): DiscoverRailSource {
  return railSourceOf(spec);
}

/** i18n key naming the source in a grouped failure notice. */
export const RAIL_SOURCE_LABEL_KEYS: Record<DiscoverRailSource, MessageKey> = {
  googlebooks: 'discover.rail.group.googlebooks',
  gutendex: 'discover.rail.group.gutendex',
  'standard-ebooks': 'discover.rail.group.standardEbooks',
  'internet-archive-ebooks': 'discover.rail.group.internetArchiveEbooks',
  'gutenberg-opds': 'discover.rail.group.gutenbergOpds',
  wikisource: 'discover.rail.group.wikisource',
  'doab-oapen': 'discover.rail.group.doabOapen',
  librivox: 'discover.rail.group.librivox',
  'internet-archive': 'discover.rail.group.internetArchive',
};

/** The two rotating topic shelves' share of the plan. */
export const DISCOVER_TOPIC_RAIL_COUNT = 2;
/** Full eBook source pool kept behind the 5-rail visible cap (for silent fallback promotion). */
export const DISCOVER_BOOK_RAIL_COUNT = 8;
/** Four dedicated public-domain audiobook shelves. */
export const DISCOVER_AUDIOBOOK_RAIL_COUNT = 4;
/**
 * Twelve pooled rails: 8 eBook rails (2 rotating Gutendex topics, 1 Gutendex
 * popular, Standard Ebooks, Internet Archive eBooks, Project Gutenberg OPDS,
 * Wikisource, DOAB/OAPEN) plus 4 audiobook rails (LibriVox in app language,
 * LibriVox classics, Internet Archive Audio, daily rotating narrated genre).
 * Fixed pool length so index-stable positions never renumber on failure, while
 * the visible eBook budget caps rendered eBook rails at `MAX_VISIBLE_BOOK_RAILS`.
 */
export const DISCOVER_RAIL_COUNT = DISCOVER_BOOK_RAIL_COUNT + DISCOVER_AUDIOBOOK_RAIL_COUNT;
/** Maximum eBook rails rendered at once (balanced 2 Gutendex + 3 others, or up to 5 others on fallback). */
export const MAX_VISIBLE_BOOK_RAILS = 5;
/** Preferred Gutendex share inside the 5 visible eBook rails when other sources are healthy. */
export const PREFERRED_GUTENDEX_BOOK_RAILS = 2;
/**
 * Fallback render count used only until the rail container's width is
 * measured. Once measured, the visible count comes from
 * `deriveVisibleRailCount(containerWidth)` so the row is filled at any width.
 */
export const DISCOVER_RAIL_LIMIT = 6;
/**
 * "Ver todo" scope page size. Kept as the historical first-page bound; the
 * Google Books datasource already clamps its own page to `MIN_PAGE_SIZE`.
 */
export const RAIL_SCOPE_LIMIT = 24;

/**
 * The rail grid renders `repeat(auto-fill, minmax(160px, 1fr))` with `gap-3`
 * (0.75rem at a 16px root = 12px). Both numbers are mirrored here so the
 * derived card count matches the columns the browser actually creates.
 */
export const RAIL_CARD_MIN_WIDTH_PX = 160;
export const RAIL_CARD_GAP_PX = 12;
/** A very narrow window still shows a useful handful of cards, never one. */
export const MIN_VISIBLE_RAIL_CARDS = 2;
/** Upper bound per rail, so an ultra-wide monitor cannot fan out unbounded. */
export const MAX_VISIBLE_RAIL_CARDS = 24;
/** Fetched per rail: the widest row any supported viewport can render. */
export const DISCOVER_RAIL_FETCH_LIMIT = MAX_VISIBLE_RAIL_CARDS;

/**
 * Columns that fit in `containerWidth` for a one-row rail, floored at
 * `MIN_VISIBLE_RAIL_CARDS` and capped at `MAX_VISIBLE_RAIL_CARDS`. An
 * unmeasured container (0, negative or non-finite) falls back to
 * `DISCOVER_RAIL_LIMIT` instead of collapsing the rail.
 */
export function deriveVisibleRailCount(containerWidth: number): number {
  if (!Number.isFinite(containerWidth) || containerWidth <= 0) {
    return DISCOVER_RAIL_LIMIT;
  }
  const columns = Math.floor(
    (containerWidth + RAIL_CARD_GAP_PX) / (RAIL_CARD_MIN_WIDTH_PX + RAIL_CARD_GAP_PX),
  );
  return Math.max(MIN_VISIBLE_RAIL_CARDS, Math.min(MAX_VISIBLE_RAIL_CARDS, columns));
}

/**
 * Audiobook rail cover filter: drops coverless audiobook entries so the visual
 * audiobook shelves stay crisp and degrade silently when an upstream page has
 * no artwork. eBook rails never pass through this helper (they keep text cards).
 */
export function filterAudiobookRailCovers(books: readonly CatalogBook[]): CatalogBook[] {
  return books.filter((item) => typeof item.coverUrl === 'string' && item.coverUrl.trim() !== '');
}

/**
 * Strict language filter for language-specific shelves ("Audiobooks in your
 * language"): requires the book's primary language tag to match `language` so
 * EN/DE/FR/unknown audiobooks can never leak into a Spanish (or other locale)
 * shelf.
 */
export function filterBooksByStrictLanguage(
  books: readonly CatalogBook[],
  language: CatalogLanguageCode,
): CatalogBook[] {
  return books.filter((item) => {
    const primary = item.languages[0];
    return typeof primary === 'string' && normalizeLanguageTag(primary) === language;
  });
}

/**
 * Select at most `MAX_VISIBLE_BOOK_RAILS` (5) loaded eBook rails with balanced
 * source mixing and automatic silent fallback:
 * - When Gutendex and other sources are both healthy: 2 Gutendex + 3 others.
 * - When Gutendex fails, times out, or is still loading: other sources
 *   automatically promote to fill up to 5 slots.
 * - When other sources are fewer than 3 (e.g. outage or source filter): extra
 *   Gutendex rails fill the remaining slots up to 5.
 * Preserves the plan's relative order among the chosen rails.
 */
export function selectVisibleBookRails<T extends { spec: DiscoverRailSpec }>(
  loadedBookRails: readonly T[],
): T[] {
  const gutendex: T[] = [];
  const others: T[] = [];
  for (const rail of loadedBookRails) {
    if (railSourceOf(rail.spec) === 'gutendex') gutendex.push(rail);
    else others.push(rail);
  }
  const baseGutendexCount = Math.min(gutendex.length, PREFERRED_GUTENDEX_BOOK_RAILS);
  const otherCount = Math.min(others.length, MAX_VISIBLE_BOOK_RAILS - baseGutendexCount);
  const gutendexCount = Math.min(gutendex.length, MAX_VISIBLE_BOOK_RAILS - otherCount);

  const selected = new Set<T>([
    ...gutendex.slice(0, gutendexCount),
    ...others.slice(0, otherCount),
  ]);
  return loadedBookRails.filter((rail) => selected.has(rail));
}

export interface VisibleDiscoverRailEntry<TState extends { kind: string }> {
  /** Stable index in `specs`/`rails` so callbacks target the exact underlying rail. */
  index: number;
  spec: DiscoverRailSpec;
  state: TState;
  books: CatalogBook[];
}

/**
 * Choose and order the rendered rails for the active `mediaFilter`:
 * - `'book'`: only loaded eBook rails, capped at 5 via `selectVisibleBookRails`.
 * - `'audiobook'`: only loaded audiobook rails (up to 4).
 * - `'all'`: interleaves `book -> audiobook -> book -> audiobook ...` using the
 *   capped eBook selection (max 5) and all loaded audiobook rails (up to 4).
 */
export function selectAndOrderVisibleRails<TState extends { kind: string }>(
  entries: readonly VisibleDiscoverRailEntry<TState>[],
  mediaFilter: DiscoverMediaFilter,
): VisibleDiscoverRailEntry<TState>[] {
  const loaded = entries.filter((entry) => entry.state.kind === 'Loaded' && entry.books.length > 0);
  const bookRails = selectVisibleBookRails(
    loaded.filter((entry) => railMediaTypeOf(entry.spec) === 'book'),
  );
  const audioRails = loaded.filter((entry) => railMediaTypeOf(entry.spec) === 'audiobook');

  if (mediaFilter === 'book') return bookRails;
  if (mediaFilter === 'audiobook') return audioRails;

  const interleaved: VisibleDiscoverRailEntry<TState>[] = [];
  const maxLen = Math.max(bookRails.length, audioRails.length);
  for (let i = 0; i < maxLen; i += 1) {
    if (i < bookRails.length) interleaved.push(bookRails[i]!);
    if (i < audioRails.length) interleaved.push(audioRails[i]!);
  }
  return interleaved;
}

/**
 * Index-stable rail plan: the day's two rotating topic shelves first, then the
 * fixed eBook shelves, then the four audiobook shelves. Rebuilt per refresh, so
 * crossing local midnight rolls the topic and daily narrated genre windows
 * forward; the selection formulas live in `railRotation.ts`. Fixed rails never
 * move, so a settled rail is never renumbered by a neighbour's failure.
 */
export function buildRailSpecs(
  now: Date = new Date(),
  topicRotationOffset: number = 0,
): readonly DiscoverRailSpec[] {
  const topicRails: DiscoverRailSpec[] = topicEntriesFor(
    now,
    DISCOVER_TOPIC_RAIL_COUNT,
    topicRotationOffset,
  ).map((entry) => ({
    kind: 'topic',
    term: entry.term,
    titleKey: entry.titleKey,
  }));
  const audioTopic = audiobookTopicEntryFor(now);
  return [
    ...topicRails,
    { kind: 'popular', titleKey: 'discover.rail.gutendexPopular' },
    { kind: 'opds', titleKey: 'discover.rail.standardEbooks' },
    {
      kind: 'source',
      sourceId: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
      source: 'internet-archive-ebooks',
      titleKey: 'discover.rail.internetArchiveEbooks',
    },
    {
      kind: 'source',
      sourceId: BUILTIN_GUTENBERG_OPDS,
      source: 'gutenberg-opds',
      titleKey: 'discover.rail.gutenbergOpds',
    },
    {
      kind: 'source',
      sourceId: BUILTIN_WIKISOURCE,
      source: 'wikisource',
      titleKey: 'discover.rail.wikisource',
    },
    {
      kind: 'source',
      sourceId: BUILTIN_DOAB_OAPEN,
      source: 'doab-oapen',
      titleKey: 'discover.rail.doabOapen',
    },
    {
      kind: 'audiobook',
      audiobookKind: 'language',
      sourceId: BUILTIN_LIBRIVOX,
      source: 'librivox',
      titleKey: 'discover.rail.audiobooksInLanguage',
    },
    {
      kind: 'audiobook',
      audiobookKind: 'classics',
      sourceId: BUILTIN_LIBRIVOX,
      source: 'librivox',
      titleKey: 'discover.rail.narratedClassics',
    },
    {
      kind: 'audiobook',
      audiobookKind: 'archive',
      sourceId: BUILTIN_INTERNET_ARCHIVE,
      source: 'internet-archive',
      titleKey: 'discover.rail.audioCollection',
    },
    {
      kind: 'audiobook',
      audiobookKind: 'topic',
      sourceId: BUILTIN_LIBRIVOX,
      source: 'librivox',
      titleKey: audioTopic.titleKey,
      term: audioTopic.term,
    },
  ];
}

/**
 * Resolve one rail through the provider named by its own kind. The `limit` is
 * used by the fixed-source rails, which ask for exactly one row; the topic
 * path keeps passing it for call-site compatibility, because the Gutendex page
 * is fetched at the courtesy size and the state layer slices.
 *
 * A provider rejection propagates, so the caller settles that rail `Error`. An
 * empty successful page stays an empty page: the caller hides the shelf.
 */
export async function loadRail(
  provider: CatalogProvider,
  spec: DiscoverRailSpec,
  limit: number = DISCOVER_RAIL_FETCH_LIMIT,
  filters?: CatalogFilterOptions,
  appLanguage: CatalogLanguageCode = 'en',
): Promise<PagedResult> {
  switch (spec.kind) {
    case 'topic': {
      // The Gutendex `?topic=` selector of a term from the closed table in
      // `railRotation.ts` — NEVER `searchSource`. Measured live, the same words
      // through `?search=` answer 6 books where `?topic=` answers 3 530, so the
      // free-text door turns a full shelf into an empty one. `topic()` caches
      // read-through under its own `t:` namespace, so a cold fan-out of two topic
      // rails never multiplies upstream pressure.
      if (filters !== undefined) {
        return provider.topic(spec.term, 1, filters);
      }
      const primary = await provider.topic(spec.term, 1);
      // When Gutendex failed/emptied and `provider.topic` fell back to Internet
      // Archive eBooks with no language filter, prioritize books in the active
      // app language (e.g. Spanish) and only backfill with other languages if
      // there are not enough titles to fill the row.
      const cameFromIaFallback =
        primary.results.length > 0 &&
        primary.results.every((item) => item.provider === BUILTIN_INTERNET_ARCHIVE_EBOOKS);
      if (
        cameFromIaFallback &&
        filterBooksByStrictLanguage(primary.results, appLanguage).length < DISCOVER_RAIL_LIMIT
      ) {
        try {
          const localized = await provider.searchSource(
            BUILTIN_INTERNET_ARCHIVE_EBOOKS,
            spec.term,
            1,
            { language: appLanguage },
          );
          const matching = filterBooksByStrictLanguage(localized.results, appLanguage);
          if (matching.length > 0) {
            const seen = new Set(matching.map((item) => item.id));
            const merged = [...matching, ...primary.results.filter((item) => !seen.has(item.id))];
            return {
              ...primary,
              results: merged,
              totalCount: Math.max(primary.totalCount, merged.length),
            };
          }
        } catch {
          // Best-effort localization: keep the fallback shelf untouched on failure.
        }
      }
      return primary;
    }
    case 'popular':
      // The featured POPULAR ordering, never an empty term search: measured
      // against the live API, `?search=&page=1` is an unfiltered full scan that
      // took 64s, while `?sort=popular` answers in ~250ms. The rail deadline is
      // 15s, so the search shape would time out every time.
      return filters !== undefined
        ? provider.featured('POPULAR', limit, filters)
        : provider.featured('POPULAR', limit);
    case 'opds':
      // Standard Ebooks publishes one newest-releases feed; the provider maps
      // that shelf to a page and slices it to the requested row width.
      return filters !== undefined
        ? provider.searchSource(BUILTIN_STANDARD_EBOOKS, STANDARD_EBOOKS_RAIL_QUERY, 1, filters)
        : provider.searchSource(BUILTIN_STANDARD_EBOOKS, STANDARD_EBOOKS_RAIL_QUERY, 1);
    case 'source':
      // Dedicated per-source eBook shelf (blank query resolves the source's
      // curated / popular / browse shelf through `searchSource` with SWR cache).
      return filters !== undefined
        ? provider.searchSource(spec.sourceId, '', 1, filters)
        : provider.searchSource(spec.sourceId, '', 1);
    case 'audiobook':
      return loadAudiobookRail(provider, spec, filters, appLanguage);
  }
}

async function loadAudiobookRail(
  provider: CatalogProvider,
  spec: Extract<DiscoverRailSpec, { kind: 'audiobook' }>,
  filters: CatalogFilterOptions | undefined,
  appLanguage: CatalogLanguageCode,
): Promise<PagedResult> {
  if (spec.audiobookKind === 'language') {
    const language = filters?.language ?? appLanguage;
    const primary = await provider.searchSource(BUILTIN_LIBRIVOX, '', 1, {
      language,
      sort: 'newest',
    });
    const primaryBooks = filterBooksByStrictLanguage(primary.results, language);
    const coveredPrimary = filterAudiobookRailCovers(primaryBooks);
    const needsFallback =
      coveredPrimary.length === 0 ||
      (language !== 'en' && coveredPrimary.length < DISCOVER_RAIL_LIMIT);
    if (!needsFallback) {
      return { results: primaryBooks, nexoPage: null, totalCount: primaryBooks.length };
    }

    try {
      const fallback = await provider.searchSource(BUILTIN_INTERNET_ARCHIVE, '', 1, {
        language,
        sort: 'popular',
      });
      const strictFallback = filterBooksByStrictLanguage(fallback.results, language);
      const seen = new Set(primaryBooks.map((book) => book.id));
      const merged = [...primaryBooks, ...strictFallback.filter((book) => !seen.has(book.id))];
      if (merged.length > 0) {
        return { results: merged, nexoPage: null, totalCount: merged.length };
      }
    } catch {
      // Best-effort top-up: return whatever LibriVox already matched.
    }

    return { results: primaryBooks, nexoPage: null, totalCount: primaryBooks.length };
  }
  if (spec.audiobookKind === 'classics') {
    const classicFilters: CatalogFilterOptions = { ...(filters ?? {}), sort: 'popular' };
    return provider.searchSource(BUILTIN_LIBRIVOX, '', 1, classicFilters);
  }
  if (spec.audiobookKind === 'archive') {
    const archiveFilters: CatalogFilterOptions = { ...(filters ?? {}), sort: 'popular' };
    return provider.searchSource(BUILTIN_INTERNET_ARCHIVE, '', 1, archiveFilters);
  }
  // Daily narrated genre rail: try LibriVox first, falling back to Internet
  // Archive Audio when LibriVox yields no covered results or fails.
  const term = spec.term ?? '';
  const topicFilters: CatalogFilterOptions = { ...(filters ?? {}), sort: 'popular' };
  let primaryError: unknown = null;
  try {
    const primary = await provider.searchSource(BUILTIN_LIBRIVOX, term, 1, topicFilters);
    if (filterAudiobookRailCovers(primary.results).length > 0) return primary;
  } catch (err) {
    primaryError = err;
  }
  try {
    const fallback = await provider.searchSource(BUILTIN_INTERNET_ARCHIVE, term, 1, topicFilters);
    if (filterAudiobookRailCovers(fallback.results).length > 0) return fallback;
  } catch {
    if (primaryError !== null) throw primaryError;
  }
  if (primaryError !== null) throw primaryError;
  return { results: [], nexoPage: null, totalCount: 0 };
}

/** The Standard Ebooks feed has no query parameter; the term is ignored upstream. */
const STANDARD_EBOOKS_RAIL_QUERY = '';

/**
 * Rails fetch one row, but a source may return its whole feed. Bound the page
 * to `limit` so the state layer never holds more cards than the widest
 * supported viewport can draw.
 */
export function boundRailPage(page: PagedResult, limit: number): PagedResult {
  if (page.results.length <= limit) return page;
  return { ...page, results: page.results.slice(0, limit) };
}

/**
 * Bound a rail attempt by `ms` so a hung request settles instead of staying
 * `Loading` forever. Deliberately a manual timer (not `AbortSignal.timeout`) so
 * fake timers can drive it under jsdom; expiry is a slow-upstream timeout and
 * maps to UPSTREAM_TIMEOUT (retryable, never reported as offline).
 */
export async function withDeadline<T>(work: Promise<T>, ms: number): Promise<T> {
  let handle: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      work,
      new Promise<never>((_, reject) => {
        handle = setTimeout(
          () => reject(catalogError('UPSTREAM_TIMEOUT', `rail deadline of ${ms}ms elapsed`)),
          ms,
        );
      }),
    ]);
  } finally {
    if (handle !== undefined) clearTimeout(handle);
  }
}
