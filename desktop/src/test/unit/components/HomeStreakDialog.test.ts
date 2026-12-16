import { fireEvent, render, screen } from '@testing-library/svelte';
import { afterEach, describe, expect, it } from 'vitest';
import HomeStatsGrid from '$lib/features/home/components/HomeStatsGrid.svelte';
import { statsState } from '$lib/shared/stores/StatsDomainState.svelte';
import { messagesEn } from '$lib/shared/i18n/messages.en';

const t = (key: string, params?: Record<string, string | number>): string =>
  ((messagesEn as Record<string, string>)[key] ?? key).replace(
    /\{\{\s*([\w.-]+)\s*\}\}/g,
    (_m, token: string) => String(params?.[token] ?? ''),
  );

function setStreak(status: 'DONE_TODAY' | 'AT_RISK' | 'NONE', days: number): void {
  statsState.streakStatus = status;
  statsState.streakDays = days;
  statsState.accountStreak = { days, status, best: 9, todayMinutes: 5, goalMinutes: 20 };
}

describe('home streak', () => {
  afterEach(() => {
    statsState.accountStreak = null;
    statsState.streakStatus = 'NONE';
  });

  it('tells a screen reader the streak is at risk until today is done', () => {
    setStreak('AT_RISK', 4);
    render(HomeStatsGrid, { props: { t, streakDays: 4 } });

    const button = screen.getByTestId('home-streak');
    expect(button).toHaveAttribute('data-status', 'AT_RISK');
    expect(button).toHaveAccessibleName('Reading streak: 4 days. Read today to keep it');
  });

  it('opens the streak dialog with what today still needs and the best run', async () => {
    setStreak('AT_RISK', 4);
    render(HomeStatsGrid, { props: { t, streakDays: 4 } });

    await fireEvent.click(screen.getByTestId('home-streak'));

    const dialog = await screen.findByTestId('streak-dialog');
    expect(dialog).toHaveTextContent('4 days in a row');
    expect(dialog).toHaveTextContent('Read 15 more min today to keep your streak.');
    expect(dialog).toHaveTextContent('9 days in a row');
    expect(dialog).toHaveTextContent('20 min');
  });

  it('stays a plain figure before the account streak has loaded', () => {
    render(HomeStatsGrid, { props: { t, streakDays: 0 } });

    expect(screen.getByTestId('home-streak')).toBeDisabled();
  });
});
