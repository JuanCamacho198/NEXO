<script lang="ts">
  type PersistedHighlight = {
    id: string;
    color: string;
    pageNumber: number;
    rects: Array<{ left: number; top: number; width: number; height: number }>;
  };

  import type { MessageKey } from '$lib/shared/i18n';
  // Stored highlight colors may hold legacy hexes; resolve each through the
  // shared nearest-RGB resolver so they render as their pinned canonical
  // target (spec HPU-2).
  import { nearestHighlightHex } from './pdfSelection';
  import { storedRectToViewport } from './pdfHighlightRects';

  type Props = {
    persistedHighlights: PersistedHighlight[];
    currentPage: number;
    scale: number;
    activeHighlightId: string | null;
    onHighlightClick: (hl: PersistedHighlight, event: MouseEvent) => void;
    t?: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let {
    persistedHighlights,
    currentPage,
    scale,
    activeHighlightId,
    onHighlightClick,
    t: _t,
  }: Props = $props();

  const pageHighlights = $derived(
    persistedHighlights
      .filter((h) => h.pageNumber === currentPage)
      .map((hl) => ({ hl, resolvedColor: nearestHighlightHex(hl.color) })),
  );
</script>

<div class="absolute inset-0 z-1 pointer-events-none" role="presentation">
  {#each pageHighlights as { hl, resolvedColor } (hl.id)}
    {#each hl.rects as rect, index (`${hl.id}-${index}`)}
      {@const box = storedRectToViewport(rect, scale)}
      <div
        class="absolute rounded pointer-events-auto cursor-pointer"
        class:z-3={activeHighlightId === hl.id}
        style="left: {box.left}px; top: {box.top}px; width: {box.width}px; height: {box.height}px; --highlight-color: {resolvedColor}; background: color-mix(in srgb, var(--highlight-color, var(--color-warning)) 48%, transparent); box-shadow: 0 0 0 1px color-mix(in srgb, var(--highlight-color, var(--color-warning)) 25%, transparent);"
        onmouseenter={(e) => {
          (e.currentTarget as HTMLElement).style.background =
            `color-mix(in srgb, var(--highlight-color, var(--color-warning)) 60%, transparent)`;
        }}
        onmouseleave={(e) => {
          const isActive = activeHighlightId === hl.id;
          (e.currentTarget as HTMLElement).style.background = isActive
            ? `color-mix(in srgb, var(--highlight-color, var(--color-warning)) 72%, transparent)`
            : `color-mix(in srgb, var(--highlight-color, var(--color-warning)) 48%, transparent)`;
        }}
        role="button"
        tabindex="0"
        aria-label={_t ? _t('pdf.highlightAria') : 'Highlight'}
        onclick={(e) => onHighlightClick(hl, e)}
        onkeydown={(e) => {
          if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            onHighlightClick(hl, e as unknown as MouseEvent);
          }
        }}
      ></div>
    {/each}
  {/each}
</div>
