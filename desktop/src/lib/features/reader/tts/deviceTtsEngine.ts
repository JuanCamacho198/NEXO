/**
 * Built-in Device TTS engine backed by `window.speechSynthesis`.
 * Works on day one with 0 MB downloaded (contract §1.2 & §4.2).
 */
import { logger } from '$lib/shared/logger/Logger';
import type { TtsEngine, TtsSpeakOptions } from './types';

function getSpeechSynthesis(): SpeechSynthesis | null {
  if (typeof window === 'undefined') return null;
  if (!('speechSynthesis' in window) || typeof SpeechSynthesisUtterance === 'undefined') {
    return null;
  }
  return window.speechSynthesis;
}

function pickVoice(
  synth: SpeechSynthesis,
  preferredVoiceId?: string | null,
  preferredLang?: string | null,
): SpeechSynthesisVoice | null {
  const voices = synth.getVoices();
  if (!voices || voices.length === 0) return null;

  if (preferredVoiceId) {
    const exact = voices.find(
      (v) => v.voiceURI === preferredVoiceId || v.name === preferredVoiceId,
    );
    if (exact) return exact;
  }

  const langPrefix = (preferredLang || 'es').trim().toLowerCase().split(/[-_]/)[0] || 'es';
  const sameLang = voices.filter((v) => v.lang.toLowerCase().startsWith(langPrefix));
  if (sameLang.length > 0) {
    // Prefer local / non-remote voices for offline reliability and low latency.
    return sameLang.find((v) => v.localService) ?? sameLang[0] ?? null;
  }

  return voices.find((v) => v.default) ?? voices[0] ?? null;
}

export class DeviceTtsEngine implements TtsEngine {
  readonly id = 'device' as const;
  private activeUtterance: SpeechSynthesisUtterance | null = null;
  private generation = 0;

  isAvailable(): boolean {
    return getSpeechSynthesis() !== null;
  }

  listSystemVoices(): SpeechSynthesisVoice[] {
    const synth = getSpeechSynthesis();
    if (!synth) return [];
    return synth.getVoices();
  }

  speak(text: string, options: TtsSpeakOptions): void {
    const synth = getSpeechSynthesis();
    if (!synth) {
      const err = new Error('El motor de voz del dispositivo no está disponible en este entorno.');
      logger.warn('tts: speechSynthesis unavailable', {}, 'reader');
      options.onError?.(err);
      return;
    }

    const gen = ++this.generation;
    // Cancel any queued utterance cleanly before starting the new one.
    this.activeUtterance = null;
    try {
      synth.cancel();
    } catch {
      // ignore cancel errors on idle engine
    }

    const utterance = new SpeechSynthesisUtterance(text);
    utterance.rate = Math.max(0.5, Math.min(2.5, options.speed || 1.0));
    if (options.lang) {
      utterance.lang = options.lang;
    }

    const voice = pickVoice(synth, options.voiceId, options.lang);
    if (voice) {
      utterance.voice = voice;
      utterance.lang = voice.lang;
    }

    utterance.onstart = () => {
      if (gen !== this.generation) return;
      options.onStart?.();
    };

    utterance.onend = () => {
      if (gen !== this.generation) return;
      this.activeUtterance = null;
      options.onEnd?.();
    };

    utterance.onerror = (event: SpeechSynthesisErrorEvent) => {
      if (gen !== this.generation) return;
      this.activeUtterance = null;
      // `interrupted` and `canceled` are expected when stopping/skipping sentences.
      if (event.error === 'interrupted' || event.error === 'canceled') {
        return;
      }
      const err = new Error(`Error de síntesis de voz (${event.error || 'desconocido'})`);
      logger.warn('tts: device synthesis error', { error: event.error }, 'reader');
      options.onError?.(err);
    };

    this.activeUtterance = utterance;
    try {
      synth.speak(utterance);
    } catch (e) {
      this.activeUtterance = null;
      const err = e instanceof Error ? e : new Error(String(e));
      logger.warn('tts: speechSynthesis.speak threw', { error: err.message }, 'reader');
      options.onError?.(err);
    }
  }

  stop(): void {
    this.generation++;
    this.activeUtterance = null;
    const synth = getSpeechSynthesis();
    if (!synth) return;
    try {
      synth.cancel();
    } catch {
      // ignore
    }
  }

  pause(): void {
    const synth = getSpeechSynthesis();
    if (!synth) return;
    try {
      synth.pause();
    } catch {
      // ignore
    }
  }

  resume(): void {
    const synth = getSpeechSynthesis();
    if (!synth) return;
    try {
      synth.resume();
    } catch {
      // ignore
    }
  }
}
