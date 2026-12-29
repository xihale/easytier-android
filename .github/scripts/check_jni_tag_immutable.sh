#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: $0 <tag> [owner/repo]" >&2
}

if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
  usage
  exit 2
fi

TAG="$1"
REPO="${2:-${GITHUB_REPOSITORY:-}}"
API_BASE="${GITHUB_API_URL:-https://api.github.com}"
API_BASE="${API_BASE%/}"
TOKEN="${GH_TOKEN:-${GITHUB_TOKEN:-}}"

if [ -z "$TAG" ] || [[ ! "$TAG" =~ ^jni-[A-Za-z0-9._-]+$ ]] || [[ "$TAG" == *..* ]]; then
  echo "::error::Invalid JNI tag '${TAG}': must match ^jni-[A-Za-z0-9._-]+$ and must not contain '..'." >&2
  exit 1
fi

if [ -z "$REPO" ] || [[ ! "$REPO" =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]]; then
  echo "::error::Invalid or missing repository '${REPO}': expected owner/repo via argument or GITHUB_REPOSITORY." >&2
  exit 1
fi

TMP_DIR="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

CURL_HEADERS=(
  -H "Accept: application/vnd.github+json"
  -H "X-GitHub-Api-Version: 2022-11-28"
)
if [ -n "$TOKEN" ]; then
  CURL_HEADERS+=(-H "Authorization: Bearer ${TOKEN}")
fi

check_endpoint() {
  local kind="$1"
  local url="$2"
  local body_file="${TMP_DIR}/${kind}.body"
  local err_file="${TMP_DIR}/${kind}.err"
  local http_code=""
  local curl_rc=0

  http_code="$(curl -sS --connect-timeout 15 --max-time 30 \
    -o "$body_file" -w '%{http_code}' \
    "${CURL_HEADERS[@]}" \
    "$url" 2>"$err_file")" || curl_rc=$?

  if [ "$curl_rc" -ne 0 ]; then
    local err_msg=""
    err_msg="$(tr '\n' ' ' < "$err_file" | sed 's/[[:space:]]*$//')"
    echo "::error::Failed to query GitHub ${kind} API for JNI tag '${TAG}' (curl exit ${curl_rc}): ${err_msg:-transport error}" >&2
    exit 1
  fi

  case "$http_code" in
    404)
      return 0
      ;;
    200)
      echo "::error::JNI tag '${TAG}' already exists (${kind} API returned HTTP 200). Published JNI releases and tags are immutable; supply a new inputs.version if a rebuild is intentional." >&2
      exit 1
      ;;
    *)
      local api_msg=""
      if [ -s "$body_file" ] && command -v jq >/dev/null 2>&1; then
        api_msg="$(jq -r '.message // empty' "$body_file" 2>/dev/null || true)"
      fi
      echo "::error::Unable to verify immutability of JNI tag '${TAG}' (${kind} API returned HTTP ${http_code}${api_msg:+: ${api_msg}}). Failing closed." >&2
      exit 1
      ;;
  esac
}

check_endpoint "releases" "${API_BASE}/repos/${REPO}/releases/tags/${TAG}"
check_endpoint "git-ref" "${API_BASE}/repos/${REPO}/git/ref/tags/${TAG}"

echo "Verified JNI tag '${TAG}' does not exist in ${REPO} (releases and git refs both returned HTTP 404)."
