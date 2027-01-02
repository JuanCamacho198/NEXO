<script lang="ts">
  import X from 'lucide-svelte/icons/x';
  import SafeCover from '$lib/features/library/components/SafeCover.svelte';
  import type { MessageKey } from '$lib/shared/i18n/messages.en';

  type Translate = (key: MessageKey, params?: Record<string, string | number>) => string;

  let {
    open = $bindable(false),
    coverPath,
    title,
    t,
    onClose = undefined,
  }: {
    open: boolean;
    coverPath: string | null | undefined;
    title: string;
    t: Translate;
    onClose?: () => void;
  } = $props();

  let closeButton: HTMLButtonElement | undefined = $state();
  const normalizedPath = $derived((coverPath ?? '').trim());
  const isVisible = $derived(open && normalizedPath.length > 0);

  function close(): void {
    if (!open) return;
    open = false;
    onClose?.();
  }

  $effect(() => {
    if (!isVisible || typeof window === 'undefined') return;
    const onKeyDown = (event: KeyboardEvent): void => {
      if (event.key !== 'Escape') return;
      event.preventDefault();
      event.stopImmediatePropagation();
      close();
    };
    window.addEventListener('keydown', onKeyDown, true);
    queueMicrotask(() => closeButton?.focus());
    return () => {
      window.removeEventListener('keydown', onKeyDown, true);
    };
  });
</script>

{#if isVisible}
  <div
    role="dialog"
    aria-modal="true"
    aria-label={t('cover.lightbox.aria', { title })}
    data-testid="cover-lightbox-modal"
    class="cover-lightbox-backdrop fixed inset-0 z-110 flex items-center justify-center bg-black/85 p-6 backdrop-blur-md"
  >
    <button
      type="button"
      tabindex="-1"
      onclick={close}
      aria-label={t('cover.lightbox.close')}
      data-testid="cover-lightbox-backdrop"
      class="absolute inset-0 cursor-default border-0 bg-transparent p-0"
    ></button>

    <button
      bind:this={closeButton}
      type="button"
      onclick={close}
      aria-label={t('cover.lightbox.close')}
      data-testid="cover-lightbox-close"
      class="fixed top-5 right-5 z-20 inline-flex size-10 cursor-pointer items-center justify-center rounded-full border border-white/15 bg-black/60 text-white/90 transition-colors hover:bg-black/80 hover:text-white focus-visible:ring-2 focus-visible:ring-white focus-visible:outline-none"
    >
      <X size={20} strokeWidth={2.2} aria-hidden="true" />
    </button>

    <div
      data-testid="cover-lightbox-frame"
      class="pointer-events-none relative z-10 flex max-h-[88vh] max-w-[90vw] flex-col items-center justify-center gap-3"
    >
      <SafeCover
        path={normalizedPath}
        alt={title}
        className="pointer-events-auto max-h-[84vh] max-w-[88vw] rounded-xl object-contain shadow-2xl"
      />
    </div>
  </div>
{/if}

<style>
  .cover-lightbox-backdrop {
    animation: cover-lightbox-fade 160ms var(--ease-out, ease-out);
  }

  @keyframes cover-lightbox-fade {
    from {
      opacity: 0;
    }
    to {
      opacity: 1;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    .cover-lightbox-backdrop {
      animation: none;
    }
  }
</style>
