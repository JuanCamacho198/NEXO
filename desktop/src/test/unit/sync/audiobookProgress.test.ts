/**
 * Runs the audiobook progress rule cases in
 * `packages/sync-contract-fixtures/audiobook-progress.json` against
 * `audiobookProgress.ts`. The fixture is loaded directly (not through the
 * shared sync-contract runner) because this codec is desktop-first and WU1
 * committed the file specifically for it: all 26 cases must pass.
 */
import { readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import {
  audiobookOpenPosition,
  audiobookProgressOf,
  parseAudioPosition,
  type AudiobookTrack,
} from '$lib/shared/sync/audiobookProgress';

type Row = { cfiLocation: string; updatedAt: string } | null;

type Input =
  | { op: 'write'; trackIndex: number; positionMs: number; tracks: AudiobookTrack[] }
  | { op: 'read'; cfiLocation: string }
  | { op: 'open'; local: Row; remote: Row };

interface ContractCase {
  name: string;
  input: Input;
  expected: unknown;
}

function locateFixture(file: string): string {
  let dir = resolve(process.cwd());
  for (;;) {
    const candidate = join(dir, 'packages', 'sync-contract-fixtures', file);
    try {
      statSync(candidate);
      return candidate;
    } catch {
      const parent = dirname(dir);
      if (parent === dir) throw new Error(`${file} not found above ${process.cwd()}`);
      dir = parent;
    }
  }
}

const cases = (
  JSON.parse(readFileSync(locateFixture('audiobook-progress.json'), 'utf-8')) as {
    cases: ContractCase[];
  }
).cases;

function actualOf(input: Input): unknown {
  switch (input.op) {
    case 'write': {
      const row = audiobookProgressOf(input.trackIndex, input.positionMs, input.tracks);
      return row && { ...row, locatorJson: JSON.parse(row.locatorJson) as unknown };
    }
    case 'read':
      return parseAudioPosition(input.cfiLocation);
    case 'open':
      return audiobookOpenPosition(input.local, input.remote);
  }
}

describe('sync contract: audiobook progress', () => {
  it('loads every committed case', () => {
    expect(cases).toHaveLength(26);
  });

  for (const contractCase of cases) {
    it(contractCase.name, () => {
      expect(actualOf(contractCase.input)).toEqual(contractCase.expected);
    });
  }
});
