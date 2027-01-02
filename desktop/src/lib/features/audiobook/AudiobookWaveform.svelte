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
    sampleLevels = undefined,
  }: {
    positionMs: number;
    durationMs: number;
    progressPercent: number;
    elapsedLabel: string;
    remainingLabel: string;
    isPlaying: boolean;
    t: Translate;
    onScrub: (event: Event) => void;
    sampleLevels?: (barCount: number) => number[] | null;
  } = $props();

  const BAR_COUNT = 24;
  const REST_HEIGHTS = Array.from({ length: BAR_COUNT }, (_, index) => {
    const center = (BAR_COUNT - 1) / 2;
    const envelope = Math.max(0.25, 1 - Math.abs(index - center) / (center + 2));
    const ripple = Math.abs(Math.sin(index * 0.72 + 0.5));
    return Math.round(16 + 14 * envelope + 8 * ripple);
  });

  const chapterProgress = $derived(
    durationMs > 0 ? Math.min(1, Math.max(0, positionMs / durationMs)) : 0,
  );
  const activeBars = $derived(Math.round(chapterProgress * BAR_COUNT));
  const scrubberMax = $derived(Math.max(1, Math.round(durationMs)));
  let reducedMotion = $state(false);
  let barHeights = $state<number[]>([...REST_HEIGHTS]);
  let visualizerMode = $state<'idle' | 'analyser' | 'fallback'>('idle');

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

  function computeFallbackHeights(timeSec: number): number[] {
    const center = (BAR_COUNT - 1) / 2;
    return Array.from({ length: BAR_COUNT }, (_, index) => {
      const envelope = Math.max(0.32, 1 - Math.pow((index - center) / (center + 1.6), 2));
      const voiceA = 0.5 + 0.5 * Math.sin(timeSec * 5.2 + index * 0.62);
      const voiceB = 0.5 + 0.5 * Math.sin(timeSec * 8.4 - index * 0.41 + 1.1);
      const cadence = 0.65 + 0.35 * Math.sin(timeSec * 2.3 + index * 0.18);
      const combined = (0.55 * voiceA + 0.45 * voiceB) * cadence * envelope;
      return Math.round(18 + combined * 76);
    });
  }

  $effect(() => {
    if (!animateBars) {
      visualizerMode = 'idle';
      barHeights = [...REST_HEIGHTS];
      return;
    }

    const readLevels = sampleLevels;
    let rafId: number | null = null;
    let cancelled = false;
    let smoothed = [...REST_HEIGHTS];

    const step = (timestampMs: number): void => {
      if (cancelled) return;
      const sampled = readLevels?.(BAR_COUNT) ?? null;
      if (sampled && sampled.length === BAR_COUNT) {
        visualizerMode = 'analyser';
        smoothed = sampled.map((level, index) => {
          const clamped = Number.isFinite(level) ? Math.min(1, Math.max(0, level)) : 0;
          const target = 16 + clamped * 82;
          const prev = smoothed[index] ?? REST_HEIGHTS[index] ?? 20;
          return Math.round(prev + (target - prev) * 0.45);
        });
      } else {
        visualizerMode = 'fallback';
        const targets = computeFallbackHeights(timestampMs / 1000);
        smoothed = targets.map((target, index) => {
          const prev = smoothed[index] ?? REST_HEIGHTS[index] ?? 20;
          return Math.round(prev + (target - prev) * 0.35);
        });
      }
      barHeights = smoothed;
      if (typeof requestAnimationFrame === 'function') {
        rafId = requestAnimationFrame(step);
      }
    };

    step(typeof performance !== 'undefined' ? performance.now() : Date.now());

    return () => {
      cancelled = true;
      if (rafId !== null && typeof cancelAnimationFrame === 'function') {
        cancelAnimationFrame(rafId);
      }
    };
  });
</script>

<div class="flex w-full flex-col gap-2" data-testid="audiobook-player-waveform-section">
  <div
    class="flex h-14 items-center justify-between gap-1 bg-transparent px-1 py-1"
    data-testid="audiobook-player-waveform"
    data-visualizer-mode={visualizerMode}
    aria-hidden="true"
  >
    {#each barHeights as height, index (index)}
      {@const active = index < activeBars}
      <span
        class="w-1 max-w-1 flex-1 origin-center rounded-full transition-[height,opacity,background] duration-100 ease-out {active
          ? 'opacity-100'
          : 'bg-(--audiobook-wave-muted) opacity-70'}"
        style={active
          ? `height: ${height}%; background: linear-gradient(to top, var(--audiobook-accent), color-mix(in srgb, var(--audiobook-accent) 68%, #fde68a));`
          : `height: ${height}%;`}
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
