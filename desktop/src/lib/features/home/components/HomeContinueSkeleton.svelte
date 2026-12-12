<script lang="ts">
  import Skeleton from '$lib/shared/ui/feedback/Skeleton.svelte';
</script>

<div class="space-y-4">
  <Skeleton variant="rounded" width="14rem" height="2rem" />
  <div
    class="flex h-56 gap-10 overflow-hidden rounded-(--radius-xl) border border-(--color-edge) bg-(--color-horizon-fade) p-6"
  >
    <Skeleton variant="rounded" width="8.5rem" height="100%" class="shrink-0" />
    <div class="flex min-w-0 flex-1 flex-col gap-4 pt-2">
      <Skeleton variant="text" width="60%" height="1.5rem" />
      <Skeleton variant="text" width="35%" height="1rem" />
      <Skeleton variant="rounded" width="100%" height="0.375rem" class="mt-auto" />
    </div>
  </div>
</div>
