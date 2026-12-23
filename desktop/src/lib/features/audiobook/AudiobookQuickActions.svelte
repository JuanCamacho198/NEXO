<script lang="ts">
  import Bookmark from 'lucide-svelte/icons/bookmark';
  import Check from 'lucide-svelte/icons/check';
  import Gauge from 'lucide-svelte/icons/gauge';
  import ListMusic from 'lucide-svelte/icons/list-music';
  import Timer from 'lucide-svelte/icons/timer';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import {
    AUDIOBOOK_PLAYBACK_RATES,
    AUDIOBOOK_SLEEP_TIMER_MINUTES,
    type AudiobookPlaybackRate,
    type SleepTimerMode,
  } from './audiobookPlayerStore.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;
  type OpenMenu = 'sleep' | 'speed' | null;

  let {
    t,
    playbackRate,
    sleepTimerMode,
    sleepTimerMinutes,
    sleepTimerRemainingMs,
    skipSilence,
    volumeBoost,
    onOpenChapters,
    onSetSleepTimer,
    onSetPlaybackRate,
    onToggleSkipSilence,
    onCycleVolumeBoost,
    onAddBookmark,
  }: {
    t: Translate;
    playbackRate: AudiobookPlaybackRate;
    sleepTimerMode: SleepTimerMode;
    sleepTimerMinutes: number | null;
    sleepTimerRemainingMs: number | null;
    skipSilence: boolean;
    volumeBoost: number;
    onOpenChapters: () => void;
    onSetSleepTimer: (mode: SleepTimerMode, minutes?: number) => void;
    onSetPlaybackRate: (rate: AudiobookPlaybackRate) => void;
    onToggleSkipSilence: () => void;
    onCycleVolumeBoost: () => void;
    onAddBookmark: () => void;
  } = $props();

  let openMenu = $state<OpenMenu>(null);
  let actionBarEl: HTMLDivElement | undefined = $state();

  const sleepTimerValue = $derived(
    sleepTimerMode === 'minutes' && sleepTimerRemainingMs !== null
      ? 'minutes'
      : sleepTimerMode === 'end_of_chapter'
        ? 'end_of_chapter'
        : 'off',
  );

  const sleepBadge = $derived.by((): string | null => {
    if (sleepTimerMode === 'end_of_chapter') {
      return t('audiobook.player.endOfChapterBadge');
    }
    if (sleepTimerMode === 'minutes' && sleepTimerRemainingMs !== null) {
      return formatCountdown(sleepTimerRemainingMs);
    }
    return null;
  });

  const selectedSleepMinutes = $derived(sleepTimerMode === 'minutes' ? sleepTimerMinutes : null);
  const endOfChapterSelected = $derived(sleepTimerValue === 'end_of_chapter');

  function formatCountdown(ms: number): string {
    const totalSeconds = Math.max(0, Math.ceil(ms / 1000));
    const hours = Math.floor(totalSeconds / 3600);
    const minutes = Math.floor((totalSeconds % 3600) / 60);
    const seconds = totalSeconds % 60;
    const two = (value: number): string => String(value).padStart(2, '0');
    return hours > 0 ? `${hours}:${two(minutes)}:${two(seconds)}` : `${minutes}:${two(seconds)}`;
  }

  function formatSpeed(rate: AudiobookPlaybackRate): string {
    return Number.isInteger(rate) ? `${rate.toFixed(1)}x` : `${rate}x`;
  }

  function formatBoost(level: number): string {
    return `${level.toFixed(1)}x`;
  }

  function selectSleep(mode: SleepTimerMode, minutes?: number): void {
    onSetSleepTimer(mode, minutes);
    openMenu = null;
  }

  function selectSpeed(rate: AudiobookPlaybackRate): void {
    onSetPlaybackRate(rate);
    openMenu = null;
  }

  $effect(() => {
    if (!openMenu) return;
    const onPointerDown = (event: PointerEvent): void => {
      const target = event.target as Node | null;
      if (actionBarEl && target && actionBarEl.contains(target)) return;
      openMenu = null;
    };
    const onKeydown = (event: KeyboardEvent): void => {
      if (event.key === 'Escape') openMenu = null;
    };
    document.addEventListener('pointerdown', onPointerDown);
    window.addEventListener('keydown', onKeydown);
    return () => {
      document.removeEventListener('pointerdown', onPointerDown);
      window.removeEventListener('keydown', onKeydown);
    };
  });
</script>

<div
  bind:this={actionBarEl}
  class="relative grid w-full grid-cols-4 divide-x divide-(--audiobook-glass-border) rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-glass) p-1.5 backdrop-blur-xl"
  data-testid="audiobook-player-quick-actions"
>
  <div class="relative flex">
    <button
      type="button"
      onclick={() => {
        openMenu = null;
        onOpenChapters();
      }}
      data-testid="audiobook-player-action-chapters"
      class="flex w-full cursor-pointer flex-col items-center justify-center gap-1 rounded-xl px-2 py-2 text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
    >
      <ListMusic size={17} strokeWidth={1.9} aria-hidden="true" />
      <span class="text-xs font-medium">{t('audiobook.player.chapters')}</span>
    </button>
  </div>

  <div class="relative flex">
    <button
      type="button"
      onclick={() => (openMenu = openMenu === 'sleep' ? null : 'sleep')}
      aria-haspopup="menu"
      aria-expanded={openMenu === 'sleep'}
      data-testid="audiobook-player-action-sleep"
      class="flex w-full cursor-pointer flex-col items-center justify-center gap-1 rounded-xl px-1.5 py-2 text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
    >
      <Timer size={17} strokeWidth={1.9} aria-hidden="true" />
      <span class="max-w-full truncate text-xs font-medium">{t('audiobook.player.sleepTimer')}</span
      >
      {#if sleepBadge}
        <span
          data-testid="audiobook-player-sleep-badge"
          class="rounded-full bg-(--audiobook-accent) px-1.5 py-0.5 text-micro font-semibold tabular-nums text-(--audiobook-accent-ink)"
        >
          {sleepBadge}
        </span>
      {:else}
        <span class="text-micro text-(--color-text-muted)">{t('audiobook.player.sleepOff')}</span>
      {/if}
    </button>

    {#if openMenu === 'sleep'}
      <div
        role="menu"
        aria-label={t('audiobook.player.sleepTimer')}
        data-testid="audiobook-player-sleep-menu"
        class="absolute bottom-full left-1/2 z-40 mb-2 w-44 -translate-x-1/2 rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-glass-strong) p-1.5 backdrop-blur-2xl"
        style="box-shadow: var(--shadow-panel);"
      >
        <button
          type="button"
          role="menuitemradio"
          aria-checked={sleepTimerValue === 'off'}
          data-testid="audiobook-player-sleep-off"
          onclick={() => selectSleep('off')}
          class="flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl px-3 py-2 text-left text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
        >
          <span>{t('audiobook.player.sleepOff')}</span>
          {#if sleepTimerValue === 'off'}
            <Check size={14} strokeWidth={2.2} aria-hidden="true" />
          {/if}
        </button>
        {#each AUDIOBOOK_SLEEP_TIMER_MINUTES as minutes (minutes)}
          {@const selected = selectedSleepMinutes === minutes}
          <button
            type="button"
            role="menuitemradio"
            aria-checked={selected}
            data-testid={`audiobook-player-sleep-${minutes}`}
            onclick={() => selectSleep('minutes', minutes)}
            class="flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl px-3 py-2 text-left text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
          >
            <span>{t('audiobook.player.sleepMinutes', { minutes })}</span>
            {#if selected}
              <Check size={14} strokeWidth={2.2} aria-hidden="true" />
            {/if}
          </button>
        {/each}
        <button
          type="button"
          role="menuitemradio"
          aria-checked={endOfChapterSelected}
          data-testid="audiobook-player-sleep-end_of_chapter"
          onclick={() => selectSleep('end_of_chapter')}
          class="flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl px-3 py-2 text-left text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
        >
          <span>{t('audiobook.player.endOfChapter')}</span>
          {#if endOfChapterSelected}
            <Check size={14} strokeWidth={2.2} aria-hidden="true" />
          {/if}
        </button>
      </div>
    {/if}
  </div>

  <div class="relative flex">
    <button
      type="button"
      onclick={() => (openMenu = openMenu === 'speed' ? null : 'speed')}
      aria-haspopup="menu"
      aria-expanded={openMenu === 'speed'}
      data-testid="audiobook-player-action-speed"
      class="flex w-full cursor-pointer flex-col items-center justify-center gap-1 rounded-xl px-1.5 py-2 text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
    >
      <Gauge size={17} strokeWidth={1.9} aria-hidden="true" />
      <span class="max-w-full truncate text-xs font-medium">
        {t('audiobook.player.speedAction')}
      </span>
      <span class="text-micro font-medium tabular-nums text-(--color-text-muted)">
        {formatSpeed(playbackRate)}
      </span>
    </button>

    {#if openMenu === 'speed'}
      <div
        role="menu"
        aria-label={t('audiobook.player.speed')}
        data-testid="audiobook-player-speed-menu"
        class="absolute bottom-full left-1/2 z-40 mb-2 grid w-44 -translate-x-1/2 grid-cols-2 gap-0.5 rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-glass-strong) p-1.5 backdrop-blur-2xl"
        style="box-shadow: var(--shadow-panel);"
      >
        {#each AUDIOBOOK_PLAYBACK_RATES as rate (rate)}
          {@const selected = playbackRate === rate}
          <button
            type="button"
            role="menuitemradio"
            aria-checked={selected}
            data-testid={`audiobook-player-speed-${rate}`}
            onclick={() => selectSpeed(rate)}
            class="flex cursor-pointer items-center justify-center gap-1 rounded-xl px-2 py-2 text-xs font-medium transition-colors focus-visible:outline-none {selected
              ? 'bg-(--audiobook-accent) text-(--audiobook-accent-ink)'
              : 'text-(--color-primary) hover:bg-(--audiobook-tile-hover)'}"
          >
            {formatSpeed(rate)}
            {#if selected}
              <Check size={12} strokeWidth={2.4} aria-hidden="true" />
            {/if}
          </button>
        {/each}

        <div
          class="col-span-2 mt-1 flex flex-col gap-0.5 border-t border-(--audiobook-glass-border) pt-1.5"
        >
          <button
            type="button"
            role="menuitemcheckbox"
            aria-checked={skipSilence}
            data-testid="audiobook-player-skip-silence"
            onclick={onToggleSkipSilence}
            class="flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
          >
            <span>{t('audiobook.player.skipSilence')}</span>
            <span
              class="rounded-full px-1.5 py-0.5 text-micro font-semibold {skipSilence
                ? 'bg-(--audiobook-accent) text-(--audiobook-accent-ink)'
                : 'bg-(--audiobook-tile) text-(--color-text-muted)'}"
            >
              {skipSilence ? t('audiobook.player.on') : t('audiobook.player.off')}
            </span>
          </button>
          <button
            type="button"
            role="menuitemcheckbox"
            aria-checked={volumeBoost > 1}
            data-testid="audiobook-player-volume-boost"
            onclick={onCycleVolumeBoost}
            class="flex w-full cursor-pointer items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-xs font-medium text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
          >
            <span>{t('audiobook.player.voiceBoost')}</span>
            <span
              class="rounded-full px-1.5 py-0.5 text-micro font-semibold tabular-nums {volumeBoost >
              1
                ? 'bg-(--audiobook-accent) text-(--audiobook-accent-ink)'
                : 'bg-(--audiobook-tile) text-(--color-text-muted)'}"
            >
              {formatBoost(volumeBoost)}
            </span>
          </button>
        </div>
      </div>
    {/if}
  </div>

  <div class="relative flex">
    <button
      type="button"
      onclick={() => {
        openMenu = null;
        onAddBookmark();
      }}
      data-testid="audiobook-player-action-bookmark"
      class="flex w-full cursor-pointer flex-col items-center justify-center gap-1 rounded-xl px-2 py-2 text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
    >
      <Bookmark size={17} strokeWidth={1.9} aria-hidden="true" />
      <span class="text-xs font-medium">{t('audiobook.player.bookmark')}</span>
    </button>
  </div>
</div>
