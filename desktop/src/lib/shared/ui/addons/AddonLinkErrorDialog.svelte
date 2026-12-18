<!--
  AddonLinkErrorDialog — an install link (`nexo://install`, `nexo://collection`)
  that failed before there was anything to confirm: one message, one way out.
-->
<script lang="ts">
  import Button from '../forms/Button.svelte';
  import Modal from '../layout/Modal.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import { addonInstallErrorKey } from './addonInstallError';

  type Props = {
    t: (key: MessageKey) => string;
    title: string;
    error: string;
    onclose: () => void;
  };

  let { t, title, error, onclose }: Props = $props();
</script>

<Modal
  open
  size="sm"
  {title}
  noCloseButton
  onOpenChange={(v) => {
    if (!v) onclose();
  }}
>
  {#snippet children()}
    <p class="m-0 text-sm text-(--color-primary)" role="alert">
      {t(addonInstallErrorKey(error))}
    </p>
  {/snippet}
  {#snippet footer()}
    <Button variant="primary" size="sm" onclick={onclose}>{t('common.close')}</Button>
  {/snippet}
</Modal>
