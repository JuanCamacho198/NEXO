/**
 * Svelte 5 runes controller for Read Aloud (Lectura en voz alta).
 * Orchestrates playback state, sentence progression, speed persistence,
 * sleep timer, voice pack catalog & download events, and EPUB highlight sync.
 */
import { logger } from '$lib/shared/logger/Logger';
import { setReadAloudActive } from '$lib/shared/audio/uiSounds';
import { DeviceTtsEngine } from './deviceTtsEngine';
import { makeNeuralVoiceKey, NeuralTtsEngine } from './neuralTtsEngine';
import {
  cancelVoiceDownload,
  deleteVoicePack,
  downloadVoicePack,
  ensureRuntime,
  FALLBACK_VOICE_PACKS,
  getRuntimeStatus,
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
  type TtsRuntimeStatus,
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
  getFormat?: () => 'epub' | 'pdf' | string | null;
  extractChapterSentences: () => { sentences: SpokenSentence[]; firstVisibleIndex: number };
  highlightSentence: (sentence: SpokenSentence | null) => void;
  clearHighlight: () => void;
  advanceToNextChapter: () => Promise<boolean>;
  goToPreviousChapter: () => Promise<boolean>;
  onNotify?: (kind: 'info' | 'success' | 'error', message: string) => void;
}

export function createReadAloud(host: ReadAloudHostBridge) {
  const deviceEngine = new DeviceTtsEngine();
  const neuralEngine = new NeuralTtsEngine();

  let active = $state(false);
  let status = $state<ReadAloudPlaybackStatus>('idle');
  let errorMessage = $state<string | null>(null);
  let runtimeStatus = $state<TtsRuntimeStatus | null>(null);
  let runtimeMissingNotice = $state(false);
  let installingRuntime = $state(false);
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

  function syncUiSoundMute(): void {
    setReadAloudActive(status === 'playing' || status === 'loading' || previewingPackId !== null);
  }

  function setStatus(next: ReadAloudPlaybackStatus): void {
    status = next;
    syncUiSoundMute();
  }

  function setPreviewingPackId(next: string | null): void {
    previewingPackId = next;
    syncUiSoundMute();
  }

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
      const [packs, usage, rtStatus] = await Promise.all([
        listVoicePacks(),
        getTtsStorageUsage(),
        getRuntimeStatus().catch(() => null),
      ]);
      voicePacks = packs;
      storageUsage = usage;
      if (rtStatus) {
        runtimeStatus = rtStatus;
        if (rtStatus.available) {
          runtimeMissingNotice = false;
        }
      }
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

  function isNeuralPackInstalled(pack: VoicePack | null): pack is VoicePack {
    return Boolean(
      pack &&
      (pack.engine === 'sherpa-kokoro' || pack.engine === 'sherpa-piper') &&
      pack.status.status === 'installed',
    );
  }

  function resolveSpeakerIndex(pack: VoicePack): number {
    if (selectedSpeakerId) {
      const spk = pack.speakers.find((s) => s.id === selectedSpeakerId);
      if (spk) return spk.speakerIndex;
    }
    return pack.speakers[0]?.speakerIndex ?? 0;
  }

  function stopAllEngines(clearPrefetch = true): void {
    deviceEngine.stop();
    if (clearPrefetch) {
      neuralEngine.stop();
    } else {
      neuralEngine.pause();
    }
  }

  async function installNeuralRuntime(): Promise<void> {
    if (installingRuntime) return;
    installingRuntime = true;
    errorMessage = null;
    const isEs = host.getUiLocale().toLowerCase().startsWith('es');
    try {
      const next = await ensureRuntime();
      runtimeStatus = next;
      runtimeMissingNotice = !next.available;
      if (next.available) {
        host.onNotify?.(
          'success',
          isEs
            ? 'Motor de voz neural instalado. Reanudando con voz neural.'
            : 'Neural voice runtime installed. Switching to neural voice.',
        );
        if (active && (status === 'playing' || status === 'paused' || status === 'error')) {
          speakCurrentSentence();
        }
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      logger.warn('tts: ensureRuntime failed', { error: msg }, 'reader');
      errorMessage = isEs
        ? `No se pudo instalar el motor neural: ${msg}`
        : `Could not install neural runtime: ${msg}`;
      host.onNotify?.('error', errorMessage);
    } finally {
      installingRuntime = false;
    }
  }

  function dismissRuntimeNotice(): void {
    runtimeMissingNotice = false;
  }

  async function ensureProgressListener(): Promise<void> {
    if (unlistenProgress) return;
    try {
      unlistenProgress = await onTtsDownloadProgress((ev: TtsDownloadProgressEvent) => {
        voicePacks = voicePacks.map((pack) => {
          if (pack.id !== ev.packId) return pack;
          if (
            ev.phase === 'downloading_runtime' ||
            ev.phase === 'verifying_runtime' ||
            ev.phase === 'downloading'
          ) {
            return {
              ...pack,
              status: {
                status: 'downloading',
                bytesDownloaded: ev.bytesDownloaded,
                totalBytes: ev.totalBytes,
                phase: ev.phase,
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
        if (ev.phase === 'downloading' && runtimeStatus && !runtimeStatus.available) {
          void getRuntimeStatus()
            .then((rt) => {
              runtimeStatus = rt;
              if (rt.available) runtimeMissingNotice = false;
            })
            .catch(() => {});
        }
        if (ev.phase === 'installed' || ev.phase === 'cancelled') {
          void getTtsStorageUsage()
            .then((u) => (storageUsage = u))
            .catch(() => {});
          if (ev.phase === 'installed') {
            void getRuntimeStatus()
              .then((rt) => {
                runtimeStatus = rt;
                if (rt.available) runtimeMissingNotice = false;
              })
              .catch(() => {});
          }
        }
      });
    } catch {
      // ignore outside Tauri
    }
  }

  function speakWithDeviceFallback(sentence: SpokenSentence, gen: number): void {
    const lang = host.getBookLanguage() || host.getUiLocale() || 'es';
    deviceEngine.speak(sentence.text, {
      lang,
      speed,
      onStart: () => {
        if (gen !== playbackGeneration) return;
        setStatus('playing');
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
        setStatus('error');
        errorMessage = err.message;
        host.onNotify?.('error', err.message);
      },
    });
  }

  function speakCurrentSentence(): void {
    const sentence = sentences[currentSentenceIndex];
    if (!sentence) {
      void handleChapterEnd();
      return;
    }

    const gen = ++playbackGeneration;
    errorMessage = null;
    host.highlightSentence(sentence);

    const pack = selectedPack;
    if (isNeuralPackInstalled(pack) && neuralEngine.isAvailable()) {
      const speakerIndex = resolveSpeakerIndex(pack);
      const voiceKey = makeNeuralVoiceKey(pack.id, speakerIndex);
      deviceEngine.stop();
      setStatus('loading');

      neuralEngine.speak(sentence.text, {
        packId: pack.id,
        speakerIndex,
        voiceId: voiceKey,
        speed,
        onStart: () => {
          if (gen !== playbackGeneration) return;
          setStatus('playing');
          // 1-sentence lookahead prefetch while sentence N plays (contract §4.3).
          const next = sentences[currentSentenceIndex + 1];
          if (next) {
            neuralEngine.prefetch(next.text, voiceKey, speed);
          }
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
          const isEs = host.getUiLocale().toLowerCase().startsWith('es');
          const rawMsg = err.message || String(err);
          const isRuntimeMissing =
            rawMsg.includes('TTS_RUNTIME_NOT_INSTALLED') ||
            rawMsg.includes('TTS_RUNTIME_LOAD_ERROR') ||
            rawMsg.toLowerCase().includes('not installed');

          logger.warn(
            'tts: neural playback failed, evaluating fallback',
            { packId: pack.id, speakerIndex, error: rawMsg, isRuntimeMissing },
            'reader',
          );

          if (isRuntimeMissing) {
            runtimeMissingNotice = true;
          }

          if (deviceEngine.isAvailable()) {
            const fallbackNotice = isRuntimeMissing
              ? isEs
                ? 'Falta el motor neural sherpa-onnx. Usando voz del dispositivo.'
                : 'Missing sherpa-onnx neural runtime. Falling back to device voice.'
              : isEs
                ? `Error en la voz neural (${rawMsg}). Usando voz del dispositivo.`
                : `Neural voice error (${rawMsg}). Falling back to device voice.`;
            host.onNotify?.('info', fallbackNotice);
            setStatus('playing');
            speakWithDeviceFallback(sentence, gen);
          } else {
            setStatus('error');
            errorMessage = rawMsg;
            host.onNotify?.('error', rawMsg);
          }
        },
      });
      return;
    }

    neuralEngine.stop();
    setStatus('playing');
    speakWithDeviceFallback(sentence, gen);
  }

  async function handleChapterEnd(): Promise<void> {
    const isPdf = host.getFormat?.() === 'pdf';
    if (sleepTimerMode === 'end-of-chapter') {
      sleepTimerMode = 'off';
      sleepTimerRemainingSec = null;
      setStatus('paused');
      const isEs = host.getUiLocale().toLowerCase().startsWith('es');
      host.onNotify?.(
        'info',
        isPdf
          ? isEs
            ? 'Lectura pausada al final de la página.'
            : 'Read aloud paused at end of page.'
          : isEs
            ? 'Lectura pausada al final del capítulo.'
            : 'Read aloud paused at end of chapter.',
      );
      return;
    }

    const gen = ++playbackGeneration;
    setStatus('loading');
    host.clearHighlight();

    // Advance automatically, skipping up to 5 consecutive empty/image-only pages.
    const maxEmptySkips = 5;
    for (let attempt = 0; attempt < maxEmptySkips; attempt++) {
      const moved = await host.advanceToNextChapter();
      if (gen !== playbackGeneration || !active) return;

      if (!moved) {
        setStatus('idle');
        const isEs = host.getUiLocale().toLowerCase().startsWith('es');
        host.onNotify?.(
          'info',
          isEs ? 'Has llegado al final del libro.' : 'Reached the end of the book.',
        );
        return;
      }

      const extracted = host.extractChapterSentences();
      if (gen !== playbackGeneration || !active) return;
      if (extracted.sentences.length > 0) {
        sentences = extracted.sentences;
        currentSentenceIndex = 0;
        speakCurrentSentence();
        return;
      }
    }

    setStatus('idle');
  }

  function startFromCurrentPosition(): void {
    const isEs = host.getUiLocale().toLowerCase().startsWith('es');
    const isPdf = host.getFormat?.() === 'pdf';
    if (!host.isSupportedFormat()) {
      const msg = isEs
        ? 'La lectura en voz alta está disponible para libros EPUB y PDF.'
        : 'Read aloud is available for EPUB and PDF books.';
      errorMessage = msg;
      setStatus('error');
      host.onNotify?.('info', msg);
      return;
    }

    if (
      !deviceEngine.isAvailable() &&
      !(isNeuralPackInstalled(selectedPack) && neuralEngine.isAvailable())
    ) {
      const msg = isEs
        ? 'El motor de voz del dispositivo no está disponible en este sistema.'
        : 'Device speech synthesis is not available on this system.';
      errorMessage = msg;
      setStatus('error');
      host.onNotify?.('error', msg);
      return;
    }

    const extracted = host.extractChapterSentences();
    if (extracted.sentences.length === 0) {
      const msg = isPdf
        ? isEs
          ? 'No hay texto legible en esta página.'
          : 'No readable text found on this page.'
        : isEs
          ? 'No hay texto legible en este capítulo.'
          : 'No readable text found in this chapter.';
      errorMessage = msg;
      setStatus('error');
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
    stopAllEngines(true);
    setStatus('paused');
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
    stopAllEngines(true);
    clearSleepTimerInterval();
    sleepTimerRemainingSec = null;
    sleepTimerMode = 'off';
    host.clearHighlight();
    setStatus('idle');
    errorMessage = null;
    runtimeMissingNotice = false;
    active = false;
    showVoicePicker = false;
    setPreviewingPackId(null);
  }

  async function nextSentence(): Promise<void> {
    if (!active) return;
    const wasPlaying = status === 'playing' || status === 'loading';
    playbackGeneration++;
    stopAllEngines(true);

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
    const wasPlaying = status === 'playing' || status === 'loading';
    playbackGeneration++;
    stopAllEngines(true);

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
    neuralEngine.clearPrefetch();
    if (status === 'playing' || status === 'loading') {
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
      stopAllEngines(true);
      setPreviewingPackId(null);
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
    neuralEngine.clearPrefetch();
    if (packId === 'device') {
      runtimeMissingNotice = false;
    }
    if (status === 'playing' || status === 'loading') {
      speakCurrentSentence();
    }
  }

  async function startDownloadPack(packId: string): Promise<void> {
    await ensureProgressListener();
    const needsRuntime = runtimeStatus !== null && !runtimeStatus.available;
    const runtimeEstimate = runtimeStatus?.estimatedBytes ?? 22_927_777;
    voicePacks = voicePacks.map((p) =>
      p.id === packId
        ? {
            ...p,
            status: {
              status: 'downloading',
              bytesDownloaded: 0,
              totalBytes: needsRuntime ? runtimeEstimate : p.sizeBytes,
              phase: needsRuntime ? 'downloading_runtime' : 'downloading',
            },
          }
        : p,
    );
    try {
      const updated = await downloadVoicePack(packId);
      voicePacks = voicePacks.map((p) => (p.id === packId ? updated : p));
      const [usage, rtStatus] = await Promise.all([
        getTtsStorageUsage(),
        getRuntimeStatus().catch(() => null),
      ]);
      storageUsage = usage;
      if (rtStatus) {
        runtimeStatus = rtStatus;
        if (rtStatus.available) {
          runtimeMissingNotice = false;
        }
      }
    } catch (err) {
      const msg = err instanceof Error ? err.message : String(err);
      logger.warn('tts: downloadVoicePack failed', { packId, error: msg }, 'reader');
      // Refresh status from backend (cancellation resets to not_installed).
      const cancelled =
        msg.includes('TTS_DOWNLOAD_CANCELLED') || msg.toLowerCase().includes('cancel');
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
      stopAllEngines(true);
      setPreviewingPackId(null);
      return;
    }
    if (status === 'playing' || status === 'loading') {
      pause();
    }
    const isEs = host.getUiLocale().toLowerCase().startsWith('es');
    const pack = voicePacks.find((p) => p.id === packId) ?? null;
    const lang = pack?.language === 'multi' ? (isEs ? 'es' : 'en') : (pack?.language ?? 'es');
    const sample = lang.startsWith('en') ? PREVIEW_SAMPLE_EN : PREVIEW_SAMPLE_ES;
    setPreviewingPackId(packId);

    if (isNeuralPackInstalled(pack) && neuralEngine.isAvailable()) {
      const speakerIndex = pack.speakers[0]?.speakerIndex ?? 0;
      neuralEngine.speak(sample, {
        packId: pack.id,
        speakerIndex,
        voiceId: makeNeuralVoiceKey(pack.id, speakerIndex),
        speed,
        onEnd: () => {
          if (previewingPackId === packId) setPreviewingPackId(null);
        },
        onError: () => {
          if (previewingPackId !== packId) return;
          deviceEngine.speak(sample, {
            lang,
            speed,
            onEnd: () => {
              if (previewingPackId === packId) setPreviewingPackId(null);
            },
            onError: (err) => {
              if (previewingPackId === packId) setPreviewingPackId(null);
              host.onNotify?.('error', err.message);
            },
          });
        },
      });
      return;
    }

    deviceEngine.speak(sample, {
      lang,
      speed,
      onEnd: () => {
        if (previewingPackId === packId) setPreviewingPackId(null);
      },
      onError: (err) => {
        if (previewingPackId === packId) setPreviewingPackId(null);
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
    if (status === 'playing' || status === 'loading') {
      pause();
    } else {
      neuralEngine.clearPrefetch();
    }
    sentences = [];
    currentSentenceIndex = 0;
    host.clearHighlight();
  }

  function cleanup(): void {
    playbackGeneration++;
    deviceEngine.stop();
    neuralEngine.dispose();
    clearSleepTimerInterval();
    host.clearHighlight();
    unlistenProgress?.();
    unlistenProgress = null;
    setReadAloudActive(false);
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
    get runtimeStatus() {
      return runtimeStatus;
    },
    get runtimeMissingNotice() {
      return runtimeMissingNotice;
    },
    get installingRuntime() {
      return installingRuntime;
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
    installNeuralRuntime,
    dismissRuntimeNotice,
    onManualNavigation,
    cleanup,
  };
}

export type ReadAloudController = ReturnType<typeof createReadAloud>;
