import type { DefinitionResult } from '$lib/shared/ports/DictionaryLookupPort';
import type { TranslationOutcome } from '$lib/shared/ports/TranslationPort';

/**
 * Offline behaviour of "Definir" and "Traducir", shared by both tabs.
 *
 * The saved lookups (Rust, per account) are read BEFORE the network, so an
 * answer that arrives while the app is offline can only have come from them:
 * that is what earns the "Saved offline" label. A lookup that could not reach
 * its service tells the connection monitor, so the app shows offline and starts
 * probing for the way back.
 */
export type LookupConnection = {
  readonly offline: boolean;
  reportUnreachable(): void;
};

export function settleDefinition(
  result: DefinitionResult,
  connection: LookupConnection,
): DefinitionResult {
  if (result.offline) {
    connection.reportUnreachable();
    return result;
  }
  if (connection.offline && result.definitions.length > 0) {
    return { ...result, savedOffline: true };
  }
  return result;
}

export function settleTranslation(
  outcome: TranslationOutcome,
  connection: LookupConnection,
): TranslationOutcome {
  if (outcome.status === 'offline') {
    connection.reportUnreachable();
    return outcome;
  }
  if (outcome.status === 'ok' && connection.offline) {
    return { ...outcome, savedOffline: true };
  }
  return outcome;
}
