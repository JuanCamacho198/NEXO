import { describe, expect, it, vi } from 'vitest';
import { BUILTIN_INTERNET_ARCHIVE } from '$lib/shared/services/catalog';
import {
  InternetArchiveDataSource,
  buildInternetArchiveSearchUrl,
  mapArchiveAudioFiles,
  mapArchiveMetadata,
  mapArchiveSearchDoc,
} from '$lib/shared/services/catalog/InternetArchiveDataSource';

function jsonResponse(payload: unknown): Response {
  return new Response(JSON.stringify(payload), {
    status: 200,
    headers: { 'content-type': 'application/json' },
  });
}

describe('Internet Archive datasource', () => {
  it('constructs an advancedsearch query excluding librivoxaudio and forwarding language', () => {
    const url = buildInternetArchiveSearchUrl('pride', 2, 24, {
      language: 'es',
      sort: 'popular',
    });
    const parsed = new URL(url);
    const query = parsed.searchParams.get('q') ?? '';
    expect(query).toContain('collection:(audio_bookspoetry)');
    expect(query).toContain('mediatype:(audio)');
    expect(query).toContain('NOT collection:(librivoxaudio)');
    expect(query).toContain('(language:(Spanish) OR language:(spa))');
    expect(query).toContain('title:(pride) OR creator:(pride) OR description:(pride)');
    expect(parsed.searchParams.getAll('fl[]')).toEqual([
      'identifier',
      'title',
      'creator',
      'language',
      'description',
      'downloads',
      'runtime',
      'item_size',
    ]);
    expect(parsed.searchParams.get('rows')).toBe('24');
    expect(parsed.searchParams.get('page')).toBe('2');
    expect(parsed.searchParams.get('output')).toBe('json');
    expect(parsed.searchParams.get('sort[]')).toBe('downloads desc');
  });

  it('maps search results and requests the Internet Archive endpoint', async () => {
    const fetchMock = vi.fn(async (_input: RequestInfo | URL) =>
      jsonResponse({
        response: {
          numFound: 1,
          docs: [
            {
              identifier: 'item-1',
              title: ['Pride and Prejudice'],
              creator: ['Jane Austen', 'Another Author'],
              language: ['English', 'eng'],
              description: '<p>A classic <b>novel</b>.</p>',
              downloads: 42,
            },
          ],
        },
      }),
    );
    const ds = new InternetArchiveDataSource(fetchMock as unknown as typeof fetch);
    const page = await ds.search('pride', 1, 24, { language: 'en' });

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const calledUrl = String(fetchMock.mock.calls[0]?.[0]);
    expect(calledUrl).toContain('archive.org/advancedsearch.php');
    expect(new URL(calledUrl).searchParams.get('q')).toContain('language:(English)');
    expect(page.totalCount).toBe(1);
    expect(page.books).toHaveLength(1);
    expect(page.books[0]).toMatchObject({
      id: 'archive:item-1',
      provider: BUILTIN_INTERNET_ARCHIVE,
      mediaType: 'audiobook',
      title: 'Pride and Prejudice',
      authors: ['Jane Austen', 'Another Author'],
      languages: ['en'],
      coverUrl: 'https://archive.org/services/img/item-1',
      description: 'A classic novel.',
    });
  });

  it('deduplicates bitrates per track and prefers VBR, 128Kbps, 64Kbps then M4B', () => {
    const tracks = mapArchiveAudioFiles('item-1', [
      {
        name: 'chapter_01_64kb.mp3',
        format: '64Kbps MP3',
        length: '125.5',
        size: '100',
      },
      {
        name: 'chapter_01_128kb.mp3',
        format: '128Kbps MP3',
        length: '125.5',
        size: '200',
      },
      {
        name: 'chapter_01_vbr.mp3',
        format: 'VBR MP3',
        length: '64:30',
        size: '300',
      },
      {
        name: 'chapter_02_128kb.mp3',
        format: '128Kbps MP3',
        length: '60',
        size: '400',
      },
      {
        name: 'chapter_02_64kb.mp3',
        format: '64Kbps MP3',
        length: '60',
        size: '150',
      },
      {
        name: 'bonus file.m4b',
        format: 'M4B',
        length: '120',
        size: '500',
      },
      { name: 'cover.jpg', format: 'JPEG', size: '10' },
      { name: 'notes.txt', format: 'Text', size: '5' },
    ]);

    expect(tracks).toHaveLength(3);
    expect(tracks.map((track) => track.index)).toEqual([0, 1, 2]);
    expect(tracks.map((track) => track.title)).toEqual([
      'bonus file',
      'chapter 01 vbr',
      'chapter 02 128kb',
    ]);
    const firstChapter = tracks.find((track) => track.remoteUrl.includes('chapter_01'));
    expect(firstChapter).toMatchObject({
      title: 'chapter 01 vbr',
      remoteUrl: 'https://archive.org/download/item-1/chapter_01_vbr.mp3',
      durationMs: 3_870_000,
      byteSize: 300,
    });
    const secondChapter = tracks.find((track) => track.remoteUrl.includes('chapter_02'));
    expect(secondChapter).toMatchObject({
      title: 'chapter 02 128kb',
      remoteUrl: 'https://archive.org/download/item-1/chapter_02_128kb.mp3',
      durationMs: 60_000,
      byteSize: 400,
    });
    expect(tracks[0]).toMatchObject({
      title: 'bonus file',
      remoteUrl: 'https://archive.org/download/item-1/bonus%20file.m4b',
      durationMs: 120_000,
      byteSize: 500,
    });
  });

  it('normalizes metadata detail, sorts by track number and builds encoded URLs', async () => {
    const fetchMock = vi.fn(async (_input: RequestInfo | URL) =>
      jsonResponse({
        metadata: {
          identifier: 'item-1',
          title: 'Pride and Prejudice',
          creator: 'Jane Austen',
          language: ['eng'],
          description: 'Classic novel',
          narrators: ['Reader One'],
        },
        files: [
          {
            name: 'b part 02.mp3',
            format: '128Kbps MP3',
            track: '2',
            length: '90',
            size: '900',
          },
          {
            name: 'a part 01.mp3',
            format: '128Kbps MP3',
            track: '1',
            length: '1:30',
            size: '800',
          },
        ],
      }),
    );
    const ds = new InternetArchiveDataSource(fetchMock as unknown as typeof fetch);
    const book = await ds.getBookDetail('archive:item-1');

    expect(String(fetchMock.mock.calls[0]?.[0])).toBe('https://archive.org/metadata/item-1');
    expect(book).toMatchObject({
      id: 'archive:item-1',
      provider: BUILTIN_INTERNET_ARCHIVE,
      mediaType: 'audiobook',
      title: 'Pride and Prejudice',
      authors: ['Jane Austen'],
      languages: ['en'],
      coverUrl: 'https://archive.org/services/img/item-1',
      chapterCount: 2,
      durationSeconds: 180,
      narrators: ['Reader One'],
    });
    expect(book.tracks?.map((track) => track.remoteUrl)).toEqual([
      'https://archive.org/download/item-1/a%20part%2001.mp3',
      'https://archive.org/download/item-1/b%20part%2002.mp3',
    ]);
  });

  it('rejects metadata responses that do not identify an item', () => {
    expect(mapArchiveMetadata('missing', {})).toBeNull();
    expect(mapArchiveSearchDoc({ title: 'No id' })).toBeNull();
  });

  it('filters short clips, noise titles, and authorless noise in featured browse', async () => {
    const fetchMock = vi.fn(async (_input: RequestInfo | URL) =>
      jsonResponse({
        response: {
          numFound: 6,
          docs: [
            {
              identifier: 'short_poem_es',
              title: 'Poema corto',
              creator: 'Autor Real',
              language: 'Spanish',
              runtime: '00:45',
            },
            {
              identifier: 'tiny_file_es',
              title: 'Archivo diminuto',
              creator: 'Autor Real',
              language: 'Spanish',
              item_size: 120000,
            },
            {
              identifier: 'noise_test_es',
              title: 'Prueba de audio 1',
              creator: 'Tester',
              language: 'Spanish',
              runtime: '20:00',
            },
            {
              identifier: 'no_author_es',
              title: 'Grabacion amateur',
              language: 'Spanish',
              runtime: '15:00',
            },
            {
              identifier: 'quijote_completo',
              title: 'Don Quijote de la Mancha',
              creator: 'Miguel de Cervantes',
              language: 'Spanish',
              runtime: '02:15:00',
              item_size: 85000000,
            },
          ],
        },
      }),
    );
    const ds = new InternetArchiveDataSource(fetchMock as unknown as typeof fetch);
    const page = await ds.search('', 1, 24, { language: 'es' });

    expect(page.books.map((b) => b.id)).toEqual(['archive:quijote_completo']);
    expect(page.books[0]?.durationSeconds).toBe(8100);
  });

  it('keeps direct keyword search flexible for short recordings while ranking authored items first', async () => {
    const fetchMock = vi.fn(async (_input: RequestInfo | URL) =>
      jsonResponse({
        response: {
          numFound: 3,
          docs: [
            {
              identifier: 'poema_sin_autor',
              title: 'Poema breve',
              language: 'Spanish',
              runtime: '01:10',
            },
            {
              identifier: 'poema_neruda',
              title: 'Poema 20',
              creator: 'Pablo Neruda',
              language: 'Spanish',
              runtime: '01:30',
            },
            {
              identifier: 'audio_test_noise',
              title: 'Audio Test',
              creator: 'Tester',
              language: 'Spanish',
              runtime: '10:00',
            },
          ],
        },
      }),
    );
    const ds = new InternetArchiveDataSource(fetchMock as unknown as typeof fetch);
    const page = await ds.search('poema', 1, 24, { language: 'es' });

    expect(page.books.map((b) => b.id)).toEqual([
      'archive:poema_neruda',
      'archive:poema_sin_autor',
    ]);
  });
});
