/**
 * Runs the SAME shared fixture as Android's `ReleaseHighlightsFixtureTest`
 * (`packages/release-notes-fixtures/release-notes-fixtures.json`).
 */
import { readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { releaseHighlights } from '$lib/features/settings/update/releaseHighlights';

interface ReleaseNotesFixture {
  name: string;
  input: string;
  expected: string[];
}

function locateFixturesFile(): string {
  let dir = resolve(process.cwd());
  for (;;) {
    const candidate = join(
      dir,
      'packages',
      'release-notes-fixtures',
      'release-notes-fixtures.json',
    );
    try {
      statSync(candidate);
      return candidate;
    } catch {
      const parent = dirname(dir);
      if (parent === dir)
        throw new Error(`release-notes-fixtures.json not found above ${process.cwd()}`);
      dir = parent;
    }
  }
}

const fixtures = JSON.parse(readFileSync(locateFixturesFile(), 'utf-8')) as ReleaseNotesFixture[];

describe('release highlights — shared contract', () => {
  it('pins the load-bearing cases', () => {
    expect(fixtures.length).toBeGreaterThanOrEqual(8);
  });

  it.each(fixtures.map((fixture) => [fixture.name, fixture] as const))('%s', (_name, fixture) => {
    expect(releaseHighlights(fixture.input)).toEqual(fixture.expected);
  });
});
