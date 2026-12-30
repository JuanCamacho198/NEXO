import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import DiscoverFilterBar from '$lib/features/discover/DiscoverFilterBar.svelte';
import {
  BUILTIN_GUTENDEX,
  BUILTIN_INTERNET_ARCHIVE,
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
  BUILTIN_OPENLIBRARY,
  type CatalogSourceInfo,
} from '$lib/shared/services/catalog';

const t = (key: string): string => key;

const SOURCES: CatalogSourceInfo[] = [
  {
    sourceId: BUILTIN_GUTENDEX,
    name: 'Project Gutenberg',
    kind: 'builtin',
  },
  {
    sourceId: BUILTIN_OPENLIBRARY,
    name: 'Open Library',
    kind: 'builtin',
  },
];

async function openDropdown(trigger: HTMLElement): Promise<void> {
  await fireEvent.pointerDown(trigger, { pointerId: 1, pointerType: 'mouse', button: 0 });
  await fireEvent.pointerUp(trigger, { pointerId: 1, pointerType: 'mouse', button: 0 });
  await waitFor(() => expect(screen.queryByRole('listbox')).not.toBeNull());
}

async function pickOption(label: string): Promise<void> {
  const item = screen.getAllByRole('option').find((node) => node.textContent?.trim() === label);
  expect(item).toBeTruthy();
  await fireEvent.pointerDown(item!, { pointerId: 1, pointerType: 'mouse', button: 0 });
  await fireEvent.pointerUp(item!, { pointerId: 1, pointerType: 'mouse', button: 0 });
  await fireEvent.click(item!);
  await waitFor(() => expect(screen.queryByRole('listbox')).toBeNull());
}

function renderFilterBar(overrides: Record<string, unknown> = {}) {
  const onLanguageChange = vi.fn();
  const onSourceChange = vi.fn();
  const onDownloadableOnlyChange = vi.fn();
  const onFormatChange = vi.fn();
  const onSortChange = vi.fn();
  const onClearFilters = vi.fn();

  const view = render(DiscoverFilterBar, {
    props: {
      t,
      sources: SOURCES,
      language: 'all',
      selectedSource: null,
      downloadableOnly: false,
      format: 'all',
      sort: 'relevance',
      showSort: false,
      activeFilterCount: 0,
      onLanguageChange,
      onSourceChange,
      onDownloadableOnlyChange,
      onFormatChange,
      onSortChange,
      onClearFilters,
      ...overrides,
    },
  });

  return {
    ...view,
    onLanguageChange,
    onSourceChange,
    onDownloadableOnlyChange,
    onFormatChange,
    onSortChange,
    onClearFilters,
  };
}

describe('DiscoverFilterBar', () => {
  it('renders NEXO atomic Dropdown triggers with zero native <select> elements', () => {
    const { container } = renderFilterBar({ showSort: true });

    expect(container.querySelectorAll('select')).toHaveLength(0);

    const language = screen.getByTestId('discover-filter-language');
    const source = screen.getByTestId('discover-filter-source');
    const format = screen.getByTestId('discover-filter-format');
    const sort = screen.getByTestId('discover-filter-sort');

    for (const trigger of [language, source, format, sort]) {
      expect(trigger.tagName).toBe('BUTTON');
      expect(trigger).toHaveAttribute('aria-haspopup', 'listbox');
    }

    expect(language).toHaveAttribute('aria-label', 'discover.filter.languageLabel');
    expect(source).toHaveAttribute('aria-label', 'discover.filter.sourceLabel');
    expect(format).toHaveAttribute('aria-label', 'discover.filter.formatLabel');
    expect(sort).toHaveAttribute('aria-label', 'discover.filter.sortLabel');
  });

  it('invokes language, source, format, and sort callbacks from portalled Dropdown menus', async () => {
    const { onLanguageChange, onSourceChange, onFormatChange, onSortChange } = renderFilterBar({
      showSort: true,
    });

    await openDropdown(screen.getByTestId('discover-filter-language'));
    await pickOption('Español');
    expect(onLanguageChange).toHaveBeenCalledWith('es');

    await openDropdown(screen.getByTestId('discover-filter-source'));
    await pickOption('Open Library');
    expect(onSourceChange).toHaveBeenCalledWith(BUILTIN_OPENLIBRARY);

    await openDropdown(screen.getByTestId('discover-filter-format'));
    await pickOption('EPUB');
    expect(onFormatChange).toHaveBeenCalledWith('epub');

    await openDropdown(screen.getByTestId('discover-filter-sort'));
    await pickOption('discover.filter.sortNewest');
    expect(onSortChange).toHaveBeenCalledWith('newest');
  });

  it('renders the media-type dropdown and forwards All/Books/Audiobooks selections', async () => {
    const onMediaChange = vi.fn();
    renderFilterBar({ mediaFilter: 'all', onMediaChange });

    const media = screen.getByTestId('discover-filter-media');
    expect(media).toHaveAttribute('aria-label', 'discover.filter.mediaLabel');

    await openDropdown(media);
    await pickOption('discover.filter.mediaAudiobooks');
    expect(onMediaChange).toHaveBeenCalledWith('audiobook');

    await openDropdown(screen.getByTestId('discover-filter-media'));
    await pickOption('discover.filter.mediaBooks');
    expect(onMediaChange).toHaveBeenCalledWith('book');
  });

  it('maps the "All sources" option back to null (ALL_SOURCES)', async () => {
    const { onSourceChange } = renderFilterBar({ selectedSource: BUILTIN_GUTENDEX });

    await openDropdown(screen.getByTestId('discover-filter-source'));
    await pickOption('discover.sourceFilter.all');
    expect(onSourceChange).toHaveBeenCalledWith(null);
  });

  it('toggles downloadableOnly via FilterChip and shows Clear button only when filters are active', async () => {
    const { onDownloadableOnlyChange, unmount } = renderFilterBar({
      downloadableOnly: false,
      activeFilterCount: 0,
    });

    const chip = screen.getByTestId('discover-filter-downloadable');
    expect(chip).toHaveAttribute('aria-pressed', 'false');
    expect(screen.queryByTestId('discover-filter-clear')).toBeNull();

    await fireEvent.click(chip);
    expect(onDownloadableOnlyChange).toHaveBeenCalledWith(true);
    unmount();

    const active = renderFilterBar({
      language: 'es',
      downloadableOnly: true,
      activeFilterCount: 2,
    });

    expect(screen.getByTestId('discover-filter-downloadable')).toHaveAttribute(
      'aria-pressed',
      'true',
    );
    expect(screen.getByTestId('discover-filter-language').className).toContain(
      'bg-(--color-brand-soft)',
    );
    expect(screen.getByTestId('discover-filter-format').className).not.toContain(
      'bg-(--color-brand-soft)',
    );

    await fireEvent.click(screen.getByTestId('discover-filter-clear'));
    expect(active.onClearFilters).toHaveBeenCalledTimes(1);
  });

  it('unifies Internet Archive audio + eBooks under one option and coordinates with mediaFilter', async () => {
    const { onSourceChange, unmount } = renderFilterBar({
      showMediaFilter: false,
      mediaFilter: 'audiobook',
      sources: [
        ...SOURCES,
        { sourceId: BUILTIN_INTERNET_ARCHIVE, name: 'Internet Archive', kind: 'builtin' },
        {
          sourceId: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
          name: 'Internet Archive eBooks',
          kind: 'builtin',
        },
      ],
    });

    // Top pills own media switching when showMediaFilter is false, and text format hides for audiobooks.
    expect(screen.queryByTestId('discover-filter-media')).toBeNull();
    expect(screen.queryByTestId('discover-filter-format')).toBeNull();

    await openDropdown(screen.getByTestId('discover-filter-source'));
    const iaOptions = screen
      .getAllByRole('option')
      .filter((node) => node.textContent?.trim() === 'Internet Archive');
    expect(iaOptions).toHaveLength(1);
    await pickOption('Internet Archive');
    expect(onSourceChange).toHaveBeenCalledWith(BUILTIN_INTERNET_ARCHIVE);
    unmount();
  });
});
