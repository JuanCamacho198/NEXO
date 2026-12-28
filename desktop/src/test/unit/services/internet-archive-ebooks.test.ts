import { describe, expect, it, vi } from 'vitest';
import {
  BUILTIN_INTERNET_ARCHIVE_EBOOKS,
  INTERNET_ARCHIVE_EBOOKS_BASE_QUERY,
  InternetArchiveEbooksCatalogProvider,
  InternetArchiveEbooksDataSource,
  buildInternetArchiveEbooksQuery,
  buildInternetArchiveEbooksSearchUrl,
  parseCatalogSource,
  resolveArchiveEbookFiles,
} from '$lib/shared/services/catalog';

const SEARCH_FIXTURE = {
  response: {
    numFound: 150,
    docs: [
      {
        identifier: 'donquijotedelama00cerv',
        title: 'Don Quijote de la Mancha',
        creator: 'Cervantes Saavedra, Miguel de',
        language: ['Spanish', 'spa'],
        subject: ['Fiction', 'Spanish literature'],
        description: '<p>Clásico de la literatura española.</p>',
        downloads: 12450,
        format: ['EPUB', 'Text PDF', 'Metadata'],
      },
      {
        identifier: 'prideprejudice00aust',
        title: 'Pride and Prejudice',
        creator: ['Jane Austen'],
        language: 'eng',
        subject: 'Romance',
        downloads: 9800,
        format: ['Text PDF'],
      },
    ],
  },
};

const METADATA_FIXTURE = {
  metadata: {
    identifier: 'donquijotedelama00cerv',
    title: 'Don Quijote de la Mancha',
    creator: 'Miguel de Cervantes',
    language: 'Spanish',
    subject: ['Novels', 'Classics'],
    description: 'Edición de dominio público.',
  },
  files: [
    { name: 'donquijotedelama00cerv_encrypted.epub', format: 'ACS Encrypted EPUB' },
    { name: 'donquijotedelama00cerv.epub', format: 'EPUB' },
    { name: 'donquijotedelama00cerv_bw.pdf', format: 'Additional Text PDF' },
    { name: 'donquijotedelama00cerv.pdf', format: 'Text PDF' },
  ],
};

function stubJsonFetch(payload: unknown): typeof fetch {
  return vi.fn(
    async () => new Response(JSON.stringify(payload), { status: 200 }),
  ) as unknown as typeof fetch;
}

describe('InternetArchiveEbooksDataSource', () => {
  it('builds the required public-domain EPUB/PDF Lucene query with language and topic filters', () => {
    const q = buildInternetArchiveEbooksQuery('quijote', { language: 'es' }, 'Spanish literature');
    expect(q).toContain(INTERNET_ARCHIVE_EBOOKS_BASE_QUERY);
    expect(q).toContain('(language:(Spanish) OR language:(spa))');
    expect(q).toContain('subject:("Spanish literature")');
    expect(q).toContain('title:(quijote)');

    const url = buildInternetArchiveEbooksSearchUrl('', 1, 24, { language: 'en', sort: 'newest' });
    expect(url).toContain('https://archive.org/advancedsearch.php?');
    expect(url).toContain('sort%5B%5D=publicdate+desc');
    expect(url).toContain('output=json');
  });

  it('searches and maps public-domain eBooks with direct archive.org download URLs', async () => {
    const fetchFn = stubJsonFetch(SEARCH_FIXTURE);
    const ds = new InternetArchiveEbooksDataSource(fetchFn);
    const { books, totalCount } = await ds.search('cervantes', 1, 24, { language: 'es' });

    expect(totalCount).toBe(150);
    expect(books).toHaveLength(2);
    expect(books[0]).toMatchObject({
      id: 'archive-ebook:donquijotedelama00cerv',
      provider: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
      mediaType: 'book',
      title: 'Don Quijote de la Mancha',
      authors: ['Cervantes Saavedra, Miguel de'],
      languages: ['es'],
      subjects: ['Fiction', 'Spanish literature'],
      coverUrl: 'https://archive.org/services/img/donquijotedelama00cerv',
      downloadUrl:
        'https://archive.org/download/donquijotedelama00cerv/donquijotedelama00cerv.epub',
      isPublicDomain: true,
      internetArchiveId: 'donquijotedelama00cerv',
    });
    expect(books[1]?.downloadUrl).toBe(
      'https://archive.org/download/prideprejudice00aust/prideprejudice00aust.pdf',
    );
  });

  it('resolves exact DRM-free EPUB and Text PDF files from metadata/{identifier}', async () => {
    const { formats, downloadUrl } = resolveArchiveEbookFiles(
      'donquijotedelama00cerv',
      METADATA_FIXTURE.files,
    );
    expect(formats['application/epub+zip']).toBe(
      'https://archive.org/download/donquijotedelama00cerv/donquijotedelama00cerv.epub',
    );
    expect(formats['application/pdf']).toBe(
      'https://archive.org/download/donquijotedelama00cerv/donquijotedelama00cerv.pdf',
    );
    expect(downloadUrl).toBe(formats['application/epub+zip']);

    const ds = new InternetArchiveEbooksDataSource(stubJsonFetch(METADATA_FIXTURE));
    const detail = await ds.getBookDetail('archive-ebook:donquijotedelama00cerv');
    expect(detail.downloadUrl).toBe(formats['application/epub+zip']);
    expect(detail.description).toBe('Edición de dominio público.');
  });

  it('registers builtin:internet-archive-ebooks and routes searchSource & getDetails', async () => {
    expect(parseCatalogSource('builtin:internet-archive-ebooks')).toBe(
      BUILTIN_INTERNET_ARCHIVE_EBOOKS,
    );
    const provider = new InternetArchiveEbooksCatalogProvider(
      new InternetArchiveEbooksDataSource(stubJsonFetch(SEARCH_FIXTURE)),
    );
    expect(provider.listSources()).toEqual([
      {
        sourceId: BUILTIN_INTERNET_ARCHIVE_EBOOKS,
        name: 'Internet Archive eBooks',
        kind: 'builtin',
      },
    ]);
    const page = await provider.searchSource(BUILTIN_INTERNET_ARCHIVE_EBOOKS, '', 1, {
      language: 'es',
    });
    expect(page.results).toHaveLength(2);
    expect(page.nexoPage).toBe(2);
  });

  it('filters out pdfdrive titles case-insensitively from search results', async () => {
    const fixtureWithPdfDrive = {
      response: {
        numFound: 4,
        docs: [
          ...SEARCH_FIXTURE.response.docs,
          {
            identifier: 'atomic_habits_pdfdrive',
            title: 'Atomic Habits ( PDFDrive )',
            creator: 'James Clear',
            language: 'eng',
            format: ['Text PDF'],
          },
          {
            identifier: 'junk_lower_pdfdrive',
            title: 'Clean Code - pdfdrive.com',
            creator: 'Unknown',
            language: 'eng',
            format: ['EPUB'],
          },
        ],
      },
    };
    const ds = new InternetArchiveEbooksDataSource(stubJsonFetch(fixtureWithPdfDrive));
    const { books } = await ds.search('', 1, 24);
    expect(books.map((b) => b.id)).toEqual([
      'archive-ebook:donquijotedelama00cerv',
      'archive-ebook:prideprejudice00aust',
    ]);
  });
});
