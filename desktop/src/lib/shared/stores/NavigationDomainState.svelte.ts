import type { AppRoute } from '$lib/shared/stores/HomeState';
import type { SettingsTab } from '$lib/features/settings/useSettingsRouter.svelte';
import type { AudioPosition } from '$lib/shared/sync/audiobookProgress';

const DOMAIN = {
  LIBRARY: 'library',
  STATS: 'stats',
  SEARCH: 'search',
} as const;

type Domain = (typeof DOMAIN)[keyof typeof DOMAIN];

class NavigationDomainState {
  // ─── State ───
  route = $state<AppRoute>('home');
  previewBookId = $state<string | null>(null);
  shelfDetailsBookId = $state<string | null>(null);
  /** The Settings tab the next visit opens on; null keeps the panel's default. */
  settingsTab = $state<SettingsTab | null>(null);
  /** Library row id of the audiobook open in the player shell. */
  audiobookBookId = $state<string | null>(null);
  /** One-shot position the player applies after the book loads. */
  audiobookStartPosition = $state<AudioPosition | null>(null);
  /** Route the player's back button returns to. */
  private audiobookReturnRoute = $state<AppRoute>('library');
  libraryUnavailableReason = $state<string | null>(null);
  statsUnavailableReason = $state<string | null>(null);
  searchUnavailableReason = $state<string | null>(null);

  readonly DOMAIN = DOMAIN;

  // ─── Navigation ───

  navigateToHome = (): void => {
    this.route = 'home';
    this.shelfDetailsBookId = null;
  };

  navigateToLibrary = (): void => {
    this.route = 'library';
    this.shelfDetailsBookId = null;
  };

  navigateToDiscover = (): void => {
    this.route = 'discover';
    this.shelfDetailsBookId = null;
  };

  navigateToAddons = (): void => {
    this.route = 'addons';
    this.shelfDetailsBookId = null;
  };

  navigateToStats = (): void => {
    this.route = 'stats';
    this.shelfDetailsBookId = null;
  };

  navigateToHighlights = (): void => {
    this.route = 'highlights';
    this.shelfDetailsBookId = null;
  };

  navigateToSettings = (tab: SettingsTab | null = null): void => {
    this.route = 'settings';
    this.settingsTab = tab;
    this.shelfDetailsBookId = null;
  };

  navigateToDictionary = (): void => {
    this.route = 'dictionary';
    this.shelfDetailsBookId = null;
  };

  navigateToStorage = (): void => {
    this.route = 'storage';
    this.shelfDetailsBookId = null;
  };

  navigateToSync = (): void => {
    this.route = 'sync';
    this.shelfDetailsBookId = null;
  };

  openAudiobook = (bookId: string, startPosition: AudioPosition | null = null): void => {
    this.audiobookReturnRoute =
      this.route === 'audiobook' || this.route === 'welcome' ? 'library' : this.route;
    this.audiobookBookId = bookId;
    this.audiobookStartPosition = startPosition;
    this.shelfDetailsBookId = null;
    this.route = 'audiobook';
  };

  closeAudiobook = (): void => {
    const target = this.audiobookReturnRoute;
    this.audiobookBookId = null;
    this.audiobookStartPosition = null;
    this.route = target === 'audiobook' || target === 'welcome' ? 'library' : target;
  };

  backToHome = (): void => {
    this.audiobookBookId = null;
    this.audiobookStartPosition = null;
    this.route = 'home';
  };

  // ─── Domain unavailability ───

  setDomainUnavailable = (domain: Domain, reason: string | null): void => {
    if (domain === DOMAIN.LIBRARY) {
      this.libraryUnavailableReason = reason;
      return;
    }

    if (domain === DOMAIN.STATS) {
      this.statsUnavailableReason = reason;
      return;
    }

    this.searchUnavailableReason = reason;
  };

  // ─── Details ───

  openDetails = (bookId: string): void => {
    this.previewBookId = bookId;
  };

  openShelfDetails = (bookId: string): void => {
    this.previewBookId = bookId;
    this.shelfDetailsBookId = bookId;
  };

  closeShelfDetails = (): void => {
    this.shelfDetailsBookId = null;
  };
}

export const navigationState = new NavigationDomainState();
export { NavigationDomainState };
