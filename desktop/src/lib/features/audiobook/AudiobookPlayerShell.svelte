<script lang="ts">
  import { tick, untrack } from 'svelte';
  import Bookmark from 'lucide-svelte/icons/bookmark';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import type { ReaderBook } from '$lib/shared/types';
  import type { AudioPosition } from '$lib/shared/sync/audiobookProgress';
  import { createBookmarksState } from '$lib/features/reader/chrome/bookmarksState.svelte';
  import {
    audiobookPlayerStore,
    type AudiobookPlaybackRate,
    type AudiobookPlayerStore,
    type SleepTimerMode,
  } from './audiobookPlayerStore.svelte';
  import AudiobookCompanionPanel from './AudiobookCompanionPanel.svelte';
  import AudiobookFullscreenBar from './AudiobookFullscreenBar.svelte';
  import AudiobookPlayerStage from './AudiobookPlayerStage.svelte';
  import AudiobookPlayerTopBar from './AudiobookPlayerTopBar.svelte';
  import {
    DEFAULT_AUDIOBOOK_ACCENT,
    extractAccentFromCover,
    type AudiobookAccent,
  } from './audiobookAccent';
  import {
    useAudiobookBookmarks,
    type AudiobookBookmarksState,
  } from './useAudiobookBookmarks.svelte';
  import { useAudiobookKeyboardShortcuts } from './useAudiobookKeyboardShortcuts.svelte';
  import {
    useAudiobookTranscript,
    type AudiobookTranscriptPort,
  } from './useAudiobookTranscript.svelte';
  import { audiobookTranscriptionStore } from './audiobookTranscriptionStore.svelte';
  import {
    engineHasBuiltInRuntime,
    formatTranscriptionModelSize,
    normalizeTranscriptionLanguage,
  } from './audiobookTranscription';
  import type { AudiobookTranscriptSyncPort } from './audiobookTranscriptSync';
  import type { AudiobookTranscriptionManagerPort } from './audiobookTranscriptionStore.svelte';
  import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
  import { useAudiobookLinkedEpub } from './useAudiobookLinkedEpub.svelte';
  import { useAudiobookHighlights } from './useAudiobookHighlights.svelte';
  import { createAudiobookLookupHandlers } from './audiobookLookup';
  import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
  import { TauriViewerAdapter } from '$lib/shared/ports/adapters/tauri/TauriViewerAdapter';
  import { TauriTranslationAdapter } from '$lib/shared/ports/adapters/tauri/TauriTranslationAdapter';
  import { TauriDictionaryLookupAdapter } from '$lib/shared/ports/adapters/tauri/TauriDictionaryLookupAdapter';
  import type { ViewerPort } from '$lib/shared/ports/ViewerPort';
  import type { TranslationPort } from '$lib/shared/ports/TranslationPort';
  import type { DictionaryLookupPort } from '$lib/shared/ports/DictionaryLookupPort';
  import type {
    DictionaryActions,
    DictionaryCaptureFeedback,
  } from '$lib/shared/dictionary/captureFromSelection';
  import { normalizeDictionaryKey } from '$lib/shared/dictionary/dictionaryKey';
  import { dictionaryState } from '$lib/shared/stores/DictionaryState.svelte';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;
  type PlayerLayout = 'audio' | 'split' | 'fullscreen';
  type CompanionTab = 'chapters' | 'text';
  type AudiobookBook = ReaderBook & {
    narrator?: string | null;
    narrators?: string[] | null;
    language?: string | null;
  };

  let {
    book,
    t,
    onBack,
    player = audiobookPlayerStore,
    bookmarks = createBookmarksState(),
    transcriptPort = undefined,
    transcriptSyncPort = undefined,
    transcriptionPort = undefined,
    onOpenTranscriptionSettings = undefined,
    onOpenReader = undefined,
    initialPosition = null,
    viewerPort: viewerPortProp = undefined,
    outboxDao: outboxDaoProp = undefined,
    translationPort: translationPortProp = undefined,
    dictionaryLookupPort: dictionaryLookupPortProp = undefined,
    dictionaryActions: dictionaryActionsProp = undefined,
  }: {
    book: AudiobookBook | null;
    t: Translate;
    onBack: () => void;
    player?: AudiobookPlayerStore;
    bookmarks?: AudiobookBookmarksState;
    transcriptPort?: AudiobookTranscriptPort;
    transcriptSyncPort?: AudiobookTranscriptSyncPort | null;
    transcriptionPort?: Pick<AudiobookTranscriptionManagerPort, 'transcribeChapter'>;
    onOpenTranscriptionSettings?: () => void;
    onOpenReader?: (epubBookId: string) => void;
    initialPosition?: AudioPosition | null;
    viewerPort?: ViewerPort;
    outboxDao?: SyncOutboxDao;
    translationPort?: TranslationPort;
    dictionaryLookupPort?: DictionaryLookupPort;
    dictionaryActions?: DictionaryActions;
  } = $props();

  let layoutMode = $state<PlayerLayout>('audio');
  let layoutBeforeFullscreen = $state<'audio' | 'split'>('audio');
  let companionTab = $state<CompanionTab>('chapters');
  let accent = $state<AudiobookAccent>(DEFAULT_AUDIOBOOK_ACCENT);
  let backdropError = $state(false);
  let companionWrap: HTMLDivElement | undefined = $state();
  let bookmarkNoteDraft = $state('');

  const bookId = $derived(book?.id ?? null);
  const currentTrack = $derived(player.currentTrack);
  const currentChapterTitle = $derived(currentTrack?.title ?? '');
  const isLoaded = $derived(bookId !== null && player.bookId === bookId);
  const loading = $derived(
    bookId !== null && (player.isLoading || (!isLoaded && player.error === null)),
  );
  const errorMessage = $derived(
    player.error === 'empty'
      ? t('audiobook.player.empty')
      : player.error
        ? t('audiobook.player.error')
        : null,
  );
  const narratorLabel = $derived.by((): string => {
    if (!book) return '';
    const narrators = (book.narrators ?? []).map((name) => name.trim()).filter(Boolean);
    const narrator = narrators.length > 0 ? narrators.join(', ') : (book.narrator ?? '').trim();
    return narrator ? t('audiobook.player.narratedBy', { narrator }) : '';
  });

  const bookmarkUi = useAudiobookBookmarks({
    getBookId: () => bookId,
    getPlayer: () => player,
    getBookmarks: () => bookmarks,
    getT: () => t,
  });

  const transcript = useAudiobookTranscript({
    getBook: () => {
      if (!book) return null;
      const bookPath = (book.filePath ?? '').trim();
      const firstLocalTrack = player.tracks.find((track) => track.localPath.trim() !== '');
      const resolvedPath =
        bookPath.startsWith('audiobooks/') && firstLocalTrack
          ? firstLocalTrack.localPath
          : bookPath;
      return { id: book.id, filePath: resolvedPath };
    },
    getPlayer: () => player,
    getPort: () => transcriptPort,
    getSync: () => transcriptSyncPort,
    getTranscription: () => transcriptionPort,
  });

  const activeTranscriptionModel = $derived(audiobookTranscriptionStore.activeModel);
  const activeModelDownloading = $derived(
    audiobookTranscriptionStore.progress[activeTranscriptionModel.id]?.phase === 'progress',
  );

  const linkedEpub = useAudiobookLinkedEpub({
    getAudiobookId: () => bookId,
    getAudiobookTitle: () => book?.title ?? '',
    getCandidateBooks: () => libraryState.books,
    getTrackIndex: () => player.currentTrackIndex,
    getAudioTrackCount: () => player.tracks.length,
    getPositionMs: () => player.positionMs,
    getDurationMs: () => player.durationMs,
    getTotalElapsedMs: () => player.totalElapsedMs,
    getTotalDurationMs: () => player.totalDurationMs,
    hasCues: () => transcript.cues.length > 0,
  });

  // svelte-ignore state_referenced_locally
  const viewerPort = viewerPortProp ?? new TauriViewerAdapter();
  // svelte-ignore state_referenced_locally
  const outboxDao = outboxDaoProp ?? new SyncOutboxDao();
  // svelte-ignore state_referenced_locally
  const translationPort = translationPortProp ?? new TauriTranslationAdapter();
  // svelte-ignore state_referenced_locally
  const dictionaryLookupPort = dictionaryLookupPortProp ?? new TauriDictionaryLookupAdapter();
  // svelte-ignore state_referenced_locally
  const dictionaryActions = dictionaryActionsProp ?? dictionaryState;

  const audiobookHighlights = useAudiobookHighlights({
    getBookId: () => bookId,
    viewerPort,
    outbox: outboxDao,
  });

  const lookupHandlers = createAudiobookLookupHandlers({
    getBook: () => book,
    translationPort,
    dictionaryLookupPort,
  });

  $effect(() => {
    void audiobookTranscriptionStore.loadModels();
    void audiobookTranscriptionStore.loadRuntimeStatus();
  });

  function handleGenerateTranscript(): void {
    const model = audiobookTranscriptionStore.activeModel;
    const language = normalizeTranscriptionLanguage(book?.language, model.languages);
    void (async () => {
      const ready = await audiobookTranscriptionStore.ensureTranscriptionReady(model.id);
      if (!ready) return;
      await transcript.generateTranscript(model.id, language);
    })();
  }

  function handleTranscribeWholeBook(): void {
    const targetBook = book;
    if (!targetBook || player.tracks.length === 0) return;
    const model = audiobookTranscriptionStore.activeModel;
    const language = normalizeTranscriptionLanguage(targetBook.language, model.languages);
    const trackIndices = player.tracks.map((track) => track.trackIndex);
    void (async () => {
      const ready = await audiobookTranscriptionStore.ensureTranscriptionReady(model.id);
      if (!ready) return;
      await audiobookTranscriptionStore.transcribeWholeBook(
        targetBook.id,
        trackIndices,
        model.id,
        language,
        {
          hasTranscript: (trackIndex) => transcript.hasTranscriptForTrack(trackIndex),
          onChapterTranscribed: (trackIndex, vtt) =>
            transcript.saveGeneratedTranscript(trackIndex, vtt, model.id, language),
        },
      );
    })();
  }

  async function handleAddToDictionary(text: string): Promise<DictionaryCaptureFeedback> {
    const trimmed = text.trim();
    const target = book;
    if (!trimmed || !target) return 'no-match';
    const normalized = normalizeDictionaryKey(trimmed);
    const existing = dictionaryActions.words.find(
      (word) => normalizeDictionaryKey(word.word ?? '') === normalized,
    );
    const evidence = {
      quote: trimmed,
      sourceBookId: target.id,
      sourceBookTitle: target.title ?? null,
      sourceBookAuthor: target.author ?? null,
      sourceChapter: currentChapterTitle || null,
      sourceLocator: null,
    };
    if (existing) {
      if (existing.sourceBookId === target.id && existing.quote === trimmed) {
        return 'already-in-dictionary';
      }
      try {
        await dictionaryActions.capture(existing.id, evidence);
        return 'evidence-updated';
      } catch {
        return 'error';
      }
    }
    try {
      await dictionaryActions.add(trimmed, { evidence });
      return 'created';
    } catch {
      return 'error';
    }
  }

  $effect(() => {
    const target = book;
    if (!target) return;
    const start = initialPosition;
    untrack(() => {
      if (player.bookId !== target.id) {
        void (async () => {
          await player.openAndPlay(target.id, {
            id: target.id,
            title: target.title,
            author: target.author,
            coverPath: target.coverPath ?? null,
          });
          if (start && player.bookId === target.id) {
            player.seekTo(start.trackIndex, start.positionMs);
          }
        })();
      } else if (start) {
        player.seekTo(start.trackIndex, start.positionMs);
      }
    });
  });

  useAudiobookKeyboardShortcuts(() => player);

  $effect(() => {
    const src = player.coverUrl;
    backdropError = false;
    accent = DEFAULT_AUDIOBOOK_ACCENT;
    if (!src) return;
    let cancelled = false;
    void extractAccentFromCover(src)
      .then((next) => {
        if (!cancelled && next) accent = next;
      })
      .catch(() => {});
    return () => {
      cancelled = true;
    };
  });

  function selectLayout(next: PlayerLayout): void {
    if (next === 'fullscreen' && layoutMode !== 'fullscreen') {
      layoutBeforeFullscreen = layoutMode;
    }
    layoutMode = next;
  }

  function exitFullscreen(): void {
    layoutMode = layoutBeforeFullscreen;
  }

  function openChapters(): void {
    companionTab = 'chapters';
    if (layoutMode === 'audio') layoutMode = 'split';
    void tick().then(() => {
      const target =
        companionWrap?.querySelector<HTMLElement>(
          '[data-testid="audiobook-player-chapters"] button[aria-current="true"]',
        ) ??
        companionWrap?.querySelector<HTMLElement>(
          '[data-testid="audiobook-player-chapters"] button',
        );
      target?.focus();
    });
  }

  function handleSelectBookmark(position: AudioPosition): void {
    player.seekTo(position.trackIndex, position.positionMs);
  }

  function handleSelectChapter(index: number): void {
    player.seekTo(index, 0);
  }

  function handleSetSleepTimer(mode: SleepTimerMode, minutes?: number): void {
    player.setSleepTimer(mode, minutes);
  }

  function handleSetPlaybackRate(rate: AudiobookPlaybackRate): void {
    player.setPlaybackRate(rate);
  }
</script>

{#snippet stage(targetBook: AudiobookBook, compact: boolean)}
  <AudiobookPlayerStage
    book={targetBook}
    {t}
    {player}
    {isLoaded}
    {loading}
    {errorMessage}
    {currentChapterTitle}
    {narratorLabel}
    {compact}
    chapterBookmarkCount={bookmarkUi.chapterBookmarkCount}
    bookmarkJustSaved={bookmarkUi.bookmarkJustSaved}
    onOpenChapters={openChapters}
    onSetSleepTimer={handleSetSleepTimer}
    onSetPlaybackRate={handleSetPlaybackRate}
    onAddBookmark={() => void bookmarkUi.addBookmark()}
    onDownloadOffline={() => void player.downloadMissingTracks()}
    onRemoveOfflineAudio={() => void player.removeOfflineAudio()}
  />
{/snippet}

{#snippet companion(fullscreen: boolean)}
  <div
    bind:this={companionWrap}
    class="min-h-0 {fullscreen ? 'flex-1' : 'lg:h-[calc(100dvh-12rem)]'} lg:min-h-0"
  >
    <AudiobookCompanionPanel
      {t}
      tracks={player.tracks}
      currentTrackIndex={player.currentTrackIndex}
      {loading}
      bookmarks={bookmarkUi.audioBookmarks}
      bookmarksLoading={bookmarks.bookmarksLoading}
      activeTab={companionTab}
      onTabChange={(tab) => (companionTab = tab)}
      onSelectChapter={handleSelectChapter}
      downloadingChapterIndices={player.downloadingChapterIndices}
      onDownloadChapter={(trackIndex) => void player.downloadChapter(trackIndex)}
      onDeleteChapterDownload={(trackIndex) => void player.deleteChapterDownload(trackIndex)}
      onSelectBookmark={handleSelectBookmark}
      onDeleteBookmark={bookmarkUi.removeBookmark}
      cues={transcript.cues}
      positionMs={player.positionMs}
      description={book?.description ?? null}
      transcriptSource={transcript.transcriptSource}
      transcriptError={transcript.transcriptError}
      isGeneratingTranscript={transcript.isGenerating}
      isCancellingTranscript={transcript.isCancelling}
      transcriptionError={transcript.generationError}
      {currentChapterTitle}
      activeTranscriptionModelLabel={`${activeTranscriptionModel.label} · ${formatTranscriptionModelSize(activeTranscriptionModel.approxSizeBytes)}`}
      activeTranscriptionModelId={activeTranscriptionModel.id}
      transcriptionModels={audiobookTranscriptionStore.models}
      onSelectTranscriptionModel={(modelId) => audiobookTranscriptionStore.setActiveModel(modelId)}
      activeTranscriptionModelInstalled={activeTranscriptionModel.installed}
      runtimeReady={audiobookTranscriptionStore.runtimeReady}
      isDownloadingRuntime={!engineHasBuiltInRuntime(activeTranscriptionModel.engine) &&
        audiobookTranscriptionStore.isDownloadingRuntime}
      runtimePercent={audiobookTranscriptionStore.runtimePercent}
      isDownloadingModel={activeModelDownloading}
      batchProgress={audiobookTranscriptionStore.batchProgress?.bookId === bookId
        ? audiobookTranscriptionStore.batchProgress
        : null}
      linkedEpub={linkedEpub.linkedEpub}
      epubCandidates={linkedEpub.epubCandidates}
      epubChapterText={linkedEpub.epubChapterText}
      epubChapterTitle={linkedEpub.epubChapterTitle}
      epubChapterLoading={linkedEpub.epubChapterLoading}
      epubChapterError={linkedEpub.epubChapterError}
      highlights={audiobookHighlights.audioHighlights}
      isPlaying={player.isPlaying}
      onSeekCue={(startMs) => player.seekTo(player.currentTrackIndex, startMs)}
      onPlayPhrase={(startMs) => {
        player.seekTo(player.currentTrackIndex, startMs);
        void player.playPlayback();
      }}
      onPausePlayback={() => player.pausePlayback()}
      onResumePlayback={() => void player.playPlayback()}
      onCreateHighlight={async (input) => {
        await audiobookHighlights.createHighlight(input);
      }}
      onUpdateHighlight={(id, patch) => audiobookHighlights.updateHighlight(id, patch)}
      onDeleteHighlight={(id) => audiobookHighlights.deleteHighlight(id)}
      onTranslate={(text) => lookupHandlers.translate(text)}
      onDefine={(text) => lookupHandlers.define(text)}
      onChangeLanguages={(next) => lookupHandlers.changeLanguages(next)}
      onAddToDictionary={handleAddToDictionary}
      onTranscriptFile={(file) => void transcript.loadTranscriptFile(file)}
      onGenerateTranscript={handleGenerateTranscript}
      onCancelTranscript={() => void transcript.cancelGeneration()}
      onTranscribeWholeBook={player.tracks.length > 0 ? handleTranscribeWholeBook : undefined}
      onCancelBatchTranscription={() => audiobookTranscriptionStore.cancelBatchTranscription()}
      onRequestTranscriptionSettings={onOpenTranscriptionSettings}
      onLinkEpub={(epubBookId) => void linkedEpub.linkEpub(epubBookId)}
      onUnlinkEpub={() => void linkedEpub.unlinkEpub()}
      onSwitchToReading={linkedEpub.linkedEpub && onOpenReader
        ? () => onOpenReader(linkedEpub.linkedEpub!.id)
        : undefined}
      {fullscreen}
    />
  </div>
{/snippet}

<section
  aria-labelledby="audiobook-player-heading"
  data-testid="audiobook-player-shell"
  data-layout={layoutMode}
  class="relative isolate mx-auto flex min-h-[calc(100dvh-4rem)] w-full max-w-6xl flex-col rounded-(--radius-2xl) border border-(--audiobook-glass-border) bg-(--color-background) text-(--color-primary)"
  style={`--audiobook-accent: ${accent.accent}; --audiobook-accent-ink: ${accent.ink}; --audiobook-accent-glow: ${accent.glow}; box-shadow: var(--shadow-hero);`}
>
  <div
    aria-hidden="true"
    class="pointer-events-none absolute inset-0 -z-10 overflow-hidden rounded-(--radius-2xl)"
  >
    {#if player.coverUrl && !backdropError}
      <img
        src={player.coverUrl}
        alt=""
        data-testid="audiobook-player-backdrop"
        onerror={() => (backdropError = true)}
        class="absolute inset-0 h-full w-full object-cover"
        style="transform: scale(1.25); filter: blur(56px) saturate(1.35);"
      />
    {:else}
      <div
        data-testid="audiobook-player-backdrop-fallback"
        class="absolute inset-0"
        style="background: var(--audiobook-fallback);"
      ></div>
    {/if}
    <div class="absolute inset-0" style="background: var(--audiobook-scrim);"></div>
  </div>

  <AudiobookPlayerTopBar {t} {onBack} {layoutMode} onSelectLayout={selectLayout} />

  {#if book === null}
    <div class="flex flex-1 items-center justify-center p-7">
      <p
        role="status"
        class="rounded-2xl border border-(--audiobook-glass-border) bg-(--audiobook-glass) px-5 py-4 text-sm text-(--color-text-muted) backdrop-blur-xl"
      >
        {t('audiobook.player.notFound')}
      </p>
    </div>
  {:else if layoutMode === 'audio'}
    <div class="flex flex-1 flex-col items-center justify-center px-5 py-6 sm:px-8 sm:py-8">
      <div class="w-full max-w-xl">{@render stage(book, false)}</div>
    </div>
  {:else if layoutMode === 'split'}
    <div
      class="grid min-h-0 flex-1 gap-5 px-4 pb-5 sm:px-6 sm:pb-6 lg:grid-cols-[minmax(0,0.95fr)_minmax(0,1.05fr)]"
    >
      <div class="flex flex-col items-center justify-center py-4">
        <div class="w-full max-w-lg">{@render stage(book, true)}</div>
      </div>
      {@render companion(false)}
    </div>
  {:else}
    <div class="relative flex min-h-0 flex-1 flex-col px-4 pb-4 sm:px-6 sm:pb-6">
      {@render companion(true)}
      {#if isLoaded}
        <AudiobookFullscreenBar
          {t}
          {player}
          chapterTitle={currentChapterTitle}
          bookTitle={book.title}
          onExit={exitFullscreen}
        />
      {/if}
    </div>
  {/if}

  {#if bookmarkUi.bookmarkToast}
    <div
      role="status"
      data-testid="audiobook-player-bookmark-toast"
      class="pointer-events-auto absolute bottom-5 left-1/2 z-50 flex max-w-[calc(100%-2rem)] -translate-x-1/2 flex-wrap items-center gap-2 rounded-2xl border border-white/10 bg-(--color-surface-overlay) px-3.5 py-2 text-xs font-medium text-(--color-primary) shadow-2xl backdrop-blur-xl"
    >
      <Bookmark
        size={14}
        strokeWidth={2}
        class="shrink-0 text-(--audiobook-accent)"
        aria-hidden="true"
      />
      {#if bookmarkUi.noteEditorOpen}
        <form
          class="flex items-center gap-1.5"
          onsubmit={(event) => {
            event.preventDefault();
            const text = bookmarkNoteDraft;
            bookmarkNoteDraft = '';
            void bookmarkUi.saveBookmarkNote(text);
          }}
        >
          <input
            type="text"
            bind:value={bookmarkNoteDraft}
            placeholder={t('audiobook.player.bookmarkNotePlaceholder')}
            data-testid="audiobook-player-bookmark-note-input"
            class="w-44 rounded-lg border border-white/15 bg-white/8 px-2.5 py-1 text-xs text-(--color-primary) placeholder:text-(--color-text-muted) focus:border-(--audiobook-accent) focus:outline-none"
          />
          <button
            type="submit"
            data-testid="audiobook-player-bookmark-note-save"
            class="cursor-pointer rounded-lg bg-(--audiobook-accent) px-2.5 py-1 text-xs font-semibold text-(--audiobook-accent-ink) transition-opacity hover:opacity-90 focus-visible:outline-none"
          >
            {t('audiobook.player.bookmarkNoteSave')}
          </button>
        </form>
      {:else}
        <span>{bookmarkUi.bookmarkToast}</span>
        {#if bookmarkUi.lastSavedBookmark}
          <span class="h-3 w-px bg-white/15" aria-hidden="true"></span>
          <button
            type="button"
            data-testid="audiobook-player-bookmark-add-note"
            onclick={() => {
              bookmarkNoteDraft = '';
              bookmarkUi.openNoteEditor();
            }}
            class="cursor-pointer rounded-full px-2 py-0.5 text-xs font-semibold text-(--audiobook-accent) transition-colors hover:bg-white/10 focus-visible:outline-none"
          >
            {t('audiobook.player.bookmarkAddNote')}
          </button>
          <button
            type="button"
            data-testid="audiobook-player-bookmark-undo"
            onclick={() => bookmarkUi.undoLastBookmark()}
            class="cursor-pointer rounded-full px-2 py-0.5 text-xs font-medium text-(--color-secondary) transition-colors hover:bg-white/10 hover:text-(--color-primary) focus-visible:outline-none"
          >
            {t('audiobook.player.bookmarkUndo')}
          </button>
        {/if}
      {/if}
    </div>
  {/if}
</section>
