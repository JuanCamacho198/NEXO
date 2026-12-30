<script lang="ts">
  import { onMount } from 'svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import { sectionClass, headingMarker } from '$lib/shared/ui/emberStyles';
  import type { MessageKey } from '$lib/shared/i18n';
  import { audiobookTranscriptionStore } from '$lib/features/audiobook/audiobookTranscriptionStore.svelte';
  import {
    engineHasBuiltInRuntime,
    formatTranscriptionModelSize,
  } from '$lib/features/audiobook/audiobookTranscription';

  type Props = {
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { t }: Props = $props();

  onMount(() => {
    void audiobookTranscriptionStore.loadModels();
    void audiobookTranscriptionStore.loadRuntimeStatus();
  });

  function isDownloading(modelId: string): boolean {
    return audiobookTranscriptionStore.progress[modelId]?.phase === 'progress';
  }

  function progressPercent(modelId: string): number {
    const progress = audiobookTranscriptionStore.progress[modelId];
    if (!progress || progress.totalBytes <= 0) return 0;
    return Math.min(100, Math.round((progress.bytesDownloaded / progress.totalBytes) * 100));
  }

  function bytesLabel(bytes: number): string {
    if (!Number.isFinite(bytes) || bytes <= 0) return '0 MB';
    const mb = bytes / (1024 * 1024);
    return mb >= 1024 ? `${(mb / 1024).toFixed(1)} GB` : `${mb.toFixed(1)} MB`;
  }
</script>

<section class="{sectionClass} space-y-5" data-testid="transcription-models-section">
  <header class="flex flex-col gap-1">
    <div class="flex items-center gap-3">
      <div class="h-6 {headingMarker}" aria-hidden="true"></div>
      <h2 class="m-0 text-xl font-bold tracking-[-0.02em] text-(--color-primary)">
        {t('settings.transcription.title')}
      </h2>
    </div>
    <p class="m-0 max-w-3xl text-sm text-(--color-text-muted)">
      {t('settings.transcription.subtitle')}
    </p>
  </header>

  {#if audiobookTranscriptionStore.error}
    <p
      role="alert"
      class="m-0 rounded-xl border border-(--color-warning)/40 bg-(--color-warning)/10 px-4 py-3 text-sm text-(--color-warning)"
    >
      {audiobookTranscriptionStore.error}
    </p>
  {/if}

  {#if engineHasBuiltInRuntime(audiobookTranscriptionStore.activeModel.engine)}
    <div
      data-testid="transcription-builtin-runtime-status"
      class="rounded-2xl border border-(--color-edge) bg-(--color-surface-subtle) p-4"
    >
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="min-w-0">
          <h3 class="m-0 text-sm font-semibold text-(--color-primary)">
            {t('settings.transcription.builtInRuntimeTitle')}
          </h3>
          <p class="mt-1 mb-0 text-xs font-medium text-(--color-success)">
            {t('settings.transcription.builtInRuntimeReady')}
          </p>
        </div>
      </div>
    </div>
  {:else}
    <div
      data-testid="transcription-runtime-status"
      class="rounded-2xl border border-(--color-edge) bg-(--color-surface-subtle) p-4"
    >
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="min-w-0">
          <h3 class="m-0 text-sm font-semibold text-(--color-primary)">
            {t('settings.transcription.runtimeTitle')}
          </h3>
          <p class="mt-1 mb-0 text-xs text-(--color-text-muted)">
            {#if audiobookTranscriptionStore.isDownloadingRuntime}
              {t('settings.transcription.downloadingRuntime')}
            {:else if audiobookTranscriptionStore.whisperRuntimeReady}
              <span class="font-medium text-(--color-success)">
                {t('settings.transcription.runtimeReady')}
              </span>
            {:else}
              {t('settings.transcription.runtimeMissing')}
            {/if}
            · {t('settings.transcription.runtimeApprox', {
              size: formatTranscriptionModelSize(
                audiobookTranscriptionStore.runtime?.approxSizeBytes ?? 5_000_000,
              ),
            })}
          </p>
        </div>
        {#if audiobookTranscriptionStore.isDownloadingRuntime}
          <Button
            variant="secondary"
            size="sm"
            data-testid="transcription-cancel-runtime"
            onclick={() => void audiobookTranscriptionStore.cancelRuntimeDownload()}
          >
            {t('settings.transcription.cancelDownload')}
          </Button>
        {:else if !audiobookTranscriptionStore.whisperRuntimeReady}
          <Button
            variant="secondary"
            size="sm"
            data-testid="transcription-download-runtime"
            onclick={() => void audiobookTranscriptionStore.downloadRuntime()}
          >
            {t('settings.transcription.downloadRuntime')}
          </Button>
        {/if}
      </div>

      {#if audiobookTranscriptionStore.isDownloadingRuntime}
        <div class="mt-3 space-y-1.5" data-testid="transcription-runtime-progress">
          <div
            role="progressbar"
            aria-valuemin="0"
            aria-valuemax="100"
            aria-valuenow={audiobookTranscriptionStore.runtimePercent}
            class="h-1.5 w-full overflow-hidden rounded-full bg-(--color-edge)"
          >
            <div
              class="h-1.5 rounded-full bg-(--color-brand) transition-all"
              style={`width: ${audiobookTranscriptionStore.runtimePercent}%`}
            ></div>
          </div>
          <p class="m-0 text-xs tabular-nums text-(--color-text-muted)">
            {t('settings.transcription.downloadingRuntimeProgress', {
              percent: audiobookTranscriptionStore.runtimePercent,
            })}
          </p>
        </div>
      {/if}

      {#if audiobookTranscriptionStore.runtimeError && !audiobookTranscriptionStore.isDownloadingRuntime}
        <p role="alert" class="mt-2 mb-0 text-xs text-(--color-danger)">
          {audiobookTranscriptionStore.runtimeError}
        </p>
      {/if}
    </div>
  {/if}

  <div class="flex flex-col gap-3">
    {#each audiobookTranscriptionStore.models as model (model.id)}
      {@const active = audiobookTranscriptionStore.activeModelId === model.id}
      {@const downloading = isDownloading(model.id)}
      {@const progress = audiobookTranscriptionStore.progress[model.id]}
      {@const error = audiobookTranscriptionStore.modelErrors[model.id]}
      <div
        data-testid={`transcription-model-${model.id}`}
        class="rounded-2xl border p-4 transition-colors {active
          ? 'border-(--color-brand) bg-(--color-brand-soft)'
          : 'border-(--color-edge) bg-(--color-surface-subtle)'}"
      >
        <div class="flex flex-wrap items-start justify-between gap-3">
          <div class="min-w-0 flex-1">
            <div class="flex flex-wrap items-center gap-2">
              <h3 class="m-0 text-base font-semibold text-(--color-primary)">{model.label}</h3>
              {#if model.default}
                <span
                  class="rounded-full bg-(--color-brand-soft) px-2 py-0.5 text-micro font-semibold text-(--color-brand-text)"
                >
                  {t('settings.transcription.defaultBadge')}
                </span>
              {/if}
              {#if engineHasBuiltInRuntime(model.engine)}
                <span
                  data-testid={`transcription-builtin-${model.id}`}
                  class="rounded-full bg-(--color-success)/15 px-2 py-0.5 text-micro font-semibold text-(--color-success)"
                >
                  {t('settings.transcription.builtInBadge')}
                </span>
              {/if}
              {#if active}
                <span
                  data-testid={`transcription-active-${model.id}`}
                  class="rounded-full bg-(--color-brand) px-2 py-0.5 text-micro font-semibold text-(--color-brand-on)"
                >
                  {t('settings.transcription.activeBadge')}
                </span>
              {/if}
              {#if model.installed}
                <span
                  data-testid={`transcription-model-ready-${model.id}`}
                  class="rounded-full bg-(--color-success)/15 px-2 py-0.5 text-micro font-semibold text-(--color-success)"
                >
                  {t('settings.transcription.modelReady')}
                </span>
              {/if}
            </div>
            <p class="mt-1 mb-0 text-xs text-(--color-text-muted)">
              {model.engine} · {t('settings.transcription.approxSize', {
                size: formatTranscriptionModelSize(model.approxSizeBytes),
              })} · {model.languages.join(', ')}
            </p>
            {#if model.installed}
              <p
                data-testid={`transcription-installed-${model.id}`}
                class="mt-2 mb-0 text-xs font-medium text-(--color-success)"
              >
                {t('settings.transcription.installedOnDisk', {
                  size: bytesLabel(model.installedBytes),
                })}
              </p>
            {:else}
              <p class="mt-2 mb-0 text-xs text-(--color-text-muted)">
                {t('settings.transcription.notInstalled')}
              </p>
            {/if}
          </div>

          <div class="flex shrink-0 flex-wrap items-center gap-2">
            <Button
              variant={active ? 'accent' : 'secondary'}
              size="sm"
              data-testid={`transcription-use-${model.id}`}
              disabled={active}
              onclick={() => audiobookTranscriptionStore.setActiveModel(model.id)}
            >
              {active ? t('settings.transcription.selected') : t('settings.transcription.useModel')}
            </Button>
            {#if downloading}
              <Button
                variant="secondary"
                size="sm"
                data-testid={`transcription-cancel-${model.id}`}
                onclick={() => void audiobookTranscriptionStore.cancelDownload(model.id)}
              >
                {t('settings.transcription.cancelDownload')}
              </Button>
            {:else if model.installed}
              <Button
                variant="danger-outline"
                size="sm"
                data-testid={`transcription-delete-${model.id}`}
                onclick={() => void audiobookTranscriptionStore.deleteModel(model.id)}
              >
                {t('settings.transcription.delete')}
              </Button>
            {:else}
              <Button
                variant="accent"
                size="sm"
                data-testid={`transcription-download-${model.id}`}
                onclick={() => void audiobookTranscriptionStore.downloadModel(model.id)}
              >
                {t('settings.transcription.download')}
              </Button>
            {/if}
          </div>
        </div>

        {#if downloading && progress}
          <div class="mt-3 space-y-1.5" data-testid={`transcription-progress-${model.id}`}>
            <div
              role="progressbar"
              aria-valuemin="0"
              aria-valuemax="100"
              aria-valuenow={progressPercent(model.id)}
              class="h-1.5 w-full overflow-hidden rounded-full bg-(--color-edge)"
            >
              <div
                class="h-1.5 rounded-full bg-(--color-brand) transition-all"
                style={`width: ${progressPercent(model.id)}%`}
              ></div>
            </div>
            <p class="m-0 text-xs tabular-nums text-(--color-text-muted)">
              {t('settings.transcription.downloading', {
                percent: progressPercent(model.id),
                downloaded: bytesLabel(progress.bytesDownloaded),
                total: bytesLabel(progress.totalBytes),
              })}
            </p>
          </div>
        {/if}

        {#if error}
          <p role="alert" class="mt-2 mb-0 text-xs text-(--color-danger)">{error}</p>
        {/if}
      </div>
    {/each}
  </div>

  <p class="m-0 text-xs text-(--color-text-muted)">
    {engineHasBuiltInRuntime(audiobookTranscriptionStore.activeModel.engine)
      ? t('settings.transcription.builtInRuntimeHint')
      : t('settings.transcription.runtimeHint')}
  </p>
</section>
