<script lang="ts">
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
    onSeekCue,
    onTranscriptFile,
  }: {
    t: Translate;
    cues: AudiobookCue[];
    positionMs: number;
    description: string | null;
    transcriptSource: string | null;
    transcriptError: string | null;
    onSeekCue: (startMs: number) => void;
    onTranscriptFile: (file: File) => void;
  } = $props();

  const activeCueIndex = $derived(findActiveCueIndex(cues, positionMs));
  let reducedMotion = $state(false);
  let cueContainer: HTMLDivElement | undefined = $state();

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
      <p class="m-0 mt-4 text-xs text-(--color-text-muted)">
        {t('audiobook.player.followAlongHint')}
      </p>
    </div>
  {/if}
</div>
