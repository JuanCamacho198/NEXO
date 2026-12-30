<script lang="ts">
  import Star from 'lucide-svelte/icons/star';
  import { i18n } from '$lib/shared/i18n';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import {
    RATING_MAX,
    formatRating,
    formatRatingBadge,
    ratingFromStarHalf,
    stepRating,
  } from '$lib/shared/utils/rating';

  type Props = {
    value: number | null;
    onChange: (value: number | null) => void;
    label: string;
    valueText: (formatted: string) => string;
    size?: number;
  };
  let { value, onChange, label, valueText, size = 20 }: Props = $props();

  const MAX = RATING_MAX;
  const localeStore = i18n.locale;
  const STAGGER_MS = 40;
  const POP_MS = 120;

  let hover = $state<number | null>(null);
  let draft = $state<number | null>(null);
  let popKey = $state(0);
  let popUpTo = $state(0);

  const reducedMotion = (): boolean =>
    typeof window !== 'undefined' &&
    typeof window.matchMedia === 'function' &&
    window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  const current = $derived(draft ?? value ?? 0);
  const shown = $derived(hover ?? current);

  const KEY_COMMIT_MS = 400;
  let commitTimer: ReturnType<typeof setTimeout> | null = null;

  function cancelPending(): void {
    if (commitTimer) clearTimeout(commitTimer);
    commitTimer = null;
  }

  function flushDraft(): void {
    cancelPending();
    if (draft === null) return;
    commit(draft === 0 ? null : draft);
  }

  function stageDraft(next: number): void {
    draft = next;
    cancelPending();
    commitTimer = setTimeout(flushDraft, KEY_COMMIT_MS);
  }

  function commit(next: number | null): void {
    cancelPending();
    draft = null;
    popUpTo = next ?? 0;
    if (next && !reducedMotion()) popKey += 1;
    if (next !== null && next > 0) {
      playUiSound('star', next);
    } else {
      playUiSound('toggleOff');
    }
    onChange(next);
  }

  function valueFromEvent(event: MouseEvent): number | null {
    const el = (event.target as HTMLElement | null)?.closest<HTMLElement>('[data-star]');
    if (!el) return null;
    const rect = el.getBoundingClientRect();
    const rightHalf = event.clientX - rect.left >= rect.width / 2;
    return ratingFromStarHalf(Number(el.dataset.star), rightHalf);
  }

  function onClick(event: MouseEvent): void {
    const n = valueFromEvent(event);
    if (n === null) return;
    commit(n === (value ?? 0) ? null : n);
  }

  function onKeydown(event: KeyboardEvent): void {
    const step: Record<string, 1 | -1> = {
      ArrowRight: 1,
      ArrowUp: 1,
      ArrowLeft: -1,
      ArrowDown: -1,
    } as const;
    if (event.key in step) {
      event.preventDefault();
      stageDraft(stepRating(current, step[event.key]));
    } else if (event.key === 'Home') {
      event.preventDefault();
      stageDraft(0);
    } else if (event.key === 'End') {
      event.preventDefault();
      stageDraft(MAX);
    } else if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      flushDraft();
    }
  }
</script>

<div
  role="slider"
  tabindex="0"
  aria-label={label}
  aria-valuemin={0}
  aria-valuemax={MAX}
  aria-valuenow={current}
  aria-valuetext={valueText(formatRating(current, $localeStore))}
  class="relative inline-flex items-center gap-0.5 rounded-md focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
  onclick={onClick}
  onkeydown={onKeydown}
  onmousemove={(e) => (hover = valueFromEvent(e))}
  onmouseleave={() => (hover = null)}
  onblur={flushDraft}
>
  {#key popKey}
    {#each Array.from({ length: MAX }, (_, i) => i + 1) as n (n)}
      {@const filled = n <= shown}
      {@const half = !filled && n - 0.5 === shown}
      <span
        data-star={n}
        class="star relative flex cursor-pointer p-0.5 {filled
          ? 'text-(--color-brand)'
          : 'text-(--color-text-muted)'}"
        class:pop={popKey > 0 && n <= Math.ceil(popUpTo)}
        style="--delay: {(n - 1) * STAGGER_MS}ms; --dur: {POP_MS}ms"
      >
        <Star {size} strokeWidth={1.8} fill={filled ? 'currentColor' : 'none'} aria-hidden="true" />
        {#if half}
          <span
            data-half
            class="pointer-events-none absolute inset-0 flex p-0.5 text-(--color-brand)"
            style="clip-path: inset(0 50% 0 0)"
          >
            <Star {size} strokeWidth={1.8} fill="currentColor" aria-hidden="true" />
          </span>
        {/if}
      </span>
    {/each}
  {/key}
  <span
    data-badge
    class="pointer-events-none absolute top-1/2 left-full ml-1.5 -translate-y-1/2 whitespace-nowrap text-xs tabular-nums text-(--color-text-muted)"
    aria-hidden="true">{shown > 0 ? formatRatingBadge(shown, $localeStore) : ''}</span
  >
</div>

<style>
  .star.pop {
    animation: star-pop var(--dur) var(--delay) cubic-bezier(0.34, 1.56, 0.64, 1) backwards;
  }
  @keyframes star-pop {
    0% {
      transform: scale(1);
      opacity: 0.4;
    }
    50% {
      transform: scale(1.25);
      opacity: 1;
    }
    100% {
      transform: scale(1);
    }
  }
  @media (prefers-reduced-motion: reduce) {
    .star.pop {
      animation: none;
    }
  }
</style>
