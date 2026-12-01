#!/usr/bin/env bash
# Publishes the Android update feed where every installed build can read it.
#
# Usage: publish-android-updater-feed.sh <android-vX.Y.Z> <path/to/latest-android.json> [--dry-run]
#
# 1. `android-latest` (a PRERELEASE, created on first run) gets the feed as
#    latest-android.json. Builds from this change on bake that versionless URL,
#    so a new release reaches them without a new build. Prerelease keeps it off
#    the "Latest" badge and out of releases/latest, like `desktop-latest`.
# 2. Every OLDER android-v* release gets the same feed as its own
#    latest-android.json. Builds before this change baked the URL of their own
#    tag's feed, which could only ever report their own version ("up to date"
#    forever). Overwriting that one file is the only way to reach them; their
#    APK, AAB and SHA256SUMS.txt are left alone (the sums exclude the feed).
#
# Environment: GH_TOKEN (contents: write), GITHUB_REPOSITORY (owner/repo),
# GITHUB_SHA (commit for the first create of android-latest).
set -euo pipefail

TAG="${1:?usage: publish-android-updater-feed.sh <android-vX.Y.Z> <feed.json> [--dry-run]}"
FEED="${2:?usage: publish-android-updater-feed.sh <android-vX.Y.Z> <feed.json> [--dry-run]}"
DRY_RUN="${3:-}"
REPO="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY must be set}"
STABLE_TAG="${STABLE_TAG:-android-latest}"
VERSION="${TAG#android-v}"

if ! jq -e --arg v "${VERSION}" '.version == $v and (.versionCode | type) == "number" and (.assets | length) > 0' "${FEED}" >/dev/null; then
  echo "::error::${FEED} does not describe ${TAG}; refusing to publish it" >&2
  exit 1
fi

# Strictly OLDER Android releases. A rerun of an old tag must never overwrite a
# newer release's feed with its older version, so neither it nor anything after
# it is touched.
is_older() { [ "$1" != "$2" ] && [ "$(printf '%s\n%s\n' "$1" "$2" | sort -V | head -1)" = "$1" ]; }
mapfile -t LEGACY < <(
  gh release list --repo "${REPO}" --limit 200 --json tagName --jq '.[].tagName' |
    grep -E '^android-v[0-9]+\.[0-9]+\.[0-9]+$' |
    while read -r candidate; do
      if is_older "${candidate#android-v}" "${VERSION}"; then echo "${candidate}"; fi
    done
)

# android-latest moves only forward for the same reason.
if current="$(curl -fsSL "https://github.com/${REPO}/releases/download/${STABLE_TAG}/latest-android.json" 2>/dev/null | jq -r '.version')" &&
  [ -n "${current}" ] && [ "${current}" != "null" ] && is_older "${VERSION}" "${current}"; then
  echo "${STABLE_TAG} already serves ${current}, newer than ${VERSION}; leaving every feed as it is"
  exit 0
fi

if [ "${DRY_RUN}" = "--dry-run" ]; then
  echo "Dry run: would upload ${FEED} (version ${VERSION}) to ${STABLE_TAG} and to: ${LEGACY[*]:-<none>}"
  exit 0
fi

NOTES="Stable, versionless Android update feed read by the in-app updater.

This release holds a single asset, latest-android.json, re-uploaded with --clobber by release-builds.yml after every android-v* release. It is a prerelease on purpose: that keeps it off the repository \"Latest\" badge and keeps releases/latest from resolving to it."

if gh release view "${STABLE_TAG}" --repo "${REPO}" >/dev/null 2>&1; then
  gh release edit "${STABLE_TAG}" --repo "${REPO}" --prerelease \
    --title "Android update feed (stable)" --notes "${NOTES}"
else
  gh release create "${STABLE_TAG}" --repo "${REPO}" --prerelease \
    --title "Android update feed (stable)" --notes "${NOTES}" \
    --target "${GITHUB_SHA:-main}"
fi
gh release upload "${STABLE_TAG}" "${FEED}" --clobber --repo "${REPO}"
echo "Published ${STABLE_TAG}/latest-android.json (Android ${VERSION})"

for legacy in "${LEGACY[@]}"; do
  gh release upload "${legacy}" "${FEED}" --clobber --repo "${REPO}"
  echo "Pointed ${legacy}/latest-android.json at ${VERSION}"
done

# Read it back the way an installed build does: a plain GET of the stable URL.
served="$(curl -fsSL "https://github.com/${REPO}/releases/download/${STABLE_TAG}/latest-android.json" | jq -r '.version')"
if [ "${served}" != "${VERSION}" ]; then
  echo "::error::${STABLE_TAG}/latest-android.json serves ${served}, expected ${VERSION}" >&2
  exit 1
fi
echo "Verified: ${STABLE_TAG} serves Android ${VERSION}"
