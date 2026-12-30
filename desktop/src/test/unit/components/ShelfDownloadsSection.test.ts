// @vitest-environment jsdom
import { fireEvent, render, screen, waitFor, within } from '@testing-library/svelte';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { MessageKey } from '$lib/shared/i18n/messages.en';
import { messagesEs } from '$lib/shared/i18n/messages.es';

const mocks = vi.hoisted(() => ({
  loadAvailableFromDrive: vi.fn(async () => undefined),
  downloadBook: vi.fn(async () => undefined),
}));

vi.mock('$lib/shared/services/DriveConnectService', () => ({
  isDriveAuthorized: vi.fn(async () => true),
}));

vi.mock('$lib/shared/services/storage/GDriveProvider', () => ({
  GDriveProvider: vi.fn(function () {
    return {
      listAllRoots: async () => ({ names: [], rootCount: 1, emptyRoots: 0 }),
      download: vi.fn(),
    };
  }),
}));

vi.mock('$lib/shared/sync/SupabaseProgressSync', () => ({
  SupabaseProgressSync: vi.fn(function () {
    return {
      fetchProgressForBook: vi.fn(async () => null),
    };
  }),
}));

import {
  clearDownloadableBooks,
  downloadableCatalog,
  removeDownloadableBook,
  setDownloadableBooks,
} from '$lib/stores/downloadableCatalog.svelte';
import ShelfDownloadsSection from '$lib/features/library/components/ShelfDownloadsSection.svelte';
import ShelfRemoteDetailModal from '$lib/features/library/components/ShelfRemoteDetailModal.svelte';

const tEs = (key: MessageKey, params?: Record<string, string | number>): string => {
  let text = messagesEs[key] ?? key;
  if (params) {
    for (const [k, v] of Object.entries(params)) {
      text = text.replace(`{{${k}}}`, String(v));
    }
  }
  return text;
};

describe('ShelfDownloadsSection & ShelfRemoteDetailModal', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    clearDownloadableBooks();
    downloadableCatalog.clearDownloadError();
    downloadableCatalog.clearLoadError();
    vi.spyOn(downloadableCatalog, 'loadAvailableFromDrive').mockImplementation(
      mocks.loadAvailableFromDrive,
    );
  });

  it('opens the cloud book detail modal when clicking cover/title/author and shows synced progress & badge', async () => {
    setDownloadableBooks([
      {
        id: 'cloud-book-1',
        ext: 'epub',
        remoteName: 'cloud-book-1.epub',
        displayTitle: 'Dune',
        author: 'Frank Herbert',
        coverUrl: null,
        totalPages: 412,
        sourceDevice: 'Pixel 9',
        progressPercentage: 64,
        currentPage: 264,
      },
    ]);

    render(ShelfDownloadsSection, { props: { t: tEs } });

    const cardTrigger = screen.getByTestId('remote-book-card-cloud-book-1');
    await fireEvent.click(cardTrigger);

    const dialog = await screen.findByRole('dialog');
    expect(dialog).toBeInTheDocument();
    expect(screen.getByTestId('remote-detail-badge')).toHaveTextContent(
      'Disponible en otro dispositivo',
    );
    expect(screen.getByTestId('remote-detail-format')).toHaveTextContent('EPUB');
    expect(screen.getByTestId('remote-detail-progress')).toHaveTextContent('64%');
    expect(screen.getByTestId('remote-detail-progress')).toHaveTextContent('Página 264 de 412');
    expect(screen.getByTestId('remote-detail-download')).toHaveTextContent(
      'Descargar a este dispositivo',
    );

    // Must never render local-only actions (Open, Show in folder, Edit metadata, Remove).
    expect(screen.queryByText('Abrir libro')).toBeNull();
    expect(screen.queryByText('Mostrar en carpeta')).toBeNull();
    expect(screen.queryByText('Editar metadatos')).toBeNull();
    expect(screen.queryByText('Quitar de la biblioteca')).toBeNull();
  });

  it('shows loading state while downloading and closes cleanly on completion', async () => {
    const onDownload = vi.fn(async () => {
      removeDownloadableBook('cloud-cbz-1');
    });
    const onClose = vi.fn();

    const { rerender } = render(ShelfRemoteDetailModal, {
      props: {
        open: true,
        book: {
          id: 'cloud-cbz-1',
          ext: 'cbz',
          remoteName: 'cloud-cbz-1.cbz',
          displayTitle: 'Watchmen',
          author: 'Alan Moore',
          coverUrl: null,
        },
        t: tEs,
        isDownloading: false,
        offline: false,
        onClose,
        onDownload,
      },
    });

    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(screen.getByTestId('remote-detail-format')).toHaveTextContent('CBZ');
    expect(screen.queryByTestId('remote-detail-progress')).toBeNull();

    const downloadBtn = screen.getByTestId('remote-detail-download');
    await fireEvent.click(downloadBtn);
    expect(onDownload).toHaveBeenCalledWith('cloud-cbz-1');

    await rerender({
      open: true,
      book: {
        id: 'cloud-cbz-1',
        ext: 'cbz',
        remoteName: 'cloud-cbz-1.cbz',
        displayTitle: 'Watchmen',
        author: 'Alan Moore',
        coverUrl: null,
      },
      t: tEs,
      isDownloading: true,
      offline: false,
      onClose,
      onDownload,
    });

    await waitFor(() => {
      expect(screen.getByTestId('remote-detail-download')).toBeDisabled();
      expect(screen.getByTestId('remote-detail-download')).toHaveTextContent('Descargando...');
    });
  });

  it('shows a compact 4-card preview on the shelf, subtle download buttons, warm typographic covers, and clean titles', () => {
    setDownloadableBooks([
      {
        id: 'b-1',
        ext: 'epub',
        remoteName: 'Middlemarch -- c8d6e962-e49e-4e92-a2b5-e05a78060d65.epub',
        displayTitle:
          'Middlemarch a study of provincial life – c8d6e962-e49e-4e92-a2b5-e05a78060d65',
        author: 'George Eliot',
        coverUrl: null,
      },
      {
        id: 'b-2',
        ext: 'pdf',
        remoteName: 'The Yellow Wallpaper -- torrentdac59051a8b9c0d1e2f3.pdf',
        displayTitle: 'The Yellow Wallpaper – torrentdac59051a8b9c0d1e2f3',
        author: 'Charlotte Perkins Gilman',
        coverUrl: null,
      },
      {
        id: 'b-3',
        ext: 'cbz',
        remoteName: 'b-3.cbz',
        displayTitle: 'Watchmen',
        author: 'Alan Moore',
        coverUrl: null,
      },
      {
        id: 'b-4',
        ext: 'epub',
        remoteName: 'b-4.epub',
        displayTitle: 'Dune',
        author: 'Frank Herbert',
        coverUrl: null,
      },
      {
        id: 'b-5',
        ext: 'pdf',
        remoteName: 'b-5.pdf',
        displayTitle: 'El código Da Vinci',
        author: 'Dan Brown',
        coverUrl: null,
      },
      {
        id: 'b-6',
        ext: 'epub',
        remoteName: 'b-6.epub',
        displayTitle: 'Neuromancer',
        author: 'William Gibson',
        coverUrl: null,
      },
    ]);

    render(ShelfDownloadsSection, { props: { t: tEs } });

    const previewList = screen.getByTestId('shelf-downloads-preview');
    expect(within(previewList).getAllByRole('listitem')).toHaveLength(4);
    expect(screen.queryByTestId('remote-book-card-b-5')).toBeNull();
    expect(screen.queryByTestId('remote-book-card-b-6')).toBeNull();

    // Header button shows total count.
    const seeAllBtn = screen.getByTestId('shelf-downloads-see-all');
    expect(seeAllBtn).toHaveTextContent('Ver todos (6)');

    // Technical UUID / torrent suffixes are cleaned.
    const firstCard = screen.getByTestId('remote-book-card-b-1');
    expect(firstCard).toHaveTextContent('Middlemarch a study of provincial life');
    expect(firstCard.textContent).not.toContain('c8d6e962');

    const secondCard = screen.getByTestId('remote-book-card-b-2');
    expect(secondCard).toHaveTextContent('The Yellow Wallpaper');
    expect(secondCard.textContent).not.toContain('torrentdac59051');

    // Warm typographic cover shows the title monogram instead of repeating the format label.
    const cover = within(firstCard).getByTestId('remote-book-typographic-cover');
    expect(cover).toHaveTextContent('M');
    expect(cover.textContent).not.toContain('EPUB');

    // Download button on shelf cards uses the subtle secondary style, not solid orange accent.
    const downloadBtn = screen.getByTestId('remote-book-card-download-b-1');
    expect(downloadBtn).toHaveTextContent('Descargar');
    expect(downloadBtn.className).not.toContain('from-(--color-brand-start)');
  });

  it('opens the full catalog modal via "Ver todos", supports search & format filtering, and opens book details', async () => {
    setDownloadableBooks([
      {
        id: 'b-1',
        ext: 'epub',
        remoteName: 'b-1.epub',
        displayTitle: 'Dune',
        author: 'Frank Herbert',
        coverUrl: null,
      },
      {
        id: 'b-2',
        ext: 'pdf',
        remoteName: 'b-2.pdf',
        displayTitle: 'El código Da Vinci',
        author: 'Dan Brown',
        coverUrl: null,
      },
      {
        id: 'b-3',
        ext: 'cbz',
        remoteName: 'b-3.cbz',
        displayTitle: 'Watchmen',
        author: 'Alan Moore',
        coverUrl: null,
      },
      {
        id: 'b-4',
        ext: 'epub',
        remoteName: 'b-4.epub',
        displayTitle: 'Foundation',
        author: 'Isaac Asimov',
        coverUrl: null,
      },
      {
        id: 'b-5',
        ext: 'pdf',
        remoteName: 'b-5.pdf',
        displayTitle: 'Clean Architecture',
        author: 'Robert C. Martin',
        coverUrl: null,
      },
    ]);

    render(ShelfDownloadsSection, { props: { t: tEs } });

    await fireEvent.click(screen.getByTestId('shelf-downloads-see-all'));

    const catalogList = await screen.findByTestId('remote-catalog-list');
    expect(within(catalogList).getAllByRole('listitem')).toHaveLength(5);

    // Format chips render for the present formats.
    await fireEvent.click(screen.getByTestId('remote-catalog-filter-pdf'));
    expect(within(screen.getByTestId('remote-catalog-list')).getAllByRole('listitem')).toHaveLength(
      2,
    );
    expect(screen.getByTestId('remote-catalog-card-b-2')).toBeInTheDocument();
    expect(screen.getByTestId('remote-catalog-card-b-5')).toBeInTheDocument();

    // Instant search works alongside format filter (diacritic-insensitive).
    const searchInput = screen.getByTestId('remote-catalog-search');
    await fireEvent.input(searchInput, { target: { value: 'codigo' } });
    expect(within(screen.getByTestId('remote-catalog-list')).getAllByRole('listitem')).toHaveLength(
      1,
    );
    expect(screen.getByTestId('remote-catalog-card-b-2')).toBeInTheDocument();

    // Empty state when nothing matches.
    await fireEvent.input(searchInput, { target: { value: 'inexistente-xyz' } });
    expect(screen.getByTestId('remote-catalog-empty')).toBeInTheDocument();

    // Reset back to All and clear query, then click a card to open the detail modal.
    await fireEvent.input(searchInput, { target: { value: '' } });
    await fireEvent.click(screen.getByTestId('remote-catalog-filter-all'));
    await fireEvent.click(screen.getByTestId('remote-catalog-card-b-5'));

    expect(await screen.findByTestId('remote-detail-download')).toBeInTheDocument();
    expect(screen.getByTestId('remote-detail-format')).toHaveTextContent('PDF');
    // Detail modal keeps the solid accent CTA.
    expect(screen.getByTestId('remote-detail-download').className).toContain(
      'from-(--color-brand-start)',
    );
  });
});
