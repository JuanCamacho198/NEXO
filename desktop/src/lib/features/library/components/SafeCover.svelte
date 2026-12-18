<script lang="ts">
  import { convertFileSrc } from '@tauri-apps/api/core';
  import { readFile } from '@tauri-apps/plugin-fs';
  import { onDestroy, untrack } from 'svelte';
  import { logger } from '$lib/shared/logger/Logger';

  let {
    path,
    alt = 'Cover',
    className = '',
    fallback,
  }: {
    path: string;
    alt?: string;
    className?: string;
    fallback?: import('svelte').Snippet;
  } = $props();

  let objectUrl = $state<string | null>(null);
  let assetFailed = $state(false);
  let error = $state(false);

  const trimmedPath = $derived(path?.trim() ?? '');

  /** Remote cover references (signed/public URL) bypass Tauri fs and render directly. */
  const isRemote = $derived(/^https?:\/\//i.test(trimmedPath));

  /**
   * Local covers stream directly via Tauri's `asset://` protocol so WebView2's
   * native image decoder and HTTP disk cache own the bytes instead of copying
   * every cover through IPC into JS `Uint8Array` + `Blob` heap memory.
   */
  const assetSrc = $derived.by(() => {
    if (!trimmedPath || isRemote || assetFailed) {
      return null;
    }
    try {
      return convertFileSrc(trimmedPath);
    } catch {
      return null;
    }
  });

  const releaseObjectUrl = (): void => {
    if (!objectUrl) {
      return;
    }

    URL.revokeObjectURL(objectUrl);
    objectUrl = null;
  };

  async function loadBlobFallback(targetPath: string): Promise<void> {
    try {
      const bytes = await readFile(targetPath);
      if (!bytes || bytes.length === 0) {
        releaseObjectUrl();
        error = true;
        return;
      }

      const blob = new Blob([bytes], { type: 'image/png' });
      releaseObjectUrl();
      objectUrl = URL.createObjectURL(blob);
      error = false;
    } catch (e) {
      logger.error(
        '[SafeCover] Failed to read cover file:',
        { path: targetPath, error: e instanceof Error ? e.message : String(e) },
        'library',
      );
      releaseObjectUrl();
      error = true;
    }
  }

  $effect(() => {
    // Reset state whenever the cover path changes (untrack objectUrl so
    // populating the blob fallback does not re-run and revoke itself).
    const nextPath = trimmedPath;
    untrack(() => {
      releaseObjectUrl();
      assetFailed = false;
      error = nextPath.length === 0;
    });
  });

  onDestroy(() => {
    releaseObjectUrl();
  });
</script>

{#if isRemote && !error}
  <img
    src={trimmedPath}
    {alt}
    class={className}
    loading="lazy"
    decoding="async"
    onerror={() => {
      error = true;
    }}
  />
{:else if assetSrc && !error}
  <img
    src={assetSrc}
    {alt}
    class={className}
    loading="lazy"
    decoding="async"
    onerror={() => {
      assetFailed = true;
      void loadBlobFallback(trimmedPath);
    }}
  />
{:else if objectUrl && !error}
  <img
    src={objectUrl}
    {alt}
    class={className}
    loading="lazy"
    decoding="async"
    onerror={() => {
      releaseObjectUrl();
      error = true;
    }}
  />
{:else if fallback}
  {@render fallback()}
{:else}
  <div
    class={`${className} flex items-center justify-center bg-gradient-to-br from-[#f2ede0] to-[#e4d5ba] text-[#5d4a33] border border-(--color-border,#d6d3ce) font-bold`}
    role="img"
    aria-label={alt}
  >
    <span>{alt?.trim().slice(0, 1).toUpperCase() || 'B'}</span>
  </div>
{/if}
