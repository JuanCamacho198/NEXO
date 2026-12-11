import type { MessageKey } from '$lib/shared/i18n';
import type { ReaderBook } from '$lib/shared/types';
import { pushToast } from '$lib/shared/stores/ToastQueue.svelte';
import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
import { discoverState } from '$lib/features/discover/DiscoverDomainState.svelte';
import { openableLibraryBook } from '$lib/features/discover/discoverLibraryMatch';
import { sampleBookFor } from './tourSteps';

type Params = {
  locale: string;
  t: (key: MessageKey, params?: Record<string, string | number>) => string;
  onOpenBook: (book: ReaderBook) => void;
};

export async function openSampleBook({ locale, t, onOpenBook }: Params): Promise<void> {
  const book = sampleBookFor(locale);
  const existing = openableLibraryBook(libraryState.getBookById(book.id));
  if (existing) {
    onOpenBook(existing);
    return;
  }
  const offline = (): void => pushToast('info', t('tour_sample_book_offline'));
  if (typeof navigator !== 'undefined' && navigator.onLine === false) {
    offline();
    return;
  }
  pushToast('info', t('discover.downloading'));
  try {
    await discoverState.startDownloadUrl(book, book.downloadUrl ?? '');
  } catch {
    offline();
    return;
  }
  const imported = openableLibraryBook(libraryState.getBookById(book.id));
  if (discoverState.downloadState === 'imported' && imported) onOpenBook(imported);
  else offline();
}
