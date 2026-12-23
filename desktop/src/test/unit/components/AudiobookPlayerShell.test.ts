import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import AudiobookPlayerShell from '$lib/features/audiobook/AudiobookPlayerShell.svelte';
import type { ReaderBook } from '$lib/shared/types';
import type { AudiobookTrackDto } from '$lib/shared/api/audiobookApi';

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

function fakeTracks(): AudiobookTrackDto[] {
  return [
    {
      id: 'book-1#0',
      bookId: 'book-1',
      trackIndex: 0,
      title: 'Chapter One',
      localPath: '/data/books/audiobooks/book-1/001.mp3',
      remoteUrl: 'https://example.org/001.mp3',
      durationMs: 754000,
      byteSize: 1024,
    },
    {
      id: 'book-1#1',
      bookId: 'book-1',
      trackIndex: 1,
      title: 'Chapter Two',
      localPath: '/data/books/audiobooks/book-1/002.mp3',
      remoteUrl: 'https://example.org/002.mp3',
      durationMs: 3723000,
      byteSize: 2048,
    },
  ];
}

describe('AudiobookPlayerShell', () => {
  it('renders cover, title, author, chapter list and fires back', async () => {
    const loadTracks = vi.fn(async () => fakeTracks());
    const onBack = vi.fn();
    render(AudiobookPlayerShell, {
      props: { book: fakeBook(), t, onBack, loadTracks },
    });

    expect(screen.getByText('Pride and Prejudice')).toBeInTheDocument();
    expect(screen.getByText('Jane Austen')).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText('Chapter One')).toBeInTheDocument());
    expect(screen.getByText('Chapter Two')).toBeInTheDocument();
    expect(screen.getByText('12:34')).toBeInTheDocument();
    expect(screen.getByText('1:02:03')).toBeInTheDocument();
    expect(loadTracks).toHaveBeenCalledWith('book-1');

    await fireEvent.click(screen.getByTestId('audiobook-player-back'));
    expect(onBack).toHaveBeenCalledTimes(1);
  });

  it('shows the not-found copy when the book row vanished', () => {
    render(AudiobookPlayerShell, { props: { book: null, t, onBack: vi.fn() } });
    expect(screen.getByText('audiobook.player.notFound')).toBeInTheDocument();
  });
});
