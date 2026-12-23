import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';
import AudiobookMiniPlayer from '$lib/features/audiobook/AudiobookMiniPlayer.svelte';
import { cleanupPlayerHarnesses, createPlayerHarness } from '../audiobook/audiobookTestDoubles';

const t = (key: string): string => key;

describe('AudiobookMiniPlayer', () => {
  afterEach(() => cleanupPlayerHarnesses());

  it('renders nothing while no audiobook is loaded', () => {
    const harness = createPlayerHarness();
    render(AudiobookMiniPlayer, {
      props: { t, onOpen: vi.fn(), player: harness.store },
    });
    expect(screen.queryByTestId('audiobook-mini-player')).not.toBeInTheDocument();
  });

  it('shows cover, title, chapter, progress and drives the player controls', async () => {
    const harness = createPlayerHarness({
      local: { cfiLocation: 'audio:0:30000', updatedAt: '2026-01-02T00:00:00.000Z' },
    });
    const { store } = harness;
    await store.openAndPlay('book-1');
    const onOpen = vi.fn();

    render(AudiobookMiniPlayer, {
      props: { t, onOpen, player: store },
    });

    expect(screen.getByTestId('audiobook-mini-player')).toBeInTheDocument();
    expect(screen.getByText('Pride and Prejudice')).toBeInTheDocument();
    expect(screen.getByText('Chapter One')).toBeInTheDocument();
    expect(screen.getByTestId('audiobook-mini-progress')).toHaveAttribute('aria-valuenow', '33');
    expect(screen.getByTestId('audiobook-mini-cover')).toHaveAttribute('src', store.coverUrl);
    expect(screen.getByTestId('audiobook-mini-backdrop')).toHaveAttribute('src', store.coverUrl);
    expect(screen.getByTestId('audiobook-mini-progress-fill')).toHaveAttribute(
      'style',
      expect.stringContaining('width: 33'),
    );

    await fireEvent.click(screen.getByTestId('audiobook-mini-open'));
    expect(onOpen).toHaveBeenCalledTimes(1);

    await fireEvent.click(screen.getByTestId('audiobook-mini-skip-back'));
    expect(store.positionMs).toBe(15_000);

    const toggle = screen.getByTestId('audiobook-mini-toggle');
    expect(toggle).toHaveAttribute('aria-label', 'audiobook.player.pause');
    await fireEvent.click(toggle);
    await waitFor(() => expect(store.isPlaying).toBe(false));
    expect(screen.getByTestId('audiobook-mini-toggle')).toHaveAttribute(
      'aria-label',
      'audiobook.player.play',
    );
    await fireEvent.click(screen.getByTestId('audiobook-mini-toggle'));
    await waitFor(() => expect(store.isPlaying).toBe(true));

    await fireEvent.click(screen.getByTestId('audiobook-mini-close'));
    await waitFor(() =>
      expect(screen.queryByTestId('audiobook-mini-player')).not.toBeInTheDocument(),
    );
    expect(store.bookId).toBeNull();
  });
});
