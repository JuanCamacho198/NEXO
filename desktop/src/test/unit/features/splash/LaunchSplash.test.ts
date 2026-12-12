import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { INTRO_SEEN_KEY, SPLASH_STATUS_DELAY_MS } from '$lib/features/splash/launchSplash';
import LaunchSplash from '$lib/features/splash/LaunchSplash.svelte';

const lottie = vi.hoisted(() => {
  const state = {
    complete: null as (() => void) | null,
    goToAndStop: vi.fn(),
    destroy: vi.fn(),
    loadAnimation: vi.fn(),
  };
  state.loadAnimation.mockImplementation(() => ({
    currentFrame: 0,
    totalFrames: 162,
    goToAndStop: state.goToAndStop,
    destroy: state.destroy,
    addEventListener: (name: string, callback: () => void): (() => void) => {
      if (name === 'complete') state.complete = callback;
      return () => undefined;
    },
  }));
  return state;
});

vi.mock('lottie-web/build/player/esm/lottie_light.min.js', () => ({
  default: { loadAnimation: lottie.loadAnimation },
}));

async function mounted(): Promise<void> {
  await waitFor(() => expect(lottie.loadAnimation).toHaveBeenCalled());
}

describe('LaunchSplash', () => {
  beforeEach(() => {
    localStorage.clear();
    lottie.complete = null;
    vi.clearAllMocks();
  });

  afterEach(() => {
    localStorage.clear();
  });

  it('plays the intro first and holds the last frame until the app is ready', async () => {
    const view = render(LaunchSplash, { appReady: false });
    await mounted();
    const splash = screen.getByRole('img', { name: 'NEXO' });
    expect(splash.querySelector('[data-variant]')?.getAttribute('data-variant')).toBe('intro');
    expect(lottie.loadAnimation.mock.calls[0][0]).toMatchObject({ autoplay: true, loop: false });

    lottie.complete?.();
    expect(localStorage.getItem(INTRO_SEEN_KEY)).toBe('1');
    await new Promise((resolve) => setTimeout(resolve, 20));
    expect(screen.queryByTestId('launch-splash')).not.toBeNull();

    await view.rerender({ appReady: true });
    await waitFor(() => expect(screen.queryByTestId('launch-splash')).toBeNull());
    expect(lottie.destroy).toHaveBeenCalled();
  });

  it('keeps breathing and shows a status line after 1.5 s when the app is slow', async () => {
    render(LaunchSplash, { appReady: false });
    await mounted();
    vi.useFakeTimers();
    try {
      lottie.complete?.();
      await vi.advanceTimersByTimeAsync(0);
      const target = screen.getByTestId('launch-splash').querySelector('[data-variant]');
      expect(target?.classList.contains('splash-alive')).toBe(true);
      expect(screen.getByTestId('launch-splash-status').textContent?.trim()).toBe('');

      await vi.advanceTimersByTimeAsync(SPLASH_STATUS_DELAY_MS + 10);
      expect(screen.getByTestId('launch-splash-status').textContent?.trim()).not.toBe('');
    } finally {
      vi.useRealTimers();
    }
  });

  it('does not animate the alive state before the animation ends', async () => {
    render(LaunchSplash, { appReady: false });
    await mounted();
    const target = screen.getByTestId('launch-splash').querySelector('[data-variant]');
    expect(target?.classList.contains('splash-alive')).toBe(false);
  });

  it('plays the short cut once the intro was seen', async () => {
    localStorage.setItem(INTRO_SEEN_KEY, '1');
    render(LaunchSplash, { appReady: true });
    await mounted();
    const target = screen.getByTestId('launch-splash').querySelector('[data-variant]');
    expect(target?.getAttribute('data-variant')).toBe('short');
  });

  it('skips to the last frame on Escape and dismisses when ready', async () => {
    render(LaunchSplash, { appReady: true });
    await mounted();
    await fireEvent.keyDown(window, { key: 'Escape' });
    expect(lottie.goToAndStop).toHaveBeenCalledWith(161, true);
    expect(localStorage.getItem(INTRO_SEEN_KEY)).toBe('1');
    await waitFor(() => expect(screen.queryByTestId('launch-splash')).toBeNull());
  });

  it('shows the last frame without playing under reduced motion', async () => {
    const original = window.matchMedia;
    window.matchMedia = ((query: string) => ({
      matches: query.includes('reduce'),
    })) as unknown as typeof window.matchMedia;
    try {
      render(LaunchSplash, { appReady: false });
      await mounted();
      expect(lottie.loadAnimation.mock.calls[0][0]).toMatchObject({ autoplay: false });
      expect(lottie.goToAndStop).toHaveBeenCalledWith(161, true);
    } finally {
      window.matchMedia = original;
    }
  });

  it('treats a player failure as done so the app is never hidden', async () => {
    lottie.loadAnimation.mockImplementationOnce(() => {
      throw new Error('player failed');
    });
    render(LaunchSplash, { appReady: true });
    await mounted();
    await waitFor(() => expect(screen.queryByTestId('launch-splash')).toBeNull());
  });

  it('skips on pointer down', async () => {
    render(LaunchSplash, { appReady: false });
    await mounted();
    await fireEvent.pointerDown(screen.getByTestId('launch-splash'));
    expect(lottie.goToAndStop).toHaveBeenCalledWith(161, true);
  });
});
