<script lang="ts">
  import ChevronDown from 'lucide-svelte/icons/chevron-down';
  import LoaderCircle from 'lucide-svelte/icons/loader-circle';
  import Moon from 'lucide-svelte/icons/moon';
  import Pause from 'lucide-svelte/icons/pause';
  import Play from 'lucide-svelte/icons/play';
  import SkipBack from 'lucide-svelte/icons/skip-back';
  import SkipForward from 'lucide-svelte/icons/skip-forward';
  import Volume2 from 'lucide-svelte/icons/volume-2';
  import X from 'lucide-svelte/icons/x';
  import { READ_ALOUD_SPEEDS, type ReadAloudSpeed, type SleepTimerMode } from './types';
  import type { ReadAloudController } from './useReadAloud.svelte';

  type Props = {
    controller: ReadAloudController;
    locale?: string;
    isFullscreen?: boolean;
  };

  let { controller, locale = 'es', isFullscreen = false }: Props = $props();

  let showSpeedMenu = $state(false);
  let showTimerMenu = $state(false);

  const isEs = $derived(locale.toLowerCase().startsWith('es'));
  const isPlaying = $derived(controller.status === 'playing');
  const isLoading = $derived(controller.status === 'loading');

  const speedLabel = $derived(formatSpeed(controller.speed));

  function formatSpeed(sp: number): string {
    return `${Number.isInteger(sp) ? sp.toFixed(1) : String(sp)}×`;
  }

  $effect(() => {
    if (!controller.active) {
      showSpeedMenu = false;
      showTimerMenu = false;
    }
  });

  const timerOptions = $derived<Array<{ mode: SleepTimerMode; label: string }>>([
    { mode: 'off', label: isEs ? 'Apagado' : 'Off' },
    { mode: '15m', label: '15 min' },
    { mode: '30m', label: '30 min' },
    { mode: 'end-of-chapter', label: isEs ? 'Fin del capítulo' : 'End of chapter' },
  ]);

  const timerBadge = $derived.by(() => {
    if (controller.sleepTimerMode === 'end-of-chapter') {
      return isEs ? 'Fin cap.' : 'End ch.';
    }
    if (controller.sleepTimerRemainingSec !== null) {
      const mins = Math.floor(controller.sleepTimerRemainingSec / 60);
      const secs = controller.sleepTimerRemainingSec % 60;
      return `${mins}:${String(secs).padStart(2, '0')}`;
    }
    return null;
  });

  function selectSpeed(sp: ReadAloudSpeed): void {
    controller.setSpeed(sp);
    showSpeedMenu = false;
  }

  function selectTimer(mode: SleepTimerMode): void {
    controller.setSleepTimer(mode);
    showTimerMenu = false;
  }
</script>

{#if controller.active}
  <div
    data-floating-menu="true"
    data-testid="read-aloud-bar"
    role="region"
    aria-label={isEs ? 'Controles de lectura en voz alta' : 'Read aloud controls'}
    class="pointer-events-auto fixed left-1/2 z-50 w-[min(42rem,calc(100vw-2rem))] -translate-x-1/2 rounded-2xl border border-(--color-edge) bg-(--color-reader-chrome)/95 px-3.5 py-2.5 shadow-xl backdrop-blur-md transition-all duration-200 {isFullscreen
      ? 'bottom-20'
      : 'bottom-18'}"
  >
    {#if controller.runtimeMissingNotice}
      <div
        class="mb-2 flex items-center justify-between gap-2 rounded-lg border border-(--color-edge) bg-(--color-brand-soft)/60 px-2.5 py-1.5 text-xs text-(--color-primary)"
        role="status"
        data-testid="read-aloud-runtime-notice"
      >
        <span class="min-w-0 flex-1 truncate">
          {isEs
            ? 'Motor neural sherpa-onnx no instalado (usando voz del dispositivo).'
            : 'Neural sherpa-onnx runtime not installed (using device voice).'}
        </span>
        <div class="flex shrink-0 items-center gap-2">
          <button
            type="button"
            disabled={controller.installingRuntime}
            class="inline-flex cursor-pointer items-center gap-1 rounded-full bg-(--color-brand) px-2.5 py-0.5 text-[11px] font-medium text-(--color-brand-on) hover:opacity-90 disabled:opacity-60"
            onclick={() => void controller.installNeuralRuntime()}
          >
            {#if controller.installingRuntime}
              <LoaderCircle size={12} strokeWidth={2.2} class="animate-spin" aria-hidden="true" />
              <span>{isEs ? 'Instalando…' : 'Installing…'}</span>
            {:else}
              <span>{isEs ? 'Instalar motor' : 'Install runtime'}</span>
            {/if}
          </button>
          <button
            type="button"
            class="cursor-pointer text-(--color-text-muted) hover:text-(--color-primary)"
            aria-label={isEs ? 'Ocultar aviso' : 'Dismiss notice'}
            onclick={() => controller.dismissRuntimeNotice()}
          >
            <X size={13} strokeWidth={2} aria-hidden="true" />
          </button>
        </div>
      </div>
    {/if}

    {#if controller.errorMessage}
      <div
        class="mb-2 flex items-center justify-between gap-2 rounded-lg bg-red-500/12 px-2.5 py-1.5 text-xs text-red-500"
        role="alert"
      >
        <span class="truncate">{controller.errorMessage}</span>
        <button
          type="button"
          class="shrink-0 cursor-pointer font-medium underline hover:opacity-80"
          onclick={() => controller.play()}
        >
          {isEs ? 'Reintentar' : 'Retry'}
        </button>
      </div>
    {/if}

    <div class="flex items-center justify-between gap-2">
      <!-- Left: transport controls -->
      <div class="flex items-center gap-1">
        <button
          type="button"
          onclick={() => void controller.prevSentence()}
          class="flex h-9 w-9 cursor-pointer items-center justify-center rounded-full text-(--color-primary) transition-colors hover:bg-(--color-surface-hover) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
          aria-label={isEs ? 'Oración anterior' : 'Previous sentence'}
          title={isEs ? 'Oración anterior (Alt+←)' : 'Previous sentence (Alt+←)'}
        >
          <SkipBack size={16} strokeWidth={2} aria-hidden="true" />
        </button>

        <button
          type="button"
          onclick={() => controller.togglePlayPause()}
          class="flex h-10 w-10 cursor-pointer items-center justify-center rounded-full bg-(--color-brand) text-(--color-brand-on) shadow-sm transition-transform hover:opacity-95 active:scale-95 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
          aria-label={isPlaying ? (isEs ? 'Pausar' : 'Pause') : isEs ? 'Reproducir' : 'Play'}
          title={isPlaying
            ? isEs
              ? 'Pausar (Espacio)'
              : 'Pause (Space)'
            : isEs
              ? 'Reproducir (Espacio)'
              : 'Play (Space)'}
          data-testid="read-aloud-play-pause"
        >
          {#if isLoading}
            <LoaderCircle size={18} strokeWidth={2.2} class="animate-spin" aria-hidden="true" />
          {:else if isPlaying}
            <Pause size={18} strokeWidth={2.2} aria-hidden="true" />
          {:else}
            <Play size={18} strokeWidth={2.2} class="translate-x-0.5" aria-hidden="true" />
          {/if}
        </button>

        <button
          type="button"
          onclick={() => void controller.nextSentence()}
          class="flex h-9 w-9 cursor-pointer items-center justify-center rounded-full text-(--color-primary) transition-colors hover:bg-(--color-surface-hover) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
          aria-label={isEs ? 'Oración siguiente' : 'Next sentence'}
          title={isEs ? 'Oración siguiente (Alt+→)' : 'Next sentence (Alt+→)'}
        >
          <SkipForward size={16} strokeWidth={2} aria-hidden="true" />
        </button>
      </div>

      <!-- Center: sentence progress + voice pill -->
      <div class="flex min-w-0 flex-1 items-center justify-center gap-2 px-1">
        {#if controller.totalSentences > 0}
          <span
            class="hidden shrink-0 font-inter text-xs tabular-nums text-(--color-text-muted) sm:inline"
          >
            {controller.currentSentenceIndex + 1} / {controller.totalSentences}
          </span>
        {/if}

        <button
          type="button"
          onclick={() => {
            showSpeedMenu = false;
            showTimerMenu = false;
            controller.openVoicePicker();
          }}
          class="flex min-w-0 max-w-52 cursor-pointer items-center gap-1.5 rounded-full border border-(--color-edge) bg-(--color-home-card) px-3 py-1.5 text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--color-surface-hover) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
          aria-label={isEs ? 'Voces de lectura' : 'Reading voices'}
          title={isEs ? 'Cambiar voz' : 'Change voice'}
          data-testid="read-aloud-voice-button"
        >
          <Volume2
            size={14}
            strokeWidth={2}
            class="shrink-0 text-(--color-brand)"
            aria-hidden="true"
          />
          <span class="truncate">{controller.activeVoiceLabel}</span>
          <ChevronDown size={13} strokeWidth={2} class="shrink-0 opacity-60" aria-hidden="true" />
        </button>
      </div>

      <!-- Right: speed, sleep timer, close -->
      <div class="flex items-center gap-1">
        <!-- Speed popover -->
        <div class="relative">
          <button
            type="button"
            onclick={() => {
              showTimerMenu = false;
              showSpeedMenu = !showSpeedMenu;
            }}
            class="flex h-9 min-w-12 cursor-pointer items-center justify-center rounded-full px-2.5 font-inter text-xs font-semibold tabular-nums text-(--color-primary) transition-colors hover:bg-(--color-surface-hover) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
            aria-label={isEs ? 'Velocidad de lectura' : 'Playback speed'}
            title={isEs ? 'Velocidad' : 'Speed'}
            aria-expanded={showSpeedMenu}
            data-testid="read-aloud-speed-button"
          >
            {speedLabel}
          </button>

          {#if showSpeedMenu}
            <div
              class="absolute right-0 bottom-11 z-50 flex flex-col gap-0.5 rounded-md border border-(--color-edge) bg-(--color-elevated) p-1.5 shadow-xl"
              role="menu"
            >
              {#each READ_ALOUD_SPEEDS as sp (sp)}
                <button
                  type="button"
                  role="menuitemradio"
                  aria-checked={controller.speed === sp}
                  onclick={() => selectSpeed(sp)}
                  class="flex min-w-20 cursor-pointer items-center justify-between rounded-sm px-2.5 py-1.5 text-xs font-medium tabular-nums transition-colors {controller.speed ===
                  sp
                    ? 'bg-(--color-brand-soft) text-(--color-brand-text)'
                    : 'text-(--color-primary) hover:bg-(--color-surface-hover)'}"
                >
                  <span>{formatSpeed(sp)}</span>
                  {#if controller.speed === sp}
                    <span class="h-1.5 w-1.5 rounded-full bg-(--color-brand)"></span>
                  {/if}
                </button>
              {/each}
            </div>
          {/if}
        </div>

        <!-- Sleep timer popover -->
        <div class="relative">
          <button
            type="button"
            onclick={() => {
              showSpeedMenu = false;
              showTimerMenu = !showTimerMenu;
            }}
            class="flex h-9 cursor-pointer items-center gap-1 rounded-full px-2 text-xs font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) {controller.sleepTimerMode !==
            'off'
              ? 'bg-(--color-brand-soft) text-(--color-brand-text)'
              : 'text-(--color-text-muted) hover:bg-(--color-surface-hover) hover:text-(--color-primary)'}"
            aria-label={isEs ? 'Temporizador' : 'Sleep timer'}
            title={isEs ? 'Temporizador' : 'Sleep timer'}
            aria-expanded={showTimerMenu}
            data-testid="read-aloud-timer-button"
          >
            <Moon size={15} strokeWidth={2} aria-hidden="true" />
            {#if timerBadge}
              <span class="tabular-nums">{timerBadge}</span>
            {/if}
          </button>

          {#if showTimerMenu}
            <div
              class="absolute right-0 bottom-11 z-50 flex min-w-40 flex-col gap-0.5 rounded-md border border-(--color-edge) bg-(--color-elevated) p-1.5 shadow-xl"
              role="menu"
            >
              {#each timerOptions as opt (opt.mode)}
                <button
                  type="button"
                  role="menuitemradio"
                  aria-checked={controller.sleepTimerMode === opt.mode}
                  onclick={() => selectTimer(opt.mode)}
                  class="flex cursor-pointer items-center justify-between rounded-sm px-2.5 py-1.5 text-left text-xs font-medium transition-colors {controller.sleepTimerMode ===
                  opt.mode
                    ? 'bg-(--color-brand-soft) text-(--color-brand-text)'
                    : 'text-(--color-primary) hover:bg-(--color-surface-hover)'}"
                >
                  <span>{opt.label}</span>
                  {#if controller.sleepTimerMode === opt.mode}
                    <span class="h-1.5 w-1.5 rounded-full bg-(--color-brand)"></span>
                  {/if}
                </button>
              {/each}
            </div>
          {/if}
        </div>

        <!-- Close button -->
        <button
          type="button"
          onclick={() => controller.stopAndClose()}
          class="flex h-9 w-9 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--color-surface-hover) hover:text-(--color-primary) focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
          aria-label={isEs ? 'Cerrar lectura en voz alta' : 'Close read aloud'}
          title={isEs ? 'Cerrar (Esc)' : 'Close (Esc)'}
          data-testid="read-aloud-close-button"
        >
          <X size={16} strokeWidth={2} aria-hidden="true" />
        </button>
      </div>
    </div>
  </div>
{/if}
