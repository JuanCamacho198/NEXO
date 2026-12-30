<script lang="ts">
  import { onDestroy } from 'svelte';
  import { formatChapterProgress, formatMinutes, formatRelativeDate } from '../shelfDetailFormat';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import type { LibraryBookDto } from '$lib/shared/types';
  import type { MessageKey } from '$lib/shared/i18n';

  type Props = {
    book: LibraryBookDto;
    percent: number;
    celebrating?: boolean;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };
  let { book, percent, celebrating = false, t }: Props = $props();
  const chapterLabel = $derived(formatChapterProgress(book, t));
  const clampedFraction = $derived(Math.max(0, Math.min(100, percent)) / 100);

  let autoFlash = $state(false);
  let flashTimer: ReturnType<typeof setTimeout> | undefined;
  let lastPercent: number | null = null;

  onDestroy(() => clearTimeout(flashTimer));

  $effect(() => {
    const current = percent;
    if (lastPercent !== null && lastPercent < 100 && current >= 100) {
      playUiSound('milestone');
      clearTimeout(flashTimer);
      autoFlash = true;
      flashTimer = setTimeout(() => {
        autoFlash = false;
      }, 480);
    }
    lastPercent = current;
  });

  const showFlash = $derived(celebrating || autoFlash);
</script>

<section class="space-y-2" aria-label={t('shelf.progress' as MessageKey)}>
  {#if percent <= 0}
    <p class="text-xs text-(--color-text-muted)">{t('shelf.notStartedYet' as MessageKey)}</p>
  {:else}
    <div class="relative flex items-center gap-3">
      <div
        class="h-1.5 flex-1 overflow-hidden rounded-full bg-(--color-edge)"
        role="progressbar"
        aria-valuenow={percent}
        aria-valuemin={0}
        aria-valuemax={100}
      >
        <div
          class="h-full w-full origin-left rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) transition-transform duration-300 ease-(--ease-out)"
          style="transform: scaleX({clampedFraction})"
        ></div>
      </div>
      <span class="relative text-xs font-medium tabular-nums text-(--color-primary)">
        {percent}%
        {#if showFlash}
          <span class="progress-milestone-flash" aria-hidden="true"></span>
        {/if}
      </span>
    </div>
    <ul class="flex flex-wrap gap-x-4 gap-y-1 text-xs text-(--color-text-muted)">
      {#if chapterLabel}
        <li>{chapterLabel}</li>
      {/if}
      {#if book.totalPages > 0}
        <li>
          {t('shelf.pageOf' as MessageKey, { current: book.currentPage, total: book.totalPages })}
        </li>
      {/if}
      {#if book.minutesRead > 0}
        <li>
          {t('shelf.minutesRead' as MessageKey, { minutes: formatMinutes(book.minutesRead, t) })}
        </li>
      {/if}
      {#if book.progressUpdatedAt}
        <li>
          {t('shelf.lastRead' as MessageKey)}
          {formatRelativeDate(book.progressUpdatedAt, new Date(), t)}
        </li>
      {/if}
    </ul>
  {/if}
</section>

<style>
  .progress-milestone-flash {
    position: absolute;
    inset: -12px;
    border-radius: 9999px;
    pointer-events: none;
    background: radial-gradient(
      circle,
      color-mix(in srgb, var(--color-brand) 42%, transparent) 0%,
      transparent 70%
    );
    animation: progress-radial-flash 450ms var(--ease-out) forwards;
  }

  @keyframes progress-radial-flash {
    0% {
      transform: scale(0.55);
      opacity: 0.9;
    }
    100% {
      transform: scale(1.85);
      opacity: 0;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .progress-milestone-flash {
      animation: none;
    }
  }
</style>
