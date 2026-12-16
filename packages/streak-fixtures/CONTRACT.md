# Reading-streak contract

**One streak per account, the same number on every device.**

## The rule

- A **reading day** is the one defined in `packages/reading-day-fixtures`: the
  user's local calendar day, persisted as 00:00 UTC of that day.
- A day **counts** when the minutes read that day, summed over **every device of
  the account**, reach the user's **daily goal** (`user_preferences.daily_goal_minutes`).
  A goal of zero or less counts any reading at all.
- The streak is the run of consecutive counting days that ends:
  - **today**, when today already counts → status `DONE_TODAY`;
  - **yesterday**, when today does not count yet → status `AT_RISK`. Today is
    not over, so the run is still alive until midnight;
  - otherwise the streak is `0` → status `NONE`.
- **Best** is the longest run of counting days in the history the client has.
- Days after today are ignored (clock skew between devices). Runs are never capped.

## Where the minutes come from

A device's local table is not enough: each client drops remote sessions for
books it has not downloaded. Both clients therefore sum the account's
`reading_sessions` rows from Supabase together with their own local rows,
deduplicated by session id. Offline, a client falls back to its local rows.

## Fixture

`streak-fixtures.json` lists `{ today, goalMinutes, days: { "yyyy-MM-dd": minutes },
expected: { days, status, best } }` cases. Both platforms run every case:

| Platform | Rule | Test |
| --- | --- | --- |
| Android | `android/core/model/.../streak/ReadingStreakRule.kt` | `ReadingStreakFixtureTest` (core/domain) |
| Desktop | `desktop/src/lib/shared/streak/readingStreak.ts` | `reading-streak-fixtures.test.ts` |

A change to the rule changes this file first, and both tests must pass with it.
