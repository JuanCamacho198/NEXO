// @vitest-environment jsdom
import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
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
});
