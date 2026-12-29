import { describe, expect, it, vi } from 'vitest';
import type { DragDropEvent } from '@tauri-apps/api/webview';
import {
  classifyDroppedPaths,
  fileNameFromPath,
  installFileDropImport,
  type DragDropOverlayState,
} from '$lib/shared/services/fileDropImport';
import { readImportErrorMessage } from '$lib/shared/services/BookImportService';
import { i18n } from '$lib/shared/i18n';

describe('fileNameFromPath', () => {
  it('extracts filenames from Windows and POSIX paths', () => {
    expect(fileNameFromPath('C:\\Users\\Reader\\Books\\War and Peace.fb2.zip')).toBe(
      'War and Peace.fb2.zip',
    );
    expect(fileNameFromPath('/home/reader/books/Dune.azw3')).toBe('Dune.azw3');
    expect(fileNameFromPath('classic.mobi')).toBe('classic.mobi');
  });
});

describe('classifyDroppedPaths', () => {
  it('separates FB2, FB2.ZIP, MOBI, AZW3, PRC, EPUB, PDF, audiobooks, and unsupported files', () => {
    const result = classifyDroppedPaths([
      'C:\\Books\\novel.fb2',
      'C:\\Books\\war.fb2.zip',
      '/tmp/dune.mobi',
      '/tmp/foundation.azw3',
      '/tmp/old.prc',
      '/tmp/guide.epub',
      '/tmp/single.m4b',
      '/tmp/audio/01.mp3',
      '/tmp/audio/02.mp3',
      '/tmp/archive.zip',
      '/tmp/notes.docx',
    ]);

    expect(result.hasSupportedFiles).toBe(true);
    expect(result.bookFiles.map((f) => f.name)).toEqual([
      'novel.fb2',
      'war.fb2.zip',
      'dune.mobi',
      'foundation.azw3',
      'old.prc',
      'guide.epub',
      'single.m4b',
    ]);
    expect(result.groupedAudioFiles.map((f) => f.name)).toEqual(['01.mp3', '02.mp3']);
    expect(result.unsupportedFiles.map((f) => f.name)).toEqual(['archive.zip', 'notes.docx']);
  });

  it('reports hasSupportedFiles = false when only unsupported files are dropped', () => {
    const result = classifyDroppedPaths(['/tmp/archive.zip', '/tmp/paper.docx']);
    expect(result.hasSupportedFiles).toBe(false);
    expect(result.bookFiles).toHaveLength(0);
    expect(result.groupedAudioFiles).toHaveLength(0);
    expect(result.unsupportedFiles).toHaveLength(2);
  });
});

describe('installFileDropImport', () => {
  it('tracks drag hover state and delivers dropped paths via Tauri onDragDropEvent', async () => {
    let listener: ((event: { payload: DragDropEvent }) => void) | null = null;
    const unlistenSpy = vi.fn();

    const states: DragDropOverlayState[] = [];
    const dropped: string[][] = [];

    const unlisten = await installFileDropImport({
      webview: {
        onDragDropEvent: async (handler) => {
          listener = handler;
          return unlistenSpy;
        },
      },
      onStateChange: (state) => states.push(state),
      onDropPaths: (paths) => dropped.push(paths),
    });

    expect(listener).not.toBeNull();

    // Enter with supported FB2.ZIP + MOBI
    listener!({
      payload: {
        type: 'enter',
        paths: ['C:\\books\\a.fb2.zip', 'C:\\books\\b.mobi'],
        position: { x: 100, y: 100 } as never,
      },
    });
    expect(states[states.length - 1]).toEqual({ active: true, supported: true, fileCount: 2 });

    // Leave clears overlay
    listener!({ payload: { type: 'leave' } });
    expect(states[states.length - 1]).toEqual({ active: false, supported: true, fileCount: 0 });

    // Enter with unsupported plain .zip marks supported = false
    listener!({
      payload: {
        type: 'enter',
        paths: ['C:\\books\\archive.zip'],
        position: { x: 50, y: 50 } as never,
      },
    });
    expect(states[states.length - 1]).toEqual({ active: true, supported: false, fileCount: 1 });

    // Drop resets overlay and invokes onDropPaths
    listener!({
      payload: {
        type: 'drop',
        paths: ['C:\\books\\dune.azw3'],
        position: { x: 50, y: 50 } as never,
      },
    });
    expect(states[states.length - 1]).toEqual({ active: false, supported: true, fileCount: 0 });
    expect(dropped).toEqual([['C:\\books\\dune.azw3']]);

    unlisten();
    expect(unlistenSpy).toHaveBeenCalledTimes(1);
  });
});

describe('DRM_PROTECTED error translation', () => {
  it('translates coded DRM_PROTECTED CommandError wire JSON to localized import.drmProtected', () => {
    const wire = JSON.stringify({
      code: 'DRM_PROTECTED',
      message: 'This book is protected by DRM and cannot be imported.',
      recoverable: false,
    });

    expect(readImportErrorMessage(new Error(wire), 'en')).toBe(i18n.t('en', 'import.drmProtected'));
    expect(readImportErrorMessage(wire, 'es')).toBe(i18n.t('es', 'import.drmProtected'));
  });
});
