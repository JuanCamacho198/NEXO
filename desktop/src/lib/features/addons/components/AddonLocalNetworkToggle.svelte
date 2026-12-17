<script lang="ts">
  import type { MessageKey } from '$lib/shared/i18n';
  import SwitchTrack from '$lib/shared/ui/forms/SwitchTrack.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    enabled: boolean;
    disabled?: boolean;
    onToggle: (next: boolean) => void;
  };

  let { t, enabled, disabled = false, onToggle }: Props = $props();
</script>

<div class="flex flex-col gap-2 border-t border-(--color-edge) pt-6">
  <div class="flex items-start justify-between gap-4">
    <div class="flex flex-col gap-1">
      <p id="addon-local-network-label" class="m-0 text-sm font-medium text-(--color-primary)">
        {t('addons.localNetwork.label')}
      </p>
      <p id="addon-local-network-description" class="m-0 text-xs text-(--color-text-muted)">
        {t('addons.localNetwork.description')}
      </p>
    </div>
    <button
      type="button"
      role="switch"
      aria-checked={enabled}
      aria-labelledby="addon-local-network-label"
      aria-describedby={enabled
        ? 'addon-local-network-description addon-local-network-warning'
        : 'addon-local-network-description'}
      {disabled}
      data-testid="addon-local-network-switch"
      class="inline-flex shrink-0 cursor-pointer rounded-full focus-visible:ring-2 focus-visible:ring-(--color-brand) focus-visible:outline-none disabled:cursor-not-allowed disabled:opacity-60"
      onclick={() => onToggle(!enabled)}
    >
      <SwitchTrack checked={enabled} />
    </button>
  </div>
  {#if enabled}
    <p id="addon-local-network-warning" class="m-0 text-xs text-(--color-text-muted)">
      {t('addons.localNetwork.warning')}
    </p>
  {/if}
</div>
