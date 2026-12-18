import { appState } from '$lib/shared/stores/AppState.svelte';
import { libraryState } from '$lib/shared/stores/LibraryDomainState.svelte';
import { navigationState } from '$lib/shared/stores/NavigationDomainState.svelte';

/**
 * Opens an imported torrent book in the desktop reader by its bookId.
 * If the freshly imported book is not yet in the in-memory library list,
 * refreshes the library once before opening. Falls back to the library shelf
 * details view if the book is still unavailable.
 */
export async function openImportedBook(bookId: string): Promise<boolean> {
  const id = bookId.trim();
  if (!id) return false;
  let book = libraryState.getBookById(id);
  if (!book) {
    try {
      await appState.loadLibrary();
    } catch {
      // Fallback below handles a missing book safely.
    }
    book = libraryState.getBookById(id);
  }
  if (book) {
    await appState.startReading(book);
    return true;
  }
  navigationState.navigateToLibrary();
  navigationState.openShelfDetails(id);
  return true;
}
