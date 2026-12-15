import { render } from '@testing-library/svelte';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import ReaderFullscreenAffordances from '$lib/features/reader/chrome/ReaderFullscreenAffordances.svelte';

const t = (key: string) => key;

describe('ReaderFullscreenAffordances', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('does not render a floating share pill button in fullscreen', () => {
    const { queryByText } = render(ReaderFullscreenAffordances, {
      isFullscreen: true,
      hasBook: true,
      edgeNavVisible: false,
      prevDisabled: false,
      nextDisabled: false,
      chromeVisible: true,
      t,
      onPrev: () => undefined,
      onNext: () => undefined,
      onMouseMove: () => undefined,
    });

    expect(queryByText('reader.share')).toBeNull();
  });

  it('hides edge chevrons when both edgeNavVisible and chromeVisible are false', () => {
    const { getByLabelText } = render(ReaderFullscreenAffordances, {
      isFullscreen: true,
      hasBook: true,
      edgeNavVisible: false,
      prevDisabled: false,
      nextDisabled: false,
      chromeVisible: false,
      t,
      onPrev: () => undefined,
      onNext: () => undefined,
      onMouseMove: () => undefined,
    });

    expect(getByLabelText('reader.prev_page').className).toContain('opacity-0');
    expect(getByLabelText('reader.next_page').className).toContain('opacity-0');
  });

  it('shows exit hint on entering fullscreen and hides it promptly after 1800ms', async () => {
    const { queryByTestId } = render(ReaderFullscreenAffordances, {
      isFullscreen: true,
      hasBook: true,
      edgeNavVisible: false,
      prevDisabled: false,
      nextDisabled: false,
      chromeVisible: true,
      t,
      onPrev: () => undefined,
      onNext: () => undefined,
      onMouseMove: () => undefined,
    });

    expect(queryByTestId('fullscreen-exit-hint')).toBeTruthy();
    await vi.advanceTimersByTimeAsync(1800);
    await vi.advanceTimersByTimeAsync(250);
    expect(queryByTestId('fullscreen-exit-hint')).toBeNull();
  });
});
