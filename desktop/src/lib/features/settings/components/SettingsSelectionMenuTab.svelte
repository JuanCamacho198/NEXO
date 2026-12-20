<script lang="ts">
  import { headingMarker, panelClass } from '$lib/shared/ui/emberStyles';
  /**
   * "Menú de selección" — the single settings surface for the selection menu
   * (D6).
   *
   * The menu the reader sees after selecting text (or opening a saved highlight)
   * offers several options, and this tab is where each one is configured. Today
   * it holds three:
   *
   *   1. Translation — unified card with its own save button for the pair and a
   *      compact history box.
   *   2. Definition  — the language definitions are written in.
   *   3. Dictionary marks — how saved dictionary words are marked in the reader,
   *      with a live preview.
   *
   * The translation block is `SettingsTranslationTab`, reused rather than
   * copied: it already owns its markup, the "infer" mapping and the history
   * list, and a second copy would be a second place for that logic to drift.
   */
  import BookOpen from 'lucide-svelte/icons/book-open';
  import Highlighter from 'lucide-svelte/icons/highlighter';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { UiLocale, TranslationCacheEntryDto } from '$lib/shared/types';
  import Dropdown from '$lib/shared/ui/navigation/Dropdown.svelte';
  import SettingsTranslationTab from './SettingsTranslationTab.svelte';
  import { dictionaryMarkSetting } from '$lib/shared/stores/dictionaryMarkSetting.svelte';
  import {
    DICTIONARY_MARK_MODES,
    dictionaryMarkModeCss,
    parseDictionaryMarkMode,
  } from '$lib/shared/dictionary/dictionaryMarkStyle';
  import {
    TRANSLATION_LANGUAGE_OPTIONS,
    languageLabel,
  } from '$lib/shared/services/translation/translationLanguageOptions';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    /** The app locale, only used to label the "app language" definition option. */
    locale?: UiLocale;
    sourceLanguage: string | null;
    targetLanguage: string | null;
    definitionLanguage: string | null;
    history: TranslationCacheEntryDto[];
    isLoading?: boolean;
    isSaving?: boolean;
    isClearingHistory?: boolean;
    error?: string | null;
    onSourceChange: (value: string | null) => void;
    onTargetChange: (value: string | null) => void;
    /** Saves immediately: this selector is not behind the pair's Save button. */
    onDefinitionLanguageChange: (value: string | null) => void;
    /**
     * The translation block hands the pair it is SHOWING, edited but not yet
     * saved: the stored pair is what Save is meant to replace, so a save that
     * read it back would persist the value the reader just left behind.
     */
    onSave: (sourceLanguage: string | null, targetLanguage: string | null) => void;
    onClearHistory: () => void;
  };

  let {
    t,
    locale = 'es',
    sourceLanguage,
    targetLanguage,
    definitionLanguage,
    history,
    isLoading = false,
    isSaving = false,
    isClearingHistory = false,
    error = null,
    onSourceChange,
    onTargetChange,
    onDefinitionLanguageChange,
    onSave,
    onClearHistory,
  }: Props = $props();

  // Same contract as the translation pair: the empty string is the placeholder
  // slot of the underlying Select, and `null` — "use the app language" — is the
  // value that actually reaches the command.
  const APP_LANGUAGE_VALUE = '';

  const definitionOptions = $derived([
    {
      value: APP_LANGUAGE_VALUE,
      label: `${t('settings.selectionMenu.definition.languageApp')} (${languageLabel(
        locale,
        (key) => t(key as MessageKey),
      )})`,
    },
    ...TRANSLATION_LANGUAGE_OPTIONS.map((code) => ({
      value: code,
      label: languageLabel(code, (key) => t(key as MessageKey)),
    })),
  ]);

  const markOptions = $derived(
    DICTIONARY_MARK_MODES.map((mode) => ({
      value: mode,
      label: t(`settings.selectionMenu.marks.${mode}` as MessageKey),
    })),
  );

  const definitionValue = $derived(definitionLanguage ?? APP_LANGUAGE_VALUE);

  /** Exact reader mark CSS applied live to the sample word in the preview card. */
  const markPreviewWordStyle = $derived(dictionaryMarkModeCss(dictionaryMarkSetting.mode));

  const previewCopy = $derived(
    locale === 'en'
      ? { before: 'Reading opens ', word: 'unexpected', after: ' paths on every page.' }
      : { before: 'La lectura abre caminos ', word: 'inesperados', after: ' en cada página.' },
  );

  function handleDefinitionChange(value: string): void {
    onDefinitionLanguageChange(value === APP_LANGUAGE_VALUE ? null : value);
  }

  /**
   * The translation block already maps its dropdowns back to `null`; it is
   * restated here because the pair crosses a component boundary on the way to
   * the caller, and that caller is the one holding the stored value.
   */
  function handlePairSave(nextSource: string | null, nextTarget: string | null): void {
    onSave(nextSource ?? null, nextTarget ?? null);
  }
</script>

<div
  role="tabpanel"
  id="tabpanel-seleccion"
  aria-labelledby="tab-seleccion"
  class="relative flex flex-1 flex-col overflow-y-auto px-8 pt-4 pb-12"
>
  <section class="w-full max-w-5xl space-y-6">
    <header class="flex flex-col gap-1">
      <div class="flex items-center gap-3">
        <div class="h-7 {headingMarker}" aria-hidden="true"></div>
        <h1 class="m-0 text-[1.75rem] font-bold tracking-[-0.02em] text-(--color-primary)">
          {t('settings.selectionMenu.title')}
        </h1>
      </div>
      <p class="text-sm text-(--color-text-muted)">{t('settings.selectionMenu.subtitle')}</p>
    </header>

    {#if error}
      <p
        class="rounded-(--radius-md) border border-(--color-danger)/45 bg-(--color-danger)/10 px-4 py-3 text-sm text-(--color-danger)"
      >
        {error}
      </p>
    {/if}

    <!-- ── Option 1: Translation (unified card) ────────────────────────────── -->
    <SettingsTranslationTab
      {t}
      showHeader={false}
      cardTitle={t('settings.selectionMenu.translation.title')}
      cardSubtitle={t('settings.selectionMenu.translation.subtitle')}
      {sourceLanguage}
      {targetLanguage}
      {history}
      {isLoading}
      {isSaving}
      {isClearingHistory}
      error={null}
      {onSourceChange}
      {onTargetChange}
      onSave={handlePairSave}
      {onClearHistory}
    />

    <!-- ── Options 2 & 3: Definition & Dictionary Marks (2-column grid) ────── -->
    <div class="grid gap-5 md:grid-cols-2" data-testid="selection-menu-secondary-grid">
      <!-- Left Card: Definition -->
      <article class="{panelClass} flex flex-col justify-between gap-5 p-6">
        <header class="flex items-start gap-3.5">
          <div
            class="flex size-10 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-brand-soft) text-(--color-brand-text)"
            aria-hidden="true"
          >
            <BookOpen size={18} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <h2 class="text-base font-semibold text-(--color-primary)">
              {t('settings.selectionMenu.definition.title')}
            </h2>
            <p class="mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.selectionMenu.definition.subtitle')}
            </p>
          </div>
        </header>

        <div class="flex flex-col gap-2">
          <label class="text-sm font-medium text-(--color-primary)" for="definition-language">
            {t('settings.selectionMenu.definition.languageLabel')}
          </label>
          <Dropdown
            options={definitionOptions}
            value={definitionValue}
            onchange={(detail) => handleDefinitionChange(detail.value)}
            class="w-full"
          />
          <p class="text-xs leading-relaxed text-(--color-text-muted)">
            {t('settings.selectionMenu.definition.languageHint')}
          </p>
        </div>
      </article>

      <!-- Right Card: Dictionary Marks + Live Visual Preview -->
      <article class="{panelClass} flex flex-col justify-between gap-5 p-6">
        <header class="flex items-start gap-3.5">
          <div
            class="flex size-10 shrink-0 items-center justify-center rounded-(--radius-md) bg-(--color-brand-soft) text-(--color-brand-text)"
            aria-hidden="true"
          >
            <Highlighter size={18} strokeWidth={1.8} />
          </div>
          <div class="min-w-0 flex-1">
            <h2 class="text-base font-semibold text-(--color-primary)">
              {t('settings.selectionMenu.marks.title')}
            </h2>
            <p class="mt-1 text-sm leading-relaxed text-(--color-text-muted)">
              {t('settings.selectionMenu.marks.subtitle')}
            </p>
          </div>
        </header>

        <div class="space-y-4">
          <div class="flex flex-col gap-2">
            <span class="text-sm font-medium text-(--color-primary)">
              {t('settings.selectionMenu.marks.label')}
            </span>
            <Dropdown
              options={markOptions}
              value={dictionaryMarkSetting.mode}
              onchange={(detail) =>
                dictionaryMarkSetting.set(parseDictionaryMarkMode(detail.value))}
              class="w-full"
            />
          </div>

          <!-- Live mini preview of how the selected mark looks on reader text -->
          <div
            class="rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) px-4 py-3"
            data-testid="dictionary-mark-preview"
            data-mark-mode={dictionaryMarkSetting.mode}
            aria-hidden="true"
          >
            <p class="font-serif text-sm leading-relaxed text-(--color-primary)">
              {previewCopy.before}<span
                data-testid="dictionary-mark-preview-word"
                class="inline-block px-0.5 transition-all"
                style={markPreviewWordStyle}>{previewCopy.word}</span
              >{previewCopy.after}
            </p>
          </div>
        </div>
      </article>
    </div>
  </section>
</div>
