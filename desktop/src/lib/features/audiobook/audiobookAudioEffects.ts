import type { AudioEngine } from './audiobookPlayerStore.svelte';

export const AUDIOBOOK_VOLUME_BOOST_LEVELS = [1, 1.5, 2] as const;
export type AudiobookVolumeBoost = (typeof AUDIOBOOK_VOLUME_BOOST_LEVELS)[number];
export const AUDIOBOOK_SKIP_SILENCE_STORAGE_KEY = 'nexo.audiobook.skipSilence';
export const AUDIOBOOK_VOLUME_BOOST_STORAGE_KEY = 'nexo.audiobook.volumeBoost';
export const SILENCE_DETECTION_DURATION_MS = 400;
export const SILENCE_DETECTION_RMS_THRESHOLD = 0.012;
export const SILENCE_DETECTION_POLL_MS = 80;
export const SILENCE_BOOST_PLAYBACK_RATE = 2.5;

export type AudioSilenceCallback = (silent: boolean) => void;

export interface AudioEffectGraph {
  setGain(gain: number): void;
  setSkipSilenceEnabled(enabled: boolean): void;
  sampleFrequencyLevels?: (barCount: number) => number[] | null;
  resume(): void;
  resetSilence(): void;
  dispose(): void;
}

export type AudioEffectOptions = {
  initialGain?: number;
  skipSilenceEnabled?: boolean;
  silenceDurationMs?: number;
  rmsThreshold?: number;
  pollMs?: number;
};

export type AudioEffectGraphFactory = (
  audio: AudioEngine,
  onSilenceChange: AudioSilenceCallback,
  options?: AudioEffectOptions,
) => AudioEffectGraph | null;

export function readSkipSilencePreference(): boolean {
  try {
    return globalThis.localStorage?.getItem(AUDIOBOOK_SKIP_SILENCE_STORAGE_KEY) === 'true';
  } catch {
    return false;
  }
}

export function writeSkipSilencePreference(enabled: boolean): void {
  try {
    globalThis.localStorage?.setItem(
      AUDIOBOOK_SKIP_SILENCE_STORAGE_KEY,
      enabled ? 'true' : 'false',
    );
  } catch {
    // Best-effort preference; the in-memory toggle still works.
  }
}

export function readVolumeBoostPreference(): AudiobookVolumeBoost {
  try {
    const raw = globalThis.localStorage?.getItem(AUDIOBOOK_VOLUME_BOOST_STORAGE_KEY);
    if (!raw) return 1;
    const parsed = Number(raw);
    if ((AUDIOBOOK_VOLUME_BOOST_LEVELS as readonly number[]).includes(parsed)) {
      return parsed as AudiobookVolumeBoost;
    }
    return 1;
  } catch {
    return 1;
  }
}

export function writeVolumeBoostPreference(level: AudiobookVolumeBoost): void {
  try {
    globalThis.localStorage?.setItem(AUDIOBOOK_VOLUME_BOOST_STORAGE_KEY, String(level));
  } catch {
    // Best-effort preference; the in-memory toggle still works.
  }
}

export function isWebAudioSafeSource(src: string): boolean {
  const value = src.trim().toLowerCase();
  if (value === '') return false;
  if (value.startsWith('blob:') || value.startsWith('data:') || !value.includes('://')) {
    return true;
  }
  // On Windows WebView2, `http://asset.localhost/...` is cross-origin relative
  // to `http://tauri.localhost` / `http://localhost:*` and taints
  // `createMediaElementSource` (silencing playback with zeroes). Only allow
  // URLs that share the active window origin.
  if (typeof window !== 'undefined' && window.location?.origin) {
    try {
      const origin = new URL(src, window.location.href).origin.toLowerCase();
      return origin !== 'null' && origin === window.location.origin.toLowerCase();
    } catch {
      return false;
    }
  }
  return false;
}

/**
 * Creates the Web Audio graph (MediaElementSource -> GainNode -> AnalyserNode
 * -> destination). Returns null in jsdom, without Web Audio, or for cross-origin
 * media; the caller keeps normal playback untouched in that case.
 */
export const createWebAudioEffectGraph: AudioEffectGraphFactory = (
  audio,
  onSilenceChange,
  options = {},
) => {
  if (typeof window === 'undefined' || typeof HTMLMediaElement === 'undefined') return null;
  if (!(audio instanceof HTMLMediaElement)) return null;
  if (!isWebAudioSafeSource(audio.src)) return null;
  const Ctor =
    (
      globalThis as unknown as {
        AudioContext?: typeof AudioContext;
        webkitAudioContext?: typeof AudioContext;
      }
    ).AudioContext ??
    (globalThis as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
  if (typeof Ctor !== 'function') return null;

  try {
    const context = new Ctor();
    const source = context.createMediaElementSource(audio);
    const gainNode = context.createGain();
    const initialGain = Math.min(2.5, Math.max(0.1, options.initialGain ?? 1));
    gainNode.gain.value = initialGain;
    const analyser = context.createAnalyser();
    analyser.fftSize = 2048;
    analyser.smoothingTimeConstant = 0.6;
    source.connect(gainNode);
    gainNode.connect(analyser);
    analyser.connect(context.destination);

    const silenceDurationMs = options.silenceDurationMs ?? SILENCE_DETECTION_DURATION_MS;
    const threshold = options.rmsThreshold ?? SILENCE_DETECTION_RMS_THRESHOLD;
    const pollMs = options.pollMs ?? SILENCE_DETECTION_POLL_MS;
    const buffer = new Uint8Array(new ArrayBuffer(analyser.fftSize));
    const frequencyBuffer = new Uint8Array(new ArrayBuffer(analyser.frequencyBinCount));
    const now = (): number => (typeof performance !== 'undefined' ? performance.now() : Date.now());
    let enabled = options.skipSilenceEnabled === true;
    let timer: ReturnType<typeof setInterval> | null = null;
    let silentSince: number | null = null;
    let reported = false;
    let disposed = false;

    const stopTimer = (): void => {
      if (timer !== null) {
        clearInterval(timer);
        timer = null;
      }
    };
    const resetSilence = (emitWhenChanged = true): void => {
      silentSince = null;
      if (reported) {
        reported = false;
        if (emitWhenChanged) onSilenceChange(false);
      }
    };
    const sample = (): void => {
      if (!enabled || disposed) return;
      if (audio.paused) {
        resetSilence();
        return;
      }
      analyser.getByteTimeDomainData(buffer);
      let sum = 0;
      for (let index = 0; index < buffer.length; index += 1) {
        const normalized = ((buffer[index] ?? 128) - 128) / 128;
        sum += normalized * normalized;
      }
      const rms = Math.sqrt(sum / buffer.length);
      const timestamp = now();
      if (rms < threshold) {
        if (silentSince === null) silentSince = timestamp;
        if (!reported && timestamp - silentSince >= silenceDurationMs) {
          reported = true;
          onSilenceChange(true);
        }
      } else {
        silentSince = null;
        if (reported) {
          reported = false;
          onSilenceChange(false);
        }
      }
    };
    const startTimer = (): void => {
      if (timer !== null || disposed) return;
      timer = setInterval(sample, pollMs);
    };
    const resume = (): void => {
      try {
        const result = context.resume();
        if (result && typeof result.catch === 'function') {
          void result.catch(() => undefined);
        }
      } catch {
        // Audio still plays normally if the context cannot resume.
      }
    };
    const onPlay = (): void => {
      resume();
    };
    audio.addEventListener('play', onPlay);
    if (enabled) startTimer();

    return {
      setGain(gain: number): void {
        if (disposed) return;
        gainNode.gain.value = Math.min(2.5, Math.max(0.1, Number.isFinite(gain) ? gain : 1));
      },
      setSkipSilenceEnabled(nextEnabled: boolean): void {
        if (disposed) return;
        enabled = nextEnabled;
        if (!enabled) {
          stopTimer();
          resetSilence();
        } else {
          resetSilence(false);
          startTimer();
        }
      },
      sampleFrequencyLevels(barCount: number): number[] | null {
        if (disposed || audio.paused || barCount <= 0) return null;
        if (typeof analyser.getByteFrequencyData !== 'function') return null;
        analyser.getByteFrequencyData(frequencyBuffer);
        const startBin = 2;
        const maxBin = Math.max(startBin + barCount, Math.floor(frequencyBuffer.length * 0.35));
        const span = Math.max(1, maxBin - startBin);
        const step = span / barCount;
        const levels = new Array<number>(barCount);
        for (let bar = 0; bar < barCount; bar += 1) {
          const from = startBin + Math.floor(bar * step);
          const to = Math.min(
            frequencyBuffer.length,
            Math.max(from + 1, startBin + Math.floor((bar + 1) * step)),
          );
          let sum = 0;
          for (let bin = from; bin < to; bin += 1) {
            sum += frequencyBuffer[bin] ?? 0;
          }
          const avg = sum / Math.max(1, to - from) / 255;
          levels[bar] = Math.min(1, Math.max(0, Math.pow(avg, 0.78)));
        }
        return levels;
      },
      resume,
      resetSilence(): void {
        resetSilence();
      },
      dispose(): void {
        if (disposed) return;
        disposed = true;
        enabled = false;
        stopTimer();
        audio.removeEventListener('play', onPlay);
        resetSilence(false);
        try {
          source.disconnect();
          gainNode.disconnect();
          analyser.disconnect();
        } catch {
          // already disconnected
        }
        try {
          void context.close().catch(() => undefined);
        } catch {
          // context already closed
        }
      },
    };
  } catch {
    return null;
  }
};
