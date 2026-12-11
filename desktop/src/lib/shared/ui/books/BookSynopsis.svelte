<script lang="ts">
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import { synopsisToBlocks } from '$lib/shared/books/synopsis';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  const LINE_HEIGHT = 1.6;
  const COLLAPSED_LINES = 6;

  // Compares against the collapsed height itself, not the current box, so a
  // reading taken mid-animation (or while expanded) still answers correctly.
  function exceedsCollapsedHeight(element: HTMLElement): boolean {
    const fontSize = Number.parseFloat(getComputedStyle(element).fontSize) || 16;
    return element.scrollHeight > fontSize * LINE_HEIGHT * COLLAPSED_LINES + 1;
  }

  let {
    text,
    t,
    id = 'book-synopsis',
    measureOverflow = exceedsCollapsedHeight,
  }: {
    text: string | null | undefined;
    t: Translate;
    id?: string;
    /**
     * Overflow probe for the collapsed body. Injectable because jsdom does not
     * lay out, so tests can drive both directions deterministically.
     */
    measureOverflow?: (element: HTMLElement) => boolean;
  } = $props();

  const blocks = $derived(synopsisToBlocks(text));

  let bodyEl = $state<HTMLDivElement | undefined>();
  let expanded = $state(false);
  let overflows = $state(false);
  let expandedHeight = $state<number | null>(null);

  // New text starts collapsed and is measured again from scratch.
  $effect(() => {
    void text;
    expanded = false;
    overflows = false;
    expandedHeight = null;
  });

  // A mount-time reading is 0×0 while the dialog is still opening, so the
  // observer measures again once the body has its real size.
  $effect(() => {
    const element = bodyEl;
    void blocks;
    if (!element) return;
    overflows = measureOverflow(element);
    if (typeof ResizeObserver === 'undefined') return;
    const observer = new ResizeObserver(() => {
      overflows = measureOverflow(element);
      if (expanded) expandedHeight = element.scrollHeight;
    });
    observer.observe(element);
    return () => observer.disconnect();
  });

  function toggle(): void {
    if (!expanded && bodyEl) expandedHeight = bodyEl.scrollHeight;
    expanded = !expanded;
  }

  const clamped = $derived(!expanded);
  const maxHeight = $derived(
    expanded
      ? expandedHeight !== null && expandedHeight > 0
        ? `${expandedHeight}px`
        : 'none'
      : null,
  );
</script>

{#if blocks.length > 0}
  <section aria-labelledby="{id}-heading" class="mt-6 border-t border-(--color-edge) pt-5">
    <h4 id="{id}-heading" class="m-0 text-base font-semibold text-(--color-primary)">
      {t('synopsis.title')}
    </h4>
    <div
      {id}
      bind:this={bodyEl}
      class="synopsis-body mt-3 font-serif text-base text-(--color-secondary)"
      class:is-clamped={clamped}
      class:is-faded={clamped && overflows}
      data-state={expanded ? 'expanded' : 'collapsed'}
      style:max-height={maxHeight}
    >
      {#each blocks as block, index (index)}
        <p>
          {#each block as span, spanIndex (spanIndex)}
            {#if span.em && span.strong}
              <strong><em>{span.text}</em></strong>
            {:else if span.strong}
              <strong>{span.text}</strong>
            {:else if span.em}
              <em>{span.text}</em>
            {:else}
              {span.text}
            {/if}
          {/each}
        </p>
      {/each}
    </div>
    {#if overflows}
      <button
        type="button"
        class="mt-2 text-sm font-semibold text-(--color-brand-text) underline-offset-4 hover:underline"
        aria-expanded={expanded}
        aria-controls={id}
        onclick={toggle}
      >
        {expanded ? t('synopsis.readLess') : t('synopsis.readMore')}
      </button>
    {/if}
  </section>
{/if}

<style>
  .synopsis-body {
    --synopsis-line: 1.6; /* LINE_HEIGHT */
    max-width: 68ch;
    line-height: var(--synopsis-line);
    overflow: hidden;
    transition: max-height 180ms var(--ease-smooth);
  }

  .synopsis-body.is-clamped {
    max-height: calc(6em * var(--synopsis-line)); /* COLLAPSED_LINES */
  }

  .synopsis-body.is-faded {
    mask-image: linear-gradient(to bottom, #000 55%, transparent);
  }

  .synopsis-body > p {
    margin: 0;
  }

  .synopsis-body > p + p {
    margin-top: 0.75em;
  }

  @media (prefers-reduced-motion: reduce) {
    .synopsis-body {
      transition: none;
    }
  }
</style>
