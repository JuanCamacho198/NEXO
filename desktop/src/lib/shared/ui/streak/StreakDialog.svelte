<script lang="ts">
  import Flame from 'lucide-svelte/icons/flame';
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import { minutesLeftToday, type ReadingStreak } from '$lib/shared/streak/readingStreak';

  /**
   * What the flame opens, as on Android: the run, what today still asks for,
   * the last seven days, the best run and the goal a day must reach, with the
   * statistics view one click further.
   */
  type Props = {
    open: boolean;
    streak: ReadingStreak;
    /** Oldest first, today last. */
    recent: { day: string; met: boolean }[];
    locale: string;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onOpenStats: () => void;
  };

  let { open = $bindable(), streak, recent, locale, t, onOpenStats }: Props = $props();

  const done = $derived(streak.status === 'DONE_TODAY');
  const daysLabel = (count: number): string =>
    count === 1 ? t('streak.dayInRow') : t('streak.daysInRow', { count });
  const message = $derived(
    streak.status === 'DONE_TODAY'
      ? t('streak.done')
      : t(streak.status === 'AT_RISK' ? 'streak.atRisk' : 'streak.none', {
          minutes: Math.max(1, minutesLeftToday(streak)),
        }),
  );

  function weekday(day: string, style: 'narrow' | 'long'): string {
    // Noon UTC keeps the calendar day whatever the viewer's zone.
    return new Intl.DateTimeFormat(locale, { weekday: style, timeZone: 'UTC' }).format(
      new Date(`${day}T12:00:00Z`),
    );
  }
</script>

<Modal bind:open title={t('streak.title')} size="sm">
  {#snippet children()}
    <div class="flex flex-col items-center text-center" data-testid="streak-dialog">
      <Flame
        size={56}
        strokeWidth={1.6}
        fill={done ? 'currentColor' : 'none'}
        class={done ? 'text-(--color-brand-text)' : 'text-(--color-text-muted)'}
        aria-hidden="true"
      />
      <p class="mt-2 text-2xl font-bold tracking-[-0.01em] text-(--color-primary)">
        {daysLabel(streak.days)}
      </p>
      <p class="mt-1 text-sm text-(--color-text-muted)">{message}</p>

      <p class="mt-6 text-xs font-medium text-(--color-text-muted)">{t('streak.week')}</p>
      <ol class="m-0 mt-2 flex list-none gap-2.5 p-0">
        {#each recent as entry, i (entry.day)}
          {@const isToday = i === recent.length - 1}
          <li
            class="flex flex-col items-center gap-1"
            aria-label={t(entry.met ? 'streak.dayMet' : 'streak.dayMissed', {
              day: weekday(entry.day, 'long'),
            })}
          >
            <span
              class="flex size-8 items-center justify-center rounded-full {entry.met
                ? 'bg-(--color-brand) text-(--color-brand-on)'
                : 'bg-(--color-surface-subtle) border border-(--color-edge)'} {isToday && !entry.met
                ? 'ring-2 ring-(--color-brand)/60'
                : ''}"
              aria-hidden="true"
            >
              {#if entry.met}<Flame size={14} strokeWidth={2} fill="currentColor" />{/if}
            </span>
            <span
              class="text-xs {isToday
                ? 'font-semibold text-(--color-primary)'
                : 'text-(--color-text-muted)'}"
              aria-hidden="true">{weekday(entry.day, 'narrow')}</span
            >
          </li>
        {/each}
      </ol>

      <div class="mt-6 grid w-full grid-cols-2 gap-3 text-left">
        <div class="rounded-(--radius-md) bg-(--color-surface-subtle) px-4 py-3">
          <p class="text-xs text-(--color-text-muted)">{t('streak.best')}</p>
          <p class="text-sm font-bold text-(--color-primary)">{daysLabel(streak.best)}</p>
        </div>
        <div class="rounded-(--radius-md) bg-(--color-surface-subtle) px-4 py-3">
          <p class="text-xs text-(--color-text-muted)">{t('streak.goal')}</p>
          <p class="text-sm font-bold text-(--color-primary)">
            {t('streak.minutes', { count: streak.goalMinutes })}
          </p>
        </div>
      </div>

      <button
        type="button"
        class="mt-6 w-full rounded-(--radius-md) bg-(--color-brand-soft) px-4 py-2.5 text-sm font-semibold text-(--color-brand-text) hover:bg-(--color-brand)/20"
        onclick={() => {
          open = false;
          onOpenStats();
        }}
      >
        {t('streak.openStats')}
      </button>
    </div>
  {/snippet}
</Modal>
