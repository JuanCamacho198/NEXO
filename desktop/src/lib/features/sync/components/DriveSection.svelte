<script lang="ts">
  import CircleAlert from 'lucide-svelte/icons/circle-alert';
  import GoogleDriveIcon from '$lib/shared/ui/icons/GoogleDriveIcon.svelte';
  import { panelClass } from '$lib/shared/ui/emberStyles';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import { authState } from '$lib/shared/stores/AuthState.svelte';
  import { driveState } from '$lib/shared/stores/driveState.svelte';
  import { canConnectDrive } from '$lib/shared/services/driveAccount';
  import {
    beginDriveConnect,
    disconnectDrive,
    isDriveAuthorized,
  } from '$lib/shared/services/DriveConnectService';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import type { MessageKey } from '$lib/shared/i18n';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { t }: Props = $props();

  const isAuthorized = $derived(driveState.isAuthorized);
  const isConnecting = $derived(driveState.isConnecting);
  const lastError = $derived(driveState.lastError);
  // Read with the user id, so it follows an account change.
  const canConnect = $derived(authState.userId !== undefined && canConnectDrive());
  const showError = $derived(!isAuthorized && !isConnecting && lastError !== null && canConnect);
  const isLost = $derived(lastError === 'AUTH_REQUIRED');
  const isIdentityConflict = $derived(lastError === 'identity_already_exists');
  const errorText = $derived(
    lastError === 'DRIVE_OFFLINE'
      ? t('settings.sync.drive.offline')
      : isIdentityConflict
        ? t('settings.sync.drive.identityAlreadyExists')
        : isLost
          ? t('settings.sync.drive.lost')
          : t('settings.sync.drive.connectFailed'),
  );

  const iconBadgeClass = $derived(
    isConnecting
      ? 'bg-(--color-brand-soft) text-(--color-brand-text)'
      : showError
        ? 'bg-(--color-error)/12 text-(--color-error)'
        : isAuthorized
          ? 'bg-(--color-success)/12 text-(--color-success)'
          : 'bg-(--color-surface-subtle) text-(--color-primary)',
  );

  const hasActions = $derived(!isConnecting && (showError || isAuthorized || canConnect));

  $effect(() => {
    void isDriveAuthorized();
  });

  async function handleConnect(): Promise<void> {
    const result = await beginDriveConnect();
    // beginDriveConnect feeds driveState itself; surface failures only —
    // cancel stays silent (Android parity), success flips the section.
    if (result.kind === 'failure') {
      // The technical message is already in the log; the reader gets plain copy.
      pushToast(
        'error',
        result.code === 'identity_already_exists'
          ? t('settings.sync.drive.identityAlreadyExists')
          : t('settings.sync.drive.connectFailed'),
      );
    } else if (result.kind === 'success') {
      pushToast('success', t('settings.sync.drive.connected'));
    }
  }

  async function handleDisconnect(): Promise<void> {
    await disconnectDrive();
    pushToast('success', t('settings.sync.drive.disconnected'));
  }
</script>

<section class="{panelClass} flex flex-col justify-between gap-4 p-5">
  <div class="space-y-4">
    <div class="flex items-start gap-3">
      <div
        class="flex size-9 shrink-0 items-center justify-center rounded-(--radius-md) {iconBadgeClass}"
        aria-hidden="true"
      >
        <GoogleDriveIcon size={18} />
      </div>
      <div class="min-w-0 flex-1">
        <div class="flex flex-wrap items-center gap-2">
          <h2 class="m-0 text-base font-semibold text-(--color-primary)">
            {t('settings.sync.drive.title')}
          </h2>
          {#if isConnecting}
            <span
              class="inline-flex items-center gap-1.5 rounded-full border border-(--color-brand)/30 bg-(--color-brand-soft) px-2.5 py-0.5 text-xs font-medium text-(--color-brand-text)"
            >
              <span
                class="size-1.5 shrink-0 animate-pulse rounded-full bg-(--color-brand)"
                aria-hidden="true"
              ></span>
              {t('settings.sync.drive.connecting')}
            </span>
          {:else if !showError}
            <span
              class="inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium {isAuthorized
                ? 'border-(--color-success)/30 bg-(--color-success)/10 text-(--color-success)'
                : 'border-(--color-edge) bg-(--color-surface-subtle) text-(--color-text-muted)'}"
            >
              <span
                class="size-1.5 shrink-0 rounded-full {isAuthorized
                  ? 'bg-(--color-success)'
                  : 'bg-(--color-text-muted)'}"
                aria-hidden="true"
              ></span>
              {isAuthorized
                ? t('settings.sync.drive.connected')
                : t('settings.sync.drive.notConnected')}
            </span>
          {/if}
        </div>
        <p class="mt-1 mb-0 text-sm leading-relaxed text-(--color-text-muted)">
          {t(
            isAuthorized || canConnect
              ? 'settings.sync.drive.description'
              : 'settings.sync.drive.googleOnly',
          )}
        </p>
      </div>
    </div>

    {#if showError}
      <div
        class="flex items-start gap-2 rounded-(--radius-md) border border-(--color-error)/35 bg-(--color-error)/10 px-3 py-2 text-xs text-(--color-error)"
        role="alert"
      >
        <CircleAlert size={14} strokeWidth={2} class="mt-0.5 shrink-0" aria-hidden="true" />
        <span>{errorText}</span>
      </div>
    {/if}
  </div>

  {#if hasActions}
    <div
      class="mt-auto flex flex-wrap items-center justify-end gap-2 border-t border-(--color-edge)/60 pt-3.5"
    >
      {#if showError}
        {#if isLost}
          <Button variant="secondary" size="sm" onclick={() => void handleDisconnect()}>
            <span>{t('settings.sync.drive.disconnect')}</span>
          </Button>
        {/if}
        <Button
          variant="accent"
          size="sm"
          data-testid="drive-retry"
          onclick={() => void handleConnect()}
        >
          <span
            >{t(
              isIdentityConflict
                ? 'settings.sync.drive.chooseAnotherAccount'
                : isLost
                  ? 'settings.sync.drive.connect'
                  : 'error.retry',
            )}</span
          >
        </Button>
      {:else if isAuthorized}
        <Button
          variant="secondary"
          size="sm"
          data-testid="drive-disconnect"
          onclick={() => void handleDisconnect()}
        >
          <span>{t('settings.sync.drive.disconnect')}</span>
        </Button>
      {:else if canConnect}
        <Button
          variant="accent"
          size="sm"
          data-testid="drive-connect"
          onclick={() => void handleConnect()}
        >
          <span>{t('settings.sync.drive.connect')}</span>
        </Button>
      {/if}
    </div>
  {/if}
</section>
