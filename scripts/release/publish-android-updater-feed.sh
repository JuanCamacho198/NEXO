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
#
# Optional ASR plugin metadata (all omitted -> feed JSON left untouched):
#   ASR_PLUGIN_PATH          Path to nexo-asr-plugin-arm64.apk; if set, size
#                            and sha256 are derived when omitted and the APK
#                            is also uploaded to ${STABLE_TAG}.
#   ASR_PLUGIN_URL           Download URL for the ASR plugin APK.
#   ASR_PLUGIN_VERSION_CODE  Integer versionCode (defaults to feed .versionCode).
#   ASR_PLUGIN_SIZE          File size in bytes.
#   ASR_PLUGIN_SHA256        Hex SHA-256 digest (64 hex chars).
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

TMP_DIR=""
cleanup() {
  if [ -n "${TMP_DIR}" ] && [ -d "${TMP_DIR}" ]; then
    rm -rf "${TMP_DIR}"
  fi
}
trap cleanup EXIT

PUBLISH_FEED="${FEED}"
ASR_PLUGIN_PATH="${ASR_PLUGIN_PATH:-}"
ASR_PLUGIN_URL="${ASR_PLUGIN_URL:-}"
ASR_PLUGIN_VERSION_CODE="${ASR_PLUGIN_VERSION_CODE:-}"
ASR_PLUGIN_SIZE="${ASR_PLUGIN_SIZE:-}"
ASR_PLUGIN_SHA256="${ASR_PLUGIN_SHA256:-}"

if [ -n "${ASR_PLUGIN_PATH}" ] || [ -n "${ASR_PLUGIN_URL}" ] || [ -n "${ASR_PLUGIN_SIZE}" ] || [ -n "${ASR_PLUGIN_SHA256}" ]; then
  if [ -n "${ASR_PLUGIN_PATH}" ]; then
    if [ ! -f "${ASR_PLUGIN_PATH}" ]; then
      echo "::error::ASR_PLUGIN_PATH does not exist: ${ASR_PLUGIN_PATH}" >&2
      exit 1
    fi
    if [ -z "${ASR_PLUGIN_URL}" ]; then
      ASR_PLUGIN_URL="https://github.com/${REPO}/releases/download/${TAG}/$(basename "${ASR_PLUGIN_PATH}")"
    fi
    if [ -z "${ASR_PLUGIN_SIZE}" ]; then
      ASR_PLUGIN_SIZE="$(stat -c%s "${ASR_PLUGIN_PATH}" 2>/dev/null || wc -c < "${ASR_PLUGIN_PATH}" | tr -d '[:space:]')"
    fi
    if [ -z "${ASR_PLUGIN_SHA256}" ]; then
      ASR_PLUGIN_SHA256="$(sha256sum "${ASR_PLUGIN_PATH}" | awk '{print $1}')"
    fi
  fi

  if [ -z "${ASR_PLUGIN_VERSION_CODE}" ]; then
    ASR_PLUGIN_VERSION_CODE="$(jq -r '.versionCode' "${FEED}")"
  fi

  if [ -z "${ASR_PLUGIN_URL}" ]; then
    echo "::error::ASR_PLUGIN_URL must be set when publishing asrPlugin metadata" >&2
    exit 1
  fi
  if ! [[ "${ASR_PLUGIN_VERSION_CODE}" =~ ^[0-9]+$ ]]; then
    echo "::error::ASR_PLUGIN_VERSION_CODE must be an integer, got '${ASR_PLUGIN_VERSION_CODE}'" >&2
    exit 1
  fi
  if ! [[ "${ASR_PLUGIN_SIZE}" =~ ^[0-9]+$ ]] || [ "${ASR_PLUGIN_SIZE}" -le 0 ]; then
    echo "::error::ASR_PLUGIN_SIZE must be a positive integer, got '${ASR_PLUGIN_SIZE}'" >&2
    exit 1
  fi
  if ! [[ "${ASR_PLUGIN_SHA256}" =~ ^[0-9a-fA-F]{64}$ ]]; then
    echo "::error::ASR_PLUGIN_SHA256 must be a 64-char hex digest, got '${ASR_PLUGIN_SHA256}'" >&2
    exit 1
  fi

  TMP_DIR="$(mktemp -d)"
  PUBLISH_FEED="${TMP_DIR}/$(basename "${FEED}")"
  jq \
    --arg url "${ASR_PLUGIN_URL}" \
    --argjson versionCode "${ASR_PLUGIN_VERSION_CODE}" \
    --argjson size "${ASR_PLUGIN_SIZE}" \
    --arg sha256 "${ASR_PLUGIN_SHA256}" \
    '.asrPlugin = {url: $url, versionCode: $versionCode, size: $size, sha256: $sha256}' \
    "${FEED}" > "${PUBLISH_FEED}"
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
  echo "Dry run: would upload ${PUBLISH_FEED} (version ${VERSION}) to ${STABLE_TAG} and to: ${LEGACY[*]:-<none>}"
  if [ -n "${ASR_PLUGIN_PATH}" ]; then
    echo "Dry run: would also upload ${ASR_PLUGIN_PATH} to ${STABLE_TAG}"
  fi
  exit 0
fi

NOTES="Stable, versionless Android update feed read by the in-app updater.

This release holds latest-android.json (and optional plugin APKs when published), re-uploaded with --clobber by release-builds.yml after every android-v* release. It is a prerelease on purpose: that keeps it off the repository \"Latest\" badge and keeps releases/latest from resolving to it."

if gh release view "${STABLE_TAG}" --repo "${REPO}" >/dev/null 2>&1; then
  gh release edit "${STABLE_TAG}" --repo "${REPO}" --prerelease \
    --title "Android update feed (stable)" --notes "${NOTES}"
else
  gh release create "${STABLE_TAG}" --repo "${REPO}" --prerelease \
    --title "Android update feed (stable)" --notes "${NOTES}" \
    --target "${GITHUB_SHA:-main}"
fi
gh release upload "${STABLE_TAG}" "${PUBLISH_FEED}" --clobber --repo "${REPO}"
echo "Published ${STABLE_TAG}/latest-android.json (Android ${VERSION})"

if [ -n "${ASR_PLUGIN_PATH}" ]; then
  gh release upload "${STABLE_TAG}" "${ASR_PLUGIN_PATH}" --clobber --repo "${REPO}"
  echo "Published ${STABLE_TAG}/$(basename "${ASR_PLUGIN_PATH}") (Android ${VERSION})"
fi

for legacy in "${LEGACY[@]}"; do
  gh release upload "${legacy}" "${PUBLISH_FEED}" --clobber --repo "${REPO}"
  echo "Pointed ${legacy}/latest-android.json at ${VERSION}"
done

# Read it back: the API copy is authoritative and uncached, the public URL is
# retried because the CDN lags behind a --clobber upload (see the helper).
bash "$(dirname "$0")/verify-published-asset.sh" \
  "${STABLE_TAG}" latest-android.json '.version' "${VERSION}"
echo "Verified: ${STABLE_TAG} serves Android ${VERSION}"
