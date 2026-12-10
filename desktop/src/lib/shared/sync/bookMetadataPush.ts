import { SyncOutboxDao } from '$lib/shared/outbox/SyncOutboxDao';
import { authState } from '$lib/shared/stores/AuthState.svelte';

export const OUTBOX_BOOK_METADATA = 'BOOK_METADATA';

export type BookDescriptiveMetadata = {
  description: string | null;
  publisher: string | null;
  tags: string[];
};

export async function enqueueBookMetadataPush(
  bookId: string,
  metadata: BookDescriptiveMetadata,
  options: { fillOnly?: boolean } = {},
  deps: {
    dao: Pick<SyncOutboxDao, 'addCoalesced'>;
    userId: () => string | null;
    now: () => string;
  } = {
    dao: new SyncOutboxDao(),
    userId: () => authState.userId,
    now: () => new Date().toISOString(),
  },
): Promise<void> {
  const userId = deps.userId();
  if (!userId) return;
  await deps.dao.addCoalesced(
    OUTBOX_BOOK_METADATA,
    bookId,
    'UPSERT',
    JSON.stringify({
      userId,
      ...metadata,
      ...(options.fillOnly ? { fillOnly: true } : {}),
      updatedAt: deps.now(),
    }),
  );
}
