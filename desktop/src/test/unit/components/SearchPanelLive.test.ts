import { fireEvent, render, screen } from '@testing-library/svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';
import SearchPanel from '$lib/features/reader/panels/SearchPanel.svelte';
import { createEpubLiveSearch } from '$lib/features/reader/viewer-epub/search/useEpubLiveSearch.svelte';
import type { EpubSearchSource } from '$lib/features/reader/viewer-epub/search/epubBookSearch';

const t = (key: string, params?: Record<string, string | number>): string => {
  const dictionary: Record<string, string> = {
    'search.title': 'In-Book Search',
    'search.inputHint': 'Search in book…',
    'search.resultsOne': '{{count}} result',
    'search.resultsOther': '{{count}} results',
    'search.inChaptersOne': 'in {{count}} chapter',
    'search.inChaptersOther': 'in {{count}} chapters',
    'search.chapterN': 'Chapter {{n}}',
    'settings.close': 'Close',
  };
  let text = dictionary[key] ?? key;
  for (const [k, v] of Object.entries(params ?? {})) text = text.replace(`{{${k}}}`, String(v));
  return text;
};

const source: EpubSearchSource = {
  chapters: [
    { spineIndex: 0, number: 1, title: 'El comienzo' },
    { spineIndex: 1, number: 2, title: null },
  ],
  loadChapter: async (i) =>
    new DOMParser().parseFromString(
      i === 0 ? '<p>Una canción y otra Canción</p>' : '<p>la última cancion</p>',
      'text/html',
    ),
  rangeToCfi: (_r, i) => `epubcfi(/6/${i + 1}!/4/2)`,
};

async function setup(): Promise<{
  live: ReturnType<typeof createEpubLiveSearch>;
  onActivate: ReturnType<typeof vi.fn>;
  onClose: ReturnType<typeof vi.fn>;
  input: HTMLInputElement;
}> {
  vi.useFakeTimers();
  const onActivate = vi.fn();
  const onClose = vi.fn();
  const live = createEpubLiveSearch({ getSource: () => source, onActivate });
  render(SearchPanel, { props: { open: true, onClose, bookId: 'b1', response: null, live, t } });
  const input = screen.getByPlaceholderText('Search in book…') as HTMLInputElement;
  await fireEvent.input(input, { target: { value: 'CANCION' } });
  await vi.runAllTimersAsync();
  return { live, onActivate, onClose, input };
}

describe('SearchPanel live (EPUB) mode', () => {
  afterEach(() => vi.useRealTimers());

  it('shows the count, chapter names and highlighted snippets', async () => {
    await setup();
    expect(screen.getByTestId('search-count').textContent).toBe('3 results in 2 chapters');
    expect(screen.getAllByText('El comienzo')).toHaveLength(2);
    expect(screen.getByText('Chapter 2')).toBeTruthy();
    const marks = Array.from(document.querySelectorAll('mark')).map((m) => m.textContent);
    expect(marks).toEqual(['canción', 'Canción', 'cancion']);
  });

  it('Enter steps to the next hit and Shift+Enter to the previous one', async () => {
    const { live, onActivate, input } = await setup();
    await fireEvent.keyDown(input, { key: 'Enter' });
    expect(live.activeIndex).toBe(0);
    await fireEvent.keyDown(input, { key: 'Enter' });
    expect(live.activeIndex).toBe(1);
    await fireEvent.keyDown(input, { key: 'Enter', shiftKey: true });
    expect(live.activeIndex).toBe(0);
    expect(onActivate).toHaveBeenLastCalledWith(
      expect.objectContaining({ cfi: 'epubcfi(/6/1!/4/2)', ordinal: 0 }),
    );
    await vi.runAllTimersAsync();
    const current = document.querySelector('[aria-current="true"]');
    expect(current?.getAttribute('data-index')).toBe('0');
  });

  it('clicking a result activates it', async () => {
    const { live } = await setup();
    await fireEvent.click(screen.getByText('Chapter 2').closest('button')!);
    expect(live.activeHit?.spineIndex).toBe(1);
  });

  it('Escape closes the panel', async () => {
    const { onClose, input } = await setup();
    await fireEvent.keyDown(input, { key: 'Escape' });
    expect(onClose).toHaveBeenCalled();
  });
});
