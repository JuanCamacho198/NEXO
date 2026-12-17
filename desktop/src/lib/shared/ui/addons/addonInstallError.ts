import { AddonFetchErrorCode } from '@nexo/manifest-validator';
import type { MessageKey } from '$lib/shared/i18n';

/**
 * Install failure → copy key. `loaded` means the link itself was fine (the addon
 * was already shown), so the failure cannot be blamed on what it returned.
 */
export function addonInstallErrorKey(code: string | null | undefined, loaded = false): MessageKey {
  switch (code) {
    case AddonFetchErrorCode.CONFIGURATION_REQUIRED:
      return 'addons.configureRequired';
    case AddonFetchErrorCode.NETWORK:
      return 'addons.install.offline';
    case AddonFetchErrorCode.HTTPS_REQUIRED:
      return 'addons.install.errorHttps';
    case AddonFetchErrorCode.UNSUPPORTED_TYPE:
      return 'addons.install.errorUnsupported';
    case AddonFetchErrorCode.INVALID_MANIFEST:
    case AddonFetchErrorCode.BAD_CONTENT_TYPE:
    case AddonFetchErrorCode.TOO_LARGE:
      return loaded ? 'addons.install.errorFailed' : 'addons.install.errorNotAddon';
    default:
      return loaded ? 'addons.install.errorFailed' : 'addons.install.errorInline';
  }
}
