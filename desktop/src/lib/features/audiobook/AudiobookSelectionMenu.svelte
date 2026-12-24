<script lang="ts">
  import { untrack } from 'svelte';
  import BookPlus from 'lucide-svelte/icons/book-plus';
  import Copy from 'lucide-svelte/icons/copy';
  import Languages from 'lucide-svelte/icons/languages';
  import NotebookPen from 'lucide-svelte/icons/notebook-pen';
  import Play from 'lucide-svelte/icons/play';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type { DictionaryCaptureFeedback } from '$lib/shared/dictionary/captureFromSelection';
  import type { DefinitionResult } from '$lib/shared/ports/DictionaryLookupPort';
  import type { TranslationOutcome } from '$lib/shared/ports/TranslationPort';
  import { isDefinableSelection } from '$lib/shared/services/definition/definitionSelectionGuard';
  import { pushToast, type ToastType } from '$lib/shared/stores/ToastQueue.svelte';
  import { placeFloatingMenu } from '$lib/shared/services/placement/floatingMenuPlacement';
  import { HIGHLIGHT_COLORS } from '$lib/features/reader/highlight/highlightColors';
  import {
    MENU_DIVIDER,
    MENU_ICON_BUTTON,
    MENU_ICON_BUTTON_DANGER,
    MENU_SWATCH,
    MENU_SWATCH_DOT,
    MENU_SWATCH_DOT_ACTIVE,
  } from '$lib/features/reader/highlight/floatingMenuStyles';
  import LookupPanel from '$lib/features/reader/highlight/LookupPanel.svelte';
  import { createLookup } from '$lib/features/reader/highlight/useLookup.svelte';
  import type { AudiobookLookupLanguageChange } from './audiobookLookup';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    t,
    selectedText,
    anchor,
    mode = 'selection',
    currentColor = HIGHLIGHT_COLORS[0].hex,
    currentNote = null,
    onSelectColor,
    onAddNote,
    onTranslate = undefined,
    onDefine = undefined,
    onChangeLanguages = undefined,
    onAddToDictionary = undefined,
    onCopy,
    onPlayPhrase,
    onDelete = undefined,
    onClose,
    onLookupOpenChange = undefined,
  }: {
    t: Translate;
    selectedText: string;
    anchor: { left: number; top: number; right: number; bottom: number };
    mode?: 'selection' | 'highlight';
    currentColor?: string;
    currentNote?: string | null;
    onSelectColor: (hex: string) => void;
    onAddNote: () => void;
    onTranslate?: (text: string) => Promise<TranslationOutcome>;
    onDefine?: (text: string) => Promise<DefinitionResult>;
    onChangeLanguages?: (next: AudiobookLookupLanguageChange) => Promise<void>;
    onAddToDictionary?: (text: string) => Promise<DictionaryCaptureFeedback>;
    onCopy: () => void;
    onPlayPhrase: () => void;
    onDelete?: () => void;
    onClose: () => void;
    onLookupOpenChange?: (open: boolean) => void;
  } = $props();

  const DICTIONARY_FEEDBACK_KEYS: Record<DictionaryCaptureFeedback, MessageKey> = {
    created: 'reader.addedToDictionary',
    'evidence-updated': 'reader.dictionaryEvidenceUpdated',
    'already-in-dictionary': 'reader.dictionaryAlreadyInDictionary',
    'no-match': 'reader.dictionaryNoMatch',
    ambiguous: 'reader.dictionarySeveralMatches',
    error: 'error.somethingWrong',
  };
  const DICTIONARY_FEEDBACK_TONE: Record<DictionaryCaptureFeedback, ToastType> = {
    created: 'success',
    'evidence-updated': 'success',
    'already-in-dictionary': 'info',
    'no-match': 'error',
    ambiguous: 'error',
    error: 'error',
  };

  let liveViewport = $state({
    width: typeof window !== 'undefined' ? window.innerWidth : 1024,
    height: typeof window !== 'undefined' ? window.innerHeight : 768,
  });
  let savingDictionary = $state(false);

  const lookup = createLookup({
    translate: () =>
      onTranslate
        ? onTranslate(selectedText)
        : Promise.resolve<TranslationOutcome>({ status: 'unavailable' }),
    define: () =>
      onDefine
        ? onDefine(selectedText)
        : Promise.resolve<DefinitionResult>({
            word: selectedText,
            definitions: [],
            source: null,
            attribution: '',
          }),
    changeLanguages: (next) => onChangeLanguages?.(next) ?? Promise.resolve(),
    canTranslate: () => selectedText.trim().length > 0,
    canDefine: () => Boolean(onDefine) && isDefinableSelection(selectedText),
  });

  const MENU_WIDTH = 340;
  const MENU_ROW_HEIGHT = 56;
  const PANEL_HEIGHT_BUDGET = 360;
  const menuHeight = $derived(lookup.open ? PANEL_HEIGHT_BUDGET : MENU_ROW_HEIGHT);
  const positioned = $derived(
    placeFloatingMenu(anchor, { width: MENU_WIDTH, height: menuHeight }, liveViewport, {
      edgePadding: 8,
      offset: 10,
      renderedHeight: menuHeight,
    }),
  );

  $effect(() => {
    if (typeof window === 'undefined') return;
    const onResize = (): void => {
      liveViewport = { width: window.innerWidth, height: window.innerHeight };
    };
    onResize();
    window.addEventListener('resize', onResize);
    return () => window.removeEventListener('resize', onResize);
  });

  $effect(() => {
    if (!lookup.open) return;
    untrack(() => onLookupOpenChange?.(true));
    return () => {
      untrack(() => onLookupOpenChange?.(false));
    };
  });

  function handleLookupToggle(): void {
    lookup.toggle('translate');
  }

  async function handleSaveDictionary(): Promise<void> {
    if (!onAddToDictionary || savingDictionary || !selectedText.trim()) return;
    savingDictionary = true;
    try {
      const feedback = await onAddToDictionary(selectedText);
      pushToast(
        DICTIONARY_FEEDBACK_TONE[feedback] ?? 'info',
        t(DICTIONARY_FEEDBACK_KEYS[feedback] ?? 'reader.addedToDictionary'),
      );
    } catch {
      pushToast('error', t('error.somethingWrong'));
    } finally {
      savingDictionary = false;
    }
  }

  function handleKeydown(event: KeyboardEvent): void {
    if (event.key !== 'Escape') return;
    event.preventDefault();
    if (lookup.open) {
      lookup.close();
      return;
    }
    onClose();
  }
</script>

{#snippet action(
  label: string,
  Icon: typeof Copy,
  onclick: () => void,
  opts: { value?: string; danger?: boolean; active?: boolean } = {},
)}
  <button
    type="button"
    class="{opts.danger ? MENU_ICON_BUTTON_DANGER : MENU_ICON_BUTTON} {opts.active
      ? 'bg-white/10 text-(--color-brand-text)'
      : ''}"
    {onclick}
    aria-label={label}
    title={label}
    aria-pressed={opts.active}
    data-testid={opts.value}
  >
    <Icon size={16} strokeWidth={2} aria-hidden="true" />
  </button>
{/snippet}

<div
  class="fixed z-[100] rounded-2xl border border-(--color-highlight-menu-border) bg-(--color-highlight-menu-bg) px-2 py-1.5 shadow-[0_16px_36px_-14px_rgba(0,0,0,0.6)]"
  data-audiobook-selection-menu="true"
  data-testid="audiobook-selection-menu"
  data-mode={mode}
  role="menu"
  aria-label={mode === 'highlight'
    ? t('highlight.contextMenuAriaLabel')
    : t('highlight.menuAriaLabel')}
  style="left: {positioned.x}px; top: {positioned.y}px; width: {MENU_WIDTH}px;"
  onclick={(event) => event.stopPropagation()}
  onmousedown={(event) => event.stopPropagation()}
  onkeydown={handleKeydown}
  tabindex="-1"
>
  <div class="mx-auto flex w-max items-center gap-0.5" role="group">
    <div class="flex items-center gap-0.5" role="group" aria-label={t('highlight.colors')}>
      {#each HIGHLIGHT_COLORS as color (color.hex)}
        {#if mode === 'highlight'}
          <button
            type="button"
            class={MENU_SWATCH}
            data-testid={`audiobook-selection-swatch-${color.label}`}
            onclick={() => onSelectColor(color.hex)}
            aria-label={t('highlight.selectColor', { color: t(color.i18nKey) })}
            aria-pressed={currentColor.toLowerCase() === color.hex.toLowerCase()}
            title={t('highlight.selectColor', { color: t(color.i18nKey) })}
          >
            <span
              class="{MENU_SWATCH_DOT} {currentColor.toLowerCase() === color.hex.toLowerCase()
                ? MENU_SWATCH_DOT_ACTIVE
                : ''}"
              style="background-color: {color.hex};"
            ></span>
          </button>
        {:else}
          <button
            type="button"
            class={MENU_SWATCH}
            data-testid={`audiobook-selection-swatch-${color.label}`}
            onclick={() => onSelectColor(color.hex)}
            aria-label={t('highlight.selectColor', { color: t(color.i18nKey) })}
            title={t('highlight.selectColor', { color: t(color.i18nKey) })}
          >
            <span class={MENU_SWATCH_DOT} style="background-color: {color.hex};"></span>
          </button>
        {/if}
      {/each}
    </div>

    <span class={MENU_DIVIDER} aria-hidden="true"></span>

    {@render action(
      mode === 'highlight' && currentNote
        ? t('audiobook.selection.editNote')
        : t('audiobook.selection.addNote'),
      NotebookPen,
      onAddNote,
      { value: 'audiobook-selection-note' },
    )}
    {@render action(t('audiobook.selection.lookup'), Languages, handleLookupToggle, {
      value: 'audiobook-selection-lookup',
      active: lookup.open,
    })}
    {@render action(t('audiobook.selection.copy'), Copy, onCopy, {
      value: 'audiobook-selection-copy',
    })}
    {@render action(t('audiobook.selection.playPhrase'), Play, onPlayPhrase, {
      value: 'audiobook-selection-play',
    })}

    {#if mode === 'highlight' && onDelete}
      <span class={MENU_DIVIDER} aria-hidden="true"></span>
      {@render action(t('audiobook.selection.deleteHighlight'), Trash2, onDelete, {
        value: 'audiobook-highlight-delete',
        danger: true,
      })}
    {/if}
  </div>

  {#if lookup.open}
    <div class="mt-1.5 flex flex-col gap-1.5" data-testid="audiobook-selection-lookup-panel">
      <LookupPanel {lookup} {t} width={MENU_WIDTH - 16} maxHeight={270} />
      <button
        type="button"
        class="inline-flex cursor-pointer items-center justify-center gap-1.5 rounded-xl border border-white/15 bg-white/8 px-3 py-2 text-xs font-semibold text-(--color-text-inverse) transition-colors hover:bg-white/15 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) disabled:cursor-not-allowed disabled:opacity-50"
        data-testid="audiobook-selection-save-dictionary"
        disabled={savingDictionary || !selectedText.trim()}
        onclick={() => void handleSaveDictionary()}
      >
        <BookPlus size={14} strokeWidth={2} aria-hidden="true" />
        {t('reader.addToDictionary')}
      </button>
    </div>
  {/if}
</div>
