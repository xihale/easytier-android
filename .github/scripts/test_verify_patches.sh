#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VERIFY_SCRIPT="$SCRIPT_DIR/verify-patches.sh"

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

init_upstream_repo() {
  local repo_dir="$1"
  mkdir -p "$repo_dir"
  git -C "$repo_dir" init -q -b main
  git -C "$repo_dir" config user.name "Test User"
  git -C "$repo_dir" config user.email "test@example.com"
  git -C "$repo_dir" config commit.gpgsign false
  printf 'line1\nline2\n' > "$repo_dir/sample.txt"
  git -C "$repo_dir" add sample.txt
  git -C "$repo_dir" commit --no-verify -q -m "initial"
}

assert_pass() {
  local label="$1"
  local expected_msg="$2"
  shift 2
  local log="$TMP_ROOT/${label}.log"

  if ! bash "$VERIFY_SCRIPT" "$@" >"$log" 2>&1; then
    echo "FAIL [${label}]: expected success"
    cat "$log"
    exit 1
  fi
  if [ -n "$expected_msg" ] && ! grep -Fq -- "$expected_msg" "$log"; then
    echo "FAIL [${label}]: expected output to contain '${expected_msg}'"
    cat "$log"
    exit 1
  fi
  echo "PASS [${label}]"
}

assert_fail() {
  local label="$1"
  local expected_rc="$2"
  local expected_msg="$3"
  shift 3
  local log="$TMP_ROOT/${label}.log"
  local rc

  set +e
  bash "$VERIFY_SCRIPT" "$@" >"$log" 2>&1
  rc=$?
  set -e

  if [ "$rc" -ne "$expected_rc" ]; then
    echo "FAIL [${label}]: expected exit=${expected_rc}, got exit=${rc}"
    cat "$log"
    exit 1
  fi
  if [ -n "$expected_msg" ] && ! grep -Fq -- "$expected_msg" "$log"; then
    echo "FAIL [${label}]: expected output to contain '${expected_msg}'"
    cat "$log"
    exit 1
  fi
  echo "PASS [${label}] (exit=${rc})"
}

# Build two valid sequential patches against a clean upstream repo.
PATCH_GEN_REPO="$TMP_ROOT/patch_gen"
VALID_PATCHES_DIR="$TMP_ROOT/patches_valid"
mkdir -p "$VALID_PATCHES_DIR"
init_upstream_repo "$PATCH_GEN_REPO"

printf 'line1\nline2\nline3\n' > "$PATCH_GEN_REPO/sample.txt"
git -C "$PATCH_GEN_REPO" diff > "$VALID_PATCHES_DIR/0001-add-line3.patch"
git -C "$PATCH_GEN_REPO" add sample.txt
git -C "$PATCH_GEN_REPO" commit --no-verify -q -m "add line3"

printf 'line1\nline2-updated\nline3\n' > "$PATCH_GEN_REPO/sample.txt"
git -C "$PATCH_GEN_REPO" diff > "$VALID_PATCHES_DIR/0002-update-line2.patch"

# 1. Invalid CLI arguments
assert_fail "cli_no_args" 2 "Usage:"
assert_fail "cli_too_many_args_full" 2 "Usage:" "$PATCH_GEN_REPO" "$VALID_PATCHES_DIR" "extra"
assert_fail "cli_too_many_args_names_only" 2 "Usage:" --names-only "$VALID_PATCHES_DIR" "extra"

# 2. Missing upstream or patches directories
assert_fail "missing_upstream_dir" 1 "Upstream checkout directory not found" \
  "$TMP_ROOT/no_such_upstream" "$VALID_PATCHES_DIR"
assert_fail "missing_patches_dir_full" 1 "Patches directory not found" \
  "$PATCH_GEN_REPO" "$TMP_ROOT/no_such_patches"
assert_fail "missing_patches_dir_names_only" 1 "Patches directory not found" \
  --names-only "$TMP_ROOT/no_such_patches"

# 3. Empty patches directory (with non-.patch file present)
EMPTY_PATCHES_DIR="$TMP_ROOT/patches_empty"
mkdir -p "$EMPTY_PATCHES_DIR"
printf 'deadbeef\n' > "$EMPTY_PATCHES_DIR/UPSTREAM_REF"

EMPTY_UPSTREAM="$TMP_ROOT/upstream_empty"
init_upstream_repo "$EMPTY_UPSTREAM"

assert_pass "empty_patches_names_only" "No patches found" --names-only "$EMPTY_PATCHES_DIR"
assert_pass "empty_patches_full" "No patches found" "$EMPTY_UPSTREAM" "$EMPTY_PATCHES_DIR"

# 4. Valid patches in --names-only and full apply modes
assert_pass "valid_patches_names_only" "Verified 2 patch filename(s) cleanly." \
  --names-only "$VALID_PATCHES_DIR"

APPLY_UPSTREAM="$TMP_ROOT/upstream_apply"
init_upstream_repo "$APPLY_UPSTREAM"
assert_pass "valid_patches_full_apply" "Verified and applied 2 patch(es) cleanly." \
  "$APPLY_UPSTREAM" "$VALID_PATCHES_DIR"

ACTUAL_CONTENT="$(cat "$APPLY_UPSTREAM/sample.txt")"
EXPECTED_CONTENT="$(printf 'line1\nline2-updated\nline3')"
if [ "$ACTUAL_CONTENT" != "$EXPECTED_CONTENT" ]; then
  echo "FAIL [valid_patches_full_apply_content]: unexpected sample.txt content"
  printf '%s\n' "$ACTUAL_CONTENT"
  exit 1
fi
echo "PASS [valid_patches_full_apply_content]"

# 5. Default 'patches' directory resolution when second argument is omitted
DEFAULT_WORKDIR="$TMP_ROOT/default_workdir"
mkdir -p "$DEFAULT_WORKDIR/patches"
cp "$VALID_PATCHES_DIR/0001-add-line3.patch" "$DEFAULT_WORKDIR/patches/"
DEFAULT_UPSTREAM="$TMP_ROOT/upstream_default"
init_upstream_repo "$DEFAULT_UPSTREAM"

(
  cd "$DEFAULT_WORKDIR"
  assert_pass "default_dir_names_only" "Verified 1 patch filename(s) cleanly." --names-only
  assert_pass "default_dir_full_apply" "Verified and applied 1 patch(es) cleanly." "$DEFAULT_UPSTREAM"
)

# 6. Invalid four-digit prefixes
for bad_name in "001-short.patch" "abcd-nonnumeric.patch" "0001nodash.patch" "00001-too-long.patch"; do
  BAD_DIR="$TMP_ROOT/patches_bad_${bad_name}"
  mkdir -p "$BAD_DIR"
  cp "$VALID_PATCHES_DIR/0001-add-line3.patch" "$BAD_DIR/$bad_name"
  assert_fail "invalid_name_names_only_${bad_name}" 1 "Invalid patch filename '${bad_name}'" \
    --names-only "$BAD_DIR"

  BAD_UPSTREAM="$TMP_ROOT/upstream_bad_${bad_name}"
  init_upstream_repo "$BAD_UPSTREAM"
  assert_fail "invalid_name_full_${bad_name}" 1 "Invalid patch filename '${bad_name}'" \
    "$BAD_UPSTREAM" "$BAD_DIR"
done

# 7. Duplicate four-digit prefixes (must fail before applying any patch)
DUP_DIR="$TMP_ROOT/patches_dup"
mkdir -p "$DUP_DIR"
cp "$VALID_PATCHES_DIR/0001-add-line3.patch" "$DUP_DIR/0001-first.patch"
cp "$VALID_PATCHES_DIR/0002-update-line2.patch" "$DUP_DIR/0001-second.patch"

assert_fail "duplicate_prefix_names_only" 1 "Duplicate patch prefix '0001'" \
  --names-only "$DUP_DIR"

DUP_UPSTREAM="$TMP_ROOT/upstream_dup"
init_upstream_repo "$DUP_UPSTREAM"
assert_fail "duplicate_prefix_full" 1 "Duplicate patch prefix '0001'" \
  "$DUP_UPSTREAM" "$DUP_DIR"

if ! git -C "$DUP_UPSTREAM" diff --quiet; then
  echo "FAIL [duplicate_prefix_no_partial_apply]: upstream repo was modified despite Pass 1 failure"
  exit 1
fi
echo "PASS [duplicate_prefix_no_partial_apply]"

# 8. Failing git apply --check (conflicting patch)
CONFLICT_DIR="$TMP_ROOT/patches_conflict"
mkdir -p "$CONFLICT_DIR"
cp "$VALID_PATCHES_DIR/0002-update-line2.patch" "$CONFLICT_DIR/0001-conflict.patch"

CONFLICT_UPSTREAM="$TMP_ROOT/upstream_conflict"
init_upstream_repo "$CONFLICT_UPSTREAM"
assert_fail "git_apply_check_failure" 1 "Patch failed to apply cleanly: 0001-conflict.patch" \
  "$CONFLICT_UPSTREAM" "$CONFLICT_DIR"

# 9. GitHub Actions error annotation formatting
GHA_LOG="$TMP_ROOT/gha_error.log"
set +e
GITHUB_ACTIONS=true bash "$VERIFY_SCRIPT" --names-only "$DUP_DIR" >"$GHA_LOG" 2>&1
GHA_RC=$?
set -e
if [ "$GHA_RC" -ne 1 ] || ! grep -Fq -- "::error::Duplicate patch prefix '0001'" "$GHA_LOG"; then
  echo "FAIL [github_actions_error_format]: expected exit=1 and ::error:: annotation (got exit=${GHA_RC})"
  cat "$GHA_LOG"
  exit 1
fi
echo "PASS [github_actions_error_format]"

echo "ALL verify-patches VERIFICATION CHECKS PASSED"
