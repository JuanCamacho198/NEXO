/**
 * Shared TypeScript types for Read Aloud (Lectura en voz alta).
 * Mirrors `docs/READ-ALOUD-CONTRACT.md` and `desktop/src-tauri/src/services/tts_models.rs`.
 */

export type TtsEngineId = 'device' | 'sherpa-kokoro' | 'sherpa-piper';

export type ReadAloudPlaybackStatus = 'idle' | 'loading' | 'playing' | 'paused' | 'error';

export type SleepTimerMode = 'off' | '15m' | '30m' | 'end-of-chapter';

export const READ_ALOUD_SPEEDS = [0.75, 1.0, 1.25, 1.5, 1.75, 2.0] as const;
export type ReadAloudSpeed = (typeof READ_ALOUD_SPEEDS)[number];

export interface VoiceSpeaker {
  id: string;
  speakerIndex: number;
  label: string;
}

export type VoiceDownloadPhase = 'downloading_runtime' | 'verifying_runtime' | 'downloading';

export type VoicePackStatus =
  | { status: 'not_installed' }
  | {
      status: 'downloading';
      bytesDownloaded: number;
      totalBytes: number;
      phase?: VoiceDownloadPhase;
    }
  | { status: 'verifying' }
  | { status: 'installed'; installedBytes: number }
  | { status: 'error'; message: string };

export interface VoicePack {
  id: string;
  engine: TtsEngineId | string;
  tier: 'device' | 'hd' | 'light' | string;
  titleEs: string;
  titleEn: string;
  subtitleEs: string;
  subtitleEn: string;
  badgeEs: string;
  badgeEn: string;
  language: string;
  region: string;
  sizeBytes: number;
  sha256: string;
  downloadUrl: string;
  license: string;
  speakers: VoiceSpeaker[];
  status: VoicePackStatus;
}

export interface TtsDownloadProgressEvent {
  packId: string;
  phase:
    | 'downloading_runtime'
    | 'verifying_runtime'
    | 'downloading'
    | 'verifying'
    | 'installed'
    | 'cancelled'
    | 'error'
    | string;
  bytesDownloaded: number;
  totalBytes: number;
  message?: string | null;
}

export interface PackStorageUsage {
  packId: string;
  bytes: number;
}

export interface TtsStorageUsage {
  totalBytes: number;
  installedCount: number;
  packs: PackStorageUsage[];
}

export interface SpokenSentence {
  index: number;
  text: string;
  charStart: number;
  charEnd: number;
  /** Optional locator or DOM block index for highlight anchoring. */
  locatorOrNodeRef: string | null;
}

export interface TtsRuntimeStatus {
  available: boolean;
  runtimeDir: string;
  libraryPath?: string | null;
  error?: string | null;
  estimatedBytes?: number;
}

export interface SynthesizedAudio {
  wavBase64: string;
  sampleRate: number;
  durationMs: number;
}

export interface TtsSpeakOptions {
  voiceId?: string | null;
  packId?: string | null;
  speakerIndex?: number;
  lang?: string | null;
  speed: number;
  onStart?: () => void;
  onEnd?: () => void;
  onError?: (error: Error) => void;
}

export interface TtsEngine {
  readonly id: TtsEngineId;
  isAvailable(): boolean;
  speak(text: string, options: TtsSpeakOptions): void;
  stop(): void;
  pause(): void;
  resume(): void;
}
