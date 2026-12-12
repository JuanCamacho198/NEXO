<script lang="ts">
  import { onMount } from 'svelte';
  import type { Snippet } from 'svelte';

  type Props = {
    label: string;
    delayMs?: number;
    minHeight?: string;
    class?: string;
    testId?: string;
    children: Snippet;
  };

  let {
    label,
    delayMs = 400,
    minHeight,
    class: className = '',
    testId,
    children,
  }: Props = $props();

  let visible = $state(false);

  onMount(() => {
    const timer = setTimeout(() => {
      visible = true;
    }, delayMs);
    return () => clearTimeout(timer);
  });
</script>

<div
  class={className}
  style:min-height={minHeight}
  aria-busy="true"
  data-testid={testId}
  data-skeleton={visible ? 'visible' : 'pending'}
>
  {#if visible}
    <span class="sr-only" role="status">{label}</span>
    <div aria-hidden="true">
      {@render children()}
    </div>
  {/if}
</div>
