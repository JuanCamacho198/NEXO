<script lang="ts">
  import type { Snippet } from 'svelte';
  import ChevronRight from 'lucide-svelte/icons/chevron-right';
  import LoaderCircle from 'lucide-svelte/icons/loader-circle';

  type Props = {
    label: string;
    tone?: 'orange' | 'white';
    type?: 'button' | 'submit';
    loading?: boolean;
    disabled?: boolean;
    icon?: Snippet;
    onclick?: () => void;
  };

  let {
    label,
    tone = 'orange',
    type = 'button',
    loading = false,
    disabled = false,
    icon,
    onclick,
  }: Props = $props();
</script>

<button
  {type}
  {onclick}
  data-tone={tone}
  disabled={disabled || loading}
  aria-busy={loading}
  class="welcome-pill flex w-full cursor-pointer items-center justify-center gap-3.5 px-12 py-2.5"
>
  {#if loading}
    <LoaderCircle
      class="size-[1.35em] shrink-0 animate-spin"
      strokeWidth={2.2}
      aria-hidden="true"
    />
  {:else if icon}
    <span class="flex size-[1.4em] shrink-0 items-center justify-center" aria-hidden="true">
      {@render icon()}
    </span>
  {/if}
  <span class="min-w-0 leading-tight">{label}</span>
  {#if !loading}
    <ChevronRight
      class="absolute right-[1.2em] size-[1.35em] opacity-85"
      strokeWidth={2}
      aria-hidden="true"
    />
  {/if}
</button>
