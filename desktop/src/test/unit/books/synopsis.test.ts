import { describe, expect, it } from 'vitest';
import { synopsisToBlocks, type SynopsisBlock } from '$lib/shared/books/synopsis';

const plain = (blocks: SynopsisBlock[]): string[] =>
  blocks.map((block) => block.map((span) => span.text).join(''));

describe('synopsisToBlocks', () => {
  it('returns nothing for empty, blank or markup-only input', () => {
    expect(synopsisToBlocks(null)).toEqual([]);
    expect(synopsisToBlocks(undefined)).toEqual([]);
    expect(synopsisToBlocks('   \n  ')).toEqual([]);
    expect(synopsisToBlocks('<p class="x"> </p><br/><div>&nbsp;</div>')).toEqual([]);
  });

  it('splits Standard Ebooks paragraphs and drops their attributes', () => {
    const raw =
      '<p xmlns="http://www.w3.org/1999/xhtml" class="se-long-description">' +
      '<i epub:type="se:name.publication.book">Pride and Prejudice</i> follows ' +
      '<a href="https://standardebooks.org/x" class="link">Elizabeth Bennet</a>.</p>\n' +
      '<p class="second">Austen&#8217;s wit <b>shines</b>.</p>';
    const blocks = synopsisToBlocks(raw);
    expect(plain(blocks)).toEqual([
      'Pride and Prejudice follows Elizabeth Bennet.',
      'Austen’s wit shines.',
    ]);
    expect(blocks[0][0]).toEqual({ text: 'Pride and Prejudice', em: true, strong: false });
    expect(blocks[1]).toContainEqual({ text: 'shines', em: false, strong: true });
    expect(JSON.stringify(blocks)).not.toMatch(/class|href|xmlns|</);
  });

  it('decodes entity soup, including double-escaped entities and markup', () => {
    expect(plain(synopsisToBlocks('War &amp;mdash; and peace &amp;amp; more&hellip;'))).toEqual([
      'War — and peace & more…',
    ]);
    expect(
      plain(synopsisToBlocks('&lt;p class=&quot;a&quot;&gt;Uno&lt;/p&gt;&lt;p&gt;Dos&lt;/p&gt;')),
    ).toEqual(['Uno', 'Dos']);
    expect(plain(synopsisToBlocks('5 &lt; 7 &#x2014; &copy; 1813'))).toEqual(['5 < 7 — © 1813']);
  });

  it('keeps nested emphasis and flattens other nesting', () => {
    const blocks = synopsisToBlocks(
      '<div><div><span style="color:red">A <em>very <strong>bold</strong> claim</em></span></div></div>',
    );
    expect(blocks).toEqual([
      [
        { text: 'A ', em: false, strong: false },
        { text: 'very ', em: true, strong: false },
        { text: 'bold', em: true, strong: true },
        { text: ' claim', em: true, strong: false },
      ],
    ]);
  });

  it('turns <br> into breaks and drops scripts, styles and comments with their content', () => {
    const raw =
      'Line one<br>Line two<BR />' +
      '<script>alert("x")</script><style>p{color:red}</style><!-- note -->Line three';
    expect(plain(synopsisToBlocks(raw))).toEqual(['Line one', 'Line two', 'Line three']);
  });

  it('reads plain text with blank-line paragraphs and leaves *markdown* literal', () => {
    const raw = 'First   paragraph\nwraps here.\n\n  \n*Second* paragraph.\r\n\r\nThird.';
    expect(plain(synopsisToBlocks(raw))).toEqual([
      'First paragraph wraps here.',
      '*Second* paragraph.',
      'Third.',
    ]);
  });

  it('drops an unterminated trailing tag', () => {
    expect(plain(synopsisToBlocks('Ends here <p class="cut'))).toEqual(['Ends here']);
  });
});
