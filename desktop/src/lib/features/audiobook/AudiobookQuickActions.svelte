<script lang="ts">
  import Bookmark from 'lucide-svelte/icons/bookmark';
  import Check from 'lucide-svelte/icons/check';
  import Gauge from 'lucide-svelte/icons/gauge';
  import ListMusic from 'lucide-svelte/icons/list-music';
  import Minus from 'lucide-svelte/icons/minus';
  import Plus from 'lucide-svelte/icons/plus';
  import Timer from 'lucide-svelte/icons/timer';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import {
    AUDIOBOOK_MAX_PLAYBACK_RATE,
    AUDIOBOOK_MIN_PLAYBACK_RATE,
    AUDIOBOOK_PLAYBACK_RATE_PRESETS,
    AUDIOBOOK_PLAYBACK_RATE_STEP,
    AUDIOBOOK_SKIP_INTERVAL_OPTIONS,
    AUDIOBOOK_SLEEP_TIMER_MINUTES,
    DEFAULT_SKIP_BACK_SECONDS,
    DEFAULT_SKIP_FORWARD_SECONDS,
    type AudiobookPlaybackRate,
    type AudiobookSkipIntervalSeconds,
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
    effectsRequireOffline = false,
    skipBackSeconds = DEFAULT_SKIP_BACK_SECONDS,
    skipForwardSeconds = DEFAULT_SKIP_FORWARD_SECONDS,
    chapterBookmarkCount = 0,
    bookmarkJustSaved = false,
    onOpenChapters,
    onSetSleepTimer,
    onSetPlaybackRate,
    onToggleSkipSilence,
    onCycleVolumeBoost,
    onSetSkipBackSeconds = undefined,
    onSetSkipForwardSeconds = undefined,
    onAddBookmark,
  }: {
    t: Translate;
    playbackRate: AudiobookPlaybackRate;
    sleepTimerMode: SleepTimerMode;
    sleepTimerMinutes: number | null;
    sleepTimerRemainingMs: number | null;
    skipSilence: boolean;
    volumeBoost: number;
    effectsRequireOffline?: boolean;
    skipBackSeconds?: AudiobookSkipIntervalSeconds;
    skipForwardSeconds?: AudiobookSkipIntervalSeconds;
    chapterBookmarkCount?: number;
    bookmarkJustSaved?: boolean;
    onOpenChapters: () => void;
    onSetSleepTimer: (mode: SleepTimerMode, minutes?: number) => void;
    onSetPlaybackRate: (rate: AudiobookPlaybackRate) => void;
    onToggleSkipSilence: () => void;
    onCycleVolumeBoost: () => void;
    onSetSkipBackSeconds?: (seconds: AudiobookSkipIntervalSeconds) => void;
    onSetSkipForwardSeconds?: (seconds: AudiobookSkipIntervalSeconds) => void;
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
  const voiceBoostEnabled = $derived(volumeBoost > 1);

  function formatCountdown(ms: number): string {
    const totalSeconds = Math.max(0, Math.ceil(ms / 1000));
    const hours = Math.floor(totalSeconds / 3600);
    const minutes = Math.floor((totalSeconds % 3600) / 60);
    const seconds = totalSeconds % 60;
    const two = (value: number): string => String(value).padStart(2, '0');
    return hours > 0 ? `${hours}:${two(minutes)}:${two(seconds)}` : `${minutes}:${two(seconds)}`;
  }

  function formatSpeed(rate: AudiobookPlaybackRate): string {
    const rounded = Math.round(rate * 100) / 100;
    if (Number.isInteger(rounded)) return `${rounded.toFixed(1)}x`;
    return `${rounded}x`;
  }

  function formatBoost(level: number): string {
    return `${level.toFixed(1)}x`;
  }

  function selectSleep(mode: SleepTimerMode, minutes?: number): void {
    onSetSleepTimer(mode, minutes);
    openMenu = null;
  }

  function selectSpeedPreset(rate: AudiobookPlaybackRate): void {
    onSetPlaybackRate(rate);
  }

  function stepSpeed(delta: number): void {
    const next = Math.min(
      AUDIOBOOK_MAX_PLAYBACK_RATE,
      Math.max(AUDIOBOOK_MIN_PLAYBACK_RATE, Math.round((playbackRate + delta) * 100) / 100),
    );
    onSetPlaybackRate(next);
  }

  function onSpeedSliderInput(event: Event): void {
    const value = Number((event.currentTarget as HTMLInputElement).value);
    if (Number.isFinite(value)) onSetPlaybackRate(value);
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
      <span class="whitespace-nowrap text-xs font-medium">{t('audiobook.player.sleepTimer')}</span>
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
        class="absolute bottom-full left-1/2 z-40 mb-2.5 w-48 -translate-x-1/2 rounded-2xl border border-white/10 bg-(--color-surface-overlay) p-1.5 shadow-2xl backdrop-blur-xl"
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
        class="absolute bottom-full left-1/2 z-40 mb-2.5 flex w-76 -translate-x-1/2 flex-col gap-3.5 rounded-2xl border border-white/10 bg-(--color-surface-overlay) p-3.5 text-left shadow-2xl backdrop-blur-xl"
      >
        <div class="flex flex-col gap-2.5">
          <div class="flex items-center justify-between gap-2">
            <span class="text-xs font-semibold text-(--color-primary)">
              {t('audiobook.player.speed')}
            </span>
            <div class="flex items-center gap-1.5">
              <button
                type="button"
                data-testid="audiobook-player-speed-decrease"
                aria-label={t('audiobook.player.speedDecrease')}
                disabled={playbackRate <= AUDIOBOOK_MIN_PLAYBACK_RATE}
                onclick={() => stepSpeed(-AUDIOBOOK_PLAYBACK_RATE_STEP)}
                class="inline-flex size-6 cursor-pointer items-center justify-center rounded-full border border-white/10 bg-white/6 text-(--color-primary) transition-colors hover:bg-white/12 focus-visible:outline-none disabled:cursor-not-allowed disabled:opacity-40"
              >
                <Minus size={12} strokeWidth={2.2} aria-hidden="true" />
              </button>
              <span
                data-testid="audiobook-player-speed-value"
                class="min-w-11 text-center text-xs font-semibold tabular-nums text-(--color-primary)"
              >
                {formatSpeed(playbackRate)}
              </span>
              <button
                type="button"
                data-testid="audiobook-player-speed-increase"
                aria-label={t('audiobook.player.speedIncrease')}
                disabled={playbackRate >= AUDIOBOOK_MAX_PLAYBACK_RATE}
                onclick={() => stepSpeed(AUDIOBOOK_PLAYBACK_RATE_STEP)}
                class="inline-flex size-6 cursor-pointer items-center justify-center rounded-full border border-white/10 bg-white/6 text-(--color-primary) transition-colors hover:bg-white/12 focus-visible:outline-none disabled:cursor-not-allowed disabled:opacity-40"
              >
                <Plus size={12} strokeWidth={2.2} aria-hidden="true" />
              </button>
            </div>
          </div>

          <input
            type="range"
            min={AUDIOBOOK_MIN_PLAYBACK_RATE}
            max={AUDIOBOOK_MAX_PLAYBACK_RATE}
            step={AUDIOBOOK_PLAYBACK_RATE_STEP}
            value={playbackRate}
            oninput={onSpeedSliderInput}
            aria-label={t('audiobook.player.speed')}
            data-testid="audiobook-player-speed-slider"
            class="h-1.5 w-full cursor-pointer accent-(--audiobook-accent)"
          />

          <div class="grid grid-cols-4 gap-1.5">
            {#each AUDIOBOOK_PLAYBACK_RATE_PRESETS as rate (rate)}
              {@const selected = Math.abs(playbackRate - rate) < 0.001}
              <button
                type="button"
                role="menuitemradio"
                aria-checked={selected}
                data-testid={`audiobook-player-speed-${rate}`}
                onclick={() => selectSpeedPreset(rate)}
                class="flex cursor-pointer items-center justify-center rounded-xl border px-2 py-1.5 text-xs font-medium tabular-nums transition-colors focus-visible:outline-none {selected
                  ? 'border-(--audiobook-accent) bg-(--audiobook-accent) text-(--audiobook-accent-ink)'
                  : 'border-white/8 bg-white/4 text-(--color-primary) hover:bg-white/10'}"
              >
                {formatSpeed(rate)}
              </button>
            {/each}
          </div>
        </div>

        <div class="flex flex-col gap-2 border-t border-white/10 pt-3">
          <button
            type="button"
            role="menuitemcheckbox"
            aria-checked={skipSilence}
            title={effectsRequireOffline ? t('audiobook.player.effectsRequireOffline') : undefined}
            data-testid="audiobook-player-skip-silence"
            onclick={onToggleSkipSilence}
            class="flex w-full cursor-pointer items-center justify-between gap-3 rounded-xl px-2 py-1.5 text-left transition-colors hover:bg-white/6 focus-visible:outline-none"
          >
            <span class="min-w-0 flex-1">
              <span class="block text-xs font-medium text-(--color-primary)">
                {t('audiobook.player.skipSilence')}
              </span>
              <span class="mt-0.5 block text-[11px] leading-snug text-(--color-text-muted)">
                {t('audiobook.player.skipSilenceDesc')}
              </span>
            </span>
            <span
              aria-hidden="true"
              class="relative inline-flex h-5 w-9 shrink-0 items-center rounded-full p-0.5 transition-colors duration-150 {skipSilence
                ? 'bg-(--audiobook-accent)'
                : 'bg-white/15'}"
            >
              <span
                class="size-4 rounded-full bg-white shadow-xs transition-transform duration-150 {skipSilence
                  ? 'translate-x-4'
                  : 'translate-x-0'}"
              ></span>
            </span>
          </button>

          <button
            type="button"
            role="menuitemcheckbox"
            aria-checked={voiceBoostEnabled}
            title={effectsRequireOffline ? t('audiobook.player.effectsRequireOffline') : undefined}
            data-testid="audiobook-player-volume-boost"
            onclick={onCycleVolumeBoost}
            class="flex w-full cursor-pointer items-center justify-between gap-3 rounded-xl px-2 py-1.5 text-left transition-colors hover:bg-white/6 focus-visible:outline-none"
          >
            <span class="min-w-0 flex-1">
              <span class="flex items-center gap-1.5 text-xs font-medium text-(--color-primary)">
                <span>{t('audiobook.player.voiceBoost')}</span>
                {#if voiceBoostEnabled}
                  <span
                    class="rounded-full bg-(--audiobook-accent)/20 px-1.5 py-0.5 text-[10px] font-semibold tabular-nums text-(--audiobook-accent)"
                  >
                    {formatBoost(volumeBoost)}
                  </span>
                {/if}
              </span>
              <span class="mt-0.5 block text-[11px] leading-snug text-(--color-text-muted)">
                {t('audiobook.player.voiceBoostDesc')}
              </span>
            </span>
            <span
              aria-hidden="true"
              class="relative inline-flex h-5 w-9 shrink-0 items-center rounded-full p-0.5 transition-colors duration-150 {voiceBoostEnabled
                ? 'bg-(--audiobook-accent)'
                : 'bg-white/15'}"
            >
              <span
                class="size-4 rounded-full bg-white shadow-xs transition-transform duration-150 {voiceBoostEnabled
                  ? 'translate-x-4'
                  : 'translate-x-0'}"
              ></span>
            </span>
          </button>

          {#if effectsRequireOffline}
            <p
              data-testid="audiobook-player-effects-offline-hint"
              class="m-0 px-2 text-[11px] leading-snug text-(--color-text-muted)"
            >
              {t('audiobook.player.effectsRequireOffline')}
            </p>
          {/if}
        </div>

        {#if onSetSkipBackSeconds || onSetSkipForwardSeconds}
          <div
            class="flex flex-col gap-2 border-t border-white/10 pt-3"
            data-testid="audiobook-player-skip-intervals"
          >
            <span
              class="text-micro font-semibold tracking-wider text-(--color-text-muted) uppercase"
            >
              {t('audiobook.player.skipIntervals')}
            </span>
            {#if onSetSkipBackSeconds}
              <div class="flex items-center justify-between gap-2">
                <span class="text-xs text-(--color-secondary)">
                  {t('audiobook.player.skipBackLabel')}
                </span>
                <div class="grid grid-cols-4 gap-1">
                  {#each AUDIOBOOK_SKIP_INTERVAL_OPTIONS as seconds (seconds)}
                    <button
                      type="button"
                      data-testid={`audiobook-player-skip-back-option-${seconds}`}
                      aria-pressed={skipBackSeconds === seconds}
                      onclick={() => onSetSkipBackSeconds(seconds)}
                      class="cursor-pointer rounded-lg px-2 py-1 text-xs font-medium tabular-nums transition-colors focus-visible:outline-none {skipBackSeconds ===
                      seconds
                        ? 'bg-(--audiobook-accent) text-(--audiobook-accent-ink)'
                        : 'bg-white/5 text-(--color-secondary) hover:bg-white/12 hover:text-(--color-primary)'}"
                    >
                      {seconds}s
                    </button>
                  {/each}
                </div>
              </div>
            {/if}
            {#if onSetSkipForwardSeconds}
              <div class="flex items-center justify-between gap-2">
                <span class="text-xs text-(--color-secondary)">
                  {t('audiobook.player.skipForwardLabel')}
                </span>
                <div class="grid grid-cols-4 gap-1">
                  {#each AUDIOBOOK_SKIP_INTERVAL_OPTIONS as seconds (seconds)}
                    <button
                      type="button"
                      data-testid={`audiobook-player-skip-forward-option-${seconds}`}
                      aria-pressed={skipForwardSeconds === seconds}
                      onclick={() => onSetSkipForwardSeconds(seconds)}
                      class="cursor-pointer rounded-lg px-2 py-1 text-xs font-medium tabular-nums transition-colors focus-visible:outline-none {skipForwardSeconds ===
                      seconds
                        ? 'bg-(--audiobook-accent) text-(--audiobook-accent-ink)'
                        : 'bg-white/5 text-(--color-secondary) hover:bg-white/12 hover:text-(--color-primary)'}"
                    >
                      {seconds}s
                    </button>
                  {/each}
                </div>
              </div>
            {/if}
          </div>
        {/if}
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
      class="relative flex w-full cursor-pointer flex-col items-center justify-center gap-1 rounded-xl px-2 py-2 text-(--color-primary) transition-colors hover:bg-(--audiobook-tile-hover) focus-visible:outline-none"
    >
      <span
        class="relative inline-flex items-center justify-center transition-transform duration-200 {bookmarkJustSaved
          ? 'scale-125 text-(--audiobook-accent)'
          : 'scale-100'}"
      >
        <Bookmark
          size={17}
          strokeWidth={1.9}
          fill={bookmarkJustSaved ? 'currentColor' : 'none'}
          aria-hidden="true"
        />
        {#if chapterBookmarkCount > 0}
          <span
            data-testid="audiobook-player-bookmark-count"
            aria-label={t('audiobook.player.bookmarkCountAria', { count: chapterBookmarkCount })}
            class="absolute -top-1.5 -right-2.5 flex min-w-4 items-center justify-center rounded-full bg-(--audiobook-accent) px-1 text-[10px] leading-4 font-semibold tabular-nums text-(--audiobook-accent-ink)"
          >
            {chapterBookmarkCount}
          </span>
        {/if}
      </span>
      <span class="text-xs font-medium">{t('audiobook.player.bookmark')}</span>
    </button>
  </div>
</div>
