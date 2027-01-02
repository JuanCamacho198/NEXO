import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const userState = vi.hoisted(() => ({
  states: {} as Record<string, unknown>,
  collections: [] as Array<{ id: number; name: string; isSystem: boolean }>,
  loadState: vi.fn(async () => null),
  refreshCollections: vi.fn(async () => []),
  refreshMemberships: vi.fn(async () => {}),
  addBookToCollection: vi.fn(async () => {}),
  removeBookFromCollection: vi.fn(async () => {}),
  createCollection: vi.fn(async (name: string) => ({ id: 99, name, isSystem: false })),
  renameCollection: vi.fn(async () => ({})),
  deleteCollection: vi.fn(async () => {}),
  setRating: vi.fn(async () => {}),
}));

vi.mock('$lib/shared/services/BookUserStateService.svelte', () => ({ bookUserState: userState }));
vi.mock('$lib/shared/api/invokeWrapper', () => ({ invoke: vi.fn(async () => 2048) }));
vi.mock('@tauri-apps/plugin-opener', () => ({ revealItemInDir: vi.fn(async () => {}) }));

import ShelfDetailModal from '$lib/features/library/ShelfDetailModal.svelte';
import { revealItemInDir } from '@tauri-apps/plugin-opener';
import type { LibraryBookDto } from '$lib/shared/types';

const t = (key: string): string => key;
const noop = (): void => {};

const BOOK: LibraryBookDto = {
  id: 'b1',
  title: 'Dune',
  author: '',
  format: 'epub',
  currentPage: 0,
  totalPages: 0,
  progressPercentage: 0,
  coverPath: null,
  minutesRead: 0,
  updatedAt: '2026-01-01T00:00:00Z',
  createdAt: '2026-01-01T00:00:00Z',
  filePath: 'C:/books/dune.epub',
};

function mount(book: LibraryBookDto, extra: Record<string, unknown> = {}) {
  return render(ShelfDetailModal, {
    open: true,
    book,
    t,
    onClose: noop,
    onStartReading: noop,
    onEdit: noop,
    onStatusChange: noop,
    onToggleFavorite: noop,
    onRemove: noop,
    ...extra,
  });
}

beforeEach(() => {
  userState.states = {};
  userState.collections = [
    { id: 1, name: 'Favoritos', isSystem: true },
    { id: 2, name: 'Sci-fi', isSystem: false },
    { id: 3, name: 'Clásicos', isSystem: false },
  ];
  vi.clearAllMocks();
});

describe('ShelfDetailModal layout', () => {
  it('starts a book at zero progress with the empty progress line and no synopsis', async () => {
    mount(BOOK);
    expect(await screen.findByRole('button', { name: 'shelf.startReading' })).toBeTruthy();
    expect(screen.getByText('shelf.unknownAuthor')).toBeTruthy();
    expect(screen.getByText('shelf.notStartedYet')).toBeTruthy();
    expect(screen.queryByRole('progressbar')).toBeNull();
    expect(document.getElementById('book-synopsis')).toBeNull();
  });

  it('offers to continue and shows progress details once the book was started', async () => {
    const onStartReading = vi.fn();
    mount(
      {
        ...BOOK,
        author: 'Frank Herbert',
        currentPage: 40,
        totalPages: 400,
        progressPercentage: 10,
        minutesRead: 90,
        progressUpdatedAt: new Date().toISOString(),
        description: 'A desert planet.',
      },
      { onStartReading },
    );
    const button = await screen.findByRole('button', { name: 'shelf.continueReading' });
    expect(screen.getByRole('progressbar').getAttribute('aria-valuenow')).toBe('10');
    expect(screen.getByText('A desert planet.')).toBeTruthy();
    await fireEvent.click(button);
    expect(onStartReading).toHaveBeenCalled();
  });

  it('shows publisher, chapter count and tags when the book has them', async () => {
    mount({ ...BOOK, publisher: 'Ace Books', chapterCount: 48, tags: ['Clásico', 'Desierto'] });
    expect(await screen.findByText('Ace Books')).toBeTruthy();
    expect(screen.getByText('48')).toBeTruthy();
    const list = screen.getByRole('list', { name: 'shelf.tags' });
    expect(list.textContent).toContain('Clásico');
    expect(list.textContent).toContain('Desierto');
  });

  it('hides publisher, chapters and tags while the book has none', async () => {
    mount(BOOK);
    await screen.findByRole('button', { name: 'shelf.startReading' });
    expect(screen.queryByText('shelf.fieldPublisher')).toBeNull();
    expect(screen.queryByText('shelf.fieldChapters')).toBeNull();
    expect(screen.queryByRole('list', { name: 'shelf.tags' })).toBeNull();
  });

  it('keeps the sections in spec order', async () => {
    mount({ ...BOOK, currentPage: 40, totalPages: 400, progressPercentage: 10, description: 'x' });
    await screen.findByRole('button', { name: 'shelf.startReading' }).catch(() => null);
    const positions = [
      screen.getByRole('radiogroup'),
      screen.getByRole('progressbar'),
      document.getElementById('book-synopsis') as HTMLElement,
      screen.getByRole('region', { name: 'shelf.collections' }),
    ];
    for (let i = 1; i < positions.length; i += 1) {
      expect(
        positions[i - 1].compareDocumentPosition(positions[i]) & Node.DOCUMENT_POSITION_FOLLOWING,
      ).toBeTruthy();
    }
  });

  it('adds an existing collection and never lists Favoritos', async () => {
    mount(BOOK);
    await fireEvent.click(await screen.findByRole('button', { name: /shelf\.addToCollection/ }));
    expect(screen.queryByText('Favoritos')).toBeNull();
    await fireEvent.click(screen.getByRole('button', { name: 'Sci-fi' }));
    expect(userState.addBookToCollection).toHaveBeenCalledWith('b1', 2);
    await waitFor(() => expect(screen.getByLabelText('shelf.removeFromCollection')).toBeTruthy());
  });

  it('creates a collection inline and adds the book to it', async () => {
    mount(BOOK);
    await fireEvent.click(await screen.findByRole('button', { name: /shelf\.addToCollection/ }));
    await fireEvent.input(screen.getByLabelText('shelf.newCollectionPlaceholder'), {
      target: { value: 'Nueva' },
    });
    await fireEvent.click(screen.getByRole('button', { name: 'shelf.createCollection' }));
    await waitFor(() => expect(userState.createCollection).toHaveBeenCalledWith('Nueva'));
    await waitFor(() => expect(userState.addBookToCollection).toHaveBeenCalledWith('b1', 99));
  });

  it('removes the book from a collection when its chip is dismissed', async () => {
    mount({ ...BOOK, collectionIds: [1, 2] });
    await fireEvent.click(await screen.findByLabelText('shelf.removeFromCollection'));
    expect(userState.removeBookFromCollection).toHaveBeenCalledWith('b1', 2);
  });

  it('renames a collection with the trimmed name and rejects invalid ones', async () => {
    mount(BOOK);
    await fireEvent.click(await screen.findByRole('button', { name: /shelf\.addToCollection/ }));
    await fireEvent.click(screen.getAllByRole('button', { name: 'shelf.renameCollection' })[0]);
    const input = screen.getByRole('textbox', { name: 'shelf.renameCollection' });
    await fireEvent.input(input, { target: { value: '   ' } });
    await fireEvent.click(screen.getByRole('button', { name: 'shelf.saveCollectionName' }));
    expect(userState.renameCollection).not.toHaveBeenCalled();
    expect(screen.getByRole('alert')).toBeTruthy();
    await fireEvent.input(input, { target: { value: '  Fantasía  ' } });
    await fireEvent.click(screen.getByRole('button', { name: 'shelf.saveCollectionName' }));
    await waitFor(() => expect(userState.renameCollection).toHaveBeenCalledWith(2, 'Fantasía'));
  });

  it('deletes a collection only after confirmation and never offers it for Favoritos', async () => {
    const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValueOnce(false);
    mount(BOOK);
    await fireEvent.click(await screen.findByRole('button', { name: /shelf\.addToCollection/ }));
    expect(screen.getAllByRole('button', { name: 'shelf.deleteCollection' })).toHaveLength(2);
    await fireEvent.click(screen.getAllByRole('button', { name: 'shelf.deleteCollection' })[0]);
    expect(userState.deleteCollection).not.toHaveBeenCalled();
    confirmSpy.mockReturnValueOnce(true);
    await fireEvent.click(screen.getAllByRole('button', { name: 'shelf.deleteCollection' })[0]);
    await waitFor(() => expect(userState.deleteCollection).toHaveBeenCalledWith(2));
    confirmSpy.mockRestore();
  });

  it('wires the footer actions', async () => {
    const onRemove = vi.fn();
    mount(BOOK, { onRemove });
    await fireEvent.click(await screen.findByRole('button', { name: /shelf\.showInFolder/ }));
    expect(revealItemInDir).toHaveBeenCalledWith('C:/books/dune.epub');
    await fireEvent.click(screen.getByRole('button', { name: /shelf\.removeLibrary/ }));
    expect(onRemove).toHaveBeenCalledWith(BOOK);
  });

  it('shows the Find cover button when the book has no real cover and hides it for real raster covers', async () => {
    const onFindCover = vi.fn(async () => 'updated' as const);
    const { unmount } = mount(BOOK, { onFindCover });
    const btn = await screen.findByRole('button', { name: /shelf\.findCover/ });
    await fireEvent.click(btn);
    expect(onFindCover).toHaveBeenCalledWith(BOOK);
    unmount();

    // Auto-generated SVG placeholder still offers Find cover.
    const { unmount: unmountSvg } = mount(
      { ...BOOK, coverPath: 'C:/covers/b1.svg' },
      { onFindCover },
    );
    expect(await screen.findByRole('button', { name: /shelf\.findCover/ })).toBeTruthy();
    unmountSvg();

    // Real raster cover hides the Find cover button.
    mount({ ...BOOK, coverPath: 'C:/covers/b1.jpg' }, { onFindCover });
    await screen.findByRole('button', { name: 'shelf.startReading' });
    expect(screen.queryByRole('button', { name: /shelf\.findCover/ })).toBeNull();
  });

  it('opens the fullscreen cover lightbox when clicking the cover and closes on Escape', async () => {
    mount({ ...BOOK, coverPath: 'https://example.org/dune.jpg' });
    const coverBtn = await screen.findByTestId('shelf-detail-cover-button');
    await fireEvent.click(coverBtn);
    expect(screen.getByTestId('cover-lightbox-modal')).toBeInTheDocument();

    await fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.queryByTestId('cover-lightbox-modal')).not.toBeInTheDocument();
  });
});
