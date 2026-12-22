/**
 * Browser-safe wrapper over `window.speechSynthesis` for vocabulary pronunciation.
 * Safely no-ops in non-browser / jsdom environments where Web Speech is absent.
 */

function getSpeechSynthesis(): SpeechSynthesis | null {
  if (typeof window === 'undefined') return null;
  const synth = (window as unknown as { speechSynthesis?: SpeechSynthesis }).speechSynthesis;
  if (!synth || typeof synth.speak !== 'function') return null;
  return synth;
}

function getUtteranceCtor(): (new (text?: string) => SpeechSynthesisUtterance) | null {
  if (typeof window !== 'undefined' && typeof window.SpeechSynthesisUtterance === 'function') {
    return window.SpeechSynthesisUtterance;
  }
  if (typeof SpeechSynthesisUtterance === 'function') {
    return SpeechSynthesisUtterance;
  }
  return null;
}

/** Returns true when Web Speech synthesis is available in the current runtime. */
export function isSpeechSupported(): boolean {
  return getSpeechSynthesis() !== null && getUtteranceCtor() !== null;
}

/**
 * Speaks `text` aloud using the Web Speech API, optionally hinting `lang`
 * (e.g. `'es'`, `'en-US'`). Cancels any currently playing utterance first.
 * Returns `true` if speech was queued, `false` if unsupported or empty.
 */
export function speakWord(text: string, lang?: string | null): boolean {
  const trimmed = text.trim();
  if (trimmed.length === 0) return false;

  const synth = getSpeechSynthesis();
  const Utterance = getUtteranceCtor();
  if (!synth || !Utterance) return false;

  try {
    if (typeof synth.cancel === 'function') {
      synth.cancel();
    }
    const utterance = new Utterance(trimmed);
    const trimmedLang = typeof lang === 'string' ? lang.trim() : '';
    if (trimmedLang.length > 0) {
      utterance.lang = trimmedLang;
    }
    synth.speak(utterance);
    return true;
  } catch {
    return false;
  }
}

/** Stops any active Web Speech utterance; safe no-op when unsupported. */
export function stopSpeaking(): void {
  const synth = getSpeechSynthesis();
  if (!synth || typeof synth.cancel !== 'function') return;
  try {
    synth.cancel();
  } catch {
    // ignore runtime cancellation errors
  }
}
