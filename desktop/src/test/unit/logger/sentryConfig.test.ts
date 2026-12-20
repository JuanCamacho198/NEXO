// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  getSentrySettings,
  getTelemetryEnabled,
  setTelemetryEnabled,
} from '$lib/shared/logger/sentryConfig';

const BUILD_DSN = 'https://public@o1.ingest.us.sentry.io/1';

const store = (value: Record<string, unknown>): void => {
  localStorage.setItem('sentry.dsn', JSON.stringify(value));
};

describe('getSentrySettings', () => {
  beforeEach(() => {
    localStorage.clear();
    vi.stubEnv('VITE_SENTRY_DSN', BUILD_DSN);
    vi.stubGlobal('__SENTRY_RELEASE__', 'nexo-desktop@0.8.4+abcdef123456');
  });

  afterEach(() => {
    vi.unstubAllEnvs();
    vi.unstubAllGlobals();
  });

  it('reads the build DSN from VITE_SENTRY_DSN and is on by default', async () => {
    const settings = await getSentrySettings();
    expect(settings.dsn).toBe(BUILD_DSN);
    expect(settings.enabled).toBe(true);
  });

  it('uses the bare __SENTRY_RELEASE__ define', async () => {
    expect((await getSentrySettings()).release).toBe('nexo-desktop@0.8.4+abcdef123456');
  });

  it('falls back to the placeholder release when the define is missing', async () => {
    vi.stubGlobal('__SENTRY_RELEASE__', undefined);
    expect((await getSentrySettings()).release).toBe('0.0.0+unknown');
  });

  it('lets the build DSN win over an empty stored dsn', async () => {
    store({ dsn: '', enabled: true });
    const settings = await getSentrySettings();
    expect(settings.dsn).toBe(BUILD_DSN);
    expect(settings.enabled).toBe(true);
  });

  it('keeps reporting on when only an empty dsn was stored', async () => {
    store({ dsn: '' });
    expect((await getSentrySettings()).enabled).toBe(true);
  });

  it('an explicit enabled:false always wins', async () => {
    store({ dsn: '', enabled: false });
    expect((await getSentrySettings()).enabled).toBe(false);
  });

  it('keeps telemetry preference enabled by default even when no DSN is configured', async () => {
    vi.stubEnv('VITE_SENTRY_DSN', '');
    const settings = await getSentrySettings();
    expect(settings.dsn).toBe('');
    expect(settings.enabled).toBe(true);
  });

  it('persists telemetry preference across reads and preserves existing sentry.dsn keys', () => {
    expect(getTelemetryEnabled()).toBe(true);

    store({ dsn: BUILD_DSN });
    setTelemetryEnabled(false);
    expect(getTelemetryEnabled()).toBe(false);
    expect(JSON.parse(localStorage.getItem('sentry.dsn') ?? '{}')).toEqual({
      dsn: BUILD_DSN,
      enabled: false,
    });

    setTelemetryEnabled(true);
    expect(getTelemetryEnabled()).toBe(true);
    expect(JSON.parse(localStorage.getItem('sentry.dsn') ?? '{}')).toEqual({
      dsn: BUILD_DSN,
      enabled: true,
    });
  });

  it('ignores stored tracing and replay rates', async () => {
    store({
      tracesSampleRate: 1,
      replaysSessionSampleRate: 1,
      replaysOnErrorSampleRate: 1,
    });
    const settings = await getSentrySettings();
    expect(settings.tracesSampleRate).toBe(0);
    expect(settings.replaysSessionSampleRate).toBe(0);
    expect(settings.replaysOnErrorSampleRate).toBe(0);
  });
});
