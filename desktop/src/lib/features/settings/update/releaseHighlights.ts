/** Conventional-commit types that describe work on the project, not news for a reader. */
const NOT_NEWS = new Set(['chore', 'ci', 'docs', 'test', 'refactor', 'build', 'style']);

const LIST_ITEM = /^\s*[*-]\s+(.*)$/;
const COMMIT_TYPE = /^([a-zA-Z]+)(\([^)]*\))?!?:\s*(.*)$/;
const BY_AUTHOR = /\s+by\s+@\S+(\s+in\s+\S+)?\s*$/;
const TRAILING_URL = /\s+https?:\/\/\S+\s*$/;
const TRAILING_PR = /\s+\(#\d+\)\s*$/;

function highlightOf(item: string): string | null {
  let text = item.replace(BY_AUTHOR, '').replace(TRAILING_URL, '').replace(TRAILING_PR, '').trim();
  const typed = COMMIT_TYPE.exec(text);
  if (typed) {
    if (NOT_NEWS.has(typed[1]!.toLowerCase())) return null;
    text = typed[3]!.trim();
  }
  if (text.length === 0) return null;
  return text.charAt(0).toUpperCase() + text.slice(1);
}

/**
 * The changes an update prompt should show, from a GitHub-generated release
 * body. Shared with Android; the rule and its cases live in
 * `packages/release-notes-fixtures`.
 */
export function releaseHighlights(markdown: string): string[] {
  const highlights: string[] = [];
  const seen = new Set<string>();
  let inContributors = false;
  for (const line of markdown.split(/\r?\n/)) {
    const trimmed = line.trim();
    if (trimmed.startsWith('#')) {
      inContributors = trimmed.replace(/^#+/, '').trim().toLowerCase() === 'new contributors';
      continue;
    }
    if (inContributors) continue;
    const item = LIST_ITEM.exec(line)?.[1];
    if (item === undefined) continue;
    const highlight = highlightOf(item);
    if (highlight === null || seen.has(highlight.toLowerCase())) continue;
    seen.add(highlight.toLowerCase());
    highlights.push(highlight);
  }
  return highlights;
}
