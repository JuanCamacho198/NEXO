<script lang="ts">
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import ArrowRight from 'lucide-svelte/icons/arrow-right';
  import type { CatalogBook } from '$lib/shared/services/catalog';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type { DiscoverRailState } from './DiscoverRailsDomainState.svelte';
  import { deduplicateCatalogBooksByTitle } from './discoverRailRanking';
  import { deriveVisibleRailCount } from './railPlan';
  import DiscoverCard from './DiscoverCard.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  /**
   * Per-rail renderer: owns its Loaded single-row grid (with the "Ver todo"
   * affordance). `Loading`, `Hidden`, `Error`, and a filter that matched
   * nothing render no section at all — no skeleton or heading ever flashes and
   * disappears.
   */
  let {
    title,
    state: railState,
    books = [],
    canViewAll = true,
    t,
    onOpen,
    onPrefetch,
    onViewAll,
  }: {
    title: string;
    state: DiscoverRailState;
    /** Already filtered books; used only while the rail is `Loaded`. */
    books?: CatalogBook[];
    /**
     * False for a rail with no pageable query (the fixed-source shelves), so the
     * header renders without a "Ver todo" that could only reopen the same page.
     */
    canViewAll?: boolean;
    t: Translate;
    onOpen: (book: CatalogBook) => void;
    /** Optional cache warm on pointer/keyboard intent; threaded to the cards. */
    onPrefetch?: (book: CatalogBook) => void;
    onRetry?: () => void;
    onViewAll: () => void;
  } = $props();

  /**
   * Measured width of the rail container. The section spans the available
   * content box and holds no padding of its own, so its width is exactly the
   * width the card grid lays out in.
   */
  let sectionEl = $state<HTMLElement | null>(null);
  let railWidth = $state(0);

  $effect(() => {
    const element = sectionEl;
    if (!element || typeof ResizeObserver === 'undefined') return;
    let frameId: number | null = null;
    const scheduleWidthUpdate = (nextWidth: number): void => {
      if (typeof requestAnimationFrame !== 'function') {
        railWidth = nextWidth;
        return;
      }
      if (frameId !== null) cancelAnimationFrame(frameId);
      frameId = requestAnimationFrame(() => {
        frameId = null;
        if (railWidth !== nextWidth) {
          railWidth = nextWidth;
        }
      });
    };
    const observer = new ResizeObserver((entries) => {
      const nextWidth = entries[0]?.contentRect.width ?? element.clientWidth;
      scheduleWidthUpdate(nextWidth);
    });
    observer.observe(element);
    railWidth = element.clientWidth;
    return () => {
      if (frameId !== null && typeof cancelAnimationFrame === 'function') {
        cancelAnimationFrame(frameId);
      }
      observer.disconnect();
    };
  });

  /**
   * Single horizontal row at any width: `visibleCount` drives both the slice
   * and `grid-template-columns: repeat(visibleCount, minmax(0, 1fr))`, so a
   * card can never spill onto a second row when the sidebar collapses/expands.
   */
  const dedupedBooks = $derived(deduplicateCatalogBooksByTitle(books));
  const visibleCount = $derived(deriveVisibleRailCount(railWidth));
  const visible = $derived(dedupedBooks.slice(0, visibleCount));
</script>

{#if railState.kind === 'Loaded' && visible.length > 0}
  <section bind:this={sectionEl} aria-label={title} class="flex flex-col gap-4">
    <div class="flex items-baseline justify-between gap-3">
      <h2 class="m-0 text-xl font-bold tracking-[-0.01em] text-(--color-primary)">{title}</h2>
      {#if canViewAll}
        <Button variant="link" size="sm" onclick={onViewAll}>
          {t('discover.rail.viewAll')}
          <ArrowRight size={16} strokeWidth={2} aria-hidden="true" />
        </Button>
      {/if}
    </div>
    <div
      data-testid="discover-rail-grid"
      class="grid gap-3"
      style:grid-template-columns={`repeat(${visibleCount}, minmax(0, 1fr))`}
    >
      {#each visible as book (book.id)}
        <DiscoverCard {book} {onOpen} {onPrefetch} {t} />
      {/each}
    </div>
  </section>
{/if}
