type OutboxChangeListener = () => void;

const listeners = new Set<OutboxChangeListener>();

/** Subscribe to "a row was queued or removed". Returns the unsubscribe. */
export function onOutboxChanged(listener: OutboxChangeListener): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function emitOutboxChanged(): void {
  for (const listener of listeners) listener();
}
