<script lang="ts">
  type Props = { title: string; subtitle?: string };

  let { title, subtitle }: Props = $props();
</script>

<h2 class="welcome-title m-0 text-center font-semibold text-balance">{title}</h2>
<svg class="welcome-stroke mx-auto mt-1.5 block" viewBox="0 0 130 8" fill="none" aria-hidden="true">
  <path
    d="M1.5 6.5C22 3 50 1 80 1.600C98 2 115 3.400 128.500 6C114 5.100 98 4.500 80 4.600C50 4.700 24 6 2 7.500C1 7.500 0.700 6.700 1.500 6.500Z"
    fill="currentColor"
  />
</svg>
{#if subtitle}
  <p class="welcome-text m-0 mt-2 text-center wrap-break-word text-pretty">{subtitle}</p>
{/if}
