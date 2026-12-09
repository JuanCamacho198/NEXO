import { downloadableCatalog } from './downloadableCatalog.svelte';
import { outboxStatus } from '$lib/shared/outbox/outboxStatus.svelte';

/**
 * "Offline" from the outcome of real requests (the shelf listing and the
 * outbox sends), classified by `isNetworkFailure`. Not `navigator.onLine`
 * alone: the webview can report online while requests cannot get out.
 */
export const connectionStatus = {
  get offline(): boolean {
    return downloadableCatalog.offline || outboxStatus.networkDown;
  },
};
