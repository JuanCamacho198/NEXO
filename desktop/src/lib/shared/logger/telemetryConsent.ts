import { invoke } from '@tauri-apps/api/core';

/**
 * Tells the Rust crash reporter whether the user allows telemetry. Rust cannot
 * read localStorage, so it stays closed until this has been called.
 */
export const syncTelemetryConsent = async (enabled: boolean): Promise<void> => {
  try {
    await invoke('setTelemetryConsent', { enabled });
  } catch {
    // Outside Tauri (tests, web preview) or a failed IPC: Rust keeps its last
    // recorded value, which defaults to "send nothing".
  }
};
