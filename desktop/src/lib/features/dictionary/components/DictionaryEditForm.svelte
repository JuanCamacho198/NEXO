<script lang="ts">
  import Languages from 'lucide-svelte/icons/languages';
  import Sparkles from 'lucide-svelte/icons/sparkles';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { DictionaryWordDto } from '$lib/shared/types';
  import {
    hasImage,
    type Translator,
    type UserFieldDraft,
    type UserFieldKey,
  } from '../dictionaryEntry';
  import {
    primaryDefinitionFrom,
    type DefineWordFn,
    type TranslateWordFn,
  } from '../dictionaryLookup';

  type Props = {
    t: Translator;
    draft: UserFieldDraft;
    word?: DictionaryWordDto | null;
    onDefine?: DefineWordFn;
    onTranslate?: TranslateWordFn;
    onRemoveImage?: () => void;
    onChangeDraft: (next: UserFieldDraft) => void;
    onSave: () => void;
    onCancelEdit: () => void;
  };

  let {
    t,
    draft,
    word = null,
    onDefine,
    onTranslate,
    onRemoveImage,
    onChangeDraft,
    onSave,
    onCancelEdit,
  }: Props = $props();

  let defineLoading = $state(false);
  let defineStatus = $state<string | null>(null);
  let translateLoading = $state(false);
  let translateStatus = $state<string | null>(null);

  /**
   * The user-authored fields and nothing else. There is no row for `quote` or
   * the book reference, which is REQ-DRE-007's read-only half made structural:
   * the form has no control that could name an evidence key.
   */
  const fields: { key: UserFieldKey; label: MessageKey; multiline: boolean }[] = [
    { key: 'definition', label: 'dictionary.description', multiline: true },
    { key: 'translation', label: 'dictionary.translationLabel', multiline: false },
    { key: 'partOfSpeech', label: 'dictionary.partOfSpeechLabel', multiline: false },
    { key: 'phonetic', label: 'dictionary.phoneticLabel', multiline: false },
    { key: 'example', label: 'dictionary.personalExample', multiline: true },
  ];

  function update(key: UserFieldKey, value: string): void {
    onChangeDraft({ ...draft, [key]: value });
  }

  async function handleAutoDefine(): Promise<void> {
    if (!word || !onDefine || defineLoading) return;
    defineLoading = true;
    defineStatus = null;
    try {
      const result = await onDefine(word);
      if (result.offline) {
        defineStatus = t('dictionary.lookupOffline');
        return;
      }
      const primary = primaryDefinitionFrom(result);
      if (!primary) {
        defineStatus = t('dictionary.lookupNoDefinition');
        return;
      }
      const next: UserFieldDraft = {
        ...draft,
        definition: primary.definition,
      };
      if (primary.partOfSpeech && draft.partOfSpeech.trim().length === 0) {
        next.partOfSpeech = primary.partOfSpeech;
      }
      onChangeDraft(next);
    } catch {
      defineStatus = t('dictionary.lookupError');
    } finally {
      defineLoading = false;
    }
  }

  async function handleAutoTranslate(): Promise<void> {
    if (!word || !onTranslate || translateLoading) return;
    translateLoading = true;
    translateStatus = null;
    try {
      const result = await onTranslate(word);
      if (result.status === 'ok') {
        onChangeDraft({ ...draft, translation: result.text });
      } else if (result.status === 'offline') {
        translateStatus = t('dictionary.lookupOffline');
      } else if (result.status === 'empty') {
        translateStatus = t('dictionary.lookupNoTranslation');
      } else {
        translateStatus = t('dictionary.lookupError');
      }
    } catch {
      translateStatus = t('dictionary.lookupError');
    } finally {
      translateLoading = false;
    }
  }

  function handleSubmit(event: SubmitEvent): void {
    event.preventDefault();
    onSave();
  }
</script>

<form class="flex flex-col gap-4" data-testid="dictionary-edit-form" onsubmit={handleSubmit}>
  {#each fields as field (field.key)}
    <div class="flex flex-col gap-2">
      <div class="flex items-center justify-between gap-2">
        <label
          for={`dictionary-edit-${field.key}`}
          class="text-xs font-semibold text-(--color-brand-text)"
        >
          {t(field.label)}
        </label>

        {#if field.key === 'definition' && word && onDefine}
          <button
            type="button"
            class="inline-flex cursor-pointer items-center gap-1 rounded-full border border-(--color-panel-border) bg-(--color-panel-input) px-2.5 py-1 text-micro font-semibold text-(--color-secondary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) disabled:cursor-not-allowed disabled:opacity-50"
            data-testid="dictionary-edit-auto-define"
            disabled={defineLoading}
            onclick={() => void handleAutoDefine()}
          >
            <Sparkles size={12} strokeWidth={1.8} class="h-3 w-3" aria-hidden="true" />
            <span
              >{defineLoading
                ? t('dictionary.lookupLoading')
                : t('dictionary.lookupAutofill')}</span
            >
          </button>
        {:else if field.key === 'translation' && word && onTranslate}
          <button
            type="button"
            class="inline-flex cursor-pointer items-center gap-1 rounded-full border border-(--color-panel-border) bg-(--color-panel-input) px-2.5 py-1 text-micro font-semibold text-(--color-secondary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text) disabled:cursor-not-allowed disabled:opacity-50"
            data-testid="dictionary-edit-auto-translate"
            disabled={translateLoading}
            onclick={() => void handleAutoTranslate()}
          >
            <Languages size={12} strokeWidth={1.8} class="h-3 w-3" aria-hidden="true" />
            <span>
              {translateLoading
                ? t('dictionary.lookupTranslating')
                : t('dictionary.lookupTranslate')}
            </span>
          </button>
        {/if}
      </div>

      {#if field.multiline}
        <textarea
          id={`dictionary-edit-${field.key}`}
          rows="2"
          class="resize-y rounded-(--radius-md) border border-(--color-panel-border) bg-(--color-panel-input) focus:border-(--color-brand)/60 focus:outline-none px-3 py-2.5 text-sm text-(--color-primary) placeholder:text-(--color-text-muted)"
          value={draft[field.key]}
          data-testid={`dictionary-edit-${field.key}`}
          oninput={(event) => update(field.key, event.currentTarget.value)}></textarea>
      {:else}
        <input
          id={`dictionary-edit-${field.key}`}
          type="text"
          class="rounded-(--radius-md) border border-(--color-panel-border) bg-(--color-panel-input) focus:border-(--color-brand)/60 focus:outline-none px-3 py-2.5 text-sm text-(--color-primary) placeholder:text-(--color-text-muted)"
          value={draft[field.key]}
          data-testid={`dictionary-edit-${field.key}`}
          oninput={(event) => update(field.key, event.currentTarget.value)}
        />
      {/if}

      {#if field.key === 'definition' && defineStatus}
        <p class="text-xs text-(--color-text-muted)" role="status">{defineStatus}</p>
      {:else if field.key === 'translation' && translateStatus}
        <p class="text-xs text-(--color-text-muted)" role="status">{translateStatus}</p>
      {/if}
    </div>
  {/each}

  {#if word && hasImage(word)}
    <div
      class="flex items-center gap-3 rounded-(--radius-md) border border-(--color-panel-border) bg-(--color-panel) p-2.5"
      data-testid="dictionary-edit-image-preview"
    >
      <img
        src={word.imageUrl ?? ''}
        alt={word.word}
        class="h-14 w-14 shrink-0 rounded-(--radius-sm) object-cover"
      />
      <div class="flex min-w-0 flex-1 flex-col gap-0.5">
        <span class="text-xs font-semibold text-(--color-brand-text)">
          {t('dictionary.imageLabel')}
        </span>
        {#if word.imageAttribution}
          <span class="truncate text-micro text-(--color-text-muted)">{word.imageAttribution}</span>
        {/if}
      </div>
      {#if onRemoveImage}
        <button
          type="button"
          class="inline-flex shrink-0 cursor-pointer items-center gap-1 rounded-full border border-(--color-error)/40 px-2.5 py-1 text-micro font-semibold text-(--color-error) hover:bg-(--color-error)/10"
          data-testid="dictionary-edit-image-remove"
          onclick={onRemoveImage}
        >
          <Trash2 size={12} strokeWidth={1.8} aria-hidden="true" />
          <span>{t('dictionary.imageRemove')}</span>
        </button>
      {/if}
    </div>
  {/if}

  <div class="flex items-center gap-2">
    <button
      type="button"
      class="cursor-pointer rounded-full border border-(--color-panel-border) bg-(--color-panel-input) px-4 py-2 text-xs font-semibold text-(--color-secondary) transition-colors hover:border-(--color-brand)/60 hover:text-(--color-brand-text)"
      data-testid="dictionary-edit-cancel"
      onclick={onCancelEdit}
    >
      {t('dictionary.cancel')}
    </button>
    <button
      type="submit"
      class="cursor-pointer rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) px-5 py-2.5 text-sm font-semibold text-(--color-brand-on) transition-[filter] hover:brightness-110"
      data-testid="dictionary-edit-save"
    >
      {t('dictionary.save')}
    </button>
  </div>
</form>
