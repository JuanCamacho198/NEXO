import type { AudiobookPlayerStore } from './audiobookPlayerStore.svelte';

export function useAudiobookKeyboardShortcuts(getPlayer: () => AudiobookPlayerStore): void {
  $effect(() => {
    const onKeydown = (event: KeyboardEvent): void => {
      if (event.ctrlKey || event.metaKey || event.altKey) return;
      const target = event.target as HTMLElement | null;
      if (target) {
        const tag = target.tagName;
        if (
          tag === 'INPUT' ||
          tag === 'TEXTAREA' ||
          tag === 'SELECT' ||
          tag === 'BUTTON' ||
          tag === 'A' ||
          target.isContentEditable
        ) {
          return;
        }
      }
      const player = getPlayer();
      if (event.key === ' ') {
        event.preventDefault();
        void player.togglePlayPause();
      } else if (event.key === 'ArrowLeft') {
        event.preventDefault();
        player.skipBack15s();
      } else if (event.key === 'ArrowRight') {
        event.preventDefault();
        player.skipForward30s();
      }
    };
    window.addEventListener('keydown', onKeydown);
    return () => window.removeEventListener('keydown', onKeydown);
  });
}
