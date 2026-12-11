import { fireEvent, render, screen } from '@testing-library/svelte';
import { beforeEach, describe, expect, it, vi } from 'vitest';

const userState = vi.hoisted(() => ({
  states: {} as Record<string, unknown>,
  collections: [] as Array<{ id: number; name: string; isSystem: boolean }>,
  loadState: vi.fn(async () => null),
  refreshCollections: vi.fn(async () => []),
  refreshMemberships: vi.fn(async () => {}),
  membershipIds: {} as Record<string, number[]>,
}));

vi.mock('$lib/shared/services/BookUserStateService.svelte', () => ({ bookUserState: userState }));
vi.mock('$lib/shared/api/invokeWrapper', () => ({ invoke: vi.fn(async () => 2048) }));
vi.mock('@tauri-apps/plugin-opener', () => ({ revealItemInDir: vi.fn(async () => {}) }));

import ShelfDetailModal from '$lib/features/library/ShelfDetailModal.svelte';
import type { LibraryBookDto } from '$lib/shared/types';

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

function mount(onStatusChange: (b: LibraryBookDto, s: string | null) => void) {
  return render(ShelfDetailModal, {
    open: true,
    book: BOOK,
    t: (k: string) => k,
    onClose: () => {},
    onStartReading: () => {},
    onEdit: () => {},
    onStatusChange,
    onToggleFavorite: () => {},
    onRemove: () => {},
  });
}

beforeEach(() => {
  userState.states = {};
  userState.collections = [];
});

describe('ShelfDetailModal status control', () => {
  it('clicking the active manual segment returns the book to automatic', async () => {
    userState.states = { b1: { bookId: 'b1', readingStatus: 'completed', isFavorite: false } };
    const onStatusChange = vi.fn();
    mount(onStatusChange);
    await fireEvent.click(await screen.findByRole('radio', { name: 'shelf.statusCompleted' }));
    expect(onStatusChange).toHaveBeenCalledWith(BOOK, null);
  });

  it('clicking another segment sets it manually', async () => {
    userState.states = { b1: { bookId: 'b1', readingStatus: 'completed', isFavorite: false } };
    const onStatusChange = vi.fn();
    mount(onStatusChange);
    await fireEvent.click(await screen.findByRole('radio', { name: 'shelf.statusReading' }));
    expect(onStatusChange).toHaveBeenCalledWith(BOOK, 'reading');
  });
});
