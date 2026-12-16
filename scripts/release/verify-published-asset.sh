#!/usr/bin/env bash
# Verifies a published release asset serves the expected value, and tells a real
# publish failure apart from a CDN that has not caught up yet.
#
# Usage: verify-published-asset.sh <tag> <asset> <jq-filter> <expected> [out-file]
# Env:
#   GITHUB_REPOSITORY  owner/repo
#   GH_TOKEN           read access to the release
#   API_ATTEMPTS/API_DELAY, CDN_ATTEMPTS/CDN_DELAY  override the retry budgets
#
# Why two reads:
#   `gh release upload --clobber` returns once the release holds the new bytes,
#   but https://github.com/<repo>/releases/download/<tag>/<asset> is served
#   through a CDN that keeps serving the PREVIOUS bytes for a minute or two.
#   Reading only that URL made every Android release fail its own verification:
#   right after android-latest was updated to 0.8.0 the check read 0.7.3, while
#   the asset itself served 0.8.0 moments later.
#
#   So the API asset endpoint (authoritative, uncached) decides pass/fail, and
#   the CDN read is retried: if it is still behind after the budget, that is a
#   warning, not a failed release. Clients read that URL on their own schedule,
#   so the lag clears without a republish.
set -euo pipefail

if [ "$#" -lt 4 ]; then
  echo "usage: verify-published-asset.sh <tag> <asset> <jq-filter> <expected> [out-file]" >&2
  exit 2
fi

TAG="$1"
ASSET="$2"
FILTER="$3"
EXPECTED="$4"
OUT="${5:-}"
REPO="${GITHUB_REPOSITORY:?GITHUB_REPOSITORY must be set}"

API_ATTEMPTS="${API_ATTEMPTS:-5}"
API_DELAY="${API_DELAY:-6}"
CDN_ATTEMPTS="${CDN_ATTEMPTS:-8}"
CDN_DELAY="${CDN_DELAY:-15}"

CDN_URL="https://github.com/${REPO}/releases/download/${TAG}/${ASSET}"

api_read() {
  local id
  id="$(gh api "repos/${REPO}/releases/tags/${TAG}" \
    --jq ".assets[] | select(.name == \"${ASSET}\") | .id" 2>/dev/null | head -1)"
  [ -n "${id}" ] || return 1
  gh api "repos/${REPO}/releases/assets/${id}" \
    -H "Accept: application/octet-stream" 2>/dev/null
}

# 1. Authoritative read. A mismatch here after every retry means the publish
#    itself did not land, which must fail the build.
body=""
actual=""
for attempt in $(seq 1 "${API_ATTEMPTS}"); do
  actual="<absent>"
  if body="$(api_read)" && [ -n "${body}" ]; then
    actual="$(printf '%s' "${body}" | jq -r "${FILTER}" 2>/dev/null || echo "<unparsable>")"
    if [ "${actual}" = "${EXPECTED}" ]; then
      break
    fi
  fi
  if [ "${attempt}" -eq "${API_ATTEMPTS}" ]; then
    echo "::error::${TAG}/${ASSET} reports ${actual}, expected ${EXPECTED} (read through the API, so this is not CDN lag)" >&2
    exit 1
  fi
  sleep "${API_DELAY}"
done

if [ -n "${OUT}" ]; then
  printf '%s\n' "${body}" > "${OUT}"
fi

# 2. Best-effort read of the public URL every installed client uses.
served=""
for attempt in $(seq 1 "${CDN_ATTEMPTS}"); do
  served="$(curl -fsSL "${CDN_URL}" 2>/dev/null | jq -r "${FILTER}" 2>/dev/null || true)"
  if [ "${served}" = "${EXPECTED}" ]; then
    break
  fi
  if [ "${attempt}" -lt "${CDN_ATTEMPTS}" ]; then
    sleep "${CDN_DELAY}"
  fi
done

if [ "${served}" != "${EXPECTED}" ]; then
  echo "::warning::${CDN_URL} still serves ${served:-<none>} instead of ${EXPECTED} after ${CDN_ATTEMPTS} attempts. The release is correct (the API serves ${EXPECTED}); the CDN lag clears without a republish." >&2
else
  echo "CDN serves ${EXPECTED}: ${CDN_URL}"
fi
