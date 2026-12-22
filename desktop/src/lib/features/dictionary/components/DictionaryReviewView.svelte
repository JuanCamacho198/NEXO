<script lang="ts">
  import { onDestroy } from 'svelte';
  import ArrowLeft from 'lucide-svelte/icons/arrow-left';
  import BookOpen from 'lucide-svelte/icons/book-open';
  import BookText from 'lucide-svelte/icons/book-text';
  import CheckCircle2 from 'lucide-svelte/icons/check-circle-2';
  import Eye from 'lucide-svelte/icons/eye';
  import ImageIcon from 'lucide-svelte/icons/image';
  import Languages from 'lucide-svelte/icons/languages';
  import Lightbulb from 'lucide-svelte/icons/lightbulb';
  import Quote from 'lucide-svelte/icons/quote';
  import RotateCcw from 'lucide-svelte/icons/rotate-ccw';
  import Volume2 from 'lucide-svelte/icons/volume-2';
  import { headingMarker, panelClass } from '$lib/shared/ui/emberStyles';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import FilterChip from '$lib/shared/ui/forms/FilterChip.svelte';
  import EmptyState from '$lib/shared/ui/feedback/EmptyState.svelte';
  import type { DictionaryStateApi } from '$lib/shared/stores/DictionaryState.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import { formatPhonetic, hasImage, hasQuote, type Translator } from '../dictionaryEntry';
  import {
    buildReviewQueue,
    canUseCloze,
    formatNextIntervalLabel,
    maskWordInQuote,
    nextIntervalDaysForRating,
    splitQuoteByWord,
    type ReviewMode,
    type ReviewRating,
  } from '../dictionarySrs';
  import { isSpeechSupported, speakWord, stopSpeaking } from '../dictionarySpeech';
  import { resolveBookTarget, type DictionaryBookTarget } from '../dictionaryBookNavigation';
  import type {
    DefineWordFn,
    LookupPatch,
    ResolveSpeechLangFn,
    ResolveTranslatePairFn,
    SearchImagesFn,
    TranslateWordFn,
  } from '../dictionaryLookup';
  import DictionaryLookupInline from './DictionaryLookupInline.svelte';

  type Props = {
    t: Translator;
    dictionary: DictionaryStateApi;
    includeAll?: boolean;
    nowMs?: number;
    onExit: () => void;
    onViewBook?: (target: DictionaryBookTarget) => void;
    onDefine?: DefineWordFn;
    onTranslate?: TranslateWordFn;
    onResolvePair?: ResolveTranslatePairFn;
    onSearchImages?: SearchImagesFn;
    onResolveSpeechLang?: ResolveSpeechLangFn;
    onApplyPatch?: (id: string, patch: LookupPatch) => Promise<void> | void;
  };

  let {
    t,
    dictionary,
    includeAll = false,
    nowMs,
    onExit,
    onViewBook,
    onDefine,
    onTranslate,
    onResolvePair,
    onSearchImages,
    onResolveSpeechLang,
    onApplyPatch,
  }: Props = $props();

  const reviewModes: { id: ReviewMode; label: MessageKey; testId: string }[] = [
    { id: 'standard', label: 'dictionary.reviewModeStandard', testId: 'review-mode-standard' },
    { id: 'cloze', label: 'dictionary.reviewModeCloze', testId: 'review-mode-cloze' },
    { id: 'reverse', label: 'dictionary.reviewModeReverse', testId: 'review-mode-reverse' },
  ];

  // svelte-ignore state_referenced_locally
  let isFreePractice = $state<boolean>(includeAll);
  let activeMode = $state<ReviewMode>('standard');
  let selectedBookId = $state<string>('');
  let autoSpeak = $state<boolean>(false);

  function computeQueueIds(all: boolean, bookId: string): string[] {
    return buildReviewQueue(
      dictionary.words,
      nowMs ?? Date.now(),
      all,
      bookId.trim() ? bookId : null,
    ).map((w) => w.id);
  }

  // svelte-ignore state_referenced_locally
  let queueIds = $state<string[]>(computeQueueIds(includeAll, ''));
  // svelte-ignore state_referenced_locally
  let initialTotal = $state<number>(queueIds.length);
  let completedUnique = $state<number>(0);
  let totalReviewed = $state<number>(0);
  let rememberedCount = $state<number>(0);
  let isFlipped = $state(false);
  let showHint = $state(false);
  let showImageHint = $state(false);
  let isSubmitting = $state(false);
  let reviewError = $state<string | null>(null);
  let lastAutoSpokenKey = $state<string | null>(null);

  const speechSupported = $derived(isSpeechSupported());

  const bookOptions = $derived.by(() => {
    const map = new Map<string, string>();
    for (const w of dictionary.words) {
      const id = w.sourceBookId?.trim();
      const title = w.sourceBookTitle?.trim();
      if (id && title && !map.has(id)) {
        map.set(id, title);
      }
    }
    return [...map.entries()]
      .map(([id, title]) => ({ id, title }))
      .sort((a, b) => a.title.localeCompare(b.title));
  });

  const currentId = $derived(queueIds[0] ?? null);
  const currentWord = $derived(
    currentId ? (dictionary.words.find((w) => w.id === currentId) ?? null) : null,
  );
  const isFinished = $derived(queueIds.length === 0);
  const rememberedPct = $derived(
    totalReviewed > 0 ? Math.round((rememberedCount / totalReviewed) * 100) : 0,
  );
  const currentPosition = $derived(
    initialTotal > 0 ? Math.min(completedUnique + 1, initialTotal) : 0,
  );
  const progressPct = $derived(
    initialTotal > 0 ? Math.round((completedUnique / initialTotal) * 100) : 0,
  );

  const currentPhonetic = $derived(formatPhonetic(currentWord?.phonetic ?? ''));
  const currentPartOfSpeech = $derived(currentWord?.partOfSpeech?.trim() ?? '');
  const currentDefinition = $derived(currentWord?.definition?.trim() ?? '');
  const currentTranslation = $derived(currentWord?.translation?.trim() ?? '');
  const currentExample = $derived(currentWord?.example?.trim() ?? '');
  const currentQuote = $derived(currentWord?.quote?.trim() ?? '');
  const currentHasQuote = $derived(currentWord != null && hasQuote(currentWord));
  const currentHasImage = $derived(currentWord != null && hasImage(currentWord));
  const currentImageUrl = $derived(currentWord?.imageUrl?.trim() ?? '');
  const currentImageAttribution = $derived(currentWord?.imageAttribution?.trim() ?? '');
  const currentCanCloze = $derived(currentWord != null && canUseCloze(currentWord));
  const currentClozeQuote = $derived(
    currentWord && currentCanCloze
      ? maskWordInQuote(currentWord.quote ?? '', currentWord.word)
      : '',
  );
  const currentBookTitle = $derived(currentWord?.sourceBookTitle?.trim() ?? '');
  const currentBookTarget = $derived(resolveBookTarget(currentWord));
  const currentStage = $derived(currentWord?.srsStage ?? 0);

  const showWordOnFront = $derived(
    activeMode === 'standard' || (activeMode === 'cloze' && !currentCanCloze),
  );

  const ratingButtons = $derived<
    {
      rating: ReviewRating;
      key: '1' | '2' | '3';
      label: string;
      interval: string;
      testId: string;
    }[]
  >([
    {
      rating: 'again',
      key: '1',
      label: t('dictionary.reviewAgain'),
      interval: formatNextIntervalLabel(
        nextIntervalDaysForRating(currentStage, 'again'),
        t('dictionary.reviewIntervalNow'),
      ),
      testId: 'review-rate-again',
    },
    {
      rating: 'good',
      key: '2',
      label: t('dictionary.reviewGood'),
      interval: formatNextIntervalLabel(
        nextIntervalDaysForRating(currentStage, 'good'),
        t('dictionary.reviewIntervalNow'),
      ),
      testId: 'review-rate-good',
    },
    {
      rating: 'easy',
      key: '3',
      label: t('dictionary.reviewEasy'),
      interval: formatNextIntervalLabel(
        nextIntervalDaysForRating(currentStage, 'easy'),
        t('dictionary.reviewIntervalNow'),
      ),
      testId: 'review-rate-easy',
    },
  ]);

  async function speakCurrentWord(): Promise<void> {
    if (!currentWord) return;
    const lang = onResolveSpeechLang
      ? await onResolveSpeechLang(currentWord).catch(() => null)
      : null;
    speakWord(currentWord.word, lang);
  }

  $effect(() => {
    if (!autoSpeak || !speechSupported || activeMode !== 'standard' || isFinished || !currentWord) {
      return;
    }
    const key = `${currentWord.id}:${totalReviewed}:${activeMode}`;
    if (lastAutoSpokenKey === key) return;
    lastAutoSpokenKey = key;
    void speakCurrentWord();
  });

  onDestroy(() => {
    stopSpeaking();
  });

  function isEditableTarget(target: EventTarget | null): boolean {
    if (!(target instanceof HTMLElement)) return false;
    const tag = target.tagName;
    return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || target.isContentEditable;
  }

  function handleKeyDown(event: KeyboardEvent): void {
    if (event.metaKey || event.ctrlKey || event.altKey) return;
    if (isEditableTarget(event.target)) return;

    if (event.key === 'Escape') {
      event.preventDefault();
      onExit();
      return;
    }

    if (isFinished || !currentWord) return;

    if (!isFlipped && (event.key === ' ' || event.code === 'Space')) {
      event.preventDefault();
      isFlipped = true;
      return;
    }

    if (isFlipped && !isSubmitting) {
      if (event.key === '1') {
        event.preventDefault();
        void handleRate('again');
      } else if (event.key === '2') {
        event.preventDefault();
        void handleRate('good');
      } else if (event.key === '3') {
        event.preventDefault();
        void handleRate('easy');
      }
    }
  }

  function resetQueue(all: boolean, bookId: string): void {
    stopSpeaking();
    const nextIds = computeQueueIds(all, bookId);
    queueIds = nextIds;
    initialTotal = nextIds.length;
    completedUnique = 0;
    totalReviewed = 0;
    rememberedCount = 0;
    isFlipped = false;
    showHint = false;
    showImageHint = false;
    reviewError = null;
    lastAutoSpokenKey = null;
  }

  function handleBookFilterChange(nextBookId: string): void {
    selectedBookId = nextBookId;
    resetQueue(isFreePractice, nextBookId);
  }

  function handleModeChange(nextMode: ReviewMode): void {
    activeMode = nextMode;
    isFlipped = false;
    showHint = false;
    showImageHint = false;
    lastAutoSpokenKey = null;
  }

  async function handleRate(rating: ReviewRating): Promise<void> {
    if (!currentWord || isSubmitting) return;
    const wordId = currentWord.id;
    isSubmitting = true;
    reviewError = null;
    try {
      await dictionary.recordReview(wordId, rating);
      totalReviewed += 1;
      const rest = queueIds.slice(1);
      if (rating === 'again') {
        queueIds = [...rest, wordId];
      } else {
        rememberedCount += 1;
        completedUnique += 1;
        queueIds = rest;
      }
      isFlipped = false;
      showHint = false;
      showImageHint = false;
    } catch (e) {
      reviewError = e instanceof Error ? e.message : t('errors.commandFailure');
    } finally {
      isSubmitting = false;
    }
  }

  function handleContinuePractice(): void {
    isFreePractice = true;
    resetQueue(true, selectedBookId);
  }
</script>

<svelte:window onkeydown={handleKeyDown} />

<section class="flex w-full flex-col gap-5" data-testid="dictionary-review-view">
  <header class="flex flex-wrap items-center justify-between gap-4">
    <div class="flex min-w-0 items-center gap-3">
      <Button
        variant="secondary"
        size="sm"
        class="gap-1.5"
        data-testid="review-back-button"
        onclick={onExit}
      >
        <ArrowLeft size={15} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
        <span>{t('dictionary.reviewBackToDictionary')}</span>
      </Button>
      <div class="h-6 {headingMarker}" aria-hidden="true"></div>
      <h1 class="truncate text-xl font-bold tracking-[-0.02em] text-(--color-primary)">
        {t('dictionary.title')}
      </h1>
    </div>

    <div class="flex flex-wrap items-center gap-3">
      {#if speechSupported}
        <label
          class="inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--color-panel-border) bg-(--color-panel-input) px-3 py-1.5 text-xs font-semibold text-(--color-secondary) transition-colors hover:border-(--color-brand)/60"
        >
          <input
            type="checkbox"
            class="accent-(--color-brand)"
            data-testid="review-auto-speak-toggle"
            bind:checked={autoSpeak}
          />
          <Volume2 size={13} strokeWidth={1.8} aria-hidden="true" />
          <span>{t('dictionary.reviewAutoSpeak')}</span>
        </label>
      {/if}

      {#if !isFinished && initialTotal > 0}
        <div class="flex items-center gap-3" data-testid="review-progress">
          <span class="text-xs font-semibold tabular-nums text-(--color-text-muted)">
            {t('dictionary.reviewProgress', { current: currentPosition, total: initialTotal })}
          </span>
          <div
            class="h-1.5 w-28 overflow-hidden rounded-full bg-(--color-panel-input)"
            aria-hidden="true"
          >
            <div
              class="h-full rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) transition-[width] duration-200"
              style={`width: ${progressPct}%`}
            ></div>
          </div>
        </div>
      {/if}
    </div>
  </header>

  <div
    class="flex flex-wrap items-center justify-between gap-3 rounded-(--radius-lg) border border-(--color-panel-border) bg-(--color-panel) px-4 py-2.5"
    data-testid="review-controls"
  >
    <div class="flex flex-wrap items-center gap-2" data-testid="review-mode-pills">
      {#each reviewModes as mode (mode.id)}
        <FilterChip
          selected={activeMode === mode.id}
          data-testid={mode.testId}
          onclick={() => handleModeChange(mode.id)}
        >
          {t(mode.label)}
        </FilterChip>
      {/each}
    </div>

    {#if bookOptions.length > 0}
      <div class="flex items-center gap-2">
        <label for="review-book-filter" class="sr-only">
          {t('dictionary.reviewBookFilterLabel')}
        </label>
        <select
          id="review-book-filter"
          aria-label={t('dictionary.reviewBookFilterLabel')}
          data-testid="review-book-filter"
          class="rounded-full border border-(--color-panel-border) bg-(--color-panel-input) px-3 py-1.5 text-xs font-semibold text-(--color-primary) focus:border-(--color-brand)/60 focus:outline-none"
          value={selectedBookId}
          onchange={(event) => handleBookFilterChange(event.currentTarget.value)}
        >
          <option value="">{t('dictionary.reviewBookAll')}</option>
          {#each bookOptions as book (book.id)}
            <option value={book.id}>{book.title}</option>
          {/each}
        </select>
      </div>
    {/if}
  </div>

  {#if reviewError}
    <p
      class="rounded-(--radius-md) border border-(--color-error)/40 bg-(--color-error-soft) px-4 py-2.5 text-sm text-(--color-primary)"
      role="alert"
      data-testid="review-error"
    >
      {reviewError}
    </p>
  {/if}

  {#if isFinished && totalReviewed === 0}
    <div class="mx-auto flex w-full max-w-xl flex-col items-center py-12 {panelClass} p-8">
      <EmptyState
        icon="book"
        title={t('dictionary.reviewEmptyTitle')}
        description={t('dictionary.reviewEmptyDescription')}
      >
        {#snippet action()}
          <div class="flex flex-wrap items-center justify-center gap-2">
            <Button variant="secondary" onclick={onExit}>
              {t('dictionary.reviewBackToDictionary')}
            </Button>
            {#if dictionary.words.length > 0}
              <Button variant="accent" onclick={handleContinuePractice}>
                {t('dictionary.freePracticeButton')}
              </Button>
            {/if}
          </div>
        {/snippet}
      </EmptyState>
    </div>
  {:else if isFinished}
    <div
      class="mx-auto flex w-full max-w-xl flex-col items-center gap-6 {panelClass} p-8 text-center"
      data-testid="review-summary"
    >
      <div
        class="flex size-14 items-center justify-center rounded-full bg-(--color-accent-fill) text-(--color-brand-text)"
      >
        <CheckCircle2 size={28} strokeWidth={1.8} aria-hidden="true" />
      </div>

      <div class="flex flex-col gap-1">
        <h2 class="text-2xl font-bold text-(--color-primary)">
          {t('dictionary.reviewSummaryTitle')}
        </h2>
      </div>

      <div class="grid w-full grid-cols-2 gap-3">
        <div
          class="flex flex-col gap-1 rounded-(--radius-md) border border-(--color-panel-border) bg-(--color-panel) p-4"
        >
          <span class="text-xs font-medium text-(--color-text-muted)">
            {t('dictionary.reviewSummaryReviewed')}
          </span>
          <span
            class="text-3xl font-bold tabular-nums text-(--color-primary)"
            data-testid="review-summary-total"
          >
            {totalReviewed}
          </span>
        </div>

        <div
          class="flex flex-col gap-1 rounded-(--radius-md) border border-(--color-panel-border) bg-(--color-panel) p-4"
        >
          <span class="text-xs font-medium text-(--color-text-muted)">
            {t('dictionary.reviewSummaryRemembered')}
          </span>
          <span
            class="text-3xl font-bold tabular-nums text-(--color-brand-text)"
            data-testid="review-summary-remembered"
          >
            {rememberedPct}%
          </span>
        </div>
      </div>

      <div class="flex flex-wrap items-center justify-center gap-3 pt-2">
        <Button variant="secondary" data-testid="review-summary-back" onclick={onExit}>
          {t('dictionary.reviewBackToDictionary')}
        </Button>
        {#if dictionary.words.length > 0}
          <Button
            variant="accent"
            class="gap-1.5"
            data-testid="review-summary-continue"
            onclick={handleContinuePractice}
          >
            <RotateCcw size={15} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
            <span>{t('dictionary.reviewSummaryContinue')}</span>
          </Button>
        {/if}
      </div>
    </div>
  {:else if currentWord}
    <div class="mx-auto flex w-full max-w-2xl flex-col gap-4">
      <article
        class="flex flex-col gap-4 {panelClass} px-6 py-5"
        data-testid={isFlipped ? 'review-card-back' : 'review-card-front'}
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-2">
            {#if currentPartOfSpeech && (isFlipped || showWordOnFront)}
              <span
                class="rounded-full bg-(--color-surface-hover) px-2.5 py-0.5 text-xs font-medium text-(--color-secondary)"
                data-testid="review-card-pos"
              >
                {currentPartOfSpeech}
              </span>
            {/if}
            {#if currentPhonetic && (isFlipped || showWordOnFront)}
              <span class="text-xs text-(--color-text-muted)" data-testid="review-card-phonetic">
                {currentPhonetic}
              </span>
            {/if}
          </div>

          <span
            class="ms-auto rounded-full border border-(--color-edge) bg-(--color-panel-input) px-2.5 py-0.5 text-[11px] font-semibold tabular-nums text-(--color-text-muted)"
            data-testid="review-card-stage"
          >
            {t('dictionary.reviewStage', { stage: currentStage })}
          </span>
        </div>

        {#if !isFlipped}
          {#if activeMode === 'cloze' && currentCanCloze}
            <div
              class="flex flex-col gap-2 rounded-(--radius-md) border border-(--color-edge) bg-(--color-panel-input) p-5 text-center"
              data-testid="review-card-cloze-quote"
            >
              <p
                class="text-xl leading-relaxed text-(--color-primary)"
                style="font-family: var(--font-serif)"
              >
                &ldquo;{currentClozeQuote}&rdquo;
              </p>
              {#if currentBookTitle}
                <p
                  class="truncate text-xs font-medium text-(--color-text-muted)"
                  title={currentBookTitle}
                >
                  {currentBookTitle}
                </p>
              {/if}
            </div>
          {:else if activeMode === 'reverse'}
            <div
              class="flex flex-col items-center gap-3 py-1 text-center"
              data-testid="review-card-reverse-front"
            >
              <p class="text-xs font-semibold uppercase tracking-wide text-(--color-text-muted)">
                {t('dictionary.reviewReversePrompt')}
              </p>

              {#if currentHasImage}
                <img
                  src={currentImageUrl}
                  alt={t('dictionary.imageLabel')}
                  class="max-h-48 w-auto max-w-full rounded-(--radius-md) border border-(--color-edge) object-contain"
                  data-testid="review-reverse-image"
                />
              {/if}

              {#if currentDefinition}
                <p
                  class="text-lg leading-relaxed text-(--color-primary)"
                  data-testid="review-reverse-definition"
                >
                  {currentDefinition}
                </p>
              {/if}

              {#if currentTranslation}
                <p
                  class="text-base font-semibold text-(--color-secondary)"
                  data-testid="review-reverse-translation"
                >
                  {currentTranslation}
                </p>
              {/if}

              {#if !currentDefinition && !currentTranslation && !currentHasImage}
                <p class="text-sm text-(--color-text-muted)" data-testid="review-reverse-empty">
                  {t('dictionary.reviewReverseEmpty')}
                </p>
              {/if}
            </div>
          {:else}
            <div class="flex flex-col items-center gap-1.5 py-2">
              <div class="flex items-center justify-center gap-2.5">
                <h2
                  class="text-center text-[2.5rem] leading-tight tracking-[-0.015em] text-(--color-primary)"
                  style="font-family: var(--font-serif)"
                  data-testid="review-card-word"
                >
                  {currentWord.word}
                </h2>
                {#if speechSupported}
                  <button
                    type="button"
                    class="flex size-9 shrink-0 cursor-pointer items-center justify-center rounded-full border border-(--color-edge) bg-(--color-panel-input) text-(--color-secondary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text)"
                    aria-label={t('dictionary.speakWord')}
                    data-testid="review-card-speak"
                    onclick={() => void speakCurrentWord()}
                  >
                    <Volume2 size={16} strokeWidth={1.8} aria-hidden="true" />
                  </button>
                {/if}
              </div>

              {#if activeMode === 'cloze' && !currentCanCloze}
                <p class="text-xs text-(--color-text-muted)" data-testid="review-cloze-fallback">
                  {t('dictionary.reviewClozeFallback')}
                </p>
              {/if}
            </div>
          {/if}

          <div class="flex flex-col items-center gap-3">
            <div class="flex flex-wrap items-center justify-center gap-2">
              {#if currentHasQuote && !(activeMode === 'cloze' && currentCanCloze) && !showHint}
                <Button
                  variant="secondary"
                  size="sm"
                  class="gap-1.5"
                  data-testid="review-show-hint"
                  onclick={() => (showHint = true)}
                >
                  <Lightbulb size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
                  <span>{t('dictionary.reviewShowHint')}</span>
                </Button>
              {/if}

              {#if currentHasImage && activeMode !== 'reverse' && !showImageHint}
                <Button
                  variant="secondary"
                  size="sm"
                  class="gap-1.5"
                  data-testid="review-show-image-hint"
                  onclick={() => (showImageHint = true)}
                >
                  <ImageIcon size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
                  <span>{t('dictionary.reviewShowImageHint')}</span>
                </Button>
              {/if}
            </div>

            {#if showHint && currentHasQuote}
              <div
                class="w-full rounded-(--radius-md) border border-(--color-edge) bg-(--color-panel-input) p-3.5 text-left"
                data-testid="review-hint"
              >
                <p
                  class="text-base leading-relaxed text-(--color-primary)"
                  style="font-family: var(--font-serif)"
                >
                  {#if activeMode === 'reverse'}
                    &ldquo;{maskWordInQuote(currentQuote, currentWord.word)}&rdquo;
                  {:else}
                    &ldquo;{#each splitQuoteByWord(currentQuote, currentWord.word) as seg, idx (idx)}{#if seg.matched}<mark
                          class="rounded-xs bg-(--color-brand-soft) px-0.5 font-semibold text-(--color-primary) underline decoration-(--color-brand)/40 underline-offset-2"
                          >{seg.text}</mark
                        >{:else}{seg.text}{/if}{/each}&rdquo;
                  {/if}
                </p>
                {#if currentBookTitle}
                  <p
                    class="mt-1.5 truncate text-xs font-medium text-(--color-text-muted)"
                    title={currentBookTitle}
                  >
                    {currentBookTitle}
                  </p>
                {/if}
              </div>
            {/if}

            {#if showImageHint && currentHasImage && activeMode !== 'reverse'}
              <div
                class="flex flex-col items-center gap-1.5 rounded-(--radius-md) border border-(--color-edge) bg-(--color-panel-input) p-3"
                data-testid="review-image-hint"
              >
                <img
                  src={currentImageUrl}
                  alt={currentWord.word}
                  class="max-h-44 w-auto max-w-full rounded-(--radius-sm) object-contain"
                />
                {#if currentImageAttribution}
                  <span class="text-micro text-(--color-text-muted)">{currentImageAttribution}</span
                  >
                {/if}
              </div>
            {/if}

            <Button
              variant="accent"
              size="lg"
              class="mt-1 gap-2"
              data-testid="review-show-answer"
              onclick={() => (isFlipped = true)}
            >
              <Eye size={16} strokeWidth={1.8} class="h-4 w-4" aria-hidden="true" />
              <span>{t('dictionary.reviewShowAnswer')}</span>
              <kbd
                class="ms-1 rounded border border-(--color-brand-on)/30 px-1.5 py-0.5 font-sans text-[11px] font-medium opacity-85"
              >
                Space
              </kbd>
            </Button>
          </div>
        {:else}
          <div class="flex items-center justify-center gap-2.5 pb-1">
            <h2
              class="text-center text-[2.5rem] leading-tight tracking-[-0.015em] text-(--color-primary)"
              style="font-family: var(--font-serif)"
              data-testid="review-card-word"
            >
              {currentWord.word}
            </h2>
            {#if speechSupported}
              <button
                type="button"
                class="flex size-9 shrink-0 cursor-pointer items-center justify-center rounded-full border border-(--color-edge) bg-(--color-panel-input) text-(--color-secondary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text)"
                aria-label={t('dictionary.speakWord')}
                data-testid="review-card-speak"
                onclick={() => void speakCurrentWord()}
              >
                <Volume2 size={16} strokeWidth={1.8} aria-hidden="true" />
              </button>
            {/if}
          </div>

          <div class="flex flex-col gap-4 border-t border-(--color-edge) pt-4">
            {#if currentHasImage}
              <figure class="flex flex-col items-center gap-1.5" data-testid="review-card-image">
                <img
                  src={currentImageUrl}
                  alt={currentWord.word}
                  class="max-h-48 w-auto max-w-full rounded-(--radius-md) border border-(--color-edge) object-contain"
                />
                {#if currentImageAttribution}
                  <figcaption class="text-micro text-(--color-text-muted)">
                    {currentImageAttribution}
                  </figcaption>
                {/if}
              </figure>
            {/if}

            {#if currentDefinition}
              <div class="flex flex-col gap-1">
                <span
                  class="flex items-center gap-1.5 text-xs font-semibold text-(--color-text-muted)"
                >
                  <BookText size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
                  {t('dictionary.description')}
                </span>
                <p
                  class="text-sm leading-relaxed text-(--color-primary)"
                  data-testid="review-card-definition"
                >
                  {currentDefinition}
                </p>
              </div>
            {:else}
              <DictionaryLookupInline
                word={currentWord}
                {t}
                {onDefine}
                {onTranslate}
                {onResolvePair}
                onResolveDefineLang={onResolveSpeechLang}
                {onSearchImages}
                {onApplyPatch}
                prominent={true}
                compact={true}
                promptText={t('dictionary.reviewIncompletePrompt')}
              />
            {/if}

            {#if currentTranslation}
              <div class="flex flex-col gap-1">
                <span
                  class="flex items-center gap-1.5 text-xs font-semibold text-(--color-text-muted)"
                >
                  <Languages size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
                  {t('dictionary.translationLabel')}
                </span>
                <p
                  class="text-sm font-medium text-(--color-primary)"
                  data-testid="review-card-translation"
                >
                  {currentTranslation}
                </p>
              </div>
            {/if}

            {#if currentExample}
              <div class="flex flex-col gap-1">
                <span
                  class="flex items-center gap-1.5 text-xs font-semibold text-(--color-text-muted)"
                >
                  <Quote size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
                  {t('dictionary.personalExample')}
                </span>
                <p
                  class="text-[15px] text-(--color-secondary)"
                  style="font-family: var(--font-serif)"
                  data-testid="review-card-example"
                >
                  {currentExample}
                </p>
              </div>
            {/if}

            {#if currentHasQuote || currentBookTarget}
              <div
                class="flex flex-col gap-2.5 rounded-(--radius-md) border border-(--color-edge) bg-(--color-panel-input) p-3.5"
                data-testid="review-card-source"
              >
                {#if currentHasQuote}
                  <p
                    class="text-sm leading-relaxed text-(--color-secondary)"
                    style="font-family: var(--font-serif)"
                    data-testid="review-card-quote"
                  >
                    &ldquo;{#each splitQuoteByWord(currentQuote, currentWord.word) as seg, idx (idx)}{#if seg.matched}<mark
                          class="rounded-xs bg-(--color-brand-soft) px-0.5 font-semibold text-(--color-primary) underline decoration-(--color-brand)/40 underline-offset-2"
                          >{seg.text}</mark
                        >{:else}{seg.text}{/if}{/each}&rdquo;
                  </p>
                {/if}
                {#if currentBookTitle || (currentBookTarget && onViewBook)}
                  <div
                    class={`flex items-center justify-between gap-3 ${currentHasQuote ? 'border-t border-(--color-edge)/60 pt-2.5' : ''}`}
                  >
                    {#if currentBookTitle}
                      <span
                        class="min-w-0 flex-1 truncate text-xs font-medium text-(--color-text-muted)"
                        title={currentBookTitle}
                      >
                        {currentBookTitle}
                      </span>
                    {/if}
                    {#if currentBookTarget && onViewBook}
                      <button
                        type="button"
                        class="ms-auto inline-flex shrink-0 cursor-pointer items-center gap-1.5 rounded-full border border-(--color-edge) bg-(--color-panel) px-2.5 py-1 text-xs font-semibold text-(--color-secondary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text)"
                        data-testid="review-card-view-book"
                        onclick={() => {
                          if (currentBookTarget) onViewBook(currentBookTarget);
                        }}
                      >
                        <BookOpen size={13} strokeWidth={1.8} aria-hidden="true" />
                        <span>{t('dictionary.viewBook')}</span>
                      </button>
                    {/if}
                  </div>
                {/if}
              </div>
            {/if}

            <div class="grid grid-cols-3 gap-2.5 pt-1" data-testid="review-rating-actions">
              {#each ratingButtons as btn (btn.rating)}
                <button
                  type="button"
                  class={`relative flex cursor-pointer flex-col items-center justify-center gap-0.5 rounded-(--radius-md) border border-(--color-edge) bg-(--color-panel-input) px-3 py-3 text-center text-(--color-primary) transition-colors focus-visible:outline-none focus-visible:ring-2 disabled:cursor-not-allowed disabled:opacity-50 ${
                    btn.rating === 'again'
                      ? 'hover:border-(--color-error)/60 hover:bg-(--color-error)/10 hover:text-(--color-error) focus-visible:ring-(--color-error)'
                      : btn.rating === 'good'
                        ? 'hover:border-(--color-success)/60 hover:bg-(--color-success)/10 hover:text-(--color-success) focus-visible:ring-(--color-success)'
                        : 'hover:border-(--color-accent-blue)/60 hover:bg-(--color-accent-soft) hover:text-(--color-accent-blue) focus-visible:ring-(--color-accent-blue)'
                  }`}
                  data-testid={btn.testId}
                  disabled={isSubmitting}
                  onclick={() => void handleRate(btn.rating)}
                >
                  <kbd
                    class="pointer-events-none absolute top-1.5 right-2 rounded border border-(--color-edge) bg-(--color-panel) px-1 py-0.5 font-sans text-[10px] leading-none font-medium text-(--color-text-muted)"
                  >
                    {btn.key}
                  </kbd>
                  <span class="text-sm font-semibold">{btn.label}</span>
                  <span class="text-micro font-medium text-(--color-text-muted)">
                    {btn.interval}
                  </span>
                </button>
              {/each}
            </div>
          </div>
        {/if}
      </article>

      <p class="text-center text-xs text-(--color-text-muted)">
        {t('dictionary.reviewShortcutsHint')}
      </p>
    </div>
  {/if}
</section>
