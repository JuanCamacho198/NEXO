<script lang="ts">
  import { onDestroy } from 'svelte';
  import { panelClass } from '$lib/shared/ui/emberStyles';
  import type { DictionaryWordDto } from '$lib/shared/types';
  import EmptyState from '$lib/shared/ui/feedback/EmptyState.svelte';
  import BookOpen from 'lucide-svelte/icons/book-open';
  import BookText from 'lucide-svelte/icons/book-text';
  import Info from 'lucide-svelte/icons/info';
  import Languages from 'lucide-svelte/icons/languages';
  import Quote from 'lucide-svelte/icons/quote';
  import SquarePen from 'lucide-svelte/icons/square-pen';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import Volume2 from 'lucide-svelte/icons/volume-2';
  import DictionaryEditForm from './DictionaryEditForm.svelte';
  import DictionaryLookupInline from './DictionaryLookupInline.svelte';
  import {
    bookInitials,
    bookReferenceLine,
    EMPTY_USER_FIELD_DRAFT,
    formatPhonetic,
    hasAnyDetail,
    hasBookReference,
    hasImage,
    hasQuote,
    imagePatchFrom,
    type Translator,
    type UserFieldDraft,
  } from '../dictionaryEntry';
  import { resolveBookTarget, type DictionaryBookTarget } from '../dictionaryBookNavigation';
  import { isSpeechSupported, speakWord, stopSpeaking } from '../dictionarySpeech';
  import { splitQuoteByWord } from '../dictionarySrs';
  import type {
    DefineWordFn,
    LookupPatch,
    ResolveSpeechLangFn,
    ResolveTranslatePairFn,
    SearchImagesFn,
    TranslateWordFn,
  } from '../dictionaryLookup';

  type Props = {
    /** The selected entry, or null when the list has no selection. */
    word: DictionaryWordDto | null;
    t: Translator;
    /** True while the entry is being edited; the user fields become controls. */
    editing?: boolean;
    draft?: UserFieldDraft;
    onChangeDraft?: (next: UserFieldDraft) => void;
    /** Opens the entry's source book at the captured passage, when it has one. */
    onViewBook?: (target: DictionaryBookTarget) => void;
    onEdit?: (id: string) => void;
    onDelete?: (id: string) => void;
    onSave?: () => void;
    onCancelEdit?: () => void;
    onDefine?: DefineWordFn;
    onTranslate?: TranslateWordFn;
    onResolvePair?: ResolveTranslatePairFn;
    onSearchImages?: SearchImagesFn;
    onResolveSpeechLang?: ResolveSpeechLangFn;
    onApplyLookupPatch?: (id: string, patch: LookupPatch) => Promise<void> | void;
  };

  let {
    word,
    t,
    editing = false,
    draft = EMPTY_USER_FIELD_DRAFT,
    onChangeDraft,
    onViewBook,
    onEdit,
    onDelete,
    onSave,
    onCancelEdit,
    onDefine,
    onTranslate,
    onResolvePair,
    onSearchImages,
    onResolveSpeechLang,
    onApplyLookupPatch,
  }: Props = $props();

  const speechSupported = $derived(isSpeechSupported());

  async function handleSpeak(): Promise<void> {
    if (!word) return;
    const lang = onResolveSpeechLang ? await onResolveSpeechLang(word).catch(() => null) : null;
    speakWord(word.word, lang);
  }

  onDestroy(() => {
    stopSpeaking();
  });

  const tag = $derived(word?.partOfSpeech?.trim() ?? '');
  const phonetic = $derived(formatPhonetic(word?.phonetic ?? ''));
  const definition = $derived(word?.definition?.trim() ?? '');
  const translation = $derived(word?.translation?.trim() ?? '');
  const example = $derived(word?.example?.trim() ?? '');
  const quote = $derived(word?.quote?.trim() ?? '');
  const imageUrl = $derived(word?.imageUrl?.trim() ?? '');
  const imageAttribution = $derived(word?.imageAttribution?.trim() ?? '');
  const showImage = $derived(word != null && hasImage(word));
  const bookTitle = $derived(word?.sourceBookTitle?.trim() ?? '');
  const referenceLine = $derived(bookReferenceLine(word?.sourceBookAuthor, word?.sourceChapter));
  const showQuote = $derived(word != null && hasQuote(word));
  const showReference = $derived(word != null && hasBookReference(word));
  const showCitation = $derived(showQuote || showReference);
  const hasDetails = $derived(word != null && hasAnyDetail(word));
  const viewBookTarget = $derived(resolveBookTarget(word));

  type SectionId = 'image' | 'definition' | 'translation' | 'example' | 'citation';

  const sections = $derived.by<SectionId[]>(() => {
    const present: SectionId[] = [];
    if (showImage) present.push('image');
    if (definition) present.push('definition');
    if (translation) present.push('translation');
    if (example) present.push('example');
    if (showCitation) present.push('citation');
    return present;
  });
</script>

<section
  class="flex min-w-0 flex-1 flex-col gap-5 {panelClass} p-6"
  data-testid="dictionary-detail"
>
  {#if word == null}
    <div
      class="flex flex-1 items-center justify-center"
      data-testid="dictionary-detail-no-selection"
    >
      <EmptyState
        icon="book"
        title={t('dictionary.selectWordTitle')}
        description={t('dictionary.selectWordDescription')}
      />
    </div>
  {:else}
    <div class="flex min-w-0 flex-wrap items-center gap-3" data-testid="dictionary-detail-header">
      <h2
        class="min-w-0 truncate text-[2.5rem] leading-tight tracking-[-0.01em] text-(--color-primary)"
        style="font-family: var(--font-serif)"
        data-testid="dictionary-detail-term"
      >
        {word.word}
      </h2>

      {#if !editing && speechSupported}
        <button
          type="button"
          class="flex size-8 shrink-0 cursor-pointer items-center justify-center rounded-full border border-(--color-panel-border) bg-(--color-panel-input) text-(--color-secondary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
          aria-label={t('dictionary.speakWord')}
          title={t('dictionary.speakWord')}
          data-testid="dictionary-detail-speak"
          onclick={() => void handleSpeak()}
        >
          <Volume2 size={15} strokeWidth={1.8} class="h-4 w-4" aria-hidden="true" />
        </button>
      {/if}

      {#if !editing}
        {#if tag}
          <span
            class="shrink-0 rounded-full bg-(--color-surface-hover) px-2.5 py-0.5 text-xs font-medium text-(--color-secondary)"
            data-testid="dictionary-detail-tag"
          >
            {tag}
          </span>
        {/if}

        {#if phonetic}
          <span
            class="min-w-0 truncate text-sm text-(--color-text-muted)"
            data-testid="dictionary-detail-phonetic"
          >
            {phonetic}
          </span>
        {/if}

        <div
          class="ms-auto flex shrink-0 items-center gap-2"
          data-testid="dictionary-detail-actions"
        >
          <button
            type="button"
            class="flex cursor-pointer items-center gap-1.5 rounded-full border border-(--color-panel-border) bg-(--color-panel-input) px-3 py-2 text-xs font-semibold text-(--color-secondary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-50"
            data-testid="dictionary-detail-view-book"
            disabled={viewBookTarget == null}
            onclick={() => {
              if (viewBookTarget) onViewBook?.(viewBookTarget);
            }}
          >
            <BookOpen size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
            <span>{t('dictionary.viewBook')}</span>
          </button>

          <button
            type="button"
            class="flex cursor-pointer items-center gap-1.5 rounded-full border border-(--color-panel-border) bg-(--color-panel-input) px-3 py-2 text-xs font-semibold text-(--color-secondary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
            data-testid="dictionary-detail-edit"
            onclick={() => onEdit?.(word.id)}
          >
            <SquarePen size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
            <span>{t('dictionary.edit')}</span>
          </button>

          <button
            type="button"
            class="flex size-8.5 shrink-0 cursor-pointer items-center justify-center rounded-full border border-(--color-error)/40 bg-transparent text-(--color-error) transition-colors hover:bg-(--color-error)/10 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-error)"
            aria-label={t('dictionary.delete')}
            data-testid="dictionary-detail-delete"
            onclick={() => onDelete?.(word.id)}
          >
            <Trash2 size={16} strokeWidth={1.8} class="h-4 w-4" aria-hidden="true" />
          </button>
        </div>
      {/if}
    </div>

    {#if editing}
      <DictionaryEditForm
        {t}
        {draft}
        {word}
        {onDefine}
        {onTranslate}
        onRemoveImage={onApplyLookupPatch
          ? () => void onApplyLookupPatch(word.id, imagePatchFrom(null, null))
          : undefined}
        onChangeDraft={(next) => onChangeDraft?.(next)}
        onSave={() => onSave?.()}
        onCancelEdit={() => onCancelEdit?.()}
      />

      {#if showCitation}
        <div
          class="h-px w-full shrink-0 bg-(--color-panel-border)"
          data-testid="dictionary-detail-divider"
        ></div>
        {@render citation()}
      {/if}
    {:else if !hasDetails}
      <DictionaryLookupInline
        {word}
        {t}
        {onDefine}
        {onTranslate}
        {onResolvePair}
        onResolveDefineLang={onResolveSpeechLang}
        {onSearchImages}
        onApplyPatch={onApplyLookupPatch}
        prominent={true}
      />
      <div class="flex flex-1 items-center justify-center" data-testid="dictionary-detail-empty">
        <EmptyState
          icon="book"
          title={t('dictionary.noDetailTitle')}
          description={t('dictionary.noDetailDescription')}
        />
      </div>
    {:else}
      <DictionaryLookupInline
        {word}
        {t}
        {onDefine}
        {onTranslate}
        {onResolvePair}
        onResolveDefineLang={onResolveSpeechLang}
        {onSearchImages}
        onApplyPatch={onApplyLookupPatch}
        prominent={!definition}
      />

      {#each sections as section, index (section)}
        {#if index > 0}
          <div
            class="h-px w-full shrink-0 bg-(--color-panel-border)"
            data-testid="dictionary-detail-divider"
          ></div>
        {/if}

        <div class="flex flex-col gap-2.5" data-testid="dictionary-detail-section">
          {#if section === 'image'}
            <figure class="flex flex-col gap-2" data-testid="dictionary-detail-image">
              <div
                class="relative inline-flex w-fit max-w-full overflow-hidden rounded-(--radius-md) border border-(--color-panel-border) bg-(--color-panel)"
              >
                <img
                  src={imageUrl}
                  alt={word.word}
                  class="max-h-56 w-auto max-w-full object-contain"
                />
              </div>
              <figcaption class="flex flex-wrap items-center justify-between gap-2">
                {#if imageAttribution}
                  <span
                    class="text-micro text-(--color-text-muted)"
                    data-testid="dictionary-detail-image-attribution"
                  >
                    {imageAttribution}
                  </span>
                {/if}
                {#if onApplyLookupPatch}
                  <button
                    type="button"
                    class="inline-flex cursor-pointer items-center gap-1 rounded-full border border-(--color-error)/40 px-2.5 py-1 text-micro font-semibold text-(--color-error) transition-colors hover:bg-(--color-error)/10"
                    data-testid="dictionary-detail-image-remove"
                    onclick={() => void onApplyLookupPatch(word.id, imagePatchFrom(null, null))}
                  >
                    <Trash2 size={12} strokeWidth={1.8} aria-hidden="true" />
                    <span>{t('dictionary.imageRemove')}</span>
                  </button>
                {/if}
              </figcaption>
            </figure>
          {:else if section === 'definition'}
            <span
              class="flex items-center gap-2 text-xs font-semibold text-(--color-text-muted)"
              data-testid="dictionary-detail-definition-label"
            >
              <BookText size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
              {t('dictionary.description')}
            </span>
            <p class="text-sm text-(--color-primary)" data-testid="dictionary-detail-definition">
              {definition}
            </p>
          {:else if section === 'translation'}
            <span
              class="flex items-center gap-2 text-xs font-semibold text-(--color-text-muted)"
              data-testid="dictionary-detail-translation-label"
            >
              <Languages size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
              {t('dictionary.translationLabel')}
            </span>
            <p class="text-sm text-(--color-primary)" data-testid="dictionary-detail-translation">
              {translation}
            </p>
          {:else if section === 'example'}
            <span
              class="flex items-center gap-2 text-xs font-semibold text-(--color-text-muted)"
              data-testid="dictionary-detail-example-label"
            >
              <Quote size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
              {t('dictionary.personalExample')}
            </span>
            <p
              class="text-[15px] text-(--color-secondary)"
              style="font-family: var(--font-serif)"
              data-testid="dictionary-detail-example"
            >
              {example}
            </p>
          {:else}
            {@render citation()}
          {/if}
        </div>
      {/each}
    {/if}
  {/if}
</section>

{#snippet citation()}
  <div class="relative flex flex-col gap-4 pt-1" data-testid="dictionary-citation">
    {#if showQuote}
      <span
        class="block h-7 text-6xl leading-none text-(--color-text-muted)/40"
        style="font-family: var(--font-serif)"
        aria-hidden="true">&ldquo;</span
      >
      <p
        class="-mt-1 text-[1.0625rem] leading-relaxed text-(--color-primary)"
        style="font-family: var(--font-serif)"
        data-testid="dictionary-quote"
      >
        {#if !editing && word}
          {#each splitQuoteByWord(quote, word.word) as seg, idx (idx)}{#if seg.matched}<mark
                class="rounded-xs bg-(--color-brand-soft) px-0.5 font-semibold text-(--color-primary) underline decoration-(--color-brand)/40 underline-offset-2"
                >{seg.text}</mark
              >{:else}{seg.text}{/if}{/each}
        {:else}
          {quote}
        {/if}
      </p>
    {/if}

    {#if showReference}
      <div
        class="flex items-center gap-3 border-t border-(--color-panel-border) pt-4"
        data-testid="dictionary-reference"
      >
        <span
          class="flex h-14 w-10 shrink-0 items-center justify-center rounded-(--radius-sm) bg-linear-to-br from-(--color-brand-start) to-(--color-brand-end) text-xs font-bold text-(--color-brand-on) shadow-[0_8px_18px_-10px_rgba(0,0,0,0.7)]"
          aria-hidden="true"
          data-testid="dictionary-reference-initials"
        >
          {bookInitials(bookTitle)}
        </span>

        <div class="flex min-w-0 flex-col gap-0.5">
          <span
            class="flex items-center gap-1.5 text-micro font-semibold text-(--color-text-muted)"
            data-testid="dictionary-reference-label"
          >
            <BookOpen size={14} strokeWidth={1.8} class="h-3.5 w-3.5" aria-hidden="true" />
            {t('dictionary.bookReference')}
          </span>
          {#if bookTitle}
            <span
              class="truncate text-sm font-semibold text-(--color-primary)"
              title={bookTitle}
              data-testid="dictionary-reference-title"
            >
              {bookTitle}
            </span>
          {/if}
          {#if referenceLine}
            <span
              class="truncate text-micro text-(--color-text-muted)"
              data-testid="dictionary-reference-author"
            >
              {referenceLine}
            </span>
          {/if}
        </div>
      </div>
    {/if}

    <p
      class="flex items-start gap-1.5 text-micro text-(--color-text-muted)"
      data-testid="dictionary-evidence-note"
    >
      <Info size={14} strokeWidth={1.8} class="h-3.5 w-3.5 mt-0.5 shrink-0" aria-hidden="true" />
      <span>{t('dictionary.evidenceNote')}</span>
    </p>
  </div>
{/snippet}
