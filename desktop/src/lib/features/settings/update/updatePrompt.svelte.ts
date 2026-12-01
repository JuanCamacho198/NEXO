import { releaseHighlights } from './releaseHighlights';
import {
  checkForUpdates,
  performPluginUpdateNow,
  type PluginUpdatePorts,
  type UpdateCheckDeps,
  type UpdateCheckState,
} from './updateChecker';
import {
  defaultSuppressionStorage,
  recordRemindLater,
  type SuppressionStorage,
} from './updateSuppression';

/** How often an open app looks again; a desktop app can stay open for days. */
export const UPDATE_RECHECK_INTERVAL_MS = 6 * 60 * 60 * 1000;

export type UpdateOffer = {
  installedVersion: string;
  feedVersion: string;
  /** What changed for the reader; empty when the notes list nothing worth showing. */
  highlights: string[];
};

export type InstallPhase = 'idle' | 'downloading' | 'installed' | 'failed';

type Available = Extract<UpdateCheckState, { status: 'available' }>;

/**
 * The one update prompt of the app. Settings → About, the launch check and the
 * periodic check all feed it, and a single dialog (mounted in App.svelte)
 * renders it, so an update can be installed from wherever the reader is.
 */
export class UpdatePromptState {
  offer = $state<UpdateOffer | null>(null);
  open = $state(false);
  phase = $state<InstallPhase>('idle');
  downloadedBytes = $state(0);
  totalBytes = $state<number | null>(null);
  /** The version the reader was last told about, so a re-check does not repeat it. */
  private announcedVersion: string | null = null;

  /** Holds an available update; `show` also opens the dialog. */
  present(state: Available, options: { show: boolean } = { show: false }): void {
    if (this.offer?.feedVersion !== state.feedVersion) {
      this.phase = 'idle';
      this.downloadedBytes = 0;
      this.totalBytes = null;
    }
    this.offer = {
      installedVersion: state.installedVersion,
      feedVersion: state.feedVersion,
      highlights: releaseHighlights(state.notes ?? ''),
    };
    if (options.show) this.open = true;
  }

  /** True the first time a version is worth announcing, false after. */
  claimAnnouncement(version: string): boolean {
    if (this.announcedVersion === version) return false;
    this.announcedVersion = version;
    return true;
  }

  show(): void {
    if (this.offer) this.open = true;
  }

  close(): void {
    this.open = false;
  }

  /** Quiet for this version for a while; a newer version still speaks up. */
  remindLater(
    storage: SuppressionStorage = defaultSuppressionStorage(),
    nowEpochMs = Date.now(),
  ): void {
    if (this.offer) recordRemindLater(storage, this.offer.feedVersion, nowEpochMs);
    this.open = false;
  }

  /** Downloads and installs through the signed updater; 'noUpdateAnymore' clears the offer. */
  async install(ports: PluginUpdatePorts): Promise<'installed' | 'noUpdateAnymore' | 'failed'> {
    if (!this.offer || this.phase === 'downloading') return 'failed';
    this.phase = 'downloading';
    this.downloadedBytes = 0;
    this.totalBytes = null;
    try {
      const outcome = await performPluginUpdateNow(ports, (downloaded, total) => {
        this.downloadedBytes = downloaded;
        this.totalBytes = total;
      });
      if (outcome === 'noUpdateAnymore') {
        this.offer = null;
        this.open = false;
        this.phase = 'idle';
        return outcome;
      }
      this.phase = 'installed';
      return outcome;
    } catch {
      this.phase = 'failed';
      return 'failed';
    }
  }

  /** Whole percent downloaded, or null while the size is unknown. */
  get percent(): number | null {
    if (!this.totalBytes) return null;
    return Math.min(100, Math.round((this.downloadedBytes / this.totalBytes) * 100));
  }
}

export const updatePrompt = new UpdatePromptState();

/** Bytes as megabytes with one decimal, the unit installers are sized in. */
export function megabytes(bytes: number): string {
  return (bytes / (1024 * 1024)).toFixed(1);
}

/**
 * Looks for an update now and then every [intervalMs] while the app is open,
 * honouring "remind me later". Each available update goes to [onAvailable].
 * Returns the function that stops the periodic checks.
 */
export function startUpdateChecks(
  deps: () => UpdateCheckDeps,
  onAvailable: (state: Available) => void,
  options: { intervalMs?: number } = {},
): () => void {
  const run = async (): Promise<void> => {
    try {
      const state = await checkForUpdates(deps(), { manual: false });
      if (state?.status === 'available') onAvailable(state);
    } catch {
      // A background check never surfaces its own failure.
    }
  };
  void run();
  const timer = setInterval(() => void run(), options.intervalMs ?? UPDATE_RECHECK_INTERVAL_MS);
  return () => clearInterval(timer);
}
