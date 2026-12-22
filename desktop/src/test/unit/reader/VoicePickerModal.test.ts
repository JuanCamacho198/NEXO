// @vitest-environment jsdom
import { render } from '@testing-library/svelte';
import { describe, expect, it, vi } from 'vitest';
import VoicePickerModal from '$lib/features/reader/tts/VoicePickerModal.svelte';
import { FALLBACK_VOICE_PACKS } from '$lib/features/reader/tts/ttsModelsClient';
import type { TtsRuntimeStatus, VoicePack } from '$lib/features/reader/tts/types';
import type { ReadAloudController } from '$lib/features/reader/tts/useReadAloud.svelte';

function makeController(
  overrides: {
    voicePacks?: VoicePack[];
    runtimeStatus?: TtsRuntimeStatus | null;
    selectedPackId?: string;
  } = {},
): ReadAloudController {
  const voicePacks = overrides.voicePacks ?? FALLBACK_VOICE_PACKS.map((p) => ({ ...p }));
  return {
    showVoicePicker: true,
    voicePacks,
    selectedPackId: overrides.selectedPackId ?? 'device',
    selectedSpeakerId: '',
    previewingPackId: null,
    runtimeStatus: overrides.runtimeStatus ?? null,
    storageUsage: { totalBytes: 0, installedCount: 0, packs: [] },
    closeVoicePicker: vi.fn(),
    previewVoicePack: vi.fn(),
    selectVoicePack: vi.fn(),
    startDownloadPack: vi.fn(),
    cancelDownloadPack: vi.fn(),
    removeVoicePack: vi.fn(),
  } as unknown as ReadAloudController;
}

describe('VoicePickerModal', () => {
  it('shows the one-time runtime engine note when runtime is not installed and hides it when available', () => {
    const missing = render(VoicePickerModal, {
      controller: makeController({
        runtimeStatus: {
          available: false,
          runtimeDir: '/tmp/tts-runtime',
          libraryPath: null,
          error: 'Missing',
          estimatedBytes: 22_927_777,
        },
      }),
      locale: 'es',
    });

    const note = missing.getByTestId('voice-picker-runtime-note');
    expect(note.textContent).toContain('motor de voz');
    expect(note.textContent).toContain('~22 MB');
    missing.unmount();

    const available = render(VoicePickerModal, {
      controller: makeController({
        runtimeStatus: {
          available: true,
          runtimeDir: '/tmp/tts-runtime',
          libraryPath: '/tmp/tts-runtime/sherpa-onnx-c-api.dll',
          error: null,
          estimatedBytes: 22_927_777,
        },
      }),
      locale: 'es',
    });

    expect(available.queryByTestId('voice-picker-runtime-note')).toBeNull();
    available.unmount();
  });

  it('displays actual installedBytes without tilde for installed packs and honest catalog sizes for not_installed packs', () => {
    const packs = FALLBACK_VOICE_PACKS.map((p) =>
      p.id === 'piper-es-mx'
        ? { ...p, status: { status: 'installed' as const, installedBytes: 77 * 1024 * 1024 } }
        : { ...p },
    );

    const view = render(VoicePickerModal, {
      controller: makeController({ voicePacks: packs }),
      locale: 'es',
    });

    expect(view.getByTestId('voice-pack-size-piper-es-mx').textContent?.trim()).toBe('77 MB');
    expect(view.getByTestId('voice-pack-card-piper-es-mx').textContent).toContain(
      'Eliminar (77 MB)',
    );
    expect(view.getByTestId('voice-pack-size-kokoro-hd').textContent?.trim()).toBe('~334 MB');
    expect(view.getByTestId('voice-pack-size-piper-es-es').textContent?.trim()).toBe('~64 MB');
    expect(view.getByTestId('voice-pack-size-piper-es-ar').textContent?.trim()).toBe('~110 MB');
    view.unmount();
  });

  it('shows runtime and model download phases with real bytesDownloaded / totalBytes', () => {
    const packs = FALLBACK_VOICE_PACKS.map((p) => {
      if (p.id === 'kokoro-hd') {
        return {
          ...p,
          status: {
            status: 'downloading' as const,
            bytesDownloaded: 120 * 1024 * 1024,
            totalBytes: 349_886_476,
            phase: 'downloading' as const,
          },
        };
      }
      if (p.id === 'piper-es-mx') {
        return {
          ...p,
          status: {
            status: 'downloading' as const,
            bytesDownloaded: 10 * 1024 * 1024,
            totalBytes: 22_927_777,
            phase: 'downloading_runtime' as const,
          },
        };
      }
      return { ...p };
    });

    const view = render(VoicePickerModal, {
      controller: makeController({ voicePacks: packs }),
      locale: 'es',
    });

    expect(view.getByTestId('voice-pack-phase-piper-es-mx').textContent?.trim()).toBe(
      'Descargando motor de voz…',
    );
    expect(view.getByTestId('voice-pack-card-piper-es-mx').textContent).toContain('10 / 22 MB');

    expect(view.getByTestId('voice-pack-phase-kokoro-hd').textContent?.trim()).toBe(
      'Descargando modelo…',
    );
    expect(view.getByTestId('voice-pack-card-kokoro-hd').textContent).toContain('120 / 334 MB');
    view.unmount();
  });
});
