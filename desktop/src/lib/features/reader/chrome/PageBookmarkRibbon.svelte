<script lang="ts">
  import { ribbonDrop, ribbonLift } from './ribbonMotion';
  import { RIBBON_GRADIENT, ribbonClipPath } from './ribbonStyle';

  type Props = {
    /** The page being read has a bookmark. */
    visible: boolean;
    label: string;
  };

  let { visible, label }: Props = $props();
</script>

<!-- Hangs from the top edge of the reading area while the page on screen is
  bookmarked: it drops in on a spring when a bookmark is added or a bookmarked
  page is reached, and lifts away when it goes. The box clips the ribbon's
  extra length above the edge, so the spring's overshoot never opens a gap. -->
<div class="pointer-events-none absolute top-0 right-16 z-30 h-28 w-10 overflow-hidden">
  {#if visible}
    <div
      class="absolute -top-4 left-1.5 drop-shadow-[0_6px_6px_rgba(0,0,0,0.35)]"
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
