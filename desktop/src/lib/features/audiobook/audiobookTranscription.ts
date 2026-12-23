import type { TranscriptionModelDef, TranscriptionModelInfo } from '$lib/shared/types';

export const AUDIOBOOK_TRANSCRIPTION_MODELS: readonly TranscriptionModelDef[] = [
  {
    id: 'whisper-base-q5_0',
    engine: 'whisper',
    label: 'Whisper Base (Fast)',
    approxSizeBytes: 59_768_832,
    languages: ['es', 'en', 'multi'],
    downloadUrl: 'https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_0.bin',
    default: true,
  },
  {
    id: 'parakeet-tdt-0.6b-v3-int8',
    engine: 'parakeet',
    label: 'Parakeet TDT 0.6B v3 (High Accuracy)',
    approxSizeBytes: 640_000_000,
    languages: ['es', 'en', 'eu-25'],
    downloadUrl:
      'https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8.tar.bz2',
    default: false,
  },
] as const;

export const DEFAULT_TRANSCRIPTION_MODEL_ID = 'whisper-base-q5_0';
export const ACTIVE_TRANSCRIPTION_MODEL_STORAGE_KEY = 'nexo.audiobook.transcriptionModel';

export function transcriptionModelDef(
  modelId: string | null | undefined,
): TranscriptionModelDef | null {
  if (!modelId) return null;
  return AUDIOBOOK_TRANSCRIPTION_MODELS.find((model) => model.id === modelId) ?? null;
}

export function defaultTranscriptionModelDef(): TranscriptionModelDef {
  return (
    AUDIOBOOK_TRANSCRIPTION_MODELS.find((model) => model.default) ??
    AUDIOBOOK_TRANSCRIPTION_MODELS[0]!
  );
}

export function fallbackTranscriptionModels(): TranscriptionModelInfo[] {
  return AUDIOBOOK_TRANSCRIPTION_MODELS.map((model) => ({
    ...model,
    installed: false,
    localPath: null,
    installedBytes: 0,
  }));
}

export function readActiveTranscriptionModelId(): string {
  try {
    const stored = globalThis.localStorage?.getItem(ACTIVE_TRANSCRIPTION_MODEL_STORAGE_KEY);
    if (stored && transcriptionModelDef(stored)) return stored;
  } catch {
    // Storage unavailable or blocked; fall back to the canonical default.
  }
  return defaultTranscriptionModelDef().id;
}

export function writeActiveTranscriptionModelId(modelId: string): void {
  if (!transcriptionModelDef(modelId)) return;
  try {
    globalThis.localStorage?.setItem(ACTIVE_TRANSCRIPTION_MODEL_STORAGE_KEY, modelId);
  } catch {
    // Best-effort preference; selection still lives in memory for this session.
  }
}

export function formatTranscriptionModelSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 MB';
  const mb = bytes / (1024 * 1024);
  if (mb >= 500) return `~${Math.round(mb / 100) * 100} MB`;
  if (mb >= 10) return `${Math.round(mb)} MB`;
  return `${mb.toFixed(1)} MB`;
}
