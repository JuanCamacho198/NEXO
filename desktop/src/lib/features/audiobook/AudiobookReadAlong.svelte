<script lang="ts">
  import BookOpen from 'lucide-svelte/icons/book-open';
  import ChevronDown from 'lucide-svelte/icons/chevron-down';
  import ChevronUp from 'lucide-svelte/icons/chevron-up';
  import ExternalLink from 'lucide-svelte/icons/external-link';
  import Headphones from 'lucide-svelte/icons/headphones';
  import LoaderCircle from 'lucide-svelte/icons/loader-circle';
  import Search from 'lucide-svelte/icons/search';
  import Sparkles from 'lucide-svelte/icons/sparkles';
  import Upload from 'lucide-svelte/icons/upload';
  import X from 'lucide-svelte/icons/x';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type { DictionaryCaptureFeedback } from '$lib/shared/dictionary/captureFromSelection';
  import type { DefinitionResult } from '$lib/shared/ports/DictionaryLookupPort';
  import type { TranslationOutcome } from '$lib/shared/ports/TranslationPort';
  import {
    findActiveCueIndex,
    findActiveWordIndex,
    resolveCueWords,
    type AudiobookCue,
    type AudiobookWordTiming,
  } from './audiobookCueParser';
  import {
    HIGHLIGHT_COLORS,
    nearestHighlightHex,
  } from '$lib/features/reader/highlight/highlightColors';
  import NoteEditorModal from '$lib/features/reader/highlight/NoteEditorModal.svelte';
  import AudiobookSelectionMenu from './AudiobookSelectionMenu.svelte';
  import { type AudiobookHighlightRange } from './audiobookHighlightRange';
  import { buildKaraokeGroups, type KaraokePart } from './audiobookKaraokeGroups';
  import { findMatchingCueIndices, splitTextBySearchQuery } from './audiobookTranscriptSearch';
  import type { BatchTranscriptionProgress } from './audiobookTranscriptionStore.svelte';
  import { formatTranscriptionModelSize } from './audiobookTranscription';
  import type { TranscriptionModelInfo } from '$lib/shared/types';
  import type {
    AudiobookHighlightCreateInput,
    AudiobookHighlightPatch,
    AudiobookHighlightView,
  } from './useAudiobookHighlights.svelte';
  import type { AudiobookLookupLanguageChange } from './audiobookLookup';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  type SelectionMenuState = {
    mode: 'selection' | 'highlight';
    highlightId?: string;
    text: string;
    range: AudiobookHighlightRange;
    cueIndex: number;
    anchor: { left: number; top: number; right: number; bottom: number };
    color: string;
    note: string | null;
  };

  type NoteEditorState = {
    mode: 'create' | 'edit';
    highlightId?: string;
    text: string;
    range: AudiobookHighlightRange;
    color: string;
    note: string | null;
  };

  let {
    t,
    cues,
    positionMs,
    description,
    transcriptSource,
    transcriptError,
    isGeneratingTranscript = false,
    isCancellingTranscript = false,
    transcriptionError = null,
    currentChapterTitle = '',
    chapterCount = 0,
    activeModelLabel = null,
    activeModelId = null,
    transcriptionModels = [],
    onSelectTranscriptionModel = undefined,
    activeModelInstalled = false,
    runtimeReady = false,
    isDownloadingRuntime = false,
    runtimePercent = 0,
    isDownloadingModel = false,
    batchProgress = null,
    linkedEpub = null,
    epubCandidates = [],
    epubChapterText = null,
    epubChapterTitle = null,
    epubChapterLoading = false,
    epubChapterError = null,
    trackIndex = 0,
    highlights = [],
    isPlaying = false,
    onSeekCue,
    onTranscriptFile,
    onGenerateTranscript = () => {},
    onCancelTranscript = undefined,
    onTranscribeWholeBook = undefined,
    onCancelBatchTranscription = undefined,
    onRequestModelSetup = undefined,
    onLinkEpub = undefined,
    onUnlinkEpub = undefined,
    onSwitchToReading = undefined,
    onPlayPhrase = undefined,
    onPausePlayback = undefined,
    onResumePlayback = undefined,
    onCreateHighlight = undefined,
    onUpdateHighlight = undefined,
    onDeleteHighlight = undefined,
    onTranslate = undefined,
    onDefine = undefined,
    onChangeLanguages = undefined,
    onAddToDictionary = undefined,
  }: {
    t: Translate;
    cues: AudiobookCue[];
    positionMs: number;
    description: string | null;
    transcriptSource: string | null;
    transcriptError: string | null;
    isGeneratingTranscript?: boolean;
    isCancellingTranscript?: boolean;
    transcriptionError?: string | null;
    currentChapterTitle?: string;
    chapterCount?: number;
    activeModelLabel?: string | null;
    activeModelId?: string | null;
    transcriptionModels?: ReadonlyArray<TranscriptionModelInfo>;
    onSelectTranscriptionModel?: (modelId: string) => void;
    activeModelInstalled?: boolean;
    runtimeReady?: boolean;
    isDownloadingRuntime?: boolean;
    runtimePercent?: number;
    isDownloadingModel?: boolean;
    batchProgress?: BatchTranscriptionProgress | null;
    linkedEpub?: { id: string; title: string } | null;
    epubCandidates?: ReadonlyArray<{ id: string; title: string; author?: string | null }>;
    epubChapterText?: string | null;
    epubChapterTitle?: string | null;
    epubChapterLoading?: boolean;
    epubChapterError?: string | null;
    trackIndex?: number;
    highlights?: ReadonlyArray<AudiobookHighlightView>;
    isPlaying?: boolean;
    onSeekCue: (startMs: number) => void;
    onTranscriptFile: (file: File) => void;
    onGenerateTranscript?: () => void;
    onCancelTranscript?: () => void;
    onTranscribeWholeBook?: () => void;
    onCancelBatchTranscription?: () => void;
    onRequestModelSetup?: () => void;
    onLinkEpub?: (epubBookId: string) => void;
    onUnlinkEpub?: () => void;
    onSwitchToReading?: () => void;
    onPlayPhrase?: (startMs: number) => void;
    onPausePlayback?: () => void;
    onResumePlayback?: () => void;
    onCreateHighlight?: (input: AudiobookHighlightCreateInput) => Promise<void> | void;
    onUpdateHighlight?: (id: string, patch: AudiobookHighlightPatch) => Promise<void> | void;
    onDeleteHighlight?: (id: string) => Promise<void> | void;
    onTranslate?: (text: string) => Promise<TranslationOutcome>;
    onDefine?: (text: string) => Promise<DefinitionResult>;
    onChangeLanguages?: (next: AudiobookLookupLanguageChange) => Promise<void>;
    onAddToDictionary?: (text: string) => Promise<DictionaryCaptureFeedback>;
  } = $props();

  const activeCueIndex = $derived(findActiveCueIndex(cues, positionMs));
  const resolvedCueWords = $derived(cues.map((cue) => resolveCueWords(cue)));
  const activeWordIndex = $derived.by((): number => {
    const index = activeCueIndex;
    if (index < 0) return -1;
    const words: AudiobookWordTiming[] = resolvedCueWords[index] ?? [];
    return findActiveWordIndex(words, positionMs);
  });
  let reducedMotion = $state(false);
  let cueContainer: HTMLDivElement | undefined = $state();
  let showModelGuide = $state(false);
  let showEpubPicker = $state(false);
  let autoScrollPaused = $state(false);
  let searchQuery = $state('');
  let searchMatchCursor = $state(0);
  let selectionMenu = $state<SelectionMenuState | null>(null);
  let editingNote = $state<NoteEditorState | null>(null);
  let wasPlayingBeforeOverlay = false;
  let overlayPauseActive = false;

  const trimmedSearchQuery = $derived(searchQuery.trim());
  const isSearchActive = $derived(trimmedSearchQuery.length > 0);
  const matchingCueIndices = $derived(
    isSearchActive ? findMatchingCueIndices(cues, trimmedSearchQuery) : [],
  );
  const visibleCues = $derived.by((): Array<{ cue: AudiobookCue; index: number }> => {
    if (!isSearchActive) {
      return cues.map((cue, index) => ({ cue, index }));
    }
    return matchingCueIndices.map((index) => ({ cue: cues[index]!, index }));
  });
  const currentSearchCueIndex = $derived(
    matchingCueIndices.length > 0
      ? (matchingCueIndices[searchMatchCursor % matchingCueIndices.length] ?? -1)
      : -1,
  );
  const searchCountLabel = $derived(
    matchingCueIndices.length === 1
      ? t('audiobook.player.searchResultOne')
      : t('audiobook.player.searchResultsCount', { count: matchingCueIndices.length }),
  );

  const trimmedDescription = $derived((description ?? '').trim());
  const urlOnlyDescription = $derived.by((): { href: string; host: string } | null => {
    if (!trimmedDescription || /\s/.test(trimmedDescription)) return null;
    if (!/^https?:\/\/\S+$/i.test(trimmedDescription)) return null;
    try {
      const parsed = new URL(trimmedDescription);
      return { href: parsed.href, host: parsed.hostname.replace(/^www\./i, '') };
    } catch {
      return null;
    }
  });
  const hasRealNotes = $derived(trimmedDescription.length > 0 && urlOnlyDescription === null);
  const isTranscribingAny = $derived(isGeneratingTranscript || batchProgress !== null);
  const isReadyToTranscribe = $derived(runtimeReady && activeModelInstalled);
  const wholeBookLabel = $derived(
    chapterCount > 0
      ? t('audiobook.player.transcribeWholeBookCount', { count: chapterCount })
      : t('audiobook.player.transcribeWholeBook'),
  );
  const batchProgressPercent = $derived.by((): number => {
    if (!batchProgress || batchProgress.total <= 0) return 0;
    return Math.min(100, Math.round((batchProgress.current / batchProgress.total) * 100));
  });

  $effect(() => {
    void trimmedSearchQuery;
    void trackIndex;
    searchMatchCursor = 0;
  });

  function scrollCueIndexIntoView(index: number): void {
    if (index < 0 || !cueContainer) return;
    const item = cueContainer.querySelector<HTMLElement>(
      `[data-testid="audiobook-player-cue-${index}"]`,
    );
    item?.scrollIntoView?.({
      behavior: reducedMotion ? 'auto' : 'smooth',
      block: 'center',
    });
  }

  function stepSearchMatch(delta: 1 | -1): void {
    const total = matchingCueIndices.length;
    if (total === 0) return;
    autoScrollPaused = true;
    searchMatchCursor = (searchMatchCursor + delta + total) % total;
    const targetCueIndex = matchingCueIndices[searchMatchCursor];
    if (targetCueIndex !== undefined) {
      scrollCueIndexIntoView(targetCueIndex);
    }
  }

  function handleSearchKeydown(event: KeyboardEvent): void {
    if (event.key === 'Enter') {
      if (matchingCueIndices.length === 0) return;
      event.preventDefault();
      if (event.shiftKey) {
        stepSearchMatch(-1);
      } else {
        const cue = cues[currentSearchCueIndex];
        if (cue) onSeekCue(cue.startMs);
      }
    } else if (event.key === 'Escape' && searchQuery !== '') {
      event.preventDefault();
      searchQuery = '';
    }
  }

  $effect(() => {
    if (activeModelInstalled) showModelGuide = false;
  });

  $effect(() => {
    if (linkedEpub) showEpubPicker = false;
  });

  function handleGenerateClick(): void {
    if (!activeModelInstalled) {
      showModelGuide = true;
    } else {
      showModelGuide = false;
    }
    onGenerateTranscript();
  }

  function handlePickEpub(epubBookId: string): void {
    showEpubPicker = false;
    onLinkEpub?.(epubBookId);
  }

  $effect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return;
    const query = window.matchMedia('(prefers-reduced-motion: reduce)');
    reducedMotion = query.matches;
    const onChange = (event: MediaQueryListEvent): void => {
      reducedMotion = event.matches;
    };
    query.addEventListener?.('change', onChange);
    return () => query.removeEventListener?.('change', onChange);
  });

  function scrollActiveIntoView(): void {
    const index = activeCueIndex;
    if (index < 0 || !cueContainer || autoScrollPaused) return;
    const item = cueContainer.querySelector<HTMLElement>(
      `[data-testid="audiobook-player-cue-${index}"]`,
    );
    if (!item) return;
    const word =
      activeWordIndex >= 0
        ? item.querySelector<HTMLElement>(`[data-word-index="${activeWordIndex}"]`)
        : null;
    const target = word ?? item;
    target.scrollIntoView?.({
      behavior: reducedMotion ? 'auto' : 'smooth',
      block: 'center',
    });
  }

  $effect(() => {
    const index = activeCueIndex;
    const wordIndex = activeWordIndex;
    const paused = autoScrollPaused;
    if (index < 0 || paused || !cueContainer) return;
    void wordIndex;
    scrollActiveIntoView();
  });

  $effect(() => {
    if (typeof window === 'undefined') return;
    const pause = (): void => {
      if (cues.length === 0 || autoScrollPaused) return;
      autoScrollPaused = true;
    };
    const onWheel = (): void => {
      pause();
    };
    const onPointerDown = (event: PointerEvent): void => {
      const target = event.target as Element | null;
      if (target?.closest?.('[data-audiobook-selection-menu]')) return;
      if (target?.closest?.('[data-testid="audiobook-follow-voice"]')) return;
      if (target?.closest?.('[data-cue-index]')) return;
      pause();
    };
    window.addEventListener('wheel', onWheel, { passive: true });
    window.addEventListener('pointerdown', onPointerDown);
    return () => {
      window.removeEventListener('wheel', onWheel);
      window.removeEventListener('pointerdown', onPointerDown);
    };
  });

  function handleFollowVoice(): void {
    autoScrollPaused = false;
  }

  function karaokeState(wordIndex: number | null, activeWord: number): string {
    if (wordIndex === null) return 'idle';
    if (activeWord < 0) return 'upcoming';
    if (wordIndex < activeWord) return 'spoken';
    if (wordIndex === activeWord) return 'active';
    return 'upcoming';
  }

  function karaokeWordStyle(state: string): string {
    if (state === 'active') {
      return 'opacity: 1; background-color: color-mix(in srgb, var(--audiobook-accent) 30%, transparent); box-shadow: 0 0 0 1px color-mix(in srgb, var(--audiobook-accent) 55%, transparent), 0 0 16px color-mix(in srgb, var(--audiobook-accent) 35%, transparent); border-radius: 0.35rem;';
    }
    if (state === 'upcoming') return 'opacity: 0.55;';
    return 'opacity: 1;';
  }

  function handleTranscriptInput(event: Event): void {
    const input = event.currentTarget as HTMLInputElement;
    const file = input.files?.[0];
    if (file) onTranscriptFile(file);
    input.value = '';
  }

  function openOverlay(): void {
    if (overlayPauseActive) return;
    overlayPauseActive = true;
    if (isPlaying) {
      wasPlayingBeforeOverlay = true;
      onPausePlayback?.();
    } else {
      wasPlayingBeforeOverlay = false;
    }
  }

  function closeOverlay(): void {
    if (!overlayPauseActive) return;
    overlayPauseActive = false;
    const shouldResume = wasPlayingBeforeOverlay;
    wasPlayingBeforeOverlay = false;
    if (shouldResume) onResumePlayback?.();
  }

  function clearSelection(): void {
    if (typeof window === 'undefined') return;
    try {
      window.getSelection()?.removeAllRanges();
    } catch {}
  }

  function anchorFromRect(
    rect: Partial<DOMRect> | undefined | null,
    fallback: HTMLElement | null,
  ): { left: number; top: number; right: number; bottom: number } {
    const hasRect =
      rect &&
      typeof rect.left === 'number' &&
      typeof rect.top === 'number' &&
      (rect.width !== 0 || rect.height !== 0 || rect.left !== 0 || rect.top !== 0);
    const source = hasRect ? rect : fallback?.getBoundingClientRect?.();
    const left = Number.isFinite(source?.left) ? (source!.left as number) : 8;
    const top = Number.isFinite(source?.top) ? (source!.top as number) : 8;
    const right =
      Number.isFinite(source?.right) && source?.right !== undefined
        ? (source.right as number)
        : left;
    const bottom =
      Number.isFinite(source?.bottom) && source?.bottom !== undefined
        ? (source.bottom as number)
        : top;
    return { left, top, right, bottom };
  }

  function cueElementFromNode(node: Node | null): HTMLElement | null {
    if (!node) return null;
    const element = node.nodeType === Node.ELEMENT_NODE ? (node as Element) : node.parentElement;
    const cueEl = element?.closest<HTMLElement>('[data-cue-index]') ?? null;
    if (!cueEl || !cueContainer?.contains(cueEl)) return null;
    return cueEl;
  }

  function normalizeCueText(rawText: string): string {
    return rawText.replace(/\s+/g, ' ').trim();
  }

  function openSelectionMenuFromCurrentSelection(): boolean {
    if (typeof window === 'undefined') return false;
    const selection = window.getSelection();
    if (!selection || selection.rangeCount === 0 || selection.isCollapsed) return false;
    const rawSelection = selection.toString();
    const trimmed = rawSelection.trim();
    if (!trimmed) return false;
    const range = selection.getRangeAt(0);
    const startCueEl = cueElementFromNode(range.startContainer);
    const endCueEl = cueElementFromNode(range.endContainer);
    if (!startCueEl || !endCueEl || startCueEl !== endCueEl) return false;
    const cueIndex = Number(startCueEl.dataset.cueIndex);
    const cue = cues[cueIndex];
    if (!cue) return false;

    let charStart = 0;
    let charEnd = cue.text.length;
    try {
      const prefixRange = document.createRange();
      prefixRange.selectNodeContents(startCueEl);
      prefixRange.setEnd(range.startContainer, range.startOffset);
      const prefix = prefixRange.toString();
      const leading = rawSelection.length - rawSelection.trimStart().length;
      charStart = Math.max(0, Math.min(cue.text.length, prefix.length + leading));
      charEnd = Math.max(charStart, Math.min(cue.text.length, charStart + trimmed.length));
    } catch {}
    const selectedText = cue.text.slice(charStart, charEnd).trim() || normalizeCueText(trimmed);
    if (!selectedText) return false;
    if (cue.text.slice(charStart, charEnd).trim() !== selectedText) {
      charStart = 0;
      charEnd = cue.text.length;
    }
    const isFullCue = charStart === 0 && charEnd === cue.text.length;
    const highlightRange: AudiobookHighlightRange = isFullCue
      ? { trackIndex, startMs: cue.startMs, endMs: cue.endMs }
      : {
          trackIndex,
          startMs: cue.startMs,
          endMs: cue.endMs,
          charStart,
          charEnd,
        };
    let rect: DOMRect | undefined;
    try {
      rect =
        typeof range.getBoundingClientRect === 'function'
          ? range.getBoundingClientRect()
          : undefined;
    } catch {
      rect = undefined;
    }
    selectionMenu = {
      mode: 'selection',
      text: cue.text.slice(charStart, charEnd).trim() || selectedText,
      range: highlightRange,
      cueIndex,
      anchor: anchorFromRect(rect, startCueEl),
      color: HIGHLIGHT_COLORS[0].hex,
      note: null,
    };
    return true;
  }

  function handleCueClick(cue: AudiobookCue): void {
    const selected =
      typeof window !== 'undefined' ? (window.getSelection()?.toString().trim() ?? '') : '';
    if (selected.length > 0) return;
    if (selectionMenu) selectionMenu = null;
    onSeekCue(cue.startMs);
  }

  function handleCueMouseUp(event: MouseEvent, cueIndex: number): void {
    if (event.button !== 0) return;
    const selection = window.getSelection();
    if (!selection || selection.rangeCount === 0 || selection.isCollapsed) return;
    const rawText = selection.toString().trim();
    if (!rawText) return;
    const range = selection.getRangeAt(0);
    const cueEl = cueElementFromNode(range.startContainer);
    if (!cueEl || Number(cueEl.dataset.cueIndex) !== cueIndex) return;
    openSelectionMenuFromCurrentSelection();
  }

  function handleCueKeydown(event: KeyboardEvent, cue: AudiobookCue): void {
    if (event.target !== event.currentTarget) return;
    if (event.key !== 'Enter' && event.key !== ' ') return;
    event.preventDefault();
    handleCueClick(cue);
  }

  function openHighlightMenu(id: string, element: HTMLElement | null): void {
    const highlight = highlights.find((item) => item.id === id);
    if (!highlight) return;
    const cueIndex = cues.findIndex((cue) => cue.startMs === highlight.range.startMs);
    selectionMenu = {
      mode: 'highlight',
      highlightId: id,
      text: highlight.text,
      range: highlight.range,
      cueIndex,
      anchor: anchorFromRect(element?.getBoundingClientRect?.(), element),
      color: nearestHighlightHex(highlight.color),
      note: highlight.note ?? null,
    };
  }

  function handleHighlightClick(event: MouseEvent, id: string): void {
    event.stopPropagation();
    openHighlightMenu(id, event.currentTarget as HTMLElement | null);
  }

  function closeMenu(): void {
    selectionMenu = null;
  }

  function handleLookupOpenChange(open: boolean): void {
    if (open) openOverlay();
    else closeOverlay();
  }

  function handleMenuSelectColor(hex: string): void {
    const menu = selectionMenu;
    if (!menu) return;
    if (menu.mode === 'highlight' && menu.highlightId) {
      menu.color = hex;
      void onUpdateHighlight?.(menu.highlightId, { color: hex });
      return;
    }
    const input: AudiobookHighlightCreateInput = {
      text: menu.text,
      color: hex,
      note: null,
      range: menu.range,
    };
    closeMenu();
    clearSelection();
    void onCreateHighlight?.(input);
  }

  function handleMenuAddNote(): void {
    const menu = selectionMenu;
    if (!menu) return;
    if (menu.mode === 'highlight' && menu.highlightId) {
      const highlight = highlights.find((item) => item.id === menu.highlightId);
      editingNote = {
        mode: 'edit',
        highlightId: menu.highlightId,
        text: highlight?.text ?? menu.text,
        range: highlight?.range ?? menu.range,
        color: highlight?.color ?? menu.color,
        note: highlight?.note ?? menu.note,
      };
    } else {
      editingNote = {
        mode: 'create',
        text: menu.text,
        range: menu.range,
        color: menu.color,
        note: null,
      };
    }
    openOverlay();
  }

  function handleMenuCopy(): void {
    const text = selectionMenu?.text;
    if (text) {
      try {
        void Promise.resolve(navigator.clipboard?.writeText(text)).catch(() => {});
      } catch {}
    }
    closeMenu();
  }

  function handleMenuPlay(): void {
    const menu = selectionMenu;
    if (!menu) return;
    const startMs = menu.range.startMs;
    closeMenu();
    if (onPlayPhrase) onPlayPhrase(startMs);
    else onSeekCue(startMs);
  }

  function handleMenuDelete(): void {
    const menu = selectionMenu;
    if (!menu?.highlightId) return;
    const id = menu.highlightId;
    closeMenu();
    void onDeleteHighlight?.(id);
  }

  function handleNoteSave(note: string | null): void {
    const target = editingNote;
    if (!target) return;
    if (target.mode === 'edit' && target.highlightId) {
      void onUpdateHighlight?.(target.highlightId, { note });
      return;
    }
    const input: AudiobookHighlightCreateInput = {
      text: target.text,
      color: target.color,
      note,
      range: target.range,
    };
    clearSelection();
    void onCreateHighlight?.(input);
  }

  function handleNoteClose(): void {
    editingNote = null;
    selectionMenu = null;
    closeOverlay();
  }

  $effect(() => {
    if (typeof document === 'undefined' || cues.length === 0) return;
    const onChange = (): void => {
      if (editingNote || selectionMenu) return;
      openSelectionMenuFromCurrentSelection();
    };
    document.addEventListener('selectionchange', onChange);
    return () => document.removeEventListener('selectionchange', onChange);
  });

  $effect(() => {
    if (typeof window === 'undefined') return;
    const onMousedown = (event: MouseEvent): void => {
      if (!selectionMenu) return;
      const target = event.target as Element | null;
      if (target?.closest?.('[data-audiobook-selection-menu]')) return;
      closeMenu();
    };
    const onKeydown = (event: KeyboardEvent): void => {
      if (event.key !== 'Escape' || editingNote) return;
      if (!selectionMenu) return;
      closeMenu();
    };
    window.addEventListener('mousedown', onMousedown);
    window.addEventListener('keydown', onKeydown);
    return () => {
      window.removeEventListener('mousedown', onMousedown);
      window.removeEventListener('keydown', onKeydown);
    };
  });
</script>

<div class="mx-auto flex w-full max-w-2xl flex-col gap-4" data-testid="audiobook-player-read-along">
  {#if cues.length > 0}
    <div class="flex flex-wrap items-start justify-between gap-2">
      <div class="min-w-0">
        <p class="m-0 text-xs font-semibold tracking-[0.12em] text-(--color-text-muted) uppercase">
          {t('audiobook.player.readAlong')}
        </p>
        {#if transcriptSource}
          <p class="m-0 mt-1 max-w-xs truncate text-xs text-(--color-text-muted)">
            {transcriptSource}
          </p>
        {/if}
      </div>
      <div class="flex flex-wrap items-center gap-1.5">
        {#if batchProgress}
          <div
            data-testid="audiobook-player-batch-progress"
            class="inline-flex items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 py-1.5 text-xs font-medium text-(--color-primary)"
          >
            <LoaderCircle size={13} strokeWidth={2.2} class="animate-spin" aria-hidden="true" />
            <span class="tabular-nums">
              {t('audiobook.player.transcribingBookProgress', {
                current: Math.min(batchProgress.total, batchProgress.current + 1),
                total: batchProgress.total,
              })}
            </span>
            {#if onCancelBatchTranscription}
              <button
                type="button"
                data-testid="audiobook-player-batch-cancel"
                disabled={batchProgress.cancelled}
                onclick={onCancelBatchTranscription}
                class="ml-1 cursor-pointer rounded-full border border-(--audiobook-glass-border) px-2 py-0.5 text-[11px] font-medium text-(--color-secondary) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none disabled:cursor-wait disabled:opacity-60"
              >
                {batchProgress.cancelled
                  ? t('audiobook.player.cancellingTranscription')
                  : t('audiobook.player.cancelBatchTranscription')}
              </button>
            {/if}
          </div>
        {:else if onTranscribeWholeBook}
          <button
            type="button"
            data-testid="audiobook-player-transcribe-whole-book"
            disabled={isGeneratingTranscript}
            onclick={onTranscribeWholeBook}
            class="inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 py-1.5 text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none disabled:cursor-wait disabled:opacity-60"
          >
            <Sparkles size={13} strokeWidth={2} aria-hidden="true" />
            <span>{wholeBookLabel}</span>
          </button>
        {/if}
        <label
          class="inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 py-1.5 text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover)"
        >
          <input
            type="file"
            accept=".vtt,.srt,.txt,text/vtt,text/plain"
            class="sr-only"
            data-testid="audiobook-player-transcript-input"
            onchange={handleTranscriptInput}
          />
          <Upload size={14} strokeWidth={2} aria-hidden="true" />
          <span>{t('audiobook.player.importTranscript')}</span>
        </label>
      </div>
    </div>
  {/if}

  {#if transcriptError}
    <p
      role="alert"
      class="m-0 rounded-xl border border-(--color-danger)/30 bg-(--audiobook-tile) px-3 py-2 text-xs text-(--color-danger)"
    >
      {transcriptError === 'EMPTY_TRANSCRIPT'
        ? t('audiobook.player.transcriptEmpty')
        : t('audiobook.player.transcriptReadFailed')}
    </p>
  {/if}

  {#if linkedEpub}
    <div
      class="flex flex-wrap items-center gap-2 rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3.5 py-2.5"
      data-testid="audiobook-player-epub-link"
    >
      <BookOpen
        size={14}
        strokeWidth={2}
        class="shrink-0 text-(--audiobook-accent)"
        aria-hidden="true"
      />
      <span
        data-testid="audiobook-player-linked-epub-badge"
        class="min-w-0 flex-1 truncate text-xs font-medium text-(--color-primary)"
      >
        {t('audiobook.player.linkedEpub', { title: linkedEpub.title })}
      </span>
      {#if onSwitchToReading}
        <button
          type="button"
          data-testid="audiobook-player-switch-to-reading"
          onclick={onSwitchToReading}
          class="cursor-pointer rounded-full bg-(--audiobook-accent) px-3 py-1 text-xs font-semibold text-(--audiobook-accent-ink) transition-transform hover:scale-[1.03] focus-visible:outline-none"
        >
          {t('audiobook.player.switchToReading')}
        </button>
      {/if}
      {#if onUnlinkEpub}
        <button
          type="button"
          data-testid="audiobook-player-unlink-epub"
          onclick={onUnlinkEpub}
          class="cursor-pointer rounded-full border border-(--audiobook-glass-border) px-2.5 py-1 text-xs font-medium text-(--color-secondary) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none"
        >
          {t('audiobook.player.unlinkEpub')}
        </button>
      {/if}
    </div>
  {/if}

  {#if showEpubPicker && !linkedEpub}
    <div
      data-testid="audiobook-player-epub-picker"
      class="rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-3 py-2.5"
    >
      <p class="m-0 mb-2 text-xs font-semibold text-(--color-primary)">
        {t('audiobook.player.epubPickerTitle')}
      </p>
      {#if epubCandidates.length === 0}
        <p class="m-0 text-xs text-(--color-text-muted)">
          {t('audiobook.player.noEpubCandidates')}
        </p>
      {:else}
        <ul class="m-0 flex max-h-52 list-none flex-col gap-1 overflow-y-auto p-0">
          {#each epubCandidates as candidate (candidate.id)}
            <li>
              <button
                type="button"
                data-testid={`audiobook-player-epub-candidate-${candidate.id}`}
                onclick={() => handlePickEpub(candidate.id)}
                class="flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-xs text-(--color-secondary) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none"
              >
                <span class="truncate font-medium">{candidate.title}</span>
                {#if candidate.author}
                  <span class="shrink-0 text-(--color-text-muted)">{candidate.author}</span>
                {/if}
              </button>
            </li>
          {/each}
        </ul>
      {/if}
    </div>
  {/if}

  {#if cues.length > 0}
    <div
      data-testid="audiobook-transcript-search"
      class="flex flex-wrap items-center gap-1.5 rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-2.5 py-1.5"
    >
      <Search
        size={14}
        strokeWidth={2}
        class="shrink-0 text-(--color-text-muted)"
        aria-hidden="true"
      />
      <input
        type="search"
        bind:value={searchQuery}
        onkeydown={handleSearchKeydown}
        placeholder={t('audiobook.player.searchTranscriptPlaceholder')}
        aria-label={t('audiobook.player.searchTranscriptPlaceholder')}
        data-testid="audiobook-transcript-search-input"
        class="min-w-0 flex-1 bg-transparent text-xs text-(--color-primary) placeholder:text-(--color-text-muted) focus:outline-none"
      />
      {#if isSearchActive}
        <span
          data-testid="audiobook-transcript-search-count"
          class="shrink-0 text-[11px] font-medium tabular-nums text-(--color-text-muted)"
        >
          {#if matchingCueIndices.length > 0}
            {searchMatchCursor + 1}/{matchingCueIndices.length} · {searchCountLabel}
          {:else}
            {searchCountLabel}
          {/if}
        </span>
        <div class="flex shrink-0 items-center gap-0.5">
          <button
            type="button"
            data-testid="audiobook-transcript-search-prev"
            disabled={matchingCueIndices.length === 0}
            onclick={() => stepSearchMatch(-1)}
            aria-label={t('audiobook.player.searchPrevMatch')}
            title={t('audiobook.player.searchPrevMatch')}
            class="inline-flex size-6 cursor-pointer items-center justify-center rounded-full text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none disabled:cursor-default disabled:opacity-40"
          >
            <ChevronUp size={14} strokeWidth={2} aria-hidden="true" />
          </button>
          <button
            type="button"
            data-testid="audiobook-transcript-search-next"
            disabled={matchingCueIndices.length === 0}
            onclick={() => stepSearchMatch(1)}
            aria-label={t('audiobook.player.searchNextMatch')}
            title={t('audiobook.player.searchNextMatch')}
            class="inline-flex size-6 cursor-pointer items-center justify-center rounded-full text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none disabled:cursor-default disabled:opacity-40"
          >
            <ChevronDown size={14} strokeWidth={2} aria-hidden="true" />
          </button>
          <button
            type="button"
            data-testid="audiobook-transcript-search-clear"
            onclick={() => (searchQuery = '')}
            aria-label={t('audiobook.player.searchTranscriptClear')}
            title={t('audiobook.player.searchTranscriptClear')}
            class="inline-flex size-6 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none"
          >
            <X size={13} strokeWidth={2} aria-hidden="true" />
          </button>
        </div>
      {/if}
    </div>

    {#snippet searchMarkedText(text: string)}
      {#if isSearchActive}
        {#each splitTextBySearchQuery(text, trimmedSearchQuery) as segment, segIndex (segIndex)}
          {#if segment.match}<mark
              data-testid="audiobook-transcript-search-mark"
              class="rounded-xs bg-amber-300/45 px-0.5 text-inherit">{segment.text}</mark
            >{:else}{segment.text}{/if}
        {/each}
      {:else}{text}{/if}
    {/snippet}

    {#snippet wordPart(part: KaraokePart, activeCue: boolean, activeWord: number)}
      {#if activeCue && part.wordIndex !== null}
        {@const state = karaokeState(part.wordIndex, activeWord)}
        <span
          data-word-index={part.wordIndex}
          data-karaoke-state={state}
          data-testid={part.isWholeWord ? `audiobook-karaoke-word-${part.wordIndex}` : undefined}
          style={karaokeWordStyle(state)}
          class="transition-[opacity,background-color,box-shadow] duration-150"
          >{@render searchMarkedText(part.text)}</span
        >
      {:else}{@render searchMarkedText(part.text)}{/if}
    {/snippet}

    {#if isSearchActive && visibleCues.length === 0}
      <p
        data-testid="audiobook-transcript-search-empty"
        class="m-0 rounded-2xl border border-dashed border-(--audiobook-glass-border) bg-(--audiobook-tile) px-4 py-5 text-center text-xs text-(--color-text-muted)"
      >
        {t('audiobook.player.searchNoMatches')}
      </p>
    {:else}
      <div
        bind:this={cueContainer}
        class="flex flex-col gap-1.5"
        data-testid="audiobook-player-cues"
      >
        {#each visibleCues as { cue, index } (index)}
          {@const active = index === activeCueIndex}
          {@const isCurrentSearchMatch = isSearchActive && index === currentSearchCueIndex}
          {@const words = active ? (resolvedCueWords[index] ?? []) : []}
          {@const groups = buildKaraokeGroups(cue.text, highlights, trackIndex, cue.startMs, words)}
          <div
            role="button"
            tabindex="0"
            data-testid={`audiobook-player-cue-${index}`}
            data-cue-index={index}
            data-active={active ? 'true' : 'false'}
            data-karaoke-active={active ? 'true' : 'false'}
            data-search-match={isSearchActive ? 'true' : undefined}
            data-search-current={isCurrentSearchMatch ? 'true' : undefined}
            aria-current={active ? 'true' : undefined}
            onclick={() => handleCueClick(cue)}
            onkeydown={(event) => handleCueKeydown(event, cue)}
            onmouseup={(event) => handleCueMouseUp(event, index)}
            style={active
              ? 'background: color-mix(in srgb, var(--audiobook-accent) 20%, transparent); border-color: color-mix(in srgb, var(--audiobook-accent) 45%, transparent); box-shadow: inset 3px 0 0 0 var(--audiobook-accent);'
              : isCurrentSearchMatch
                ? 'background: color-mix(in srgb, var(--audiobook-accent) 10%, transparent); border-color: color-mix(in srgb, var(--audiobook-accent) 40%, transparent);'
                : undefined}
            class="cursor-pointer rounded-2xl border px-3.5 py-3 text-left text-sm leading-relaxed transition-colors focus-visible:outline-none {active
              ? 'text-(--color-primary)'
              : isCurrentSearchMatch
                ? 'text-(--color-primary)'
                : 'border-transparent text-(--color-secondary) hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary)'}"
          >
            {#each groups as group (group.key)}{#if group.highlight}<button
                  type="button"
                  data-testid={`audiobook-saved-highlight-${group.highlight.id}`}
                  data-highlight-id={group.highlight.id}
                  data-saved-highlight="true"
                  onclick={(event) => handleHighlightClick(event, group.highlight!.id)}
                  style="background-color: color-mix(in srgb, {group.highlight
                    .color} 48%, transparent); color: inherit; font: inherit;"
                  class="inline cursor-pointer rounded-sm border-none px-0.5 transition-shadow hover:brightness-105 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
                  >{#each group.parts as part (part.key)}{@render wordPart(
                      part,
                      active,
                      activeWordIndex,
                    )}{/each}</button
                >{:else}{#each group.parts as part (part.key)}{@render wordPart(
                    part,
                    active,
                    activeWordIndex,
                  )}{/each}{/if}{/each}
          </div>
        {/each}
      </div>
    {/if}
    {#if autoScrollPaused}
      <div class="pointer-events-none sticky bottom-2 z-20 flex justify-center">
        <button
          type="button"
          data-testid="audiobook-follow-voice"
          onclick={handleFollowVoice}
          class="pointer-events-auto inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-glass-strong) px-3.5 py-1.5 text-xs font-medium text-(--color-primary) shadow-lg backdrop-blur-xl transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
        >
          <Headphones size={14} strokeWidth={2} aria-hidden="true" />
          {t('audiobook.player.followVoice')}
        </button>
      </div>
    {/if}
  {:else}
    <div class="flex flex-col gap-3" data-testid="audiobook-player-follow-along">
      {#if linkedEpub}
        <div
          data-testid="audiobook-player-linked-epub-panel"
          class="flex flex-col gap-2 rounded-(--radius-2xl) border border-(--audiobook-glass-border) bg-(--audiobook-tile) p-5"
        >
          <p
            class="m-0 text-xs font-semibold tracking-[0.12em] text-(--color-text-muted) uppercase"
          >
            {t('audiobook.player.linkedEpubReadAlong', { title: linkedEpub.title })}
          </p>
          {#if epubChapterTitle}
            <p class="m-0 text-sm font-semibold text-(--color-primary)">{epubChapterTitle}</p>
          {/if}
          {#if epubChapterLoading}
            <p role="status" class="m-0 text-sm text-(--color-text-muted)">
              {t('audiobook.player.epubChapterLoading')}
            </p>
          {:else if epubChapterError}
            <p role="alert" class="m-0 text-sm text-(--color-danger)">
              {t('audiobook.player.epubChapterError')}
            </p>
          {:else if epubChapterText}
            <div
              data-testid="audiobook-player-linked-epub-text"
              class="max-h-72 overflow-y-auto text-sm leading-relaxed whitespace-pre-line text-(--color-secondary)"
            >
              {epubChapterText}
            </div>
          {/if}
        </div>
      {/if}

      <!-- Primary local transcription card (single solid-border surface) -->
      <div
        class="flex flex-col gap-4 rounded-(--radius-2xl) border border-(--audiobook-glass-border) bg-(--audiobook-tile) p-5 text-left"
      >
        <div class="flex items-start justify-between gap-3">
          <div class="min-w-0">
            <h3 class="m-0 text-sm font-semibold text-(--color-primary)">
              {t('audiobook.player.autoTranscriptTitle')}
            </h3>
            <p class="m-0 mt-1 text-xs text-(--color-text-muted)">
              {t('audiobook.player.autoTranscriptSubtitle')}
            </p>
          </div>
          {#if isDownloadingRuntime}
            <span
              data-testid="audiobook-player-runtime-downloading"
              class="inline-flex shrink-0 items-center gap-1.5 rounded-full border border-white/10 bg-white/6 px-2.5 py-1 text-[11px] font-medium text-(--color-secondary)"
            >
              <LoaderCircle size={11} strokeWidth={2.2} class="animate-spin" aria-hidden="true" />
              {t('audiobook.player.runtimeStatusDownloading')}
              {runtimePercent}%
            </span>
          {:else if isDownloadingModel}
            <span
              data-testid="audiobook-player-model-downloading"
              class="inline-flex shrink-0 items-center gap-1.5 rounded-full border border-white/10 bg-white/6 px-2.5 py-1 text-[11px] font-medium text-(--color-secondary)"
            >
              <LoaderCircle size={11} strokeWidth={2.2} class="animate-spin" aria-hidden="true" />
              {t('audiobook.player.modelStatusDownloading')}
            </span>
          {:else if isReadyToTranscribe}
            <span
              data-testid="audiobook-player-model-ready"
              class="inline-flex shrink-0 items-center gap-1.5 rounded-full border border-emerald-400/25 bg-emerald-500/10 px-2.5 py-1 text-[11px] font-medium text-emerald-300"
            >
              <span class="size-1.5 rounded-full bg-emerald-400" aria-hidden="true"></span>
              {t('audiobook.player.modelAndRuntimeReady')}
            </span>
          {:else}
            <span
              class="inline-flex shrink-0 items-center gap-1.5 rounded-full border border-white/10 bg-white/5 px-2.5 py-1 text-[11px] font-medium text-(--color-text-muted)"
            >
              {t('audiobook.player.modelNeedsDownload')}
            </span>
          {/if}
        </div>

        {#if isTranscribingAny}
          <div
            data-testid={batchProgress
              ? 'audiobook-player-batch-progress'
              : 'audiobook-player-single-progress'}
            class="flex flex-col gap-2.5 rounded-2xl border border-white/10 bg-(--audiobook-glass) p-3.5"
          >
            <div class="flex items-center justify-between gap-2">
              <div class="flex min-w-0 items-center gap-2">
                <LoaderCircle
                  size={15}
                  strokeWidth={2.2}
                  class="shrink-0 animate-spin text-(--audiobook-accent)"
                  aria-hidden="true"
                />
                <div class="min-w-0">
                  <p class="m-0 truncate text-xs font-semibold text-(--color-primary) tabular-nums">
                    {#if batchProgress}
                      {t('audiobook.player.transcribingBookProgress', {
                        current: Math.min(batchProgress.total, batchProgress.current + 1),
                        total: batchProgress.total,
                      })}
                    {:else}
                      {t('audiobook.player.transcribingChapterProgress')}
                    {/if}
                  </p>
                  {#if currentChapterTitle || activeModelLabel}
                    <p class="m-0 mt-0.5 truncate text-[11px] text-(--color-text-muted)">
                      {[currentChapterTitle, activeModelLabel].filter(Boolean).join(' · ')}
                    </p>
                  {/if}
                </div>
              </div>
              {#if batchProgress && onCancelBatchTranscription}
                <button
                  type="button"
                  data-testid="audiobook-player-batch-cancel"
                  disabled={batchProgress.cancelled}
                  onclick={onCancelBatchTranscription}
                  class="shrink-0 cursor-pointer rounded-full border border-white/15 bg-white/6 px-3 py-1 text-xs font-medium text-(--color-primary) transition-colors hover:bg-white/12 focus-visible:outline-none disabled:cursor-wait disabled:opacity-60"
                >
                  {batchProgress.cancelled
                    ? t('audiobook.player.cancellingTranscription')
                    : t('audiobook.player.cancelBatchTranscription')}
                </button>
              {:else if isGeneratingTranscript && onCancelTranscript}
                <button
                  type="button"
                  data-testid="audiobook-player-single-cancel"
                  disabled={isCancellingTranscript}
                  onclick={onCancelTranscript}
                  class="shrink-0 cursor-pointer rounded-full border border-white/15 bg-white/6 px-3 py-1 text-xs font-medium text-(--color-primary) transition-colors hover:bg-white/12 focus-visible:outline-none disabled:cursor-wait disabled:opacity-60"
                >
                  {isCancellingTranscript
                    ? t('audiobook.player.cancellingTranscription')
                    : t('audiobook.player.cancelBatchTranscription')}
                </button>
              {/if}
            </div>
            <div class="h-1.5 w-full overflow-hidden rounded-full bg-white/10">
              {#if batchProgress}
                <div
                  class="h-full rounded-full bg-(--audiobook-accent) transition-[width] duration-300 ease-out"
                  style={`width: ${Math.max(8, batchProgressPercent)}%;`}
                ></div>
              {:else}
                <div class="h-full w-2/5 animate-pulse rounded-full bg-(--audiobook-accent)"></div>
              {/if}
            </div>
          </div>
        {:else}
          <div class="flex flex-wrap items-center gap-2">
            <button
              type="button"
              data-testid="audiobook-player-generate-transcript"
              onclick={handleGenerateClick}
              class="inline-flex cursor-pointer items-center gap-1.5 rounded-full bg-(--audiobook-accent) px-4 py-2 text-xs font-semibold text-(--audiobook-accent-ink) transition-transform hover:scale-[1.02] focus-visible:outline-none"
            >
              <Sparkles size={14} strokeWidth={2} aria-hidden="true" />
              {t('audiobook.player.transcribeThisChapter')}
            </button>
            {#if onTranscribeWholeBook}
              <button
                type="button"
                data-testid="audiobook-player-transcribe-whole-book"
                onclick={onTranscribeWholeBook}
                class="inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-3.5 py-2 text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
              >
                <Sparkles size={13} strokeWidth={2} aria-hidden="true" />
                {wholeBookLabel}
              </button>
            {/if}
          </div>
        {/if}

        {#if transcriptionModels.length > 0 && onSelectTranscriptionModel}
          <div
            class="flex flex-wrap items-center justify-between gap-2 border-t border-white/8 pt-3"
          >
            <select
              aria-label={t('audiobook.player.selectTranscriptionModel')}
              data-testid="audiobook-player-transcription-model-select"
              value={activeModelId ?? transcriptionModels[0]?.id ?? ''}
              disabled={isTranscribingAny}
              onchange={(event) =>
                onSelectTranscriptionModel((event.currentTarget as HTMLSelectElement).value)}
              class="max-w-full cursor-pointer rounded-xl border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-3 py-1.5 text-xs text-(--color-primary) focus-visible:outline-none disabled:cursor-not-allowed disabled:opacity-60"
            >
              {#each transcriptionModels as model (model.id)}
                <option value={model.id}>
                  {model.label} · ~{formatTranscriptionModelSize(model.approxSizeBytes)}
                </option>
              {/each}
            </select>
          </div>
        {:else if activeModelLabel}
          <p class="m-0 text-[11px] text-(--color-text-muted)">
            {t('audiobook.player.activeTranscriptionModel', { model: activeModelLabel })}
          </p>
        {/if}

        {#if showModelGuide && !activeModelInstalled}
          <div
            role="status"
            data-testid="audiobook-player-transcript-model-guide"
            class="rounded-xl border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-3 py-2.5"
          >
            <p class="m-0 text-xs text-(--color-secondary)">
              {t('audiobook.player.transcriptModelNotInstalled')}
            </p>
            {#if onRequestModelSetup}
              <button
                type="button"
                data-testid="audiobook-player-open-transcription-settings"
                onclick={onRequestModelSetup}
                class="mt-2 cursor-pointer rounded-full border border-(--audiobook-glass-border) px-3 py-1.5 text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
              >
                {t('audiobook.player.openTranscriptionSettings')}
              </button>
            {/if}
          </div>
        {/if}

        {#if transcriptionError}
          <p
            role="alert"
            data-testid="audiobook-player-transcription-error"
            class="m-0 rounded-xl border border-(--color-danger)/30 bg-(--audiobook-glass) px-3 py-2 text-xs text-(--color-danger)"
          >
            {t('audiobook.player.transcriptionFailed')}
            {transcriptionError}
          </p>
        {/if}
      </div>

      <!-- Compact alternative actions row (Link EPUB + Import .vtt/.srt) -->
      <div class="grid grid-cols-2 gap-2" data-testid="audiobook-player-epub-link">
        {#if !linkedEpub && onLinkEpub}
          <button
            type="button"
            data-testid="audiobook-player-link-epub"
            onclick={() => (showEpubPicker = !showEpubPicker)}
            class="inline-flex cursor-pointer items-center justify-center gap-1.5 rounded-xl border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 py-2 text-xs font-medium text-(--color-secondary) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none"
          >
            <BookOpen size={14} strokeWidth={1.9} aria-hidden="true" />
            <span>{t('audiobook.player.linkEpub')}</span>
          </button>
        {/if}
        <label
          class="inline-flex cursor-pointer items-center justify-center gap-1.5 rounded-xl border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 py-2 text-xs font-medium text-(--color-secondary) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) {linkedEpub ||
          !onLinkEpub
            ? 'col-span-2'
            : ''}"
        >
          <input
            type="file"
            accept=".vtt,.srt,.txt,text/vtt,text/plain"
            class="sr-only"
            data-testid="audiobook-player-transcript-input"
            onchange={handleTranscriptInput}
          />
          <Upload size={14} strokeWidth={1.9} aria-hidden="true" />
          <span>{t('audiobook.player.importTranscript')}</span>
        </label>
      </div>

      <!-- Chapter notes (collapsible if real text) or discrete footer source link if URL-only -->
      {#if hasRealNotes}
        <details
          data-testid="audiobook-player-chapter-notes"
          class="rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-tile)/60 px-4 py-3 text-left"
        >
          <summary
            class="cursor-pointer list-none text-xs font-semibold tracking-[0.08em] text-(--color-text-muted) uppercase select-none hover:text-(--color-primary)"
          >
            {t('audiobook.player.chapterNotes')}
          </summary>
          <p
            class="m-0 mt-2.5 text-xs leading-relaxed whitespace-pre-line text-(--color-secondary)"
          >
            {trimmedDescription}
          </p>
        </details>
      {:else if urlOnlyDescription}
        <div class="flex justify-center pt-1">
          <a
            href={urlOnlyDescription.href}
            target="_blank"
            rel="noopener noreferrer"
            data-testid="audiobook-player-source-link"
            class="inline-flex items-center gap-1 text-xs text-(--color-text-muted) transition-colors hover:text-(--color-primary)"
          >
            <span>{t('audiobook.player.sourceLink', { host: urlOnlyDescription.host })}</span>
            <ExternalLink size={11} strokeWidth={2} aria-hidden="true" />
          </a>
        </div>
      {/if}
    </div>
  {/if}

  {#if selectionMenu}
    <AudiobookSelectionMenu
      {t}
      selectedText={selectionMenu.text}
      anchor={selectionMenu.anchor}
      mode={selectionMenu.mode}
      currentColor={selectionMenu.color}
      currentNote={selectionMenu.note}
      onSelectColor={handleMenuSelectColor}
      onAddNote={handleMenuAddNote}
      {onTranslate}
      {onDefine}
      {onChangeLanguages}
      {onAddToDictionary}
      onCopy={handleMenuCopy}
      onPlayPhrase={handleMenuPlay}
      onDelete={selectionMenu.mode === 'highlight' ? handleMenuDelete : undefined}
      onClose={closeMenu}
      onLookupOpenChange={handleLookupOpenChange}
    />
  {/if}

  <NoteEditorModal
    open={editingNote !== null}
    note={editingNote?.note ?? null}
    highlightText={editingNote?.text ?? null}
    highlightColor={editingNote?.color ?? null}
    onSave={handleNoteSave}
    onClose={handleNoteClose}
    {t}
  />
</div>
