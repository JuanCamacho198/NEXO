export const MAX_DICTIONARY_MARKS = 2000;

const REGEX_SPECIALS = /[\\^$.*+?()[\]{}|]/g;
const SIMPLE_WORD_RE = /^[\p{L}\p{N}]+$/u;
const FIRST_TOKEN_RE = /^[\p{L}\p{N}]+/u;
const WHITESPACE_PHRASE_RE = /^[\p{L}\p{N}\s]+$/u;

const escapeRegex = (value: string): string => value.replace(REGEX_SPECIALS, '\\$&');

type FastWordIndex = {
  singleWords: Set<string>;
  multiFirstTokens: Set<string>;
  hasSpecial: boolean;
};

const fastMatchers = new WeakMap<RegExp, FastWordIndex>();

function buildFastIndex(words: readonly string[]): FastWordIndex {
  const singleWords = new Set<string>();
  const multiFirstTokens = new Set<string>();
  let hasSpecial = false;

  for (const raw of words) {
    const trimmed = raw?.trim();
    if (!trimmed) continue;
    const lower = trimmed.toLowerCase();
    if (lower.length !== trimmed.length) {
      hasSpecial = true;
      continue;
    }
    if (SIMPLE_WORD_RE.test(trimmed)) {
      singleWords.add(lower);
    } else if (WHITESPACE_PHRASE_RE.test(trimmed)) {
      const first = FIRST_TOKEN_RE.exec(lower)?.[0];
      if (first) {
        multiFirstTokens.add(first);
      } else {
        hasSpecial = true;
      }
    } else {
      hasSpecial = true;
    }
  }

  return { singleWords, multiFirstTokens, hasSpecial };
}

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
  if (!source) return null;
  const regex = new RegExp(source, DICTIONARY_WORD_FLAGS);
  fastMatchers.set(regex, buildFastIndex(words));
  return regex;
}

export type WordMatch = { start: number; end: number };

export function findWordMatches(
  text: string,
  regex: RegExp,
  limit: number = MAX_DICTIONARY_MARKS,
): WordMatch[] {
  if (!text || limit <= 0) return [];

  const fast = fastMatchers.get(regex);
  if (fast && !fast.hasSpecial) {
    const tokenRe = /[\p{L}\p{N}]+/gu;
    const found: WordMatch[] = [];
    let needsRegex = false;
    let tokenMatch: RegExpExecArray | null;
    while ((tokenMatch = tokenRe.exec(text)) !== null) {
      const tokenLower = tokenMatch[0].toLowerCase();
      if (fast.multiFirstTokens.size > 0 && fast.multiFirstTokens.has(tokenLower)) {
        needsRegex = true;
        break;
      }
      if (found.length < limit && fast.singleWords.has(tokenLower)) {
        found.push({ start: tokenMatch.index, end: tokenMatch.index + tokenMatch[0].length });
        if (found.length >= limit && fast.multiFirstTokens.size === 0) break;
      }
    }
    if (!needsRegex) return found;
  }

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
