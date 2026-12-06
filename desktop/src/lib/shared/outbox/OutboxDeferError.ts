/**
 * Thrown by an outbox handler that cannot send a row right now for a reason
 * that is not the row's fault (no live session, no signed-in owner). The
 * outbox keeps the row exactly as it was: not deleted, no retry counted.
 * Returning normally would mean "sent" and delete the row; throwing anything
 * else would count a failed retry.
 */
export class OutboxDeferError extends Error {
  constructor(reason: string) {
    super(reason);
    this.name = 'OutboxDeferError';
  }
}
