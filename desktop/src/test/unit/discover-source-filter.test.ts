import { describe, expect, it } from 'vitest';
import { filterBooksByChip } from '$lib/features/discover/discoverChips';
import {
  ALL_SOURCES,
  canonicalSourceFilterId,
  filterBooksBySource,
  isInternetArchiveSource,
  matchesSource,
  reconcileSourceFilter,
  unifyCatalogSources,
} from '$lib/features/discover/discoverSourceFilter';
import {
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
  type CatalogBook,
  type CatalogSourceInfo,
} from '$lib/shared/services/catalog';

function book(id: string, provider: string, subjects: string[] = ['Fiction']): CatalogBook {
  return {
    id,
    provider,
    title: `Title ${id}`,
    authors: ['Author'],
    coverUrl: null,
    languages: ['en'],
    subjects,
    downloadUrl: null,
  };
}

const GUTENDEX: CatalogSourceInfo = {
  sourceId: 'builtin:gutendex' as CatalogSourceInfo['sourceId'],
  name: 'Gutenberg',
  kind: 'builtin',
};
const OPENLIBRARY: CatalogSourceInfo = {
  sourceId: 'builtin:openlibrary' as CatalogSourceInfo['sourceId'],
  name: 'Open Library',
  kind: 'builtin',
};

describe('discover source filter — predicate', () => {
  it('matches every book when the selection is "all"', () => {
    expect(matchesSource(book('a', 'builtin:gutendex'), ALL_SOURCES)).toBe(true);
    expect(matchesSource(book('b', 'addon:0123456789abcdef'), ALL_SOURCES)).toBe(true);
  });

  it('matches only books of the selected source', () => {
    const book1 = book('a', 'builtin:gutendex');
    const book2 = book('b', 'builtin:openlibrary');
    expect(matchesSource(book1, 'builtin:gutendex')).toBe(true);
    expect(matchesSource(book2, 'builtin:gutendex')).toBe(false);
  });

  it('returns the slice untouched for "all" and narrows otherwise', () => {
    const books = [book('a', 'builtin:gutendex'), book('b', 'builtin:openlibrary')];
    expect(filterBooksBySource(books, ALL_SOURCES)).toBe(books);
    expect(filterBooksBySource(books, 'builtin:openlibrary').map((b) => b.id)).toEqual(['b']);
    expect(filterBooksBySource(books, 'builtin:gutendex').map((b) => b.id)).toEqual(['a']);
  });

  it('returns an empty slice for a source no loaded book belongs to', () => {
    expect(filterBooksBySource([book('a', 'builtin:gutendex')], 'addon:0123456789abcdef')).toEqual(
      [],
    );
  });
});

describe('discover source filter — rail narrowing', () => {
  const narrow = (
    railKind: 'Loaded' | 'Hidden' | 'Loading',
    books: CatalogBook[],
    selected: string | null,
  ): { kind: string; books: CatalogBook[] } => {
    if (railKind !== 'Loaded') return { kind: railKind, books: [] };
    const narrowed = filterBooksBySource(books, selected);
    if (narrowed.length === 0) return { kind: 'Hidden', books: [] };
    return { kind: 'Loaded', books: narrowed };
  };

  it('hides a rail whose loaded books all belong to other sources', () => {
    const rail = [book('a', 'builtin:openlibrary')];
    expect(narrow('Loaded', rail, 'builtin:gutendex')).toEqual({ kind: 'Hidden', books: [] });
  });

  it('keeps a rail that still has a book of the selected source', () => {
    const rail = [book('a', 'builtin:gutendex'), book('b', 'builtin:openlibrary')];
    expect(narrow('Loaded', rail, 'builtin:gutendex')).toEqual({
      kind: 'Loaded',
      books: [book('a', 'builtin:gutendex')],
    });
  });

  it('leaves Hidden and Loading rails untouched', () => {
    expect(narrow('Hidden', [], 'builtin:gutendex')).toEqual({ kind: 'Hidden', books: [] });
    expect(narrow('Loading', [], 'builtin:gutendex')).toEqual({ kind: 'Loading', books: [] });
  });

  it('"all" leaves a loaded rail exactly as published', () => {
    const rail = [book('a', 'builtin:gutendex')];
    const result = narrow('Loaded', rail, ALL_SOURCES);
    expect(result.books).toBe(rail);
  });

  it('composes with the chip filter: source narrows the chip-filtered set', () => {
    const rail = [
      book('a', 'builtin:gutendex', ['Mystery']),
      book('b', 'builtin:openlibrary', ['Mystery']),
      book('c', 'builtin:gutendex', ['Romance']),
    ];
    const chipFiltered = filterBooksByChip(rail, 'fiction');
    // 'fiction' matches nothing here, so the chip filter alone would already
    // yield zero and hide the rail — the source filter is a second dimension.
    expect(chipFiltered).toEqual([]);
    expect(filterBooksBySource(chipFiltered, 'builtin:gutendex')).toEqual([]);
  });
});

describe('discover source filter — degrade honestly', () => {
  it('keeps "all" as "all"', () => {
    expect(reconcileSourceFilter(ALL_SOURCES, [GUTENDEX])).toBe(ALL_SOURCES);
    expect(reconcileSourceFilter(ALL_SOURCES, [])).toBe(ALL_SOURCES);
  });

  it('keeps a selection still present in the live source list', () => {
    expect(reconcileSourceFilter('builtin:gutendex', [GUTENDEX, OPENLIBRARY])).toBe(
      'builtin:gutendex',
    );
  });

  it('falls back to "all" when the selected source disappeared from the build', () => {
    expect(reconcileSourceFilter('builtin:googlebooks', [GUTENDEX, OPENLIBRARY])).toBe(ALL_SOURCES);
    expect(reconcileSourceFilter('addon:0123456789abcdef', [GUTENDEX])).toBe(ALL_SOURCES);
  });
});

describe('discover source filter — unified Internet Archive', () => {
  const IA_AUDIO: CatalogSourceInfo = {
    sourceId: BUILTIN_INTERNET_ARCHIVE,
    name: 'Internet Archive',
    kind: 'builtin',
  };
  const IA_EBOOKS: CatalogSourceInfo = {
    sourceId: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
    name: 'Internet Archive eBooks',
    kind: 'builtin',
  };

  it('collapses both Internet Archive providers into a single option', () => {
    const unified = unifyCatalogSources([GUTENDEX, IA_AUDIO, IA_EBOOKS, OPENLIBRARY]);
    expect(unified.map((s) => s.sourceId)).toEqual([
      'builtin:gutendex',
      BUILTIN_INTERNET_ARCHIVE,
      'builtin:openlibrary',
    ]);
    expect(unified[1]?.name).toBe('Internet Archive');

    // Also normalizes when only the eBooks provider is registered.
    const ebooksOnly = unifyCatalogSources([IA_EBOOKS]);
    expect(ebooksOnly).toEqual([
      { sourceId: BUILTIN_INTERNET_ARCHIVE, name: 'Internet Archive', kind: 'builtin' },
    ]);
  });

  it('matches both Internet Archive audio and eBook entries under the unified filter', () => {
    const audio = book('archive:a1', BUILTIN_INTERNET_ARCHIVE);
    const ebook = book('archive-ebook:e1', BUILTIN_INTERNET_ARCHIVE_EBOOKS);
    const other = book('gutendex:1', 'builtin:gutendex');

    expect(isInternetArchiveSource(BUILTIN_INTERNET_ARCHIVE)).toBe(true);
    expect(isInternetArchiveSource(BUILTIN_INTERNET_ARCHIVE_EBOOKS)).toBe(true);
    expect(canonicalSourceFilterId(BUILTIN_INTERNET_ARCHIVE_EBOOKS)).toBe(BUILTIN_INTERNET_ARCHIVE);

    expect(matchesSource(audio, BUILTIN_INTERNET_ARCHIVE)).toBe(true);
    expect(matchesSource(ebook, BUILTIN_INTERNET_ARCHIVE)).toBe(true);
    expect(matchesSource(other, BUILTIN_INTERNET_ARCHIVE)).toBe(false);

    expect(filterBooksBySource([audio, ebook, other], BUILTIN_INTERNET_ARCHIVE)).toEqual([
      audio,
      ebook,
    ]);
  });

  it('reconciles either Internet Archive filter id to canonical builtin:internet-archive', () => {
    expect(reconcileSourceFilter(BUILTIN_INTERNET_ARCHIVE_EBOOKS, [IA_AUDIO, IA_EBOOKS])).toBe(
      BUILTIN_INTERNET_ARCHIVE,
    );
    expect(reconcileSourceFilter(BUILTIN_INTERNET_ARCHIVE, [IA_EBOOKS])).toBe(
      BUILTIN_INTERNET_ARCHIVE,
    );
    expect(reconcileSourceFilter(BUILTIN_INTERNET_ARCHIVE, [GUTENDEX])).toBe(ALL_SOURCES);
  });
});
