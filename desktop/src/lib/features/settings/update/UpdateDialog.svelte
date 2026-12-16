<script lang="ts">
  import { openUrl } from '@tauri-apps/plugin-opener';
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import { defaultPluginUpdatePorts, type PluginUpdatePorts } from './updateChecker';
  import { navigationState } from '$lib/shared/stores/NavigationDomainState.svelte';
  import { megabytes, updatePrompt } from './updatePrompt.svelte';

  /**
   * The app's single update dialog. It reads [updatePrompt], so the launch
   * check, the periodic check and Settings → About all open the same dialog
   * from wherever the reader is.
   */
  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    ports?: PluginUpdatePorts;
  };

  let { t, ports }: Props = $props();

  /** Highlights shown before folding the rest into "and N more". */
  const SHOWN_HIGHLIGHTS = 5;
  const RELEASES_URL = 'https://github.com/JuanCamacho198/NEXO/releases/tag/desktop-v';

  const offer = $derived(updatePrompt.offer);
  const shown = $derived(offer?.highlights.slice(0, SHOWN_HIGHLIGHTS) ?? []);
  const hidden = $derived(Math.max(0, (offer?.highlights.length ?? 0) - SHOWN_HIGHLIGHTS));
  const progress = $derived(
    updatePrompt.totalBytes
      ? t('update.progress', {
          downloaded: megabytes(updatePrompt.downloadedBytes),
          total: megabytes(updatePrompt.totalBytes),
          percent: updatePrompt.percent ?? 0,
        })
      : t('update.progressUnknown', { downloaded: megabytes(updatePrompt.downloadedBytes) }),
  );

  const openDetails = (): void => {
    updatePrompt.close();
    navigationState.navigateToSettings('acerca');
  };

  const usePorts = (): PluginUpdatePorts => ports ?? defaultPluginUpdatePorts();
</script>

{#if offer}
  <Modal bind:open={updatePrompt.open} title={t('update.availableTitle')} size="md">
    {#snippet children()}
      <div class="flex flex-col gap-4" data-testid="update-dialog">
        <p class="text-sm text-(--color-text-muted)">
          {t('update.availableBody', {
            version: offer.feedVersion,
            current: offer.installedVersion,
          })}
        </p>

        <section>
          <h3 class="mb-1.5 text-xs font-semibold tracking-wide text-(--color-primary) uppercase">
            {t('update.whatsNew')}
          </h3>
          {#if shown.length > 0}
            <ul class="m-0 list-disc space-y-1 pl-5 text-sm text-(--color-secondary)">
              {#each shown as highlight (highlight)}
                <li>{highlight}</li>
              {/each}
            </ul>
            {#if hidden > 0}
              <p class="mt-1.5 text-xs text-(--color-text-muted)">
                {t('update.moreChanges', { count: hidden })}
              </p>
            {/if}
          {:else}
            <p class="text-sm text-(--color-secondary)">{t('update.genericNotes')}</p>
          {/if}
          <div class="mt-2">
            <Button
              variant="link"
              size="sm"
              onclick={() => void openUrl(`${RELEASES_URL}${offer.feedVersion}`)}
            >
              {t('update.fullNotes')}
            </Button>
          </div>
        </section>

        {#if updatePrompt.phase === 'downloading'}
          <div role="status" aria-live="polite">
            <div
              class="h-1.5 w-full overflow-hidden rounded-full bg-(--color-edge)"
              role="progressbar"
              aria-label={t('update.downloading')}
              aria-valuemin={0}
              aria-valuemax={100}
              aria-valuenow={updatePrompt.percent ?? undefined}
            >
              <div
                class="h-full origin-left rounded-full bg-(--color-brand) transition-transform duration-(--duration-fast)"
                style="transform: scaleX({(updatePrompt.percent ?? 0) / 100})"
              ></div>
            </div>
            <p class="mt-1.5 text-xs text-(--color-text-muted) tabular-nums">{progress}</p>
          </div>
        {:else if updatePrompt.phase === 'installed'}
          <p class="text-sm text-(--color-secondary)" role="status">
            {t('update.relaunchConfirm')}
          </p>
        {:else if updatePrompt.phase === 'failed'}
          <p class="text-sm text-(--color-secondary)" role="status">{t('update.installFailed')}</p>
        {/if}

        <div class="flex justify-end gap-2">
          {#if updatePrompt.phase === 'installed'}
            <Button onclick={() => updatePrompt.close()} variant="ghost" size="sm">
              {t('update.relaunchLater')}
            </Button>
            <Button
              onclick={() => void updatePrompt.restart(usePorts())}
              variant="accent"
              size="sm"
            >
              {t('update.relaunch')}
            </Button>
          {:else}
            <Button onclick={openDetails} variant="ghost" size="sm">
              {t('update.details')}
            </Button>
            <Button
              onclick={() => updatePrompt.remindLater()}
              variant="ghost"
              size="sm"
              disabled={updatePrompt.phase === 'downloading'}
            >
              {t('update.later')}
            </Button>
            <Button
              onclick={() => void updatePrompt.install(usePorts())}
              variant="accent"
              size="sm"
              disabled={updatePrompt.phase === 'downloading'}
            >
              {updatePrompt.phase === 'failed' ? t('update.retry') : t('update.now')}
            </Button>
          {/if}
        </div>
      </div>
    {/snippet}
  </Modal>
{/if}
