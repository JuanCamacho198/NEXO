export interface SentrySettings {
  dsn: string;
  enabled: boolean;
  tracesSampleRate: number;
  release: string;
  environment: 'development' | 'production' | 'test';
  sendDefaultPii: boolean;
  replaysSessionSampleRate: number;
  replaysOnErrorSampleRate: number;
  maskAllText: boolean;
  maskAllInputs: boolean;
}

const SETTINGS_DSN_KEY = 'sentry.dsn';

// Errors only for now: tracing and replay stay off whatever an older build
// stored, so a stale value can never re-enable them.
const DEFAULT_TRACES_SAMPLE_RATE = 0;
const DEFAULT_REPLAYS_SAMPLE_RATE = 0;
const DEFAULT_RELEASE = '0.0.0+unknown';
const DEFAULT_ENVIRONMENT: SentrySettings['environment'] = 'development';

const SENSITIVE_STORAGE_KEYS: readonly string[] = [
  'dsn',
  'enabled',
  'tracesSampleRate',
  'release',
  'environment',
  'sendDefaultPii',
  'replaysSessionSampleRate',
  'replaysOnErrorSampleRate',
  'maskAllText',
  'maskAllInputs',
];

type StoredSettings = Partial<Record<(typeof SENSITIVE_STORAGE_KEYS)[number], unknown>>;

export const getSentryDsn = (): string | undefined => {
  // Vite only exposes `VITE_*` variables to the bundle.
  const envDsn = import.meta.env.VITE_SENTRY_DSN as string | undefined;
  if (envDsn && envDsn.length > 0) {
    return envDsn;
  }
  return undefined;
};

const getSentryRelease = (): string => {
  // `__SENTRY_RELEASE__` is a bare compile-time `define` from `vite.config.ts`
  // (`package.json@<git-sha>`); it is not an `import.meta.env` entry.
  if (typeof __SENTRY_RELEASE__ === 'string' && __SENTRY_RELEASE__.length > 0) {
    return __SENTRY_RELEASE__;
  }
  return DEFAULT_RELEASE;
};

const getSentryEnvironment = (): SentrySettings['environment'] => {
  const raw = (import.meta.env as Record<string, string | undefined>).MODE;
  if (raw === 'production' || raw === 'test') {
    return raw;
  }
  return DEFAULT_ENVIRONMENT;
};

const DEFAULTS: Omit<SentrySettings, 'dsn' | 'enabled'> = {
  tracesSampleRate: DEFAULT_TRACES_SAMPLE_RATE,
  release: DEFAULT_RELEASE,
  environment: DEFAULT_ENVIRONMENT,
  sendDefaultPii: false,
  replaysSessionSampleRate: DEFAULT_REPLAYS_SAMPLE_RATE,
  replaysOnErrorSampleRate: DEFAULT_REPLAYS_SAMPLE_RATE,
  maskAllText: true,
  maskAllInputs: true,
};

const readStoredSettings = (): StoredSettings => {
  const stored: StoredSettings = {};
  try {
    const raw = localStorage.getItem(SETTINGS_DSN_KEY);
    if (raw) {
      const parsed = JSON.parse(raw) as StoredSettings;
      for (const key of SENSITIVE_STORAGE_KEYS) {
        stored[key] = parsed[key];
      }
    }
  } catch {
    // ignore parse/storage errors
  }
  return stored;
};

export const getTelemetryEnabled = (): boolean => {
  const stored = readStoredSettings();
  return typeof stored.enabled === 'boolean' ? stored.enabled : true;
};

export const setTelemetryEnabled = (enabled: boolean): void => {
  try {
    const raw = localStorage.getItem(SETTINGS_DSN_KEY);
    const parsed = raw ? (JSON.parse(raw) as Record<string, unknown>) : {};
    parsed.enabled = enabled;
    localStorage.setItem(SETTINGS_DSN_KEY, JSON.stringify(parsed));
  } catch {
    // ignore storage failures
  }
};

export const getSentrySettings = async (): Promise<SentrySettings> => {
  const envDsn = getSentryDsn();
  const stored = readStoredSettings();

  // An empty stored DSN (older builds wrote one when the switch was touched)
  // must not shadow the build DSN.
  const storedDsn = typeof stored.dsn === 'string' ? stored.dsn : '';
  const dsn = storedDsn.length > 0 ? storedDsn : (envDsn ?? '');
  // Opt-out by default: enabled unless the user explicitly turned it off.
  // Actual Sentry egress is still gated on a non-empty DSN by SentrySink.
  const enabled = typeof stored.enabled === 'boolean' ? stored.enabled : true;

  return {
    dsn,
    enabled,
    tracesSampleRate: DEFAULTS.tracesSampleRate,
    release: getSentryRelease(),
    environment: getSentryEnvironment(),
    sendDefaultPii:
      typeof stored.sendDefaultPii === 'boolean' ? stored.sendDefaultPii : DEFAULTS.sendDefaultPii,
    replaysSessionSampleRate: DEFAULTS.replaysSessionSampleRate,
    replaysOnErrorSampleRate: DEFAULTS.replaysOnErrorSampleRate,
    maskAllText:
      typeof stored.maskAllText === 'boolean' ? stored.maskAllText : DEFAULTS.maskAllText,
    maskAllInputs:
      typeof stored.maskAllInputs === 'boolean' ? stored.maskAllInputs : DEFAULTS.maskAllInputs,
  };
};

export const createSentrySettings = (overrides?: Partial<SentrySettings>): SentrySettings => {
  return {
    dsn: overrides?.dsn ?? getSentryDsn() ?? '',
    enabled: typeof overrides?.enabled === 'boolean' ? overrides.enabled : true,
    tracesSampleRate: overrides?.tracesSampleRate ?? DEFAULTS.tracesSampleRate,
    release: overrides?.release ?? getSentryRelease(),
    environment: overrides?.environment ?? getSentryEnvironment(),
    sendDefaultPii: overrides?.sendDefaultPii ?? DEFAULTS.sendDefaultPii,
    replaysSessionSampleRate:
      overrides?.replaysSessionSampleRate ?? DEFAULTS.replaysSessionSampleRate,
    replaysOnErrorSampleRate:
      overrides?.replaysOnErrorSampleRate ?? DEFAULTS.replaysOnErrorSampleRate,
    maskAllText: overrides?.maskAllText ?? DEFAULTS.maskAllText,
    maskAllInputs: overrides?.maskAllInputs ?? DEFAULTS.maskAllInputs,
  };
};
