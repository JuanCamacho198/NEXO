import { downloadableCatalog } from './downloadableCatalog.svelte';
import { createConnectionMonitor } from './connectionMonitor.svelte';
import { outboxStatus } from '$lib/shared/outbox/outboxStatus.svelte';
import { getSupabaseAnonKey, getSupabaseUrl } from '$lib/services/supabase';

const PROBE_TIMEOUT_MS = 3_000;

/** Any HTTP answer from the auth health endpoint means the backend is reachable. */
async function probeSupabase(): Promise<boolean> {
  try {
    await fetch(`${getSupabaseUrl()}/auth/v1/health`, {
      method: 'GET',
      headers: { apikey: getSupabaseAnonKey() },
      cache: 'no-store',
      signal: AbortSignal.timeout(PROBE_TIMEOUT_MS),
    });
    return true;
  } catch {
    return false;
  }
}

export const connectionStatus = createConnectionMonitor({
  sourcesOffline: () => downloadableCatalog.offline || outboxStatus.networkDown,
  probe: probeSupabase,
  clearSources: () => {
    outboxStatus.reportReachable(true);
    if (downloadableCatalog.offline) {
      downloadableCatalog.clearOffline();
      void downloadableCatalog.loadAvailableFromDrive().catch(() => undefined);
    }
  },
});
