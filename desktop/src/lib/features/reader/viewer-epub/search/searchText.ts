/**
 * Text folding for in-book search: "Canción" and "cancion" fold to the same
 * string, and every run of whitespace folds to one space. The fold keeps a map
 * back to the source so a hit in the folded text names exact source offsets.
 */
export type FoldedText = {
  text: string;
  /** For each folded char: the source offset where its source char starts. */
  starts: number[];
  /** For each folded char: the source offset just past its source char. */
  ends: number[];
};

const COMBINING_MARK = /\p{M}/u;
const WHITESPACE = /\s/u;

function foldChar(ch: string): string {
  const code = ch.charCodeAt(0);
  if (ch.length === 1 && code < 128) {
    return code >= 65 && code <= 90 ? String.fromCharCode(code + 32) : ch;
  }
  let out = '';
  for (const part of ch.normalize('NFKD').toLowerCase()) {
    if (!COMBINING_MARK.test(part)) out += part;
  }
  return out;
}

export function foldForSearch(source: string): FoldedText {
  let text = '';
  const starts: number[] = [];
  const ends: number[] = [];
  let lastWasSpace = false;
  let i = 0;
  for (const ch of source) {
    const end = i + ch.length;
    if (WHITESPACE.test(ch)) {
      if (!lastWasSpace) {
        text += ' ';
        starts.push(i);
        ends.push(end);
        lastWasSpace = true;
      } else {
        ends[ends.length - 1] = end;
      }
    } else {
      const folded = foldChar(ch);
      for (let k = 0; k < folded.length; k += 1) {
        starts.push(i);
        ends.push(end);
      }
      text += folded;
      if (folded.length > 0) lastWasSpace = false;
      // A lone combining mark belongs to the char before it.
      else if (ends.length > 0) ends[ends.length - 1] = end;
    }
    i = end;
  }
  return { text, starts, ends };
}

/** The folded, trimmed query; empty when there is nothing to look for. */
export function foldQuery(query: string): string {
  return foldForSearch(query.trim()).text.trim();
}
