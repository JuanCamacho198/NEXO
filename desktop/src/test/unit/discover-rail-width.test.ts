import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { tick } from 'svelte';
import { render, screen, waitFor } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import DiscoverRailSection from '$lib/features/discover/DiscoverRailSection.svelte';
import {
  deriveVisibleRailCount,
  DISCOVER_RAIL_FETCH_LIMIT,
  DISCOVER_RAIL_LIMIT,
  MAX_VISIBLE_RAIL_CARDS,
  MIN_VISIBLE_RAIL_CARDS,
  RAIL_CARD_GAP_PX,
  RAIL_CARD_MIN_WIDTH_PX,
} from '$lib/features/discover/railPlan';
import { BUILTIN_INTERNET_ARCHIVE_EBOOKS, type CatalogBook } from '$lib/shared/services/catalog';
import { flushResizeObservers, stubElementRect } from '../harness/jsdomHarness';

const HERE = dirname(fileURLToPath(import.meta.url));
const DISCOVER_DIR = resolve(HERE, '../../lib/features/discover');

function readSource(file: string): string {
  return readFileSync(resolve(DISCOVER_DIR, file), 'utf8');
}

function makeBook(id: string, title: string, authors: string[] = ['Author']): CatalogBook {
  return {
    id,
    provider: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
    title,
    authors,
    coverUrl: `https://covers.example.org/${id}.jpg`,
    languages: ['es'],
    subjects: ['History'],
    downloadUrl: `https://example.org/${id}.epub`,
  };
}

describe('rail visible count — width derivation', () => {
  it('fills one row from a narrow window to a very wide one', () => {
    // columns = floor((width + gap) / (cardMin + gap))
    expect(deriveVisibleRailCount(320)).toBe(2);
    expect(deriveVisibleRailCount(360)).toBe(2);
    expect(deriveVisibleRailCount(768)).toBe(4);
    expect(deriveVisibleRailCount(1024)).toBe(6);
    expect(deriveVisibleRailCount(1280)).toBe(7);
    expect(deriveVisibleRailCount(1920)).toBe(11);
    expect(deriveVisibleRailCount(2560)).toBe(14);
    expect(deriveVisibleRailCount(3840)).toBe(22);
  });

  it('floors a very narrow container and caps an ultra-wide one', () => {
    expect(deriveVisibleRailCount(1)).toBe(MIN_VISIBLE_RAIL_CARDS);
    expect(deriveVisibleRailCount(50)).toBe(MIN_VISIBLE_RAIL_CARDS);
    expect(deriveVisibleRailCount(6000)).toBe(MAX_VISIBLE_RAIL_CARDS);
    expect(deriveVisibleRailCount(100_000)).toBe(MAX_VISIBLE_RAIL_CARDS);
  });

  it('falls back to the unmeasured default before any width exists', () => {
    expect(deriveVisibleRailCount(0)).toBe(DISCOVER_RAIL_LIMIT);
    expect(deriveVisibleRailCount(-1)).toBe(DISCOVER_RAIL_LIMIT);
    expect(deriveVisibleRailCount(Number.NaN)).toBe(DISCOVER_RAIL_LIMIT);
    expect(deriveVisibleRailCount(Number.POSITIVE_INFINITY)).toBe(DISCOVER_RAIL_LIMIT);
  });

  it('never decreases as the container grows', () => {
    const stride = RAIL_CARD_MIN_WIDTH_PX + RAIL_CARD_GAP_PX;
    let previous = 0;
    for (let width = 100; width <= 8000; width += stride) {
      const count = deriveVisibleRailCount(width);
      expect(count).toBeGreaterThanOrEqual(previous);
      previous = count;
    }
  });

  it('fetches at least as many cards as the widest row can render', () => {
    expect(DISCOVER_RAIL_FETCH_LIMIT).toBe(MAX_VISIBLE_RAIL_CARDS);
    expect(DISCOVER_RAIL_FETCH_LIMIT).toBeGreaterThanOrEqual(deriveVisibleRailCount(8000));
  });
});

describe('rail visible count — single-row grid & deduplication', () => {
  it('locks grid-template-columns to visibleCount so collapsing the sidebar never orphans a card onto row 2', async () => {
    const books = Array.from({ length: 10 }, (_, i) => makeBook(`ia:${i}`, `Historia ${i}`));
    const { container } = render(DiscoverRailSection, {
      props: {
        title: 'Historia',
        state: { kind: 'Loaded', books, totalCount: books.length },
        books,
        t: (key: string) => key,
        onOpen: vi.fn(),
        onViewAll: vi.fn(),
      },
    });

    const section = container.querySelector('section')!;
    const grid = screen.getByTestId('discover-rail-grid');

    // Initial unmeasured width falls back to 6 columns + 6 cards.
    expect(grid.style.gridTemplateColumns).toBe('repeat(6, minmax(0, 1fr))');
    expect(grid.children).toHaveLength(6);

    // Collapsing the sidebar widens the rail to 1280px (7 columns): grid and slice update in lockstep via rAF.
    stubElementRect(section, { width: 1280, height: 300 });
    flushResizeObservers();
    await waitFor(() => {
      expect(grid.style.gridTemplateColumns).toBe('repeat(7, minmax(0, 1fr))');
      expect(grid.children).toHaveLength(7);
    });

    // Expanding the sidebar narrows back to 1024px (6 columns).
    stubElementRect(section, { width: 1024, height: 300 });
    flushResizeObservers();
    await waitFor(() => {
      expect(grid.style.gridTemplateColumns).toBe('repeat(6, minmax(0, 1fr))');
      expect(grid.children).toHaveLength(6);
    });
    await tick();
  });

  it('deduplicates books by id and normalized (title, author) within a rail', () => {
    const books = [
      makeBook('ia:1', 'Historia de España', ['Modesto Lafuente']),
      makeBook('ia:1', 'Historia de España', ['Modesto Lafuente']),
      makeBook('ia:2', 'História de España (Vol. 2)', ['Modesto Lafuente']),
      makeBook('ia:3', 'Historia de Roma', ['Theodor Mommsen']),
    ];

    render(DiscoverRailSection, {
      props: {
        title: 'Historia',
        state: { kind: 'Loaded', books, totalCount: books.length },
        books,
        t: (key: string) => key,
        onOpen: vi.fn(),
        onViewAll: vi.fn(),
      },
    });

    const grid = screen.getByTestId('discover-rail-grid');
    expect(grid.children).toHaveLength(2);
  });

  it('derives loaded cards and columns from ResizeObserver and fetches at max render count', () => {
    const source = readSource('DiscoverRailSection.svelte');
    expect(source).toContain('deriveVisibleRailCount');
    expect(source).toContain('ResizeObserver');
    expect(source).toContain('dedupedBooks.slice(0, visibleCount)');
    expect(source).toContain('style:grid-template-columns');
    expect(source).not.toContain('DISCOVER_RAIL_LIMIT');

    const railsSource = readSource('DiscoverRailsDomainState.svelte.ts');
    expect(railsSource).toContain('DISCOVER_RAIL_FETCH_LIMIT');
    expect(railsSource).toContain('boundRailPage(page, DISCOVER_RAIL_FETCH_LIMIT)');
  });
});
