import { invoke } from '$lib/shared/api/invokeWrapper';
import {
  enqueueBookMetadataPush,
  type BookDescriptiveMetadata,
} from '$lib/shared/sync/bookMetadataPush';

type Batch = {
  scanned: number;
  filled: number;
  lastId: string | null;
  changed?: Array<{ bookId: string } & BookDescriptiveMetadata>;
};

const BATCH_SIZE = 10;
const MAX_BATCHES = 50;
const PAUSE_MS = 400;

export async function runDescriptiveBackfill(
  deps: {
    invokeBatch: (afterId: string | null, limit: number) => Promise<Batch>;
    pause: (ms: number) => Promise<void>;
    enqueuePush: (bookId: string, metadata: BookDescriptiveMetadata) => Promise<void>;
  } = {
    invokeBatch: (afterId, limit) =>
      invoke<Batch>('backfillBookDescriptiveMetadata', { afterId, limit }),
    pause: (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
    enqueuePush: (bookId, metadata) =>
      enqueueBookMetadataPush(bookId, metadata, { fillOnly: true }),
  },
): Promise<number> {
  let afterId: string | null = null;
  let filled = 0;
  for (let i = 0; i < MAX_BATCHES; i++) {
    const batch = await deps.invokeBatch(afterId, BATCH_SIZE);
    filled += batch.filled;
    for (const { bookId, ...metadata } of batch.changed ?? []) {
      await deps.enqueuePush(bookId, metadata).catch(() => {});
    }
    if (batch.scanned < BATCH_SIZE || !batch.lastId) break;
    afterId = batch.lastId;
    await deps.pause(PAUSE_MS);
  }
  return filled;
}
