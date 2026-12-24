import { invoke } from '$lib/shared/api/invokeWrapper';

export async function linkAudiobookToEpub(audiobookId: string, epubBookId: string): Promise<void> {
  await invoke<void>('link_audiobook_to_epub', { audiobookId, epubBookId });
}

export async function unlinkAudiobookEpub(audiobookId: string): Promise<void> {
  await invoke<void>('unlink_audiobook_epub', { audiobookId });
}

export async function getLinkedEpubForAudiobook(audiobookId: string): Promise<string | null> {
  const linked = await invoke<string | null>('get_linked_epub_for_audiobook', { audiobookId });
  return typeof linked === 'string' && linked.trim() !== '' ? linked : null;
}

export async function getLinkedAudiobookForEpub(epubBookId: string): Promise<string | null> {
  const linked = await invoke<string | null>('get_linked_audiobook_for_epub', { epubBookId });
  return typeof linked === 'string' && linked.trim() !== '' ? linked : null;
}
