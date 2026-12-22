/**
 * Neural TTS engine backed by native `sherpa-onnx` synthesis via Tauri IPC
 * and Web Audio API (`AudioContext` + `AudioBufferSourceNode`) for gapless
 * PCM/WAV playback with a 1-sentence lookahead prefetch cache (contract §4.2 & §4.3).
 */
import { logger } from '$lib/shared/logger/Logger';
import { synthesizeSentence } from './ttsModelsClient';
import type { SynthesizedAudio, TtsEngine, TtsEngineId, TtsSpeakOptions } from './types';

export type NeuralSynthesizerFn = (
  packId: string,
  speakerIndex: number,
  text: string,
  speed: number,
) => Promise<SynthesizedAudio>;

export interface NeuralAudioPlaybackHandle {
  stop(): void;
  pause(): void;
  resume(): void;
}

export type NeuralAudioPlayerFn = (
  audio: SynthesizedAudio,
  callbacks: { onStart: () => void; onEnd: () => void; onError: (err: Error) => void },
) => Promise<NeuralAudioPlaybackHandle>;

export interface NeuralTtsEngineDeps {
  engineId?: Extract<TtsEngineId, 'sherpa-kokoro' | 'sherpa-piper'>;
  synthesize?: NeuralSynthesizerFn;
  playAudio?: NeuralAudioPlayerFn;
}

export function makeNeuralVoiceKey(packId: string, speakerIndex: number): string {
  return `${packId}:${speakerIndex}`;
}

export function parseNeuralVoiceKey(voiceKey?: string | null): {
  packId: string;
  speakerIndex: number;
} | null {
  if (!voiceKey) return null;
  const idx = voiceKey.lastIndexOf(':');
  if (idx <= 0) {
    return { packId: voiceKey, speakerIndex: 0 };
  }
  const packId = voiceKey.slice(0, idx);
  const parsed = Number.parseInt(voiceKey.slice(idx + 1), 10);
  return {
    packId,
    speakerIndex: Number.isFinite(parsed) && parsed >= 0 ? parsed : 0,
  };
}

export function decodeBase64ToArrayBuffer(base64: string): ArrayBuffer {
  const binary = globalThis.atob(base64);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes.buffer;
}

interface PrefetchSlot {
  key: string;
  generation: number;
  promise: Promise<SynthesizedAudio>;
}

function makeCacheKey(packId: string, speakerIndex: number, speed: number, text: string): string {
  return `${packId}|${speakerIndex}|${speed.toFixed(2)}|${text}`;
}

export class NeuralTtsEngine implements TtsEngine {
  readonly id: Extract<TtsEngineId, 'sherpa-kokoro' | 'sherpa-piper'>;
  private readonly synthesizeFn: NeuralSynthesizerFn;
  private readonly customPlayAudio?: NeuralAudioPlayerFn;

  private audioCtx: AudioContext | null = null;
  private activeHandle: NeuralAudioPlaybackHandle | null = null;
  private generation = 0;
  private prefetchGeneration = 0;
  private prefetchSlot: PrefetchSlot | null = null;

  constructor(deps: NeuralTtsEngineDeps = {}) {
    this.id = deps.engineId ?? 'sherpa-kokoro';
    this.synthesizeFn = deps.synthesize ?? synthesizeSentence;
    this.customPlayAudio = deps.playAudio;
  }

  isAvailable(): boolean {
    if (this.customPlayAudio) return true;
    if (typeof window === 'undefined') return false;
    const w = window as unknown as {
      AudioContext?: typeof AudioContext;
      webkitAudioContext?: typeof AudioContext;
      __TAURI_INTERNALS__?: unknown;
    };
    return Boolean(w.__TAURI_INTERNALS__ && (w.AudioContext || w.webkitAudioContext));
  }

  /**
   * 1-sentence lookahead prefetch (contract §4.3).
   * Synthesizes `text` in the background into a single-slot in-memory cache.
   * Any seek, stop, speed change, or voice change invalidates it immediately.
   */
  prefetch(text: string, voiceId: string, speed: number): void {
    const trimmed = text.trim();
    if (!trimmed) return;
    const parsed = parseNeuralVoiceKey(voiceId);
    if (!parsed) return;

    const key = makeCacheKey(parsed.packId, parsed.speakerIndex, speed, trimmed);
    if (this.prefetchSlot && this.prefetchSlot.key === key) {
      return;
    }

    const pGen = ++this.prefetchGeneration;
    const promise = this.synthesizeFn(parsed.packId, parsed.speakerIndex, trimmed, speed);

    // Prevent unhandled rejection noise if the prefetch is invalidated before consumption.
    promise.catch(() => {});

    this.prefetchSlot = { key, generation: pGen, promise };
  }

  /** Cancel and discard any in-flight or completed lookahead prefetch immediately. */
  clearPrefetch(): void {
    this.prefetchGeneration += 1;
    this.prefetchSlot = null;
  }

  /** Exposed for diagnostics and unit tests. */
  hasPrefetchFor(text: string, voiceId: string, speed: number): boolean {
    const parsed = parseNeuralVoiceKey(voiceId);
    if (!parsed || !this.prefetchSlot) return false;
    const key = makeCacheKey(parsed.packId, parsed.speakerIndex, speed, text.trim());
    return this.prefetchSlot.key === key;
  }

  speak(text: string, options: TtsSpeakOptions): void {
    const trimmed = text.trim();
    if (!trimmed) {
      options.onEnd?.();
      return;
    }

    const parsedVoice = options.packId
      ? { packId: options.packId, speakerIndex: options.speakerIndex ?? 0 }
      : parseNeuralVoiceKey(options.voiceId);

    if (!parsedVoice) {
      options.onError?.(new Error('Missing neural voice pack identifier.'));
      return;
    }

    const gen = ++this.generation;
    this.stopActiveAudioOnly();

    const speed = Math.max(0.5, Math.min(2.5, options.speed || 1.0));
    const key = makeCacheKey(parsedVoice.packId, parsedVoice.speakerIndex, speed, trimmed);

    let audioPromise: Promise<SynthesizedAudio>;
    if (this.prefetchSlot && this.prefetchSlot.key === key) {
      audioPromise = this.prefetchSlot.promise;
      this.prefetchSlot = null;
    } else {
      // Stale prefetch for a different sentence/voice/speed — drop it.
      this.clearPrefetch();
      audioPromise = this.synthesizeFn(
        parsedVoice.packId,
        parsedVoice.speakerIndex,
        trimmed,
        speed,
      );
    }

    void this.runPlayback(gen, audioPromise, options);
  }

  stop(): void {
    this.generation += 1;
    this.clearPrefetch();
    this.stopActiveAudioOnly();
  }

  pause(): void {
    this.activeHandle?.pause();
  }

  resume(): void {
    this.activeHandle?.resume();
  }

  dispose(): void {
    this.stop();
    if (this.audioCtx) {
      void this.audioCtx.close().catch(() => {});
      this.audioCtx = null;
    }
  }

  private stopActiveAudioOnly(): void {
    if (this.activeHandle) {
      try {
        this.activeHandle.stop();
      } catch {
        // ignore stop errors on already-ended sources
      }
      this.activeHandle = null;
    }
  }

  private async runPlayback(
    gen: number,
    audioPromise: Promise<SynthesizedAudio>,
    options: TtsSpeakOptions,
  ): Promise<void> {
    let synthesized: SynthesizedAudio;
    try {
      synthesized = await audioPromise;
    } catch (err) {
      if (gen !== this.generation) return;
      const error = err instanceof Error ? err : new Error(String(err));
      logger.warn('tts: neural synthesis failed', { error: error.message }, 'reader');
      options.onError?.(error);
      return;
    }

    if (gen !== this.generation) return;

    const callbacks = {
      onStart: () => {
        if (gen !== this.generation) return;
        options.onStart?.();
      },
      onEnd: () => {
        if (gen !== this.generation) return;
        this.activeHandle = null;
        options.onEnd?.();
      },
      onError: (err: Error) => {
        if (gen !== this.generation) return;
        this.activeHandle = null;
        logger.warn('tts: neural audio playback error', { error: err.message }, 'reader');
        options.onError?.(err);
      },
    };

    try {
      const handle = this.customPlayAudio
        ? await this.customPlayAudio(synthesized, callbacks)
        : await this.playWithWebAudio(synthesized, callbacks);

      if (gen !== this.generation) {
        handle.stop();
        return;
      }
      this.activeHandle = handle;
    } catch (err) {
      if (gen !== this.generation) return;
      const error = err instanceof Error ? err : new Error(String(err));
      logger.warn('tts: Web Audio playback setup failed', { error: error.message }, 'reader');
      options.onError?.(error);
    }
  }

  private getOrCreateAudioContext(): AudioContext {
    if (this.audioCtx && this.audioCtx.state !== 'closed') {
      return this.audioCtx;
    }
    const w = window as unknown as {
      AudioContext?: typeof AudioContext;
      webkitAudioContext?: typeof AudioContext;
    };
    const Ctor = w.AudioContext ?? w.webkitAudioContext;
    if (!Ctor) {
      throw new Error('Web Audio API (AudioContext) is not available.');
    }
    this.audioCtx = new Ctor();
    return this.audioCtx;
  }

  private async playWithWebAudio(
    audio: SynthesizedAudio,
    callbacks: { onStart: () => void; onEnd: () => void; onError: (err: Error) => void },
  ): Promise<NeuralAudioPlaybackHandle> {
    const ctx = this.getOrCreateAudioContext();
    if (ctx.state === 'suspended') {
      await ctx.resume();
    }

    const arrayBuffer = decodeBase64ToArrayBuffer(audio.wavBase64);
    const audioBuffer = await ctx.decodeAudioData(arrayBuffer);

    const source = ctx.createBufferSource();
    source.buffer = audioBuffer;
    source.connect(ctx.destination);

    let stopped = false;
    source.onended = () => {
      if (stopped) return;
      stopped = true;
      callbacks.onEnd();
    };

    source.start(0);
    callbacks.onStart();

    return {
      stop: () => {
        if (stopped) return;
        stopped = true;
        source.onended = null;
        try {
          source.stop();
        } catch {
          // ignore if already stopped
        }
        try {
          source.disconnect();
        } catch {
          // ignore
        }
      },
      pause: () => {
        if (ctx.state === 'running') {
          void ctx.suspend().catch(() => {});
        }
      },
      resume: () => {
        if (ctx.state === 'suspended') {
          void ctx.resume().catch(() => {});
        }
      },
    };
  }
}
