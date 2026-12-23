import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';
import AudiobookPlayerShell from '$lib/features/audiobook/AudiobookPlayerShell.svelte';
import type { ReaderBook } from '$lib/shared/types';
import { cleanupPlayerHarnesses, createPlayerHarness } from '../audiobook/audiobookTestDoubles';

const t = (key: string): string => key;

function fakeBook(overrides: Partial<ReaderBook> = {}): ReaderBook {
  return {
    id: 'book-1',
    title: 'Pride and Prejudice',
    author: 'Jane Austen',
    format: 'audiobook',
    currentPage: 0,
    totalPages: 0,
    progressPercentage: 0,
    coverPath: '/covers/book-1.jpg',
    minutesRead: 0,
    updatedAt: '2026-01-01T00:00:00.000Z',
    createdAt: '2026-01-01T00:00:00.000Z',
    filePath: '/data/books/audiobooks/book-1',
    chapterCount: 2,
    ...overrides,
  };
}

function fakeTracks() {
  return [
    {
      id: 'book-1#0',
      bookId: 'book-1',
      trackIndex: 0,
      title: 'Chapter One',
      localPath: '/data/books/audiobooks/book-1/001.mp3',
      remoteUrl: 'https://example.org/001.mp3',
      durationMs: 754_000,
      byteSize: 1024,
    },
    {
      id: 'book-1#1',
      bookId: 'book-1',
      trackIndex: 1,
      title: 'Chapter Two',
      localPath: '/data/books/audiobooks/book-1/002.mp3',
      remoteUrl: 'https://example.org/002.mp3',
      durationMs: 3_723_000,
      byteSize: 2048,
    },
  ];
}

describe('AudiobookPlayerShell', () => {
  afterEach(() => cleanupPlayerHarnesses());

  it('renders cover, title, author, chapter list and fires back', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      book: {
        id: 'book-1',
        title: 'Pride and Prejudice',
        author: 'Jane Austen',
        coverPath: '/covers/book-1.jpg',
      },
    });
    const onBack = vi.fn();
    render(AudiobookPlayerShell, {
      props: { book: fakeBook(), t, onBack, player: harness.store },
    });

    expect(screen.getByText('Pride and Prejudice')).toBeInTheDocument();
    expect(screen.getByText('Jane Austen')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText('Chapter Two')).toBeInTheDocument());
    expect(screen.getAllByText('Chapter One').length).toBeGreaterThan(0);
    expect(screen.getAllByText('12:34').length).toBeGreaterThan(0);
    expect(screen.getByText('1:02:03')).toBeInTheDocument();
    expect(harness.loadTracks).toHaveBeenCalledWith('book-1');
    expect(harness.store.isPlaying).toBe(true);

    await fireEvent.click(screen.getByTestId('audiobook-player-back'));
    expect(onBack).toHaveBeenCalledTimes(1);
    expect(harness.store.isPlaying).toBe(true);
  });

  it('shows the not-found copy when the book row vanished', () => {
    const harness = createPlayerHarness();
    render(AudiobookPlayerShell, {
      props: { book: null, t, onBack: vi.fn(), player: harness.store },
    });
    expect(screen.getByText('audiobook.player.notFound')).toBeInTheDocument();
    expect(harness.loadTracks).not.toHaveBeenCalled();
  });

  it('wires transport, scrubber, selects and chapter jump to the store', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const { store } = harness;
    render(AudiobookPlayerShell, {
      props: { book: fakeBook(), t, onBack: vi.fn(), player: store },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    expect(store.positionMs).toBe(20_000);
    expect(screen.getByTestId('audiobook-player-elapsed')).toHaveTextContent('0:20');
    expect(screen.getByTestId('audiobook-player-remaining')).toHaveTextContent('-12:14');
    expect(screen.getByTestId('audiobook-player-progress')).toHaveTextContent(
      'audiobook.player.bookProgress',
    );

    const scrubber = screen.getByTestId('audiobook-player-scrubber') as HTMLInputElement;
    expect(scrubber.value).toBe('20000');
    await fireEvent.input(scrubber, { target: { value: '60000' } });
    expect(store.positionMs).toBe(60_000);

    await fireEvent.click(screen.getByTestId('audiobook-player-skip-forward'));
    expect(store.positionMs).toBe(90_000);
    await fireEvent.click(screen.getByTestId('audiobook-player-skip-back'));
    expect(store.positionMs).toBe(75_000);

    await fireEvent.click(screen.getByTestId('audiobook-player-toggle'));
    await waitFor(() => expect(store.isPlaying).toBe(false));
    await fireEvent.click(screen.getByTestId('audiobook-player-toggle'));
    await waitFor(() => expect(store.isPlaying).toBe(true));

    const speed = screen.getByTestId('audiobook-player-speed');
    await fireEvent.change(speed, { target: { value: '1.5' } });
    expect(store.playbackRate).toBe(1.5);

    const sleep = screen.getByTestId('audiobook-player-sleep-timer');
    await fireEvent.change(sleep, { target: { value: '15' } });
    expect(store.sleepTimerMode).toBe('minutes');
    expect(store.sleepTimerMinutes).toBe(15);
    await fireEvent.change(sleep, { target: { value: '60' } });
    expect(store.sleepTimerMinutes).toBe(60);
    await fireEvent.change(sleep, { target: { value: 'end_of_chapter' } });
    expect(store.sleepTimerMode).toBe('end_of_chapter');
    expect(store.sleepTimerRemainingMs).toBeNull();
    await fireEvent.change(sleep, { target: { value: 'off' } });
    expect(store.sleepTimerMode).toBe('off');

    await fireEvent.click(screen.getByTestId('audiobook-player-chapter-1'));
    expect(store.currentTrackIndex).toBe(1);
    expect(store.positionMs).toBe(0);

    await fireEvent.click(screen.getByTestId('audiobook-player-next-chapter'));
    expect(store.currentTrackIndex).toBe(1);
    await fireEvent.click(screen.getByTestId('audiobook-player-prev-chapter'));
    expect(store.currentTrackIndex).toBe(0);
  });

  it('supports Space, ArrowLeft and ArrowRight keyboard shortcuts', async () => {
    const harness = createPlayerHarness({
      tracks: fakeTracks(),
      local: { cfiLocation: 'audio:0:20000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const { store } = harness;
    render(AudiobookPlayerShell, {
      props: { book: fakeBook(), t, onBack: vi.fn(), player: store },
    });

    await waitFor(() =>
      expect(screen.getByTestId('audiobook-player-scrubber')).toBeInTheDocument(),
    );
    expect(store.positionMs).toBe(20_000);

    await fireEvent.keyDown(window, { key: ' ' });
    await waitFor(() => expect(store.isPlaying).toBe(false));
    await fireEvent.keyDown(window, { key: ' ' });
    await waitFor(() => expect(store.isPlaying).toBe(true));

    await fireEvent.keyDown(window, { key: 'ArrowLeft' });
    expect(store.positionMs).toBe(5_000);
    await fireEvent.keyDown(window, { key: 'ArrowRight' });
    expect(store.positionMs).toBe(35_000);
  });
});
