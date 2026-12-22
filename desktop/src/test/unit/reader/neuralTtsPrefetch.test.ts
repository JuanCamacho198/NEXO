import { describe, expect, it, vi } from 'vitest';
import {
  makeNeuralVoiceKey,
  NeuralTtsEngine,
  type NeuralAudioPlaybackHandle,
  type NeuralAudioPlayerFn,
} from '$lib/features/reader/tts/neuralTtsEngine';
import type { SynthesizedAudio } from '$lib/features/reader/tts/types';

function makeAudio(tag: string): SynthesizedAudio {
  return {
    wavBase64: Buffer.from(`RIFF-${tag}`).toString('base64'),
    sampleRate: 24_000,
    durationMs: 420,
  };
}

function createFakePlayer() {
  const played: SynthesizedAudio[] = [];
  let activeEnd: (() => void) | null = null;
  let stoppedCount = 0;

  const playAudio: NeuralAudioPlayerFn = async (audio, callbacks) => {
    played.push(audio);
    callbacks.onStart();
    activeEnd = callbacks.onEnd;
    const handle: NeuralAudioPlaybackHandle = {
      stop: () => {
        stoppedCount += 1;
        activeEnd = null;
      },
      pause: () => {},
      resume: () => {},
    };
    return handle;
  };

  return {
    playAudio,
    played,
    get stoppedCount() {
      return stoppedCount;
    },
    finishCurrent() {
      const end = activeEnd;
      activeEnd = null;
      end?.();
    },
  };
}

async function flushMicrotasks(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
}

describe('NeuralTtsEngine 1-sentence lookahead prefetch', () => {
  it('reuses the prefetched audio for sentence N+1 without synthesizing twice', async () => {
    const synthesize = vi.fn(async (packId: string, speaker: number, text: string) =>
      makeAudio(`${packId}:${speaker}:${text}`),
    );
    const player = createFakePlayer();
    const engine = new NeuralTtsEngine({ synthesize, playAudio: player.playAudio });

    const voiceKey = makeNeuralVoiceKey('kokoro-hd', 28);
    const onStart1 = vi.fn();
    const onEnd1 = vi.fn();

    engine.speak('Primera oración.', {
      voiceId: voiceKey,
      speed: 1.0,
      onStart: () => {
        onStart1();
        engine.prefetch('Segunda oración.', voiceKey, 1.0);
      },
      onEnd: onEnd1,
    });

    await flushMicrotasks();

    expect(onStart1).toHaveBeenCalledTimes(1);
    expect(synthesize).toHaveBeenCalledTimes(2);
    expect(engine.hasPrefetchFor('Segunda oración.', voiceKey, 1.0)).toBe(true);

    // Calling prefetch again with the exact same sentence/voice/speed is a no-op.
    engine.prefetch('Segunda oración.', voiceKey, 1.0);
    expect(synthesize).toHaveBeenCalledTimes(2);

    // Finish sentence 1 and immediately speak sentence 2 -> must be a prefetch hit.
    player.finishCurrent();
    expect(onEnd1).toHaveBeenCalledTimes(1);

    const onStart2 = vi.fn();
    engine.speak('Segunda oración.', {
      voiceId: voiceKey,
      speed: 1.0,
      onStart: onStart2,
    });

    await flushMicrotasks();

    expect(onStart2).toHaveBeenCalledTimes(1);
    // Still only 2 synthesis calls total (no duplicate IPC for sentence 2).
    expect(synthesize).toHaveBeenCalledTimes(2);
    expect(player.played).toHaveLength(2);
    expect(engine.hasPrefetchFor('Segunda oración.', voiceKey, 1.0)).toBe(false);
  });

  it('invalidates prefetch immediately on stop() / seek', async () => {
    const synthesize = vi.fn(async (_p: string, _s: number, text: string) => makeAudio(text));
    const player = createFakePlayer();
    const engine = new NeuralTtsEngine({ synthesize, playAudio: player.playAudio });
    const voiceKey = makeNeuralVoiceKey('kokoro-hd', 28);

    engine.prefetch('Siguiente oración.', voiceKey, 1.0);
    expect(engine.hasPrefetchFor('Siguiente oración.', voiceKey, 1.0)).toBe(true);
    expect(synthesize).toHaveBeenCalledTimes(1);

    // User seeks / stops playback -> prefetch slot must be cleared.
    engine.stop();
    expect(engine.hasPrefetchFor('Siguiente oración.', voiceKey, 1.0)).toBe(false);

    engine.speak('Siguiente oración.', { voiceId: voiceKey, speed: 1.0 });
    await flushMicrotasks();

    // Must synthesize again because stop() invalidated the cache.
    expect(synthesize).toHaveBeenCalledTimes(2);
  });

  it('invalidates prefetch when playback speed changes', async () => {
    const synthesize = vi.fn(async (_p: string, _s: number, text: string, speed: number) =>
      makeAudio(`${text}@${speed}`),
    );
    const player = createFakePlayer();
    const engine = new NeuralTtsEngine({ synthesize, playAudio: player.playAudio });
    const voiceKey = makeNeuralVoiceKey('piper-es-mx', 0);

    engine.prefetch('Hola mundo.', voiceKey, 1.0);
    expect(synthesize).toHaveBeenCalledTimes(1);

    // Speaking the same sentence at 1.5x must miss the 1.0x prefetch and re-synthesize.
    engine.speak('Hola mundo.', { voiceId: voiceKey, speed: 1.5 });
    await flushMicrotasks();

    expect(synthesize).toHaveBeenCalledTimes(2);
    expect(synthesize).toHaveBeenLastCalledWith('piper-es-mx', 0, 'Hola mundo.', 1.5);
  });

  it('invalidates prefetch when voice pack or speaker changes', async () => {
    const synthesize = vi.fn(async (packId: string, speaker: number, text: string) =>
      makeAudio(`${packId}:${speaker}:${text}`),
    );
    const player = createFakePlayer();
    const engine = new NeuralTtsEngine({ synthesize, playAudio: player.playAudio });

    const doraKey = makeNeuralVoiceKey('kokoro-hd', 28);
    const alexKey = makeNeuralVoiceKey('kokoro-hd', 29);

    engine.prefetch('Cambio de voz.', doraKey, 1.0);
    expect(synthesize).toHaveBeenCalledTimes(1);

    // Switching speaker to Alex must miss Dora's prefetch.
    engine.speak('Cambio de voz.', { voiceId: alexKey, speed: 1.0 });
    await flushMicrotasks();

    expect(synthesize).toHaveBeenCalledTimes(2);
    expect(synthesize).toHaveBeenLastCalledWith('kokoro-hd', 29, 'Cambio de voz.', 1.0);
  });

  it('discards in-flight synthesis if stop() is called before it resolves', async () => {
    let resolveSynth!: (audio: SynthesizedAudio) => void;
    const synthesize = vi.fn(
      () =>
        new Promise<SynthesizedAudio>((resolve) => {
          resolveSynth = resolve;
        }),
    );
    const player = createFakePlayer();
    const engine = new NeuralTtsEngine({ synthesize, playAudio: player.playAudio });

    const onStart = vi.fn();
    const onEnd = vi.fn();
    const onError = vi.fn();

    engine.speak('Oración cancelada.', {
      voiceId: makeNeuralVoiceKey('kokoro-hd', 28),
      speed: 1.0,
      onStart,
      onEnd,
      onError,
    });

    engine.stop();
    resolveSynth(makeAudio('late'));
    await flushMicrotasks();

    expect(player.played).toHaveLength(0);
    expect(onStart).not.toHaveBeenCalled();
    expect(onEnd).not.toHaveBeenCalled();
    expect(onError).not.toHaveBeenCalled();
  });

  it('propagates synthesis errors cleanly for visible fallback (never silent)', async () => {
    const synthesize = vi.fn(async () => {
      throw new Error('TTS_RUNTIME_NOT_INSTALLED: Missing sherpa-onnx-c-api.dll');
    });
    const player = createFakePlayer();
    const engine = new NeuralTtsEngine({ synthesize, playAudio: player.playAudio });

    const onStart = vi.fn();
    const onError = vi.fn();

    engine.speak('Oración con error.', {
      voiceId: makeNeuralVoiceKey('kokoro-hd', 28),
      speed: 1.0,
      onStart,
      onError,
    });

    await flushMicrotasks();

    expect(onStart).not.toHaveBeenCalled();
    expect(onError).toHaveBeenCalledTimes(1);
    expect(onError.mock.calls[0]?.[0]).toBeInstanceOf(Error);
    expect(onError.mock.calls[0]?.[0]?.message).toContain('TTS_RUNTIME_NOT_INSTALLED');
  });
});
