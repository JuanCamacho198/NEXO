import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  isSpeechSupported,
  speakWord,
  stopSpeaking,
} from '$lib/features/dictionary/dictionarySpeech';

describe('dictionarySpeech', () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('returns false and safely no-ops when window or speechSynthesis is unavailable', () => {
    vi.stubGlobal('window', undefined);
    vi.stubGlobal('SpeechSynthesisUtterance', undefined);

    expect(isSpeechSupported()).toBe(false);
    expect(speakWord('efímero', 'es')).toBe(false);
    expect(() => stopSpeaking()).not.toThrow();

    vi.stubGlobal('window', {});
    expect(isSpeechSupported()).toBe(false);
    expect(speakWord('efímero', 'es')).toBe(false);
    expect(() => stopSpeaking()).not.toThrow();
  });

  it('speaks trimmed text, sets lang, and cancels in-flight speech when supported', () => {
    const cancel = vi.fn();
    const speak = vi.fn();
    class FakeUtterance {
      text: string;
      lang = '';
      constructor(text = '') {
        this.text = text;
      }
    }

    vi.stubGlobal('window', {
      speechSynthesis: { cancel, speak },
      SpeechSynthesisUtterance: FakeUtterance,
    });

    expect(isSpeechSupported()).toBe(true);
    expect(speakWord('   ', 'es')).toBe(false);
    expect(speak).not.toHaveBeenCalled();

    expect(speakWord('  Efímero  ', 'es-MX')).toBe(true);
    expect(cancel).toHaveBeenCalledTimes(1);
    expect(speak).toHaveBeenCalledTimes(1);
    const spoken = speak.mock.calls[0][0] as FakeUtterance;
    expect(spoken.text).toBe('Efímero');
    expect(spoken.lang).toBe('es-MX');

    stopSpeaking();
    expect(cancel).toHaveBeenCalledTimes(2);
  });

  it('swallows runtime errors from speechSynthesis.speak and returns false', () => {
    class FakeUtterance {
      text: string;
      lang = '';
      constructor(text = '') {
        this.text = text;
      }
    }

    vi.stubGlobal('window', {
      speechSynthesis: {
        cancel: vi.fn(),
        speak: vi.fn(() => {
          throw new Error('synth error');
        }),
      },
      SpeechSynthesisUtterance: FakeUtterance,
    });

    expect(speakWord('hola', 'es')).toBe(false);
  });
});
