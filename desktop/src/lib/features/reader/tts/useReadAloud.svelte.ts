/**
 * Svelte 5 runes controller for Read Aloud (Lectura en voz alta).
 * Orchestrates playback state, sentence progression, speed persistence,
 * sleep timer, voice pack catalog & download events, and EPUB highlight sync.
 */
import { logger } from '$lib/shared/logger/Logger';
import { DeviceTtsEngine } from './deviceTtsEngine';
import {
  cancelVoiceDownload,
  deleteVoicePack,
  downloadVoicePack,
  FALLBACK_VOICE_PACKS,
  getTtsStorageUsage,
  listVoicePacks,
  onTtsDownloadProgress,
} from './ttsModelsClient';
import {
  READ_ALOUD_SPEEDS,
  type ReadAloudPlaybackStatus,
  type ReadAloudSpeed,
  type SleepTimerMode,
  type SpokenSentence,
  type TtsDownloadProgressEvent,
  type TtsStorageUsage,
  type VoicePack,
} from './types';

const SPEED_STORAGE_KEY = 'nexo.tts.speed';
const PACK_STORAGE_KEY = 'nexo.tts.packId';
const SPEAKER_STORAGE_KEY = 'nexo.tts.speakerId';

export const PREVIEW_SAMPLE_ES = 'Así suena tu lectura en NEXO.';
export const PREVIEW_SAMPLE_EN = 'This is how your reading sounds in NEXO.';

function readStoredSpeed(): ReadAloudSpeed {
  try {
    const raw = globalThis.localStorage?.getItem(SPEED_STORAGE_KEY);
    if (!raw) return 1.0;
    const parsed = Number.parseFloat(raw);
    if ((READ_ALOUD_SPEEDS as readonly number[]).includes(parsed)) {
      return parsed as ReadAloudSpeed;
    }
  } catch {
    // ignore storage errors
  }
  return 1.0;
}

function readStoredString(key: string, fallback: string): string {
  try {
    return globalThis.localStorage?.getItem(key) || fallback;
  } catch {
    return fallback;
  }
}

function writeStoredString(key: string, value: string): void {
  try {
    globalThis.localStorage?.setItem(key, value);
  } catch {
    // ignore storage errors
  }
}

export interface ReadAloudHostBridge {
  getBookId: () => string | null;
  getBookLanguage: () => string | null;
  getUiLocale: () => string;
  isSupportedFormat: () => boolean;
  extractChapterSentences: () => { sentences: SpokenSentence[]; firstVisibleIndex: number };
  highlightSentence: (sentence: SpokenSentence | null) => void;
  clearHighlight: () => void;
  advanceToNextChapter: () => Promise<boolean>;
  goToPreviousChapter: () => Promise<boolean>;
  onNotify?: (kind: 'info' | 'success' | 'error', message: string) => void;
}

export function createReadAloud(host: ReadAloudHostBridge) {
  const deviceEngine = new DeviceTtsEngine();

  let active = $state(false);
  let status = $state<ReadAloudPlaybackStatus>('idle');
  let errorMessage = $state<string | null>(null);
  let sentences = $state<SpokenSentence[]>([]);
  let currentSentenceIndex = $state(0);
  let speed = $state<ReadAloudSpeed>(readStoredSpeed());
  let selectedPackId = $state<string>(readStoredString(PACK_STORAGE_KEY, 'device'));
  let selectedSpeakerId = $state<string>(readStoredString(SPEAKER_STORAGE_KEY, ''));
  let sleepTimerMode = $state<SleepTimerMode>('off');
  let sleepTimerRemainingSec = $state<number | null>(null);

  let showVoicePicker = $state(false);
  let voicePacks = $state<VoicePack[]>(FALLBACK_VOICE_PACKS.map((p) => ({ ...p })));
  let storageUsage = $state<TtsStorageUsage>({ totalBytes: 0, installedCount: 0, packs: [] });
  let previewingPackId = $state<string | null>(null);
  let catalogLoaded = false;

  let playbackGeneration = 0;
  let sleepTimerInterval: ReturnType<typeof setInterval> | null = null;
  let unlistenProgress: (() => void) | null = null;
  let lastBookId: string | null = null;

  const totalSentences = $derived(sentences.length);
  const currentSentence = $derived(sentences[currentSentenceIndex] ?? null);
  const selectedPack = $derived(
    voicePacks.find((p) => p.id === selectedPackId) ?? voicePacks[0] ?? null,
  );
  const activeVoiceLabel = $derived.by(() => {
    const isEs = host.getUiLocale().toLowerCase().startsWith('es');
    const pack = selectedPack;
    if (!pack) return isEs ? 'Voz del dispositivo' : 'Device voice';
    if (pack.speakers.length > 0 && selectedSpeakerId) {
      const spk = pack.speakers.find((s) => s.id === selectedSpeakerId);
      if (spk) return spk.label;
    }
    return isEs ? pack.titleEs : pack.titleEn;
  });

  function clearSleepTimerInterval(): void {
    if (sleepTimerInterval !== null) {
      clearInterval(sleepTimerInterval);
      sleepTimerInterval = null;
    }
  }

  function startSleepCountdown(seconds: number): void {
    clearSleepTimerInterval();
    sleepTimerRemainingSec = seconds;
    sleepTimerInterval = setInterval(() => {
      if (status !== 'playing') return;
      if (sleepTimerRemainingSec === null) return;
      if (sleepTimerRemainingSec <= 1) {
        clearSleepTimerInterval();
        sleepTimerRemainingSec = null;
        sleepTimerMode = 'off';
        pause();
        const isEs = host.getUiLocale().toLowerCase().startsWith('es');
        host.onNotify?.(
          'info',
          isEs ? 'Temporizador de lectura finalizado.' : 'Read aloud sleep timer finished.',
        );
      } else {
        sleepTimerRemainingSec -= 1;
      }
    }, 1000);
  }

  function setSleepTimer(mode: SleepTimerMode): void {
    sleepTimerMode = mode;
    clearSleepTimerInterval();
    if (mode === '15m') {
      startSleepCountdown(15 * 60);
    } else if (mode === '30m') {
      startSleepCountdown(30 * 60);
    } else {
      sleepTimerRemainingSec = null;
    }
  }

  async function refreshVoiceCatalog(): Promise<void> {
    try {
      const [packs, usage] = await Promise.all([listVoicePacks(), getTtsStorageUsage()]);
      voicePacks = packs;
      storageUsage = usage;
      catalogLoaded = true;
      // If persisted pack is no longer installed, fall back cleanly to device voice.
      const chosen = packs.find((p) => p.id === selectedPackId);
      if (!chosen || chosen.status.status !== 'installed') {
        selectedPackId = 'device';
        writeStoredString(PACK_STORAGE_KEY, 'device');
      }
    } catch (err) {
      logger.warn(
        'tts: failed to load voice catalog',
        { error: err instanceof Error ? err.message : String(err) },
        'reader',
      );
    }
  }

  async function ensureProgressListener(): Promise<void> {
    if (unlistenProgress) return;
    try {
      unlistenProgress = await onTtsDownloadProgress((ev: TtsDownloadProgressEvent) => {
        voicePacks = voicePacks.map((pack) => {
          if (pack.id !== ev.packId) return pack;
          if (ev.phase === 'downloading') {
            return {
              ...pack,
              status: {
                status: 'downloading',
                bytesDownloaded: ev.bytesDownloaded,
                totalBytes: ev.totalBytes,
              },
            };
          }
          if (ev.phase === 'verifying') {
            return { ...pack, status: { status: 'verifying' } };
          }
          if (ev.phase === 'installed') {
            return {
              ...pack,
              status: { status: 'installed', installedBytes: ev.totalBytes },
            };
          }
          if (ev.phase === 'cancelled') {
            return { ...pack, status: { status: 'not_installed' } };
          }
          if (ev.phase === 'error') {
            return {
              ...pack,
              status: {
                status: 'error',
                message: ev.message || 'Error al descargar el paquete de voz.',
              },
            };
          }
          return pack;
        });
        if (ev.phase === 'installed' || ev.phase === 'cancelled') {
          void getTtsStorageUsage()
            .then((u) => (storageUsage = u))
            .catch(() => {});
        }
      });
    } catch {
      // ignore outside Tauri
    }
  }

  function speakCurrentSentence(): void {
    const sentence = sentences[currentSentenceIndex];
    if (!sentence) {
      void handleChapterEnd();
      return;
    }

    const gen = ++playbackGeneration;
    errorMessage = null;
    status = 'playing';
    host.highlightSentence(sentence);

    // Phase 1 uses DeviceTtsEngine for playback. If a neural pack is selected
    // before Phase 2 native sherpa-onnx synthesis lands, fall back visibly to
    // the device engine while preserving the user's downloaded pack selection.
    const lang = host.getBookLanguage() || host.getUiLocale() || 'es';
    deviceEngine.speak(sentence.text, {
      lang,
      speed,
      onStart: () => {
        if (gen !== playbackGeneration) return;
        status = 'playing';
      },
      onEnd: () => {
        if (gen !== playbackGeneration) return;
        if (status !== 'playing') return;
        if (currentSentenceIndex + 1 < sentences.length) {
          currentSentenceIndex += 1;
          speakCurrentSentence();
        } else {
          void handleChapterEnd();
        }
      },
      onError: (err) => {
        if (gen !== playbackGeneration) return;
        status = 'error';
        errorMessage = err.message;
        host.onNotify?.('error', err.message);
      },
    });
  }

  async function handleChapterEnd(): Promise<void> {
    if (sleepTimerMode === 'end-of-chapter') {
      sleepTimerMode = 'off';
      sleepTimerRemainingSec = null;
      status = 'paused';
      const isEs = host.getUiLocale().toLowerCase().startsWith('es');
      host.onNotify?.(
        'info',
        isEs ? 'Lectura pausada al final del capítulo.' : 'Read aloud paused at end of chapter.',
      );
      return;
    }

    const gen = ++playbackGeneration;
    status = 'loading';
    host.clearHighlight();

    const moved = await host.advanceToNextChapter();
    if (gen !== playbackGeneration || !active) return;

    if (!moved) {
      status = 'idle';
      const isEs = host.getUiLocale().toLowerCase().startsWith('es');
      host.onNotify?.(
        'info',
        isEs ? 'Has llegado al final del libro.' : 'Reached the end of the book.',
      );
      return;
    }

    const extracted = host.extractChapterSentences();
    if (gen !== playbackGeneration || !active) return;
    sentences = extracted.sentences;
    currentSentenceIndex = 0;
    if (sentences.length === 0) {
      status = 'idle';
      return;
    }
    speakCurrentSentence();
  }

  function startFromCurrentPosition(): void {
    const isEs = host.getUiLocale().toLowerCase().startsWith('es');
    if (!host.isSupportedFormat()) {
      const msg = isEs
        ? 'La lectura en voz alta está disponible actualmente para libros EPUB.'
        : 'Read aloud is currently available for EPUB books.';
      errorMessage = msg;
      status = 'error';
      host.onNotify?.('info', msg);
      return;
    }

    if (!deviceEngine.isAvailable()) {
      const msg = isEs
        ? 'El motor de voz del dispositivo no está disponible en este sistema.'
        : 'Device speech synthesis is not available on this system.';
      errorMessage = msg;
      status = 'error';
      host.onNotify?.('error', msg);
      return;
    }

    const extracted = host.extractChapterSentences();
    if (extracted.sentences.length === 0) {
      const msg = isEs
        ? 'No hay texto legible en este capítulo.'
        : 'No readable text found in this chapter.';
      errorMessage = msg;
      status = 'error';
      host.onNotify?.('info', msg);
      return;
    }

    sentences = extracted.sentences;
    currentSentenceIndex = extracted.firstVisibleIndex;
    lastBookId = host.getBookId();
    speakCurrentSentence();
  }

  function toggleReadAloud(): void {
    if (active) {
      stopAndClose();
      return;
    }
    active = true;
    void ensureProgressListener();
    if (!catalogLoaded) {
      void refreshVoiceCatalog();
    }
    const bookId = host.getBookId();
    if (status === 'paused' && lastBookId === bookId && sentences.length > 0) {
      play();
    } else {
      startFromCurrentPosition();
    }
  }

  function play(): void {
    if (!active) active = true;
    if (status === 'paused' && sentences[currentSentenceIndex]) {
      // Re-speak the current sentence cleanly instead of relying on flaky
      // Web Speech `resume()` across WebView2/WebKit engines.
      speakCurrentSentence();
      return;
    }
    startFromCurrentPosition();
  }

  function pause(): void {
    if (status !== 'playing' && status !== 'loading') return;
    playbackGeneration++;
    deviceEngine.stop();
    status = 'paused';
  }

  function togglePlayPause(): void {
    if (status === 'playing' || status === 'loading') {
      pause();
    } else {
      play();
    }
  }

  function stopAndClose(): void {
    playbackGeneration++;
    deviceEngine.stop();
    clearSleepTimerInterval();
    sleepTimerRemainingSec = null;
    sleepTimerMode = 'off';
    host.clearHighlight();
    status = 'idle';
    errorMessage = null;
    active = false;
    showVoicePicker = false;
    previewingPackId = null;
  }

  async function nextSentence(): Promise<void> {
    if (!active) return;
    const wasPlaying = status === 'playing';
    playbackGeneration++;
    deviceEngine.stop();

    if (currentSentenceIndex + 1 < sentences.length) {
      currentSentenceIndex += 1;
      if (wasPlaying) {
        speakCurrentSentence();
      } else {
        host.highlightSentence(sentences[currentSentenceIndex] ?? null);
      }
      return;
    }

    const moved = await host.advanceToNextChapter();
    if (!moved || !active) return;
    const extracted = host.extractChapterSentences();
    sentences = extracted.sentences;
    currentSentenceIndex = 0;
    if (sentences.length > 0) {
      if (wasPlaying) speakCurrentSentence();
      else host.highlightSentence(sentences[0] ?? null);
    }
  }

  async function prevSentence(): Promise<void> {
    if (!active) return;
    const wasPlaying = status === 'playing';
    playbackGeneration++;
    deviceEngine.stop();

    if (currentSentenceIndex > 0) {
      currentSentenceIndex -= 1;
      if (wasPlaying) {
        speakCurrentSentence();
      } else {
        host.highlightSentence(sentences[currentSentenceIndex] ?? null);
      }
      return;
    }

    const moved = await host.goToPreviousChapter();
    if (!moved || !active) return;
    const extracted = host.extractChapterSentences();
    sentences = extracted.sentences;
    currentSentenceIndex = Math.max(0, sentences.length - 1);
    if (sentences.length > 0) {
      if (wasPlaying) speakCurrentSentence();
      else host.highlightSentence(sentences[currentSentenceIndex] ?? null);
    }
  }

  function setSpeed(next: ReadAloudSpeed): void {
    speed = next;
    writeStoredString(SPEED_STORAGE_KEY, String(next));
    if (status === 'playing') {
      // Restart active sentence at new speed immediately without drift.
      speakCurrentSentence();
    }
  }

  function cycleSpeed(): void {
    const idx = READ_ALOUD_SPEEDS.indexOf(speed);
    const next = READ_ALOUD_SPEEDS[(idx + 1) % READ_ALOUD_SPEEDS.length] ?? 1.0;
    setSpeed(next);
  }

  function openVoicePicker(): void {
    showVoicePicker = true;
    void ensureProgressListener();
    void refreshVoiceCatalog();
  }

  function closeVoicePicker(): void {
    showVoicePicker = false;
    if (previewingPackId) {
      deviceEngine.stop();
      previewingPackId = null;
    }
  }

  function selectVoicePack(packId: string, speakerId?: string): void {
    const pack = voicePacks.find((p) => p.id === packId);
    if (!pack || pack.status.status !== 'installed') return;
    selectedPackId = packId;
    writeStoredString(PACK_STORAGE_KEY, packId);
    const nextSpeaker = speakerId ?? pack.speakers[0]?.id ?? '';
    selectedSpeakerId = nextSpeaker;
    writeStoredString(SPEAKER_STORAGE_KEY, nextSpeaker);
    if (status === 'playing') {
      speakCurrentSentence();
    }
  }

  async function startDownloadPack(packId: string): Promise<void> {
    await ensureProgressListener();
    voicePacks = voicePacks.map((p) =>
      p.id === packId
        ? { ...p, status: { status: 'downloading', bytesDownloaded: 0, totalBytes: p.sizeBytes } }
        : p,
    );
    try {
      const updated = await downloadVoicePack(packId);
      voicePacks = voicePacks.map((p) => (p.id === packId ? updated : p));
      storageUsage = await getTtsStorageUsage();
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      logger.warn('tts: downloadVoicePack failed', { packId, error: msg }, 'reader');
      // Refresh status from backend (cancellation resets to not_installed).
      const cancelled = msg.includes('TTS_DOWNLOAD_CANCELLED') || msg.toLowerCase().includes('cancel');
      voicePacks = voicePacks.map((p) =>
        p.id === packId
          ? {
              ...p,
              status: cancelled ? { status: 'not_installed' } : { status: 'error', message: msg },
            }
          : p,
      );
      if (!cancelled) {
        host.onNotify?.('error', msg);
      }
    }
  }

  async function cancelDownloadPack(packId: string): Promise<void> {
    try {
      await cancelVoiceDownload(packId);
    } catch (err) {
      logger.warn(
        'tts: cancelVoiceDownload failed',
        { packId, error: err instanceof Error ? err.message : String(err) },
        'reader',
      );
    }
  }

  async function removeVoicePack(packId: string): Promise<number> {
    try {
      const freed = await deleteVoicePack(packId);
      if (selectedPackId === packId) {
        selectedPackId = 'device';
        selectedSpeakerId = '';
        writeStoredString(PACK_STORAGE_KEY, 'device');
        writeStoredString(SPEAKER_STORAGE_KEY, '');
      }
      await refreshVoiceCatalog();
      const mb = Math.max(1, Math.round(freed / (1024 * 1024)));
      const isEs = host.getUiLocale().toLowerCase().startsWith('es');
      host.onNotify?.(
        'info',
        isEs ? `Voz eliminada (${mb} MB liberados).` : `Voice removed (${mb} MB freed).`,
      );
      return freed;
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      host.onNotify?.('error', msg);
      return 0;
    }
  }

  function previewVoicePack(packId: string): void {
    if (previewingPackId === packId) {
      deviceEngine.stop();
      previewingPackId = null;
      return;
    }
    if (status === 'playing') {
      pause();
    }
    const isEs = host.getUiLocale().toLowerCase().startsWith('es');
    const pack = voicePacks.find((p) => p.id === packId);
    const lang = pack?.language === 'multi' ? (isEs ? 'es' : 'en') : (pack?.language ?? 'es');
    const sample = lang.startsWith('en') ? PREVIEW_SAMPLE_EN : PREVIEW_SAMPLE_ES;
    previewingPackId = packId;
    deviceEngine.speak(sample, {
      lang,
      speed,
      onEnd: () => {
        if (previewingPackId === packId) previewingPackId = null;
      },
      onError: (err) => {
        if (previewingPackId === packId) previewingPackId = null;
        host.onNotify?.('error', err.message);
      },
    });
  }

  /**
   * Called when the user manually turns pages or jumps via TOC (contract §2.3):
   * pauses cleanly and re-anchors on next Play press.
   */
  function onManualNavigation(): void {
    if (!active) return;
    if (status === 'playing') {
      pause();
    }
    sentences = [];
    currentSentenceIndex = 0;
    host.clearHighlight();
  }

  function cleanup(): void {
    playbackGeneration++;
    deviceEngine.stop();
    clearSleepTimerInterval();
    host.clearHighlight();
    unlistenProgress?.();
    unlistenProgress = null;
  }

  return {
    get active() {
      return active;
    },
    get status() {
      return status;
    },
    get errorMessage() {
      return errorMessage;
    },
    get sentences() {
      return sentences;
    },
    get currentSentenceIndex() {
      return currentSentenceIndex;
    },
    get totalSentences() {
      return totalSentences;
    },
    get currentSentence() {
      return currentSentence;
    },
    get speed() {
      return speed;
    },
    get selectedPackId() {
      return selectedPackId;
    },
    get selectedSpeakerId() {
      return selectedSpeakerId;
    },
    get selectedPack() {
      return selectedPack;
    },
    get activeVoiceLabel() {
      return activeVoiceLabel;
    },
    get sleepTimerMode() {
      return sleepTimerMode;
    },
    get sleepTimerRemainingSec() {
      return sleepTimerRemainingSec;
    },
    get showVoicePicker() {
      return showVoicePicker;
    },
    get voicePacks() {
      return voicePacks;
    },
    get storageUsage() {
      return storageUsage;
    },
    get previewingPackId() {
      return previewingPackId;
    },
    toggleReadAloud,
    play,
    pause,
    togglePlayPause,
    stopAndClose,
    nextSentence,
    prevSentence,
    setSpeed,
    cycleSpeed,
    setSleepTimer,
    openVoicePicker,
    closeVoicePicker,
    selectVoicePack,
    startDownloadPack,
    cancelDownloadPack,
    removeVoicePack,
    previewVoicePack,
    refreshVoiceCatalog,
    onManualNavigation,
    cleanup,
  };
}

export type ReadAloudController = ReturnType<typeof createReadAloud>;
