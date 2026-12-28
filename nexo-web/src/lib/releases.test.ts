import { describe, expect, test } from 'bun:test';
import { buildCatalog } from './releases';

describe('buildCatalog — Android asset selection', () => {
  test('picks main APK when nexo-asr-plugin-arm64.apk appears before nexo-android-vX.Y.Z.apk', () => {
    const catalog = buildCatalog([
      {
        tag_name: 'android-v0.9.0',
        draft: false,
        prerelease: false,
        assets: [
          {
            name: 'nexo-asr-plugin-arm64.apk',
            size: 18_500_000,
            browser_download_url:
              'https://github.com/JuanCamacho198/NEXO/releases/download/android-v0.9.0/nexo-asr-plugin-arm64.apk',
          },
          {
            name: 'nexo-android-v0.9.0.aab',
            size: 25_000_000,
            browser_download_url:
              'https://github.com/JuanCamacho198/NEXO/releases/download/android-v0.9.0/nexo-android-v0.9.0.aab',
          },
          {
            name: 'nexo-android-v0.9.0.apk',
            size: 32_100_000,
            browser_download_url:
              'https://github.com/JuanCamacho198/NEXO/releases/download/android-v0.9.0/nexo-android-v0.9.0.apk',
          },
        ],
      },
    ]);

    expect(catalog).not.toBeNull();
    const androidOffer = catalog?.offers.find((offer) => offer.platform === 'android');
    expect(androidOffer).toBeDefined();
    expect(androidOffer?.primary.fileName).toBe('nexo-android-v0.9.0.apk');
    expect(androidOffer?.primary.url).toBe(
      'https://github.com/JuanCamacho198/NEXO/releases/download/android-v0.9.0/nexo-android-v0.9.0.apk',
    );
    expect(androidOffer?.primary.sizeBytes).toBe(32_100_000);
  });

  test('excludes asr-plugin assets case-insensitively', () => {
    const catalog = buildCatalog([
      {
        tag_name: 'android-v0.9.1',
        draft: false,
        prerelease: false,
        assets: [
          {
            name: 'NEXO-ASR-PLUGIN-arm64.apk',
            size: 18_500_000,
            browser_download_url:
              'https://github.com/JuanCamacho198/NEXO/releases/download/android-v0.9.1/NEXO-ASR-PLUGIN-arm64.apk',
          },
          {
            name: 'nexo-android-v0.9.1.apk',
            size: 31_000_000,
            browser_download_url:
              'https://github.com/JuanCamacho198/NEXO/releases/download/android-v0.9.1/nexo-android-v0.9.1.apk',
          },
        ],
      },
    ]);

    const androidOffer = catalog?.offers.find((offer) => offer.platform === 'android');
    expect(androidOffer?.primary.fileName).toBe('nexo-android-v0.9.1.apk');
  });

  test('returns null when an Android release only contains the ASR plugin APK', () => {
    const catalog = buildCatalog([
      {
        tag_name: 'android-v0.9.2',
        draft: false,
        prerelease: false,
        assets: [
          {
            name: 'nexo-asr-plugin-arm64.apk',
            size: 18_500_000,
            browser_download_url:
              'https://github.com/JuanCamacho198/NEXO/releases/download/android-v0.9.2/nexo-asr-plugin-arm64.apk',
          },
        ],
      },
    ]);

    expect(catalog).toBeNull();
  });
});
