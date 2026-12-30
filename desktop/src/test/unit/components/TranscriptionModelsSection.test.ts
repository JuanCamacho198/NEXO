import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import TranscriptionModelsSection from '$lib/features/settings/components/TranscriptionModelsSection.svelte';
import { audiobookTranscriptionStore } from '$lib/features/audiobook/audiobookTranscriptionStore.svelte';
import { fallbackTranscriptionModels } from '$lib/features/audiobook/audiobookTranscription';

const t = (key: string, params?: Record<string, string | number>): string => {
  const templates: Record<string, string> = {
    'settings.transcription.title': 'Synced Transcripts (Local AI)',
    'settings.transcription.subtitle': 'Download an on-device transcription model.',
    'settings.transcription.defaultBadge': 'Default',
    'settings.transcription.builtInBadge': 'Built-in',
    'settings.transcription.activeBadge': 'Active',
    'settings.transcription.approxSize': '~{{size}}',
    'settings.transcription.installedOnDisk': 'Installed on disk ({{size}})',
    'settings.transcription.notInstalled': 'Not downloaded yet',
    'settings.transcription.useModel': 'Use model',
    'settings.transcription.selected': 'Selected',
    'settings.transcription.download': 'Download',
    'settings.transcription.cancelDownload': 'Cancel',
    'settings.transcription.delete': 'Delete',
    'settings.transcription.downloading': '{{percent}}% · {{downloaded}} / {{total}}',
    'settings.transcription.runtimeTitle': 'whisper-cli Runtime',
    'settings.transcription.runtimeReady': 'Runtime Ready',
    'settings.transcription.runtimeMissing': 'Runtime not installed yet',
    'settings.transcription.downloadingRuntime': 'Downloading Runtime…',
    'settings.transcription.downloadingRuntimeProgress': 'Downloading Runtime… {{percent}}%',
    'settings.transcription.downloadRuntime': 'Download Runtime',
    'settings.transcription.runtimeApprox': '~{{size}}',
    'settings.transcription.modelReady': 'Model Ready',
    'settings.transcription.runtimeHint': 'whisper-cli downloads automatically.',
    'settings.transcription.builtInRuntimeTitle': 'TinyASR Built-in Engine',
    'settings.transcription.builtInRuntimeReady':
      'Built-in engine ready — no whisper-cli or ffmpeg required',
    'settings.transcription.builtInRuntimeHint': 'TinyASR runs directly inside NEXO.',
  };
  const template = templates[key] ?? key;
  return template.replace(/\{\{\s*([\w.-]+)\s*\}\}/g, (_match, name: string) =>
    String(params?.[name] ?? ''),
  );
};

describe('TranscriptionModelsSection', () => {
  beforeEach(() => {
    globalThis.localStorage?.clear();
    audiobookTranscriptionStore.models = fallbackTranscriptionModels();
    audiobookTranscriptionStore.activeModelId = 'whisper-base-q5_0';
    audiobookTranscriptionStore.runtime = {
      installed: false,
      binaryPath: null,
      platform: 'windows',
      arch: 'x64',
      assetName: 'whisper-bin-x64.zip',
      approxSizeBytes: 5_000_000,
      downloadUrl: '',
    };
    audiobookTranscriptionStore.error = null;
    audiobookTranscriptionStore.runtimeError = null;
    audiobookTranscriptionStore.modelErrors = {};
    vi.spyOn(audiobookTranscriptionStore, 'loadModels').mockResolvedValue();
    vi.spyOn(audiobookTranscriptionStore, 'loadRuntimeStatus').mockResolvedValue();
  });

  it('lists TinyASR with built-in badge and hides whisper-cli prompt when TinyASR is active', async () => {
    render(TranscriptionModelsSection, { props: { t } });

    const tinyCard = screen.getByTestId('transcription-model-tinyasr-en-es-it-pt');
    expect(tinyCard).toHaveTextContent('TinyASR (ES/EN/IT/PT)');
    expect(screen.getByTestId('transcription-builtin-tinyasr-en-es-it-pt')).toHaveTextContent(
      'Built-in',
    );
    expect(screen.getByTestId('transcription-runtime-status')).toBeInTheDocument();
    expect(screen.getByTestId('transcription-download-runtime')).toBeInTheDocument();

    await fireEvent.click(screen.getByTestId('transcription-use-tinyasr-en-es-it-pt'));

    await waitFor(() =>
      expect(screen.getByTestId('transcription-builtin-runtime-status')).toBeInTheDocument(),
    );
    expect(screen.queryByTestId('transcription-runtime-status')).not.toBeInTheDocument();
    expect(screen.queryByTestId('transcription-download-runtime')).not.toBeInTheDocument();
  });
});
