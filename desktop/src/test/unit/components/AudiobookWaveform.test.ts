import { fireEvent, render, screen } from '@testing-library/svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';
import AudiobookWaveform from '$lib/features/audiobook/AudiobookWaveform.svelte';

const t = (key: string): string => key;

describe('AudiobookWaveform', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('renders 24 reactive bars, uses analyser mode when sampleLevels returns data, and scrubs cleanly', async () => {
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation(() => 1);
    vi.spyOn(window, 'cancelAnimationFrame').mockImplementation(() => undefined);

    const onScrub = vi.fn();
    const sampleLevels = vi.fn((barCount: number) =>
      Array.from({ length: barCount }, (_, idx) => (idx % 2 === 0 ? 0.85 : 0.3)),
    );

    render(AudiobookWaveform, {
      props: {
        positionMs: 30_000,
        durationMs: 120_000,
        progressPercent: 25,
        elapsedLabel: '0:30',
        remainingLabel: '-1:30',
        isPlaying: true,
        sampleLevels,
        t,
        onScrub,
      },
    });

    const waveform = screen.getByTestId('audiobook-player-waveform');
    expect(waveform.querySelectorAll('span')).toHaveLength(24);
    expect(waveform).toHaveAttribute('data-visualizer-mode', 'analyser');
    expect(sampleLevels).toHaveBeenCalledWith(24);

    const scrubber = screen.getByTestId('audiobook-player-scrubber') as HTMLInputElement;
    await fireEvent.input(scrubber, { target: { value: '60000' } });
    expect(onScrub).toHaveBeenCalledTimes(1);
  });

  it('falls back smoothly when AnalyserNode levels are unavailable (CORS/jsdom) and rests when paused', () => {
    vi.spyOn(window, 'requestAnimationFrame').mockImplementation(() => 1);
    vi.spyOn(window, 'cancelAnimationFrame').mockImplementation(() => undefined);

    const { unmount } = render(AudiobookWaveform, {
      props: {
        positionMs: 15_000,
        durationMs: 60_000,
        progressPercent: 25,
        elapsedLabel: '0:15',
        remainingLabel: '-0:45',
        isPlaying: true,
        sampleLevels: () => null,
        t,
        onScrub: vi.fn(),
      },
    });

    expect(screen.getByTestId('audiobook-player-waveform')).toHaveAttribute(
      'data-visualizer-mode',
      'fallback',
    );
    unmount();

    render(AudiobookWaveform, {
      props: {
        positionMs: 15_000,
        durationMs: 60_000,
        progressPercent: 25,
        elapsedLabel: '0:15',
        remainingLabel: '-0:45',
        isPlaying: false,
        sampleLevels: () => Array.from({ length: 24 }, () => 1),
        t,
        onScrub: vi.fn(),
      },
    });

    expect(screen.getByTestId('audiobook-player-waveform')).toHaveAttribute(
      'data-visualizer-mode',
      'idle',
    );
  });

  it('stays in calm idle mode when prefers-reduced-motion is enabled', () => {
    const originalMatchMedia = window.matchMedia;
    window.matchMedia = ((query: string) => ({
      matches: true,
      media: query,
      onchange: null,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
      addListener: vi.fn(),
      removeListener: vi.fn(),
      dispatchEvent: vi.fn(),
    })) as unknown as typeof window.matchMedia;

    try {
      render(AudiobookWaveform, {
        props: {
          positionMs: 15_000,
          durationMs: 60_000,
          progressPercent: 25,
          elapsedLabel: '0:15',
          remainingLabel: '-0:45',
          isPlaying: true,
          sampleLevels: () => Array.from({ length: 24 }, () => 0.9),
          t,
          onScrub: vi.fn(),
        },
      });

      expect(screen.getByTestId('audiobook-player-waveform')).toHaveAttribute(
        'data-visualizer-mode',
        'idle',
      );
    } finally {
      window.matchMedia = originalMatchMedia;
    }
  });
});
