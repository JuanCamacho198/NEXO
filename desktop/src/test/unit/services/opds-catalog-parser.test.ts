// @vitest-environment jsdom
import { describe, expect, it } from 'vitest';
import {
  extractOpdsFormats,
  parseOpdsFeed,
  resolveOpdsHref,
} from '$lib/shared/services/catalog';

const SAMPLE_OPDS_XML = `<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom"
      xmlns:dcterms="http://purl.org/dc/terms/"
      xmlns:opensearch="http://a9.com/-/spec/opensearch/1.1/"
      xml:lang="en">
  <id>https://example.org/opds/catalog</id>
  <title>Sample OPDS Catalog</title>
  <opensearch:totalResults>42</opensearch:totalResults>
  <opensearch:itemsPerPage>20</opensearch:itemsPerPage>
  <opensearch:startIndex>1</opensearch:startIndex>
  <link rel="self" href="/opds/catalog" type="application/atom+xml;profile=opds-catalog"/>
  <link rel="next" href="/opds/catalog?page=2" type="application/atom+xml;profile=opds-catalog"/>
  <link rel="search" href="/opds/search?q={searchTerms}" type="application/opensearchdescription+xml"/>

  <entry>
    <id>urn:example:book:1</id>
    <title>Don Quijote de la Mancha</title>
    <author><name>Miguel de Cervantes</name></author>
    <dcterms:language>es</dcterms:language>
    <dcterms:publisher>Dominio Público</dcterms:publisher>
    <dcterms:identifier>urn:isbn:9780142437230</dcterms:identifier>
    <category term="fiction" label="Novela clásica"/>
    <category term="spanish" label="Literatura española"/>
    <summary type="html">&lt;p&gt;La obra cumbre de &lt;b&gt;Cervantes&lt;/b&gt;.&lt;/p&gt;</summary>
    <updated>2026-01-15T00:00:00Z</updated>
    <link rel="http://opds-spec.org/image" href="/covers/quijote.jpg" type="image/jpeg"/>
    <link rel="http://opds-spec.org/image/thumbnail" href="/covers/quijote-thumb.jpg" type="image/jpeg"/>
    <link rel="http://opds-spec.org/acquisition" href="/files/quijote.epub.noimages" type="application/epub+zip"/>
    <link rel="http://opds-spec.org/acquisition" href="/files/quijote.epub.images" type="application/epub+zip"/>
    <link rel="http://opds-spec.org/acquisition/open-access" href="/files/quijote.pdf" type="application/pdf"/>
    <link rel="http://opds-spec.org/acquisition/buy" href="/buy/quijote.epub" type="application/epub+zip"/>
    <link rel="http://opds-spec.org/acquisition" href="/drm/quijote.acsm" type="application/vnd.adobe.adept+xml"/>
  </entry>

  <entry>
    <id>urn:example:book:2</id>
    <title>Insecure Entry</title>
    <author><name>Author Two</name></author>
    <link rel="http://opds-spec.org/acquisition" href="http://insecure.example.org/book.epub" type="application/epub+zip"/>
  </entry>
</feed>`;

describe('OpdsCatalogParser', () => {
  it('parses OPDS 1.2 entries, metadata, covers, DRM-free acquisitions, and next link', () => {
    const feed = parseOpdsFeed(SAMPLE_OPDS_XML, 'https://example.org/opds/catalog');
    expect(feed.id).toBe('https://example.org/opds/catalog');
    expect(feed.title).toBe('Sample OPDS Catalog');
    expect(feed.totalResults).toBe(42);
    expect(feed.itemsPerPage).toBe(20);
    expect(feed.startIndex).toBe(1);
    expect(feed.nextUrl).toBe('https://example.org/opds/catalog?page=2');
    expect(feed.searchUrl).toBe('https://example.org/opds/search?q={searchTerms}');
    expect(feed.entries).toHaveLength(2);

    const first = feed.entries[0]!;
    expect(first.id).toBe('urn:example:book:1');
    expect(first.title).toBe('Don Quijote de la Mancha');
    expect(first.authors).toEqual(['Miguel de Cervantes']);
    expect(first.languages).toEqual(['es']);
    expect(first.publisher).toBe('Dominio Público');
    expect(first.identifiers).toEqual(['urn:isbn:9780142437230']);
    expect(first.subjects).toEqual(['Novela clásica', 'Literatura española']);
    expect(first.summary).toBe('La obra cumbre de Cervantes.');
    expect(first.coverUrl).toBe('https://example.org/covers/quijote.jpg');
    expect(first.thumbnailUrl).toBe('https://example.org/covers/quijote-thumb.jpg');

    // Buy and Adobe DRM links must be excluded from acquisitions.
    expect(first.acquisitions.map((a) => a.href)).toEqual([
      'https://example.org/files/quijote.epub.noimages',
      'https://example.org/files/quijote.epub.images',
      'https://example.org/files/quijote.pdf',
    ]);

    const { formats, downloadUrl } = extractOpdsFormats(first.acquisitions);
    // Prefers images EPUB over noimages EPUB and picks EPUB over PDF.
    expect(formats['application/epub+zip']).toBe('https://example.org/files/quijote.epub.images');
    expect(formats['application/pdf']).toBe('https://example.org/files/quijote.pdf');
    expect(downloadUrl).toBe('https://example.org/files/quijote.epub.images');

    // Second entry inherits feed xml:lang and drops non-https acquisition.
    const second = feed.entries[1]!;
    expect(second.languages).toEqual(['en']);
    expect(second.acquisitions).toEqual([]);
  });

  it('resolves relative URLs against https baseUrl and rejects http/javascript schemes', () => {
    expect(resolveOpdsHref('/ebooks/1342.epub', 'https://m.gutenberg.org/ebooks.opds/')).toBe(
      'https://m.gutenberg.org/ebooks/1342.epub',
    );
    expect(resolveOpdsHref('http://example.org/a.epub')).toBeNull();
    expect(resolveOpdsHref('javascript:alert(1)', 'https://example.org/')).toBeNull();
    expect(resolveOpdsHref('')).toBeNull();
  });

  it('returns an empty feed on malformed or non-Atom XML', () => {
    expect(parseOpdsFeed('')).toMatchObject({ entries: [], nextUrl: null });
    expect(parseOpdsFeed('<feed><entry>')).toMatchObject({ entries: [], nextUrl: null });
    expect(parseOpdsFeed('<html><body>not opds</body></html>')).toMatchObject({
      entries: [],
      nextUrl: null,
    });
  });
});
