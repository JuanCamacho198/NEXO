<script lang="ts">
  import EpubNativeViewer from '$lib/features/reader/viewer-epub/EpubNativeViewer.svelte';

  let {
    book,
    t,
  }: {
    book: { id: string; filePath: string };
    t: (key: string) => string;
  } = $props();
</script>

<EpubNativeViewer filePath={book.filePath} bookId={book.id} {t} />
