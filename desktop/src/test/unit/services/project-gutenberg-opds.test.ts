// @vitest-environment jsdom
import { describe, expect, it, vi } from 'vitest';
import {
  BUILTIN_GUTENBERG_OPDS,
  GUTENBERG_OPDS_CATALOG_URL,
  ProjectGutenbergOpdsCatalogProvider,
  ProjectGutenbergOpdsDataSource,
  buildGutenbergOpdsSearchUrl,
  parseCatalogSource,
} from '$lib/shared/services/catalog';

const GUTENBERG_OPDS_FIXTURE = `<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom"
      xmlns:dcterms="http://purl.org/dc/terms/"
      xmlns:opensearch="http://a9.com/-/spec/opensearch/1.1/">
  <id>https://www.gutenberg.org/ebooks/search.opds/?query=austen</id>
  <title>Project Gutenberg Search</title>
  <opensearch:totalResults>60</opensearch:totalResults>
  <link rel="next" href="/ebooks/search.opds/?query=austen&amp;start_index=26" type="application/atom+xml"/>

  <entry>
    <id>https://www.gutenberg.org/ebooks/1342.opds</id>
    <title>Pride and Prejudice</title>
    <author><name>Jane Austen</name></author>
    <dcterms:language>en</dcterms:language>
    <category term="Fiction" label="Fiction"/>
    <summary>A classic novel of manners.</summary>
    <link rel="http://opds-spec.org/image" href="https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg" type="image/jpeg"/>
    <link rel="http://opds-spec.org/acquisition" href="/ebooks/1342.epub3.images" type="application/epub+zip"/>
  </entry>

  <entry>
    <id>https://www.gutenberg.org/ebooks/2000.opds</id>
    <title>Don Quijote</title>
    <author><name>Miguel de Cervantes Saavedra</name></author>
    <dcterms:language>es</dcterms:language>
    <link rel="http://opds-spec.org/acquisition" href="/ebooks/2000.epub.images" type="application/epub+zip"/>
  </entry>
</feed>`;

function stubXmlFetch(xml: string): typeof fetch {
  return vi.fn(
    async () =>
      new Response(xml, { status: 200, headers: { 'content-type': 'application/atom+xml' } }),
  ) as unknown as typeof fetch;
}

describe('ProjectGutenbergOpdsDataSource', () => {
  it('builds official Gutenberg OPDS search URLs with language and pagination', () => {
    expect(buildGutenbergOpdsSearchUrl('quijote', 1, { language: 'es' })).toBe(
      'https://www.gutenberg.org/ebooks/search.opds/?query=quijote+l.es',
    );
    expect(buildGutenbergOpdsSearchUrl('austen', 2, { sort: 'newest' })).toBe(
      'https://www.gutenberg.org/ebooks/search.opds/?query=austen&sort_order=release_date&start_index=26',
    );
  });

  it('parses OPDS search results with EPUB acquisitions and Gutenberg cover fallback', async () => {
    const fetchFn = stubXmlFetch(GUTENBERG_OPDS_FIXTURE);
    const ds = new ProjectGutenbergOpdsDataSource(fetchFn);
    const { books, totalCount } = await ds.search('austen', 1);

    expect(totalCount).toBe(60);
    expect(books).toHaveLength(2);
    expect(books[0]).toMatchObject({
      id: 'gutenberg-opds:1342',
      provider: BUILTIN_GUTENBERG_OPDS,
      title: 'Pride and Prejudice',
      authors: ['Jane Austen'],
      languages: ['en'],
      coverUrl: 'https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg',
      downloadUrl: 'https://www.gutenberg.org/ebooks/1342.epub3.images',
      isPublicDomain: true,
    });
    // Entry without explicit image link gets deterministic Gutenberg cover fallback.
    expect(books[1]?.coverUrl).toBe(
      'https://www.gutenberg.org/cache/epub/2000/pg2000.cover.medium.jpg',
    );
  });

  it('fetches the official root catalog feed and item detail by numeric id', async () => {
    const fetchFn = stubXmlFetch(GUTENBERG_OPDS_FIXTURE);
    const ds = new ProjectGutenbergOpdsDataSource(fetchFn);
    const { books } = await ds.catalog(1);
    expect(books).toHaveLength(2);
    expect((fetchFn as unknown as ReturnType<typeof vi.fn>).mock.calls[0]?.[0]).toBe(
      GUTENBERG_OPDS_CATALOG_URL,
    );

    const detail = await ds.getById(1342);
    expect(detail.id).toBe('gutenberg-opds:1342');
  });

  it('registers builtin:gutenberg-opds and exposes ProjectGutenbergOpdsCatalogProvider', async () => {
    expect(parseCatalogSource('builtin:gutenberg-opds')).toBe(BUILTIN_GUTENBERG_OPDS);
    const provider = new ProjectGutenbergOpdsCatalogProvider(
      new ProjectGutenbergOpdsDataSource(stubXmlFetch(GUTENBERG_OPDS_FIXTURE)),
    );
    const page = await provider.searchSource(BUILTIN_GUTENBERG_OPDS, 'austen', 1);
    expect(page.results).toHaveLength(2);
    expect(page.nexoPage).toBe(2);
    await expect(provider.getDetails('gutenberg-opds:invalid')).rejects.toMatchObject({
      code: 'NOT_FOUND',
    });
  });
});
