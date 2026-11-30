<script lang="ts">
  import { ribbonDrop, ribbonLift } from './ribbonMotion';
  import { RIBBON_GRADIENT, ribbonClipPath } from './ribbonStyle';

  type Props = {
    /** The page being read has a bookmark. */
    visible: boolean;
    label: string;
    /**
     * Where the ribbon hangs, as classes on an absolutely positioned point:
     * the top edge of the page, inset from its right edge. Each viewer places
     * it on its own page, not on the window chrome.
     */
    placement?: string;
  };

  let { visible, label, placement = 'top-0 right-6' }: Props = $props();
</script>

<!-- Hangs from the top edge of the page while it is bookmarked: it drops in on
  a spring when a bookmark is added or a bookmarked page is reached, and lifts
  away when it goes. Its darker fold shows 4px above the edge, as if it came
  over the top of the page. The clip box hides the extra length kept above it,
  so the spring's overshoot never opens a gap. -->
<div class="pointer-events-none absolute z-30 {placement}">
  <div class="absolute -top-1 right-0 h-28 w-10 overflow-hidden">
    {#if visible}
      <div
        class="absolute -top-3 right-1.5 drop-shadow-[0_4px_5px_rgba(0,0,0,0.3)]"
        in:ribbonDrop
        out:ribbonLift
        role="img"
        aria-label={label}
        data-testid="page-bookmark-ribbon"
      >
        <div
          class="relative h-25 w-7"
          style="clip-path: {ribbonClipPath(28)}; background-image: {RIBBON_GRADIENT}"
        >
          <!-- Woven edge: a faint light stripe down the left side. -->
          <span class="absolute inset-y-0 left-1.25 w-0.375 bg-white/22"></span>
        </div>
      </div>
    {/if}
  </div>
</div>
