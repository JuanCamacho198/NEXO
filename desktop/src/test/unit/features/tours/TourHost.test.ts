import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';

const { pushToast, startDownloadUrl } = vi.hoisted(() => ({
  pushToast: vi.fn(),
  startDownloadUrl: vi.fn(() => new Promise<void>(() => undefined)),
}));

vi.mock('$lib/shared/stores/ToastQueue.svelte', () => ({ pushToast }));
vi.mock('$lib/shared/logger/MetricsStore', () => ({ metricsStore: { record: vi.fn() } }));
vi.mock('$lib/shared/stores/LibraryDomainState.svelte', () => ({
  libraryState: { getBookById: () => undefined },
}));
vi.mock('$lib/features/discover/DiscoverDomainState.svelte', () => ({
  discoverState: { startDownloadUrl, downloadState: 'idle' },
}));
vi.mock('$lib/features/tours/tourState.svelte', () => ({
  tourState: {
    loaded: true,
    isCompleted: () => false,
    activate: vi.fn(async () => undefined),
    complete: vi.fn(async () => undefined),
  },
}));

import TourHost from '$lib/features/tours/TourHost.svelte';

afterEach(() => {
  document.body.innerHTML = '';
  vi.clearAllMocks();
});

describe('TourHost sample book', () => {
  it('shows a downloading toast while the sample book downloads', async () => {
    const target = document.createElement('button');
    target.dataset.tour = 'library-import';
    document.body.appendChild(target);

    render(TourHost, {
      ready: true,
      route: 'library',
      userId: null,
      accountSession: false,
      locale: 'es',
      t: (key: string) => key,
      onOpenBook: vi.fn(),
    });

    await fireEvent.click(await screen.findByRole('button', { name: 'tour_sample_book' }));

    await waitFor(() => expect(startDownloadUrl).toHaveBeenCalled());
    expect(pushToast).toHaveBeenCalledWith('info', 'discover.downloading');
    expect(pushToast).not.toHaveBeenCalledWith('info', 'tour_sample_book_offline');
  });
});
