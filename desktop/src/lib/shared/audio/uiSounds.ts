/**
 * Pure Web Audio API micro-sound engine inspired by cuelume.dev.
 *
 * Design principles:
 * - Zero external audio assets or dependencies.
 * - Lazy `AudioContext`: created and resumed only on the first user gesture
 *   and only when UI sounds are enabled.
 * - Warm, restrained acoustic timbres: every voice passes through a low-pass
 *   filter and stays at or below a peak gain of 0.075 so it never startles on
 *   headphones.
 * - Automatic silence while an audiobook or Read Aloud (TTS) is active.
 * - Per-sound anti-spam cooldown and safe exponential ramps (`>= 0.0001`).
 */

export const UI_SOUNDS_STORAGE_KEY = 'nexo:ui-sounds-enabled';

export type UiSoundKind =
  | 'tap'
  | 'toggleOff'
  | 'favorite'
  | 'bookmark'
  | 'pill'
  | 'play'
  | 'pause'
  | 'sheet'
  | 'milestone'
  | 'star';

/** Minimum non-zero gain floor for safe `exponentialRampToValueAtTime`. */
const GAIN_FLOOR = 0.0001;

/** Maximum peak gain ceiling across all UI micro-sounds. */
export const MAX_UI_SOUND_GAIN = 0.075;

const STAR_FREQUENCIES_HZ = [523.25, 587.33, 659.25, 783.99, 880] as const;

export const UI_SOUND_COOLDOWN_MS: Readonly<Record<UiSoundKind, number>> = {
  tap: 60,
  toggleOff: 60,
  favorite: 120,
  bookmark: 120,
  pill: 50,
  play: 120,
  pause: 120,
  sheet: 150,
  milestone: 600,
  star: 50,
};

type AudioContextCtor = new () => AudioContext;

let memoryEnabled = true;
let readAloudActive = false;
let audiobookPlayingFlag = false;
let audiobookPlayingCheck: (() => boolean) | null = null;
let sharedAudioContext: AudioContext | null = null;
const lastPlayedAt = new Map<UiSoundKind, number>();
const enabledListeners = new Set<(enabled: boolean) => void>();

function readStoredEnabled(): boolean {
  try {
    const raw = globalThis.localStorage?.getItem(UI_SOUNDS_STORAGE_KEY);
    if (raw === 'false') return false;
    if (raw === 'true') return true;
  } catch {
    return memoryEnabled;
  }
  return memoryEnabled;
}

export function isUiSoundsEnabled(): boolean {
  return readStoredEnabled();
}

export function setUiSoundsEnabled(enabled: boolean): void {
  memoryEnabled = enabled;
  try {
    globalThis.localStorage?.setItem(UI_SOUNDS_STORAGE_KEY, String(enabled));
  } catch {
    // Best-effort persistence when storage is unavailable.
  }
  for (const listener of enabledListeners) {
    listener(enabled);
  }
}

export function subscribeUiSoundsEnabled(listener: (enabled: boolean) => void): () => void {
  enabledListeners.add(listener);
  return () => {
    enabledListeners.delete(listener);
  };
}

export function setReadAloudActive(active: boolean): void {
  readAloudActive = active;
}

export function isReadAloudActive(): boolean {
  return readAloudActive;
}

export function setAudiobookPlaying(playing: boolean): void {
  audiobookPlayingFlag = playing;
}

export function registerAudiobookPlayingCheck(check: (() => boolean) | null): void {
  audiobookPlayingCheck = check;
}

function isMediaPlaybackActive(): boolean {
  if (readAloudActive || audiobookPlayingFlag) return true;
  try {
    return Boolean(audiobookPlayingCheck?.());
  } catch {
    return false;
  }
}

function resolveAudioContextCtor(): AudioContextCtor | null {
  const g = globalThis as unknown as {
    AudioContext?: AudioContextCtor;
    webkitAudioContext?: AudioContextCtor;
  };
  return g.AudioContext ?? g.webkitAudioContext ?? null;
}

function getOrCreateAudioContext(): AudioContext | null {
  const Ctor = resolveAudioContextCtor();
  if (!Ctor) return null;
  try {
    if (!sharedAudioContext || sharedAudioContext.state === 'closed') {
      sharedAudioContext = new Ctor();
    }
    if (sharedAudioContext.state === 'suspended') {
      void sharedAudioContext.resume().catch(() => undefined);
    }
    return sharedAudioContext;
  } catch {
    return null;
  }
}

function createLowPass(ctx: AudioContext, cutoffHz: number): BiquadFilterNode {
  const filter = ctx.createBiquadFilter();
  filter.type = 'lowpass';
  filter.frequency.setValueAtTime(cutoffHz, ctx.currentTime);
  filter.connect(ctx.destination);
  return filter;
}

type ToneSpec = {
  type: OscillatorType;
  startFreq: number;
  endFreq?: number;
  pitchGlideSec?: number;
  startOffsetSec?: number;
  attackSec: number;
  decaySec: number;
  gain: number;
  cutoffHz: number;
};

function scheduleTone(ctx: AudioContext, spec: ToneSpec): void {
  const t0 = ctx.currentTime + (spec.startOffsetSec ?? 0);
  const attackEnd = t0 + spec.attackSec;
  const endTime = attackEnd + spec.decaySec;
  const peakGain = Math.min(spec.gain, MAX_UI_SOUND_GAIN);

  const filter = createLowPass(ctx, spec.cutoffHz);
  const env = ctx.createGain();
  env.gain.setValueAtTime(GAIN_FLOOR, t0);
  env.gain.linearRampToValueAtTime(peakGain, attackEnd);
  env.gain.exponentialRampToValueAtTime(GAIN_FLOOR, endTime);
  env.connect(filter);

  const osc = ctx.createOscillator();
  osc.type = spec.type;
  osc.frequency.setValueAtTime(spec.startFreq, t0);
  if (spec.endFreq !== undefined && spec.endFreq !== spec.startFreq) {
    const glideEnd = t0 + (spec.pitchGlideSec ?? spec.attackSec + spec.decaySec);
    osc.frequency.exponentialRampToValueAtTime(Math.max(20, spec.endFreq), glideEnd);
  }
  osc.connect(env);
  osc.start(t0);
  osc.stop(endTime + 0.005);
}

type LayeredToneSpec = {
  layers: ReadonlyArray<{ type: OscillatorType; mix: number }>;
  startFreq: number;
  endFreq: number;
  pitchGlideSec?: number;
  attackSec: number;
  decaySec: number;
  gain: number;
  cutoffHz: number;
};

function scheduleLayeredTone(ctx: AudioContext, spec: LayeredToneSpec): void {
  const t0 = ctx.currentTime;
  const attackEnd = t0 + spec.attackSec;
  const endTime = attackEnd + spec.decaySec;
  const glideEnd = t0 + (spec.pitchGlideSec ?? spec.attackSec + spec.decaySec);
  const peakGain = Math.min(spec.gain, MAX_UI_SOUND_GAIN);

  const filter = createLowPass(ctx, spec.cutoffHz);
  const env = ctx.createGain();
  env.gain.setValueAtTime(GAIN_FLOOR, t0);
  env.gain.linearRampToValueAtTime(peakGain, attackEnd);
  env.gain.exponentialRampToValueAtTime(GAIN_FLOOR, endTime);
  env.connect(filter);

  for (const layer of spec.layers) {
    const mixGain = ctx.createGain();
    mixGain.gain.setValueAtTime(layer.mix, t0);
    mixGain.connect(env);

    const osc = ctx.createOscillator();
    osc.type = layer.type;
    osc.frequency.setValueAtTime(spec.startFreq, t0);
    osc.frequency.exponentialRampToValueAtTime(Math.max(20, spec.endFreq), glideEnd);
    osc.connect(mixGain);
    osc.start(t0);
    osc.stop(endTime + 0.005);
  }
}

function synthesize(ctx: AudioContext, kind: UiSoundKind, rating?: number): void {
  switch (kind) {
    case 'tap':
      scheduleLayeredTone(ctx, {
        layers: [
          { type: 'sine', mix: 0.85 },
          { type: 'triangle', mix: 0.15 },
        ],
        startFreq: 320,
        endFreq: 190,
        attackSec: 0.002,
        decaySec: 0.032,
        gain: 0.055,
        cutoffHz: 2400,
      });
      return;

    case 'toggleOff':
      scheduleTone(ctx, {
        type: 'sine',
        startFreq: 440,
        endFreq: 310,
        attackSec: 0.003,
        decaySec: 0.055,
        gain: 0.05,
        cutoffHz: 2200,
      });
      return;

    case 'favorite':
      // Warm perfect 5th: C5 then +38ms G5.
      scheduleTone(ctx, {
        type: 'sine',
        startFreq: 523.25,
        startOffsetSec: 0,
        attackSec: 0.004,
        decaySec: 0.11,
        gain: 0.055,
        cutoffHz: 3200,
      });
      scheduleTone(ctx, {
        type: 'sine',
        startFreq: 783.99,
        startOffsetSec: 0.038,
        attackSec: 0.004,
        decaySec: 0.13,
        gain: 0.065,
        cutoffHz: 3200,
      });
      return;

    case 'bookmark':
      scheduleLayeredTone(ctx, {
        layers: [
          { type: 'sine', mix: 0.65 },
          { type: 'triangle', mix: 0.35 },
        ],
        startFreq: 392,
        endFreq: 587.33,
        pitchGlideSec: 0.028,
        attackSec: 0.003,
        decaySec: 0.085,
        gain: 0.06,
        cutoffHz: 2800,
      });
      return;

    case 'pill':
      scheduleTone(ctx, {
        type: 'sine',
        startFreq: 520,
        endFreq: 610,
        attackSec: 0.002,
        decaySec: 0.042,
        gain: 0.045,
        cutoffHz: 2600,
      });
      return;

    case 'play':
      scheduleTone(ctx, {
        type: 'sine',
        startFreq: 330,
        endFreq: 440,
        attackSec: 0.004,
        decaySec: 0.066,
        gain: 0.06,
        cutoffHz: 2400,
      });
      return;

    case 'pause':
      scheduleTone(ctx, {
        type: 'sine',
        startFreq: 440,
        endFreq: 310,
        attackSec: 0.004,
        decaySec: 0.066,
        gain: 0.06,
        cutoffHz: 2400,
      });
      return;

    case 'sheet':
      scheduleTone(ctx, {
        type: 'sine',
        startFreq: 180,
        endFreq: 260,
        attackSec: 0.012,
        decaySec: 0.095,
        gain: 0.04,
        cutoffHz: 1600,
      });
      return;

    case 'milestone': {
      // Warm major arpeggio: C5, E5, G5, C6.
      const notes: ReadonlyArray<{ freq: number; offsetSec: number; gain: number }> = [
        { freq: 523.25, offsetSec: 0, gain: 0.055 },
        { freq: 659.25, offsetSec: 0.055, gain: 0.06 },
        { freq: 783.99, offsetSec: 0.11, gain: 0.065 },
        { freq: 1046.5, offsetSec: 0.17, gain: 0.075 },
      ];
      for (const note of notes) {
        scheduleTone(ctx, {
          type: 'sine',
          startFreq: note.freq,
          startOffsetSec: note.offsetSec,
          attackSec: 0.008,
          decaySec: 0.26,
          gain: note.gain,
          cutoffHz: 3600,
        });
      }
      return;
    }

    case 'star': {
      const clamped = Math.min(5, Math.max(1, Math.round(rating ?? 3)));
      const freq = STAR_FREQUENCIES_HZ[clamped - 1] ?? STAR_FREQUENCIES_HZ[2];
      scheduleTone(ctx, {
        type: 'sine',
        startFreq: freq,
        attackSec: 0.003,
        decaySec: 0.075,
        gain: 0.05,
        cutoffHz: 2800,
      });
      return;
    }
  }
}

/**
 * Plays a warm UI micro-sound when enabled, outside active media playback, and
 * outside the per-sound cooldown window. Returns `true` when synthesized.
 */
export function playUiSound(kind: UiSoundKind, rating?: number): boolean {
  if (!isUiSoundsEnabled()) return false;
  if (isMediaPlaybackActive()) return false;

  const now = Date.now();
  const cooldown = UI_SOUND_COOLDOWN_MS[kind];
  const prev = lastPlayedAt.get(kind);
  if (prev !== undefined && now - prev < cooldown) return false;

  const ctx = getOrCreateAudioContext();
  if (!ctx) return false;

  lastPlayedAt.set(kind, now);
  try {
    synthesize(ctx, kind, rating);
    return true;
  } catch {
    return false;
  }
}

/** Test-only reset for cooldowns, lazy context, and playback guards. */
export function resetUiSoundsStateForTests(): void {
  memoryEnabled = true;
  readAloudActive = false;
  audiobookPlayingFlag = false;
  audiobookPlayingCheck = null;
  sharedAudioContext = null;
  lastPlayedAt.clear();
  enabledListeners.clear();
}
