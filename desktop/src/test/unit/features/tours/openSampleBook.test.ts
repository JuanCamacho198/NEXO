import { afterEach, describe, expect, it, vi } from 'vitest';

const { libraryState, discoverState } = vi.hoisted(() => ({
  libraryState: { books: [] as unknown[] },
  discoverState: { downloadState: 'idle', startDownloadUrl: vi.fn() },
}));

vi.mock('$lib/shared/stores/ToastQueue.svelte', () => ({ pushToast: vi.fn() }));
vi.mock('$lib/shared/stores/LibraryDomainState.svelte', () => ({ libraryState }));
vi.mock('$lib/features/discover/DiscoverDomainState.svelte', () => ({ discoverState }));

import { openSampleBook } from '$lib/features/tours/openSampleBook';

const t = (key: string): string => key;

describe('openSampleBook', () => {
  afterEach(() => {
    libraryState.books = [];
    vi.clearAllMocks();
  });

  it('opens the downloaded row, then finds it again without a second download', async () => {
    const onOpenBook = vi.fn();
    const row = { id: 'local-uuid', sourceItemId: '', filePath: '/books/local-uuid.epub' };
    discoverState.startDownloadUrl.mockImplementation(async (book: { id: string }) => {
      row.sourceItemId = book.id;
      libraryState.books = [row];
      discoverState.downloadState = 'imported';
    });

    await openSampleBook({ locale: 'es', t, onOpenBook });
    await openSampleBook({ locale: 'es', t, onOpenBook });

    expect(onOpenBook).toHaveBeenCalledTimes(2);
    expect(onOpenBook).toHaveBeenCalledWith(row);
    expect(discoverState.startDownloadUrl).toHaveBeenCalledTimes(1);
  });
});
