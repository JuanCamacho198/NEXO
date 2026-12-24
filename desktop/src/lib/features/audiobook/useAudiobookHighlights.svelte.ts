import { untrack } from 'svelte';
import { authState } from '$lib/shared/stores/AuthState.svelte';
import { correctedNowIso } from '$lib/shared/stores/clockOffset.svelte';
import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';
import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
import type { HighlightDto } from '$lib/shared/types';
import {
  decodeAudiobookHighlightRange,
  encodeAudiobookHighlightRange,
  type AudiobookHighlightRange,
} from './audiobookHighlightRange';

export type AudiobookHighlightView = {
  id: string;
  bookId: string;
  text: string;
  color: string;
  note: string | null;
  cfi: string;
  range: AudiobookHighlightRange;
};

export type AudiobookHighlightCreateInput = {
  text: string;
  color: string;
  note?: string | null;
  range: AudiobookHighlightRange;
};

export type AudiobookHighlightPatch = {
  color?: string;
  note?: string | null;
};

type AudiobookHighlightPort = Pick<
  ViewerPort,
  'listHighlights' | 'saveHighlight' | 'updateHighlight' | 'deleteHighlight'
>;

function toView(dto: HighlightDto): AudiobookHighlightView | null {
  const range = decodeAudiobookHighlightRange(dto.cfi);
  if (!range) return null;
  return {
    id: dto.id,
    bookId: dto.bookId,
    text: dto.text,
    color: dto.color,
    note: dto.note ?? null,
    cfi: dto.cfi ?? encodeAudiobookHighlightRange(range),
    range,
  };
}

export function useAudiobookHighlights(params: {
  getBookId: () => string | null;
  viewerPort?: AudiobookHighlightPort;
  outbox?: Pick<SyncOutboxDao, 'add'>;
  getUserId?: () => string | null;
}): {
  readonly audioHighlights: AudiobookHighlightView[];
  readonly isLoading: boolean;
  reload(): Promise<void>;
  createHighlight(input: AudiobookHighlightCreateInput): Promise<AudiobookHighlightView | null>;
  updateHighlight(id: string, patch: AudiobookHighlightPatch): Promise<void>;
  deleteHighlight(id: string): Promise<void>;
} {
  const viewerPort: AudiobookHighlightPort = params.viewerPort ?? new TauriViewerAdapter();
  const outbox: Pick<SyncOutboxDao, 'add'> = params.outbox ?? new SyncOutboxDao();
  const getUserId = params.getUserId ?? ((): string | null => authState.userId);
  let raw = $state<HighlightDto[]>([]);
  let isLoading = $state(false);
  let loadToken = 0;

  const audioHighlights = $derived(
    raw.map((dto) => toView(dto)).filter((view): view is AudiobookHighlightView => view !== null),
  );

  function notifyChanged(bookId: string): void {
    if (typeof window !== 'undefined') {
      window.dispatchEvent(new CustomEvent('highlights:changed', { detail: { bookId } }));
    }
  }

  function enqueueUpsert(dto: HighlightDto): void {
    const userId = getUserId();
    if (!userId) return;
    void outbox
      .add(
        'HIGHLIGHT',
        dto.id,
        'UPSERT',
        JSON.stringify({
          userId,
          bookId: dto.bookId,
          cfiRange: dto.cfi ?? '',
          textContent: dto.text,
          color: dto.color,
          note: dto.note ?? null,
          page: dto.pageNumber,
          rectJson: null,
          updatedAt: correctedNowIso(),
        }),
      )
      .catch(() => {});
  }

  async function reload(): Promise<void> {
    const bookId = params.getBookId();
    if (!bookId) {
      raw = [];
      return;
    }
    const token = ++loadToken;
    isLoading = true;
    try {
      const rows = await viewerPort.listHighlights(bookId);
      if (token !== loadToken) return;
      raw = rows.filter((row) => row.bookId === bookId);
    } catch {
      if (token === loadToken) raw = [];
    } finally {
      if (token === loadToken) isLoading = false;
    }
  }

  $effect(() => {
    const bookId = params.getBookId();
    if (!bookId) {
      raw = [];
      return;
    }
    untrack(() => {
      void reload();
    });
  });

  async function createHighlight(
    input: AudiobookHighlightCreateInput,
  ): Promise<AudiobookHighlightView | null> {
    const bookId = params.getBookId();
    if (!bookId) return null;
    const cfi = encodeAudiobookHighlightRange(input.range);
    const id = crypto.randomUUID();
    const note = input.note ?? null;
    await viewerPort.saveHighlight({
      id,
      bookId,
      text: input.text,
      color: input.color,
      pageNumber: 0,
      page: 0,
      rectLeft: 0,
      rectRight: 0,
      rectTop: 0,
      rectBottom: 0,
      cfi,
      note,
      rectJson: null,
    });
    const now = correctedNowIso();
    const dto: HighlightDto = {
      id,
      bookId,
      text: input.text,
      color: input.color,
      pageNumber: 0,
      note,
      createdAt: now,
      updatedAt: now,
      cfi,
      rectJson: null,
    };
    raw = [...raw, dto];
    enqueueUpsert(dto);
    notifyChanged(bookId);
    return toView(dto);
  }

  async function updateHighlight(id: string, patch: AudiobookHighlightPatch): Promise<void> {
    const existing = raw.find((row) => row.id === id);
    if (!existing) return;
    const updated = await viewerPort.updateHighlight({
      id,
      ...(patch.color !== undefined ? { color: patch.color } : {}),
      ...(patch.note !== undefined ? { note: patch.note ?? undefined } : {}),
    });
    const next: HighlightDto = {
      ...existing,
      color: patch.color ?? updated.color ?? existing.color,
      note: patch.note !== undefined ? patch.note : (updated.note ?? existing.note ?? null),
      updatedAt: updated.updatedAt ?? correctedNowIso(),
    };
    raw = raw.map((row) => (row.id === id ? next : row));
    enqueueUpsert(next);
    notifyChanged(existing.bookId);
  }

  async function deleteHighlight(id: string): Promise<void> {
    const existing = raw.find((row) => row.id === id);
    if (!existing) return;
    await viewerPort.deleteHighlight(id);
    raw = raw.filter((row) => row.id !== id);
    const userId = getUserId();
    if (userId) {
      const updatedAt = correctedNowIso();
      void outbox
        .add(
          'HIGHLIGHT',
          id,
          'DELETE',
          JSON.stringify({
            userId,
            bookId: existing.bookId,
            cfiRange: existing.cfi ?? '',
            textContent: existing.text,
            color: existing.color,
            page: existing.pageNumber,
            deletedAt: updatedAt,
            updatedAt,
          }),
        )
        .catch(() => {});
    }
    notifyChanged(existing.bookId);
  }

  return {
    get audioHighlights() {
      return audioHighlights;
    },
    get isLoading() {
      return isLoading;
    },
    reload,
    createHighlight,
    updateHighlight,
    deleteHighlight,
  };
}
