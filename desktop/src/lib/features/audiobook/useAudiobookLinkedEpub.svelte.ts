import { invoke } from '$lib/shared/api/invokeWrapper';
import {
  getLinkedEpubForAudiobook,
  linkAudiobookToEpub,
  unlinkAudiobookEpub,
} from '$lib/shared/api/audiobookLinksApi';
import {
  computeLinkedEpubChapterIndex,
  epubChapterHtmlToText,
  rankEpubCandidates,
  type EpubCandidateBook,
  type RankedEpubCandidate,
} from './audiobookEpubLinks';

export type AudiobookEpubLinkPort = {
  getLinkedEpub(audiobookId: string): Promise<string | null>;
  link(audiobookId: string, epubBookId: string): Promise<void>;
  unlink(audiobookId: string): Promise<void>;
  parseEpub(filePath: string, bookId: string): Promise<{ totalChapters: number; toc: string[] }>;
  getChapter(bookId: string, chapterIndex: number): Promise<{ html: string }>;
};

type ParseEpubMeta = {
  totalChapters?: number;
  total_chapters?: number;
  toc?: Array<{ label?: string | null }>;
};

type EpubChapterContent = {
  html?: string;
};

const defaultPort: AudiobookEpubLinkPort = {
  getLinkedEpub: (audiobookId) => getLinkedEpubForAudiobook(audiobookId),
  link: (audiobookId, epubBookId) => linkAudiobookToEpub(audiobookId, epubBookId),
  unlink: (audiobookId) => unlinkAudiobookEpub(audiobookId),
  parseEpub: async (filePath, bookId) => {
    const meta = await invoke<ParseEpubMeta | null | undefined>('parse_epub', {
      filePath,
      bookId,
    });
    const totalChapters = Math.max(
      0,
      Math.floor(Number(meta?.totalChapters ?? meta?.total_chapters ?? 0)),
    );
    const toc = Array.isArray(meta?.toc)
      ? meta.toc.map((entry) => (entry?.label ?? '').trim())
      : [];
    return { totalChapters, toc };
  },
  getChapter: async (bookId, chapterIndex) => {
    const chapter = await invoke<EpubChapterContent | null | undefined>('get_epub_chapter', {
      bookId,
      chapterIndex,
    });
    return { html: typeof chapter?.html === 'string' ? chapter.html : '' };
  },
};

function errorMessage(error: unknown): string {
  if (error instanceof Error && error.message.trim() !== '') return error.message;
  if (typeof error === 'string' && error.trim() !== '') return error;
  return 'Could not load the linked EPUB chapter';
}

export function useAudiobookLinkedEpub(params: {
  getAudiobookId: () => string | null;
  getAudiobookTitle: () => string;
  getCandidateBooks: () => readonly EpubCandidateBook[];
  getTrackIndex: () => number;
  getAudioTrackCount: () => number;
  getPositionMs: () => number;
  getDurationMs: () => number;
  getTotalElapsedMs: () => number;
  getTotalDurationMs: () => number;
  hasCues: () => boolean;
  port?: AudiobookEpubLinkPort;
}): {
  readonly linkedEpub: { id: string; title: string } | null;
  readonly epubCandidates: RankedEpubCandidate[];
  readonly epubChapterText: string | null;
  readonly epubChapterTitle: string | null;
  readonly epubChapterLoading: boolean;
  readonly epubChapterError: string | null;
  linkEpub(epubBookId: string): Promise<void>;
  unlinkEpub(): Promise<void>;
} {
  const port = params.port ?? defaultPort;

  let linkedEpubId = $state<string | null>(null);
  let epubChapterCount = $state(0);
  let epubToc = $state<string[]>([]);
  let epubChapterText = $state<string | null>(null);
  let epubChapterTitle = $state<string | null>(null);
  let epubChapterLoading = $state(false);
  let epubChapterError = $state<string | null>(null);
  let parseToken = 0;
  let chapterToken = 0;

  const epubCandidates = $derived.by(() =>
    rankEpubCandidates(
      params.getCandidateBooks(),
      params.getAudiobookTitle(),
      params.getAudiobookId(),
    ),
  );

  const linkedEpubBook = $derived.by(() => {
    const id = linkedEpubId;
    if (!id) return null;
    const book = params.getCandidateBooks().find((candidate) => candidate.id === id);
    return (
      book ?? {
        id,
        title: id,
        author: null,
        filePath: '',
        format: 'epub',
      }
    );
  });

  const linkedEpub = $derived.by(() => {
    const book = linkedEpubBook;
    return book ? { id: book.id, title: book.title } : null;
  });

  const linkedChapterIndex = $derived.by(() => {
    if (!linkedEpubBook || epubChapterCount <= 0) return 0;
    return computeLinkedEpubChapterIndex({
      audioTrackIndex: params.getTrackIndex(),
      audioTrackCount: params.getAudioTrackCount(),
      positionMs: params.getPositionMs(),
      durationMs: params.getDurationMs(),
      totalElapsedMs: params.getTotalElapsedMs(),
      totalDurationMs: params.getTotalDurationMs(),
      epubChapterCount,
      hasCues: params.hasCues(),
    });
  });

  $effect(() => {
    const audiobookId = params.getAudiobookId();
    if (!audiobookId) {
      linkedEpubId = null;
      return;
    }
    let cancelled = false;
    linkedEpubId = null;
    void port
      .getLinkedEpub(audiobookId)
      .then((linked) => {
        if (!cancelled) linkedEpubId = linked;
      })
      .catch(() => {
        if (!cancelled) linkedEpubId = null;
      });
    return () => {
      cancelled = true;
    };
  });

  $effect(() => {
    const book = linkedEpubBook;
    const filePath = book?.filePath?.trim() ?? '';
    const token = ++parseToken;
    epubChapterCount = 0;
    epubToc = [];
    epubChapterText = null;
    epubChapterTitle = null;
    epubChapterError = null;
    if (!book || filePath === '') {
      epubChapterLoading = false;
      return;
    }
    epubChapterLoading = true;
    void port
      .parseEpub(filePath, book.id)
      .then((meta) => {
        if (token !== parseToken) return;
        epubToc = meta.toc;
        epubChapterCount = Math.max(1, Math.floor(meta.totalChapters));
      })
      .catch((error) => {
        if (token !== parseToken) return;
        epubChapterError = errorMessage(error);
        epubChapterLoading = false;
      });
  });

  $effect(() => {
    const book = linkedEpubBook;
    const count = epubChapterCount;
    const index = linkedChapterIndex;
    const filePath = book?.filePath?.trim() ?? '';
    if (!book || filePath === '' || count <= 0) return;
    const token = ++chapterToken;
    epubChapterLoading = true;
    epubChapterError = null;
    void port
      .getChapter(book.id, index)
      .then((chapter) => {
        if (token !== chapterToken) return;
        const text = epubChapterHtmlToText(chapter.html ?? '');
        epubChapterText = text.trim() === '' ? null : text;
        epubChapterTitle = epubToc[index]?.trim() || null;
      })
      .catch((error) => {
        if (token !== chapterToken) return;
        epubChapterError = errorMessage(error);
        epubChapterText = null;
      })
      .finally(() => {
        if (token === chapterToken) epubChapterLoading = false;
      });
  });

  async function linkEpub(epubBookId: string): Promise<void> {
    const audiobookId = params.getAudiobookId();
    if (!audiobookId) return;
    await port.link(audiobookId, epubBookId);
    linkedEpubId = epubBookId;
  }

  async function unlinkEpub(): Promise<void> {
    const audiobookId = params.getAudiobookId();
    if (!audiobookId) return;
    await port.unlink(audiobookId);
    linkedEpubId = null;
  }

  return {
    get linkedEpub() {
      return linkedEpub;
    },
    get epubCandidates() {
      return epubCandidates;
    },
    get epubChapterText() {
      return epubChapterText;
    },
    get epubChapterTitle() {
      return epubChapterTitle;
    },
    get epubChapterLoading() {
      return epubChapterLoading;
    },
    get epubChapterError() {
      return epubChapterError;
    },
    linkEpub,
    unlinkEpub,
  };
}
