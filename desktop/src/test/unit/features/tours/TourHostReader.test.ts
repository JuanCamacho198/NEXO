import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const { mark } = vi.hoisted(() => ({ mark: vi.fn(async () => [] as string[]) }));

vi.mock('$lib/shared/stores/ToastQueue.svelte', () => ({ pushToast: vi.fn() }));
vi.mock('$lib/shared/logger/MetricsStore', () => ({ metricsStore: { record: vi.fn() } }));
vi.mock('$lib/shared/stores/LibraryDomainState.svelte', () => ({
  libraryState: { getBookById: () => undefined },
}));
vi.mock('$lib/features/discover/DiscoverDomainState.svelte', () => ({
  discoverState: { startDownloadUrl: vi.fn(), downloadState: 'idle' },
}));
vi.mock('$lib/features/tours/tourState.svelte', async (importOriginal) => {
  const actual = await importOriginal<typeof import('$lib/features/tours/tourState.svelte')>();
  return {
    ...actual,
    tourState: new actual.TourState({
      remote: { fetch: async () => [], mark, reset: async () => undefined },
      storage: (() => {
        const m = new Map<string, string>();
        return {
          getItem: (k: string) => m.get(k) ?? null,
          setItem: (k: string, v: string) => void m.set(k, v),
          removeItem: (k: string) => void m.delete(k),
        };
      })(),
      warn: () => undefined,
    }),
  };
});

import TourHost from '$lib/features/tours/TourHost.svelte';
import { readerTourSignals } from '$lib/features/tours/readerTourSignals.svelte';
import { tourState } from '$lib/features/tours/tourState.svelte';

function addTargets(): void {
  for (const id of ['reader-controls', 'reader-text-settings', 'reader-page', 'reader-bookmark']) {
    const el = document.createElement('div');
    el.dataset.tour = id;
    document.body.appendChild(el);
  }
}

function mount(): void {
  render(TourHost, {
    ready: true,
    route: 'reader',
    userId: 'u1',
    accountSession: true,
    locale: 'es',
    t: (key: string) => key,
    onOpenBook: vi.fn(),
  });
}

beforeEach(async () => {
  await tourState.activate('u1', true);
  await tourState.reset();
  readerTourSignals.reset();
  mark.mockClear();
});

afterEach(() => {
  document.body.innerHTML = '';
});

describe('TourHost reader tours', () => {
  it('waits for rendered content, then walks the four steps and persists completion', async () => {
    addTargets();
    mount();
    await new Promise((r) => setTimeout(r, 450));
    expect(screen.queryByText('tour_reader_v1_1_title')).toBeNull();

    readerTourSignals.contentReady = true;
    expect(await screen.findByText('tour_reader_v1_1_title')).toBeTruthy();
    await fireEvent.click(screen.getByRole('button', { name: 'tour_next' }));
    expect(await screen.findByText('tour_reader_v1_2_title')).toBeTruthy();
    await fireEvent.click(screen.getByRole('button', { name: 'tour_next' }));
    await fireEvent.click(screen.getByRole('button', { name: 'tour_next' }));
    await fireEvent.click(screen.getByRole('button', { name: 'tour_done' }));

    await waitFor(() => expect(tourState.isCompleted('reader_v1')).toBe(true));
  });

  it('does not show once reader_v1 is completed', async () => {
    await tourState.complete('reader_v1');
    addTargets();
    readerTourSignals.contentReady = true;
    mount();
    await new Promise((r) => setTimeout(r, 450));
    expect(screen.queryByText('tour_reader_v1_1_title')).toBeNull();
  });

  it('shows the first-highlight tip only after a highlight is saved, and persists it', async () => {
    await tourState.complete('reader_v1');
    addTargets();
    readerTourSignals.contentReady = true;
    mount();
    await new Promise((r) => setTimeout(r, 450));
    expect(screen.queryByText('tour_tip_first_highlight_v1_1_title')).toBeNull();

    readerTourSignals.highlightSaved = true;
    expect(await screen.findByText('tour_tip_first_highlight_v1_1_title')).toBeTruthy();
    await fireEvent.click(screen.getByRole('button', { name: 'tour_done' }));
    await waitFor(() => expect(tourState.isCompleted('tip_first_highlight_v1')).toBe(true));
    expect(mark).toHaveBeenCalledWith('tip_first_highlight_v1');
  });
});
