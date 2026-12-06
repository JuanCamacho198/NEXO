/**
 * SyncView simplification.
 *
 * The screen used to expose raw engineering state (Sync Health grid, outbox
 * depth, raw realtime/scope codes, a duplicated Devices section and a
 * dead Conflicts section) with hardcoded English. These tests pin the
 * replacement: one human status line, a secondary manual-sync action, and an
 * Advanced disclosure that keeps the scope toggles and raw support values.
 */
import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { tick } from 'svelte';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  recordDiscarded,
  resetDiscardedCountsForTest,
} from '$lib/shared/stores/discardedChanges.svelte';
import { recordServerDate, resetClockOffsetForTest } from '$lib/shared/stores/clockOffset.svelte';

type Health = {
  lastSyncAt: string | null;
  pendingCount: number;
  lastError: string | null;
  realtimeStatus: string;
} | null;

const { syncHealthMock, authMock, driveMock, syncMetadataMock, flushThenCatchUpMock } = vi.hoisted(
  () => ({
    syncHealthMock: {
      health: null as Health,
      scopes: {} as Record<string, boolean>,
      conflicts: [] as unknown[],
      refresh: vi.fn(),
      startPoll: vi.fn(),
      stopPoll: vi.fn(),
      setScopeEnabled: vi.fn(),
      isScopeEnabled: vi.fn(() => true),
      resolveConflict: vi.fn(),
    },
    authMock: { isAuthenticated: true, userId: 'user-1234' },
    driveMock: {
      isAuthorized: false,
      isConnecting: false,
      lastError: null as string | null,
    },
    syncMetadataMock: vi.fn(),
    flushThenCatchUpMock: vi.fn(),
  }),
);

vi.mock('$lib/shared/stores/SyncHealthState.svelte', () => ({ syncHealthState: syncHealthMock }));
vi.mock('$lib/shared/services/SyncService', () => ({
  SyncService: { syncMetadata: syncMetadataMock, flushThenCatchUp: flushThenCatchUpMock },
}));
vi.mock('$lib/shared/stores/AuthState.svelte', () => ({ authState: authMock }));
vi.mock('$lib/shared/stores/driveState.svelte', () => ({ driveState: driveMock }));
vi.mock('$lib/shared/services/DriveConnectService', () => ({
  beginDriveConnect: vi.fn(),
  disconnectDrive: vi.fn(),
  isDriveAuthorized: vi.fn().mockResolvedValue(false),
}));
vi.mock('$lib/shared/stores/ToastQueue.svelte', () => ({ pushToast: vi.fn() }));

import SyncView from '$lib/features/sync/components/SyncView.svelte';

const dictionary: Record<string, string> = {
  'sync.title': 'Sincronización',
  'sync.subtitle': 'Estado de sincronización y respaldo en la nube.',
  'sync.status.syncing': 'Sincronizando…',
  'sync.status.failed': 'No se pudo sincronizar',
  'sync.status.pending': 'Falta subir algo',
  'sync.status.upToDate': 'Todo al día',
  'sync.lastSynced.label': 'Última sincronización',
  'sync.lastSynced.never': 'Nunca',
  'sync.pending.label': 'Pendientes de enviar',
  'sync.pending.one': '{{count}} cambio',
  'sync.pending.other': '{{count}} cambios',
  'sync.discarded.one': '{{count}} cambio no se pudo enviar y se descartó',
  'sync.discarded.other': '{{count}} cambios no se pudieron enviar y se descartaron',
  'sync.clockOff': 'El reloj de tu dispositivo tiene un desfase de {{minutes}} min.',
  'sync.relative.now': 'ahora mismo',
  'sync.relative.minutes': 'hace {{count}} min',
  'sync.relative.hours': 'hace {{count}} h',
  'sync.relative.days': 'hace {{count}} d',
  'settings.sync.signedOut': 'Sin sesión',
  'settings.sync.syncNow': 'Sincronizar ahora',
  'settings.notifications.syncingNow': 'Sincronizando...',
  'settings.authDescription': 'Inicia sesión para sincronizar tus datos',
  'error.retry': 'Reintentar',
  'sync.advanced.title': 'Avanzado',
  'sync.scope.title': 'Qué se sincroniza',
  'sync.scope.hint': 'Los ámbitos desactivados quedan en cola hasta que vuelvas a activarlos.',
  'sync.scope.group.annotations': 'Resaltados y notas',
  'sync.scope.progress': 'Progreso de lectura',
  'sync.scope.bookmarks': 'Marcadores',
  'sync.scope.highlights': 'Resaltados',
  'sync.scope.sessions': 'Sesiones de lectura',
  'sync.scope.catalog': 'Catálogo',
  'sync.scope.dictionary': 'Diccionario',
  'sync.raw.title': 'Detalles técnicos',
  'sync.raw.realtime': 'Conexión en tiempo real',
  'sync.raw.lastError': 'Último error',
  'sync.raw.none': 'Ninguno',
  'settings.sync.drive.title': 'Google Drive',
  'settings.sync.drive.description': 'Copia de seguridad en la nube.',
  'settings.sync.drive.notConnected': 'No conectado',
  'settings.sync.drive.connect': 'Conectar Drive',
  'settings.sync.drive.connected': 'Conectado',
  'settings.sync.drive.disconnect': 'Desconectar',
  'settings.sync.drive.connecting': 'Conectando...',
  'errors.commandFailure': 'Fallo desconocido del comando',
};

const t = (key: string, params?: Record<string, string | number>): string => {
  let result = dictionary[key] ?? key;
  for (const [k, v] of Object.entries(params ?? {})) {
    result = result.replace(`{{${k}}}`, String(v));
  }
  return result;
};

function renderView(overrides: Partial<typeof syncHealthMock> = {}): ReturnType<typeof render> {
  Object.assign(syncHealthMock, overrides);
  return render(SyncView, { props: { t } });
}

describe('SyncView simplification', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    authMock.isAuthenticated = true;
    driveMock.isAuthorized = false;
    driveMock.isConnecting = false;
    driveMock.lastError = null;
    syncHealthMock.health = {
      lastSyncAt: new Date().toISOString(),
      pendingCount: 0,
      lastError: null,
      realtimeStatus: 'connected',
    };
    syncHealthMock.scopes = {
      progress: true,
      bookmarks: true,
      highlights: true,
      sessions: true,
      catalog: true,
      dictionary: false,
    };
    syncMetadataMock.mockResolvedValue(undefined);
    flushThenCatchUpMock.mockResolvedValue(undefined);
    localStorage.clear();
    resetDiscardedCountsForTest();
    resetClockOffsetForTest();
  });

  it('shows one up-to-date status line', () => {
    renderView();

    const status = screen.getByTestId('sync-status');
    expect(status).toHaveTextContent('Todo al día');
    expect(status).toHaveAttribute('aria-live', 'polite');
    expect(status).toHaveAttribute('role', 'status');
  });

  it('says when the last download from the server finished, relative to now', () => {
    renderView({
      health: {
        lastSyncAt: new Date(Date.now() - 5 * 60_000).toISOString(),
        pendingCount: 0,
        lastError: null,
        realtimeStatus: 'connected',
      },
    });

    expect(screen.getByTestId('sync-last-synced')).toHaveTextContent('hace 5 min');
    expect(screen.getByText('Última sincronización')).toBeInTheDocument();
  });

  it('says never when this account has not completed a download', () => {
    renderView({
      health: { lastSyncAt: null, pendingCount: 0, lastError: null, realtimeStatus: 'connected' },
    });

    expect(screen.getByTestId('sync-last-synced')).toHaveTextContent('Nunca');
  });

  it('shows the real count of changes waiting to be sent', () => {
    renderView({
      health: { lastSyncAt: null, pendingCount: 3, lastError: null, realtimeStatus: 'connected' },
    });
    expect(screen.getByTestId('sync-pending')).toHaveTextContent('3 cambios');
  });

  it('uses the singular for one waiting change', () => {
    renderView({
      health: { lastSyncAt: null, pendingCount: 1, lastError: null, realtimeStatus: 'connected' },
    });
    expect(screen.getByTestId('sync-pending')).toHaveTextContent('1 cambio');
    expect(screen.getByTestId('sync-pending')).not.toHaveTextContent('cambios');
  });

  it('hides the discarded line while nothing has been discarded', () => {
    renderView();
    expect(screen.queryByTestId('sync-discarded')).not.toBeInTheDocument();
  });

  it('says how many of this account’s changes were discarded', () => {
    recordDiscarded('user-1234', 2);
    renderView();
    expect(screen.getByTestId('sync-discarded')).toHaveTextContent(
      '2 cambios no se pudieron enviar y se descartaron',
    );
  });

  it('uses the singular for one discarded change', () => {
    recordDiscarded('user-1234', 1);
    renderView();
    expect(screen.getByTestId('sync-discarded')).toHaveTextContent(
      '1 cambio no se pudo enviar y se descartó',
    );
  });

  it('does not show another account’s discarded changes', () => {
    recordDiscarded('someone-else', 5);
    renderView();
    expect(screen.queryByTestId('sync-discarded')).not.toBeInTheDocument();
  });

  it('hides the clock warning while the offset is unknown', () => {
    renderView();
    expect(screen.queryByTestId('sync-clock-off')).not.toBeInTheDocument();
  });

  it('hides the clock warning within two minutes of the server', () => {
    const server = Date.UTC(2026, 11, 5, 12, 0, 0);
    recordServerDate(new Date(server).toUTCString(), server + 90_000);
    renderView();
    expect(screen.queryByTestId('sync-clock-off')).not.toBeInTheDocument();
  });

  it('warns with the minutes the device clock is off beyond two minutes', () => {
    const server = Date.UTC(2026, 11, 5, 12, 0, 0);
    recordServerDate(new Date(server).toUTCString(), server - 6 * 60_000);
    renderView();
    expect(screen.getByTestId('sync-clock-off')).toHaveTextContent(
      'El reloj de tu dispositivo tiene un desfase de 6 min.',
    );
  });

  it('manual sync also pushes and pulls, so the last-synced time is earned', async () => {
    renderView();
    await fireEvent.click(screen.getByRole('button', { name: 'Sincronizar ahora' }));
    await waitFor(() => expect(flushThenCatchUpMock).toHaveBeenCalledTimes(1));
    expect(syncHealthMock.refresh).toHaveBeenCalled();
  });

  it('shows the pending status line when items are waiting', () => {
    renderView({
      health: {
        lastSyncAt: null,
        pendingCount: 3,
        lastError: null,
        realtimeStatus: 'connected',
      },
    });

    expect(screen.getByTestId('sync-status')).toHaveTextContent('Falta subir algo');
  });

  it('shows the failure status line with a translated retry action', () => {
    renderView({
      health: {
        lastSyncAt: null,
        pendingCount: 0,
        lastError: 'BOOM_RAW_ERROR',
        realtimeStatus: 'error',
      },
    });

    const status = screen.getByTestId('sync-status');
    expect(status).toHaveTextContent('No se pudo sincronizar');
    // The raw backend message never becomes the headline.
    expect(status).not.toHaveTextContent('BOOM_RAW_ERROR');
    expect(screen.getByRole('button', { name: 'Reintentar' })).toBeInTheDocument();
  });

  it('one primary action on failure: retry is primary, manual sync steps back', () => {
    renderView({
      health: {
        lastSyncAt: null,
        pendingCount: 0,
        lastError: 'BOOM_RAW_ERROR',
        realtimeStatus: 'error',
      },
    });

    // T16 (#20): in the error state "Reintentar" and "Sincronizar ahora" ran the
    // same handler side by side, so the screen offered two primary buttons for
    // one task. The retry keeps the primary affordance; the standing manual
    // action stays reachable but stops competing for the same decision.
    const retry = screen.getByRole('button', { name: 'Reintentar' });
    const manual = screen.getByRole('button', { name: 'Sincronizar ahora' });

    expect(retry.getAttribute('data-action-emphasis')).toBe('primary');
    expect(manual.getAttribute('data-action-emphasis')).toBe('secondary');
  });

  it('shows the syncing status line while a manual run is in flight', async () => {
    let resolveSync: () => void = () => {};
    syncMetadataMock.mockImplementationOnce(
      () =>
        new Promise<void>((resolve) => {
          resolveSync = resolve;
        }),
    );

    renderView();
    await fireEvent.click(screen.getByRole('button', { name: 'Sincronizar ahora' }));
    await tick();

    expect(screen.getByTestId('sync-status')).toHaveTextContent('Sincronizando…');

    resolveSync();
    await waitFor(() => expect(screen.getByTestId('sync-status')).toHaveTextContent('Todo al día'));
  });

  it('shows the signed-out line and disables manual sync when not authenticated', () => {
    authMock.isAuthenticated = false;
    renderView();

    expect(screen.getByTestId('sync-status')).toHaveTextContent('Sin sesión');
    expect(screen.queryByTestId('sync-last-synced')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Sincronizar ahora' })).toBeDisabled();
  });

  it('keeps scope toggles behind a collapsed Advanced disclosure and preserves their behaviour', async () => {
    const { container } = renderView();

    const details = container.querySelector('details');
    expect(details).not.toBeNull();
    expect(details?.open).toBe(false);
    expect(screen.getByText('Avanzado')).toBeInTheDocument();

    // All six scopes remain, grouped under human headings.
    expect(screen.getAllByRole('checkbox')).toHaveLength(6);
    expect(screen.getByText('Progreso de lectura')).toBeInTheDocument();
    expect(screen.getByText('Resaltados y notas')).toBeInTheDocument();

    await fireEvent.click(screen.getByLabelText('Marcadores'));
    expect(syncHealthMock.setScopeEnabled).toHaveBeenCalledWith('bookmarks', false);
  });

  it('removes the old English sections and keeps no hardcoded English copy', () => {
    const { container } = renderView();

    expect(screen.queryByText('Sync Health')).not.toBeInTheDocument();
    expect(screen.queryByText('Devices')).not.toBeInTheDocument();
    expect(screen.queryByText('Conflicts')).not.toBeInTheDocument();
    expect(screen.queryByText(/outbox depth/i)).not.toBeInTheDocument();
    expect(screen.queryByText('Keep local')).not.toBeInTheDocument();
    expect(screen.queryByText('Keep remote')).not.toBeInTheDocument();
    expect(screen.queryByText('Sync scopes')).not.toBeInTheDocument();
    expect(screen.queryByText('Last error')).not.toBeInTheDocument();

    const text = container.textContent ?? '';
    for (const banned of [
      'Sync Health',
      'outbox depth',
      'Keep local',
      'Keep remote',
      'Sync scopes',
      'Disabled scopes',
      'No devices',
      'Remove stale',
      'Remove this device?',
      'just now',
      'm ago',
      'LWW',
    ]) {
      expect(text).not.toContain(banned);
    }
  });
});
