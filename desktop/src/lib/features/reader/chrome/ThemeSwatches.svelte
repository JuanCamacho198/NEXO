<script lang="ts">
  import { onDestroy } from 'svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { ReaderSettings, ReaderThemeMode } from '$lib/shared/types';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import { THEME_PRESETS } from './readerTextPresets';

  type Props = {
    readerSettings: ReaderSettings;
    onSettingsChange: (settings: ReaderSettings) => void;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let { readerSettings, onSettingsChange, t }: Props = $props();

  const labelMap: Record<ReaderThemeMode, MessageKey> = {
    paper: 'reader.themePaper',
    sepia: 'reader.themeSepia',
    night: 'reader.themeNight',
    oled: 'reader.themeOled',
  };

  /** Light lettering on the dark surfaces, dark lettering on the light ones. */
  const darkSwatch = (theme: ReaderThemeMode): boolean => theme === 'night' || theme === 'oled';

  let poppedTheme = $state<ReaderThemeMode | null>(null);
  let popTimer: ReturnType<typeof setTimeout> | undefined;

  onDestroy(() => clearTimeout(popTimer));

  function handleSelectTheme(next: ReaderThemeMode): void {
    if (readerSettings.themeMode !== next) {
      playUiSound('pill');
    }
    clearTimeout(popTimer);
    poppedTheme = null;
    queueMicrotask(() => {
      poppedTheme = next;
      popTimer = setTimeout(() => {
        poppedTheme = null;
      }, 220);
    });
    onSettingsChange({ ...readerSettings, themeMode: next });
  }
</script>

<div class="grid grid-cols-4 gap-2">
  {#each THEME_PRESETS as theme (theme.name)}
    {@const isActive = readerSettings.themeMode === theme.name}
    <button
      type="button"
      class="swatch-btn group flex cursor-pointer flex-col items-center gap-1.5 rounded-(--radius-md) py-1.5 transition-transform duration-150 ease-(--ease-out) active:scale-[0.97] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand)"
      onclick={() => handleSelectTheme(theme.name)}
      aria-label={t(labelMap[theme.name])}
      aria-pressed={isActive}
    >
      <span
        class="swatch-circle flex size-11 items-center justify-center rounded-full border transition-[transform,background-color,color,border-color,box-shadow] duration-200 ease-out {isActive
          ? 'border-transparent ring-2 ring-(--color-brand) ring-offset-2 ring-offset-(--color-reader-chrome)'
          : 'border-(--color-edge)'}"
        class:swatch-pop={poppedTheme === theme.name}
        style="background-color: {theme.bg};"
      >
        <span
          class="font-serif text-sm font-medium transition-colors duration-200 ease-out"
          class:text-white={darkSwatch(theme.name)}
          class:text-black={!darkSwatch(theme.name)}
        >
          Aa
        </span>
      </span>
      <span
        class="text-xs transition-colors duration-200 ease-out {isActive
          ? 'font-semibold text-(--color-brand-text)'
          : 'text-(--color-text-muted)'}"
        aria-hidden="true"
      >
        {t(labelMap[theme.name])}
      </span>
    </button>
  {/each}
</div>

<style>
  @media (hover: hover) and (pointer: fine) {
    .swatch-btn:hover .swatch-circle {
      transform: scale(1.06);
    }
  }

  .swatch-circle.swatch-pop {
    animation: theme-swatch-pop 200ms var(--ease-out);
  }

  @keyframes theme-swatch-pop {
    0% {
      transform: scale(1);
    }
    50% {
      transform: scale(1.12);
    }
    100% {
      transform: scale(1);
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .swatch-circle.swatch-pop {
      animation: none;
    }
  }
</style>
