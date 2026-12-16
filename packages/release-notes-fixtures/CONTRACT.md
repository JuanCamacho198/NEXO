# Release-notes contract

**What an update prompt shows: the changes a reader cares about, in plain words.**

Update feeds carry the GitHub release body, which GitHub generates for
developers: a `## What's Changed` heading, conventional-commit prefixes,
`by @author in https://…/pull/N`, a `New Contributors` section and a
`**Full Changelog**` link. Both apps turn it into a short list of highlights:

- Only list items (`* ` or `- `) are candidates. Headings, prose, blockquotes,
  HTML comments and everything under `## New Contributors` are dropped.
- A conventional-commit type is read and removed with its scope and `!`
  (`feat(reader)!: x` → `x`). Items typed `chore`, `ci`, `docs`, `test`,
  `refactor`, `build` or `style` are not news and are dropped. Untyped items
  are kept.
- The trailing `by @user in <url>`, a bare trailing URL and a trailing `(#123)`
  are removed. The first letter is capitalised.
- An item already listed (compared case-insensitively) is not repeated.
- No highlights is a valid answer: the prompt then shows its generic line.

`release-notes-fixtures.json` lists `{ name, input, expected: [lines] }`.

| Platform | Rule | Test |
| --- | --- | --- |
| Android | `android/core/domain/.../update/ReleaseHighlights.kt` | `ReleaseHighlightsFixtureTest` |
| Desktop | `desktop/src/lib/features/settings/update/releaseHighlights.ts` | `release-highlights-fixtures.test.ts` |
