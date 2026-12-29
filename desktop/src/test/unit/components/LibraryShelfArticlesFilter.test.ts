import { render, screen, waitFor } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import LibraryShelfScreen from '$lib/features/library/components/LibraryShelfScreen.svelte';
import type { ShelfBook } from '$lib/features/library/utils';
import { messagesEs } from '$lib/shared/i18n/messages.es';
import type { MessageKey } from '$lib/shared/i18n';

const { catalog } = vi.hoisted(() => ({
  catalog: {
    books: [] as unknown[],
    count: 0,
    error: null as string | null,
    isDownloading: new Set<string>(),
    loadAvailableFromDrive: vi.fn().mockResolvedValue(undefined),
    clearDownloadError: vi.fn(),
  },
}));

vi.mock('$lib/stores/downloadableCatalog.svelte', async (importOriginal) => {
  const actual = await importOriginal<typeof import('$lib/stores/downloadableCatalog.svelte')>();
  return { ...actual, downloadableCatalog: catalog };
});

const t = (key: MessageKey, params?: Record<string, string | number>): string => {
  const template: string = messagesEs[key] ?? key;
  if (!params) return template;
  return template.replace(/\{\{\s*([\w.-]+)\s*\}\}/g, (_match, token) =>
    String(params[token] ?? ''),
  );
};

const normalBook: ShelfBook = {
  id: 'book-1',
  title: 'Dune',
  author: 'Frank Herbert',
  format: 'epub',
  currentPage: 10,
  totalPages: 400,
  progressPercentage: 15,
  coverPath: null,
  minutesRead: 25,
  updatedAt: '2026-04-10T00:00:00Z',
  createdAt: '2026-04-10T00:00:00Z',
  filePath: '/library/dune.epub',
};

const webArticleBook: ShelfBook = {
  id: 'art-1',
  title: 'The Craft of Quiet Reading',
  author: 'Elena Vance',
  format: 'epub',
  currentPage: 0,
  totalPages: 0,
  progressPercentage: 0,
  coverPath: null,
  minutesRead: 0,
  updatedAt: '2026-04-15T00:00:00Z',
  createdAt: '2026-04-15T00:00:00Z',
  filePath: '/library/quiet-reading.epub',
  sourceAddonId: 'web-article:6',
  sourceItemId: 'https://ledger.example.com/quiet-reading',
  sourceUrl: 'https://ledger.example.com/quiet-reading',
  estimatedReadMinutes: 6,
};

describe('LibraryShelfScreen — Artículos filter & reading time badge', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('filters library to web articles only and displays compact ~X min reading time on article cards', async () => {
    const user = userEvent.setup();
    render(LibraryShelfScreen, {
      props: { books: [normalBook, webArticleBook], isLoading: false, t },
    });

    expect(screen.getByText('Dune')).toBeInTheDocument();
    expect(screen.getByText('The Craft of Quiet Reading')).toBeInTheDocument();

    const badge = screen.getByTestId('library-card-article-read-time');
    expect(badge).toHaveTextContent('~6 min');
    expect(badge).toHaveTextContent('ledger.example.com');

    const articlesChip = screen.getByTestId('shelf-tab-articles');
    expect(articlesChip).toHaveTextContent('Artículos');
    await user.click(articlesChip);

    await waitFor(() => {
      expect(screen.getByText('The Craft of Quiet Reading')).toBeInTheDocument();
      expect(screen.queryByText('Dune')).toBeNull();
    });
  });
});
