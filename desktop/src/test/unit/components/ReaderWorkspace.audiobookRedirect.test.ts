import { render, screen, waitFor } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';

vi.mock('@tauri-apps/api/webviewWindow', () => ({
  getCurrentWebviewWindow: () => ({
    isFullscreen: async () => false,
    setFullscreen: async () => undefined,
    onResized: async () => () => undefined,
  }),
}));

import ReaderWorkspace from '$lib/features/reader/chrome/ReaderWorkspace.svelte';
import type { LibraryBookDto } from '$lib/shared/types';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
import type { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';

const t = (key: string): string => key;

function makeAudiobook(overrides: Partial<LibraryBookDto & { filePath: string }> = {}) {
  return {
    id: 'cuentos-1',
    title: 'Cuentos de la selva para los niños',
    author: 'Horacio Quiroga',
    format: 'm4b',
    currentPage: 0,
    totalPages: 8,
    progressPercentage: 0,
    coverPath: null,
    minutesRead: 0,
    updatedAt: '2026-01-01T00:00:00.000Z',
    createdAt: '2026-01-01T00:00:00.000Z',
    filePath: 'audiobooks/cuentos-1',
    ...overrides,
  };
}

describe('ReaderWorkspace audiobook defensive safeguard', () => {
  it('redirects to AudiobookPlayer and never renders unsupported format when an audiobook enters ReaderWorkspace', async () => {
    const onRedirectToAudiobook = vi.fn();
    const viewerPort = {
      listHighlights: vi.fn(async () => []),
      listBookmarks: vi.fn(async () => []),
      getProgress: vi.fn(async () => null),
    } as unknown as ViewerPort;
    const outboxDao = { add: vi.fn() } as unknown as SyncOutboxDao;

    render(ReaderWorkspace, {
      props: {
        activeReadingBook: makeAudiobook(),
        t,
        onBackToHome: vi.fn(),
        onPdfPageChange: vi.fn(),
        onPdfSessionProgress: vi.fn(),
        onEpubLocationChange: vi.fn(),
        onReaderLocationContext: vi.fn(),
        onSearch: vi.fn(),
        onSearchJump: vi.fn(),
        onRedirectToAudiobook,
        viewerPort,
        outboxDao,
      },
    });

    await waitFor(() => expect(onRedirectToAudiobook).toHaveBeenCalledWith('cuentos-1'));
    expect(screen.queryByText('reader.formato_no_soportado')).not.toBeInTheDocument();
  });
});
