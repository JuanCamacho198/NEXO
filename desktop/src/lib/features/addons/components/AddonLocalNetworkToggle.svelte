<script lang="ts">
  import type { MessageKey } from '$lib/shared/i18n';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    enabled: boolean;
    disabled?: boolean;
    onToggle: (next: boolean) => void;
  };

  let { t, enabled, disabled = false, onToggle }: Props = $props();
</script>

<div
  class="flex max-w-2xl flex-col gap-2 rounded-lg border border-(--color-border) bg-(--color-surface) p-3"
>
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
      aria-describedby="addon-local-network-description addon-local-network-warning"
      {disabled}
      data-testid="addon-local-network-switch"
      class={`relative h-5 w-9 shrink-0 cursor-pointer rounded-full transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-accent) disabled:cursor-not-allowed disabled:opacity-60 ${enabled ? 'bg-(--color-success)' : 'bg-(--color-border)'}`}
      onclick={() => onToggle(!enabled)}
    >
      <span
        class={`absolute top-0.5 h-4 w-4 rounded-full bg-white transition-all ${enabled ? 'left-4.5' : 'left-0.5'}`}
      ></span>
    </button>
  </div>
  <p id="addon-local-network-warning" class="m-0 text-xs text-(--color-warning)">
    {t('addons.localNetwork.warning')}
  </p>
</div>
