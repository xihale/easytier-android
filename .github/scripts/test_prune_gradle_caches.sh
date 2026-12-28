#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PRUNE_SCRIPT="$SCRIPT_DIR/prune_gradle_caches.sh"

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

FAKE_BIN="$TMP_ROOT/bin"
mkdir -p "$FAKE_BIN"
DELETE_LOG="$TMP_ROOT/deleted_ids.log"

cat > "$FAKE_BIN/gh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

if [ "$1" != "api" ]; then
  echo "unexpected gh subcommand: $*" >&2
  exit 1
fi
shift

method="GET"
endpoint=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --paginate)
      shift
      ;;
    -X|--method)
      method="$2"
      shift 2
      ;;
    *)
      endpoint="$1"
      shift
      ;;
  esac
done

if [ "$method" = "GET" ]; then
  cat "$FAKE_GH_LIST_FIXTURE"
  exit 0
fi

if [ "$method" = "DELETE" ]; then
  cache_id="${endpoint##*/}"
  if [ "${FAKE_GH_404_ID:-}" = "$cache_id" ]; then
    echo "gh: Not Found (HTTP 404)" >&2
    exit 1
  fi
  echo "$cache_id" >> "$FAKE_GH_DELETE_LOG"
  exit 0
fi

echo "unexpected method: $method" >&2
exit 1
EOF
chmod +x "$FAKE_BIN/gh"

FIXTURE="$TMP_ROOT/caches_paginated.json"
cat > "$FIXTURE" <<'EOF'
{
  "total_count": 12,
  "actions_caches": [
    {
      "id": 101,
      "ref": "refs/heads/main",
      "key": "gradle-home-v2|Linux-X64|lint-debug|11111111",
      "created_at": "2026-12-26T01:00:00Z",
      "last_accessed_at": "2026-12-26T01:00:00Z",
      "size_in_bytes": 1000
    },
    {
      "id": 102,
      "ref": "refs/heads/main",
      "key": "gradle-home-v2|Linux-X64|lint-debug|22222222",
      "created_at": "2026-12-27T01:00:00Z",
      "last_accessed_at": "2026-12-27T01:00:00Z",
      "size_in_bytes": 1000
    },
    {
      "id": 103,
      "ref": "refs/heads/main",
      "key": "gradle-home-v2|Linux-X64|unit-tests-aaaaaaaa",
      "created_at": "2026-12-26T02:00:00Z",
      "last_accessed_at": "2026-12-26T02:00:00Z",
      "size_in_bytes": 1000
    },
    {
      "id": 104,
      "ref": "refs/heads/main",
      "key": "gradle-home-v2|Linux-X64|unit-tests-bbbbbbbb",
      "created_at": "2026-12-27T02:00:00Z",
      "last_accessed_at": "2026-12-27T02:00:00Z",
      "size_in_bytes": 1000
    },
    {
      "id": 201,
      "ref": "refs/heads/main",
      "key": "gradle-dependencies-v2-1111111111111111",
      "created_at": "2026-12-25T01:00:00Z",
      "last_accessed_at": "2026-12-25T01:00:00Z",
      "size_in_bytes": 530000000
    },
    {
      "id": 202,
      "ref": "refs/heads/main",
      "key": "gradle-dependencies-v2-2222222222222222",
      "created_at": "2026-12-27T01:00:00Z",
      "last_accessed_at": "2026-12-27T01:00:00Z",
      "size_in_bytes": 530000000
    },
    {
      "id": 203,
      "ref": "refs/heads/main",
      "key": "gradle-dependencies-v2-3333333333333333",
      "created_at": "2026-12-27T02:00:00Z",
      "last_accessed_at": "2026-12-27T02:00:00Z",
      "size_in_bytes": 1200000000
    }
  ]
}
{
  "total_count": 12,
  "actions_caches": [
    {
      "id": 301,
      "ref": "refs/heads/main",
      "key": "gradle-transforms-v2-aaaa1111bbbb2222",
      "created_at": "2026-12-26T01:00:00Z",
      "last_accessed_at": "2026-12-26T01:00:00Z",
      "size_in_bytes": 200000000
    },
    {
      "id": 302,
      "ref": "refs/heads/main",
      "key": "gradle-transforms-v2-cccc3333dddd4444",
      "created_at": "2026-12-27T01:00:00Z",
      "last_accessed_at": "2026-12-27T01:00:00Z",
      "size_in_bytes": 200000000
    },
    {
      "id": 401,
      "ref": "refs/heads/main",
      "key": "v0-rust-build-Linux-x64-5cd94617-12ed8b0f",
      "created_at": "2026-12-20T01:00:00Z",
      "last_accessed_at": "2026-12-20T01:00:00Z",
      "size_in_bytes": 679000000
    },
    {
      "id": 402,
      "ref": "refs/heads/main",
      "key": "v0-rust-build-Linux-x64-6de05728-99aa88bb",
      "created_at": "2026-12-27T01:00:00Z",
      "last_accessed_at": "2026-12-27T01:00:00Z",
      "size_in_bytes": 679000000
    },
    {
      "id": 403,
      "ref": "refs/heads/main",
      "key": "cargo-ndk-Linux-X64-4.1.2",
      "created_at": "2026-12-20T01:00:00Z",
      "last_accessed_at": "2026-12-20T01:00:00Z",
      "size_in_bytes": 1560000
    },
    {
      "id": 501,
      "ref": "refs/pull/99/merge",
      "key": "gradle-transforms-v2-eeee5555ffff6666",
      "created_at": "2026-12-25T01:00:00Z",
      "last_accessed_at": "2026-12-25T01:00:00Z",
      "size_in_bytes": 100000000
    }
  ]
}
EOF

# Case 1: normal run deletes only superseded gradle-* entries on refs/heads/main
# Expected deletions: 101 (old lint-debug home), 103 (old unit-tests home),
# 201 (oldest of 3 shared gradle-dependencies-v2; newest 2 kept for lint-debug + unit-tests),
# 301 (old gradle-transforms-v2).
# Must NOT delete: 102, 104, 202, 203, 302, 401, 402 (rust), 403 (cargo-ndk), 501 (PR ref).
: > "$DELETE_LOG"
PATH="$FAKE_BIN:$PATH" \
  GITHUB_REPOSITORY="xihale/easytier-android" \
  FAKE_GH_LIST_FIXTURE="$FIXTURE" \
  FAKE_GH_DELETE_LOG="$DELETE_LOG" \
  bash "$PRUNE_SCRIPT" >"$TMP_ROOT/case1.log" 2>&1

actual_deleted="$(sort -n "$DELETE_LOG" | tr '\n' ' ' | sed 's/ $//')"
expected_deleted="101 103 201 301"
if [ "$actual_deleted" != "$expected_deleted" ]; then
  echo "FAIL [normal_prune]: expected deleted IDs '${expected_deleted}', got '${actual_deleted}'" >&2
  cat "$TMP_ROOT/case1.log" >&2
  exit 1
fi
echo "PASS [normal_prune]: deleted only superseded gradle-* entries (${actual_deleted}) and protected Rust/PR caches"

# Case 2: DRY_RUN=true deletes nothing
: > "$DELETE_LOG"
PATH="$FAKE_BIN:$PATH" \
  GITHUB_REPOSITORY="xihale/easytier-android" \
  DRY_RUN="true" \
  FAKE_GH_LIST_FIXTURE="$FIXTURE" \
  FAKE_GH_DELETE_LOG="$DELETE_LOG" \
  bash "$PRUNE_SCRIPT" >"$TMP_ROOT/case2.log" 2>&1

if [ -s "$DELETE_LOG" ]; then
  echo "FAIL [dry_run]: expected zero deletions, got:" >&2
  cat "$DELETE_LOG" >&2
  exit 1
fi
echo "PASS [dry_run]: performed zero deletions"

# Case 3: 404 on one superseded cache entry does not fail or abort remaining deletions
: > "$DELETE_LOG"
PATH="$FAKE_BIN:$PATH" \
  GITHUB_REPOSITORY="xihale/easytier-android" \
  FAKE_GH_LIST_FIXTURE="$FIXTURE" \
  FAKE_GH_DELETE_LOG="$DELETE_LOG" \
  FAKE_GH_404_ID="103" \
  bash "$PRUNE_SCRIPT" >"$TMP_ROOT/case3.log" 2>&1

actual_deleted="$(sort -n "$DELETE_LOG" | tr '\n' ' ' | sed 's/ $//')"
expected_deleted="101 201 301"
if [ "$actual_deleted" != "$expected_deleted" ]; then
  echo "FAIL [404_resilience]: expected deleted IDs '${expected_deleted}', got '${actual_deleted}'" >&2
  cat "$TMP_ROOT/case3.log" >&2
  exit 1
fi
echo "PASS [404_resilience]: tolerated 404 and deleted remaining superseded entries (${actual_deleted})"

echo "ALL prune_gradle_caches VERIFICATION CHECKS PASSED"
