<script lang="ts">
  import ArrowLeft from 'lucide-svelte/icons/arrow-left';
  import X from 'lucide-svelte/icons/x';
  import type { MessageKey } from '$lib/shared/i18n';
  import type { EpubJumpPoint } from '$lib/features/reader/viewer-epub/useEpubJumpHistory.svelte';
  import { hasEditableContext } from '$lib/features/reader/viewer-epub/keyboardNav';

  type Props = {
    target: EpubJumpPoint | null;
    isFullscreen?: boolean;
    chromeVisible?: boolean;
    onJumpBack: () => void;
    onDismiss: () => void;
    t: (key: MessageKey, params?: Record<string, string | number>) => string;
  };

  let {
    target,
    isFullscreen = false,
    chromeVisible = true,
    onJumpBack,
    onDismiss,
    t,
  }: Props = $props();

  const labelText = $derived.by(() => {
    if (!target) return '';
    const trimmed = target.label.trim();
    return trimmed.length > 0 ? t('reader.jumpBackTo', { label: trimmed }) : t('reader.jumpBack');
  });

  const bottomOffsetClass = $derived(
    isFullscreen ? (chromeVisible ? 'bottom-20' : 'bottom-5') : 'bottom-4',
  );

  function hasOpenModal(): boolean {
    if (typeof document === 'undefined') return false;
    return document.querySelector('[role="dialog"][aria-modal="true"]') !== null;
  }

  function handleWindowKeydown(event: KeyboardEvent): void {
    if (!target) return;
    if (event.defaultPrevented || event.repeat) return;
    if (!event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    if (event.key !== 'ArrowLeft') return;
    if (hasEditableContext(event.target as Element | null)) return;
    if (hasOpenModal()) return;
    event.preventDefault();
    onJumpBack();
  }
</script>

<svelte:window onkeydown={handleWindowKeydown} />

{#if target}
  <div
    data-testid="reader-jump-back-pill"
    role="region"
    aria-label={labelText}
    class="pointer-events-auto absolute left-4 z-30 flex max-w-[calc(100%-2rem)] items-center gap-0.5 rounded-full border border-(--color-border) bg-(--color-surface)/95 p-1 text-xs font-medium text-(--color-text) shadow-lg backdrop-blur-md motion-safe:transition-[bottom,opacity,transform] motion-safe:duration-200 motion-reduce:transition-none {bottomOffsetClass}"
  >
    <button
      type="button"
      data-testid="reader-jump-back-btn"
      onclick={onJumpBack}
      title={`${labelText} (Alt+←)`}
      class="flex min-w-0 cursor-pointer items-center gap-1.5 rounded-full px-2.5 py-1 text-left text-(--color-text) hover:bg-(--color-border)/25 focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-(--color-accent-blue)"
    >
      <ArrowLeft size={14} strokeWidth={2} class="shrink-0 opacity-80" aria-hidden="true" />
      <span class="max-w-60 truncate">{labelText}</span>
    </button>
    <button
      type="button"
      data-testid="reader-jump-back-dismiss"
      onclick={onDismiss}
      aria-label={t('reader.jumpBackDismiss')}
      class="flex h-6 w-6 shrink-0 cursor-pointer items-center justify-center rounded-full text-(--color-text-muted) hover:bg-(--color-border)/25 hover:text-(--color-text) focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-(--color-accent-blue)"
    >
      <X size={13} strokeWidth={2} aria-hidden="true" />
    </button>
  </div>
{/if}
