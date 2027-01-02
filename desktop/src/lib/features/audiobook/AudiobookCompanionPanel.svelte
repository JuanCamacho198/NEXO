<script lang="ts">
  import Bookmark from 'lucide-svelte/icons/bookmark';
  import Download from 'lucide-svelte/icons/download';
  import Headphones from 'lucide-svelte/icons/headphones';
  import ListMusic from 'lucide-svelte/icons/list-music';
  import Loader2 from 'lucide-svelte/icons/loader-2';
  import Trash2 from 'lucide-svelte/icons/trash-2';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import { formatTrackDuration } from '$lib/shared/books/audiobookFormat';
  import { parseAudioPosition, type AudioPosition } from '$lib/shared/sync/audiobookProgress';
  import type { BookmarkItem } from '$lib/features/reader/chrome/bookmarksState.svelte';
  import type { AudiobookTrackItem } from './audiobookPlayerStore.svelte';
  import type { AudiobookCue } from './audiobookCueParser';
  import AudiobookReadAlong from './AudiobookReadAlong.svelte';
  import type { BatchTranscriptionProgress } from './audiobookTranscriptionStore.svelte';
  import type { TranscriptionModelInfo } from '$lib/shared/types';
  import type { DictionaryCaptureFeedback } from '$lib/shared/dictionary/captureFromSelection';
  import type { DefinitionResult } from '$lib/shared/ports/DictionaryLookupPort';
  import type { TranslationOutcome } from '$lib/shared/ports/TranslationPort';
  import type {
    AudiobookHighlightCreateInput,
    AudiobookHighlightPatch,
    AudiobookHighlightView,
  } from './useAudiobookHighlights.svelte';
  import type { AudiobookLookupLanguageChange } from './audiobookLookup';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;
  type CompanionTab = 'chapters' | 'text';

  let {
    t,
    tracks,
    currentTrackIndex,
    loading,
    bookmarks,
    bookmarksLoading,
    activeTab,
    onTabChange,
    onSelectChapter,
    downloadingChapterIndices = [],
    onDownloadChapter = undefined,
    onDeleteChapterDownload = undefined,
    onSelectBookmark,
    onDeleteBookmark,
    cues,
    positionMs,
    description,
    transcriptSource,
    transcriptError,
    isGeneratingTranscript = false,
    isCancellingTranscript = false,
    transcriptionError = null,
    currentChapterTitle = '',
    activeTranscriptionModelLabel = null,
    activeTranscriptionModelId = null,
    transcriptionModels = [],
    onSelectTranscriptionModel = undefined,
    activeTranscriptionModelInstalled = false,
    runtimeReady = false,
    isDownloadingRuntime = false,
    runtimePercent = 0,
    isDownloadingModel = false,
    batchProgress = null,
    linkedEpub = null,
    epubCandidates = [],
    epubChapterText = null,
    epubChapterTitle = null,
    epubChapterLoading = false,
    epubChapterError = null,
    onSeekCue,
    onTranscriptFile,
    onGenerateTranscript = () => {},
    onCancelTranscript = undefined,
    onTranscribeWholeBook = undefined,
    onCancelBatchTranscription = undefined,
    onRequestTranscriptionSettings = undefined,
    onLinkEpub = undefined,
    onUnlinkEpub = undefined,
    onSwitchToReading = undefined,
    highlights = [],
    isPlaying = false,
    onPlayPhrase = undefined,
    onPausePlayback = undefined,
    onResumePlayback = undefined,
    onCreateHighlight = undefined,
    onUpdateHighlight = undefined,
    onDeleteHighlight = undefined,
    onTranslate = undefined,
    onDefine = undefined,
    onChangeLanguages = undefined,
    onAddToDictionary = undefined,
    fullscreen = false,
  }: {
    t: Translate;
    tracks: AudiobookTrackItem[];
    currentTrackIndex: number;
    loading: boolean;
    bookmarks: BookmarkItem[];
    bookmarksLoading: boolean;
    activeTab: CompanionTab;
    onTabChange: (tab: CompanionTab) => void;
    onSelectChapter: (index: number) => void;
    downloadingChapterIndices?: ReadonlyArray<number>;
    onDownloadChapter?: (trackIndex: number) => void;
    onDeleteChapterDownload?: (trackIndex: number) => void;
    onSelectBookmark: (position: AudioPosition) => void;
    onDeleteBookmark: (id: string) => void;
    cues: AudiobookCue[];
    positionMs: number;
    description: string | null;
    transcriptSource: string | null;
    transcriptError: string | null;
    isGeneratingTranscript?: boolean;
    isCancellingTranscript?: boolean;
    transcriptionError?: string | null;
    currentChapterTitle?: string;
    activeTranscriptionModelLabel?: string | null;
    activeTranscriptionModelId?: string | null;
    transcriptionModels?: ReadonlyArray<TranscriptionModelInfo>;
    onSelectTranscriptionModel?: (modelId: string) => void;
    activeTranscriptionModelInstalled?: boolean;
    runtimeReady?: boolean;
    isDownloadingRuntime?: boolean;
    runtimePercent?: number;
    isDownloadingModel?: boolean;
    batchProgress?: BatchTranscriptionProgress | null;
    linkedEpub?: { id: string; title: string } | null;
    epubCandidates?: ReadonlyArray<{ id: string; title: string; author?: string | null }>;
    epubChapterText?: string | null;
    epubChapterTitle?: string | null;
    epubChapterLoading?: boolean;
    epubChapterError?: string | null;
    onSeekCue: (startMs: number) => void;
    onTranscriptFile: (file: File) => void;
    onGenerateTranscript?: () => void;
    onCancelTranscript?: () => void;
    onTranscribeWholeBook?: () => void;
    onCancelBatchTranscription?: () => void;
    onRequestTranscriptionSettings?: () => void;
    onLinkEpub?: (epubBookId: string) => void;
    onUnlinkEpub?: () => void;
    onSwitchToReading?: () => void;
    highlights?: ReadonlyArray<AudiobookHighlightView>;
    isPlaying?: boolean;
    onPlayPhrase?: (startMs: number) => void;
    onPausePlayback?: () => void;
    onResumePlayback?: () => void;
    onCreateHighlight?: (input: AudiobookHighlightCreateInput) => Promise<void> | void;
    onUpdateHighlight?: (id: string, patch: AudiobookHighlightPatch) => Promise<void> | void;
    onDeleteHighlight?: (id: string) => Promise<void> | void;
    onTranslate?: (text: string) => Promise<TranslationOutcome>;
    onDefine?: (text: string) => Promise<DefinitionResult>;
    onChangeLanguages?: (next: AudiobookLookupLanguageChange) => Promise<void>;
    onAddToDictionary?: (text: string) => Promise<DictionaryCaptureFeedback>;
    fullscreen?: boolean;
  } = $props();

  const audioBookmarks = $derived.by(() => {
    return bookmarks
      .map((bookmark) => ({ bookmark, position: parseAudioPosition(bookmark.cfiLocation) }))
      .filter(
        (entry): entry is { bookmark: BookmarkItem; position: AudioPosition } =>
          entry.position !== null,
      )
      .sort(
        (first, second) =>
          first.position.trackIndex - second.position.trackIndex ||
          first.position.positionMs - second.position.positionMs,
      );
  });

  function bookmarkTitle(bookmark: BookmarkItem, trackIndex: number): string {
    const own = bookmark.title?.trim();
    if (own && !/^Page \d+$/.test(own)) return own;
    const track =
      tracks.find((item, index) => (item.trackIndex ?? index) === trackIndex) ?? tracks[trackIndex];
    return track?.title ?? t('audiobook.player.chapterNumber', { number: trackIndex + 1 });
  }
</script>

{#snippet tabButton(tab: CompanionTab, labelKey: MessageKey, controls: string)}
  <button
    type="button"
    role="tab"
    id="audiobook-companion-tab-{tab}"
    aria-selected={activeTab === tab}
    aria-controls={controls}
    data-testid="audiobook-player-companion-tab-{tab}"
    onclick={() => onTabChange(tab)}
    class="shrink-0 cursor-pointer rounded-full px-3 py-1.5 text-xs font-medium whitespace-nowrap transition-colors focus-visible:outline-none {activeTab ===
    tab
      ? 'bg-(--audiobook-accent) text-(--audiobook-accent-ink) shadow-sm'
      : 'text-(--color-secondary) hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary)'}"
  >
    {t(labelKey)}
  </button>
{/snippet}

<aside
  data-testid="audiobook-player-companion"
  aria-label={t('audiobook.player.companion')}
  class="flex h-full min-h-0 w-full flex-col overflow-hidden rounded-(--radius-2xl) border border-(--audiobook-glass-border) bg-(--audiobook-glass) backdrop-blur-2xl"
>
  <div
    class="flex shrink-0 items-center justify-between gap-2 border-b border-(--audiobook-glass-border) px-4 py-3 sm:px-5"
  >
    <div
      role="tablist"
      aria-label={t('audiobook.player.companion')}
      class="inline-flex min-w-0 max-w-full items-center justify-start gap-0.5 overflow-x-auto rounded-full border border-(--audiobook-glass-border) bg-(--audiobook-tile) p-1 [scrollbar-width:none]"
    >
      {@render tabButton(
        'chapters',
        'audiobook.player.chapters',
        'audiobook-companion-panel-chapters',
      )}
      {@render tabButton('text', 'audiobook.player.textTab', 'audiobook-companion-panel-text')}
    </div>
    <span class="hidden shrink-0 text-xs whitespace-nowrap text-(--color-text-muted) sm:inline">
      {t('audiobook.chapterCount', { count: tracks.length })}
    </span>
  </div>

  <div class="min-h-0 flex-1 overflow-y-auto px-3 py-4 sm:px-5 {fullscreen ? 'pb-28' : ''}">
    {#if activeTab === 'chapters'}
      <div
        role="tabpanel"
        id="audiobook-companion-panel-chapters"
        aria-labelledby="audiobook-companion-tab-chapters"
        class="mx-auto flex w-full max-w-2xl flex-col gap-7"
      >
        <section aria-labelledby="audiobook-companion-chapters-heading">
          <div class="mb-2 flex items-center justify-between gap-2 px-1">
            <h2
              id="audiobook-companion-chapters-heading"
              class="m-0 flex items-center gap-2 text-sm font-semibold text-(--color-primary)"
            >
              <ListMusic size={16} strokeWidth={2} aria-hidden="true" />
              {t('audiobook.player.chapters')}
            </h2>
          </div>

          {#if loading}
            <p role="status" class="px-1 text-sm text-(--color-text-muted)">
              {t('audiobook.player.loading')}
            </p>
          {:else if tracks.length === 0}
            <p class="px-1 text-sm text-(--color-text-muted)">{t('audiobook.player.empty')}</p>
          {:else}
            <ol
              class="m-0 flex list-none flex-col gap-1 p-0"
              data-testid="audiobook-player-chapters"
            >
              {#each tracks as track, index (track.id)}
                {@const active = index === currentTrackIndex}
                {@const hasRemote = (track.remoteUrl ?? '').trim() !== ''}
                {@const isLocal = track.localPath.trim() !== ''}
                {@const isChapterDownloading = downloadingChapterIndices.includes(track.trackIndex)}
                <li
                  class="flex items-center gap-1 rounded-2xl transition-colors {active
                    ? ''
                    : 'hover:bg-(--audiobook-tile-hover)'}"
                  style={active
                    ? 'background: color-mix(in srgb, var(--audiobook-accent) 16%, transparent);'
                    : undefined}
                >
                  <button
                    type="button"
                    data-testid={`audiobook-player-chapter-${index}`}
                    aria-current={active ? 'true' : undefined}
                    onclick={() => onSelectChapter(index)}
                    class="flex min-w-0 flex-1 cursor-pointer items-center gap-3 rounded-2xl px-3 py-2.5 text-left text-sm transition-colors focus-visible:outline-none {active
                      ? 'text-(--color-primary)'
                      : 'text-(--color-secondary) hover:text-(--color-primary)'}"
                  >
                    <span
                      class="flex size-7 shrink-0 items-center justify-center rounded-full text-xs font-semibold tabular-nums {active
                        ? 'bg-(--audiobook-accent) text-(--audiobook-accent-ink)'
                        : 'bg-(--audiobook-tile) text-(--color-text-muted)'}"
                    >
                      {index + 1}
                    </span>
                    <span class="min-w-0 flex-1">
                      <span class="block truncate font-medium">{track.title}</span>
                      <span class="mt-0.5 block text-xs tabular-nums text-(--color-text-muted)">
                        {formatTrackDuration(track.durationMs)}
                      </span>
                    </span>
                    {#if active}
                      <Headphones
                        size={16}
                        strokeWidth={1.9}
                        class="shrink-0 text-(--color-primary)"
                        aria-hidden="true"
                      />
                    {/if}
                  </button>
                  {#if hasRemote && (onDownloadChapter || onDeleteChapterDownload)}
                    {#if isChapterDownloading}
                      <span
                        data-testid={`audiobook-player-chapter-downloading-${index}`}
                        aria-label={t('audiobook.player.downloadingChapter')}
                        title={t('audiobook.player.downloadingChapter')}
                        class="mr-1 inline-flex size-8 shrink-0 items-center justify-center rounded-full text-(--color-text-muted)"
                      >
                        <Loader2
                          size={14}
                          strokeWidth={2}
                          class="animate-spin"
                          aria-hidden="true"
                        />
                      </span>
                    {:else if !isLocal && onDownloadChapter}
                      <button
                        type="button"
                        onclick={() => onDownloadChapter(track.trackIndex)}
                        data-testid={`audiobook-player-chapter-download-${index}`}
                        aria-label={t('audiobook.player.downloadChapter')}
                        title={t('audiobook.player.downloadChapter')}
                        class="mr-1 inline-flex size-8 shrink-0 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none"
                      >
                        <Download size={14} strokeWidth={1.9} aria-hidden="true" />
                      </button>
                    {:else if isLocal && onDeleteChapterDownload}
                      <button
                        type="button"
                        onclick={() => onDeleteChapterDownload(track.trackIndex)}
                        data-testid={`audiobook-player-chapter-delete-download-${index}`}
                        aria-label={t('audiobook.player.deleteChapterDownload')}
                        title={t('audiobook.player.deleteChapterDownload')}
                        class="mr-1 inline-flex size-8 shrink-0 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none"
                      >
                        <Trash2 size={14} strokeWidth={1.9} aria-hidden="true" />
                      </button>
                    {/if}
                  {/if}
                </li>
              {/each}
            </ol>
          {/if}
        </section>

        <section
          aria-labelledby="audiobook-companion-bookmarks-heading"
          data-testid="audiobook-player-bookmarks"
        >
          <div class="mb-2 flex items-center justify-between gap-2 px-1">
            <h2
              id="audiobook-companion-bookmarks-heading"
              class="m-0 flex items-center gap-2 text-sm font-semibold text-(--color-primary)"
            >
              <Bookmark size={16} strokeWidth={2} aria-hidden="true" />
              {t('audiobook.player.audioBookmarks')}
            </h2>
            {#if audioBookmarks.length > 0}
              <span class="text-xs tabular-nums text-(--color-text-muted)">
                {audioBookmarks.length}
              </span>
            {/if}
          </div>

          {#if bookmarksLoading && audioBookmarks.length === 0}
            <p role="status" class="px-1 text-sm text-(--color-text-muted)">
              {t('settings.loadingBookmarks')}
            </p>
          {:else if audioBookmarks.length === 0}
            <div
              class="rounded-2xl border border-dashed border-(--audiobook-glass-border) bg-(--audiobook-tile) px-4 py-4"
              data-testid="audiobook-player-bookmarks-empty"
            >
              <p class="m-0 text-sm font-medium text-(--color-primary)">
                {t('audiobook.player.noBookmarks')}
              </p>
              <p class="mt-1 text-xs text-(--color-text-muted)">
                {t('audiobook.player.bookmarkHint')}
              </p>
            </div>
          {:else}
            <ul
              class="m-0 flex list-none flex-col gap-1 p-0"
              data-testid="audiobook-player-bookmark-list"
            >
              {#each audioBookmarks as entry (entry.bookmark.id)}
                <li
                  class="group flex items-center gap-1 rounded-2xl transition-colors hover:bg-(--audiobook-tile-hover)"
                >
                  <button
                    type="button"
                    data-testid={`audiobook-player-bookmark-${entry.bookmark.id}`}
                    onclick={() => onSelectBookmark(entry.position)}
                    class="flex min-w-0 flex-1 cursor-pointer items-center gap-3 px-3 py-2.5 text-left focus-visible:outline-none"
                  >
                    <span
                      class="flex size-8 shrink-0 items-center justify-center rounded-full bg-(--audiobook-tile) text-(--color-primary)"
                    >
                      <Bookmark size={15} strokeWidth={1.9} aria-hidden="true" />
                    </span>
                    <span class="min-w-0 flex-1">
                      <span class="block truncate text-sm font-medium text-(--color-primary)">
                        {bookmarkTitle(entry.bookmark, entry.position.trackIndex)}
                      </span>
                      <span class="mt-0.5 block text-xs tabular-nums text-(--color-text-muted)">
                        {formatTrackDuration(entry.position.positionMs)}
                      </span>
                    </span>
                  </button>
                  <button
                    type="button"
                    onclick={() => onDeleteBookmark(entry.bookmark.id)}
                    data-testid={`audiobook-player-bookmark-delete-${entry.bookmark.id}`}
                    aria-label={t('settings.deleteBookmark')}
                    title={t('settings.deleteBookmark')}
                    class="mr-1 inline-flex size-9 shrink-0 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) transition-colors hover:bg-(--audiobook-tile-hover) hover:text-(--color-primary) focus-visible:outline-none"
                  >
                    <Trash2 size={15} strokeWidth={1.9} aria-hidden="true" />
                  </button>
                </li>
              {/each}
            </ul>
          {/if}
        </section>
      </div>
    {:else}
      <div
        role="tabpanel"
        id="audiobook-companion-panel-text"
        aria-labelledby="audiobook-companion-tab-text"
        class="mx-auto flex h-full w-full max-w-2xl flex-col py-2"
      >
        <AudiobookReadAlong
          {t}
          {cues}
          {positionMs}
          {description}
          {transcriptSource}
          {transcriptError}
          {isGeneratingTranscript}
          {isCancellingTranscript}
          {transcriptionError}
          {currentChapterTitle}
          chapterCount={tracks.length}
          activeModelLabel={activeTranscriptionModelLabel}
          activeModelId={activeTranscriptionModelId}
          {transcriptionModels}
          {onSelectTranscriptionModel}
          activeModelInstalled={activeTranscriptionModelInstalled}
          {runtimeReady}
          {isDownloadingRuntime}
          {runtimePercent}
          {isDownloadingModel}
          {batchProgress}
          {linkedEpub}
          {epubCandidates}
          {epubChapterText}
          {epubChapterTitle}
          {epubChapterLoading}
          {epubChapterError}
          trackIndex={currentTrackIndex}
          {highlights}
          {isPlaying}
          {onSeekCue}
          {onTranscriptFile}
          {onGenerateTranscript}
          {onCancelTranscript}
          {onTranscribeWholeBook}
          {onCancelBatchTranscription}
          onRequestModelSetup={onRequestTranscriptionSettings}
          {onLinkEpub}
          {onUnlinkEpub}
          {onSwitchToReading}
          {onPlayPhrase}
          {onPausePlayback}
          {onResumePlayback}
          {onCreateHighlight}
          {onUpdateHighlight}
          {onDeleteHighlight}
          {onTranslate}
          {onDefine}
          {onChangeLanguages}
          {onAddToDictionary}
        />
      </div>
    {/if}
  </div>
</aside>
