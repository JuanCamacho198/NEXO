import { beforeEach, describe, expect, it, vi } from 'vitest';

const invokeMock = vi.fn();

vi.mock('@tauri-apps/api/core', () => ({
  invoke: (...args: unknown[]) => invokeMock(...args) as Promise<unknown>,
}));

import {
  getDefaultReaderSettings,
  getReaderSettings,
  sanitizeReaderSettings,
  upsertReaderSettings,
} from '$lib/shared/api/tauriClient';

type UpsertArgs = { settings: Array<{ key: string; valueJson: string }> };

function savedValue(key: string): string | undefined {
  const [, args] = invokeMock.mock.calls[0] as [string, UpsertArgs];
  return args.settings.find((entry) => entry.key === key)?.valueJson;
}

describe('page-turn animation preference', () => {
  beforeEach(() => {
    invokeMock.mockReset();
  });

  it('defaults to the instant turn the reader always had', () => {
    expect(getDefaultReaderSettings().pageTurnAnimation).toBe('none');
  });

  it('falls back to none for an unknown value', () => {
    expect(sanitizeReaderSettings({ pageTurnAnimation: 'curl' as never }).pageTurnAnimation).toBe(
      'none',
    );
  });

  it('round-trips through the per-device settings store', async () => {
    invokeMock.mockResolvedValue(undefined);
    const saved = await upsertReaderSettings({ pageTurnAnimation: 'slide' });
    expect(saved.pageTurnAnimation).toBe('slide');
    expect(savedValue('reader.pageTurnAnimation')).toBe(JSON.stringify('slide'));

    invokeMock.mockReset();
    invokeMock.mockResolvedValueOnce([
      {
        key: 'reader.pageTurnAnimation',
        valueJson: JSON.stringify('fade'),
        updatedAt: '2026-01-01T00:00:00.000Z',
      },
    ]);
    expect((await getReaderSettings()).pageTurnAnimation).toBe('fade');
  });

  it('reads none from a database written before the key existed', async () => {
    invokeMock.mockResolvedValueOnce([]);
    expect((await getReaderSettings()).pageTurnAnimation).toBe('none');
  });
});

describe('page-turn sound preference', () => {
  beforeEach(() => {
    invokeMock.mockReset();
  });

  it('is off by default, including on a database written before the key existed', async () => {
    expect(getDefaultReaderSettings().pageTurnSound).toBe(false);
    invokeMock.mockResolvedValueOnce([]);
    expect((await getReaderSettings()).pageTurnSound).toBe(false);
  });

  it('round-trips through the per-device settings store', async () => {
    invokeMock.mockResolvedValue(undefined);
    const saved = await upsertReaderSettings({ pageTurnSound: true });
    expect(saved.pageTurnSound).toBe(true);
    expect(savedValue('reader.pageTurnSound')).toBe('true');
  });
});

describe('columns preference', () => {
  beforeEach(() => {
    invokeMock.mockReset();
  });

  it('defaults to auto, including on a database written before the key existed', async () => {
    expect(getDefaultReaderSettings().columns).toBe('auto');
    invokeMock.mockResolvedValueOnce([]);
    expect((await getReaderSettings()).columns).toBe('auto');
  });

  it('falls back to auto for an unknown value', () => {
    expect(sanitizeReaderSettings({ columns: 'three' as never }).columns).toBe('auto');
  });

  it('round-trips through the per-device settings store', async () => {
    invokeMock.mockResolvedValue(undefined);
    const saved = await upsertReaderSettings({ columns: 'two' });
    expect(saved.columns).toBe('two');
    expect(savedValue('reader.columns')).toBe(JSON.stringify('two'));

    invokeMock.mockReset();
    invokeMock.mockResolvedValueOnce([
      {
        key: 'reader.columns',
        valueJson: JSON.stringify('one'),
        updatedAt: '2026-01-01T00:00:00.000Z',
      },
    ]);
    expect((await getReaderSettings()).columns).toBe('one');
  });
});

describe('hyphenation preference', () => {
  beforeEach(() => {
    invokeMock.mockReset();
  });

  it('defaults to on, including on a database written before the key existed', async () => {
    expect(getDefaultReaderSettings().hyphenation).toBe(true);
    invokeMock.mockResolvedValueOnce([]);
    expect((await getReaderSettings()).hyphenation).toBe(true);
  });

  it('round-trips false through the per-device settings store', async () => {
    invokeMock.mockResolvedValue(undefined);
    const saved = await upsertReaderSettings({ hyphenation: false });
    expect(saved.hyphenation).toBe(false);
    expect(savedValue('reader.hyphenation')).toBe('false');
  });
});
