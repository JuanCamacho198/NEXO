<script lang="ts">
  import LoaderCircle from 'lucide-svelte/icons/loader-circle';
  import Sparkles from 'lucide-svelte/icons/sparkles';
  import Upload from 'lucide-svelte/icons/upload';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import { findActiveCueIndex, type AudiobookCue } from './audiobookCueParser';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    t,
    cues,
    positionMs,
    description,
    transcriptSource,
    transcriptError,
    isGeneratingTranscript = false,
    transcriptionError = null,
    activeModelLabel = null,
    activeModelInstalled = false,
    runtimeReady = false,
    isDownloadingRuntime = false,
    runtimePercent = 0,
    isDownloadingModel = false,
    linkedEpub = null,
    epubCandidates = [],
    epubChapterText = null,
    epubChapterTitle = null,
    epubChapterLoading = false,
    epubChapterError = null,
    onSeekCue,
    onTranscriptFile,
    onGenerateTranscript = () => {},
    onRequestModelSetup = undefined,
    onLinkEpub = undefined,
    onUnlinkEpub = undefined,
    onSwitchToReading = undefined,
  }: {
    t: Translate;
    cues: AudiobookCue[];
    positionMs: number;
    description: string | null;
    transcriptSource: string | null;
    transcriptError: string | null;
    isGeneratingTranscript?: boolean;
    transcriptionError?: string | null;
    activeModelLabel?: string | null;
    activeModelInstalled?: boolean;
    runtimeReady?: boolean;
    isDownloadingRuntime?: boolean;
    runtimePercent?: number;
    isDownloadingModel?: boolean;
    linkedEpub?: { id: string; title: string } | null;
    epubCandidates?: ReadonlyArray<{ id: string; title: string; author?: string | null }>;
    epubChapterText?: string | null;
    epubChapterTitle?: string | null;
    epubChapterLoading?: boolean;
    epubChapterError?: string | null;
    onSeekCue: (startMs: number) => void;
    onTranscriptFile: (file: File) => void;
    onGenerateTranscript?: () => void;
    onRequestModelSetup?: () => void;
    onLinkEpub?: (epubBookId: string) => void;
    onUnlinkEpub?: () => void;
    onSwitchToReading?: () => void;
  } = $props();

  const activeCueIndex = $derived(findActiveCueIndex(cues, positionMs));
  let reducedMotion = $state(false);
  let cueContainer: HTMLDivElement | undefined = $state();
  let showModelGuide = $state(false);
  let showEpubPicker = $state(false);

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

  $effect(() => {
    const index = activeCueIndex;
    if (index < 0 || !cueContainer) return;
    const item = cueContainer.querySelector<HTMLElement>(
      `[data-testid="audiobook-player-cue-${index}"]`,
    );
    item?.scrollIntoView?.({
      behavior: reducedMotion ? 'auto' : 'smooth',
      block: 'center',
    });
  });

  function handleTranscriptInput(event: Event): void {
    const input = event.currentTarget as HTMLInputElement;
    const file = input.files?.[0];
    if (file) onTranscriptFile(file);
    input.value = '';
  }
</script>

<div class="mx-auto flex w-full max-w-2xl flex-col gap-4" data-testid="audiobook-player-read-along">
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
    <label
      class="inline-flex cursor-pointer items-center gap-1.5 rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 py-1.5 text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover)"
    >
      <input
        type="file"
        accept=".vtt,.txt,text/vtt,text/plain"
        class="sr-only"
        data-testid="audiobook-player-transcript-input"
        onchange={handleTranscriptInput}
      />
      <Upload size={14} strokeWidth={2} aria-hidden="true" />
      <span>{t('audiobook.player.loadTranscript')}</span>
    </label>
  </div>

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

  <div
    class="flex flex-wrap items-center gap-2 rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-3 py-2"
    data-testid="audiobook-player-epub-link"
  >
    {#if linkedEpub}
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
          class="cursor-pointer rounded-full bg-(--audiobook-accent) px-3 py-1.5 text-xs font-semibold text-(--audiobook-accent-ink) transition-transform hover:scale-[1.03] focus-visible:outline-none"
        >
          {t('audiobook.player.switchToReading')}
        </button>
      {/if}
      {#if onUnlinkEpub}
        <button
          type="button"
          data-testid="audiobook-player-unlink-epub"
          onclick={onUnlinkEpub}
          class="cursor-pointer rounded-full border border-(--audiobook-glass-border) px-3 py-1.5 text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
        >
          {t('audiobook.player.unlinkEpub')}
        </button>
      {/if}
    {:else if onLinkEpub}
      <button
        type="button"
        data-testid="audiobook-player-link-epub"
        onclick={() => (showEpubPicker = !showEpubPicker)}
        class="cursor-pointer rounded-full border border-(--audiobook-glass-border) px-3 py-1.5 text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
      >
        {t('audiobook.player.linkEpub')}
      </button>
    {/if}
  </div>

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
    <div bind:this={cueContainer} class="flex flex-col gap-1.5" data-testid="audiobook-player-cues">
      {#each cues as cue, index (index)}
        {@const active = index === activeCueIndex}
        <button
          type="button"
          data-testid={`audiobook-player-cue-${index}`}
          data-active={active ? 'true' : 'false'}
          aria-current={active ? 'true' : undefined}
          onclick={() => onSeekCue(cue.startMs)}
          style={active
            ? 'background: color-mix(in srgb, var(--audiobook-accent) 20%, transparent); border-color: color-mix(in srgb, var(--audiobook-accent) 45%, transparent);'
            : undefined}
          class="cursor-pointer rounded-2xl border px-3.5 py-3 text-left text-sm leading-relaxed transition-colors focus-visible:outline-none {active
            ? 'font-medium text-(--color-primary)'
            : 'border-transparent text-(--color-secondary) hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary)'}"
        >
          {cue.text}
        </button>
      {/each}
    </div>
  {:else}
    <div
      class="rounded-(--radius-2xl) border border-dashed border-(--audiobook-glass-border) bg-(--audiobook-tile) px-5 py-6"
      data-testid="audiobook-player-follow-along"
    >
      {#if linkedEpub}
        <div data-testid="audiobook-player-linked-epub-panel" class="flex flex-col gap-2">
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
          {:else if description && description.trim() !== ''}
            <p class="m-0 text-sm leading-relaxed whitespace-pre-line text-(--color-secondary)">
              {description}
            </p>
          {/if}
        </div>
      {:else}
        <p class="m-0 text-xs font-semibold tracking-[0.12em] text-(--color-text-muted) uppercase">
          {t('audiobook.player.chapterNotes')}
        </p>
        {#if description && description.trim() !== ''}
          <p class="m-0 mt-2 text-sm leading-relaxed whitespace-pre-line text-(--color-secondary)">
            {description}
          </p>
        {:else}
          <p class="m-0 mt-2 text-sm text-(--color-text-muted)">
            {t('audiobook.player.noTranscript')}
          </p>
          <div aria-hidden="true" class="mt-5 flex flex-col gap-2.5">
            <span class="h-2.5 w-full rounded-full bg-(--audiobook-wave-muted)"></span>
            <span class="h-2.5 w-11/12 rounded-full bg-(--audiobook-wave-muted)"></span>
            <span class="h-2.5 w-4/5 rounded-full bg-(--audiobook-wave-muted)"></span>
            <span class="h-2.5 w-2/3 rounded-full bg-(--audiobook-wave-muted)"></span>
          </div>
        {/if}
      {/if}
      <p class="m-0 mt-4 text-xs text-(--color-text-muted)">
        {t('audiobook.player.followAlongHint')}
      </p>

      <div
        class="mt-5 flex flex-col gap-2 border-t border-(--audiobook-glass-border) pt-4 text-left"
      >
        <div class="flex flex-wrap items-center gap-2">
          <button
            type="button"
            data-testid="audiobook-player-generate-transcript"
            disabled={isGeneratingTranscript}
            onclick={handleGenerateClick}
            class="inline-flex cursor-pointer items-center gap-1.5 rounded-full bg-(--audiobook-accent) px-3.5 py-2 text-xs font-semibold text-(--audiobook-accent-ink) transition-transform hover:scale-[1.03] focus-visible:outline-none disabled:cursor-wait disabled:opacity-60"
          >
            {#if isGeneratingTranscript}
              <LoaderCircle size={14} strokeWidth={2.2} class="animate-spin" aria-hidden="true" />
              {t('audiobook.player.generatingTranscript')}
            {:else}
              <Sparkles size={14} strokeWidth={2} aria-hidden="true" />
              {t('audiobook.player.generateTranscript')}
            {/if}
          </button>
          {#if activeModelLabel}
            <span class="text-micro text-(--color-text-muted)">
              {t('audiobook.player.activeTranscriptionModel', { model: activeModelLabel })}
            </span>
          {/if}
          {#if isDownloadingRuntime}
            <span
              data-testid="audiobook-player-runtime-downloading"
              class="text-micro font-medium text-(--color-text-muted)"
            >
              {t('audiobook.player.runtimeStatusDownloading')}
              {runtimePercent}%
            </span>
          {:else if runtimeReady}
            <span
              data-testid="audiobook-player-runtime-ready"
              class="text-micro font-medium text-(--color-success)"
            >
              {t('audiobook.player.runtimeStatusReady')}
            </span>
          {/if}
          {#if activeModelInstalled}
            <span
              data-testid="audiobook-player-model-ready"
              class="text-micro font-medium text-(--color-success)"
            >
              {t('audiobook.player.modelStatusReady')}
            </span>
          {:else if isDownloadingModel}
            <span
              data-testid="audiobook-player-model-downloading"
              class="text-micro font-medium text-(--color-text-muted)"
            >
              {t('audiobook.player.modelStatusDownloading')}
            </span>
          {/if}
        </div>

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
            class="m-0 rounded-xl border border-(--color-danger)/30 bg-(--audiobook-tile) px-3 py-2 text-xs text-(--color-danger)"
          >
            {t('audiobook.player.transcriptionFailed')}
            {transcriptionError}
          </p>
        {/if}
      </div>
    </div>
  {/if}
</div>
