/**
 * Runs the SAME shared fixture as Android's `ReadingStreakFixtureTest`
 * (`packages/streak-fixtures/streak-fixtures.json`): if either client's rule
 * drifts, that client's test fails.
 */
import { readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  computeReadingStreak,
  mergeSessionDays,
  minutesLeftToday,
  type StreakStatus,
} from '$lib/shared/streak/readingStreak';

interface StreakFixture {
  name: string;
  today: string;
  goalMinutes: number;
  days: Record<string, number>;
  expected: { days: number; status: StreakStatus; best: number };
}

function locateFixturesFile(): string {
  let dir = resolve(process.cwd());
  for (;;) {
    const candidate = join(dir, 'packages', 'streak-fixtures', 'streak-fixtures.json');
    try {
      statSync(candidate);
      return candidate;
    } catch {
      const parent = dirname(dir);
      if (parent === dir) throw new Error(`streak-fixtures.json not found above ${process.cwd()}`);
      dir = parent;
    }
  }
}

const fixtures = JSON.parse(readFileSync(locateFixturesFile(), 'utf-8')) as StreakFixture[];

describe('account reading streak — shared contract', () => {
  it('pins the load-bearing cases', () => {
    expect(fixtures.length).toBeGreaterThanOrEqual(10);
  });

  it.each(fixtures.map((fixture) => [fixture.name, fixture] as const))('%s', (_name, fixture) => {
    const streak = computeReadingStreak(fixture.days, fixture.goalMinutes, fixture.today);
    expect({ days: streak.days, status: streak.status, best: streak.best }).toEqual(
      fixture.expected,
    );
  });

  it('says how many minutes today still needs', () => {
    expect(minutesLeftToday(computeReadingStreak({ '2026-12-01': 6 }, 15, '2026-12-01'))).toBe(9);
    expect(minutesLeftToday(computeReadingStreak({ '2026-12-01': 20 }, 15, '2026-12-01'))).toBe(0);
  });
});

describe('account reading days', () => {
  it("adds the other devices' sessions and counts a shared session once", () => {
    const local = [{ id: 'desktop-1', day: '2026-12-01', minutes: 10 }];
    const remote = [
      { id: 'desktop-1', day: '2026-12-01', minutes: 10 },
      { id: 'phone-1', day: '2026-12-01', minutes: 12 },
      { id: 'phone-2', day: '2026-11-30', minutes: 5 },
    ];
    expect(mergeSessionDays(local, remote)).toEqual({ '2026-12-01': 22, '2026-11-30': 5 });
  });

  it('keeps local sessions the cloud has not received yet', () => {
    expect(mergeSessionDays([{ id: 'offline', day: '2026-12-01', minutes: 7 }], [])).toEqual({
      '2026-12-01': 7,
    });
  });
});
