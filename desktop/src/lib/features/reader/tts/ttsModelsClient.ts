/**
 * Tauri IPC client for Read Aloud voice pack catalog & download management.
 * Falls back gracefully when running outside Tauri (e.g. unit tests / browser preview).
 */
import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import { logger } from '$lib/shared/logger/Logger';
import type {
  SynthesizedAudio,
  TtsDownloadProgressEvent,
  TtsRuntimeStatus,
  TtsStorageUsage,
  VoicePack,
} from './types';

export const TTS_DOWNLOAD_PROGRESS_EVENT = 'tts://download-progress';

function isTauriRuntime(): boolean {
  return (
    typeof window !== 'undefined' &&
    Boolean((window as unknown as { __TAURI_INTERNALS__?: unknown }).__TAURI_INTERNALS__)
  );
}

/** Fallback catalog used only when running outside Tauri (tests / browser). */
export const FALLBACK_VOICE_PACKS: VoicePack[] = [
  {
    id: 'device',
    engine: 'device',
    tier: 'device',
    titleEs: 'Voz del dispositivo',
    titleEn: 'Device voice',
    subtitleEs: 'Lista para usar sin descargar nada. Usa las voces instaladas en tu sistema.',
    subtitleEn: 'Ready to use with zero downloads. Uses the voices installed on your system.',
    badgeEs: 'Integrada',
    badgeEn: 'Built-in',
    language: 'multi',
    region: 'system',
    sizeBytes: 0,
    sha256: '',
    downloadUrl: '',
    license: 'System',
    speakers: [],
    status: { status: 'installed', installedBytes: 0 },
  },
  {
    id: 'kokoro-hd',
    engine: 'sherpa-kokoro',
    tier: 'hd',
    titleEs: 'Natural HD',
    titleEn: 'Natural HD',
    subtitleEs: 'Entonación natural estilo audiolibro. Ideal para sesiones largas.',
    subtitleEn: 'Natural audiobook-style narration. Ideal for long sessions.',
    badgeEs: 'Recomendada',
    badgeEn: 'Recommended',
    language: 'es',
    region: 'neutral',
    sizeBytes: 349_886_476,
    sha256: '',
    downloadUrl: '',
    license: 'Apache-2.0',
    speakers: [
      { id: 'ef_dora', speakerIndex: 28, label: 'Dora · ES' },
      { id: 'em_alex', speakerIndex: 29, label: 'Alex · ES' },
      { id: 'af_bella', speakerIndex: 2, label: 'Bella · EN' },
      { id: 'af_heart', speakerIndex: 3, label: 'Heart · EN' },
    ],
    status: { status: 'not_installed' },
  },
  {
    id: 'piper-es-mx',
    engine: 'sherpa-piper',
    tier: 'light',
    titleEs: 'Ligera · Español (México)',
    titleEn: 'Light · Spanish (Mexico)',
    subtitleEs: 'Respuesta instantánea, mínimo consumo de batería y acento mexicano.',
    subtitleEn: 'Instant response, minimal battery usage, and Mexican Spanish accent.',
    badgeEs: 'Acento MX',
    badgeEn: 'MX Accent',
    language: 'es',
    region: 'mx',
    sizeBytes: 67_207_890,
    sha256: '',
    downloadUrl: '',
    license: 'MIT',
    speakers: [{ id: 'claude', speakerIndex: 0, label: 'Claude · MX' }],
    status: { status: 'not_installed' },
  },
  {
    id: 'piper-es-es',
    engine: 'sherpa-piper',
    tier: 'light',
    titleEs: 'Ligera · Español (España)',
    titleEn: 'Light · Spanish (Spain)',
    subtitleEs: 'Respuesta instantánea, mínimo consumo de batería y acento peninsular.',
    subtitleEn: 'Instant response, minimal battery usage, and Peninsular Spanish accent.',
    badgeEs: 'Acento ES',
    badgeEn: 'ES Accent',
    language: 'es',
    region: 'es',
    sizeBytes: 67_184_952,
    sha256: '',
    downloadUrl: '',
    license: 'MIT',
    speakers: [{ id: 'davefx', speakerIndex: 0, label: 'Dave · ES' }],
    status: { status: 'not_installed' },
  },
  {
    id: 'piper-es-ar',
    engine: 'sherpa-piper',
    tier: 'light',
    titleEs: 'Ligera · Español (Argentina)',
    titleEn: 'Light · Spanish (Argentina)',
    subtitleEs: 'Respuesta instantánea, mínimo consumo de batería y acento rioplatense.',
    subtitleEn: 'Instant response, minimal battery usage, and Rioplatense Spanish accent.',
    badgeEs: 'Acento AR',
    badgeEn: 'AR Accent',
    language: 'es',
    region: 'ar',
    sizeBytes: 115_562_134,
    sha256: '',
    downloadUrl: '',
    license: 'MIT',
    speakers: [{ id: 'daniela', speakerIndex: 0, label: 'Daniela · AR' }],
    status: { status: 'not_installed' },
  },
];

export async function listVoicePacks(): Promise<VoicePack[]> {
  if (!isTauriRuntime()) {
    return FALLBACK_VOICE_PACKS.map((p) => ({ ...p }));
  }
  try {
    return await invoke<VoicePack[]>('tts_list_voice_packs');
  } catch (err) {
    logger.warn(
      'tts: tts_list_voice_packs failed',
      { error: err instanceof Error ? err.message : String(err) },
      'reader',
    );
    throw err;
  }
}

export async function downloadVoicePack(packId: string): Promise<VoicePack> {
  if (!isTauriRuntime()) {
    throw new Error('Las descargas de modelos requieren la aplicación de escritorio Tauri.');
  }
  return await invoke<VoicePack>('tts_download_voice_pack', { packId });
}

export async function cancelVoiceDownload(packId: string): Promise<boolean> {
  if (!isTauriRuntime()) return false;
  return await invoke<boolean>('tts_cancel_voice_download', { packId });
}

export async function deleteVoicePack(packId: string): Promise<number> {
  if (!isTauriRuntime()) return 0;
  return await invoke<number>('tts_delete_voice_pack', { packId });
}

export async function getTtsStorageUsage(): Promise<TtsStorageUsage> {
  if (!isTauriRuntime()) {
    return { totalBytes: 0, installedCount: 0, packs: [] };
  }
  return await invoke<TtsStorageUsage>('tts_get_storage_usage');
}

export async function onTtsDownloadProgress(
  handler: (event: TtsDownloadProgressEvent) => void,
): Promise<UnlistenFn> {
  if (!isTauriRuntime()) {
    return () => {};
  }
  return await listen<TtsDownloadProgressEvent>(TTS_DOWNLOAD_PROGRESS_EVENT, (ev) => {
    handler(ev.payload);
  });
}

export async function getRuntimeStatus(): Promise<TtsRuntimeStatus> {
  if (!isTauriRuntime()) {
    return {
      available: false,
      runtimeDir: '',
      libraryPath: null,
      error: 'Neural TTS runtime requires the Tauri desktop app.',
      estimatedBytes: 22_927_777,
    };
  }
  return await invoke<TtsRuntimeStatus>('tts_runtime_status');
}

export async function ensureRuntime(): Promise<TtsRuntimeStatus> {
  if (!isTauriRuntime()) {
    throw new Error('La instalación del motor neural requiere la aplicación de escritorio Tauri.');
  }
  return await invoke<TtsRuntimeStatus>('tts_ensure_runtime');
}

export async function synthesizeSentence(
  packId: string,
  speakerIndex: number,
  text: string,
  speed: number,
): Promise<SynthesizedAudio> {
  if (!isTauriRuntime()) {
    throw new Error('TTS_RUNTIME_NOT_INSTALLED: Neural TTS synthesis requires Tauri desktop.');
  }
  return await invoke<SynthesizedAudio>('tts_synthesize_sentence', {
    packId,
    speakerIndex,
    text,
    speed,
  });
}
