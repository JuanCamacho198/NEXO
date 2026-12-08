<script lang="ts">
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import Panel from '$lib/shared/ui/layout/Panel.svelte';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import { tourState } from './tourState.svelte';

  type Props = {
    t: (key: MessageKey) => string;
    onReset?: () => Promise<void>;
  };
  let { t, onReset = () => tourState.reset() }: Props = $props();

  let isResetting = $state(false);

  // Nothing starts right away: each tour shows again the next time its screen is reached.
  async function handleReset(): Promise<void> {
    if (isResetting) return;
    isResetting = true;
    try {
      await onReset();
    } finally {
      isResetting = false;
    }
    pushToast('success', t('settings.tours.resetDone'));
  }
</script>

<Panel inline title={t('settings.tours.title')} subtitle={t('settings.tours.description')}>
  <Button
    variant="secondary"
    size="md"
    data-testid="settings-tours-reset"
    disabled={isResetting}
    onclick={() => void handleReset()}
  >
    {t('settings.tours.reset')}
  </Button>
</Panel>
