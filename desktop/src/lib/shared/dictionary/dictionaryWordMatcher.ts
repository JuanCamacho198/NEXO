export const MAX_DICTIONARY_MARKS = 2000;

const REGEX_SPECIALS = /[\\^$.*+?()[\]{}|]/g;

const escapeRegex = (value: string): string => value.replace(REGEX_SPECIALS, '\\$&');

/**
 * One whole-word, case-insensitive, Unicode-aware matcher over the exact saved
 * forms. Longest words come first so "ice cream" wins over "ice".
 */
export function buildDictionaryWordSource(words: readonly string[]): string | null {
  const unique = new Set<string>();
  for (const word of words) {
    const trimmed = word?.trim();
    if (trimmed) unique.add(trimmed);
  }
  if (unique.size === 0) return null;
  const body = [...unique]
    .sort((a, b) => b.length - a.length || a.localeCompare(b))
    .map(escapeRegex)
    .join('|');
  return '(?<![\\p{L}\\p{N}])(?:' + body + ')(?![\\p{L}\\p{N}])';
}

export const DICTIONARY_WORD_FLAGS = 'giu';

export function buildDictionaryWordRegex(words: readonly string[]): RegExp | null {
  const source = buildDictionaryWordSource(words);
  return source ? new RegExp(source, DICTIONARY_WORD_FLAGS) : null;
}

export type WordMatch = { start: number; end: number };

export function findWordMatches(
  text: string,
  regex: RegExp,
  limit: number = MAX_DICTIONARY_MARKS,
): WordMatch[] {
  const found: WordMatch[] = [];
  regex.lastIndex = 0;
  let match: RegExpExecArray | null;
  while (found.length < limit && (match = regex.exec(text)) !== null) {
    if (match[0].length === 0) {
      regex.lastIndex++;
      continue;
    }
    found.push({ start: match.index, end: match.index + match[0].length });
  }
  return found;
}
