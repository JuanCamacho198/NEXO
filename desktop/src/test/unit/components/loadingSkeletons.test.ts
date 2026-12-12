import { render, screen } from '@testing-library/svelte';
import { createRawSnippet, tick } from 'svelte';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import DictionaryView from '$lib/features/dictionary/components/DictionaryView.svelte';
import SettingsTranslationTab from '$lib/features/settings/components/SettingsTranslationTab.svelte';
import ConnectedDevices from '$lib/features/settings/components/ConnectedDevices.svelte';
import ReadingStatisticsView from '$lib/features/stats/components/ReadingStatisticsView.svelte';
import DeferredSkeleton from '$lib/shared/ui/feedback/DeferredSkeleton.svelte';
import { statsState } from '$lib/shared/stores/StatsDomainState.svelte';
import type { DictionaryStateApi } from '$lib/shared/stores/DictionaryState.svelte';

const t = (key: string) => key;

const dictionaryState = (isLoading: boolean): DictionaryStateApi =>
  ({
    words: [],
    isLoading,
    error: null,
    load: vi.fn(async () => {}),
    search: vi.fn(() => []),
    add: vi.fn(),
    remove: vi.fn(),
    update: vi.fn(),
    capture: vi.fn(),
    subscribeToRemoteChanges: vi.fn(),
    unsubscribe: vi.fn(),
  }) as unknown as DictionaryStateApi;

const body = createRawSnippet(() => ({ render: () => '<p>body</p>' }));

const advance = async (ms: number) => {
  await vi.advanceTimersByTimeAsync(ms);
  await tick();
};

beforeEach(() => {
  vi.useFakeTimers();
  for (const method of ['loadStats', 'loadActivity', 'loadRangeStats', 'loadStreak'] as const) {
    vi.spyOn(statsState, method).mockResolvedValue(undefined);
  }
  vi.stubGlobal(
    'IntersectionObserver',
    class {
      observe = vi.fn();
      disconnect = vi.fn();
      unobserve = vi.fn();
    },
  );
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  statsState.isLoadingActivity = false;
});

describe('DeferredSkeleton', () => {
  it('renders nothing visible for the first 400 ms, then the skeleton with one status label', async () => {
    const { container } = render(DeferredSkeleton, {
      props: { label: 'Cargando…', testId: 'region', children: body },
    } as never);
    await tick();
    const region = screen.getByTestId('region');
    expect(region).toHaveAttribute('data-skeleton', 'pending');
    expect(container.querySelector('[role="status"]')).toBeNull();

    await advance(100);
    expect(region).toHaveAttribute('data-skeleton', 'pending');

    await advance(400);
    expect(region).toHaveAttribute('data-skeleton', 'visible');
    expect(screen.getAllByRole('status')).toHaveLength(1);
    expect(screen.getByRole('status')).toHaveTextContent('Cargando…');
    expect(region.querySelector('[aria-hidden="true"]')).not.toBeNull();
  });

  it('never shows if it unmounts before the delay', async () => {
    const view = render(DeferredSkeleton, {
      props: { label: 'x', testId: 'r', children: body },
    } as never);
    view.unmount();
    await advance(1000);
    expect(screen.queryByTestId('r')).not.toBeInTheDocument();
  });
});

describe('Dictionary loading', () => {
  it('shows a skeleton after the delay while loading', async () => {
    render(DictionaryView, { props: { t, dictionary: dictionaryState(true) } });
    const region = screen.getByTestId('dictionary-loading');
    expect(region).toHaveAttribute('data-skeleton', 'pending');
    await advance(450);
    expect(region).toHaveAttribute('data-skeleton', 'visible');
  });

  it('shows no skeleton once loaded', () => {
    render(DictionaryView, { props: { t, dictionary: dictionaryState(false) } });
    expect(screen.queryByTestId('dictionary-loading')).not.toBeInTheDocument();
  });
});

describe('Translation history loading', () => {
  const baseProps = {
    t,
    sourceLanguage: null,
    targetLanguage: null,
    history: [],
    onSourceChange: vi.fn(),
    onTargetChange: vi.fn(),
    onSave: vi.fn(),
    onClearHistory: vi.fn(),
  };

  it('shows a skeleton after the delay while loading', async () => {
    render(SettingsTranslationTab, { props: { ...baseProps, isLoading: true } });
    const region = screen.getByTestId('translation-history-loading');
    expect(region).toHaveAttribute('data-skeleton', 'pending');
    await advance(450);
    expect(region).toHaveAttribute('data-skeleton', 'visible');
  });

  it('shows the empty state, not a skeleton, once loaded', () => {
    render(SettingsTranslationTab, { props: { ...baseProps, isLoading: false } });
    expect(screen.queryByTestId('translation-history-loading')).not.toBeInTheDocument();
    expect(screen.getByText('settings.translation.historyEmpty')).toBeInTheDocument();
  });
});

describe('Connected devices loading', () => {
  it('shows a skeleton after the delay while loading', async () => {
    render(ConnectedDevices, {
      props: { devices: [], error: null, isLoading: true, onremove: vi.fn(), t },
    });
    const region = screen.getByTestId('devices-loading');
    await advance(450);
    expect(region).toHaveAttribute('data-skeleton', 'visible');
  });

  it('shows no skeleton once loaded', () => {
    render(ConnectedDevices, {
      props: { devices: [], error: null, isLoading: false, onremove: vi.fn(), t },
    });
    expect(screen.queryByTestId('devices-loading')).not.toBeInTheDocument();
  });
});

describe('Stats loading', () => {
  it('shows a skeleton after the delay while activity loads, none when idle', async () => {
    statsState.isLoadingActivity = true;
    const view = render(ReadingStatisticsView, { props: { appState: {} as never, t } });
    const region = screen.getByTestId('stats-loading');
    expect(region).toHaveAttribute('data-skeleton', 'pending');
    await advance(450);
    expect(region).toHaveAttribute('data-skeleton', 'visible');
    view.unmount();

    statsState.isLoadingActivity = false;
    render(ReadingStatisticsView, { props: { appState: {} as never, t } });
    expect(screen.queryByTestId('stats-loading')).not.toBeInTheDocument();
  }, 20000);
});
