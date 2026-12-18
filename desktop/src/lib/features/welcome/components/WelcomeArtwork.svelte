<script lang="ts">
  import { onMount } from 'svelte';
  import { prefersReducedMotion } from 'svelte/motion';
  import { WELCOME_BOOKS, bookMotion, placeBooks, type Rect } from '../floatingBooks';

  /**
   * Everything marked `data-welcome-solid` in the host is off limits for the
   * books, which move aside or fade as the card and the texts change size.
   */
  let { host }: { host: HTMLElement | undefined } = $props();

  /** The custom titlebar: branding, drag region and window controls. */
  const TITLEBAR_HEIGHT = 36;

  let layer: HTMLDivElement | undefined = $state();
  let stage = $state({ width: 0, height: 0, unit: 0 });
  let obstacles = $state<Rect[]>([]);
  let hidden = $state(false);

  const placements = $derived(
    stage.width > 0 ? placeBooks(WELCOME_BOOKS, stage, obstacles) : undefined,
  );

  function solids(): Element[] {
    return host ? [...host.querySelectorAll('[data-welcome-solid]')] : [];
  }

  function measure(): void {
    if (!host) return;
    const origin = host.getBoundingClientRect();
    // Same unit as `--u` in welcome.css.
    const unit = Math.min(window.innerWidth, window.innerHeight * 1.7778) / 100;
    stage = {
      width: origin.width,
      height: origin.height,
      unit: Math.min(20, Math.max(9, unit)),
    };
    obstacles = [
      { left: 0, top: 0, right: origin.width, bottom: TITLEBAR_HEIGHT },
      ...solids()
        .map((element) => element.getBoundingClientRect())
        .filter((rect) => rect.width > 0)
        .map((rect) => ({
          left: rect.left - origin.left,
          top: rect.top - origin.top,
          right: rect.right - origin.left,
          bottom: rect.bottom - origin.top,
        })),
    ];
  }

  $effect(() => {
    if (!host || typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(measure);
    observer.observe(host);
    for (const element of solids()) observer.observe(element);
    return () => observer.disconnect();
  });

  onMount(() => {
    const onVisibility = (): void => {
      hidden = document.visibilityState === 'hidden';
    };
    let frame = 0;
    const onPointer = (event: PointerEvent): void => {
      if (frame || prefersReducedMotion.current) return;
      frame = requestAnimationFrame(() => {
        frame = 0;
        const x = 1 - (2 * event.clientX) / window.innerWidth;
        const y = 1 - (2 * event.clientY) / window.innerHeight;
        layer?.style.setProperty('--pointer-x', x.toFixed(3));
        layer?.style.setProperty('--pointer-y', y.toFixed(3));
      });
    };
    onVisibility();
    document.addEventListener('visibilitychange', onVisibility);
    window.addEventListener('pointermove', onPointer, { passive: true });
    return () => {
      cancelAnimationFrame(frame);
      document.removeEventListener('visibilitychange', onVisibility);
      window.removeEventListener('pointermove', onPointer);
    };
  });
</script>

<div
  bind:this={layer}
  class="pointer-events-none absolute inset-0 overflow-hidden"
  data-paused={hidden ? '' : undefined}
  aria-hidden="true"
>
  <img
    src="./welcome/background.webp"
    alt=""
    draggable="false"
    class="absolute inset-0 size-full object-cover"
  />
  {#if placements}
    {#each WELCOME_BOOKS as book, index (book.id)}
      {@const { rect, visible } = placements[index]}
      {@const motion = bookMotion(book)}
      <div
        class="welcome-book absolute top-0 left-0"
        data-book={book.id}
        data-visible={visible}
        style:width="{rect.right - rect.left}px"
        style:transform="translate({rect.left}px, {rect.top}px)"
        style:opacity={visible ? book.opacity : 0}
      >
        <div class="welcome-book-parallax" style:--parallax="{book.parallax}px">
          <img
            src={book.src}
            alt=""
            draggable="false"
            class="welcome-book-float block h-auto w-full"
            style:--period="{motion.period}s"
            style:--bob-delay="{motion.bobDelay}s"
            style:--tilt-delay="{motion.tiltDelay}s"
            style:--amplitude="{book.amplitude}px"
            style:--tilt="{book.tilt}deg"
          />
        </div>
      </div>
    {/each}
  {/if}
</div>
