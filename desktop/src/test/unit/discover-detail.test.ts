import { fireEvent, render, screen } from '@testing-library/svelte';
import userEvent from '@testing-library/user-event';
import { tick } from 'svelte';
import { describe, expect, it, vi } from 'vitest';
import DiscoverDetail from '$lib/features/discover/DiscoverDetail.svelte';
import type { AddonReadState } from '$lib/features/addons/useAddonReadSheet.svelte';
import { openableCatalogBook } from '$lib/features/discover/discoverLibraryMatch';
import {
  DiscoverDomainState,
  type DiscoverDownloadState,
} from '$lib/features/discover/DiscoverDomainState.svelte';
import {
  discoverExternalLink,
  discoverFormatLabels,
} from '$lib/features/discover/discoverDetailFormat';
import type { MessageKey } from '$lib/shared/i18n/messages.en';
import type { CatalogBook, CatalogProvider } from '$lib/shared/services/catalog/CatalogProvider';
import { catalogError } from '$lib/shared/services/catalog/errors';
import { importRecoveredBook } from '$lib/shared/recovery/desktopRecoveryImport';
import type { DownloadTransferRequest } from '$lib/features/discover/downloadTransfer';
import type { ReaderBook } from '$lib/shared/types';

const t = (key: MessageKey): string => key;

function fakeBook(overrides: Partial<CatalogBook> = {}): CatalogBook {
  return {
    id: 'gutendex:1342',
    provider: 'builtin:gutendex',
    title: 'Pride and Prejudice',
    authors: ['Jane Austen'],
    coverUrl: 'https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg',
    languages: ['en'],
    subjects: ['Fiction'],
    downloadUrl: 'https://www.gutenberg.org/ebooks/1342.epub3.images',
    description: 'A classic novel.',
    formats: {
      'application/epub+zip': 'https://www.gutenberg.org/ebooks/1342.epub3.images',
      'application/pdf': 'https://www.gutenberg.org/files/1342/1342-pdf.pdf',
      'unknown-xyz': 'https://example.com/unknown',
    },
    // PD gate: the in-app download CTA requires `isPublicDomain === true`.
    isPublicDomain: true,
    ...overrides,
  };
}

function fakeProvider(books: Record<string, CatalogBook>): CatalogProvider {
  return {
    async search() {
      return { results: [], nexoPage: null, totalCount: 0 };
    },
    async getDetails(id: string) {
      const book = books[id];
      if (!book) throw catalogError('NOT_FOUND', `unknown catalog id ${id}`);
      return book;
    },
    resolveDownloadUrl() {
      throw catalogError('UNAVAILABLE_DOWNLOAD', 'no usable url');
    },
    listSources() {
      return [];
    },
    async featured() {
      return { results: [], nexoPage: null, totalCount: 0 };
    },
    supportsFeatured() {
      return false;
    },
    async topic() {
      return { results: [], nexoPage: null, totalCount: 0 };
    },
    supportsTopic() {
      return false;
    },
    async searchSource() {
      return { results: [], nexoPage: null, totalCount: 0 };
    },
  };
}

function importedStub(): typeof importRecoveredBook {
  return (async () => ({
    bookId: 'gutendex:1342',
    outcome: 'imported' as const,
  })) as typeof importRecoveredBook;
}

/** Command-backed byte source: the Rust transfer settles the local file. */
function fakeTransfer() {
  const transferId = 'transfer-1';
  const download = vi.fn(
    async (
      _req: DownloadTransferRequest,
      onProgress: (done: number, total: number | null) => void,
    ) => {
      onProgress(3, 3);
      return { filePath: `/tmp/downloads/${transferId}.epub`, bytes: 3 };
    },
  );
  const cancel = vi.fn(async (_transferId: string) => undefined);
  return { download, cancel };
}

describe('discoverDetailFormat pure helpers', () => {
  it('maps known formats in stable order and skips unknown keys', () => {
    expect(
      discoverFormatLabels({
        'unknown-xyz': 'https://example.com/u',
        'application/pdf': 'https://example.com/p.pdf',
        'application/epub+zip': 'https://example.com/b.epub',
      }),
    ).toEqual(['EPUB', 'PDF']);
  });

  it('dedupes TXT variants and maps MOBI/HTML', () => {
    expect(
      discoverFormatLabels({
        'text/plain': 'https://example.com/b.txt',
        'text/plain; charset=utf-8': 'https://example.com/b2.txt',
        'application/x-mobipocket-ebook': 'https://example.com/b.mobi',
        'text/html': 'https://example.com/b.html',
      }),
    ).toEqual(['MOBI', 'TXT', 'HTML']);
  });

  it('empty or undefined formats hide the row', () => {
    expect(discoverFormatLabels({})).toEqual([]);
    expect(discoverFormatLabels(undefined)).toEqual([]);
  });

  it('gates external links to Gutenberg/Open Library ids', () => {
    expect(discoverExternalLink(fakeBook())).toEqual({
      url: 'https://www.gutenberg.org/ebooks/1342',
      kind: 'gutenberg',
    });
    expect(
      discoverExternalLink(
        fakeBook({ id: 'openlibrary:/works/OL1W', provider: 'builtin:openlibrary' }),
      ),
    ).toEqual({ url: 'https://openlibrary.org/works/OL1W', kind: 'openlibrary' });
    expect(discoverExternalLink(fakeBook({ id: 'gutendex:abc' }))).toBeNull();
    expect(
      discoverExternalLink(fakeBook({ id: 'openlibrary:OL1W', provider: 'builtin:openlibrary' })),
    ).toBeNull();
    expect(
      discoverExternalLink(fakeBook({ id: 'googlebooks:xyz', provider: 'builtin:googlebooks' })),
    ).toBeNull();
    expect(discoverExternalLink(fakeBook({ id: 'curated:x', provider: 'curated' }))).toBeNull();
  });
});

describe('DiscoverDomainState download-to-import (WU2)', () => {
  it('successful download imports and reports progress', async () => {
    const book = fakeBook();
    const { download, cancel } = fakeTransfer();
    const importFn = vi.fn(importedStub());
    const state = new DiscoverDomainState(fakeProvider({ [book.id]: book }), {
      transfer: { download, cancel },
      importFn,
    });
    await state.openDetail(book.id);
    await state.startDownload();
    expect(download).toHaveBeenCalledWith(
      expect.objectContaining({
        url: book.downloadUrl,
        format: 'epub',
        transferId: expect.any(String),
      }),
      expect.any(Function),
    );
    expect(state.downloadState).toBe('imported');
    expect(state.downloadError).toBeNull();
    expect(state.progressBytes).toBe(3);
    expect(state.progressTotal).toBe(3);
    expect(importFn).toHaveBeenCalledOnce();
  });

  it('cancel stops the backend transfer and never reaches persistence', async () => {
    const book = fakeBook();
    const importFn = vi.fn(importedStub());
    let requestedTransferId = '';
    let rejectDownload: ((err: unknown) => void) | null = null;
    const download = vi.fn(
      (req: DownloadTransferRequest): Promise<{ filePath: string; bytes: number }> => {
        requestedTransferId = req.transferId;
        return new Promise((_, reject) => {
          rejectDownload = reject;
        });
      },
    );
    const cancel = vi.fn(async (transferId: string) => {
      expect(transferId).toBe(requestedTransferId);
      rejectDownload?.('BOOK_DOWNLOAD_CANCELLED');
    });
    const state = new DiscoverDomainState(fakeProvider({ [book.id]: book }), {
      transfer: { download, cancel },
      importFn,
    });
    await state.openDetail(book.id);
    const pending = state.startDownload();
    await tick();
    await tick();
    expect(state.downloadState).toBe('downloading');
    state.cancelDownload();
    await pending;
    expect(cancel).toHaveBeenCalledOnce();
    expect(state.downloadState).toBe('cancelled');
    expect(importFn).not.toHaveBeenCalled();
  });

  it('failed download offers retry that recovers', async () => {
    const book = fakeBook();
    let failing = true;
    const download = vi.fn(async (req: DownloadTransferRequest) => {
      if (failing) throw new Error('boom');
      return { filePath: `/tmp/downloads/${req.transferId}.epub`, bytes: 3 };
    });
    const state = new DiscoverDomainState(fakeProvider({ [book.id]: book }), {
      transfer: { download, cancel: vi.fn(async () => undefined) },
      importFn: importedStub(),
    });
    await state.openDetail(book.id);
    await state.startDownload();
    expect(state.downloadState).toBe('error');
    expect(state.downloadError).toContain('boom');
    failing = false;
    await state.retryDownload();
    expect(state.downloadState).toBe('imported');
  });

  it('missing download URL fails closed without I/O', async () => {
    const book = fakeBook({ downloadUrl: null });
    const { download, cancel } = fakeTransfer();
    const state = new DiscoverDomainState(fakeProvider({ [book.id]: book }), {
      transfer: { download, cancel },
      importFn: importedStub(),
    });
    await state.openDetail(book.id);
    await state.startDownload();
    expect(state.downloadState).toBe('error');
    expect(state.downloadError).toBe('UNAVAILABLE_DOWNLOAD');
    expect(download).not.toHaveBeenCalled();
  });

  it('openDetail and dismissDetail reset the transfer state', async () => {
    const first = fakeBook();
    const second = fakeBook({ id: 'gutendex:11', title: 'Second' });
    const state = new DiscoverDomainState(
      fakeProvider({ [first.id]: first, [second.id]: second }),
      { transfer: fakeTransfer(), importFn: importedStub() },
    );
    await state.openDetail(first.id);
    await state.startDownload();
    expect(state.downloadState).toBe('imported');
    await state.openDetail(second.id);
    expect(state.downloadState).toBe('idle');
    expect(state.progressBytes).toBe(0);
    expect(state.progressTotal).toBeNull();
    await state.startDownload();
    state.dismissDetail();
    expect(state.detailStatus).toBe('closed');
    expect(state.downloadState).toBe('idle');
  });

  it('downloads a selected non-EPUB format option and preserves it on retry', async () => {
    const book = fakeBook({
      formats: {
        'application/epub+zip': 'https://www.gutenberg.org/ebooks/1342.epub3.images',
        'text/plain; charset=utf-8': 'https://www.gutenberg.org/ebooks/1342.txt.utf8',
      },
    });
    let failing = true;
    const download = vi.fn(async (req: DownloadTransferRequest) => {
      if (failing) throw new Error('network');
      return { filePath: `/tmp/downloads/${req.transferId}.${req.format}`, bytes: 12 };
    });
    const importFn = vi.fn(importedStub());
    const state = new DiscoverDomainState(fakeProvider({ [book.id]: book }), {
      transfer: { download, cancel: vi.fn(async () => undefined) },
      importFn,
    });
    await state.openDetail(book.id);
    const txtOption = {
      format: 'txt' as const,
      label: 'TXT',
      url: 'https://www.gutenberg.org/ebooks/1342.txt.utf8',
      mimeType: 'text/plain; charset=utf-8',
      recommended: false,
    };

    await state.startDownload(txtOption);
    expect(state.downloadState).toBe('error');
    expect(download).toHaveBeenLastCalledWith(
      expect.objectContaining({ url: txtOption.url, format: 'txt' }),
      expect.any(Function),
    );

    failing = false;
    await state.retryDownload();
    expect(state.downloadState).toBe('imported');
    expect(download).toHaveBeenLastCalledWith(
      expect.objectContaining({ url: txtOption.url, format: 'txt' }),
      expect.any(Function),
    );
    // Stored/synced format for packaged txt is canonical epub.
    expect(importFn).toHaveBeenCalledWith(
      expect.objectContaining({ format: 'epub', sourceItemId: book.id }),
      expect.any(Object),
    );
  });
});

describe('DiscoverDetail modal (WU2)', () => {
  it('renders cover badge, description, format chips, and external link', async () => {
    const onDismiss = vi.fn();
    render(DiscoverDetail, { props: { detail: fakeBook(), detailStatus: 'loaded', t, onDismiss } });
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    // The title renders once, as the detail heading; the modal header names the
    // context instead of repeating it one line above.
    expect(screen.getAllByText('Pride and Prejudice')).toHaveLength(1);
    expect(screen.getByRole('dialog')).toHaveAccessibleName('discover.detailTitleBook');
    expect(screen.queryByRole('button', { name: 'discover.dismiss' })).not.toBeInTheDocument();
    expect(screen.getByText('Gutenberg')).toBeInTheDocument();
    expect(screen.getByText('A classic novel.')).toBeInTheDocument();
    expect(screen.getByText('EPUB')).toBeInTheDocument();
    expect(screen.getByText('PDF')).toBeInTheDocument();
    expect(screen.queryByText('unknown-xyz')).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'discover.externalGutenberg' })).toHaveAttribute(
      'href',
      'https://www.gutenberg.org/ebooks/1342',
    );
    expect(screen.getByText('discover.download')).toBeInTheDocument();
  });

  it('defaults to EPUB (recommended) and downloads the user-selected format option', async () => {
    const onDownload = vi.fn();
    const book = fakeBook({
      formats: {
        'application/epub+zip': 'https://www.gutenberg.org/ebooks/1342.epub3.images',
        'text/html': 'https://www.gutenberg.org/ebooks/1342.html.images',
        'text/plain; charset=utf-8': 'https://www.gutenberg.org/ebooks/1342.txt.utf8',
        'application/x-mobipocket-ebook': 'https://www.gutenberg.org/ebooks/1342.kf8.images',
      },
    });
    render(DiscoverDetail, {
      props: { detail: book, detailStatus: 'loaded', t, onDismiss: vi.fn(), onDownload },
    });

    const radios = await screen.findAllByRole('radio');
    expect(radios).toHaveLength(3);
    expect(radios[0]).toHaveAttribute('aria-checked', 'true');
    expect(radios[0]).toHaveTextContent('EPUB');
    expect(radios[0]).toHaveTextContent('discover.recommended');
    expect(radios[1]).toHaveTextContent('HTML');
    expect(radios[2]).toHaveTextContent('TXT');
    expect(screen.queryByText('MOBI')).not.toBeInTheDocument();

    await fireEvent.click(radios[2]);
    expect(radios[2]).toHaveAttribute('aria-checked', 'true');
    expect(radios[0]).toHaveAttribute('aria-checked', 'false');

    await fireEvent.click(screen.getByRole('button', { name: 'discover.download' }));
    expect(onDownload).toHaveBeenCalledWith({
      format: 'txt',
      label: 'TXT',
      url: 'https://www.gutenberg.org/ebooks/1342.txt.utf8',
      mimeType: 'text/plain; charset=utf-8',
      recommended: false,
    });
  });

  it('hides formats row, external link, download CTA, and description when absent', async () => {
    const onDismiss = vi.fn();
    render(DiscoverDetail, {
      props: {
        detail: fakeBook({
          id: 'googlebooks:xyz',
          provider: 'builtin:googlebooks',
          description: '  ',
          formats: {},
          downloadUrl: null,
        }),
        detailStatus: 'loaded',
        t,
        onDismiss,
      },
    });
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(screen.queryByText('discover.formats')).not.toBeInTheDocument();
    expect(screen.queryByText('discover.externalGutenberg')).not.toBeInTheDocument();
    expect(screen.queryByText('discover.download')).not.toBeInTheDocument();
    expect(screen.queryByText('synopsis.title')).not.toBeInTheDocument();
  });

  it('renders downloading progress with cancel and terminal states', async () => {
    const onCancelDownload = vi.fn();
    const onRetryDownload = vi.fn();
    const base = { detail: fakeBook(), detailStatus: 'loaded' as const, t, onDismiss: vi.fn() };
    const { unmount } = render(DiscoverDetail, {
      props: {
        ...base,
        downloadState: 'downloading' as DiscoverDownloadState,
        progressBytes: 50,
        progressTotal: 100,
        onCancelDownload,
      },
    });
    expect(await screen.findByText('discover.downloading')).toBeInTheDocument();
    expect(screen.getByRole('progressbar')).toHaveAttribute('aria-valuenow', '50');
    await fireEvent.click(screen.getByText('discover.downloadCancel'));
    expect(onCancelDownload).toHaveBeenCalledOnce();
    unmount();

    render(DiscoverDetail, { props: { ...base, downloadState: 'imported' } });
    expect(await screen.findByText('discover.imported')).toBeInTheDocument();
  });

  it('renders redesigned audiobook detail with compact metadata, CTAs above chapters, expandable chapter list, and smooth monotonic progress', async () => {
    const tracks = Array.from({ length: 12 }, (_, idx) => ({
      index: idx,
      title: `Capítulo ${idx + 1}`,
      remoteUrl: `https://archive.org/download/esopo/${idx + 1}.mp3`,
      durationMs: 180_000,
      byteSize: 0,
    }));
    const audiobook = fakeBook({
      id: 'librivox:99',
      provider: 'builtin:librivox',
      mediaType: 'audiobook',
      title: 'Fábulas de Esopo, Vol. 1',
      authors: ['Esopo'],
      languages: ['es'],
      durationSeconds: 41 * 60,
      chapterCount: 12,
      tracks,
      formats: undefined,
      downloadUrl: null,
    });

    const onCancelDownload = vi.fn();
    const { rerender } = render(DiscoverDetail, {
      props: {
        detail: audiobook,
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        downloadState: 'idle',
        onCancelDownload,
      },
    });

    // Contextual audiobook modal title and no redundant footer dismiss button.
    expect(await screen.findByRole('dialog')).toHaveAccessibleName('discover.detailTitleAudiobook');
    expect(screen.queryByRole('button', { name: 'discover.dismiss' })).not.toBeInTheDocument();

    // Compact 1-row metadata pills and CTAs rendered BEFORE the chapter list.
    const metaRow = screen.getByTestId('discover-detail-metadata');
    const actionsRow = screen.getByTestId('discover-detail-actions');
    const chaptersBlock = screen.getByTestId('discover-audiobook-chapters');
    expect(metaRow).toBeInTheDocument();
    expect(
      Boolean(actionsRow.compareDocumentPosition(chaptersBlock) & Node.DOCUMENT_POSITION_FOLLOWING),
    ).toBe(true);

    // Chapter list initially shows 8 items and expands all 12 on click.
    expect(chaptersBlock.querySelectorAll('li')).toHaveLength(8);
    const toggleBtn = screen.getByTestId('discover-audiobook-chapters-toggle');
    await fireEvent.click(toggleBtn);
    expect(chaptersBlock.querySelectorAll('li')).toHaveLength(12);

    // Downloading state uses global chapter-based progress (no redundant "discover.downloading",
    // never jumps to 96% when halfway through 15/30 chapters, never regresses).
    await rerender({
      detail: audiobook,
      detailStatus: 'loaded',
      t,
      onDismiss: vi.fn(),
      downloadState: 'downloading',
      progressChaptersCompleted: 15,
      progressChaptersTotal: 30,
      progressBytes: 10_100_000,
      progressTotal: 10_500_000,
      progressFraction: 0.96,
      onCancelDownload,
    });

    expect(screen.queryByText('discover.downloading')).not.toBeInTheDocument();
    const progressCard = screen.getByTestId('discover-audiobook-download-progress');
    expect(progressCard).toHaveTextContent('discover.audiobook.downloadingPct');
    expect(progressCard).toHaveTextContent('discover.audiobook.chaptersShort');
    expect(progressCard).not.toHaveTextContent('/ 10.5');
    // At 15/30 chapters completed with partial byte totals, global progress stays near 50-53%, never 96%!
    const firstVal = Number(screen.getByRole('progressbar').getAttribute('aria-valuenow'));
    expect(firstVal).toBeGreaterThanOrEqual(50);
    expect(firstVal).toBeLessThanOrEqual(55);

    // Starting chapter 16 (totalBytes grows) must NEVER jump the progress bar backwards.
    await rerender({
      detail: audiobook,
      detailStatus: 'loaded',
      t,
      onDismiss: vi.fn(),
      downloadState: 'downloading',
      progressChaptersCompleted: 16,
      progressChaptersTotal: 30,
      progressBytes: 10_500_000,
      progressTotal: 11_200_000,
      progressFraction: 0.93,
      onCancelDownload,
    });
    const secondVal = Number(screen.getByRole('progressbar').getAttribute('aria-valuenow'));
    expect(secondVal).toBeGreaterThanOrEqual(firstVal);
    expect(secondVal).toBeLessThanOrEqual(56);

    await fireEvent.click(screen.getByText('discover.downloadCancel'));
    expect(onCancelDownload).toHaveBeenCalledOnce();
  });

  it('Escape closes through onDismiss (reset-on-close)', async () => {
    const onDismiss = vi.fn();
    render(DiscoverDetail, { props: { detail: fakeBook(), detailStatus: 'loaded', t, onDismiss } });
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    // Escape is dispatched on `document`: bits-ui's escape layer listens there
    // (a synthetic event fired directly on `window` never reaches it, although a
    // real keydown bubbles through document on its way to window).
    await fireEvent.keyDown(document, { key: 'Escape' });
    await tick();
    expect(onDismiss).toHaveBeenCalled();
  });
});

describe('DiscoverDetail synopsis', () => {
  it('shows catalog HTML as clean paragraphs under the synopsis heading', async () => {
    render(DiscoverDetail, {
      props: {
        detail: fakeBook({
          description: '<p class="se-long-description">One &amp;mdash; two.</p><p>Three.</p>',
        }),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
      },
    });
    expect(await screen.findByText('synopsis.title')).toBeInTheDocument();
    const body = document.getElementById('discover-description');
    expect(body?.querySelectorAll('p')).toHaveLength(2);
    expect(body?.textContent).not.toContain('<');
    expect(screen.getByText('One — two.')).toBeInTheDocument();
  });

  it('forwards the overflow probe so the read-more toggle appears', async () => {
    render(DiscoverDetail, {
      props: {
        detail: fakeBook({ description: 'A very long description. '.repeat(50) }),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        measureOverflow: () => true,
      },
    });
    expect(await screen.findByText('synopsis.readMore')).toHaveAttribute(
      'aria-controls',
      'discover-description',
    );
  });
});

describe('DiscoverDetail library state (WU-D)', () => {
  it('idle + in library shows the library state and no download CTA', async () => {
    const onOpenBook = vi.fn();
    render(DiscoverDetail, {
      props: {
        detail: fakeBook(),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        inLibrary: true,
        onOpenBook,
      },
    });
    expect(await screen.findByRole('status')).toHaveTextContent('discover.inLibrary');
    expect(screen.queryByText('discover.download')).not.toBeInTheDocument();
    const open = screen.getByRole('button', { name: 'discover.openBook' });
    await fireEvent.click(open);
    expect(onOpenBook).toHaveBeenCalledOnce();
  });

  it('idle + not in library keeps the download CTA', async () => {
    render(DiscoverDetail, {
      props: {
        detail: fakeBook(),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        inLibrary: false,
      },
    });
    expect(await screen.findByText('discover.download')).toBeInTheDocument();
    expect(screen.queryByText('discover.inLibrary')).not.toBeInTheDocument();
  });

  it('an in-flight download state wins over inLibrary', async () => {
    render(DiscoverDetail, {
      props: {
        detail: fakeBook(),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        inLibrary: true,
        downloadState: 'downloading' as DiscoverDownloadState,
        progressBytes: 1,
        progressTotal: 2,
      },
    });
    expect(await screen.findByText('discover.downloading')).toBeInTheDocument();
    expect(screen.queryByText('discover.inLibrary')).not.toBeInTheDocument();
    expect(screen.queryByText('discover.download')).not.toBeInTheDocument();
  });

  it('a terminal error state wins over inLibrary', async () => {
    render(DiscoverDetail, {
      props: {
        detail: fakeBook(),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        inLibrary: true,
        downloadState: 'error' as DiscoverDownloadState,
        downloadError: 'BOOK_DOWNLOAD_NETWORK',
      },
    });
    expect(await screen.findByRole('alert')).toHaveTextContent('discover.downloadFailed');
    expect(screen.queryByText('discover.inLibrary')).not.toBeInTheDocument();
  });
});

function fakeLibraryBook(overrides: Partial<ReaderBook> = {}): ReaderBook {
  return {
    id: 'gutendex:1342',
    title: 'Pride and Prejudice',
    author: 'Jane Austen',
    format: 'epub',
    currentPage: 0,
    totalPages: 100,
    progressPercentage: 0,
    coverPath: null,
    minutesRead: 0,
    createdAt: '2026-01-01T00:00:00.000Z',
    updatedAt: '2026-01-01T00:00:00.000Z',
    filePath: '/books/gutendex1342.epub',
    ...overrides,
  };
}

describe('discover in-library derivation (X2)', () => {
  it('a library row without a usable file path does not produce the in-library state', async () => {
    const orphan = fakeLibraryBook({ filePath: '' });
    expect(openableCatalogBook([orphan], orphan.id)).toBeNull();

    render(DiscoverDetail, {
      props: {
        detail: fakeBook(),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        inLibrary: openableCatalogBook([orphan], orphan.id) !== null,
      },
    });
    // The Download CTA must stay available; an "Open book" action would point at
    // a file that does not exist.
    expect(await screen.findByText('discover.download')).toBeInTheDocument();
    expect(screen.queryByText('discover.inLibrary')).not.toBeInTheDocument();
  });

  it('a library row with a usable file path still produces the in-library state', async () => {
    const present = fakeLibraryBook();
    expect(openableCatalogBook([present], present.id)).toBe(present);

    render(DiscoverDetail, {
      props: {
        detail: fakeBook(),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        inLibrary: openableCatalogBook([present], present.id) !== null,
        onOpenBook: vi.fn(),
      },
    });
    expect(await screen.findByRole('status')).toHaveTextContent('discover.inLibrary');
    expect(screen.queryByText('discover.download')).not.toBeInTheDocument();
  });

  it('an addon book already in the library says so and offers to open it', async () => {
    const onOpenBook = vi.fn();
    render(DiscoverDetail, {
      props: {
        detail: fakeBook({
          id: 'archive:xyz',
          provider: 'addon:0123456789abcdef' as CatalogBook['provider'],
          isPublicDomain: false,
          downloadUrl: null,
          formats: {},
        }),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        inLibrary: true,
        onOpenBook,
      },
    });
    expect(await screen.findByRole('status')).toHaveTextContent('discover.inLibrary');
    await fireEvent.click(screen.getByRole('button', { name: 'discover.openBook' }));
    expect(onOpenBook).toHaveBeenCalledOnce();
  });

  it('a download that just finished offers to open the book at once', async () => {
    render(DiscoverDetail, {
      props: {
        detail: fakeBook(),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        downloadState: 'imported',
        inLibrary: true,
      },
    });
    expect(await screen.findByRole('status')).toHaveTextContent('discover.inLibrary');
    expect(screen.getByRole('button', { name: 'discover.openBook' })).toBeInTheDocument();
    expect(screen.queryByText('discover.imported')).toBeNull();
  });

  it('treats a whitespace-only or missing row as not in-library', () => {
    const blank = fakeLibraryBook({ filePath: '   ' });
    expect(openableCatalogBook([blank], blank.id)).toBeNull();
    expect(openableCatalogBook([], blank.id)).toBeNull();
  });

  it('finds a download by its catalog id, whatever its local id is', () => {
    const other = fakeLibraryBook({ id: 'gutendex:84' });
    const download = fakeLibraryBook({
      id: '6f1c1f0e-8a52-4f0e-9d0b-0c9d9a1c2b3d',
      sourceItemId: 'gutendex:1342',
    });
    expect(openableCatalogBook([other, download], 'gutendex:1342')).toBe(download);
    expect(openableCatalogBook([other, download], 'gutendex:84')).toBe(other);
  });
});

describe('DiscoverDetail access section (WU3)', () => {
  it('renders the grouped access section with identity web options', async () => {
    render(DiscoverDetail, {
      props: {
        detail: fakeBook({
          openLibraryWorkId: '/works/OL66554W',
          internetArchiveId: 'prideandprejudice0000aust',
          googleBooksId: 'abc123',
          isbn13: '9780141439518',
        }),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
      },
    });
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(screen.getByText('discover.accessTitle')).toBeInTheDocument();
    expect(screen.getByText('discover.accessGroupFree')).toBeInTheDocument();
    expect(screen.getByText('discover.accessGroupBuy')).toBeInTheDocument();
    expect(screen.getByText('discover.accessGroupSubscribe')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'discover.accessOpenLibrary' })).toHaveAttribute(
      'href',
      'https://openlibrary.org/works/OL66554W',
    );
    expect(screen.getByRole('link', { name: 'discover.accessInternetArchive' })).toHaveAttribute(
      'href',
      'https://archive.org/details/prideandprejudice0000aust',
    );
    expect(screen.getByRole('link', { name: 'discover.accessGooglePreview' })).toHaveAttribute(
      'href',
      'https://books.google.com/books?id=abc123',
    );
    expect(screen.getByRole('link', { name: 'discover.accessGutenberg' })).toHaveAttribute(
      'href',
      'https://www.gutenberg.org/ebooks/1342',
    );
    for (const link of screen.getAllByRole('link')) {
      expect(link.getAttribute('href')?.startsWith('https://')).toBe(true);
    }
  });

  it('gates the in-app download CTA on the public-domain flag', async () => {
    const { unmount } = render(DiscoverDetail, {
      props: {
        detail: fakeBook({ isPublicDomain: false }),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
      },
    });
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    // Non-PD: web options still render, the in-app transfer never does.
    expect(screen.getByText('discover.accessTitle')).toBeInTheDocument();
    expect(screen.queryByText('discover.download')).not.toBeInTheDocument();
    unmount();

    render(DiscoverDetail, {
      props: {
        detail: fakeBook({ isPublicDomain: null }),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
      },
    });
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    expect(screen.queryByText('discover.download')).not.toBeInTheDocument();
  });

  it('falls back to generic web search when the book has no identity', async () => {
    render(DiscoverDetail, {
      props: {
        detail: fakeBook({
          id: 'openlibrary:/works/OL00000W',
          provider: 'builtin:openlibrary',
          isPublicDomain: null,
          downloadUrl: null,
        }),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
      },
    });
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
    const webSearch = screen.getByRole('link', { name: 'discover.accessWebSearch' });
    expect(webSearch.getAttribute('href')?.startsWith('https://www.google.com/search?q=')).toBe(
      true,
    );
    expect(screen.queryByText('discover.accessDownload')).not.toBeInTheDocument();
  });

  it('hides the generic access section for addon-sourced books and forwards option downloads', async () => {
    const user = userEvent.setup();
    const onAddonDownloadOption = vi.fn();
    const downloadUrl = 'https://archive.org/download/item/book.epub';
    const addonState: AddonReadState = {
      kind: 'Loaded',
      addonName: 'Internet Archive',
      access: {
        canDownloadInApp: true,
        downloadUrl,
        owned: false,
        options: [
          {
            group: 'FREE',
            titleKey: 'discover.accessOpen',
            url: downloadUrl,
            opensInApp: false,
            accessType: 'public-domain',
            label: 'EPUB · 2.1 MB',
            downloadable: true,
          },
        ],
      },
    };
    render(DiscoverDetail, {
      props: {
        detail: fakeBook({
          id: 'addon:0123456789abcdef:book-1',
          provider: 'addon:0123456789abcdef' as CatalogBook['provider'],
          isPublicDomain: false,
          downloadUrl: null,
        }),
        detailStatus: 'loaded',
        t,
        onDismiss: vi.fn(),
        addonState,
        onAddonDownloadOption,
      },
    });
    expect(await screen.findByText('Internet Archive')).toBeInTheDocument();
    expect(screen.getByText('EPUB · 2.1 MB')).toBeInTheDocument();
    expect(screen.queryByText('discover.accessTitle')).toBeNull();
    await user.click(screen.getByRole('button', { name: 'discover.download' }));
    expect(onAddonDownloadOption).toHaveBeenCalledWith(downloadUrl);
  });
});

describe('DiscoverDomainState detail offline handling (G4)', () => {
  it('maps a connectivity detail failure to offline and recovers on retry', async () => {
    const book = fakeBook();
    let failing = true;
    const base = fakeProvider({ [book.id]: book });
    const provider: CatalogProvider = {
      ...base,
      async getDetails(id: string) {
        if (failing) throw catalogError('NETWORK_ERROR', 'offline');
        return base.getDetails(id);
      },
    };
    const state = new DiscoverDomainState(provider);

    await state.openDetail(book.id);
    expect(state.detailStatus).toBe('offline');
    expect(state.detail).toBeNull();

    failing = false;
    await state.retryDetail();
    expect(state.detailStatus).toBe('loaded');
    expect(state.detail?.id).toBe(book.id);
  });

  it('keeps a rate-limited detail failure as a generic error, not offline', async () => {
    const book = fakeBook();
    const provider: CatalogProvider = {
      ...fakeProvider({ [book.id]: book }),
      async getDetails() {
        throw catalogError('RATE_LIMITED', 'slow down');
      },
    };
    const state = new DiscoverDomainState(provider);

    await state.openDetail(book.id);
    expect(state.detailStatus).toBe('error');
  });
});

describe('DiscoverDetail offline retry (G4)', () => {
  it('renders offline copy with a retry action instead of the upstream message', async () => {
    const onRetryDetail = vi.fn();
    render(DiscoverDetail, {
      props: { detail: null, detailStatus: 'offline', t, onDismiss: vi.fn(), onRetryDetail },
    });

    expect(await screen.findByText('discover.offline')).toBeInTheDocument();
    expect(screen.queryByText('discover.errorUpstream')).not.toBeInTheDocument();
    await fireEvent.click(screen.getByText('discover.retry'));
    expect(onRetryDetail).toHaveBeenCalledOnce();
  });

  it('keeps the upstream copy for a generic error', async () => {
    render(DiscoverDetail, {
      props: { detail: null, detailStatus: 'error', t, onDismiss: vi.fn() },
    });

    expect(await screen.findByText('discover.errorUpstream')).toBeInTheDocument();
    expect(screen.queryByText('discover.offline')).not.toBeInTheDocument();
  });
});

describe('DiscoverDomainState optimistic detail (DISC-01)', () => {
  it('seeds the detail from the card and paints loaded before enrichment settles', async () => {
    const book = fakeBook();
    let resolveDetails!: (value: CatalogBook) => void;
    const getDetails = vi.fn(
      () =>
        new Promise<CatalogBook>((resolve) => {
          resolveDetails = resolve;
        }),
    );
    const state = new DiscoverDomainState({ ...fakeProvider({}), getDetails });

    const opening = state.openDetail(book);

    // First paint is synchronous: the provider call was issued but no promise
    // has settled, yet the sheet already shows the card's full payload.
    expect(getDetails).toHaveBeenCalledOnce();
    expect(state.detailStatus).toBe('loaded');
    expect(state.detail).toEqual(book);

    resolveDetails(book);
    await opening;
    expect(state.detailStatus).toBe('loaded');
    expect(state.detail).toEqual(book);
  });

  it('keeps the seeded detail when background enrichment rejects', async () => {
    const book = fakeBook();
    const provider: CatalogProvider = {
      ...fakeProvider({ [book.id]: book }),
      async getDetails() {
        throw catalogError('NETWORK_ERROR', 'offline');
      },
    };
    const state = new DiscoverDomainState(provider);

    await state.openDetail(book);

    expect(state.detailStatus).toBe('loaded');
    expect(state.detail).toEqual(book);
  });

  it('a superseded open wins over a late enrichment for the previous book', async () => {
    const first = fakeBook();
    const second = fakeBook({ id: 'gutendex:11', title: 'Second' });
    let resolveFirst!: (value: CatalogBook) => void;
    let resolveSecond!: (value: CatalogBook) => void;
    const getDetails = vi.fn((id: string) =>
      id === first.id
        ? new Promise<CatalogBook>((resolve) => {
            resolveFirst = resolve;
          })
        : new Promise<CatalogBook>((resolve) => {
            resolveSecond = resolve;
          }),
    );
    const state = new DiscoverDomainState({ ...fakeProvider({}), getDetails });

    const openingFirst = state.openDetail(first);
    const openingSecond = state.openDetail(second);
    expect(state.detail?.id).toBe(second.id);

    // The superseded enrichment lands late and must be ignored.
    resolveFirst(first);
    await openingFirst;
    expect(state.detail?.id).toBe(second.id);

    resolveSecond(second);
    await openingSecond;
    expect(state.detail?.id).toBe(second.id);
  });

  it('dismissDetail clears the seed so a late enrichment cannot reopen the sheet', async () => {
    const book = fakeBook();
    let resolveDetails!: (value: CatalogBook) => void;
    const getDetails = vi.fn(
      () =>
        new Promise<CatalogBook>((resolve) => {
          resolveDetails = resolve;
        }),
    );
    const state = new DiscoverDomainState({ ...fakeProvider({}), getDetails });

    const opening = state.openDetail(book);
    state.dismissDetail();
    expect(state.detailStatus).toBe('closed');
    expect(state.detail).toBeNull();

    resolveDetails(book);
    await opening;
    expect(state.detailStatus).toBe('closed');
    expect(state.detail).toBeNull();
  });

  it('retryDetail recovers an id-only offline failure', async () => {
    const book = fakeBook();
    let failing = true;
    const provider: CatalogProvider = {
      ...fakeProvider({ [book.id]: book }),
      async getDetails() {
        if (failing) throw catalogError('NETWORK_ERROR', 'offline');
        return book;
      },
    };
    const state = new DiscoverDomainState(provider);
    await state.openDetail(book.id);
    expect(state.detailStatus).toBe('offline');

    failing = false;
    await state.retryDetail();
    expect(state.detailStatus).toBe('loaded');
    expect(state.detail?.id).toBe(book.id);
  });
});

describe('DiscoverDomainState lazy authority resolve (DISC-04c)', () => {
  const flushPromises = (): Promise<void> => new Promise((resolve) => setTimeout(resolve, 0));

  it('paints the seed first, then applies the resolve as additional enrichment', async () => {
    const seed = fakeBook({
      id: 'googlebooks:abc123',
      provider: 'builtin:googlebooks',
      downloadUrl: null,
      isPublicDomain: null,
      isbn13: '9780141439518',
    });
    let settleResolve!: (book: CatalogBook) => void;
    const resolveBookAuthorities = vi.fn(
      () =>
        new Promise<CatalogBook>((resolve) => {
          settleResolve = resolve;
        }),
    );
    const provider: CatalogProvider = {
      ...fakeProvider({ [seed.id]: seed }),
      resolveBookAuthorities,
    };
    const state = new DiscoverDomainState(provider);

    const opening = state.openDetail(seed);
    // Synchronous first paint: the card payload is on screen before any
    // enrichment — including the authority resolve — has settled.
    expect(state.detail).toEqual(seed);
    expect(state.detailStatus).toBe('loaded');

    await flushPromises();
    expect(resolveBookAuthorities).toHaveBeenCalledOnce();
    expect(resolveBookAuthorities).toHaveBeenCalledWith(seed);

    const resolved: CatalogBook = {
      ...seed,
      downloadUrl: 'https://www.gutenberg.org/ebooks/1342.epub3.images',
      isPublicDomain: true,
      openLibraryWorkId: '/works/OL66554W',
      internetArchiveId: 'prideandprejudice0000aust',
    };
    settleResolve(resolved);
    await opening;

    expect(state.detail).toEqual(resolved);
    expect(state.detailStatus).toBe('loaded');
  });

  it('does not write a superseded resolve for book A onto an open book B', async () => {
    const first = fakeBook({
      id: 'googlebooks:a',
      provider: 'builtin:googlebooks',
      downloadUrl: null,
      isPublicDomain: null,
    });
    const second = fakeBook({
      id: 'googlebooks:b',
      provider: 'builtin:googlebooks',
      downloadUrl: null,
      isPublicDomain: null,
    });
    let settleFirst!: (book: CatalogBook) => void;
    const resolveBookAuthorities = vi.fn((book: CatalogBook) =>
      book.id === first.id
        ? new Promise<CatalogBook>((resolve) => {
            settleFirst = resolve;
          })
        : Promise.resolve(book),
    );
    const provider: CatalogProvider = {
      ...fakeProvider({ [first.id]: first, [second.id]: second }),
      resolveBookAuthorities,
    };
    const state = new DiscoverDomainState(provider);

    const openingFirst = state.openDetail(first);
    await flushPromises();
    const openingSecond = state.openDetail(second);
    await openingSecond;
    expect(state.detail?.id).toBe(second.id);

    settleFirst({ ...first, openLibraryWorkId: '/works/OL_A' });
    await openingFirst;

    expect(state.detail?.id).toBe(second.id);
    expect(state.detail?.openLibraryWorkId ?? null).toBeNull();
    expect(state.detailStatus).toBe('loaded');
  });

  it('keeps the seeded detail and status when the resolve rejects', async () => {
    const seed = fakeBook({
      id: 'googlebooks:fail',
      provider: 'builtin:googlebooks',
      downloadUrl: null,
      isPublicDomain: null,
    });
    const provider: CatalogProvider = {
      ...fakeProvider({ [seed.id]: seed }),
      async resolveBookAuthorities() {
        throw catalogError('NETWORK_ERROR', 'down');
      },
    };
    const state = new DiscoverDomainState(provider);

    await state.openDetail(seed);

    expect(state.detail).toEqual(seed);
    expect(state.detailStatus).toBe('loaded');
    expect(state.errorCode).toBeNull();
  });
});
