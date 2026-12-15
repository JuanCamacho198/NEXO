import { clampZoomPercent } from '$lib/features/reader/viewer-pdf/pdfNavigation';
import type { SettingsPort } from '$lib/shared/ports/SettingsPort';
import { TauriSettingsAdapter } from '$lib/shared/ports/adapters/tauri/TauriSettingsAdapter';
import { hasEditableContext } from '$lib/features/reader/viewer-epub/keyboardNav';
import { READER_ZOOM_STEP_PERCENT } from '$lib/features/reader/viewer-epub/epubZoomWheel';
import type { ReaderSettings } from '$lib/shared/types';
import { getFormatCapabilities } from '$lib/shared/books/bookFormat';
import { resolveViewerKind, type ViewerHandle } from '../viewer-shared/Viewer';

/**
 * The single zoom step (percentage points) for every zoom gesture.
 *
 * Defined once, in `epubZoomWheel.ts`, so the chapter-frame forwarder can use it
 * without importing this rune module. Wheel (ctrl+wheel), the forwarded in-frame
 * wheel and keyboard (ctrl+=/ctrl+-) all funnel through `adjustZoom`, so one
 * gesture changes the scale exactly once by this amount.
 */
export { READER_ZOOM_STEP_PERCENT };

export type ReaderZoomDeps = {
  getViewer?: () => ViewerHandle;
  getActiveBook?: () => unknown;
  getRefs?: () => unknown;
  persist?: (s: ReaderSettings) => Promise<unknown>;
  onSettingsChange?: (s: ReaderSettings) => void;
  settingsPort?: SettingsPort;
};

export function createReaderZoom(deps: ReaderZoomDeps): {
  localReaderSettings: ReaderSettings;
  readonly _persistTimer: ReturnType<typeof setTimeout> | null;
  readonly _pendingWheelFrame: number | null;
  readonly _pendingWheelDelta: number;
  handleTextSettingsChange(updated: ReaderSettings): void;
  syncFromProps(next: ReaderSettings | undefined): void;
  adjustZoom(delta: number): void;
  getZoomPercent(): number;
  handleHeaderFontSizeChange(size: number): void;
  handleGlobalWheel(e: WheelEvent): void;
  handleGlobalKeydown(e: KeyboardEvent): void;
  cleanup(): void;
} {
  const settingsPort = deps.settingsPort ?? new TauriSettingsAdapter();
  const persist = deps.persist ?? ((s: ReaderSettings) => settingsPort.upsertReaderSettings(s));
  const resolveViewer = (): ViewerHandle => {
    if (deps.getViewer) return deps.getViewer();
    const refs = (deps.getRefs?.() ?? { pdf: null, epub: null }) as {
      pdf: { setScale?: (v: number) => void } | null;
      epub: { setZoom?: (v: number) => void } | null;
    };
    const book = deps.getActiveBook?.() as { format?: unknown } | null;
    const kind = resolveViewerKind(book?.format, refs);
    return {
      get kind() {
        return kind;
      },
      navigatePrev() {
        return false;
      },
      navigateNext() {
        return false;
      },
      goToPage() {
        return Promise.resolve(false);
      },
      setScaleOrZoom(pct: number) {
        if (kind === 'pdf') refs.pdf?.setScale?.(pct / 100);
        else refs.epub?.setZoom?.(pct);
      },
      getScaleOrZoom() {
        if (kind === 'pdf')
          return Math.round(
            ((refs.pdf as { getScale?: () => number } | null)?.getScale?.() ?? 1) * 100,
          );
        return (
          (refs.epub as { getZoomPercent?: () => number } | null)?.getZoomPercent?.() ??
          clampZoomPercent(localReaderSettings.epub.fontSize ?? 100)
        );
      },
      getCurrentPage() {
        return 1;
      },
      getTotalForHeader() {
        return 0;
      },
    } as ViewerHandle;
  };

  const getDefaultReaderSettings = (): ReaderSettings => ({
    themeMode: 'paper',
    brightness: 100,
    contrast: 100,
    selectionColor: '#3388ff',
    epub: { fontSize: 100, fontFamily: 'serif' },
    publisherStyles: true,
    lineHeight: 1.8,
    letterSpacing: 0,
    paragraphSpacing: 0.5,
    textAlign: 'left',
    direction: 'ltr',
    hyphenation: true,
    verticalScrolling: false,
    paginated: false,
    pageTurnAnimation: 'none',
    pageTurnSound: false,
    columns: 'one',
    margins: { top: 2.5, bottom: 2.5, left: 2, right: 2 },
    showHeader: true,
    showFooter: true,
    showPageNumbers: true,
    progressIndicator: 'percentage',
  });
  let localReaderSettings = $state<ReaderSettings>(getDefaultReaderSettings());
  let persistTimer: ReturnType<typeof setTimeout> | null = null;
  let pendingPersist: ReaderSettings | null = null;
  let pendingWheelDelta = 0;
  let pendingWheelFrame: number | null = null;

  function handleTextSettingsChange(updated: ReaderSettings): void {
    localReaderSettings = updated;
    deps.onSettingsChange?.(updated);
    pendingPersist = updated;
    if (persistTimer) clearTimeout(persistTimer);
    persistTimer = setTimeout(() => {
      const toSave = pendingPersist;
      persistTimer = null;
      pendingPersist = null;
      if (toSave) void persist(toSave);
    }, 500);
  }

  function syncFromProps(next: ReaderSettings | undefined): void {
    if (next) {
      localReaderSettings = JSON.parse(JSON.stringify(next));
    }
  }

  function adjustZoom(delta: number): void {
    const viewer = resolveViewer();
    const current = viewer.getScaleOrZoom();
    if (getFormatCapabilities(viewer.kind)?.zoomKind === 'scale') {
      // The PDF scale is the viewer's own state: route the step to it and
      // never touch `epub.fontSize`. `setScale` clamps to the PDF interval.
      const next = current + delta;
      if (next === current) return;
      viewer.setScaleOrZoom(next);
      return;
    }
    const next = clampZoomPercent(current + delta);
    if (next === current) return;
    const updated: ReaderSettings = {
      ...localReaderSettings,
      epub: { ...localReaderSettings.epub, fontSize: next },
    };
    handleTextSettingsChange(updated);
    viewer.setScaleOrZoom(next);
  }

  function handleHeaderFontSizeChange(size: number): void {
    const viewer = resolveViewer();
    if (getFormatCapabilities(viewer.kind)?.zoomKind === 'scale') {
      // Fullscreen PDF zoom writes the viewer scale, not `epub.fontSize`.
      viewer.setScaleOrZoom(clampZoomPercent(size));
      return;
    }
    const clamped = clampZoomPercent(size);
    const updated: ReaderSettings = {
      ...localReaderSettings,
      epub: { ...localReaderSettings.epub, fontSize: clamped },
    };
    handleTextSettingsChange(updated);
    viewer.setScaleOrZoom(clamped);
  }

  function handleGlobalWheel(e: WheelEvent): void {
    if (!e.ctrlKey && !e.metaKey) return;
    e.preventDefault();
    pendingWheelDelta += e.deltaY;
    if (pendingWheelFrame !== null) return;
    pendingWheelFrame = requestAnimationFrame(() => {
      pendingWheelFrame = null;
      const delta = pendingWheelDelta > 0 ? -READER_ZOOM_STEP_PERCENT : READER_ZOOM_STEP_PERCENT;
      pendingWheelDelta = 0;
      adjustZoom(delta);
    });
  }

  function handleGlobalKeydown(e: KeyboardEvent): void {
    if (
      (e.ctrlKey || e.metaKey) &&
      (e.key === '=' || e.key === '+' || e.key === '-' || e.key === '_')
    ) {
      if (hasEditableContext(e.target as Element | null)) return;
      e.preventDefault();
      const step =
        e.key === '-' || e.key === '_' ? -READER_ZOOM_STEP_PERCENT : READER_ZOOM_STEP_PERCENT;
      adjustZoom(step);
    }
  }

  /**
   * The zoom the reader is at right now, read through the viewer so the value is
   * the viewer's own state (PDF scale) or the EPUB font size — never a copy.
   *
   * This is what a forwarded in-frame wheel notch steps FROM. Reading
   * `localReaderSettings` instead would be wrong for a PDF, whose scale lives in
   * the viewer, and would be stale inside the same frame a wheel burst lands in.
   */
  function getZoomPercent(): number {
    return resolveViewer().getScaleOrZoom();
  }

  function cleanup(): void {
    if (persistTimer) {
      clearTimeout(persistTimer);
      persistTimer = null;
    }
    if (pendingPersist) {
      const toSave = pendingPersist;
      pendingPersist = null;
      void persist(toSave);
    }
    if (pendingWheelFrame !== null) {
      cancelAnimationFrame(pendingWheelFrame);
      pendingWheelFrame = null;
    }
    pendingWheelDelta = 0;
  }

  return {
    get localReaderSettings() {
      return localReaderSettings;
    },
    set localReaderSettings(v: ReaderSettings) {
      localReaderSettings = v;
    },
    get _persistTimer() {
      return persistTimer;
    },
    get _pendingWheelFrame() {
      return pendingWheelFrame;
    },
    get _pendingWheelDelta() {
      return pendingWheelDelta;
    },
    handleTextSettingsChange,
    syncFromProps,
    adjustZoom,
    getZoomPercent,
    handleHeaderFontSizeChange,
    handleGlobalWheel,
    handleGlobalKeydown,
    cleanup,
  };
}

export type ReaderZoomState = ReturnType<typeof createReaderZoom>;
