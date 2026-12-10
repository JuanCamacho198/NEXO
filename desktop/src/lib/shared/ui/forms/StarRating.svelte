<script lang="ts">
  import Star from 'lucide-svelte/icons/star';

  type Props = {
    value: number | null;
    onChange: (value: number | null) => void;
    label: string;
    valueText: (value: number) => string;
    size?: number;
  };
  let { value, onChange, label, valueText, size = 20 }: Props = $props();

  const MAX = 5;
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

  function commit(next: number | null): void {
    draft = null;
    popUpTo = next ?? 0;
    if (next && !reducedMotion()) popKey += 1;
    onChange(next);
  }

  function starFromEvent(event: Event): number | null {
    const el = (event.target as HTMLElement | null)?.closest<HTMLElement>('[data-star]');
    return el ? Number(el.dataset.star) : null;
  }

  function onClick(event: MouseEvent): void {
    const n = starFromEvent(event);
    if (n === null) return;
    commit(n === (value ?? 0) ? null : n);
  }

  function onKeydown(event: KeyboardEvent): void {
    const step: Record<string, number> = {
      ArrowRight: 1,
      ArrowUp: 1,
      ArrowLeft: -1,
      ArrowDown: -1,
    };
    if (event.key in step) {
      event.preventDefault();
      draft = Math.max(0, Math.min(MAX, current + step[event.key]));
    } else if (event.key === 'Home') {
      event.preventDefault();
      draft = 0;
    } else if (event.key === 'End') {
      event.preventDefault();
      draft = MAX;
    } else if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault();
      if (draft === null) return;
      commit(draft === 0 ? null : draft);
    }
  }
</script>

<!-- svelte-ignore a11y_mouse_events_have_key_events -->
<div
  role="slider"
  tabindex="0"
  aria-label={label}
  aria-valuemin={0}
  aria-valuemax={MAX}
  aria-valuenow={current}
  aria-valuetext={valueText(current)}
  class="inline-flex items-center gap-0.5 rounded-md focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
  onclick={onClick}
  onkeydown={onKeydown}
  onmouseover={(e) => (hover = starFromEvent(e))}
  onmouseleave={() => (hover = null)}
  onblur={() => (draft = null)}
>
  {#key popKey}
    {#each Array.from({ length: MAX }, (_, i) => i + 1) as n (n)}
      {@const filled = n <= shown}
      <span
        data-star={n}
        class="star flex cursor-pointer p-0.5 {filled
          ? 'text-(--color-brand)'
          : 'text-(--color-text-muted)'}"
        class:pop={popKey > 0 && n <= popUpTo}
        style="--delay: {(n - 1) * STAGGER_MS}ms; --dur: {POP_MS}ms"
      >
        <Star {size} strokeWidth={1.8} fill={filled ? 'currentColor' : 'none'} aria-hidden="true" />
      </span>
    {/each}
  {/key}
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
