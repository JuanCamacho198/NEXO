<script lang="ts">
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import { formatTrackDuration } from '$lib/shared/books/audiobookFormat';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    positionMs,
    durationMs,
    progressPercent,
    elapsedLabel,
    remainingLabel,
    isPlaying,
    t,
    onScrub,
  }: {
    positionMs: number;
    durationMs: number;
    progressPercent: number;
    elapsedLabel: string;
    remainingLabel: string;
    isPlaying: boolean;
    t: Translate;
    onScrub: (event: Event) => void;
  } = $props();

  const BAR_COUNT = 48;
  const BAR_HEIGHTS = Array.from({ length: BAR_COUNT }, (_, index) => {
    const primary = Math.abs(Math.sin((index + 1) * 0.63) * Math.cos(index * 0.27 + 0.4));
    const detail = Math.abs(Math.sin(index * 1.17 + 0.8));
    return Math.round(26 + 56 * primary + 12 * detail);
  });

  const chapterProgress = $derived(
    durationMs > 0 ? Math.min(1, Math.max(0, positionMs / durationMs)) : 0,
  );
  const activeBars = $derived(Math.round(chapterProgress * BAR_COUNT));
  const scrubberMax = $derived(Math.max(1, Math.round(durationMs)));
  let reducedMotion = $state(false);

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

  const animateBars = $derived(isPlaying && !reducedMotion);
</script>

<div class="flex w-full flex-col gap-2.5" data-testid="audiobook-player-waveform-section">
  <div
    class="flex h-14 items-center justify-between gap-0.5 rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-3 py-2.5 backdrop-blur-xl"
    data-testid="audiobook-player-waveform"
    aria-hidden="true"
  >
    {#each BAR_HEIGHTS as height, index (index)}
      {@const active = index < activeBars}
      <span
        class="min-w-0.5 flex-1 origin-center rounded-full transition-[height,background-color] duration-300 {active
          ? 'bg-(--audiobook-accent)'
          : 'bg-(--audiobook-wave-muted)'} {active && animateBars
          ? 'animate-[audiobook-wave-pulse_1.5s_ease-in-out_infinite]'
          : ''}"
        style={`height: ${height}%; animation-delay: ${(index % 9) * 90}ms;`}
        data-wave-active={active ? 'true' : 'false'}
      ></span>
    {/each}
  </div>

  <input
    type="range"
    min="0"
    max={scrubberMax}
    step="1000"
    value={Math.min(Math.round(positionMs), scrubberMax)}
    oninput={onScrub}
    aria-label={t('audiobook.player.scrubberAria')}
    aria-valuetext={`${elapsedLabel} / ${formatTrackDuration(durationMs)}`}
    data-testid="audiobook-player-scrubber"
    class="audiobook-scrubber h-4 w-full cursor-pointer appearance-none rounded-full"
    style={`--audiobook-scrubber-progress: ${chapterProgress * 100}%`}
  />

  <div class="flex items-center justify-between gap-3 text-xs tabular-nums">
    <span data-testid="audiobook-player-elapsed" class="text-(--color-secondary)">
      {elapsedLabel}
    </span>
    <span
      data-testid="audiobook-player-progress"
      class="rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) px-2.5 py-0.5 font-medium text-(--color-secondary)"
    >
      {t('audiobook.player.bookProgress', { percent: progressPercent })}
    </span>
    <span data-testid="audiobook-player-remaining" class="text-(--color-secondary)">
      {remainingLabel}
    </span>
  </div>
</div>
