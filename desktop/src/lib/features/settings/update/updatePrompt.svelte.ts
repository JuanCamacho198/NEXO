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

/** No bytes for this long while downloading means the download is stuck. */
export const DOWNLOAD_STALL_MS = 15_000;

export type UpdateOffer = {
  installedVersion: string;
  feedVersion: string;
  /** What changed for the reader; empty when the notes list nothing worth showing. */
  highlights: string[];
  /** The release notes as published, for the Settings section. */
  notes: string;
  pubDate: string | null;
};

export type InstallPhase = 'idle' | 'downloading' | 'installed' | 'failed';

export type UpdateStatus =
  | 'idle'
  | 'checking'
  | 'upToDate'
  | 'available'
  | 'offline'
  | 'error'
  | 'downloading'
  | 'ready'
  | 'restarting';

export type UpdateErrorKey =
  | 'update.errorOffline'
  | 'update.errorDisk'
  | 'update.errorCorrupt'
  | 'update.errorServer'
  | 'update.errorUnreachable'
  | 'update.errorMalformed';

type Available = Extract<UpdateCheckState, { status: 'available' }>;
type KeyValueStorage = Pick<Storage, 'getItem' | 'setItem'>;

const LAST_CHECKED_KEY = 'nexo.update.lastCheckedAt';
const AUTO_CHECK_KEY = 'nexo.update.autoCheck';

/** Turns whatever the updater threw into one of the human messages. */
export function describeInstallError(error: unknown): UpdateErrorKey {
  const text = (error instanceof Error ? error.message : String(error ?? '')).toLowerCase();
  if (/no space|disk full|enospc|os error 112|not enough space/.test(text)) {
    return 'update.errorDisk';
  }
  if (/signature|checksum|verif|corrupt|hash|invalid/.test(text)) return 'update.errorCorrupt';
  if (/offline|network|dns|connect|timed? ?out|unreachable|sending request/.test(text)) {
    return 'update.errorOffline';
  }
  return 'update.errorServer';
}

const defaultStorage = (): KeyValueStorage | null => {
  try {
    return globalThis.localStorage ?? null;
  } catch {
    return null;
  }
};

/**
 * The one update state of the app. Settings → About, the update dialog, the
 * launch check and the periodic check all read and feed it, so they never
 * disagree. Status flows idle → checking → upToDate | available | offline |
 * error → downloading → ready → restarting.
 */
export class UpdatePromptState {
  offer = $state<UpdateOffer | null>(null);
  open = $state(false);
  status = $state<UpdateStatus>('idle');
  downloadedBytes = $state(0);
  totalBytes = $state<number | null>(null);
  stalled = $state(false);
  errorKey = $state<UpdateErrorKey | null>(null);
  lastCheckedAt = $state<number | null>(null);
  autoCheck = $state(true);
  private failedDuring: 'check' | 'install' | null = null;
  private generation = 0;
  private stallTimer: ReturnType<typeof setTimeout> | null = null;
  private readonly storage: KeyValueStorage | null;
  private readonly stallMs: number;
  /** The version the reader was last told about, so a re-check does not repeat it. */
  private announcedVersion: string | null = null;

  constructor(
    storage: KeyValueStorage | null = defaultStorage(),
    stallMs: number = DOWNLOAD_STALL_MS,
  ) {
    this.storage = storage;
    this.stallMs = stallMs;
    try {
      const saved = Number(storage?.getItem(LAST_CHECKED_KEY));
      this.lastCheckedAt = Number.isFinite(saved) && saved > 0 ? saved : null;
      this.autoCheck = storage?.getItem(AUTO_CHECK_KEY) !== 'false';
    } catch {
      // Unreadable storage keeps the defaults.
    }
  }

  /** Install-side view of [status], as the dialog reads it. */
  get phase(): InstallPhase {
    if (this.status === 'downloading') return 'downloading';
    if (this.status === 'ready' || this.status === 'restarting') return 'installed';
    if (this.status === 'error' && this.failedDuring === 'install') return 'failed';
    return 'idle';
  }

  private get busy(): boolean {
    return this.status === 'downloading' || this.status === 'ready' || this.status === 'restarting';
  }

  setAutoCheck(enabled: boolean): void {
    this.autoCheck = enabled;
    try {
      this.storage?.setItem(AUTO_CHECK_KEY, String(enabled));
    } catch {
      // Best effort: the choice still holds for this session.
    }
  }

  private markChecked(nowEpochMs: number): void {
    this.lastCheckedAt = nowEpochMs;
    try {
      this.storage?.setItem(LAST_CHECKED_KEY, String(nowEpochMs));
    } catch {
      // Best effort.
    }
  }

  /** Looks for an update and moves the status; a silent (null) result changes nothing. */
  async runCheck(
    deps: UpdateCheckDeps,
    options: { manual: boolean },
  ): Promise<UpdateCheckState | null> {
    if (this.busy || this.status === 'checking') return null;
    const previous = this.status;
    this.status = 'checking';
    let state: UpdateCheckState | null;
    try {
      state = await checkForUpdates(deps, options);
    } catch {
      this.failedDuring = 'check';
      this.errorKey = 'update.errorUnreachable';
      this.status = 'error';
      return null;
    }
    if (!state) {
      this.status = previous;
      return null;
    }
    if (state.status === 'disabled') {
      this.status = 'idle';
    } else if (state.status === 'error') {
      this.failedDuring = 'check';
      if (state.kind === 'OFFLINE') {
        this.errorKey = 'update.errorOffline';
        this.status = 'offline';
      } else {
        this.errorKey =
          state.kind === 'MALFORMED' ? 'update.errorMalformed' : 'update.errorUnreachable';
        this.status = 'error';
      }
    } else if (state.status === 'upToDate') {
      this.offer = null;
      this.status = 'upToDate';
      this.markChecked(deps.nowEpochMs());
    } else if (state.status === 'available') {
      this.present(state, { show: options.manual });
      this.markChecked(deps.nowEpochMs());
    }
    return state;
  }

  /** Holds an available update; `show` also opens the dialog. */
  present(state: Available, options: { show: boolean } = { show: false }): void {
    if (this.offer?.feedVersion !== state.feedVersion) {
      this.downloadedBytes = 0;
      this.totalBytes = null;
    }
    if (!this.busy) {
      this.status = 'available';
      this.stalled = false;
      this.errorKey = null;
      this.failedDuring = null;
    }
    this.offer = {
      installedVersion: state.installedVersion,
      feedVersion: state.feedVersion,
      highlights: releaseHighlights(state.notes ?? ''),
      notes: state.notes ?? '',
      pubDate: state.pubDate ?? null,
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

  private clearStallTimer(): void {
    if (this.stallTimer) clearTimeout(this.stallTimer);
    this.stallTimer = null;
  }

  private armStallTimer(generation: number): void {
    this.clearStallTimer();
    this.stallTimer = setTimeout(() => {
      if (generation === this.generation && this.status === 'downloading') this.stalled = true;
    }, this.stallMs);
  }

  /** Downloads and installs through the signed updater; 'noUpdateAnymore' clears the offer. */
  async install(ports: PluginUpdatePorts): Promise<'installed' | 'noUpdateAnymore' | 'failed'> {
    if (!this.offer || this.status === 'ready' || this.status === 'restarting') return 'failed';
    if (this.status === 'downloading' && !this.stalled) return 'failed';
    const generation = ++this.generation;
    this.status = 'downloading';
    this.stalled = false;
    this.errorKey = null;
    this.failedDuring = null;
    this.downloadedBytes = 0;
    this.totalBytes = null;
    this.armStallTimer(generation);
    try {
      const outcome = await performPluginUpdateNow(ports, (downloaded, total) => {
        if (generation !== this.generation) return;
        this.downloadedBytes = downloaded;
        this.totalBytes = total;
        this.stalled = false;
        this.armStallTimer(generation);
      });
      if (generation !== this.generation) return 'failed';
      this.clearStallTimer();
      if (outcome === 'noUpdateAnymore') {
        this.offer = null;
        this.open = false;
        this.status = 'upToDate';
        return outcome;
      }
      this.status = 'ready';
      return outcome;
    } catch (error) {
      if (generation !== this.generation) return 'failed';
      this.clearStallTimer();
      this.stalled = false;
      this.failedDuring = 'install';
      this.errorKey = describeInstallError(error);
      this.status = 'error';
      return 'failed';
    }
  }

  /** Restarts the app into the installed update. */
  async restart(ports: PluginUpdatePorts): Promise<void> {
    if (this.status !== 'ready') return;
    this.status = 'restarting';
    try {
      await ports.relaunchApp();
    } catch {
      this.status = 'ready';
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

/** Megabytes with one decimal in the reader's locale ("12,4" in Spanish). */
export function formatMegabytes(bytes: number, locale: string): string {
  return new Intl.NumberFormat(locale, {
    minimumFractionDigits: 1,
    maximumFractionDigits: 1,
  }).format(bytes / (1024 * 1024));
}

/**
 * Looks for an update now and then every [intervalMs] while the app is open,
 * honouring "remind me later" and the automatic-check switch. Each available
 * update goes to [onAvailable]. Returns the function that stops the checks.
 */
export function startUpdateChecks(
  deps: () => UpdateCheckDeps,
  onAvailable: (state: Available) => void,
  options: {
    intervalMs?: number;
    isEnabled?: () => boolean;
    prompt?: UpdatePromptState;
  } = {},
): () => void {
  const prompt = options.prompt ?? updatePrompt;
  const run = async (): Promise<void> => {
    if (options.isEnabled && !options.isEnabled()) return;
    try {
      const state = await prompt.runCheck(deps(), { manual: false });
      if (state?.status === 'available') onAvailable(state);
    } catch {
      // A background check never surfaces its own failure.
    }
  };
  void run();
  const timer = setInterval(() => void run(), options.intervalMs ?? UPDATE_RECHECK_INTERVAL_MS);
  return () => clearInterval(timer);
}
