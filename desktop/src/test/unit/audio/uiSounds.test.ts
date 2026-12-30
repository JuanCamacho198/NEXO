import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  isUiSoundsEnabled,
  MAX_UI_SOUND_GAIN,
  playUiSound,
  registerAudiobookPlayingCheck,
  resetUiSoundsStateForTests,
  setAudiobookPlaying,
  setReadAloudActive,
  setUiSoundsEnabled,
  subscribeUiSoundsEnabled,
  UI_SOUND_COOLDOWN_MS,
  UI_SOUNDS_STORAGE_KEY,
  type UiSoundKind,
} from '$lib/shared/audio/uiSounds';

type FakeParam = {
  setValueAtTime: ReturnType<typeof vi.fn>;
  linearRampToValueAtTime: ReturnType<typeof vi.fn>;
  exponentialRampToValueAtTime: ReturnType<typeof vi.fn>;
};

type FakeOscillator = {
  type: OscillatorType;
  frequency: FakeParam;
  connect: ReturnType<typeof vi.fn>;
  start: ReturnType<typeof vi.fn>;
  stop: ReturnType<typeof vi.fn>;
};

type FakeGain = {
  gain: FakeParam;
  connect: ReturnType<typeof vi.fn>;
};

type FakeFilter = {
  type: BiquadFilterType;
  frequency: FakeParam;
  connect: ReturnType<typeof vi.fn>;
};

type FakeAudioContext = {
  state: AudioContextState;
  currentTime: number;
  destination: object;
  resume: ReturnType<typeof vi.fn>;
  createOscillator: ReturnType<typeof vi.fn>;
  createGain: ReturnType<typeof vi.fn>;
  createBiquadFilter: ReturnType<typeof vi.fn>;
  oscillators: FakeOscillator[];
  gains: FakeGain[];
  filters: FakeFilter[];
};

function createFakeParam(): FakeParam {
  return {
    setValueAtTime: vi.fn(),
    linearRampToValueAtTime: vi.fn(),
    exponentialRampToValueAtTime: vi.fn(),
  };
}

function installFakeAudioContext(initialState: AudioContextState = 'running'): {
  instances: FakeAudioContext[];
  ctor: ReturnType<typeof vi.fn>;
} {
  const instances: FakeAudioContext[] = [];
  const ctor = vi.fn(function FakeAudioContextImpl(this: FakeAudioContext) {
    const oscillators: FakeOscillator[] = [];
    const gains: FakeGain[] = [];
    const filters: FakeFilter[] = [];
    const ctx: FakeAudioContext = {
      state: initialState,
      currentTime: 10,
      destination: {},
      resume: vi.fn(async () => {
        ctx.state = 'running';
      }),
      createOscillator: vi.fn(() => {
        const osc: FakeOscillator = {
          type: 'sine',
          frequency: createFakeParam(),
          connect: vi.fn(),
          start: vi.fn(),
          stop: vi.fn(),
        };
        oscillators.push(osc);
        return osc;
      }),
      createGain: vi.fn(() => {
        const node: FakeGain = {
          gain: createFakeParam(),
          connect: vi.fn(),
        };
        gains.push(node);
        return node;
      }),
      createBiquadFilter: vi.fn(() => {
        const filter: FakeFilter = {
          type: 'lowpass',
          frequency: createFakeParam(),
          connect: vi.fn(),
        };
        filters.push(filter);
        return filter;
      }),
      oscillators,
      gains,
      filters,
    };
    instances.push(ctx);
    return ctx;
  });

  (globalThis as unknown as { AudioContext?: unknown }).AudioContext = ctor;
  return { instances, ctor };
}

const originalAudioContext = (globalThis as unknown as { AudioContext?: unknown }).AudioContext;
const originalWebkitAudioContext = (globalThis as unknown as { webkitAudioContext?: unknown })
  .webkitAudioContext;
const originalLocalStorage = (globalThis as unknown as { localStorage?: Storage }).localStorage;

function createMemoryStorage(): Storage {
  const store = new Map<string, string>();
  return {
    get length() {
      return store.size;
    },
    clear() {
      store.clear();
    },
    getItem(key: string) {
      return store.get(key) ?? null;
    },
    key(index: number) {
      return Array.from(store.keys())[index] ?? null;
    },
    removeItem(key: string) {
      store.delete(key);
    },
    setItem(key: string, value: string) {
      store.set(key, String(value));
    },
  };
}

describe('uiSounds Web Audio engine', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-05-01T12:00:00Z'));
    (globalThis as unknown as { localStorage?: Storage }).localStorage = createMemoryStorage();
    resetUiSoundsStateForTests();
    delete (globalThis as unknown as { AudioContext?: unknown }).AudioContext;
    delete (globalThis as unknown as { webkitAudioContext?: unknown }).webkitAudioContext;
  });

  afterEach(() => {
    resetUiSoundsStateForTests();
    if (originalLocalStorage === undefined) {
      delete (globalThis as unknown as { localStorage?: Storage }).localStorage;
    } else {
      (globalThis as unknown as { localStorage?: Storage }).localStorage = originalLocalStorage;
    }
    if (originalAudioContext === undefined) {
      delete (globalThis as unknown as { AudioContext?: unknown }).AudioContext;
    } else {
      (globalThis as unknown as { AudioContext?: unknown }).AudioContext = originalAudioContext;
    }
    if (originalWebkitAudioContext === undefined) {
      delete (globalThis as unknown as { webkitAudioContext?: unknown }).webkitAudioContext;
    } else {
      (globalThis as unknown as { webkitAudioContext?: unknown }).webkitAudioContext =
        originalWebkitAudioContext;
    }
    vi.useRealTimers();
  });

  it('defaults to enabled, persists toggles to localStorage, and notifies subscribers', () => {
    expect(isUiSoundsEnabled()).toBe(true);

    const listener = vi.fn();
    const unsub = subscribeUiSoundsEnabled(listener);

    setUiSoundsEnabled(false);
    expect(isUiSoundsEnabled()).toBe(false);
    expect(localStorage.getItem(UI_SOUNDS_STORAGE_KEY)).toBe('false');
    expect(listener).toHaveBeenLastCalledWith(false);

    setUiSoundsEnabled(true);
    expect(isUiSoundsEnabled()).toBe(true);
    expect(localStorage.getItem(UI_SOUNDS_STORAGE_KEY)).toBe('true');
    expect(listener).toHaveBeenLastCalledWith(true);

    unsub();
    setUiSoundsEnabled(false);
    expect(listener).toHaveBeenCalledTimes(2);
  });

  it('does not crash when AudioContext or localStorage is unavailable in jsdom/node', () => {
    delete (globalThis as unknown as { localStorage?: Storage }).localStorage;
    expect(isUiSoundsEnabled()).toBe(true);
    expect(() => setUiSoundsEnabled(false)).not.toThrow();
    expect(isUiSoundsEnabled()).toBe(false);
    setUiSoundsEnabled(true);
    expect(() => playUiSound('tap')).not.toThrow();
    expect(playUiSound('tap')).toBe(false);
    expect(playUiSound('milestone')).toBe(false);
    expect(playUiSound('star', 5)).toBe(false);
  });

  it('creates AudioContext lazily and resumes when suspended', () => {
    const { ctor, instances } = installFakeAudioContext('suspended');

    // Never instantiated until first play call.
    setUiSoundsEnabled(false);
    expect(playUiSound('tap')).toBe(false);
    expect(ctor).not.toHaveBeenCalled();

    setUiSoundsEnabled(true);
    expect(playUiSound('tap')).toBe(true);
    expect(ctor).toHaveBeenCalledTimes(1);
    expect(instances[0]!.resume).toHaveBeenCalledTimes(1);

    // Reuses the same AudioContext across sounds.
    vi.advanceTimersByTime(100);
    expect(playUiSound('pill')).toBe(true);
    expect(ctor).toHaveBeenCalledTimes(1);
  });

  it('auto-mutes whenever an audiobook is playing', () => {
    const { ctor } = installFakeAudioContext();
    let playing = true;
    registerAudiobookPlayingCheck(() => playing);

    expect(playUiSound('tap')).toBe(false);
    expect(ctor).not.toHaveBeenCalled();

    playing = false;
    expect(playUiSound('tap')).toBe(true);
    expect(ctor).toHaveBeenCalledTimes(1);

    setAudiobookPlaying(true);
    vi.advanceTimersByTime(200);
    expect(playUiSound('favorite')).toBe(false);

    setAudiobookPlaying(false);
    expect(playUiSound('favorite')).toBe(true);
  });

  it('auto-mutes whenever Read Aloud (TTS) is active', () => {
    const { ctor } = installFakeAudioContext();
    setReadAloudActive(true);

    expect(playUiSound('bookmark')).toBe(false);
    expect(ctor).not.toHaveBeenCalled();

    setReadAloudActive(false);
    expect(playUiSound('bookmark')).toBe(true);
    expect(ctor).toHaveBeenCalledTimes(1);
  });

  it('enforces per-sound cooldown without blocking distinct sounds', () => {
    installFakeAudioContext();

    expect(playUiSound('tap')).toBe(true);
    // Within 60ms cooldown -> suppressed.
    vi.advanceTimersByTime(UI_SOUND_COOLDOWN_MS.tap - 10);
    expect(playUiSound('tap')).toBe(false);
    // Distinct sound kind still plays immediately.
    expect(playUiSound('pill')).toBe(true);
    // Past cooldown -> allowed again.
    vi.advanceTimersByTime(10);
    expect(playUiSound('tap')).toBe(true);
  });

  it.each<UiSoundKind>([
    'tap',
    'toggleOff',
    'favorite',
    'bookmark',
    'pill',
    'play',
    'pause',
    'sheet',
    'milestone',
    'star',
  ])('synthesizes "%s" with low-pass filter, safe ramps (>= 0.0001), and peak <= 0.075', (kind) => {
    const { instances } = installFakeAudioContext();

    expect(playUiSound(kind, 4)).toBe(true);
    const ctx = instances[0]!;
    expect(ctx.filters.length).toBeGreaterThan(0);
    expect(ctx.oscillators.length).toBeGreaterThan(0);

    for (const filter of ctx.filters) {
      expect(filter.type).toBe('lowpass');
    }
    for (const gainNode of ctx.gains) {
      for (const [val] of gainNode.gain.exponentialRampToValueAtTime.mock.calls) {
        expect(val).toBeGreaterThanOrEqual(0.0001);
      }
      for (const [val] of gainNode.gain.linearRampToValueAtTime.mock.calls) {
        expect(val).toBeLessThanOrEqual(MAX_UI_SOUND_GAIN);
      }
    }
  });

  it('maps star ratings 1..5 to ascending warm frequencies', () => {
    const { instances } = installFakeAudioContext();
    const expected = [523.25, 587.33, 659.25, 783.99, 880];

    for (let rating = 1; rating <= 5; rating += 1) {
      vi.advanceTimersByTime(UI_SOUND_COOLDOWN_MS.star + 5);
      expect(playUiSound('star', rating)).toBe(true);
    }

    const freqs = instances[0]!.oscillators.map(
      (osc) => osc.frequency.setValueAtTime.mock.calls[0]![0],
    );
    expect(freqs).toEqual(expected);
  });
});
