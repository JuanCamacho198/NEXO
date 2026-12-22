<script lang="ts">
  import BookSearch from 'lucide-svelte/icons/book-search';
  import Check from 'lucide-svelte/icons/check';
  import ImageIcon from 'lucide-svelte/icons/image';
  import Languages from 'lucide-svelte/icons/languages';
  import Sparkles from 'lucide-svelte/icons/sparkles';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import X from 'lucide-svelte/icons/x';
  import type { DictionaryImageCandidate } from '$lib/shared/ports/DictionaryImageSearchPort';
  import type { DefinitionResult } from '$lib/shared/ports/DictionaryLookupPort';
  import type { DictionaryWordDto } from '$lib/shared/types';
  import { hasImage, imagePatchFrom, type Translator } from '../dictionaryEntry';
  import {
    formatAttribution,
    primaryDefinitionFrom,
    SUPPORTED_TRANSLATE_LANGS,
    type DefineWordFn,
    type LookupPatch,
    type ResolveSpeechLangFn,
    type ResolveTranslatePairFn,
    type SearchImagesFn,
    type TranslateLookupResult,
    type TranslateWordFn,
  } from '../dictionaryLookup';

  type Props = {
    word: DictionaryWordDto;
    t: Translator;
    onDefine?: DefineWordFn;
    onTranslate?: TranslateWordFn;
    onResolvePair?: ResolveTranslatePairFn;
    onResolveDefineLang?: ResolveSpeechLangFn;
    onSearchImages?: SearchImagesFn;
    onApplyPatch?: (id: string, patch: LookupPatch) => Promise<void> | void;
    /** Renders inside an incomplete-entry callout when the word has no definition. */
    prominent?: boolean;
    /** Optional override for the callout prompt copy (e.g. review card back). */
    promptText?: string;
    compact?: boolean;
  };

  let {
    word,
    t,
    onDefine,
    onTranslate,
    onResolvePair,
    onResolveDefineLang,
    onSearchImages,
    onApplyPatch,
    prominent = false,
    promptText,
    compact = false,
  }: Props = $props();

  let defineLoading = $state(false);
  let defineResult = $state<DefinitionResult | null>(null);
  let defineError = $state<string | null>(null);
  let defineLang = $state<string>('es');
  let savingDefine = $state(false);

  let translateOpen = $state(false);
  let translateLoading = $state(false);
  let translateResult = $state<TranslateLookupResult | null>(null);
  let sourceLang = $state('en');
  let targetLang = $state('es');
  let savingTranslate = $state(false);

  let imageOpen = $state(false);
  let imageLoading = $state(false);
  let imageCandidates = $state<DictionaryImageCandidate[]>([]);
  let imageError = $state<string | null>(null);
  let customImageUrl = $state('');
  let savingImage = $state(false);

  let lastWordId = $state<string | null>(null);

  $effect(() => {
    const id = word.id;
    if (lastWordId !== id) {
      lastWordId = id;
      defineLoading = false;
      defineResult = null;
      defineError = null;
      defineLang = 'es';
      savingDefine = false;
      translateOpen = false;
      translateLoading = false;
      translateResult = null;
      savingTranslate = false;
      imageOpen = false;
      imageLoading = false;
      imageCandidates = [];
      imageError = null;
      customImageUrl = '';
      savingImage = false;
    }
  });

  const wordHasImage = $derived(hasImage(word));
  const defineOpen = $derived(defineLoading || defineResult != null || defineError != null);
  const hasOpenPanel = $derived(defineOpen || translateOpen || imageOpen);
  const parsedAttribution = $derived(
    defineResult?.attribution ? formatAttribution(defineResult.attribution) : null,
  );

  function dismissActivePanel(): void {
    defineResult = null;
    defineError = null;
    translateOpen = false;
    translateResult = null;
    imageOpen = false;
    imageError = null;
  }

  const primaryDefinition = $derived(defineResult ? primaryDefinitionFrom(defineResult) : null);
  const matchedDifferentLemma = $derived(
    defineResult != null &&
      defineResult.definitions.length > 0 &&
      defineResult.word.trim().length > 0 &&
      defineResult.word.trim().toLowerCase() !== word.word.trim().toLowerCase(),
  );

  const langOptions = $derived.by(() => {
    const set = new Set<string>(SUPPORTED_TRANSLATE_LANGS);
    if (sourceLang) set.add(sourceLang);
    if (targetLang) set.add(targetLang);
    if (defineLang) set.add(defineLang);
    return [...set];
  });

  async function runDefine(langOverride?: string): Promise<void> {
    if (!onDefine || defineLoading) return;
    const currentId = word.id;
    translateOpen = false;
    translateResult = null;
    imageOpen = false;
    imageError = null;
    defineLoading = true;
    defineError = null;
    defineResult = null;
    try {
      if (langOverride) {
        defineLang = langOverride;
      } else if (onResolveDefineLang) {
        const resolved = await onResolveDefineLang(word).catch(() => null);
        if (word.id !== currentId) return;
        if (resolved) defineLang = resolved;
      } else if (onResolvePair) {
        const pair = await onResolvePair(word).catch(() => null);
        if (word.id !== currentId) return;
        if (pair?.sourceLang) defineLang = pair.sourceLang;
      }
      const result = await onDefine(word, langOverride);
      if (word.id !== currentId) return;
      defineResult = result;
    } catch {
      if (word.id !== currentId) return;
      defineError = t('dictionary.lookupError');
    } finally {
      if (word.id === currentId) {
        defineLoading = false;
      }
    }
  }

  function handleDefineLangChange(nextLang: string): void {
    void runDefine(nextLang);
  }

  async function runTranslate(overridePair?: {
    sourceLang: string;
    targetLang: string;
  }): Promise<void> {
    if (!onTranslate || translateLoading) return;
    const currentId = word.id;
    defineResult = null;
    defineError = null;
    imageOpen = false;
    imageError = null;
    translateOpen = true;
    translateLoading = true;
    translateResult = null;
    try {
      let pair = overridePair;
      if (!pair) {
        pair = onResolvePair ? await onResolvePair(word) : { sourceLang, targetLang };
        if (word.id !== currentId) return;
        sourceLang = pair.sourceLang;
        targetLang = pair.targetLang;
      }
      const result = await onTranslate(word, pair);
      if (word.id !== currentId) return;
      translateResult = result;
    } catch {
      if (word.id !== currentId) return;
      translateResult = { status: 'error' };
    } finally {
      if (word.id === currentId) {
        translateLoading = false;
      }
    }
  }

  async function handleSaveDefinition(): Promise<void> {
    if (!primaryDefinition || !onApplyPatch || savingDefine) return;
    savingDefine = true;
    try {
      const patch: LookupPatch = {
        definition: primaryDefinition.definition,
      };
      if (primaryDefinition.partOfSpeech && !word.partOfSpeech?.trim()) {
        patch.partOfSpeech = primaryDefinition.partOfSpeech;
      }
      await onApplyPatch(word.id, patch);
      defineResult = null;
      defineError = null;
    } finally {
      savingDefine = false;
    }
  }

  async function handleSaveTranslation(): Promise<void> {
    if (!translateResult || translateResult.status !== 'ok' || !onApplyPatch || savingTranslate) {
      return;
    }
    savingTranslate = true;
    try {
      await onApplyPatch(word.id, { translation: translateResult.text });
      translateOpen = false;
      translateResult = null;
    } finally {
      savingTranslate = false;
    }
  }

  function handleSourceChange(nextSource: string): void {
    sourceLang = nextSource;
    void runTranslate({ sourceLang: nextSource, targetLang });
  }

  function handleTargetChange(nextTarget: string): void {
    targetLang = nextTarget;
    void runTranslate({ sourceLang, targetLang: nextTarget });
  }

  async function runImageSearch(): Promise<void> {
    if (!onSearchImages || imageLoading) return;
    const currentId = word.id;
    defineResult = null;
    defineError = null;
    translateOpen = false;
    translateResult = null;
    imageOpen = true;
    imageLoading = true;
    imageError = null;
    imageCandidates = [];
    try {
      const results = await onSearchImages(word);
      if (word.id !== currentId) return;
      imageCandidates = results.slice(0, 6);
    } catch {
      if (word.id !== currentId) return;
      imageError = t('dictionary.lookupImageError');
    } finally {
      if (word.id === currentId) {
        imageLoading = false;
      }
    }
  }

  async function handleSelectImage(candidate: DictionaryImageCandidate): Promise<void> {
    if (!onApplyPatch || savingImage) return;
    savingImage = true;
    try {
      await onApplyPatch(word.id, imagePatchFrom(candidate.url, candidate.attribution));
      imageOpen = false;
    } finally {
      savingImage = false;
    }
  }

  async function handleSaveCustomImageUrl(): Promise<void> {
    const trimmed = customImageUrl.trim();
    if (!trimmed || !onApplyPatch || savingImage) return;
    savingImage = true;
    try {
      await onApplyPatch(word.id, imagePatchFrom(trimmed, null));
      customImageUrl = '';
      imageOpen = false;
    } finally {
      savingImage = false;
    }
  }

  async function handleRemoveImage(): Promise<void> {
    if (!onApplyPatch || savingImage) return;
    savingImage = true;
    try {
      await onApplyPatch(word.id, imagePatchFrom(null, null));
      imageOpen = false;
    } finally {
      savingImage = false;
    }
  }
</script>

{#if onDefine || onTranslate || onSearchImages}
  <div
    class={prominent || hasOpenPanel
      ? `flex flex-col gap-3 rounded-(--radius-md) border border-(--color-edge) bg-(--color-panel-input) ${compact ? 'p-3.5' : 'p-4'}`
      : 'flex flex-col gap-3'}
    data-testid={prominent ? 'dictionary-incomplete-callout' : 'dictionary-lookup-bar'}
  >
    {#if prominent && !hasOpenPanel}
      <div class="flex flex-col gap-0.5">
        <span class="flex items-center gap-1.5 text-xs font-semibold text-(--color-secondary)">
          <Sparkles
            size={14}
            strokeWidth={1.8}
            class="h-3.5 w-3.5 shrink-0 text-(--color-text-muted)"
            aria-hidden="true"
          />
          {promptText ?? t('dictionary.incompleteCalloutTitle')}
        </span>
        {#if !promptText}
          <p class="text-xs text-(--color-text-muted)">
            {t('dictionary.incompleteCalloutDescription')}
          </p>
        {/if}
      </div>
    {/if}

    <div
      class={hasOpenPanel
        ? 'flex items-center justify-between gap-2'
        : 'flex flex-wrap items-center gap-2'}
      data-testid="dictionary-lookup-actions"
    >
      <div
        class={hasOpenPanel
          ? 'inline-flex flex-wrap items-center gap-1 rounded-full border border-(--color-edge) bg-(--color-panel) p-0.5'
          : 'flex flex-wrap items-center gap-2'}
      >
        {#if onDefine}
          <button
            type="button"
            class={hasOpenPanel
              ? `inline-flex cursor-pointer items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-semibold transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-50 ${
                  defineOpen
                    ? 'bg-(--color-brand-soft) text-(--color-brand-text)'
                    : 'text-(--color-secondary) hover:text-(--color-primary)'
                }`
              : 'inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--color-edge) bg-(--color-panel) px-3 py-1.5 text-xs font-semibold text-(--color-primary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-50'}
            data-testid="dictionary-lookup-define"
            disabled={defineLoading}
            onclick={() => void runDefine()}
          >
            <BookSearch size={13} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
            <span>
              {defineLoading ? t('dictionary.lookupLoading') : t('dictionary.lookupDefine')}
            </span>
          </button>
        {/if}

        {#if onTranslate}
          <button
            type="button"
            class={hasOpenPanel
              ? `inline-flex cursor-pointer items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-semibold transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-50 ${
                  translateOpen
                    ? 'bg-(--color-brand-soft) text-(--color-brand-text)'
                    : 'text-(--color-secondary) hover:text-(--color-primary)'
                }`
              : 'inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--color-edge) bg-(--color-panel) px-3 py-1.5 text-xs font-semibold text-(--color-primary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-50'}
            data-testid="dictionary-lookup-translate"
            disabled={translateLoading}
            onclick={() => void runTranslate()}
          >
            <Languages size={13} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
            <span>
              {translateLoading
                ? t('dictionary.lookupTranslating')
                : t('dictionary.lookupTranslate')}
            </span>
          </button>
        {/if}

        {#if onSearchImages}
          <button
            type="button"
            class={hasOpenPanel
              ? `inline-flex cursor-pointer items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-semibold transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-50 ${
                  imageOpen
                    ? 'bg-(--color-brand-soft) text-(--color-brand-text)'
                    : 'text-(--color-secondary) hover:text-(--color-primary)'
                }`
              : 'inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--color-edge) bg-(--color-panel) px-3 py-1.5 text-xs font-semibold text-(--color-primary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-50'}
            data-testid="dictionary-lookup-image"
            disabled={imageLoading}
            onclick={() => void runImageSearch()}
          >
            <ImageIcon size={13} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
            <span>
              {imageLoading ? t('dictionary.lookupImageLoading') : t('dictionary.lookupImage')}
            </span>
          </button>
        {/if}
      </div>

      {#if hasOpenPanel}
        <button
          type="button"
          class="flex size-6 shrink-0 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--color-surface-hover) hover:text-(--color-primary)"
          aria-label={t('dictionary.lookupDismiss')}
          onclick={dismissActivePanel}
        >
          <X size={14} strokeWidth={1.8} aria-hidden="true" />
        </button>
      {/if}
    </div>

    {#if defineOpen}
      <div
        class="flex flex-col gap-2.5 border-t border-(--color-edge)/70 pt-3 text-sm"
        data-testid="dictionary-define-preview"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex items-center gap-2">
            <span class="text-xs font-semibold text-(--color-text-muted)">
              {t('dictionary.description')}
            </span>
            <select
              aria-label={t('dictionary.lookupDefineLang')}
              data-testid="dictionary-define-lang"
              class="rounded-full border border-(--color-edge) bg-(--color-panel) px-2 py-0.5 text-micro font-semibold uppercase text-(--color-primary) focus:border-(--color-brand)/60 focus:outline-none"
              value={defineLang}
              onchange={(event) => handleDefineLangChange(event.currentTarget.value)}
            >
              {#each langOptions as code (code)}
                <option value={code}>{code.toUpperCase()}</option>
              {/each}
            </select>
          </div>
        </div>

        {#if defineLoading}
          <p class="text-xs text-(--color-text-muted)" role="status">
            {t('dictionary.lookupLoading')}
          </p>
        {:else if defineError}
          <p class="text-xs text-(--color-error)" role="alert">{defineError}</p>
        {:else if defineResult?.offline}
          <p class="text-xs text-(--color-warning)" role="status">
            {t('dictionary.lookupOffline')}
          </p>
        {:else if !defineResult || defineResult.definitions.length === 0}
          <p class="text-xs text-(--color-text-muted)" role="status">
            {t('dictionary.lookupNoDefinition')}
          </p>
        {:else}
          {#if matchedDifferentLemma}
            <p
              class="text-xs italic text-(--color-text-muted)"
              data-testid="dictionary-define-lemma-notice"
            >
              {t('dictionary.lookupLemmaNotice', { lemma: defineResult.word })}
            </p>
          {/if}

          {#if defineResult.source === 'translated'}
            <span
              class="inline-flex w-fit items-center rounded-full bg-(--color-surface-hover) px-2 py-0.5 text-micro font-medium text-(--color-secondary)"
              data-testid="dictionary-define-translated-notice"
            >
              {t('dictionary.lookupTranslatedNotice')}
            </span>
          {/if}

          <ul class="m-0 flex list-none flex-col gap-2 p-0">
            {#each defineResult.definitions.slice(0, 3) as item, idx (`${idx}-${item.text}`)}
              <li class="flex flex-col gap-1">
                {#if item.partOfSpeech}
                  <span
                    class="inline-flex w-fit items-center rounded-full bg-(--color-surface-hover) px-2 py-0.5 text-[11px] font-medium text-(--color-secondary)"
                  >
                    {item.partOfSpeech}
                  </span>
                {/if}
                <span class="text-sm leading-relaxed text-(--color-primary)">{item.text}</span>
              </li>
            {/each}
          </ul>

          {#if parsedAttribution || (onApplyPatch && primaryDefinition)}
            <div class="flex flex-wrap items-center justify-between gap-2 pt-1">
              {#if parsedAttribution}
                <p
                  class="text-micro text-(--color-text-muted)"
                  data-testid="dictionary-define-attribution"
                >
                  {#if parsedAttribution.url}
                    <a
                      href={parsedAttribution.url}
                      target="_blank"
                      rel="noopener noreferrer"
                      class="transition-colors hover:text-(--color-secondary) hover:underline"
                    >
                      {parsedAttribution.label}
                    </a>
                  {:else}
                    {parsedAttribution.label}
                  {/if}
                </p>
              {/if}

              {#if onApplyPatch && primaryDefinition}
                <button
                  type="button"
                  class="ms-auto inline-flex cursor-pointer items-center gap-1.5 rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) px-3.5 py-1.5 text-xs font-semibold text-(--color-brand-on) transition-[filter] hover:brightness-110 disabled:opacity-50"
                  data-testid="dictionary-define-save"
                  disabled={savingDefine}
                  onclick={() => void handleSaveDefinition()}
                >
                  <Check size={14} strokeWidth={2} aria-hidden="true" />
                  <span>{t('dictionary.lookupSaveDefinition')}</span>
                </button>
              {/if}
            </div>
          {/if}
        {/if}
      </div>
    {/if}

    {#if translateOpen}
      <div
        class="flex flex-col gap-2.5 border-t border-(--color-edge)/70 pt-3 text-sm"
        data-testid="dictionary-translate-preview"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex items-center gap-1.5">
            <select
              aria-label={t('dictionary.lookupSourceLang')}
              data-testid="dictionary-translate-source-lang"
              class="rounded-full border border-(--color-edge) bg-(--color-panel) px-2.5 py-1 text-xs font-semibold uppercase text-(--color-primary) focus:border-(--color-brand)/60 focus:outline-none"
              value={sourceLang}
              onchange={(event) => handleSourceChange(event.currentTarget.value)}
            >
              {#each langOptions as code (code)}
                <option value={code}>{code.toUpperCase()}</option>
              {/each}
            </select>
            <span class="text-xs text-(--color-text-muted)" aria-hidden="true">&rarr;</span>
            <select
              aria-label={t('dictionary.lookupTargetLang')}
              data-testid="dictionary-translate-target-lang"
              class="rounded-full border border-(--color-edge) bg-(--color-panel) px-2.5 py-1 text-xs font-semibold uppercase text-(--color-primary) focus:border-(--color-brand)/60 focus:outline-none"
              value={targetLang}
              onchange={(event) => handleTargetChange(event.currentTarget.value)}
            >
              {#each langOptions as code (code)}
                <option value={code}>{code.toUpperCase()}</option>
              {/each}
            </select>
          </div>
        </div>

        {#if translateLoading}
          <p class="text-xs text-(--color-text-muted)" role="status">
            {t('dictionary.lookupTranslating')}
          </p>
        {:else if translateResult?.status === 'offline'}
          <p class="text-xs text-(--color-warning)" role="status">
            {t('dictionary.lookupOffline')}
          </p>
        {:else if translateResult?.status === 'error'}
          <p class="text-xs text-(--color-error)" role="alert">
            {t('dictionary.lookupError')}
          </p>
        {:else if translateResult?.status === 'empty'}
          <p class="text-xs text-(--color-text-muted)" role="status">
            {t('dictionary.lookupNoTranslation')}
          </p>
        {:else if translateResult?.status === 'ok'}
          <p
            class="text-sm font-medium text-(--color-primary)"
            data-testid="dictionary-translate-text"
          >
            {translateResult.text}
          </p>

          {#if onApplyPatch}
            <div class="flex items-center justify-end gap-2 pt-1">
              <button
                type="button"
                class="inline-flex cursor-pointer items-center gap-1.5 rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) px-3.5 py-1.5 text-xs font-semibold text-(--color-brand-on) transition-[filter] hover:brightness-110 disabled:opacity-50"
                data-testid="dictionary-translate-save"
                disabled={savingTranslate}
                onclick={() => void handleSaveTranslation()}
              >
                <Check size={14} strokeWidth={2} aria-hidden="true" />
                <span>{t('dictionary.lookupSaveTranslation')}</span>
              </button>
            </div>
          {/if}
        {/if}
      </div>
    {/if}

    {#if imageOpen}
      <div
        class="flex flex-col gap-3 border-t border-(--color-edge)/70 pt-3 text-sm"
        data-testid="dictionary-image-picker"
      >
        <div class="flex items-center justify-between gap-2">
          <span class="text-xs font-semibold text-(--color-text-muted)">
            {t('dictionary.imageLabel')}
          </span>
          {#if wordHasImage && onApplyPatch}
            <button
              type="button"
              class="inline-flex cursor-pointer items-center gap-1 rounded-full border border-(--color-error)/40 px-2.5 py-1 text-micro font-semibold text-(--color-error) hover:bg-(--color-error)/10 disabled:opacity-50"
              data-testid="dictionary-image-remove"
              disabled={savingImage}
              onclick={() => void handleRemoveImage()}
            >
              <Trash2 size={12} strokeWidth={1.8} aria-hidden="true" />
              <span>{t('dictionary.imageRemove')}</span>
            </button>
          {/if}
        </div>

        {#if imageLoading}
          <p class="text-xs text-(--color-text-muted)" role="status">
            {t('dictionary.lookupImageLoading')}
          </p>
        {:else if imageError}
          <p class="text-xs text-(--color-error)" role="alert">{imageError}</p>
        {:else if imageCandidates.length === 0}
          <p class="text-xs text-(--color-text-muted)" role="status">
            {t('dictionary.lookupImageEmpty')}
          </p>
        {:else}
          <div class="grid grid-cols-2 gap-2 sm:grid-cols-3" data-testid="dictionary-image-grid">
            {#each imageCandidates as candidate, idx (`${idx}-${candidate.url}`)}
              <button
                type="button"
                class="group flex cursor-pointer flex-col overflow-hidden rounded-(--radius-sm) border border-(--color-edge) bg-(--color-panel) text-left transition-colors hover:border-(--color-brand) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:opacity-50"
                data-testid="dictionary-image-option"
                title={candidate.attribution || candidate.title}
                disabled={savingImage}
                onclick={() => void handleSelectImage(candidate)}
              >
                <img
                  src={candidate.thumbnailUrl || candidate.url}
                  alt={candidate.title || word.word}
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
        {/if}

        {#if onApplyPatch}
          <div class="flex items-center gap-2 border-t border-(--color-edge)/70 pt-2.5">
            <input
              type="url"
              class="min-w-0 flex-1 rounded-full border border-(--color-edge) bg-(--color-panel) px-3 py-1.5 text-xs text-(--color-primary) placeholder:text-(--color-text-muted) focus:border-(--color-brand)/60 focus:outline-none"
              placeholder={t('dictionary.imageUrlPlaceholder')}
              data-testid="dictionary-image-url-input"
              bind:value={customImageUrl}
              disabled={savingImage}
            />
            <button
              type="button"
              class="inline-flex shrink-0 cursor-pointer items-center gap-1 rounded-full border border-(--color-edge) bg-(--color-panel) px-3 py-1.5 text-xs font-semibold text-(--color-primary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) disabled:cursor-not-allowed disabled:opacity-50"
              data-testid="dictionary-image-url-save"
              disabled={!customImageUrl.trim() || savingImage}
              onclick={() => void handleSaveCustomImageUrl()}
            >
              <Check size={12} strokeWidth={2} aria-hidden="true" />
              <span>{t('dictionary.imageUrlSave')}</span>
            </button>
          </div>
        {/if}
      </div>
    {/if}
  </div>
{/if}
