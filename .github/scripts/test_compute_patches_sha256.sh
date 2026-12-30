#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COMPUTE_SCRIPT="$SCRIPT_DIR/compute-patches-sha256.sh"

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

ORIG_SHA="164e2db6aecd13117d840821d5b889b51cb7c463"
NEW_SHA="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"

assert_eq() {
  local label="$1"
  local actual="$2"
  local expected="$3"
  if [ "$actual" != "$expected" ]; then
    echo "FAIL [${label}]: expected '${expected}', got '${actual}'" >&2
    exit 1
  fi
  echo "PASS [${label}]"
}

assert_ne() {
  local label="$1"
  local actual="$2"
  local unexpected="$3"
  if [ "$actual" = "$unexpected" ]; then
    echo "FAIL [${label}]: expected value to differ from '${unexpected}'" >&2
    exit 1
  fi
  echo "PASS [${label}]"
}

assert_fail() {
  local label="$1"
  shift
  local log="$TMP_ROOT/${label}.log"
  set +e
  "$@" >"$log" 2>&1
  local rc=$?
  set -e
  if [ "$rc" -eq 0 ]; then
    echo "FAIL [${label}]: expected non-zero exit code, got 0" >&2
    cat "$log" >&2
    exit 1
  fi
  echo "PASS [${label}] (exit=${rc})"
}

# Seed a patches directory with UPSTREAM_REF and two patch files
PATCHES_A="$TMP_ROOT/patches_a"
mkdir -p "$PATCHES_A"
printf '%s\n' "$ORIG_SHA" > "$PATCHES_A/UPSTREAM_REF"
printf 'diff --git a/a.rs b/a.rs\n+hello\n' > "$PATCHES_A/0001-first.patch"
printf 'diff --git a/b.rs b/b.rs\n+world\n' > "$PATCHES_A/0002-second.patch"

# Seed a second patches directory with the updated UPSTREAM_REF on disk
PATCHES_B="$TMP_ROOT/patches_b"
mkdir -p "$PATCHES_B"
printf '%s\n' "$NEW_SHA" > "$PATCHES_B/UPSTREAM_REF"
cp "$PATCHES_A/0001-first.patch" "$PATCHES_B/0001-first.patch"
cp "$PATCHES_A/0002-second.patch" "$PATCHES_B/0002-second.patch"

# Case 1: Default hashing produces a 64-char lowercase hex digest matching direct sha256sum
DEFAULT_DIGEST="$(bash "$COMPUTE_SCRIPT" "$PATCHES_A")"
if [[ ! "$DEFAULT_DIGEST" =~ ^[0-9a-f]{64}$ ]]; then
  echo "FAIL [default_format]: invalid sha256 digest '${DEFAULT_DIGEST}'" >&2
  exit 1
fi
MANUAL_DIGEST="$(
  export LC_ALL=C
  cd "$PATCHES_A"
  sha256sum UPSTREAM_REF 0001-first.patch 0002-second.patch | sha256sum | awk '{print $1}'
)"
assert_eq "default_hashing" "$DEFAULT_DIGEST" "$MANUAL_DIGEST"

# Case 2: Matching --upstream-ref (separate arg and = form) produces identical digest
MATCH_DIGEST="$(bash "$COMPUTE_SCRIPT" --upstream-ref "$ORIG_SHA" "$PATCHES_A")"
assert_eq "matching_upstream_ref" "$MATCH_DIGEST" "$DEFAULT_DIGEST"

MATCH_EQ_DIGEST="$(bash "$COMPUTE_SCRIPT" "--upstream-ref=${ORIG_SHA}" "$PATCHES_A")"
assert_eq "matching_upstream_ref_equals" "$MATCH_EQ_DIGEST" "$DEFAULT_DIGEST"

# Case 3: Overridden --upstream-ref diverges from default and matches an updated UPSTREAM_REF file on disk
OVERRIDE_DIGEST="$(bash "$COMPUTE_SCRIPT" --upstream-ref "$NEW_SHA" "$PATCHES_A")"
UPDATED_DISK_DIGEST="$(bash "$COMPUTE_SCRIPT" "$PATCHES_B")"
assert_ne "override_differs_from_default" "$OVERRIDE_DIGEST" "$DEFAULT_DIGEST"
assert_eq "override_matches_updated_disk" "$OVERRIDE_DIGEST" "$UPDATED_DISK_DIGEST"

# Case 4: Overridden --upstream-ref with no *.patch files matches updated UPSTREAM_REF on disk
PATCHES_ONLY_A="$TMP_ROOT/patches_only_a"
PATCHES_ONLY_B="$TMP_ROOT/patches_only_b"
mkdir -p "$PATCHES_ONLY_A" "$PATCHES_ONLY_B"
printf '%s\n' "$ORIG_SHA" > "$PATCHES_ONLY_A/UPSTREAM_REF"
printf '%s\n' "$NEW_SHA" > "$PATCHES_ONLY_B/UPSTREAM_REF"
ONLY_OVERRIDE_DIGEST="$(bash "$COMPUTE_SCRIPT" --upstream-ref "$NEW_SHA" "$PATCHES_ONLY_A")"
ONLY_DISK_DIGEST="$(bash "$COMPUTE_SCRIPT" "$PATCHES_ONLY_B")"
assert_eq "override_no_patches_parity" "$ONLY_OVERRIDE_DIGEST" "$ONLY_DISK_DIGEST"

# Case 5: Invalid CLI arguments fail closed
assert_fail "missing_upstream_ref_value" bash "$COMPUTE_SCRIPT" --upstream-ref
assert_fail "empty_upstream_ref_value" bash "$COMPUTE_SCRIPT" --upstream-ref "" "$PATCHES_A"
assert_fail "empty_upstream_ref_equals" bash "$COMPUTE_SCRIPT" "--upstream-ref=" "$PATCHES_A"
assert_fail "whitespace_in_upstream_ref" bash "$COMPUTE_SCRIPT" --upstream-ref "abc def" "$PATCHES_A"
assert_fail "newline_in_upstream_ref" bash "$COMPUTE_SCRIPT" --upstream-ref $'abc\ndef' "$PATCHES_A"
assert_fail "unknown_flag" bash "$COMPUTE_SCRIPT" --unknown-flag "$PATCHES_A"
assert_fail "extra_positional_arg" bash "$COMPUTE_SCRIPT" "$PATCHES_A" "$PATCHES_B"
assert_fail "flag_after_positional_arg" bash "$COMPUTE_SCRIPT" "$PATCHES_A" --upstream-ref "$NEW_SHA"
assert_fail "missing_patches_dir" bash "$COMPUTE_SCRIPT" "$TMP_ROOT/nonexistent"

EMPTY_DIR="$TMP_ROOT/empty_dir"
mkdir -p "$EMPTY_DIR"
assert_fail "missing_upstream_ref_file" bash "$COMPUTE_SCRIPT" "$EMPTY_DIR"

echo "ALL compute-patches-sha256 VERIFICATION CHECKS PASSED"
