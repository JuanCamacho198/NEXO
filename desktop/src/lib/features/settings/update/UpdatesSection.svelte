<script lang="ts">
  import { onMount } from 'svelte';
  import { openUrl } from '@tauri-apps/plugin-opener';
  import SwitchTrack from '$lib/shared/ui/forms/SwitchTrack.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import Panel from '$lib/shared/ui/layout/Panel.svelte';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import type { MessageKey } from '$lib/shared/i18n';
  import {
    defaultPluginUpdatePorts,
    type PluginUpdatePorts,
    type UpdateCheckDeps,
  } from './updateChecker';
  import {
    formatMegabytes,
    updatePrompt as sharedPrompt,
    type UpdatePromptState,
  } from './updatePrompt.svelte';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    locale: string;
    deps: () => UpdateCheckDeps;
    prompt?: UpdatePromptState;
    ports?: PluginUpdatePorts;
  };

  let { t, locale, deps, prompt = sharedPrompt, ports }: Props = $props();

  const RELEASES_URL = 'https://github.com/JuanCamacho198/NEXO/releases';
  const COLLAPSED_HIGHLIGHTS = 3;

  let now = $state(Date.now());
  let notesExpanded = $state(false);

  onMount(() => {
    const timer = setInterval(() => (now = Date.now()), 30_000);
    return () => clearInterval(timer);
  });

  const usePorts = (): PluginUpdatePorts => ports ?? defaultPluginUpdatePorts();

  const offer = $derived(prompt.offer);
  const status = $derived(prompt.status);
  const checking = $derived(status === 'checking');
  const downloading = $derived(status === 'downloading');
  const showOffer = $derived(
    offer !== null &&
      (status === 'available' ||
        status === 'downloading' ||
        status === 'ready' ||
        status === 'restarting' ||
        (status === 'error' && prompt.phase === 'failed')),
  );
  const highlights = $derived(offer?.highlights ?? []);
  const foldable = $derived(highlights.length > COLLAPSED_HIGHLIGHTS);
  const shownHighlights = $derived(
    foldable && !notesExpanded ? highlights.slice(0, COLLAPSED_HIGHLIGHTS) : highlights,
  );

  const statusLine = $derived.by((): string => {
    if (status === 'checking') return t('update.status.checking');
    if (status === 'available' || prompt.phase === 'failed') {
      return t('update.status.available', { version: offer?.feedVersion ?? '' });
    }
    if (status === 'downloading') return t('update.downloading');
    if (status === 'ready') return t('update.status.ready');
    if (status === 'restarting') return t('update.status.restarting');
    if (status === 'offline') return t('update.status.offline');
    if (status === 'error') return t('update.status.error');
    if (status === 'upToDate') return t('update.status.upToDate');
    return '';
  });

  const errorLine = $derived(prompt.errorKey ? t(prompt.errorKey) : '');

  const checkedLine = $derived.by((): string => {
    if (prompt.lastCheckedAt === null) return '';
    const minutes = Math.max(0, Math.floor((now - prompt.lastCheckedAt) / 60_000));
    if (minutes < 1) return t('update.checkedNow');
    if (minutes < 60) return t('update.checkedMinutes', { count: minutes });
    const hours = Math.floor(minutes / 60);
    if (hours < 24) return t('update.checkedHours', { count: hours });
    return t('update.checkedDays', { count: Math.floor(hours / 24) });
  });

  const progressText = $derived(
    prompt.totalBytes
      ? t('update.progress', {
          downloaded: formatMegabytes(prompt.downloadedBytes, locale),
          total: formatMegabytes(prompt.totalBytes, locale),
          percent: prompt.percent ?? 0,
        })
      : t('update.progressUnknown', {
          downloaded: formatMegabytes(prompt.downloadedBytes, locale),
        }),
  );

  const releasedOn = $derived.by((): string => {
    const parsed = offer?.pubDate ? new Date(offer.pubDate) : null;
    if (!parsed || Number.isNaN(parsed.getTime())) return '';
    return t('update.releasedOn', {
      date: new Intl.DateTimeFormat(locale, { dateStyle: 'medium' }).format(parsed),
    });
  });
</script>

<div data-testid="updates-section">
  <Panel title={t('update.section.title')}>
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div class="flex min-w-0 flex-col gap-0.5" role="status" aria-live="polite">
        <span class="text-sm font-medium text-(--color-primary)" data-testid="update-status-line">
          {statusLine}
        </span>
        {#if status === 'error' && prompt.phase !== 'failed' && errorLine}
          <span class="text-xs text-(--color-text-muted)">{errorLine}</span>
        {:else if checkedLine && (status === 'upToDate' || status === 'available')}
          <span class="text-xs text-(--color-text-muted)">{checkedLine}</span>
        {/if}
      </div>
      <Button
        variant="secondary"
        size="sm"
        disabled={checking || downloading || status === 'restarting'}
        onclick={() => void prompt.runCheck(deps(), { manual: true })}
      >
        {checking ? t('update.checking') : t('update.check')}
      </Button>
    </div>

    {#if showOffer && offer}
      <div class="mt-4 flex flex-col gap-3 border-t border-(--color-edge) pt-4">
        <div class="flex flex-wrap items-baseline gap-x-3 gap-y-1">
          <span class="text-sm font-semibold text-(--color-primary)">
            {t('update.availableBody', {
              version: offer.feedVersion,
              current: offer.installedVersion,
            })}
          </span>
          {#if releasedOn}
            <span class="text-xs text-(--color-text-muted)">{releasedOn}</span>
          {/if}
        </div>

        <section aria-label={t('update.whatsNew')}>
          <h3 class="mb-1.5 text-xs font-semibold tracking-wide text-(--color-primary) uppercase">
            {t('update.whatsNew')}
          </h3>
          {#if highlights.length > 0}
            <ul class="m-0 list-disc space-y-1 pl-5 text-sm text-(--color-secondary)">
              {#each shownHighlights as highlight (highlight)}
                <li>{highlight}</li>
              {/each}
            </ul>
            {#if foldable}
              <Button
                variant="link"
                size="sm"
                class="mt-1"
                aria-expanded={notesExpanded}
                onclick={() => (notesExpanded = !notesExpanded)}
              >
                {notesExpanded ? t('update.showLess') : t('update.showMore')}
              </Button>
            {/if}
          {:else}
            <p class="text-sm text-(--color-secondary)">{t('update.genericNotes')}</p>
          {/if}
        </section>

        {#if downloading}
          <div role="status" aria-live="polite">
            <div
              class="h-1.5 w-full overflow-hidden rounded-full bg-(--color-edge)"
              role="progressbar"
              aria-label={t('update.downloading')}
              aria-valuemin={0}
              aria-valuemax={100}
              aria-valuenow={prompt.percent ?? undefined}
            >
              <div
                class="h-full origin-left rounded-full bg-(--color-brand) transition-transform duration-(--duration-fast)"
                style="transform: scaleX({(prompt.percent ?? 0) / 100})"
              ></div>
            </div>
            <p class="mt-1.5 text-xs text-(--color-text-muted) tabular-nums">{progressText}</p>
            {#if prompt.stalled}
              <p class="mt-1 text-xs text-(--color-secondary)" data-testid="update-stalled">
                {t('update.stalled')}
              </p>
            {/if}
          </div>
        {:else if prompt.phase === 'failed' && errorLine}
          <p class="text-sm text-(--color-secondary)" role="status">{errorLine}</p>
        {/if}

        <div class="flex justify-end gap-2">
          {#if status === 'ready' || status === 'restarting'}
            <Button
              variant="accent"
              size="sm"
              disabled={status === 'restarting'}
              onclick={() => void prompt.restart(usePorts())}
            >
              {t('update.restartToUpdate')}
            </Button>
          {:else if downloading && prompt.stalled}
            <Button variant="accent" size="sm" onclick={() => void prompt.install(usePorts())}>
              {t('update.retry')}
            </Button>
          {:else}
            <Button
              variant="accent"
              size="sm"
              disabled={downloading}
              onclick={() => void prompt.install(usePorts())}
            >
              {prompt.phase === 'failed' ? t('update.retry') : t('update.installNow')}
            </Button>
          {/if}
        </div>
      </div>
    {/if}

    <div class="mt-4 border-t border-(--color-edge) pt-1">
      <Button
        variant="ghost"
        size="md"
        role="switch"
        aria-checked={prompt.autoCheck}
        data-testid="update-auto-check-switch"
        class="-mx-4 w-[calc(100%+2rem)] gap-4"
        onclick={() => {
          const next = !prompt.autoCheck;
          playUiSound(next ? 'tap' : 'toggleOff');
          prompt.setAutoCheck(next);
        }}
      >
        <span class="flex min-w-0 flex-1 flex-col items-start gap-0.5 text-left whitespace-normal">
          <span class="text-(--color-primary)">{t('update.autoCheck')}</span>
          <span class="text-xs font-normal text-(--color-text-muted)"
            >{t('update.autoCheckHint')}</span
          >
        </span>
        <SwitchTrack checked={prompt.autoCheck} />
      </Button>
    </div>
    <div class="mt-1">
      <Button variant="link" size="sm" class="-ml-3" onclick={() => void openUrl(RELEASES_URL)}>
        {t('update.allReleases')}
      </Button>
    </div>
  </Panel>
</div>
