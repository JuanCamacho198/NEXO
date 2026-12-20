import { fireEvent, render, screen, waitFor } from '@testing-library/svelte';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MessageKey } from '$lib/shared/i18n';

const closeMock = vi.fn().mockResolvedValue(true);
const syncTelemetryConsentMock = vi.fn().mockResolvedValue(undefined);

vi.mock('@sentry/browser', () => ({
  close: (...args: unknown[]) => closeMock(...args),
}));

vi.mock('$lib/shared/logger/telemetryConsent', () => ({
  syncTelemetryConsent: (...args: unknown[]) => syncTelemetryConsentMock(...args),
}));

import SettingsPrivacySection from '$lib/features/settings/components/SettingsPrivacySection.svelte';

const messages: Record<string, string> = {
  'settings.privacy.title': 'Privacy & telemetry',
  'settings.privacy.description': 'Control crash reporting.',
  'settings.privacy.sendTelemetry': 'Send telemetry',
  'settings.privacy.telemetryOn': 'Enabled',
  'settings.privacy.telemetryOff': 'Disabled',
};

const t = (key: MessageKey): string => messages[key] ?? key;

describe('SettingsPrivacySection', () => {
  beforeEach(() => {
    localStorage.clear();
    vi.stubEnv('VITE_SENTRY_DSN', '');
    closeMock.mockClear();
    syncTelemetryConsentMock.mockClear();
  });

  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it('defaults to enabled (true) when no preference has been saved yet', () => {
    render(SettingsPrivacySection, { props: { t } });

    const toggle = screen.getByTestId('privacy-telemetry-switch');
    expect(toggle).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByText('Enabled')).toBeInTheDocument();
  });

  it('persists OFF across closing and reopening settings', async () => {
    const first = render(SettingsPrivacySection, { props: { t } });
    const toggle = screen.getByTestId('privacy-telemetry-switch');

    await fireEvent.click(toggle);

    await waitFor(() => {
      expect(toggle).toHaveAttribute('aria-checked', 'false');
      expect(syncTelemetryConsentMock).toHaveBeenCalledWith(false);
      expect(closeMock).toHaveBeenCalledWith(2000);
    });
    expect(JSON.parse(localStorage.getItem('sentry.dsn') ?? '{}').enabled).toBe(false);

    first.unmount();

    render(SettingsPrivacySection, { props: { t } });
    const reopenedToggle = screen.getByTestId('privacy-telemetry-switch');
    expect(reopenedToggle).toHaveAttribute('aria-checked', 'false');
    expect(screen.getByText('Disabled')).toBeInTheDocument();
  });

  it('persists ON across closing and reopening settings even without a configured DSN', async () => {
    localStorage.setItem('sentry.dsn', JSON.stringify({ enabled: false }));

    const first = render(SettingsPrivacySection, { props: { t } });
    const toggle = screen.getByTestId('privacy-telemetry-switch');
    expect(toggle).toHaveAttribute('aria-checked', 'false');

    await fireEvent.click(toggle);

    await waitFor(() => {
      expect(toggle).toHaveAttribute('aria-checked', 'true');
      expect(syncTelemetryConsentMock).toHaveBeenCalledWith(true);
    });
    expect(closeMock).not.toHaveBeenCalled();
    expect(JSON.parse(localStorage.getItem('sentry.dsn') ?? '{}').enabled).toBe(true);

    first.unmount();

    render(SettingsPrivacySection, { props: { t } });
    const reopenedToggle = screen.getByTestId('privacy-telemetry-switch');
    expect(reopenedToggle).toHaveAttribute('aria-checked', 'true');
    expect(screen.getByText('Enabled')).toBeInTheDocument();
  });
});
