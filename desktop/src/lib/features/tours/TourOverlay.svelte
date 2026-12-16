<script lang="ts">
  import { onMount, tick } from 'svelte';
  import { placeBubble, type Box } from './tourSteps';

  type Props = {
    /** `data-tour` id of the element to highlight; null centers the bubble. */
    targetId: string | null;
    title: string;
    body: string;
    stepIndex: number;
    stepCount: number;
    stepLabel: string;
    nextLabel: string;
    skipLabel: string;
    extraLabel?: string;
    onNext: () => void;
    onSkip: () => void;
    onExtra?: () => void;
  };

  let {
    targetId,
    title,
    body,
    stepIndex,
    stepCount,
    stepLabel,
    nextLabel,
    skipLabel,
    extraLabel,
    onNext,
    onSkip,
    onExtra,
  }: Props = $props();

  const SPOTLIGHT_PAD = 6;

  let bubble: HTMLDivElement | undefined = $state();
  let primary: HTMLButtonElement | undefined = $state();
  let rect = $state<Box | null>(null);
  let bubbleWidth = $state(0);
  let bubbleHeight = $state(0);
  let viewport = $state({ width: 0, height: 0 });

  const position = $derived(
    placeBubble(
      rect && {
        top: rect.top - SPOTLIGHT_PAD,
        left: rect.left - SPOTLIGHT_PAD,
        width: rect.width + SPOTLIGHT_PAD * 2,
        height: rect.height + SPOTLIGHT_PAD * 2,
      },
      { width: bubbleWidth, height: bubbleHeight },
      viewport,
    ),
  );

  function measure(): void {
    viewport = { width: window.innerWidth, height: window.innerHeight };
    const el = targetId ? document.querySelector(`[data-tour="${targetId}"]`) : null;
    if (!el) {
      rect = null;
      return;
    }
    const r = el.getBoundingClientRect();
    rect = { top: r.top, left: r.left, width: r.width, height: r.height };
  }

  $effect(() => {
    void targetId;
    measure();
    const el = targetId ? document.querySelector(`[data-tour="${targetId}"]`) : null;
    const ro = typeof ResizeObserver === 'undefined' ? null : new ResizeObserver(measure);
    if (el) ro?.observe(el);
    ro?.observe(document.documentElement);
    window.addEventListener('resize', measure);
    window.addEventListener('scroll', measure, true);
    return () => {
      ro?.disconnect();
      window.removeEventListener('resize', measure);
      window.removeEventListener('scroll', measure, true);
    };
  });

  // Each new step takes focus so Enter/Tab start from the primary action.
  $effect(() => {
    void stepIndex;
    void tick().then(() => primary?.focus());
  });

  function focusables(): HTMLElement[] {
    return bubble ? Array.from(bubble.querySelectorAll<HTMLElement>('button')) : [];
  }

  function handleKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      onSkip();
      return;
    }
    const active = document.activeElement;
    const inside = !!bubble && !!active && bubble.contains(active);
    if (event.key === 'Enter') {
      // Enter on "Skip" or the sample-book button activates that button instead.
      if (inside && active !== primary) return;
      event.preventDefault();
      event.stopPropagation();
      onNext();
      return;
    }
    if (event.key !== 'Tab') return;
    const items = focusables();
    if (items.length === 0) return;
    const first = items[0];
    const last = items[items.length - 1];
    if (!inside) {
      event.preventDefault();
      first.focus();
    } else if (event.shiftKey && active === first) {
      event.preventDefault();
      last.focus();
    } else if (!event.shiftKey && active === last) {
      event.preventDefault();
      first.focus();
    }
  }

  onMount(() => {
    const previous = document.activeElement as HTMLElement | null;
    window.addEventListener('keydown', handleKeydown, true);
    return () => {
      window.removeEventListener('keydown', handleKeydown, true);
      previous?.focus?.();
    };
  });
</script>

<div class="fixed inset-0 z-9000" data-testid="tour-overlay">
  {#if rect}
    <div
      class="pointer-events-none fixed rounded-(--radius-lg) shadow-[0_0_0_9999px_var(--color-scrim)] ring-2 ring-(--color-brand) transition-[top,left,width,height] duration-(--duration-fast) ease-(--ease-smooth)"
      style="top: {rect.top - SPOTLIGHT_PAD}px; left: {rect.left -
        SPOTLIGHT_PAD}px; width: {rect.width + SPOTLIGHT_PAD * 2}px; height: {rect.height +
        SPOTLIGHT_PAD * 2}px;"
      aria-hidden="true"
    ></div>
  {:else}
    <div class="fixed inset-0 bg-(--color-scrim)" aria-hidden="true"></div>
  {/if}

  <div
    bind:this={bubble}
    bind:clientWidth={bubbleWidth}
    bind:clientHeight={bubbleHeight}
    role="dialog"
    aria-modal="true"
    aria-labelledby="tour-bubble-title"
    aria-describedby="tour-bubble-body"
    data-tour-bubble
    class="fixed flex w-80 max-w-[calc(100vw-1.5rem)] flex-col gap-3 rounded-(--radius-lg) border border-(--color-edge) bg-(--color-surface-overlay) p-4 text-(--color-primary) shadow-lg"
    style="top: {position.top}px; left: {position.left}px;"
  >
    <div class="flex flex-col gap-1">
      <h2 id="tour-bubble-title" class="m-0 text-base font-semibold">{title}</h2>
      <p id="tour-bubble-body" class="m-0 text-sm leading-relaxed text-(--color-secondary)">
        {body}
      </p>
    </div>

    {#if extraLabel && onExtra}
      <button
        type="button"
        class="self-start rounded-full border border-(--color-brand)/50 bg-(--color-brand-soft) px-3 py-1.5 text-sm font-semibold text-(--color-brand-text) transition-colors hover:bg-(--color-brand)/20 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
        onclick={onExtra}
      >
        {extraLabel}
      </button>
    {/if}

    <div class="flex items-center justify-between gap-3">
      <div class="flex items-center gap-1.5" aria-label={stepLabel} role="img">
        {#each { length: stepCount }, i (i)}
          <span
            class="size-1.5 rounded-full {i === stepIndex
              ? 'bg-(--color-brand)'
              : 'bg-(--color-text-muted)/40'}"
          ></span>
        {/each}
      </div>
      <div class="flex items-center gap-2">
        <button
          type="button"
          class="rounded-full px-3 py-1.5 text-sm font-medium text-(--color-text-muted) transition-colors hover:text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
          onclick={onSkip}
        >
          {skipLabel}
        </button>
        <button
          bind:this={primary}
          type="button"
          class="rounded-full bg-(--color-brand) px-4 py-1.5 text-sm font-semibold text-(--color-brand-on) transition-colors hover:bg-(--color-brand-end) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:ring-offset-2 focus-visible:ring-offset-(--color-surface-overlay)"
          onclick={onNext}
        >
          {nextLabel}
        </button>
      </div>
    </div>
  </div>

  <p class="sr-only" aria-live="polite">{stepLabel}. {title}. {body}</p>
</div>
