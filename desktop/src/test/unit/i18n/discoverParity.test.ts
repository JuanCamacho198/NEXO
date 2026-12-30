import { describe, expect, it } from 'vitest';
import { messagesEn } from '$lib/shared/i18n/messages.en';
import { messagesEs } from '$lib/shared/i18n/messages.es';

describe('discover i18n EN+ES parity (PR4)', () => {
  it('exposes every discover.* and sidebar.discover key in both locales', () => {
    const discoverKeys = [
      'sidebar.discover',
      'discover.search',
      'discover.searchPlaceholder',
      'discover.searchAriaLabel',
      'discover.searchShortcut',
      'discover.searchShortcutAria',
      'discover.idle',
      'discover.empty',
      'discover.endOfResults',
      'discover.retry',
      'discover.loading',
      'discover.loadingMore',
      'discover.offline',
      'discover.rateLimited',
      'discover.errorSlow',
      'discover.errorUpstream',
      'discover.errorInvalidPage',
      'discover.errorNotFound',
      'discover.detailNotFound',
      'discover.dismiss',
      'discover.download',
      'discover.downloadCancel',
      'discover.downloading',
      'discover.importing',
      'discover.imported',
      'discover.downloadCancelled',
      'discover.downloadFailed',
      'discover.inLibrary',
      'discover.openBook',
      'synopsis.title',
      'synopsis.readMore',
      'synopsis.readLess',
      'discover.formats',
      'discover.recommended',
      'discover.downloadFormatLabel',
      'discover.externalGutenberg',
      'discover.externalOpenLibrary',
      'discover.byAuthors',
      'discover.languages',
      'discover.subjects',
      'discover.accessTitle',
      'discover.accessGroupFree',
      'discover.accessGroupBuy',
      'discover.accessGroupSubscribe',
      'discover.accessDownload',
      'discover.accessOpenLibrary',
      'discover.accessInternetArchive',
      'discover.accessGooglePreview',
      'discover.accessGutenberg',
      'discover.accessWebSearch',
      'discover.accessBuy',
      'discover.accessSubscribe',
      'discover.rail.newest',
      'discover.rail.popular',
      'discover.rail.thematic.fiction',
      'discover.rail.thematic.classic',
      'discover.rail.thematic.adventure',
      'discover.rail.thematic.mystery',
      'discover.rail.thematic.romance',
      'discover.rail.thematic.science',
      'discover.rail.thematic.history',
      'discover.rail.viewAll',
      'discover.rail.topic.science-fiction',
      'discover.rail.topic.adventure',
      'discover.rail.topic.history',
      'discover.rail.topic.travel',
      'discover.rail.topic.poetry',
      'discover.rail.topic.philosophy',
      'discover.rail.topic.drama',
      'discover.rail.topic.romance',
      'discover.rail.topic.mystery',
      'discover.rail.topic.horror',
      'discover.rail.gutendexPopular',
      'discover.rail.standardEbooks',
      'discover.railScope.back',
      'discover.railScope.singlePage',
      'discover.sourceFilter.all',
      'discover.filtersToggle',
      'discover.filtersToggleCount',
      'discover.detailTitleBook',
      'discover.detailTitleAudiobook',
      'discover.audiobook.showAllChapters',
      'discover.audiobook.showLessChapters',
      'discover.audiobook.downloadingPct',
      'discover.audiobook.chaptersShort',
      'discover.filter.barAria',
      'discover.filter.languageLabel',
      'discover.filter.languageAll',
      'discover.filter.sourceLabel',
      'discover.filter.downloadableOnly',
      'discover.filter.formatLabel',
      'discover.filter.formatAll',
      'discover.filter.sortLabel',
      'discover.filter.sortRelevance',
      'discover.filter.sortPopular',
      'discover.filter.sortNewest',
      'discover.filter.clear',
      'discover.filter.clearAll',
      'discover.filter.emptyHint',
    ] as const;

    for (const key of discoverKeys) {
      expect(messagesEn[key]).toBeDefined();
      expect(messagesEs[key]).toBeDefined();
    }

    expect(messagesEs['discover.search']).toBe('Buscar');
    expect(messagesEs['sidebar.discover']).toBe('Descubrir');
    expect(messagesEn['discover.rail.newest']).toBe('Recently added');
    expect(messagesEn['discover.rail.popular']).toBe('Popular');
    expect(messagesEs['discover.rail.newest']).toBe('Recién agregados');
    expect(messagesEs['discover.rail.popular']).toBe('Populares');
    expect(messagesEs['discover.rail.thematic.science']).toBe('Ciencia ficción');
    expect(messagesEs['discover.rail.viewAll']).toBe('Ver todo');
    expect(messagesEn['discover.rail.viewAll']).toBe('View all');
    expect(messagesEs['discover.railScope.back']).toBeTruthy();
    expect(messagesEn['discover.railScope.back']).toBeTruthy();
    expect(messagesEs['discover.sourceFilter.all']).toBeTruthy();
    expect(messagesEn['discover.sourceFilter.all']).toBeTruthy();
    expect(messagesEn['discover.filtersToggle']).toBe('Filters');
    expect(messagesEs['discover.filtersToggle']).toBe('Filtros');
    expect(messagesEn['discover.filtersToggleCount']).toContain('{{count}}');
    expect(messagesEs['discover.filtersToggleCount']).toContain('{{count}}');
    expect(messagesEs['discover.railScope.singlePage']).toContain('{{count}}');
    expect(messagesEn['discover.railScope.singlePage']).toContain('{{count}}');
    expect(messagesEn['discover.inLibrary']).toBe('Already in your library');
    expect(messagesEs['discover.inLibrary']).toBe('Ya está en tu biblioteca');
    expect(messagesEn['discover.openBook']).toBe('Open book');
    expect(messagesEs['discover.openBook']).toBe('Abrir libro');
    expect(messagesEn['synopsis.readMore']).toBe('Read more');
    expect(messagesEs['synopsis.readMore']).toBe('Leer más');
    expect(messagesEn['synopsis.readLess']).toBe('Read less');
    expect(messagesEs['synopsis.readLess']).toBe('Leer menos');
  });
});
