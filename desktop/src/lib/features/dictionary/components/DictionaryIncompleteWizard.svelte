<script lang="ts">
  import ArrowLeft from 'lucide-svelte/icons/arrow-left';
  import Check from 'lucide-svelte/icons/check';
  import CheckCircle2 from 'lucide-svelte/icons/check-circle-2';
  import SkipForward from 'lucide-svelte/icons/skip-forward';
  import Sparkles from 'lucide-svelte/icons/sparkles';
  import { headingMarker, panelClass } from '$lib/shared/ui/emberStyles';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import type { DictionaryImageCandidate } from '$lib/shared/ports/DictionaryImageSearchPort';
  import type { DictionaryWordDto } from '$lib/shared/types';
  import { imagePatchFrom, isComplete, type Translator } from '../dictionaryEntry';
  import {
    primaryDefinitionFrom,
    type DefineWordFn,
    type LookupPatch,
    type SearchImagesFn,
    type TranslateWordFn,
  } from '../dictionaryLookup';

  type Props = {
    t: Translator;
    words: readonly DictionaryWordDto[];
    onDefine: DefineWordFn;
    onTranslate: TranslateWordFn;
    onSearchImages: SearchImagesFn;
    onApplyPatch: (id: string, patch: LookupPatch) => Promise<void> | void;
    onClose: () => void;
  };

  let { t, words, onDefine, onTranslate, onSearchImages, onApplyPatch, onClose }: Props = $props();

  function buildWizardQueue(list: readonly DictionaryWordDto[]): DictionaryWordDto[] {
    const missingDef = list.filter((w) => !w.definition || w.definition.trim().length === 0);
    if (missingDef.length > 0) return missingDef;
    return list.filter((w) => !isComplete(w));
  }

  // Snapshot the queue on open so saving a definition doesn't shift indices mid-session.
  // svelte-ignore state_referenced_locally
  const queue = $state<DictionaryWordDto[]>(buildWizardQueue(words));
  let currentIndex = $state(0);
  let updatedCount = $state(0);
  let isSaving = $state(false);
  let saveError = $state<string | null>(null);

  let isLoadingSuggestions = $state(false);
  let suggestedDefinition = $state('');
  let suggestedPartOfSpeech = $state<string | null>(null);
  let includeDefinition = $state(false);

  let suggestedTranslation = $state('');
  let includeTranslation = $state(false);

  let imageCandidates = $state<DictionaryImageCandidate[]>([]);
  let selectedImageUrl = $state<string | null>(null);
  let lastFetchedId = $state<string | null>(null);

  const total = $derived(queue.length);
  const isDone = $derived(currentIndex >= total);
  const activeWord = $derived(isDone ? null : (queue[currentIndex] ?? null));
  const progressPct = $derived(total > 0 ? Math.round((currentIndex / total) * 100) : 100);

  async function fetchSuggestions(word: DictionaryWordDto): Promise<void> {
    const targetId = word.id;
    isLoadingSuggestions = true;
    saveError = null;
    suggestedDefinition = word.definition?.trim() ?? '';
    suggestedPartOfSpeech = word.partOfSpeech?.trim() || null;
    includeDefinition = false;
    suggestedTranslation = word.translation?.trim() ?? '';
    includeTranslation = false;
    imageCandidates = [];
    selectedImageUrl = null;

    const [defOutcome, transOutcome, imgOutcome] = await Promise.allSettled([
      onDefine(word),
      onTranslate(word),
      onSearchImages(word),
    ]);

    if (activeWord?.id !== targetId) return;

    if (defOutcome.status === 'fulfilled' && !defOutcome.value.offline) {
      const primary = primaryDefinitionFrom(defOutcome.value);
      if (primary) {
        suggestedDefinition = primary.definition;
        suggestedPartOfSpeech = primary.partOfSpeech;
        includeDefinition = true;
      }
    }

    if (transOutcome.status === 'fulfilled' && transOutcome.value.status === 'ok') {
      suggestedTranslation = transOutcome.value.text;
      includeTranslation = !word.translation?.trim();
    }

    if (imgOutcome.status === 'fulfilled') {
      imageCandidates = imgOutcome.value.slice(0, 6);
    }

    isLoadingSuggestions = false;
  }

  $effect(() => {
    if (!activeWord) return;
    if (lastFetchedId === activeWord.id) return;
    lastFetchedId = activeWord.id;
    void fetchSuggestions(activeWord);
  });

  function toggleImage(candidate: DictionaryImageCandidate): void {
    selectedImageUrl = selectedImageUrl === candidate.url ? null : candidate.url;
  }

  async function handleSaveAndNext(): Promise<void> {
    if (!activeWord || isSaving) return;
    const patch: LookupPatch = {};
    if (includeDefinition && suggestedDefinition.trim()) {
      patch.definition = suggestedDefinition.trim();
      if (suggestedPartOfSpeech && !activeWord.partOfSpeech?.trim()) {
        patch.partOfSpeech = suggestedPartOfSpeech;
      }
    }
    if (includeTranslation && suggestedTranslation.trim()) {
      patch.translation = suggestedTranslation.trim();
    }
    if (selectedImageUrl) {
      const candidate = imageCandidates.find((c) => c.url === selectedImageUrl);
      const imgPatch = imagePatchFrom(selectedImageUrl, candidate?.attribution ?? null);
      patch.imageUrl = imgPatch.imageUrl;
      patch.imageAttribution = imgPatch.imageAttribution;
    }

    if (Object.keys(patch).length > 0) {
      isSaving = true;
      saveError = null;
      try {
        await onApplyPatch(activeWord.id, patch);
        updatedCount += 1;
      } catch (e) {
        saveError = e instanceof Error ? e.message : t('errors.commandFailure');
        isSaving = false;
        return;
      } finally {
        isSaving = false;
      }
    }

    currentIndex += 1;
  }

  function handleSkip(): void {
    if (isSaving) return;
    currentIndex += 1;
  }
</script>

<section class="flex w-full flex-col gap-5" data-testid="dictionary-incomplete-wizard">
  <header class="flex flex-wrap items-center justify-between gap-4">
    <div class="flex min-w-0 items-center gap-3">
      <Button
        variant="secondary"
        size="sm"
        class="gap-1.5"
        data-testid="wizard-finish"
        onclick={onClose}
      >
        <ArrowLeft size={15} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
        <span>{t('dictionary.wizardFinish')}</span>
      </Button>
      <div class="h-6 {headingMarker}" aria-hidden="true"></div>
      <h1 class="truncate text-xl font-bold tracking-[-0.02em] text-(--color-primary)">
        {t('dictionary.wizardTitle')}
      </h1>
    </div>

    {#if !isDone && total > 0}
      <div class="flex items-center gap-3" data-testid="wizard-progress">
        <span class="text-xs font-semibold tabular-nums text-(--color-text-muted)">
          {t('dictionary.wizardProgress', { current: currentIndex + 1, total })}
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
  </header>

  {#if saveError}
    <p
      class="rounded-(--radius-md) border border-(--color-error)/40 bg-(--color-error-soft) px-4 py-2.5 text-sm text-(--color-primary)"
      role="alert"
      data-testid="wizard-error"
    >
      {saveError}
    </p>
  {/if}

  {#if isDone}
    <div
      class="mx-auto flex w-full max-w-xl flex-col items-center gap-5 {panelClass} p-8 text-center"
      data-testid="wizard-done"
    >
      <div
        class="flex size-14 items-center justify-center rounded-full bg-(--color-accent-fill) text-(--color-brand-text)"
      >
        <CheckCircle2 size={28} strokeWidth={1.8} aria-hidden="true" />
      </div>
      <div class="flex flex-col gap-1">
        <h2 class="text-2xl font-bold text-(--color-primary)">
          {t('dictionary.wizardDoneTitle')}
        </h2>
        <p class="text-sm text-(--color-text-muted)">
          {t('dictionary.wizardDoneDescription', { updated: updatedCount, total })}
        </p>
      </div>
      <Button variant="accent" data-testid="wizard-done-close" onclick={onClose}>
        {t('dictionary.reviewBackToDictionary')}
      </Button>
    </div>
  {:else if activeWord}
    <div class="mx-auto flex w-full max-w-2xl flex-col gap-5 {panelClass} p-6">
      <div class="flex flex-col gap-1.5 border-b border-(--color-panel-border) pb-4">
        <div class="flex items-center gap-2">
          <Sparkles
            size={16}
            strokeWidth={1.8}
            class="text-(--color-brand-text)"
            aria-hidden="true"
          />
          <h2
            class="text-3xl leading-tight text-(--color-primary)"
            style="font-family: var(--font-serif)"
            data-testid="wizard-word"
          >
            {activeWord.word}
          </h2>
        </div>
        {#if activeWord.quote?.trim()}
          <p class="text-sm italic text-(--color-text-muted)">
            &ldquo;{activeWord.quote.trim()}&rdquo;
          </p>
        {/if}
      </div>

      {#if isLoadingSuggestions}
        <p class="text-sm text-(--color-text-muted)" role="status" data-testid="wizard-loading">
          {t('dictionary.lookupLoading')}
        </p>
      {:else}
        <div class="flex flex-col gap-4">
          <div class="flex flex-col gap-2">
            <label
              class="inline-flex cursor-pointer items-center gap-2 text-xs font-semibold text-(--color-brand-text)"
            >
              <input
                type="checkbox"
                class="accent-(--color-brand)"
                data-testid="wizard-include-definition"
                bind:checked={includeDefinition}
              />
              <span>{t('dictionary.wizardIncludeDefinition')}</span>
            </label>
            <textarea
              rows="2"
              class="resize-y rounded-(--radius-md) border border-(--color-panel-border) bg-(--color-panel-input) px-3 py-2 text-sm text-(--color-primary) focus:border-(--color-brand)/60 focus:outline-none"
              data-testid="wizard-definition-input"
              bind:value={suggestedDefinition}
              oninput={() => {
                if (suggestedDefinition.trim()) includeDefinition = true;
              }}></textarea>
          </div>

          <div class="flex flex-col gap-2">
            <label
              class="inline-flex cursor-pointer items-center gap-2 text-xs font-semibold text-(--color-brand-text)"
            >
              <input
                type="checkbox"
                class="accent-(--color-brand)"
                data-testid="wizard-include-translation"
                bind:checked={includeTranslation}
              />
              <span>{t('dictionary.wizardIncludeTranslation')}</span>
            </label>
            <input
              type="text"
              class="rounded-(--radius-md) border border-(--color-panel-border) bg-(--color-panel-input) px-3 py-2 text-sm text-(--color-primary) focus:border-(--color-brand)/60 focus:outline-none"
              data-testid="wizard-translation-input"
              bind:value={suggestedTranslation}
              oninput={() => {
                if (suggestedTranslation.trim()) includeTranslation = true;
              }}
            />
          </div>

          {#if imageCandidates.length > 0}
            <div class="flex flex-col gap-2">
              <span class="text-xs font-semibold text-(--color-brand-text)">
                {t('dictionary.wizardSelectImage')}
              </span>
              <div class="grid grid-cols-2 gap-2 sm:grid-cols-3" data-testid="wizard-image-grid">
                {#each imageCandidates as candidate, idx (`${idx}-${candidate.url}`)}
                  {@const selected = selectedImageUrl === candidate.url}
                  <button
                    type="button"
                    class={`flex cursor-pointer flex-col overflow-hidden rounded-(--radius-sm) border text-left transition-colors ${
                      selected
                        ? 'border-(--color-brand) ring-2 ring-(--color-brand)/50'
                        : 'border-(--color-panel-border) hover:border-(--color-brand)/60'
                    }`}
                    aria-pressed={selected}
                    data-testid="wizard-image-option"
                    onclick={() => toggleImage(candidate)}
                  >
                    <img
                      src={candidate.thumbnailUrl || candidate.url}
                      alt={candidate.title || activeWord.word}
                      class="h-24 w-full object-cover"
                      loading="lazy"
                    />
                    {#if candidate.attribution}
                      <span class="truncate px-1.5 py-1 text-[10px] text-(--color-text-muted)">
                        {candidate.attribution}
                      </span>
                    {/if}
                  </button>
                {/each}
              </div>
            </div>
          {/if}
        </div>
      {/if}

      <div
        class="flex flex-wrap items-center justify-end gap-2 border-t border-(--color-panel-border) pt-4"
      >
        <Button
          variant="secondary"
          class="gap-1.5"
          data-testid="wizard-skip"
          disabled={isSaving}
          onclick={handleSkip}
        >
          <SkipForward size={15} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
          <span>{t('dictionary.wizardSkip')}</span>
        </Button>

        <Button
          variant="accent"
          class="gap-1.5"
          data-testid="wizard-save-next"
          disabled={isSaving || isLoadingSuggestions}
          onclick={() => void handleSaveAndNext()}
        >
          <Check size={15} strokeWidth={2} class="h-3.5 w-3.5" aria-hidden="true" />
          <span>{t('dictionary.wizardSaveNext')}</span>
        </Button>
      </div>
    </div>
  {/if}
</section>
