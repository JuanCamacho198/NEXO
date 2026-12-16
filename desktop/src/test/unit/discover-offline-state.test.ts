import { fireEvent, render, screen } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import DiscoverOfflineState from '$lib/features/discover/DiscoverOfflineState.svelte';
import type { MessageKey } from '$lib/shared/i18n/messages.en';

const t = (key: MessageKey): string => key;

describe('DiscoverOfflineState', () => {
  it('offers Retry and Go to my library side by side', async () => {
    const onRetry = vi.fn();
    const onGoToLibrary = vi.fn();
    render(DiscoverOfflineState, { props: { t, onRetry, onGoToLibrary } });

    await fireEvent.click(screen.getByRole('button', { name: 'discover.goToLibrary' }));
    expect(onGoToLibrary).toHaveBeenCalledTimes(1);
    expect(onRetry).not.toHaveBeenCalled();

    await fireEvent.click(screen.getByRole('button', { name: 'discover.retry' }));
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it('shows only Retry when no library route is wired', () => {
    render(DiscoverOfflineState, { props: { t, onRetry: vi.fn() } });

    expect(screen.getByRole('button', { name: 'discover.retry' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'discover.goToLibrary' })).toBeNull();
  });
});
