#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CHECK_SCRIPT="$SCRIPT_DIR/check_release_tag.sh"

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

assert_valid() {
  local tag="$1"
  local log="$TMP_ROOT/valid.log"
  if ! bash "$CHECK_SCRIPT" "$tag" >"$log" 2>&1; then
    echo "FAIL [valid]: expected '${tag}' to pass"
    cat "$log"
    exit 1
  fi
  echo "PASS [valid]: accepted '${tag}'"
}

assert_invalid() {
  local label="$1"
  shift
  local log="$TMP_ROOT/invalid.log"
  set +e
  bash "$CHECK_SCRIPT" "$@" >"$log" 2>&1
  local rc=$?
  set -e
  if [ "$rc" -eq 0 ]; then
    echo "FAIL [${label}]: expected failure for '$*'"
    cat "$log"
    exit 1
  fi
  echo "PASS [${label}]: rejected '$*' (exit=${rc})"
}

# Valid release and prerelease tags
assert_valid "v0.2.8"
assert_valid "v0.3.0-alpha"
assert_valid "v0.3.0-alpha.0"
assert_valid "v0.3.0-beta"
assert_valid "v0.3.0-beta.1"
assert_valid "v0.3.0-beta.29"
assert_valid "v0.3.0-rc.1"
assert_valid "v0.3.0"
assert_valid "v1.0.0"
assert_valid "v20.99.99"
assert_valid "v20.99.99-rc.29"

# Invalid formats and out-of-bounds components
assert_invalid "missing_arg"
assert_invalid "empty_arg" ""
assert_invalid "missing_v_prefix" "0.3.0"
assert_invalid "missing_patch" "v0.3"
assert_invalid "extra_segment" "v0.3.0.1"
assert_invalid "unsupported_prerelease" "v0.3.0-hotfix.1"
assert_invalid "prerelease_overflow" "v0.3.0-beta.30"
assert_invalid "major_overflow" "v21.0.0"
assert_invalid "minor_overflow" "v0.100.0"
assert_invalid "patch_overflow" "v0.0.100"
assert_invalid "leading_zero_major" "v01.0.0"
assert_invalid "leading_zero_prerelease" "v0.3.0-beta.01"
assert_invalid "trailing_dot" "v0.3.0-beta."
assert_invalid "huge_major_overflow" "v99999999999999999999999999999.0.0"

echo "ALL check_release_tag VERIFICATION CHECKS PASSED"
