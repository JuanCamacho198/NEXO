import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import DictionaryReviewView from '$lib/features/dictionary/components/DictionaryReviewView.svelte';
import type { DictionaryStateApi } from '$lib/shared/stores/DictionaryState.svelte';
import type { DefinitionResult } from '$lib/shared/ports/DictionaryLookupPort';
import { messagesEs } from '$lib/shared/i18n/messages.es';
import { messagesEn } from '$lib/shared/i18n/messages.en';
import type { DictionaryWordDto } from '$lib/shared/types';
import type { DefineWordFn, LookupPatch, TranslateWordFn } from '$lib/features/dictionary/dictionaryLookup';

const NOW_MS = Date.parse('2026-09-19T12:00:00.000Z');
const DAY_MS = 24 * 60 * 60 * 1000;

const dictEs = messagesEs as unknown as Record<string, string>;
const dictEn = messagesEn as unknown as Record<string, string>;

const interpolate = (template: string, params?: Record<string, string | number>): string =>
  params
    ? template.replace(/\{\{\s*([\w.-]+)\s*\}\}/g, (_match, key: string) =>
        String(params[key] ?? ''),
      )
    : template;

const tEs = (key: string, params?: Record<string, string | number>): string =>
  interpolate(dictEs[key] ?? key, params);

const tEn = (key: string, params?: Record<string, string | number>): string =>
  interpolate(dictEn[key] ?? key, params);

function makeWord(
  overrides: Partial<DictionaryWordDto> & { id: string; word: string },
): DictionaryWordDto {
  return {
    createdAt: new Date(NOW_MS - 2 * DAY_MS).toISOString(),
    srsStage: 0,
    ...overrides,
  };
}

function makeState(initialWords: DictionaryWordDto[]): DictionaryStateApi & {
  _setWords: (next: DictionaryWordDto[]) => void;
} {
  let words = initialWords;
  const state = {
    get words() {
      return words;
    },
    _setWords(next: DictionaryWordDto[]) {
      words = next;
    },
    isLoading: false,
    error: null,
    load: vi.fn(async () => {}),
    search: vi.fn(() => words),
    add: vi.fn(),
    remove: vi.fn(),
    update: vi.fn(async (id: string, patch: Partial<DictionaryWordDto>) => {
      words = words.map((w) => (w.id === id ? { ...w, ...patch } : w));
      return words.find((w) => w.id === id)!;
    }),
    recordReview: vi.fn(async (id: string) => words.find((w) => w.id === id)!),
    capture: vi.fn(),
    subscribeToRemoteChanges: vi.fn(),
    unsubscribe: vi.fn(),
  };
  return state as unknown as DictionaryStateApi & {
    _setWords: (next: DictionaryWordDto[]) => void;
  };
}

describe('DictionaryReviewView', () => {
  it('builds a due queue sorted by stage and renders card front with stage, hint, and flip', async () => {
    const dueLaterStage = makeWord({
      id: 'w2',
      word: 'Resiliencia',
      srsStage: 2,
      definition: 'Capacidad de adaptación.',
      nextReviewAt: new Date(NOW_MS - DAY_MS).toISOString(),
    });
    const dueStageZero = makeWord({
      id: 'w1',
      word: 'Efímero',
      srsStage: 0,
      partOfSpeech: 'Adjetivo',
      phonetic: 'eˈfimeɾo',
      definition: 'Que dura poco tiempo.',
      translation: 'Ephemeral',
      example: 'Un instante efímero.',
      quote: 'Nada dura para siempre.',
      sourceBookId: 'book-1',
      sourceBookTitle: 'Hábitos Atómicos',
      nextReviewAt: null,
    });
    const futureNotDue = makeWord({
      id: 'w3',
      word: 'Futuro',
      srsStage: 4,
      definition: 'No vence todavía.',
      nextReviewAt: new Date(NOW_MS + 10 * DAY_MS).toISOString(),
    });

    const state = makeState([dueLaterStage, dueStageZero, futureNotDue]);
    const onExit = vi.fn();
    const onViewBook = vi.fn();

    render(DictionaryReviewView, {
      props: {
        t: tEs,
        dictionary: state,
        nowMs: NOW_MS,
        onExit,
        onViewBook,
      },
    });

    // Stage 0 comes first; future word is excluded from due queue (total = 2).
    expect(screen.getByTestId('review-card-word')).toHaveTextContent('Efímero');
    expect(screen.getByTestId('review-card-stage')).toHaveTextContent('Nivel 0');
    expect(screen.getByTestId('review-card-pos')).toHaveTextContent('Adjetivo');
    expect(screen.getByTestId('review-card-phonetic')).toHaveTextContent('/eˈfimeɾo/');
    expect(screen.getByTestId('review-progress')).toHaveTextContent('1 de 2');

    // Hint reveals quote and book title on demand.
    expect(screen.queryByTestId('review-hint')).not.toBeInTheDocument();
    await fireEvent.click(screen.getByTestId('review-show-hint'));
    expect(screen.getByTestId('review-hint')).toHaveTextContent('Nada dura para siempre.');
    expect(screen.getByTestId('review-hint')).toHaveTextContent('Hábitos Atómicos');

    // Flip to back.
    await fireEvent.click(screen.getByTestId('review-show-answer'));
    expect(screen.getByTestId('review-card-back')).toBeInTheDocument();
    expect(screen.getByTestId('review-card-definition')).toHaveTextContent(
      'Que dura poco tiempo.',
    );
    expect(screen.getByTestId('review-card-translation')).toHaveTextContent('Ephemeral');
    expect(screen.getByTestId('review-card-example')).toHaveTextContent('Un instante efímero.');

    // Rating interval previews for stage 0: again -> Ahora, good -> 1d, easy -> 3d.
    expect(screen.getByTestId('review-rate-again')).toHaveTextContent('Otra vez');
    expect(screen.getByTestId('review-rate-again')).toHaveTextContent('Ahora');
    expect(screen.getByTestId('review-rate-good')).toHaveTextContent('Bien');
    expect(screen.getByTestId('review-rate-good')).toHaveTextContent('1d');
    expect(screen.getByTestId('review-rate-easy')).toHaveTextContent('Fácil');
    expect(screen.getByTestId('review-rate-easy')).toHaveTextContent('3d');

    // View book works from card back.
    await fireEvent.click(screen.getByTestId('review-card-view-book'));
    expect(onViewBook).toHaveBeenCalledWith({ bookId: 'book-1', locator: null });
  });

  it('includes all words in free practice mode even when none are due', () => {
    const futureWord = makeWord({
      id: 'w1',
      word: 'Perenne',
      srsStage: 4,
      definition: 'Que dura siempre.',
      nextReviewAt: new Date(NOW_MS + 14 * DAY_MS).toISOString(),
    });
    const state = makeState([futureWord]);

    render(DictionaryReviewView, {
      props: {
        t: tEn,
        dictionary: state,
        includeAll: true,
        nowMs: NOW_MS,
        onExit: vi.fn(),
      },
    });

    expect(screen.getByTestId('review-card-word')).toHaveTextContent('Perenne');
    expect(screen.getByTestId('review-card-stage')).toHaveTextContent('Stage 4');
    expect(screen.getByTestId('review-progress')).toHaveTextContent('1 of 1');
  });

  it('includes incomplete words and lets the user define and translate inline on the card back', async () => {
    const incompleteWord = makeWord({
      id: 'inc-1',
      word: 'Serendipity',
      definition: null,
      translation: null,
    });
    const state = makeState([incompleteWord]);

    const onDefine: DefineWordFn = vi.fn(
      async (): Promise<DefinitionResult> => ({
        word: 'Serendipity',
        definitions: [{ text: 'Hallazgo afortunado e inesperado.', partOfSpeech: 'Sustantivo' }],
        source: 'translated',
        attribution: 'Wiktionary CC BY-SA 4.0',
      }),
    );
    const onTranslate: TranslateWordFn = vi.fn(async () => ({
      status: 'ok' as const,
      text: 'Serendipia',
      sourceLang: 'en',
      targetLang: 'es',
    }));
    const onApplyPatch = vi.fn(async (id: string, patch: LookupPatch) => {
      await state.update(id, patch);
    });

    const { rerender } = render(DictionaryReviewView, {
      props: {
        t: tEs,
        dictionary: state,
        nowMs: NOW_MS,
        onExit: vi.fn(),
        onDefine,
        onTranslate,
        onResolvePair: async () => ({ sourceLang: 'en', targetLang: 'es' }),
        onApplyPatch,
      },
    });

    expect(screen.getByTestId('review-card-word')).toHaveTextContent('Serendipity');
    await fireEvent.click(screen.getByTestId('review-show-answer'));

    // Incomplete callout appears on card back.
    expect(screen.getByTestId('dictionary-incomplete-callout')).toBeInTheDocument();

    // Auto-define and save.
    await fireEvent.click(screen.getByTestId('dictionary-lookup-define'));
    await waitFor(() => expect(screen.getByTestId('dictionary-define-save')).toBeInTheDocument());
    expect(screen.getByTestId('dictionary-define-translated-notice')).toHaveTextContent(
      messagesEs['dictionary.lookupTranslatedNotice'],
    );
    expect(screen.getByTestId('dictionary-define-attribution')).toHaveTextContent(
      'Wiktionary CC BY-SA 4.0',
    );

    await fireEvent.click(screen.getByTestId('dictionary-define-save'));
    expect(onApplyPatch).toHaveBeenCalledWith('inc-1', {
      definition: 'Hallazgo afortunado e inesperado.',
      partOfSpeech: 'Sustantivo',
    });

    // Re-render with updated store snapshot to verify definition now renders cleanly.
    await rerender({
      t: tEs,
      dictionary: state,
      nowMs: NOW_MS,
      onExit: vi.fn(),
      onDefine,
      onTranslate,
      onResolvePair: async () => ({ sourceLang: 'en', targetLang: 'es' }),
      onApplyPatch,
    });
    expect(screen.getByTestId('review-card-definition')).toHaveTextContent(
      'Hallazgo afortunado e inesperado.',
    );
  });

  it('re-queues card on Again, advances on Good/Easy, and shows session summary with stats', async () => {
    const w1 = makeWord({ id: 'w1', word: 'Alfa', definition: 'Primera letra.', srsStage: 0 });
    const w2 = makeWord({ id: 'w2', word: 'Beta', definition: 'Segunda letra.', srsStage: 1 });
    const state = makeState([w1, w2]);
    const onExit = vi.fn();

    render(DictionaryReviewView, {
      props: {
        t: tEs,
        dictionary: state,
        nowMs: NOW_MS,
        onExit,
      },
    });

    // Card 1 (Alfa): flip and rate Again -> re-queued at end.
    expect(screen.getByTestId('review-card-word')).toHaveTextContent('Alfa');
    await fireEvent.click(screen.getByTestId('review-show-answer'));
    await fireEvent.click(screen.getByTestId('review-rate-again'));

    await waitFor(() => expect(state.recordReview).toHaveBeenCalledWith('w1', 'again'));
    expect(screen.getByTestId('review-card-word')).toHaveTextContent('Beta');

    // Card 2 (Beta): flip and rate Easy.
    await fireEvent.click(screen.getByTestId('review-show-answer'));
    await fireEvent.click(screen.getByTestId('review-rate-easy'));
    await waitFor(() => expect(state.recordReview).toHaveBeenCalledWith('w2', 'easy'));

    // Card 1 (Alfa) comes back! Flip and rate Good.
    expect(screen.getByTestId('review-card-word')).toHaveTextContent('Alfa');
    await fireEvent.click(screen.getByTestId('review-show-answer'));
    await fireEvent.click(screen.getByTestId('review-rate-good'));
    await waitFor(() => expect(state.recordReview).toHaveBeenCalledWith('w1', 'good'));

    // Session summary: 3 total reviews, 2 remembered -> 67%.
    await waitFor(() => expect(screen.getByTestId('review-summary')).toBeInTheDocument());
    expect(screen.getByTestId('review-summary-total')).toHaveTextContent('3');
    expect(screen.getByTestId('review-summary-remembered')).toHaveTextContent('67%');

    // Keep practicing restarts over all words.
    await fireEvent.click(screen.getByTestId('review-summary-continue'));
    expect(screen.getByTestId('review-card-front')).toBeInTheDocument();

    // Back to dictionary exits.
    await fireEvent.click(screen.getByTestId('review-back-button'));
    expect(onExit).toHaveBeenCalledTimes(1);
  });

  it('supports keyboard shortcuts (Space, 1/2/3, Escape) and ignores them inside inputs/selects', async () => {
    const w1 = makeWord({ id: 'w1', word: 'Gamma', definition: null });
    const state = makeState([w1]);
    const onExit = vi.fn();

    render(DictionaryReviewView, {
      props: {
        t: tEs,
        dictionary: state,
        nowMs: NOW_MS,
        onExit,
        onTranslate: async () => ({
          status: 'ok',
          text: 'Gama',
          sourceLang: 'en',
          targetLang: 'es',
        }),
        onResolvePair: async () => ({ sourceLang: 'en', targetLang: 'es' }),
      },
    });

    // Space flips card.
    await fireEvent.keyDown(window, { key: ' ', code: 'Space' });
    expect(screen.getByTestId('review-card-back')).toBeInTheDocument();

    // Open translate preview so a <select> is rendered; keydown on select must be ignored.
    await fireEvent.click(screen.getByTestId('dictionary-lookup-translate'));
    const select = await screen.findByTestId('dictionary-translate-source-lang');
    await fireEvent.keyDown(select, { key: '2' });
    expect(state.recordReview).not.toHaveBeenCalled();

    // Key '2' on window rates Good.
    await fireEvent.keyDown(window, { key: '2' });
    await waitFor(() => expect(state.recordReview).toHaveBeenCalledWith('w1', 'good'));

    // Escape exits review.
    await fireEvent.keyDown(window, { key: 'Escape' });
    expect(onExit).toHaveBeenCalledTimes(1);
  });
});
