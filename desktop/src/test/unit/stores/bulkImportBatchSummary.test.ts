import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import {
  BulkImportDomainState,
  formatBatchImportSummary,
} from '$lib/shared/stores/BulkImportDomainState.svelte';
import { pickFiles } from '$lib/shared/services/FilePicker';
import {
  ImportBookError,
  importBook,
  isDrmProtectedImportError,
} from '$lib/shared/services/BookImportService';
import { notify } from '$lib/shared/stores/notificationCenter.svelte';
import { i18n } from '$lib/shared/i18n';

vi.mock('$lib/shared/services/FilePicker', () => ({
  pickFiles: vi.fn(),
  pickFolder: vi.fn(),
}));
vi.mock('$lib/shared/services/BookImportService', async (importOriginal) => {
  const actual = await importOriginal<typeof import('$lib/shared/services/BookImportService')>();
  return {
    ...actual,
    importBook: vi.fn(),
  };
});
vi.mock('$lib/shared/services/addons/libraryMetadata', () => ({
  enrichLibraryBookAfterImport: vi.fn(),
}));
vi.mock('$lib/shared/services/pdfThumbnail', () => ({
  extractPdfMetadata: vi.fn(async () => ({})),
}));
vi.mock('$lib/shared/services/epubImportMetadata', () => ({
  extractEpubImportMetadata: vi.fn(async () => ({})),
}));
vi.mock('$lib/shared/services/genreHeuristic', () => ({
  inferGenreFromText: vi.fn(() => 'Fiction'),
}));
vi.mock('$lib/shared/stores/notificationCenter.svelte', () => ({
  notify: vi.fn(),
}));

const pickFilesMock = vi.mocked(pickFiles);
const importBookMock = vi.mocked(importBook);
const notifyMock = vi.mocked(notify);

beforeEach(() => {
  vi.resetAllMocks();
  vi.useFakeTimers();
  i18n.setLocale('es');
});

afterEach(() => {
  vi.useRealTimers();
  i18n.setLocale('en');
});

describe('formatBatchImportSummary', () => {
  it('formats Spanish plural summary matching the Pro spec', () => {
    const text = formatBatchImportSummary(
      { imported: 46, duplicates: 2, drmSkipped: 2, failed: 0 },
      (key, params) => i18n.t('es', key, params),
    );
    expect(text).toBe('46 importados · 2 ya existían · 2 con DRM omitidos');
  });

  it('formats English plural and singular counters cleanly', () => {
    expect(
      formatBatchImportSummary(
        { imported: 46, duplicates: 2, drmSkipped: 2, failed: 1 },
        (key, params) => i18n.t('en', key, params),
      ),
    ).toBe('46 imported · 2 already existed · 2 skipped (DRM) · 1 failed');

    expect(
      formatBatchImportSummary(
        { imported: 1, duplicates: 1, drmSkipped: 1, failed: 0 },
        (key, params) => i18n.t('en', key, params),
      ),
    ).toBe('1 imported · 1 already existed · 1 skipped (DRM)');
  });
});

describe('BulkImportDomainState smart multi-file summary', () => {
  it('accumulates imported, duplicates, drmSkipped, and failed into one summary on mixed drag-and-drop', async () => {
    const listBooks = vi.fn(async () => [
      { id: 'existing-1', filePath: 'C:/Library/already.epub' },
      { id: 'existing-2', filePath: 'C:/Library/war-and-peace.epub' },
    ]);
    const refreshSpy = vi.fn(async () => {});
    const state = new BulkImportDomainState({
      libraryPort: {
        listBooks,
        scanFolder: vi.fn(),
      } as never,
    });
    state.onLibraryRefreshNeeded = refreshSpy;

    importBookMock.mockImplementation(async (input) => {
      if (input.sourcePath.endsWith('locked.azw3') || input.sourcePath.endsWith('locked.mobi')) {
        throw new ImportBookError(i18n.t('es', 'import.drmProtected'), 'DRM_PROTECTED');
      }
      if (input.sourcePath.endsWith('corrupt.pdf')) {
        throw new ImportBookError('Corrupt PDF stream', 'IMPORT_ERROR');
      }
      return {
        id: `id-${input.sourcePath}`,
        title: input.sourcePath,
      } as never;
    });

    const counters = await state.handleDroppedPaths([
      'C:/Drop/novel.fb2.zip',
      'C:/Drop/classic.mobi',
      'C:/Drop/already.epub',
      'C:/Drop/war-and-peace.fb2.zip', // packaged duplicate of war-and-peace.epub
      'C:/Drop/locked.azw3',
      'C:/Drop/locked.mobi',
      'C:/Drop/corrupt.pdf',
    ]);

    expect(counters).toEqual({
      imported: 2,
      duplicates: 2,
      drmSkipped: 2,
      failed: 1,
    });
    expect(state.lastBatchSummary).toEqual(counters);
    expect(refreshSpy).toHaveBeenCalledTimes(1);
    expect(notifyMock).toHaveBeenCalledTimes(1);
    expect(notifyMock).toHaveBeenCalledWith(
      expect.objectContaining({
        source: 'import',
        severity: 'success',
        i18nKey: 'notifications.kind.importBatchSummary',
        i18nParams: {
          detail: '2 importados · 2 ya existían · 2 con DRM omitidos · 1 con error',
        },
      }),
    );
    expect(state.importNotice?.status).toBe('success');
    expect(state.importNotice?.summary).toBe(
      '2 importados · 2 ya existían · 2 con DRM omitidos · 1 con error',
    );
    expect(state.isImporting).toBe(false);
  });

  it('supports multi-file book selection via handleImportFile with one consolidated summary', async () => {
    const state = new BulkImportDomainState({
      libraryPort: {
        listBooks: vi.fn(async () => []),
        scanFolder: vi.fn(),
      } as never,
    });
    pickFilesMock.mockResolvedValue([
      { name: 'one.fb2', path: '/tmp/one.fb2' },
      { name: 'two.mobi', path: '/tmp/two.mobi' },
      { name: 'locked.azw3', path: '/tmp/locked.azw3' },
    ]);
    importBookMock.mockImplementation(async (input) => {
      if (input.sourcePath.endsWith('locked.azw3')) {
        throw new Error('{"code":"DRM_PROTECTED"}');
      }
      return { id: input.sourcePath, title: input.sourcePath } as never;
    });

    await state.handleImportFile();

    expect(state.lastBatchSummary).toEqual({
      imported: 2,
      duplicates: 0,
      drmSkipped: 1,
      failed: 0,
    });
    expect(notifyMock).toHaveBeenCalledTimes(1);
    expect(state.importNotice?.summary).toBe('2 importados · 1 con DRM omitido');
  });

  it('recognizes DRM errors from typed ImportBookError and raw JSON strings', () => {
    expect(isDrmProtectedImportError(new ImportBookError('locked', 'DRM_PROTECTED'))).toBe(true);
    expect(isDrmProtectedImportError(new Error('{"code":"DRM_PROTECTED"}'))).toBe(true);
    expect(isDrmProtectedImportError(new Error('Network timeout'))).toBe(false);
  });
});
