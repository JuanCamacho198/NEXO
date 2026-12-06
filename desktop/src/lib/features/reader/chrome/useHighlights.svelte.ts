import { debugState } from '$lib/shared/debug/debugState.svelte';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';
import { createHighlightReloader } from './highlightReload';
import { createHighlightMutations } from './highlightMutations';
import type {
  HighlightDeleteSnapshot,
  HighlightList,
  HighlightsDeps,
  PersistedHighlight,
  ResolvedHighlightsDeps,
  SelectionData,
} from './highlightTypes';

export type {
  HighlightDeleteSnapshot,
  HighlightsDeps,
  PersistedHighlight,
  SelectionData,
} from './highlightTypes';

export function createHighlights(deps: HighlightsDeps): {
  persistedHighlights: PersistedHighlight[];
  reloadHighlights(): void;
  runReloadHighlights(): Promise<void>;
  handleColorSelect(color: string, data: SelectionData): Promise<void>;
  updateHighlightColor(id: string, color: string): void;
  updateHighlightNote(id: string, note: string | null): void;
  /**
   * `snapshot` is the highlight and its book as they were, for a delete
   * committed after it already left the list (the menu's undo window): the
   * sync payload is built from it, not from the list or the book open now.
   */
  deleteHighlightById(id: string, snapshot?: HighlightDeleteSnapshot): void;
  /** The open book's id, for a caller that has to remember it (undo window). */
  activeBookId(): string | null;
  enqueueHighlightUpdate(id: string, changes: { color?: string; note?: string | null }): void;
  cleanup(): void;
  readonly _timer: ReturnType<typeof setTimeout> | null;
  readonly _inFlight: boolean;
  readonly _queued: boolean;
} {
  const resolved: ResolvedHighlightsDeps = {
    getBook: deps.getBook,
    spine: deps.spine,
    outbox: deps.outbox,
    viewerPort: deps.viewerPort ?? new TauriViewerAdapter(),
    getUserId: deps.getUserId ?? ((): string | null => authState.userId),
    getDbg: deps.getDebugState ?? ((): typeof debugState | null => debugState),
  };

  let persistedHighlights = $state<PersistedHighlight[]>([]);
  const list: HighlightList = {
    get value() {
      return persistedHighlights;
    },
    set value(v: PersistedHighlight[]) {
      persistedHighlights = v;
    },
  };

  const reloader = createHighlightReloader(resolved, list);
  const mutations = createHighlightMutations(resolved, list);

  return {
    get persistedHighlights() {
      return persistedHighlights;
    },
    set persistedHighlights(v: PersistedHighlight[]) {
      persistedHighlights = v;
    },
    reloadHighlights: reloader.reloadHighlights,
    runReloadHighlights: reloader.runReloadHighlights,
    handleColorSelect: mutations.handleColorSelect,
    updateHighlightColor: mutations.updateHighlightColor,
    updateHighlightNote: mutations.updateHighlightNote,
    deleteHighlightById: mutations.deleteHighlightById,
    activeBookId: mutations.activeBookId,
    enqueueHighlightUpdate: mutations.enqueueHighlightUpdate,
    cleanup: reloader.cleanup,
    get _timer() {
      return reloader.timer;
    },
    get _inFlight() {
      return reloader.inFlight;
    },
    get _queued() {
      return reloader.queued;
    },
  };
}

export type HighlightsState = ReturnType<typeof createHighlights>;
