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

function textNodeOf(element: Element): Text {
  const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT);
  const node = walker.nextNode();
  if (!node) throw new Error('No text node found');
  return node as Text;
}

function selectRange(element: Element, start: number, end: number): void {
  const node = textNodeOf(element);
  const range = document.createRange();
  range.setStart(node, start);
  range.setEnd(node, end);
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
