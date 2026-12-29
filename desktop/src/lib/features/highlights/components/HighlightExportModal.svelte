<script lang="ts">
  import { revealItemInDir } from '@tauri-apps/plugin-opener';
  import Check from 'lucide-svelte/icons/check';
  import Copy from 'lucide-svelte/icons/copy';
  import Download from 'lucide-svelte/icons/download';
  import FileCode from 'lucide-svelte/icons/file-code';
  import FileText from 'lucide-svelte/icons/file-text';
  import LoaderCircle from 'lucide-svelte/icons/loader-circle';
  import Modal from '$lib/shared/ui/layout/Modal.svelte';
  import Button from '$lib/shared/ui/forms/Button.svelte';
  import Dropdown from '$lib/shared/ui/navigation/Dropdown.svelte';
  import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
  import type { MessageKey } from '$lib/shared/i18n';
  import {
    buildExportFilename,
    formatHighlightsForExport,
    saveExportedHighlightsFile,
    type ExportableBookHighlights,
    type HighlightExportFormat,
    type HighlightExportOptions,
  } from '../exportHighlights';

  type Props = {
    open: boolean;
    books: ExportableBookHighlights[];
    allowBookSelection?: boolean;
    initialBookId?: string;
    loading?: boolean;
    layer?: 'app' | 'reader';
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
    onClose: () => void;
  };

  let {
    open,
    books,
    allowBookSelection = false,
    initialBookId = 'all',
    loading = false,
    layer = 'app',
    t,
    onClose,
  }: Props = $props();

  let format = $state<HighlightExportFormat>('markdown');
  let includeNotes = $state(true);
  let includeColors = $state(true);
  let includeTags = $state(true);
  let selectedBookId = $state('all');
  let isSaving = $state(false);
  let copied = $state(false);
  let copyTimer: ReturnType<typeof setTimeout> | null = null;

  const nonEmptyBooks = $derived(
    books.filter((b) => b.highlights.some((h) => h.text.trim().length > 0)),
  );

  $effect(() => {
    if (open) {
      const target =
        allowBookSelection &&
        initialBookId &&
        initialBookId !== 'all' &&
        nonEmptyBooks.some((b) => b.bookId === initialBookId)
          ? initialBookId
          : 'all';
      selectedBookId = target;
      copied = false;
    }
    return () => {
      if (copyTimer) {
        clearTimeout(copyTimer);
        copyTimer = null;
      }
    };
  });

  const bookOptions = $derived([
    { value: 'all', label: t('highlightsExport.allBooks') },
    ...nonEmptyBooks.map((b) => ({
      value: b.bookId,
      label: `${b.bookTitle} (${b.highlights.length})`,
    })),
  ]);

  const activeBooks = $derived.by(() => {
    if (!allowBookSelection || selectedBookId === 'all') {
      return nonEmptyBooks;
    }
    return nonEmptyBooks.filter((b) => b.bookId === selectedBookId);
  });

  const totalHighlights = $derived(activeBooks.reduce((sum, b) => sum + b.highlights.length, 0));

  const totalNotes = $derived(
    activeBooks.reduce(
      (sum, b) =>
        sum + b.highlights.filter((h) => Boolean(h.note && h.note.trim().length > 0)).length,
      0,
    ),
  );

  const summaryText = $derived.by(() => {
    if (totalHighlights === 1 && totalNotes === 1) {
      return t('highlightsExport.summarySingleBoth');
    }
    if (totalHighlights === 1) {
      return t('highlightsExport.summarySingleHighlight', { notes: totalNotes });
    }
    if (totalNotes === 1) {
      return t('highlightsExport.summarySingleNote', { highlights: totalHighlights });
    }
    return t('highlightsExport.summary', {
      highlights: totalHighlights,
      notes: totalNotes,
    });
  });

  const exportOptions = $derived<HighlightExportOptions>({
    format,
    includeNotes,
    includeColors,
    includeTags,
  });

  const exportedContent = $derived(
    formatHighlightsForExport(activeBooks, exportOptions, {
      exportTitle: t('highlightsExport.exportDocumentTitle'),
      noteLabel: t('highlightsExport.noteLabel'),
      pagePrefix: t('highlightsExport.pagePrefix'),
      sourceLabel: t('highlightsExport.sourceLabel'),
      highlightCount: (count) =>
        count === 1
          ? t('highlightsExport.highlightCountOne')
          : t('highlightsExport.highlightCountMany', { count }),
      bookCount: (count) =>
        count === 1
          ? t('highlightsExport.bookCountOne')
          : t('highlightsExport.bookCountMany', { count }),
    }),
  );

  const canExport = $derived(!loading && totalHighlights > 0 && exportedContent.length > 0);

  function resetCopied(): void {
    copied = false;
    if (copyTimer) {
      clearTimeout(copyTimer);
      copyTimer = null;
    }
  }

  async function handleCopy(): Promise<void> {
    if (!canExport) return;
    try {
      await navigator.clipboard.writeText(exportedContent);
      copied = true;
      if (copyTimer) clearTimeout(copyTimer);
      copyTimer = setTimeout(() => {
        copied = false;
        copyTimer = null;
      }, 2200);
      pushToast('success', t('highlightsExport.copied'));
    } catch {
      pushToast('error', t('highlightsExport.copyFailed'));
    }
  }

  async function handleSave(): Promise<void> {
    if (!canExport || isSaving) return;
    isSaving = true;
    try {
      const filename = buildExportFilename(activeBooks, format);
      const result = await saveExportedHighlightsFile(exportedContent, filename, format);
      if (result.status === 'cancelled') return;
      if (result.path) {
        const savedPath = result.path;
        pushToast('success', t('highlightsExport.saved'), {
          label: t('highlightsExport.revealInFolder'),
          run: () => {
            void revealItemInDir(savedPath).catch(() => {});
          },
        });
      } else {
        pushToast('success', t('highlightsExport.saved'));
      }
      onClose();
    } catch {
      pushToast('error', t('highlightsExport.saveFailed'));
    } finally {
      isSaving = false;
    }
  }
</script>

<Modal
  {open}
  {layer}
  size="lg"
  title={t('highlightsExport.title')}
  description={t('highlightsExport.description')}
  onOpenChange={(next) => {
    if (!next) onClose();
  }}
>
  <div class="flex flex-col gap-5" data-testid="highlight-export-modal">
    {#if allowBookSelection && nonEmptyBooks.length > 0}
      <div class="flex flex-col gap-1.5">
        <span class="text-xs font-semibold uppercase tracking-wide text-(--color-text-muted)">
          {t('highlightsExport.bookLabel')}
        </span>
        <Dropdown
          options={bookOptions}
          value={selectedBookId}
          class="w-full"
          onchange={({ value }) => {
            selectedBookId = value;
            resetCopied();
          }}
        />
      </div>
    {/if}

    <div class="flex flex-col gap-2">
      <span class="text-xs font-semibold uppercase tracking-wide text-(--color-text-muted)">
        {t('highlightsExport.formatLabel')}
      </span>
      <div
        role="radiogroup"
        aria-label={t('highlightsExport.formatLabel')}
        class="grid grid-cols-2 gap-2"
      >
        <button
          type="button"
          role="radio"
          aria-checked={format === 'markdown'}
          data-testid="export-format-markdown"
          class="flex cursor-pointer items-center justify-center gap-2 rounded-(--radius-md) border px-3 py-2.5 text-sm font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) {format ===
          'markdown'
            ? 'border-(--color-brand) bg-(--color-brand)/12 text-(--color-brand-text)'
            : 'border-(--color-edge) bg-(--color-home-card) text-(--color-secondary) hover:border-(--color-edge-strong) hover:text-(--color-primary)'}"
          onclick={() => {
            format = 'markdown';
            resetCopied();
          }}
        >
          <FileCode size={16} strokeWidth={1.8} aria-hidden="true" />
          <span>{t('highlightsExport.formatMarkdown')}</span>
        </button>
        <button
          type="button"
          role="radio"
          aria-checked={format === 'plain_text'}
          data-testid="export-format-plain-text"
          class="flex cursor-pointer items-center justify-center gap-2 rounded-(--radius-md) border px-3 py-2.5 text-sm font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-(--color-brand) {format ===
          'plain_text'
            ? 'border-(--color-brand) bg-(--color-brand)/12 text-(--color-brand-text)'
            : 'border-(--color-edge) bg-(--color-home-card) text-(--color-secondary) hover:border-(--color-edge-strong) hover:text-(--color-primary)'}"
          onclick={() => {
            format = 'plain_text';
            resetCopied();
          }}
        >
          <FileText size={16} strokeWidth={1.8} aria-hidden="true" />
          <span>{t('highlightsExport.formatPlainText')}</span>
        </button>
      </div>
    </div>

    <div class="flex flex-col gap-2">
      <span class="text-xs font-semibold uppercase tracking-wide text-(--color-text-muted)">
        {t('highlightsExport.optionsLabel')}
      </span>
      <div
        class="flex flex-wrap gap-x-5 gap-y-2.5 rounded-(--radius-md) border border-(--color-edge) bg-(--color-home-card) px-4 py-3"
      >
        <label
          class="flex cursor-pointer items-center gap-2 text-sm text-(--color-primary) select-none"
        >
          <input
            type="checkbox"
            class="size-4 cursor-pointer accent-(--color-brand)"
            bind:checked={includeNotes}
            onchange={resetCopied}
            data-testid="export-toggle-notes"
          />
          <span>{t('highlightsExport.includeNotes')}</span>
        </label>
        <label
          class="flex cursor-pointer items-center gap-2 text-sm text-(--color-primary) select-none"
        >
          <input
            type="checkbox"
            class="size-4 cursor-pointer accent-(--color-brand)"
            bind:checked={includeColors}
            onchange={resetCopied}
            data-testid="export-toggle-colors"
          />
          <span>{t('highlightsExport.includeColors')}</span>
        </label>
        <label
          class="flex cursor-pointer items-center gap-2 text-sm text-(--color-primary) select-none"
        >
          <input
            type="checkbox"
            class="size-4 cursor-pointer accent-(--color-brand)"
            bind:checked={includeTags}
            onchange={resetCopied}
            data-testid="export-toggle-tags"
          />
          <span>{t('highlightsExport.includeTags')}</span>
        </label>
      </div>
    </div>

    <div class="flex flex-col gap-2">
      <div class="flex items-center justify-between gap-2">
        <span class="text-xs font-semibold uppercase tracking-wide text-(--color-text-muted)">
          {t('highlightsExport.previewLabel')}
        </span>
        {#if !loading && totalHighlights > 0}
          <span
            class="text-xs font-medium text-(--color-text-muted)"
            data-testid="export-summary-count"
          >
            {summaryText}
          </span>
        {/if}
      </div>
      {#if loading}
        <div
          class="flex h-40 items-center justify-center gap-2 rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) text-sm text-(--color-text-muted)"
        >
          <LoaderCircle size={16} strokeWidth={1.8} class="animate-spin" aria-hidden="true" />
          <span>{t('highlightsExport.loading')}</span>
        </div>
      {:else if totalHighlights === 0}
        <div
          class="flex h-32 items-center justify-center rounded-(--radius-md) border border-dashed border-(--color-edge) bg-(--color-surface-subtle) px-4 text-center text-sm text-(--color-text-muted)"
          data-testid="export-empty-state"
        >
          {t('highlightsExport.empty')}
        </div>
      {:else}
        <pre
          class="m-0 max-h-56 overflow-auto rounded-(--radius-md) border border-(--color-edge) bg-(--color-surface-subtle) p-3.5 font-mono text-xs leading-relaxed whitespace-pre-wrap wrap-break-word text-(--color-secondary)"
          data-testid="export-live-preview">{exportedContent}</pre>
      {/if}
    </div>
  </div>

  {#snippet footer()}
    <Button
      variant="secondary"
      size="md"
      onclick={() => void handleCopy()}
      disabled={!canExport}
      data-testid="export-copy-button"
    >
      {#snippet leadingIcon()}
        {#if copied}
          <Check size={15} strokeWidth={2} aria-hidden="true" />
        {:else}
          <Copy size={15} strokeWidth={1.8} aria-hidden="true" />
        {/if}
      {/snippet}
      {copied ? t('highlightsExport.copied') : t('highlightsExport.copy')}
    </Button>
    <Button
      variant="accent"
      size="md"
      onclick={() => void handleSave()}
      disabled={!canExport || isSaving}
      data-testid="export-save-button"
    >
      {#snippet leadingIcon()}
        {#if isSaving}
          <LoaderCircle size={15} strokeWidth={1.8} class="animate-spin" aria-hidden="true" />
        {:else}
          <Download size={15} strokeWidth={1.8} aria-hidden="true" />
        {/if}
      {/snippet}
      {isSaving ? t('highlightsExport.saving') : t('highlightsExport.save')}
    </Button>
  {/snippet}
</Modal>
