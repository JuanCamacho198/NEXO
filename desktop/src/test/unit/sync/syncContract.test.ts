/**
 * Runs the shared sync rule cases in `packages/sync-contract-fixtures/` against
 * the desktop implementations. Android is meant to run the same files, so a
 * rule that drifts on either side fails a test. Cases marked `divergent` record
 * a known disagreement between the apps and are skipped until one side changes.
 */
import { readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import type { VersionedSyncRecord } from '$lib/shared/services/storage/StorageProvider';
import { LastWriteWinsResolver } from '$lib/shared/sync/LastWriteWinsResolver';
import {
  type CanonicalLocator,
  charOffsetToProgression,
  deriveLocatorForChapter,
  locatorFromCfi,
  locatorFromJson,
  locatorToJson,
  normalizeHref,
  normalizeLocatorJson,
  parseSpineIndex,
} from '$lib/shared/sync/LocatorCodec';
import { rectJsonToText } from '$lib/shared/sync/highlightRectPayload';
import { pdfBookmarkLocation, pdfPageOfBookmark } from '$lib/shared/sync/bookmarkLocation';
import { pdfOpenPage, pdfPageOfProgress, pdfProgressOf } from '$lib/shared/sync/pdfProgress';

interface ContractCase<I> {
  name: string;
  input: I;
  expected?: unknown;
  divergent?: boolean;
  android?: unknown;
  desktop?: unknown;
}

interface ContractFile<I> {
  cases: ContractCase<I>[];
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

function loadCases<I>(file: string): ContractCase<I>[] {
  return (JSON.parse(readFileSync(locateFixture(file), 'utf-8')) as ContractFile<I>).cases;
}

function runContract<I>(file: string, actualOf: (input: I) => unknown, compare = defaultCompare) {
  const cases = loadCases<I>(file);

  it('has cases to run', () => {
    expect(cases.filter((c) => !c.divergent).length).toBeGreaterThanOrEqual(5);
  });

  for (const c of cases) {
    if (c.divergent) {
      it.skip(`DIVERGENT (Android ${JSON.stringify(c.android)} vs desktop ${JSON.stringify(c.desktop)}): ${c.name}`, () => {});
      continue;
    }
    it(c.name, () => {
      compare(actualOf(c.input), c.expected);
    });
  }
}

function defaultCompare(actual: unknown, expected: unknown) {
  expect(actual).toEqual(expected);
}

/** JSON text produced where an object is expected is compared after parsing; anything else verbatim. */
function compareJsonText(actual: unknown, expected: unknown) {
  if (typeof actual === 'string' && expected !== null && typeof expected === 'object') {
    expect(JSON.parse(actual)).toEqual(expected);
  } else {
    expect(actual).toEqual(expected);
  }
}

describe('sync contract: last-write-wins', () => {
  interface Input {
    local: VersionedSyncRecord | null;
    remote: VersionedSyncRecord;
  }
  const resolver = new LastWriteWinsResolver<VersionedSyncRecord>();
  runContract<Input>('last-write-wins.json', ({ local, remote }) => {
    const winner = resolver.resolve(local, remote);
    if (winner === remote) return 'remote';
    if (winner === local) return 'local';
    return winner;
  });
});

describe('sync contract: locator', () => {
  type Input =
    | { op: 'normalizeHref'; href: string }
    | { op: 'parseSpineIndex'; cfi: string | null }
    | {
        op: 'locatorFromCfi';
        readingOrder: string[];
        cfi: string | null;
        chapter: { chapterChars: number; charOffset: number } | null;
      }
    | { op: 'deriveLocatorForChapter'; readingOrder: string[]; chapterHref: string | null }
    | { op: 'locatorFromJson'; json: string | null }
    | { op: 'normalizeLocatorJson'; json: string | null }
    | { op: 'locatorToJson'; locator: CanonicalLocator }
    | { op: 'charOffsetToProgression'; charOffset: number; chapterChars: number };

  runContract<Input>(
    'locator.json',
    (input) => {
      switch (input.op) {
        case 'normalizeHref':
          return normalizeHref(input.href);
        case 'parseSpineIndex':
          return parseSpineIndex(input.cfi);
        case 'locatorFromCfi':
          return locatorFromCfi(input.readingOrder, input.cfi, input.chapter);
        case 'deriveLocatorForChapter':
          return deriveLocatorForChapter(input.readingOrder, input.chapterHref);
        case 'locatorFromJson':
          return locatorFromJson(input.json);
        case 'normalizeLocatorJson':
          return normalizeLocatorJson(input.json);
        case 'locatorToJson':
          return locatorToJson(input.locator);
        case 'charOffsetToProgression':
          return charOffsetToProgression(input.charOffset, input.chapterChars);
        default:
          throw new Error(`unknown op ${(input as { op: string }).op}`);
      }
    },
    compareJsonText,
  );
});

describe('sync contract: highlight rect payload', () => {
  runContract<{ value: unknown }>(
    'highlight-rect.json',
    ({ value }) => rectJsonToText(value),
    compareJsonText,
  );
});

describe('sync contract: PDF bookmark location', () => {
  type Input = { op: 'read'; location: string } | { op: 'write'; page: number };
  runContract<Input>('bookmark-location.json', (input) =>
    input.op === 'read' ? pdfPageOfBookmark(input.location) : pdfBookmarkLocation(input.page),
  );
});

describe('sync contract: PDF reading progress', () => {
  type Row = { cfiLocation: string; updatedAt: string } | null;
  type Input =
    | { op: 'write'; page: number; total: number; fileName: string }
    | { op: 'read'; cfiLocation: string }
    | { op: 'open'; local: Row; remote: Row };
  runContract<Input>('pdf-progress.json', (input) => {
    switch (input.op) {
      case 'write': {
        const row = pdfProgressOf(input.page, input.total, input.fileName);
        return row && { ...row, locatorJson: JSON.parse(row.locatorJson) as unknown };
      }
      case 'read':
        return pdfPageOfProgress(input.cfiLocation);
      case 'open':
        return pdfOpenPage(input.local, input.remote);
    }
  });
});
