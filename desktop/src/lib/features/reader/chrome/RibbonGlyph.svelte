<script lang="ts">
  import { ribbonClipPath } from './ribbonStyle';

  type Props = {
    /** `sm` for list rows and buttons, `lg` for the empty state. */
    size?: 'sm' | 'lg';
  };

  let { size = 'sm' }: Props = $props();
  const width = $derived(size === 'lg' ? 18 : 12);
</script>

<span
  aria-hidden="true"
  class="inline-block shrink-0 bg-(--color-brand) {size === 'lg' ? 'h-6.75 w-4.5' : 'h-4.5 w-3'}"
  style="clip-path: {ribbonClipPath(width)}"
></span>
