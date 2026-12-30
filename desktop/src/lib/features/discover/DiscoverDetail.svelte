<script lang="ts">
  import Download from 'lucide-svelte/icons/download';
  import ExternalLink from 'lucide-svelte/icons/external-link';
  import Headphones from 'lucide-svelte/icons/headphones';
  import Play from 'lucide-svelte/icons/play';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import { playUiSound } from '$lib/shared/audio/uiSounds';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';
  import {
    addonSourceIdOf,
    resolveAccess,
    resolveDownloadOptions,
    type CatalogBook,
    type DownloadFormat,
    type DownloadFormatOption,
  } from '$lib/shared/services/catalog';
  import type { TorrentAccessOption } from '$lib/shared/services/catalog/CatalogProvider';
  import type { DiscoverDetailStatus, DiscoverDownloadState } from './DiscoverDomainState.svelte';
  import DiscoverAccessSection from './DiscoverAccessSection.svelte';
  import AddonReadSheet from '$lib/features/addons/components/AddonReadSheet.svelte';
  import type { AddonReadState } from '$lib/features/addons/useAddonReadSheet.svelte';
  import BookSynopsis from '$lib/shared/ui/books/BookSynopsis.svelte';
  import { discoverExternalLink, discoverFormatLabels } from './discoverDetailFormat';
  import { providerLabel } from './discoverProviderLabel';
  import {
    audiobookChapterCount,
    audiobookDurationSeconds,
    audiobookSizeBytes,
    formatAudioDuration,
    formatFileSize,
    formatTrackDuration,
  } from '$lib/shared/books/audiobookFormat';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    detail,
    detailStatus,
    detailEnriching = false,
    t,
    onDismiss,
    downloadState = 'idle',
    downloadError = null,
    progressBytes = 0,
    progressTotal = null,
    progressFraction = 0,
    progressChaptersCompleted = 0,
    progressChaptersTotal = 0,
    onDownload = () => {},
    onListenNow = () => {},
    listenNowInFlight = false,
    listenNowError = null,
    onCancelDownload = () => {},
    onRetryDownload = () => {},
    onRetryDetail = () => {},
    inLibrary = false,
    onOpenBook = () => {},
    addonState = undefined,
    onAddonClose = () => {},
    onAddonRetry = () => {},
    onAddonAllow = () => {},
    onAddonDeny = () => {},
    onAddonCancel = () => {},
    onAddonDownloadOption = () => {},
    onAddonStartTorrent = () => {},
    measureOverflow,
  }: {
    detail: CatalogBook | null;
    detailStatus: DiscoverDetailStatus;
    /** True while background metadata/tracks enrichment is in flight for a seeded card. */
    detailEnriching?: boolean;
    t: Translate;
    onDismiss: () => void;
    downloadState?: DiscoverDownloadState;
    downloadError?: string | null;
    progressBytes?: number;
    progressTotal?: number | null;
    progressFraction?: number;
    progressChaptersCompleted?: number;
    progressChaptersTotal?: number;
    onDownload?: (option?: DownloadFormatOption) => void;
    /** Save the audiobook with remote-only tracks and open it in the player. */
    onListenNow?: () => void;
    listenNowInFlight?: boolean;
    listenNowError?: string | null;
    onCancelDownload?: () => void;
    onRetryDownload?: () => void;
    onRetryDetail?: () => void;
    /** True when the library already holds a book with this catalog id. */
    inLibrary?: boolean;
    /** Opens the library book in the reader (the in-library affordance). */
    onOpenBook?: () => void;
    /** Addon read-sheet state for addon-sourced books (undefined on non-addon). */
    addonState?: AddonReadState;
    onAddonClose?: () => void;
    onAddonRetry?: () => void;
    onAddonAllow?: () => void;
    onAddonDeny?: () => void;
    onAddonCancel?: () => void;
    onAddonDownloadOption?: (url: string) => void;
    onAddonStartTorrent?: (option: TorrentAccessOption) => void;
    /** Overflow probe forwarded to the synopsis clamp (jsdom does not lay out). */
    measureOverflow?: (element: HTMLElement) => boolean;
  } = $props();

  /** Modal facade (mirrors ShelfDetailModal): `bind:open` + reset-on-close. */
  // svelte-ignore state_referenced_locally
  let open = $state(detailStatus !== 'closed');
  let coverFailed = $state(false);

  // Keep `open` in step with the domain status; a user close (Escape,
  // backdrop, close button) flows back through `onDismiss`.
  $effect(() => {
    open = detailStatus !== 'closed';
  });
  $effect(() => {
    if (!open && detailStatus !== 'closed') onDismiss();
  });
  // Reset-on-close: never show a stale cover fallback on reopen.
  $effect(() => {
    if (!open) coverFailed = false;
  });

  // Reset the cover fallback and format selection whenever a different book loads.
  let lastDetailId: string | null = $state(null);
  let selectedFormat = $state<DownloadFormat | null>(null);
  const downloadOptions = $derived(detail?.formats ? resolveDownloadOptions(detail.formats) : []);
  const isAudiobook = $derived(detail?.mediaType === 'audiobook');
  const audioTracks = $derived(detail?.tracks ?? []);
  const audioDurationSeconds = $derived(audiobookDurationSeconds(detail));
  const audioDurationLabel = $derived(formatAudioDuration(audioDurationSeconds));
  const audioChapterCount = $derived(audiobookChapterCount(detail));
  const audioSizeBytes = $derived(audiobookSizeBytes(detail));
  const audioSizeLabel = $derived(formatFileSize(audioSizeBytes));
  const audioNarrators = $derived(
    (detail?.narrators ?? [])
      .map((name) => name.trim())
      .filter(Boolean)
      .join(', '),
  );
  const audioChapterPreview = $derived(audioTracks.slice(0, 8));

  $effect(() => {
    const id = detail?.id ?? null;
    if (id !== lastDetailId) {
      lastDetailId = id;
      coverFailed = false;
      selectedFormat = null;
    }
  });

  $effect(() => {
    if (downloadOptions.length === 0) {
      selectedFormat = null;
      return;
    }
    if (selectedFormat === null || !downloadOptions.some((o) => o.format === selectedFormat)) {
      selectedFormat = downloadOptions[0].format;
    }
  });

  const selectedOption = $derived(
    downloadOptions.find((option) => option.format === selectedFormat) ??
      downloadOptions[0] ??
      null,
  );
  const showCover = $derived(
    detail !== null && detail.coverUrl !== null && detail.coverUrl !== undefined && !coverFailed,
  );
  const formatLabels = $derived(detail?.formats ? discoverFormatLabels(detail.formats) : []);
  const externalLink = $derived(detail ? discoverExternalLink(detail) : null);
  const externalLabel = $derived(
    externalLink?.kind === 'openlibrary'
      ? t('discover.externalOpenLibrary')
      : t('discover.externalGutenberg'),
  );
  /** Addon-sourced books use the addon read sheet, never the generic links. */
  const isAddonSourced = $derived(detail !== null && addonSourceIdOf(detail.provider) !== null);
  /** PD-gated access model: FREE/BUY/SUBSCRIBE options + in-app download flag. */
  const access = $derived(detail ? resolveAccess(detail) : null);
  // The in-app download is offered only for public-domain https downloads, so a
  // non-PD book with a catalog URL never surfaces an in-app transfer CTA.
  // Audiobooks download through the native multi-track command instead.
  const showDownloadCta = $derived(isAudiobook || access?.canDownloadInApp === true);
  const canSelectDownloadFormat = $derived(
    showDownloadCta && !isAudiobook && !inLibrary && downloadOptions.length > 0,
  );
  const downloadInFlight = $derived(
    downloadState === 'downloading' || downloadState === 'importing',
  );
  const progressPct = $derived.by(() => {
    if (isAudiobook) {
      return progressFraction > 0 ? Math.min(100, Math.round(progressFraction * 100)) : 0;
    }
    return progressTotal !== null && progressTotal > 0
      ? Math.min(100, Math.round((progressBytes / progressTotal) * 100))
      : null;
  });
</script>

<!-- The header names the context; the book's title is the body's own heading,
  so it is not printed twice one line apart. -->
<Modal bind:open title={t('sidebar.discover')} size="xl">
  {#snippet children()}
    {#if detailStatus === 'loading'}
      <p class="text-sm text-(--color-text-muted)">{t('discover.loading')}</p>
    {:else if detailStatus === 'notFound'}
      <p class="text-sm text-(--color-text-muted)">{t('discover.detailNotFound')}</p>
    {:else if detailStatus === 'offline'}
      <p class="text-sm text-(--color-text-muted)">{t('discover.offline')}</p>
      <Button variant="secondary" size="sm" class="mt-2" onclick={onRetryDetail}>
        {t('discover.retry')}
      </Button>
    {:else if detailStatus === 'error' || detail === null}
      <p class="text-sm text-(--color-text-muted)">{t('discover.errorUpstream')}</p>
    {:else}
      <div class="flex flex-col gap-6 sm:flex-row sm:items-start">
        <div class="flex shrink-0 flex-col items-center gap-3 sm:items-start">
          <div
            class="relative aspect-2/3 w-36 overflow-hidden rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) shadow-[0_18px_36px_-16px_rgba(0,0,0,0.7)]"
          >
            {#if showCover && detail !== null}
              <img
                src={detail.coverUrl ?? ''}
                alt={detail.title}
                loading="lazy"
                decoding="async"
                class="h-full w-full bg-[rgb(247_245_240)] object-cover"
                onerror={() => (coverFailed = true)}
              />
            {:else if detail !== null}
              <div
                class="flex h-full w-full items-center justify-center bg-linear-to-br from-(--color-brand-soft) to-transparent"
              >
                <span class="font-serif text-5xl font-semibold text-(--color-brand-text)/70"
                  >{detail.title.trim()[0]?.toUpperCase() || '?'}</span
                >
              </div>
            {/if}
          </div>
          {#if detail !== null}
            <span
              class="inline-flex items-center gap-1.5 rounded-full border border-(--color-edge) px-2.5 py-0.5 text-xs font-medium text-(--color-secondary)"
            >
              <span class="size-1.5 rounded-full bg-(--color-brand)" aria-hidden="true"></span>
              {providerLabel(detail.provider)}
            </span>
          {/if}
        </div>

        <div class="min-w-0 flex-1">
          <h3
            class="line-clamp-2 text-2xl leading-tight font-bold tracking-[-0.02em] text-balance text-(--color-primary)"
          >
            {detail.title}
          </h3>
          <p class="mt-1.5 text-base text-(--color-secondary)">
            {t('discover.byAuthors', { authors: detail.authors.join(', ') })}
          </p>

          <dl class="mt-4 flex flex-col gap-2 text-sm">
            {#if detail.languages.length > 0}
              <div class="flex items-baseline gap-2">
                <dt class="shrink-0 font-medium text-(--color-text-muted)">
                  {t('discover.languages')}
                </dt>
                <dd class="m-0 text-(--color-primary) uppercase">{detail.languages.join(', ')}</dd>
              </div>
            {/if}
            {#if isAudiobook}
              <div class="flex flex-wrap items-center gap-2 text-(--color-brand-text)">
                <Headphones class="size-4 shrink-0" aria-hidden="true" />
                <span class="text-sm font-medium">{t('discover.audiobooksTitle')}</span>
              </div>
              {#if audioDurationSeconds > 0}
                <div class="flex items-baseline gap-2">
                  <dt class="shrink-0 font-medium text-(--color-text-muted)">
                    {t('discover.audiobook.duration')}
                  </dt>
                  <dd class="m-0 text-(--color-primary)">{audioDurationLabel}</dd>
                </div>
              {/if}
              {#if audioChapterCount > 0}
                <div class="flex items-baseline gap-2">
                  <dt class="shrink-0 font-medium text-(--color-text-muted)">
                    {t('discover.audiobook.chapters')}
                  </dt>
                  <dd class="m-0 text-(--color-primary)">{audioChapterCount}</dd>
                </div>
              {/if}
              {#if audioSizeBytes > 0}
                <div class="flex items-baseline gap-2">
                  <dt class="shrink-0 font-medium text-(--color-text-muted)">
                    {t('discover.audiobook.downloadSize')}
                  </dt>
                  <dd class="m-0 text-(--color-primary)">{audioSizeLabel}</dd>
                </div>
              {/if}
              {#if audioNarrators !== ''}
                <div class="flex items-baseline gap-2">
                  <dt class="shrink-0 font-medium text-(--color-text-muted)">
                    {t('discover.audiobook.narrators')}
                  </dt>
                  <dd class="m-0 text-(--color-primary)">{audioNarrators}</dd>
                </div>
              {/if}
            {/if}
            {#if canSelectDownloadFormat && downloadOptions.length > 1}
              <div class="flex flex-wrap items-center gap-1.5">
                <dt class="mr-0.5 shrink-0 font-medium text-(--color-text-muted)">
                  {t('discover.formats')}
                </dt>
                <dd class="m-0 flex flex-wrap items-center gap-1.5">
                  <div
                    role="radiogroup"
                    aria-label={t('discover.downloadFormatLabel')}
                    class="flex flex-wrap items-center gap-1.5"
                  >
                    {#each downloadOptions as option (option.format)}
                      {@const isSelected = selectedOption?.format === option.format}
                      <button
                        type="button"
                        role="radio"
                        aria-checked={isSelected}
                        disabled={downloadInFlight}
                        onclick={() => {
                          if (selectedOption?.format !== option.format) playUiSound('pill');
                          selectedFormat = option.format;
                        }}
                        class="inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs font-semibold tracking-wide transition-[background-color,color,border-color,transform] duration-[180ms] ease-(--ease-out) active:scale-[0.97] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-(--color-brand) disabled:cursor-not-allowed disabled:opacity-60 {isSelected
                          ? 'border-(--color-brand) bg-(--color-brand-soft) text-(--color-brand-text)'
                          : 'border-(--color-edge) bg-transparent text-(--color-secondary) hover:border-(--color-brand)/50 hover:text-(--color-primary)'}"
                      >
                        <span>{option.label}</span>
                        {#if option.recommended}
                          <span class="text-[11px] font-medium opacity-85"
                            >· {t('discover.recommended')}</span
                          >
                        {/if}
                      </button>
                    {/each}
                  </div>
                </dd>
              </div>
            {:else if canSelectDownloadFormat && downloadOptions.length === 1}
              {@const onlyOption = downloadOptions[0]}
              <div class="flex flex-wrap items-center gap-1.5">
                <dt class="mr-0.5 shrink-0 font-medium text-(--color-text-muted)">
                  {t('discover.formats')}
                </dt>
                <dd
                  class="m-0 inline-flex items-center gap-1 rounded-full border border-(--color-brand) bg-(--color-brand-soft) px-2.5 py-0.5 text-xs font-semibold tracking-wide text-(--color-brand-text)"
                >
                  <span>{onlyOption.label}</span>
                  {#if onlyOption.recommended}
                    <span class="text-[11px] font-medium opacity-85"
                      >· {t('discover.recommended')}</span
                    >
                  {/if}
                </dd>
              </div>
            {:else if formatLabels.length > 0}
              <div class="flex flex-wrap items-center gap-1.5">
                <dt class="mr-0.5 shrink-0 font-medium text-(--color-text-muted)">
                  {t('discover.formats')}
                </dt>
                {#each formatLabels as label (label)}
                  <dd
                    class="m-0 inline-flex items-center rounded-full border border-(--color-edge) px-2 py-0.5 text-xs font-semibold tracking-wide text-(--color-secondary)"
                  >
                    {label}
                  </dd>
                {/each}
              </div>
            {/if}
          </dl>

          {#if detail.subjects.length > 0}
            <div class="mt-3 flex flex-wrap gap-1.5">
              <span class="sr-only">{t('discover.subjects')}</span>
              {#each detail.subjects.slice(0, 8) as subject (subject)}
                <span
                  class="rounded-full bg-(--color-surface-hover) px-2.5 py-0.5 text-xs text-(--color-secondary)"
                  >{subject}</span
                >
              {/each}
            </div>
          {/if}

          {#if isAudiobook && audioChapterPreview.length > 0}
            <div class="mt-4" data-testid="discover-audiobook-chapters">
              <p
                class="m-0 text-xs font-semibold tracking-wide text-(--color-text-muted) uppercase"
              >
                {t('discover.audiobook.chapterList')}
              </p>
              <ol class="m-0 mt-2 flex list-none flex-col gap-1 p-0 text-sm">
                {#each audioChapterPreview as track (track.index)}
                  <li class="flex items-baseline justify-between gap-3">
                    <span class="min-w-0 truncate text-(--color-primary)">
                      <span class="mr-1.5 tabular-nums text-(--color-text-muted)"
                        >{track.index + 1}.</span
                      >{track.title}
                    </span>
                    <span class="shrink-0 text-xs tabular-nums text-(--color-text-muted)"
                      >{formatTrackDuration(track.durationMs)}</span
                    >
                  </li>
                {/each}
              </ol>
              {#if audioTracks.length > audioChapterPreview.length}
                <p class="m-0 mt-1.5 text-xs text-(--color-text-muted)">
                  {t('discover.audiobook.moreChapters', {
                    count: audioTracks.length - audioChapterPreview.length,
                  })}
                </p>
              {/if}
            </div>
          {/if}

          <div class="mt-5 flex flex-wrap items-center gap-x-4 gap-y-3">
            <!--
              An addon book has no in-app download CTA (its options live in the
              read sheet), but once it is in the library it still says so here.
            -->
            {#if showDownloadCta || (isAddonSourced && inLibrary)}
              <div class="min-w-0">
                {#if downloadState === 'idle' || (downloadState === 'imported' && inLibrary)}
                  {#if inLibrary}
                    <!--
                      A library row holds this catalog item (see
                      openableCatalogBook), either from before or because the
                      download just finished. Any other transfer state keeps
                      its own rendering below.
                    -->
                    <div class="flex flex-wrap items-center gap-3">
                      <p role="status" class="text-sm font-medium text-(--color-primary)">
                        {t('discover.inLibrary')}
                      </p>
                      <Button variant="secondary" size="sm" onclick={onOpenBook}>
                        {#if isAudiobook}
                          <span class="inline-flex items-center gap-1.5">
                            <Play
                              size={13}
                              strokeWidth={2}
                              fill="currentColor"
                              aria-hidden="true"
                            />
                            {t('discover.listen')}
                          </span>
                        {:else}
                          {t('discover.openBook')}
                        {/if}
                      </Button>
                    </div>
                  {:else if isAudiobook}
                    <div class="flex flex-col gap-2">
                      {#if detailEnriching && audioTracks.length === 0}
                        <p
                          role="status"
                          data-testid="discover-audiobook-loading-chapters"
                          class="m-0 text-sm text-(--color-text-muted)"
                        >
                          {t('discover.audiobook.loadingChapters')}
                        </p>
                      {/if}
                      <div class="flex flex-wrap items-center gap-2.5">
                        <Button
                          variant="accent"
                          size="lg"
                          disabled={listenNowInFlight ||
                            (detailEnriching && audioTracks.length === 0)}
                          onclick={onListenNow}
                          data-testid="discover-audiobook-listen-now"
                        >
                          {#snippet leadingIcon()}
                            <Play
                              size={16}
                              strokeWidth={2.2}
                              fill="currentColor"
                              aria-hidden="true"
                            />
                          {/snippet}
                          {listenNowInFlight
                            ? t('discover.listenNowPreparing')
                            : t('discover.listenNow')}
                        </Button>
                        <Button
                          variant="secondary"
                          size="lg"
                          disabled={downloadInFlight ||
                            (detailEnriching && audioTracks.length === 0)}
                          onclick={() => onDownload(selectedOption ?? undefined)}
                          data-testid="discover-audiobook-download-offline"
                        >
                          {#snippet leadingIcon()}
                            <Download size={16} strokeWidth={2.2} aria-hidden="true" />
                          {/snippet}
                          {t('discover.downloadOffline')}
                        </Button>
                        {#if !detailEnriching && audioTracks.length === 0}
                          <Button
                            variant="ghost"
                            size="sm"
                            onclick={onRetryDetail}
                            data-testid="discover-audiobook-retry-chapters"
                          >
                            {t('discover.audiobook.loadChaptersRetry')}
                          </Button>
                        {/if}
                      </div>
                      {#if listenNowError !== null}
                        <p role="alert" class="m-0 text-sm text-(--color-danger)">
                          {t('discover.downloadFailed')} ({listenNowError})
                        </p>
                      {/if}
                    </div>
                  {:else}
                    <Button
                      variant="accent"
                      size="lg"
                      disabled={isAudiobook && audioTracks.length === 0}
                      onclick={() => onDownload(selectedOption ?? undefined)}
                    >
                      {#snippet leadingIcon()}
                        <Download size={16} strokeWidth={2.2} aria-hidden="true" />
                      {/snippet}
                      {t('discover.download')}
                    </Button>
                  {/if}
                {:else if downloadState === 'downloading'}
                  <p role="status" class="text-sm text-(--color-text-muted)">
                    {t('discover.downloading')}
                  </p>
                  {#if isAudiobook && progressChaptersTotal > 0}
                    <p
                      role="status"
                      data-testid="discover-audiobook-download-progress"
                      class="mt-1 text-sm text-(--color-text-muted)"
                    >
                      {t('discover.audiobook.downloadingChapters', {
                        completed: progressChaptersCompleted,
                        total: progressChaptersTotal,
                      })}
                    </p>
                  {/if}
                  {#if isAudiobook && progressBytes > 0}
                    <p class="mt-1 text-xs tabular-nums text-(--color-text-muted)">
                      {formatFileSize(
                        progressBytes,
                      )}{#if progressTotal !== null && progressTotal > 0}
                        / {formatFileSize(progressTotal)}{/if}
                    </p>
                  {/if}
                  {#if progressPct !== null}
                    <div
                      role="progressbar"
                      aria-valuemin={0}
                      aria-valuemax={100}
                      aria-valuenow={progressPct}
                      class="mt-2 h-1.5 w-56 overflow-hidden rounded-full bg-(--color-edge)"
                    >
                      <div
                        class="h-full w-full origin-left rounded-full bg-linear-to-r from-(--color-brand-start) to-(--color-brand) transition-transform duration-200 ease-(--ease-out)"
                        style="transform: scaleX({progressPct / 100})"
                      ></div>
                    </div>
                  {/if}
                  <button
                    type="button"
                    class="mt-2 text-sm font-semibold text-(--color-brand-text) underline-offset-4 hover:underline"
                    onclick={onCancelDownload}
                  >
                    {t('discover.downloadCancel')}
                  </button>
                {:else if downloadState === 'importing'}
                  <p role="status" class="text-sm text-(--color-text-muted)">
                    {t('discover.importing')}
                  </p>
                {:else if downloadState === 'imported'}
                  <p role="status" class="text-sm font-medium text-(--color-primary)">
                    {t('discover.imported')}
                  </p>
                {:else if downloadState === 'cancelled'}
                  <p role="status" class="text-sm text-(--color-text-muted)">
                    {t('discover.downloadCancelled')}
                  </p>
                  <Button variant="secondary" size="sm" class="mt-2" onclick={onRetryDownload}>
                    {t('discover.retry')}
                  </Button>
                {:else}
                  <p role="alert" class="text-sm text-(--color-text-muted)">
                    {t('discover.downloadFailed')}{#if downloadError !== null}
                      {` (${downloadError})`}{/if}
                  </p>
                  <Button variant="secondary" size="sm" class="mt-2" onclick={onRetryDownload}>
                    {t('discover.retry')}
                  </Button>
                {/if}
              </div>
            {/if}
            {#if externalLink !== null}
              <a
                href={externalLink.url}
                target="_blank"
                rel="noreferrer"
                class="inline-flex items-center gap-1.5 rounded-full px-3 py-2 text-sm font-semibold text-(--color-brand-text) transition-colors hover:bg-(--color-brand-soft)"
              >
                {externalLabel}
                <ExternalLink size={14} strokeWidth={2} aria-hidden="true" />
              </a>
            {/if}
          </div>
        </div>
      </div>

      <BookSynopsis text={detail.description} {t} id="discover-description" {measureOverflow} />
      {#if addonState !== undefined && addonState.kind !== 'Hidden'}
        <div class="mt-6 border-t border-(--color-edge) pt-5">
          <AddonReadSheet
            state={addonState}
            {t}
            onClose={onAddonClose}
            onRetry={onAddonRetry}
            onAllow={onAddonAllow}
            onDeny={onAddonDeny}
            onCancel={onAddonCancel}
            onDownloadOption={onAddonDownloadOption}
            onStartTorrent={onAddonStartTorrent}
          />
        </div>
      {/if}
      {#if access !== null && !isAddonSourced && !isAudiobook}
        <DiscoverAccessSection {access} {t} />
      {/if}
    {/if}
  {/snippet}
  {#snippet footer()}
    <Button variant="secondary" size="sm" onclick={onDismiss}>
      {t('discover.dismiss')}
    </Button>
  {/snippet}
</Modal>
