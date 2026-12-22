<script lang="ts">
  import Check from 'lucide-svelte/icons/check';
  import Download from 'lucide-svelte/icons/download';
  import HardDrive from 'lucide-svelte/icons/hard-drive';
  import LoaderCircle from 'lucide-svelte/icons/loader-circle';
  import Play from 'lucide-svelte/icons/play';
  import Square from 'lucide-svelte/icons/square';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import X from 'lucide-svelte/icons/x';
  import type { VoicePack } from './types';
  import type { ReadAloudController } from './useReadAloud.svelte';

  type Props = {
    controller: ReadAloudController;
    locale?: string;
  };

  let { controller, locale = 'es' }: Props = $props();

  const isEs = $derived(locale.toLowerCase().startsWith('es'));
  const needsRuntimeDownload = $derived(
    controller.runtimeStatus !== null && !controller.runtimeStatus.available,
  );
  const runtimeEstimatedBytes = $derived(controller.runtimeStatus?.estimatedBytes ?? 22_927_777);

  function formatMb(bytes: number): string {
    if (bytes <= 0) return '0 MB';
    const mb = bytes / (1024 * 1024);
    return mb < 1 ? '< 1 MB' : `${Math.round(mb)} MB`;
  }

  function formatDownloadProgress(bytesDownloaded: number, totalBytes: number): string {
    if (totalBytes <= 0) return formatMb(bytesDownloaded);
    const downloadedMb = Math.round(bytesDownloaded / (1024 * 1024));
    return `${downloadedMb} / ${formatMb(totalBytes)}`;
  }

  function downloadPhaseLabel(pack: VoicePack): string {
    if (pack.status.status !== 'downloading') return '';
    if (pack.status.phase === 'downloading_runtime') {
      return isEs ? 'Descargando motor de voz…' : 'Downloading voice engine…';
    }
    if (pack.status.phase === 'verifying_runtime') {
      return isEs ? 'Instalando motor de voz…' : 'Installing voice engine…';
    }
    return isEs ? 'Descargando modelo…' : 'Downloading voice model…';
  }

  function downloadPercent(pack: VoicePack): number {
    if (pack.status.status !== 'downloading') return 0;
    const { bytesDownloaded, totalBytes } = pack.status;
    if (totalBytes <= 0) return 0;
    return Math.min(100, Math.round((bytesDownloaded / totalBytes) * 100));
  }

  function handleBackdropKeydown(e: KeyboardEvent): void {
    if (e.key === 'Escape') {
      e.stopPropagation();
      controller.closeVoicePicker();
    }
  }
</script>

{#if controller.showVoicePicker}
  <!-- svelte-ignore a11y_no_noninteractive_element_interactions -->
  <div
    data-floating-menu="true"
    data-testid="voice-picker-modal"
    role="dialog"
    aria-modal="true"
    aria-label={isEs ? 'Voces de lectura' : 'Reading voices'}
    tabindex="-1"
    onkeydown={handleBackdropKeydown}
    class="fixed inset-0 z-(--layer-dialog-reader) flex items-center justify-center bg-black/50 p-4 backdrop-blur-xs"
    onclick={(e) => {
      if (e.target === e.currentTarget) controller.closeVoicePicker();
    }}
  >
    <div
      class="flex max-h-[85vh] w-full max-w-xl flex-col overflow-hidden rounded-lg border border-(--color-edge) bg-(--color-elevated) shadow-2xl"
    >
      <!-- Header -->
      <div class="flex items-center justify-between border-b border-(--color-edge) px-5 py-4">
        <div>
          <h2 class="font-inter text-base font-semibold text-(--color-primary)">
            {isEs ? 'Voces de lectura' : 'Reading voices'}
          </h2>
          <p class="mt-0.5 text-xs text-(--color-text-muted)">
            {isEs
              ? 'Elige una voz integrada o descarga modelos neuronales 100% locales.'
              : 'Use the built-in voice or download 100% local neural voice models.'}
          </p>
          {#if needsRuntimeDownload}
            <p
              data-testid="voice-picker-runtime-note"
              class="mt-1 text-[11px] text-(--color-brand-text)"
            >
              {isEs
                ? `La primera descarga incluye el motor de voz (~${formatMb(runtimeEstimatedBytes)}, una sola vez).`
                : `First download includes the voice engine (~${formatMb(runtimeEstimatedBytes)}, one-time).`}
            </p>
          {/if}
        </div>
        <button
          type="button"
          onclick={() => controller.closeVoicePicker()}
          class="flex h-8 w-8 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--color-surface-hover) hover:text-(--color-primary)"
          aria-label={isEs ? 'Cerrar' : 'Close'}
        >
          <X size={16} strokeWidth={2} aria-hidden="true" />
        </button>
      </div>

      <!-- Voice Pack Cards -->
      <div class="flex-1 space-y-3 overflow-y-auto px-5 py-4">
        {#each controller.voicePacks as pack (pack.id)}
          {@const selected = controller.selectedPackId === pack.id}
          {@const isPreviewing = controller.previewingPackId === pack.id}
          {@const pct = downloadPercent(pack)}
          <div
            data-testid="voice-pack-card-{pack.id}"
            class="rounded-md border p-3.5 transition-colors {selected
              ? 'border-(--color-brand) bg-(--color-brand-soft)/40'
              : 'border-(--color-edge) bg-(--color-home-card)'}"
          >
            <div class="flex items-start justify-between gap-3">
              <div class="min-w-0 flex-1">
                <div class="flex flex-wrap items-center gap-2">
                  <span class="font-inter text-sm font-semibold text-(--color-primary)">
                    {isEs ? pack.titleEs : pack.titleEn}
                  </span>
                  <span
                    class="rounded-full px-2 py-0.5 text-[11px] font-medium {pack.tier === 'hd'
                      ? 'bg-(--color-brand-soft) text-(--color-brand-text)'
                      : 'bg-(--color-surface-hover) text-(--color-text-muted)'}"
                  >
                    {isEs ? pack.badgeEs : pack.badgeEn}
                  </span>
                  <span
                    data-testid="voice-pack-size-{pack.id}"
                    class="text-[11px] tabular-nums text-(--color-text-muted)"
                  >
                    {#if pack.id === 'device' || pack.sizeBytes === 0}
                      0 MB
                    {:else if pack.status.status === 'installed' && pack.status.installedBytes > 0}
                      {formatMb(pack.status.installedBytes)}
                    {:else}
                      ~{formatMb(pack.sizeBytes)}
                    {/if}
                  </span>
                </div>
                <p class="mt-1 text-xs leading-relaxed text-(--color-text-muted)">
                  {isEs ? pack.subtitleEs : pack.subtitleEn}
                </p>
              </div>

              <!-- Preview button -->
              <button
                type="button"
                onclick={() => controller.previewVoicePack(pack.id)}
                class="flex h-8 w-8 shrink-0 cursor-pointer items-center justify-center rounded-full border border-(--color-edge) bg-(--color-surface) text-(--color-primary) transition-colors hover:bg-(--color-surface-hover)"
                aria-label={isEs ? 'Escuchar muestra' : 'Preview voice'}
                title={isEs ? 'Escuchar muestra' : 'Preview voice'}
              >
                {#if isPreviewing}
                  <Square size={12} strokeWidth={2.4} class="fill-current" aria-hidden="true" />
                {:else}
                  <Play
                    size={13}
                    strokeWidth={2.2}
                    class="translate-x-0.5 fill-current"
                    aria-hidden="true"
                  />
                {/if}
              </button>
            </div>

            <!-- Kokoro / multi-speaker pills when installed -->
            {#if pack.status.status === 'installed' && pack.speakers.length > 1}
              <div class="mt-2.5 flex flex-wrap gap-1.5">
                {#each pack.speakers as spk (spk.id)}
                  {@const spkActive = selected && controller.selectedSpeakerId === spk.id}
                  <button
                    type="button"
                    onclick={() => controller.selectVoicePack(pack.id, spk.id)}
                    class="cursor-pointer rounded-full border px-2.5 py-1 text-[11px] font-medium transition-colors {spkActive
                      ? 'border-(--color-brand) bg-(--color-brand) text-(--color-brand-on)'
                      : 'border-(--color-edge) bg-(--color-surface) text-(--color-primary) hover:bg-(--color-surface-hover)'}"
                  >
                    {spk.label}
                  </button>
                {/each}
              </div>
            {/if}

            <!-- Status & Actions -->
            <div class="mt-3 flex items-center justify-between gap-2">
              {#if pack.status.status === 'not_installed'}
                <button
                  type="button"
                  onclick={() => void controller.startDownloadPack(pack.id)}
                  class="inline-flex cursor-pointer items-center gap-1.5 rounded-full bg-(--color-brand) px-3.5 py-1.5 text-xs font-medium text-(--color-brand-on) transition-opacity hover:opacity-90"
                >
                  <Download size={13} strokeWidth={2.2} aria-hidden="true" />
                  <span>
                    {isEs
                      ? `Descargar (${formatMb(pack.sizeBytes)})`
                      : `Download (${formatMb(pack.sizeBytes)})`}
                  </span>
                </button>
              {:else if pack.status.status === 'downloading'}
                <div class="flex flex-1 items-center gap-3">
                  <div class="flex-1">
                    <div
                      class="mb-1 flex items-center justify-between gap-2 text-[11px] text-(--color-text-muted)"
                    >
                      <span data-testid="voice-pack-phase-{pack.id}" class="font-medium">
                        {downloadPhaseLabel(pack)}
                      </span>
                      <span class="tabular-nums">
                        {formatDownloadProgress(
                          pack.status.bytesDownloaded,
                          pack.status.totalBytes,
                        )}
                      </span>
                    </div>
                    <div
                      class="h-1.5 w-full overflow-hidden rounded-full bg-(--color-chrome-track)"
                    >
                      <div
                        class="h-full rounded-full bg-(--color-brand) transition-all duration-150"
                        style="width: {pct}%"
                      ></div>
                    </div>
                    <div
                      class="mt-1 flex justify-end text-[11px] tabular-nums text-(--color-text-muted)"
                    >
                      <span>{pct}%</span>
                    </div>
                  </div>
                  <button
                    type="button"
                    onclick={() => void controller.cancelDownloadPack(pack.id)}
                    class="shrink-0 cursor-pointer rounded-full border border-(--color-edge) px-3 py-1 text-xs font-medium text-(--color-primary) hover:bg-(--color-surface-hover)"
                  >
                    {isEs ? 'Cancelar' : 'Cancel'}
                  </button>
                </div>
              {:else if pack.status.status === 'verifying'}
                <div class="flex items-center gap-2 text-xs text-(--color-text-muted)">
                  <LoaderCircle
                    size={14}
                    strokeWidth={2}
                    class="animate-spin text-(--color-brand)"
                    aria-hidden="true"
                  />
                  <span>{isEs ? 'Verificando…' : 'Verifying…'}</span>
                </div>
              {:else if pack.status.status === 'installed'}
                <div class="flex w-full items-center justify-between gap-2">
                  {#if selected}
                    <span
                      class="inline-flex items-center gap-1.5 rounded-full bg-(--color-brand-soft) px-3 py-1 text-xs font-semibold text-(--color-brand-text)"
                    >
                      <Check size={13} strokeWidth={2.4} aria-hidden="true" />
                      <span>{isEs ? 'Seleccionada' : 'Selected'}</span>
                    </span>
                  {:else}
                    <button
                      type="button"
                      onclick={() => controller.selectVoicePack(pack.id)}
                      class="cursor-pointer rounded-full border border-(--color-edge) bg-(--color-surface) px-3.5 py-1 text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--color-surface-hover)"
                    >
                      {isEs ? 'Usar' : 'Use'}
                    </button>
                  {/if}

                  {#if pack.id !== 'device'}
                    <button
                      type="button"
                      onclick={() => void controller.removeVoicePack(pack.id)}
                      class="inline-flex cursor-pointer items-center gap-1 rounded-full px-2.5 py-1 text-xs text-(--color-text-muted) transition-colors hover:bg-red-500/10 hover:text-red-500"
                      title={isEs ? 'Eliminar voz descargada' : 'Delete downloaded voice'}
                    >
                      <Trash2 size={13} strokeWidth={2} aria-hidden="true" />
                      <span>
                        {isEs
                          ? `Eliminar (${formatMb(pack.status.installedBytes || pack.sizeBytes)})`
                          : `Delete (${formatMb(pack.status.installedBytes || pack.sizeBytes)})`}
                      </span>
                    </button>
                  {/if}
                </div>
              {:else if pack.status.status === 'error'}
                <div class="flex w-full items-center justify-between gap-2">
                  <span
                    class="min-w-0 flex-1 truncate text-xs text-red-500"
                    title={pack.status.message}
                  >
                    {pack.status.message}
                  </span>
                  <button
                    type="button"
                    onclick={() => void controller.startDownloadPack(pack.id)}
                    class="shrink-0 cursor-pointer rounded-full bg-(--color-brand) px-3 py-1 text-xs font-medium text-(--color-brand-on) hover:opacity-90"
                  >
                    {isEs ? 'Reintentar' : 'Retry'}
                  </button>
                </div>
              {/if}
            </div>
          </div>
        {/each}
      </div>

      <!-- Storage footer -->
      <div
        class="flex items-center justify-between border-t border-(--color-edge) bg-(--color-home-card)/60 px-5 py-3 text-xs text-(--color-text-muted)"
      >
        <div class="flex items-center gap-1.5">
          <HardDrive size={14} strokeWidth={2} aria-hidden="true" />
          <span class="tabular-nums">
            {isEs
              ? `Espacio usado: ${formatMb(controller.storageUsage.totalBytes)}`
              : `Storage used: ${formatMb(controller.storageUsage.totalBytes)}`}
          </span>
        </div>
        <span>
          {controller.storageUsage.installedCount > 0
            ? isEs
              ? `${controller.storageUsage.installedCount} descargada(s)`
              : `${controller.storageUsage.installedCount} downloaded`
            : isEs
              ? 'Sin descargas'
              : 'No downloads'}
        </span>
      </div>
    </div>
  </div>
{/if}
