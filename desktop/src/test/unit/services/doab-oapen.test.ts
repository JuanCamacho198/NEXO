// @vitest-environment jsdom
import { describe, expect, it, vi } from 'vitest';
import {
  BUILTIN_DOAB_OAPEN,
  DOAB_REST_ITEMS_URL,
  DoabOapenCatalogProvider,
  DoabOapenDataSource,
  OAPEN_OPDS_URL,
  buildDoabSearchUrl,
  parseCatalogSource,
} from '$lib/shared/services/catalog';

const DOAB_SEARCH_FIXTURE = [
  {
    uuid: 'abc-123',
    handle: '20.500.12854/99999',
    name: 'Open Access Science',
    metadata: [
      { key: 'dc.title', value: 'Open Access Science in Practice' },
      { key: 'dc.contributor.author', value: 'Ana García' },
      { key: 'dc.language', value: 'spa' },
      { key: 'dc.description.abstract', value: 'Un libro abierto sobre ciencia.' },
      { key: 'dc.subject', value: 'Open Science' },
      { key: 'oapen.identifier.isbn', value: '978-3-16-148410-0' },
    ],
    bitstreams: [
      {
        bundleName: 'THUMBNAIL',
        mimeType: 'image/jpeg',
        retrieveLink: '/bitstreams/thumb-1/retrieve',
      },
      {
        bundleName: 'ORIGINAL',
        mimeType: 'application/pdf',
        retrieveLink: '/bitstreams/pdf-1/retrieve',
      },
      {
        bundleName: 'ORIGINAL',
        mimeType: 'application/epub+zip',
        retrieveLink: '/bitstreams/epub-1/retrieve',
      },
    ],
  },
];

const OAPEN_OPDS_FIXTURE = `<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom"
      xmlns:dcterms="http://purl.org/dc/terms/">
  <id>https://library.oapen.org/opds</id>
  <title>OAPEN Library</title>
  <link rel="next" href="/opds?page=2" type="application/atom+xml"/>
  <entry>
    <id>https://library.oapen.org/handle/20.500.12657/50000</id>
    <title>Digital Humanities Handbook</title>
    <author><name>John Doe</name></author>
    <dcterms:language>en</dcterms:language>
    <dcterms:identifier>urn:isbn:9781234567897</dcterms:identifier>
    <summary>An open-access introduction to digital humanities.</summary>
    <link rel="http://opds-spec.org/image/thumbnail" href="/bitstream/cover.jpg" type="image/jpeg"/>
    <link rel="http://opds-spec.org/acquisition/open-access" href="/bitstream/book.pdf" type="application/pdf"/>
  </entry>
</feed>`;

describe('DoabOapenDataSource', () => {
  it('builds DOAB REST search URLs with metadata/bitstreams expansion and language filter', () => {
    const url = buildDoabSearchUrl('history', 1, 24, { language: 'es' });
    expect(url).toContain('https://directory.doabooks.org/rest/search?');
    expect(url).toContain('expand=metadata%2Cbitstreams');
    expect(url).toContain('dc.language%3Aes');
    expect(url).toContain('dc.language%3Aspa');
  });

  it('searches DOAB REST items and extracts EPUB, PDF, cover, ISBN, and language', async () => {
    const fetchFn = vi.fn(
      async () => new Response(JSON.stringify(DOAB_SEARCH_FIXTURE), { status: 200 }),
    ) as unknown as typeof fetch;

    const ds = new DoabOapenDataSource(fetchFn);
    const { books } = await ds.search('science', 1, 24, { language: 'es' });

    expect(books).toHaveLength(1);
    expect(books[0]).toMatchObject({
      id: 'doab-oapen:doab:abc-123',
      provider: BUILTIN_DOAB_OAPEN,
      title: 'Open Access Science in Practice',
      authors: ['Ana García'],
      languages: ['es'],
      subjects: ['Open Science'],
      isbn13: '9783161484100',
      coverUrl: 'https://directory.doabooks.org/bitstreams/thumb-1/retrieve',
      downloadUrl: 'https://directory.doabooks.org/bitstreams/epub-1/retrieve',
      formats: {
        'application/epub+zip': 'https://directory.doabooks.org/bitstreams/epub-1/retrieve',
        'application/pdf': 'https://directory.doabooks.org/bitstreams/pdf-1/retrieve',
      },
      isPublicDomain: true,
    });
  });

  it('parses the OAPEN OPDS feed via OpdsCatalogParser and supports detail lookups', async () => {
    const fetchFn = vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input);
      if (url.startsWith(OAPEN_OPDS_URL)) {
        return new Response(OAPEN_OPDS_FIXTURE, { status: 200 });
      }
      if (url.startsWith(DOAB_REST_ITEMS_URL)) {
        return new Response(JSON.stringify(DOAB_SEARCH_FIXTURE[0]), { status: 200 });
      }
      return new Response(JSON.stringify(DOAB_SEARCH_FIXTURE), { status: 200 });
    }) as unknown as typeof fetch;

    expect(parseCatalogSource('builtin:doab-oapen')).toBe(BUILTIN_DOAB_OAPEN);
    const provider = new DoabOapenCatalogProvider(new DoabOapenDataSource(fetchFn));

    const featured = await provider.searchSource(BUILTIN_DOAB_OAPEN, '', 1);
    expect(featured.results).toHaveLength(1);
    expect(featured.results[0]).toMatchObject({
      title: 'Digital Humanities Handbook',
      authors: ['John Doe'],
      languages: ['en'],
      isbn13: '9781234567897',
      coverUrl: 'https://library.oapen.org/bitstream/cover.jpg',
      downloadUrl: 'https://library.oapen.org/bitstream/book.pdf',
    });

    const doabDetail = await provider.getDetails('doab-oapen:doab:abc-123');
    expect(doabDetail.title).toBe('Open Access Science in Practice');
  });
});
