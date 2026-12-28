import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { tick } from 'svelte';
import { afterEach, describe, expect, it, vi } from 'vitest';
import AudiobookReadAlong from '$lib/features/audiobook/AudiobookReadAlong.svelte';
import type { AudiobookCue } from '$lib/features/audiobook/audiobookCueParser';
import type { AudiobookHighlightView } from '$lib/features/audiobook/useAudiobookHighlights.svelte';
import type { TranslationOutcome } from '$lib/shared/ports/TranslationPort';

const t = (key: string, params?: Record<string, string | number>): string => {
  const templates: Record<string, string> = {
    'audiobook.selection.addNote': 'Add Note',
    'audiobook.selection.editNote': 'Edit Note',
    'audiobook.selection.lookup': 'Dictionary / Translate',
    'audiobook.selection.copy': 'Copy',
    'audiobook.selection.playPhrase': 'Play this phrase',
    'audiobook.selection.deleteHighlight': 'Delete highlight',
    'highlight.noteModalTitle': 'Highlight note',
    'highlight.cancel': 'Cancel',
    'highlight.save': 'Save',
    'highlight.notePlaceholder': 'Write a note for this highlight',
    'highlight.noteReference': 'Reference',
    'highlight.noteShortcutHint': 'Ctrl + Enter to save',
    'reader.translate': 'Translate',
    'reader.define': 'Define',
    'reader.dismissTranslation': 'Close translation',
    'reader.dismissDefinition': 'Close definition',
    'reader.translating': 'Translating…',
    'reader.defining': 'Looking up…',
    'reader.addToDictionary': 'Add to Dictionary',
  };
  const template = templates[key] ?? key;
  return template.replace(/\{\{\s*([\w.-]+)\s*\}\}/g, (_match, name: string) =>
    String(params?.[name] ?? ''),
  );
};

const CUES: AudiobookCue[] = [
  { startMs: 0, endMs: 10_000, text: 'First sentence here.' },
  { startMs: 10_000, endMs: 20_000, text: 'Second sentence here.' },
];

function selectRange(element: Element, start: number, end: number): void {
  const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT);
  let charIndex = 0;
  let startNode: Text | null = null;
  let startOffset = 0;
  let endNode: Text | null = null;
  let endOffset = 0;
  while (walker.nextNode()) {
    const node = walker.currentNode as Text;
    const length = node.textContent?.length ?? 0;
    const nextIndex = charIndex + length;
    if (!startNode && start >= charIndex && start < nextIndex) {
      startNode = node;
      startOffset = start - charIndex;
    }
    if (startNode && end >= charIndex && end <= nextIndex) {
      endNode = node;
      endOffset = end - charIndex;
      break;
    }
    charIndex = nextIndex;
  }
  if (!startNode || !endNode) throw new Error('Selection offsets not found');
  const range = document.createRange();
  range.setStart(startNode, startOffset);
  range.setEnd(endNode, endOffset);
  const selection = window.getSelection();
  if (!selection) throw new Error('No selection available');
  selection.removeAllRanges();
  selection.addRange(range);
}

function baseProps(overrides: Record<string, unknown> = {}) {
  return {
    t,
    cues: CUES,
    positionMs: 0,
    description: null,
    transcriptSource: null,
    transcriptError: null,
    trackIndex: 1,
    onSeekCue: vi.fn(),
    onTranscriptFile: vi.fn(),
    ...overrides,
  };
}

afterEach(() => {
  window.getSelection()?.removeAllRanges();
  document.body.removeAttribute('style');
  vi.restoreAllMocks();
});

describe('AudiobookReadAlong selection separation and menu', () => {
  it('seeks on a normal click with empty selection and does not seek when text is selected', async () => {
    const onSeekCue = vi.fn();
    render(AudiobookReadAlong, { props: baseProps({ onSeekCue }) });
    const cue0 = screen.getByTestId('audiobook-player-cue-0');

    await fireEvent.click(cue0);
    expect(onSeekCue).toHaveBeenCalledWith(0);

    onSeekCue.mockClear();
    selectRange(cue0, 6, 14);
    await fireEvent.mouseUp(cue0);
    expect(screen.getByTestId('audiobook-selection-menu')).toBeInTheDocument();

    await fireEvent.click(cue0);
    expect(onSeekCue).not.toHaveBeenCalled();

    window.getSelection()?.removeAllRanges();
    await fireEvent.click(cue0);
    expect(onSeekCue).toHaveBeenCalledWith(0);
  });

  it('opens the menu from selectionchange and saves a sub-cue highlight with its color', async () => {
    const onCreateHighlight = vi.fn();
    render(AudiobookReadAlong, { props: baseProps({ onCreateHighlight }) });
    const cue0 = screen.getByTestId('audiobook-player-cue-0');
    selectRange(cue0, 6, 14);
    document.dispatchEvent(new Event('selectionchange'));

    await waitFor(() => expect(screen.getByTestId('audiobook-selection-menu')).toBeInTheDocument());
    await fireEvent.click(screen.getByTestId('audiobook-selection-swatch-green'));

    expect(onCreateHighlight).toHaveBeenCalledTimes(1);
    expect(onCreateHighlight).toHaveBeenCalledWith({
      text: 'sentence',
      color: '#4ADE80',
      note: null,
      range: {
        trackIndex: 1,
        startMs: 0,
        endMs: 10_000,
        charStart: 6,
        charEnd: 14,
      },
    });
  });

  it('plays the phrase from the cue start', async () => {
    const onPlayPhrase = vi.fn();
    render(AudiobookReadAlong, { props: baseProps({ onPlayPhrase }) });
    const cue1 = screen.getByTestId('audiobook-player-cue-1');
    selectRange(cue1, 0, 6);
    await fireEvent.mouseUp(cue1);
    await fireEvent.click(screen.getByTestId('audiobook-selection-play'));
    expect(onPlayPhrase).toHaveBeenCalledWith(10_000);
  });
});

describe('AudiobookReadAlong saved highlight rendering', () => {
  const highlight: AudiobookHighlightView = {
    id: 'hl-1',
    bookId: 'book-1',
    text: 'sentence',
    color: '#3B82F6',
    note: null,
    cfi: 'audio:0:0-10000:6-14',
    range: {
      trackIndex: 0,
      startMs: 0,
      endMs: 10_000,
      charStart: 6,
      charEnd: 14,
    },
  };

  it('renders saved highlights separately from the active karaoke cue', async () => {
    render(AudiobookReadAlong, {
      props: baseProps({
        positionMs: 15_000,
        trackIndex: 0,
        highlights: [highlight],
      }),
    });
    const cue0 = screen.getByTestId('audiobook-player-cue-0');
    const cue1 = screen.getByTestId('audiobook-player-cue-1');

    expect(cue0).toHaveAttribute('data-active', 'false');
    expect(cue1).toHaveAttribute('data-active', 'true');
    expect(cue1.getAttribute('style')).toContain('var(--audiobook-accent)');
    const mark = screen.getByTestId('audiobook-saved-highlight-hl-1');
    expect(mark).toHaveTextContent('sentence');
    expect(mark.getAttribute('style')).toContain('59, 130, 246');
    expect(cue0).not.toHaveAttribute('data-saved-highlight');
  });

  it('opens edit/delete actions when clicking a saved highlight', async () => {
    const onUpdateHighlight = vi.fn();
    const onDeleteHighlight = vi.fn();
    render(AudiobookReadAlong, {
      props: baseProps({
        trackIndex: 0,
        highlights: [highlight],
        onUpdateHighlight,
        onDeleteHighlight,
      }),
    });

    await fireEvent.click(screen.getByTestId('audiobook-saved-highlight-hl-1'));
    expect(screen.getByTestId('audiobook-selection-menu')).toHaveAttribute(
      'data-mode',
      'highlight',
    );

    await fireEvent.click(screen.getByTestId('audiobook-selection-swatch-yellow'));
    expect(onUpdateHighlight).toHaveBeenCalledWith('hl-1', { color: '#FACC15' });

    await fireEvent.click(screen.getByTestId('audiobook-highlight-delete'));
    expect(onDeleteHighlight).toHaveBeenCalledWith('hl-1');
  });
});

describe('AudiobookReadAlong word-by-word karaoke', () => {
  const wordedCue: AudiobookCue = {
    startMs: 0,
    endMs: 3000,
    text: 'One two three',
    words: [
      { text: 'One', startMs: 0, endMs: 1000, charStart: 0, charEnd: 3 },
      { text: 'two', startMs: 1000, endMs: 2000, charStart: 4, charEnd: 7 },
      { text: 'three', startMs: 2000, endMs: 3000, charStart: 8, charEnd: 13 },
    ],
  };

  it('renders spoken, active and upcoming words with distinct styles and stable weight', () => {
    render(AudiobookReadAlong, {
      props: baseProps({ cues: [wordedCue], positionMs: 1500, trackIndex: 1 }),
    });
    const cue = screen.getByTestId('audiobook-player-cue-0');
    expect(cue.textContent).toBe('One two three');
    const spoken = screen.getByTestId('audiobook-karaoke-word-0');
    const active = screen.getByTestId('audiobook-karaoke-word-1');
    const upcoming = screen.getByTestId('audiobook-karaoke-word-2');
    expect(spoken).toHaveAttribute('data-karaoke-state', 'spoken');
    expect(spoken.getAttribute('style')).toContain('opacity: 1');
    expect(active).toHaveAttribute('data-karaoke-state', 'active');
    expect(active.getAttribute('style')).toContain('var(--audiobook-accent)');
    expect(upcoming).toHaveAttribute('data-karaoke-state', 'upcoming');
    expect(upcoming.getAttribute('style')).toContain('opacity: 0.55');
    for (const word of [spoken, active, upcoming]) {
      expect(word.className).not.toMatch(/font-(?:bold|medium|semibold)/);
    }
  });

  it('keeps saved user highlights over exact ranges inside the active karaoke cue', () => {
    const highlight: AudiobookHighlightView = {
      id: 'hl-karaoke',
      bookId: 'book-1',
      text: 'two',
      color: '#4ADE80',
      note: null,
      cfi: 'audio:1:0-3000:4-7',
      range: { trackIndex: 1, startMs: 0, endMs: 3000, charStart: 4, charEnd: 7 },
    };
    render(AudiobookReadAlong, {
      props: baseProps({
        cues: [wordedCue],
        positionMs: 1500,
        trackIndex: 1,
        highlights: [highlight],
      }),
    });
    const saved = screen.getByTestId('audiobook-saved-highlight-hl-karaoke');
    expect(saved).toHaveTextContent('two');
    expect(saved.getAttribute('style')).toContain('74, 222, 128');
    const activeWord = screen.getByTestId('audiobook-karaoke-word-1');
    expect(activeWord).toHaveAttribute('data-karaoke-state', 'active');
    expect(screen.getByTestId('audiobook-player-cue-0').textContent).toBe('One two three');
  });

  it('pauses auto-scroll on manual scroll and resumes from the Follow voice pill', async () => {
    const scrollSpy = vi.spyOn(Element.prototype, 'scrollIntoView');
    const { rerender } = render(AudiobookReadAlong, {
      props: baseProps({ cues: [wordedCue], positionMs: 0, trackIndex: 1 }),
    });
    await waitFor(() => expect(scrollSpy).toHaveBeenCalled());
    scrollSpy.mockClear();

    await fireEvent.wheel(window, { deltaY: 120 });
    await waitFor(() => expect(screen.getByTestId('audiobook-follow-voice')).toBeInTheDocument());
    expect(screen.getByTestId('audiobook-follow-voice')).toHaveTextContent(
      'audiobook.player.followVoice',
    );

    await rerender(baseProps({ cues: [wordedCue], positionMs: 2500, trackIndex: 1 }));
    expect(scrollSpy).not.toHaveBeenCalled();

    await fireEvent.click(screen.getByTestId('audiobook-follow-voice'));
    await waitFor(() => expect(scrollSpy).toHaveBeenCalled());
    const lastCall = scrollSpy.mock.calls[scrollSpy.mock.calls.length - 1];
    expect(lastCall?.[0]).toMatchObject({ block: 'center', behavior: 'smooth' });
    expect(screen.queryByTestId('audiobook-follow-voice')).not.toBeInTheDocument();
  });

  it('uses instant auto-scroll when reduced motion is requested', async () => {
    const originalMatchMedia = globalThis.matchMedia;
    globalThis.matchMedia = ((query: string) => ({
      matches: query.includes('prefers-reduced-motion'),
      media: query,
      onchange: null,
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
      addListener: () => undefined,
      removeListener: () => undefined,
      dispatchEvent: () => false,
    })) as unknown as typeof window.matchMedia;
    try {
      const scrollSpy = vi.spyOn(Element.prototype, 'scrollIntoView');
      const { rerender } = render(AudiobookReadAlong, {
        props: baseProps({ cues: [wordedCue], positionMs: 0, trackIndex: 1 }),
      });
      await waitFor(() => expect(scrollSpy).toHaveBeenCalled());
      scrollSpy.mockClear();
      await rerender(baseProps({ cues: [wordedCue], positionMs: 2500, trackIndex: 1 }));
      await waitFor(() => expect(scrollSpy).toHaveBeenCalled());
      const lastCall = scrollSpy.mock.calls[scrollSpy.mock.calls.length - 1];
      expect(lastCall?.[0]).toMatchObject({ block: 'center', behavior: 'auto' });
    } finally {
      globalThis.matchMedia = originalMatchMedia;
    }
  });
});

describe('AudiobookReadAlong smart auto-pause', () => {
  const translateOutcome: TranslationOutcome = {
    status: 'ok',
    text: 'Primera frase',
    source: 'en',
    target: 'es',
    sourceOrigin: 'book',
  };

  async function openSelectionMenu(overrides: Record<string, unknown> = {}) {
    render(AudiobookReadAlong, {
      props: baseProps({
        onTranslate: vi.fn(async () => translateOutcome),
        onDefine: vi.fn(async () => ({
          word: 'sentence',
          definitions: [{ text: 'a set of words', partOfSpeech: 'noun' }],
          source: 'native' as const,
          attribution: 'Wiktionary',
        })),
        ...overrides,
      }),
    });
    const cue0 = screen.getByTestId('audiobook-player-cue-0');
    selectRange(cue0, 6, 14);
    await fireEvent.mouseUp(cue0);
    expect(screen.getByTestId('audiobook-selection-menu')).toBeInTheDocument();
  }

  it('pauses on dictionary open and resumes on close when playing', async () => {
    const onPausePlayback = vi.fn();
    const onResumePlayback = vi.fn();
    await openSelectionMenu({
      isPlaying: true,
      onPausePlayback,
      onResumePlayback,
    });

    await fireEvent.click(screen.getByTestId('audiobook-selection-lookup'));
    await waitFor(() => expect(onPausePlayback).toHaveBeenCalledTimes(1));
    expect(onResumePlayback).not.toHaveBeenCalled();

    await fireEvent.click(screen.getByRole('button', { name: 'Close translation' }));
    await waitFor(() => expect(onResumePlayback).toHaveBeenCalledTimes(1));
  });

  it('does not pause or resume when already paused', async () => {
    const onPausePlayback = vi.fn();
    const onResumePlayback = vi.fn();
    await openSelectionMenu({
      isPlaying: false,
      onPausePlayback,
      onResumePlayback,
    });

    await fireEvent.click(screen.getByTestId('audiobook-selection-lookup'));
    await waitFor(() => expect(screen.getByTestId('lookup-panel')).toBeInTheDocument());
    await fireEvent.click(screen.getByRole('button', { name: 'Close translation' }));

    expect(onPausePlayback).not.toHaveBeenCalled();
    expect(onResumePlayback).not.toHaveBeenCalled();
  });

  it('pauses on note editor open and resumes on close when playing', async () => {
    const onPausePlayback = vi.fn();
    const onResumePlayback = vi.fn();
    await openSelectionMenu({
      isPlaying: true,
      onPausePlayback,
      onResumePlayback,
    });

    await fireEvent.click(screen.getByTestId('audiobook-selection-note'));
    await tick();
    await waitFor(() =>
      expect(screen.getByRole('heading', { name: 'Highlight note' })).toBeInTheDocument(),
    );
    expect(onPausePlayback).toHaveBeenCalledTimes(1);

    await fireEvent.click(screen.getAllByRole('button', { name: 'Cancel' })[0]!);
    await waitFor(() => expect(onResumePlayback).toHaveBeenCalledTimes(1));
  });

  it('creates a highlight with a note from the selection menu', async () => {
    const onCreateHighlight = vi.fn();
    await openSelectionMenu({ onCreateHighlight });
    await fireEvent.click(screen.getByTestId('audiobook-selection-note'));
    await tick();
    const textarea = await screen.findByPlaceholderText('Write a note for this highlight');
    await fireEvent.input(textarea, { target: { value: 'Remember this' } });
    await fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(onCreateHighlight).toHaveBeenCalledWith({
      text: 'sentence',
      color: '#FACC15',
      note: 'Remember this',
      range: { trackIndex: 1, startMs: 0, endMs: 10_000, charStart: 6, charEnd: 14 },
    });
  });
});

describe('AudiobookReadAlong transcript search and batch transcription', () => {
  it('filters and highlights matching cues, steps prev/next, and seeks to startMs on click', async () => {
    const onSeekCue = vi.fn();
    const searchCues: AudiobookCue[] = [
      { startMs: 0, endMs: 5_000, text: 'Call me Ishmael.' },
      { startMs: 5_000, endMs: 10_000, text: 'Some years ago.' },
      { startMs: 10_000, endMs: 15_000, text: 'Ishmael sailed again.' },
    ];
    const searchT = (key: string, params?: Record<string, string | number>): string => {
      if (key === 'audiobook.player.searchResultsCount') return `${params?.count ?? 0} results`;
      if (key === 'audiobook.player.searchResultOne') return '1 result';
      return t(key, params);
    };

    render(AudiobookReadAlong, {
      props: baseProps({ t: searchT, cues: searchCues, onSeekCue }),
    });

    await fireEvent.input(screen.getByTestId('audiobook-transcript-search-input'), {
      target: { value: 'ishmael' },
    });

    expect(screen.getByTestId('audiobook-transcript-search-count')).toHaveTextContent(
      '1/2 · 2 results',
    );
    expect(screen.getByTestId('audiobook-player-cue-0')).toHaveAttribute(
      'data-search-current',
      'true',
    );
    expect(screen.queryByTestId('audiobook-player-cue-1')).not.toBeInTheDocument();
    expect(screen.getAllByTestId('audiobook-transcript-search-mark')).toHaveLength(2);

    await fireEvent.click(screen.getByTestId('audiobook-transcript-search-next'));
    expect(screen.getByTestId('audiobook-transcript-search-count')).toHaveTextContent(
      '2/2 · 2 results',
    );
    expect(screen.getByTestId('audiobook-player-cue-2')).toHaveAttribute(
      'data-search-current',
      'true',
    );

    await fireEvent.click(screen.getByTestId('audiobook-player-cue-2'));
    expect(onSeekCue).toHaveBeenCalledWith(10_000);
  });

  it('shows batch transcription progress and triggers cancel callback', async () => {
    const onCancelBatchTranscription = vi.fn();
    const batchT = (key: string, params?: Record<string, string | number>): string => {
      if (key === 'audiobook.player.transcribingBookProgress') {
        return `Transcribing ${params?.current ?? 0} / ${params?.total ?? 0}`;
      }
      return t(key, params);
    };

    render(AudiobookReadAlong, {
      props: baseProps({
        t: batchT,
        batchProgress: {
          bookId: 'book-1',
          current: 1,
          total: 5,
          currentTrackIndex: 1,
          cancelled: false,
        },
        onCancelBatchTranscription,
      }),
    });

    expect(screen.getByTestId('audiobook-player-batch-progress')).toHaveTextContent(
      'Transcribing 2 / 5',
    );
    await fireEvent.click(screen.getByTestId('audiobook-player-batch-cancel'));
    expect(onCancelBatchTranscription).toHaveBeenCalledTimes(1);
  });
});
