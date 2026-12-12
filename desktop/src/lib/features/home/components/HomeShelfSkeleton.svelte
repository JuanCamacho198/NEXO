<script lang="ts">
  import Skeleton from '$lib/shared/ui/feedback/Skeleton.svelte';
</script>

<ul class="grid grid-cols-1 gap-3 md:grid-cols-2">
  {#each [0, 1, 2, 3] as slot (slot)}
    <li><Skeleton variant="book" height="7rem" /></li>
  {/each}
</ul>
