import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { invoke } from '@tauri-apps/api/core';

import DiscoverScreen from '$lib/features/discover/DiscoverScreen.svelte';
import {
  DISCOVER_LANGUAGE_STORAGE_KEY,
  discoverState,
} from '$lib/features/discover/DiscoverDomainState.svelte';
import { TOPIC_ROTATION } from '$lib/features/discover/railRotation';
import { liveCatalogProvider } from '$lib/shared/services/catalog/liveComposite';
import {
  BUILTIN_GUTENDEX,
  BUILTIN_OPENLIBRARY,
  type CatalogBook,
  type PagedResult,
} from '$lib/shared/services/catalog';
import type { MessageKey } from '$lib/shared/i18n';

const t = (key: MessageKey, params?: Record<string, string | number>): string => {
  if (!params) return key;
  return `${key}:${Object.entries(params)
    .map(([k, v]) => `${k}=${v}`)
    .join(',')}`;
};

const SAMPLE_BOOK: CatalogBook = {
  id: 'gutendex:84',
  provider: BUILTIN_GUTENDEX,
  title: 'Frankenstein',
  authors: ['Mary Shelley'],
  coverUrl: 'https://covers.example.org/84.jpg',
  languages: ['en'],
  subjects: ['Science fiction'],
  downloadUrl: 'https://example.org/84.epub',
};

const SAMPLE_PAGE: PagedResult = {
  results: [SAMPLE_BOOK],
  nexoPage: null,
  totalCount: 1,
};

beforeEach(() => {
  globalThis.localStorage?.removeItem(DISCOVER_LANGUAGE_STORAGE_KEY);
  discoverState.closeRailScope();
  discoverState.setQuery('');
  discoverState.clearFilters();

  vi.mocked(invoke).mockResolvedValue([]);
  vi.spyOn(liveCatalogProvider, 'listSources').mockReturnValue([
    { sourceId: BUILTIN_GUTENDEX, name: 'Gutendex', kind: 'builtin' },
    { sourceId: BUILTIN_OPENLIBRARY, name: 'Open Library', kind: 'builtin' },
  ]);
  vi.spyOn(liveCatalogProvider, 'supportsFeatured').mockReturnValue(true);
  vi.spyOn(liveCatalogProvider, 'supportsTopic').mockReturnValue(true);
  vi.spyOn(liveCatalogProvider, 'featured').mockResolvedValue(SAMPLE_PAGE);
  vi.spyOn(liveCatalogProvider, 'topic').mockResolvedValue(SAMPLE_PAGE);
  vi.spyOn(liveCatalogProvider, 'searchSource').mockResolvedValue(SAMPLE_PAGE);
  vi.spyOn(liveCatalogProvider, 'search').mockResolvedValue(SAMPLE_PAGE);
});

afterEach(() => {
  discoverState.closeRailScope();
  discoverState.setQuery('');
  discoverState.clearFilters();
  vi.restoreAllMocks();
});

describe('DiscoverScreen compact header', () => {
  it('collapses DiscoverFilterBar by default and renders a single genre row with no duplicate "All"', async () => {
    render(DiscoverScreen, { t });

    await waitFor(() => expect(liveCatalogProvider.listSources).toHaveBeenCalled());

    // Header has the primary segmented control and no duplicate "All" chip row.
    expect(screen.getByTestId('discover-media-tabs')).toBeInTheDocument();
    expect(screen.getByTestId('discover-media-tab-all')).toHaveAttribute('aria-selected', 'true');
    expect(screen.queryByRole('group', { name: 'discover.trending' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'home.shelfTab.all' })).toBeNull();

    // Filters bar starts collapsed with no numeric badge.
    const toggle = screen.getByTestId('discover-filters-toggle');
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByTestId('discover-filters-badge')).toBeNull();
    expect(screen.queryByTestId('discover-filters-panel')).toBeNull();

    // Exactly one consolidated genre bar with the 10 unique TOPIC_ROTATION genres + shuffle.
    const genreBar = screen.getByTestId('discover-genre-bar');
    expect(genreBar).toBeInTheDocument();
    const genreScroller = genreBar.firstElementChild as HTMLElement;
    expect(genreScroller.className).toContain('scrollbar-hidden');
    expect(genreScroller.className).toContain('mask-image:linear-gradient');
    expect(screen.getByTestId('discover-genre-shuffle')).toBeInTheDocument();
    for (const entry of TOPIC_ROTATION) {
      const chip = screen.getByTestId(`discover-genre-chip-${entry.slug}`);
      expect(chip).toBeInTheDocument();
      // Subtle surface/border style — never loud brand orange borders competing with media tabs.
      expect(chip.className).not.toContain('border-(--color-brand)');
      expect(chip.className).not.toContain('bg-(--color-brand-soft)');
    }
  });

  it('keeps DiscoverFilterBar collapsed when switching media tabs and toggles smoothly on click', async () => {
    const user = userEvent.setup();
    render(DiscoverScreen, { t });

    await user.click(screen.getByTestId('discover-media-tab-audiobook'));
    expect(screen.getByTestId('discover-media-tab-audiobook')).toHaveAttribute(
      'aria-selected',
      'true',
    );
    expect(screen.queryByTestId('discover-filters-panel')).toBeNull();
    expect(screen.queryByTestId('discover-filters-badge')).toBeNull();
    expect(screen.queryByTestId('discover-genre-bar')).toBeNull();

    await user.click(screen.getByTestId('discover-media-tab-all'));
    expect(screen.getByTestId('discover-genre-bar')).toBeInTheDocument();

    const toggle = screen.getByTestId('discover-filters-toggle');
    await user.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    expect(screen.getByTestId('discover-filters-panel')).toBeInTheDocument();
    expect(screen.getByTestId('discover-filter-language')).toBeInTheDocument();

    // Activating a technical filter surfaces the numeric badge even if the user collapses the panel.
    await user.click(screen.getByTestId('discover-filter-downloadable'));
    expect(screen.getByTestId('discover-filters-badge')).toHaveTextContent('1');

    await user.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(screen.getByTestId('discover-filters-badge')).toHaveTextContent('1');
    await waitFor(() => expect(screen.queryByTestId('discover-filters-panel')).toBeNull());
  });

  it('auto-expands DiscoverFilterBar on search and toggles a genre scope cleanly', async () => {
    const user = userEvent.setup();
    render(DiscoverScreen, { t });

    // Clicking a genre opens its topic scope; clicking it again returns to rails.
    const historyChip = screen.getByTestId('discover-genre-chip-history');
    await user.click(historyChip);
    await waitFor(() => expect(historyChip).toHaveAttribute('aria-pressed', 'true'));
    expect(screen.getByRole('button', { name: 'discover.railScope.back' })).toBeInTheDocument();

    await user.click(historyChip);
    await waitFor(() => expect(historyChip).toHaveAttribute('aria-pressed', 'false'));

    // Submitting a search auto-expands the filter bar (including Sort) and hides the genre row.
    const input = screen.getByLabelText('discover.searchAriaLabel');
    await user.type(input, 'frankenstein{Enter}');

    await waitFor(() => expect(screen.getByTestId('discover-filters-panel')).toBeInTheDocument());
    expect(screen.getByTestId('discover-filter-sort')).toBeInTheDocument();
    expect(screen.queryByTestId('discover-genre-bar')).toBeNull();
  });
});
