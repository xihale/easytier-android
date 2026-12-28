#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DETECT_SCRIPT="$SCRIPT_DIR/detect_code_changes.sh"
ZERO_SHA="0000000000000000000000000000000000000000"

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

init_repo() {
  local repo_dir="$1"
  mkdir -p "$repo_dir"
  git -C "$repo_dir" init -q -b main
  git -C "$repo_dir" config user.name "Test User"
  git -C "$repo_dir" config user.email "test@example.com"
  git -C "$repo_dir" config commit.gpgsign false
}

make_commit() {
  local repo_dir="$1"
  local file_name="$2"
  local content="$3"
  local message="$4"
  mkdir -p "$repo_dir/$(dirname "$file_name")"
  printf '%s\n' "$content" > "$repo_dir/$file_name"
  git -C "$repo_dir" add "$file_name"
  git -C "$repo_dir" commit --no-verify -q -m "$message"
  git -C "$repo_dir" rev-parse HEAD
}

assert_code_changed() {
  local case_name="$1"
  local expected="$2"
  local repo_dir="$3"
  shift 3

  local out_file="$TMP_ROOT/${case_name}.out"
  local log_file="$TMP_ROOT/${case_name}.log"
  : > "$out_file"

  (
    cd "$repo_dir"
    env -i \
      PATH="$PATH" \
      HOME="$HOME" \
      GITHUB_OUTPUT="$out_file" \
      "$@" \
      bash "$DETECT_SCRIPT"
  ) >"$log_file" 2>&1

  local actual
  actual="$(awk -F= '$1 == "code_changed" { print $2 }' "$out_file" | tail -n 1)"
  if [ "$actual" != "$expected" ]; then
    echo "FAIL [${case_name}]: expected code_changed=${expected}, got '${actual}'"
    echo "--- GITHUB_OUTPUT ---"
    cat "$out_file"
    echo "--- LOG ---"
    cat "$log_file"
    exit 1
  fi
  echo "PASS [${case_name}]: code_changed=${actual}"
}

# Case 1: Docs-only PR touching markdown, nested markdown, docs/**, and top-level LICENSE*
REPO1="$TMP_ROOT/repo_docs_only"
init_repo "$REPO1"
BASE1="$(make_commit "$REPO1" "app/Main.kt" "fun main() {}" "chore: initial commit")"
git -C "$REPO1" checkout -q -b docs/update
make_commit "$REPO1" "README.md" "hello" "docs: update readme" >/dev/null
make_commit "$REPO1" "sub/dir/notes.md" "notes" "docs: add nested markdown" >/dev/null
make_commit "$REPO1" "docs/images/diagram.png" "png" "docs: add diagram" >/dev/null
make_commit "$REPO1" "docs/my guide.txt" "guide" "docs: add file with space" >/dev/null
HEAD1="$(make_commit "$REPO1" "LICENSE-APACHE" "apache" "docs: add license file")"

assert_code_changed "pr_docs_only" "false" "$REPO1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$BASE1" \
  PR_HEAD_SHA="$HEAD1"

# Case 2: Docs-only PR when main advances with a code commit (three-dot diff must ignore main's changes)
git -C "$REPO1" checkout -q main
MAIN_CODE="$(make_commit "$REPO1" "app/Other.kt" "class Other" "feat(core): add other")"

assert_code_changed "pr_docs_only_main_advanced" "false" "$REPO1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$MAIN_CODE" \
  PR_HEAD_SHA="$HEAD1"

# Case 3: Code PR touching Kotlin source
git -C "$REPO1" checkout -q -b feat/code "$MAIN_CODE"
CODE_HEAD="$(make_commit "$REPO1" "app/src/App.kt" "class App" "feat(app): add app")"

assert_code_changed "pr_code_only" "true" "$REPO1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$MAIN_CODE" \
  PR_HEAD_SHA="$CODE_HEAD"

# Case 4: Mixed PR touching both markdown and code
git -C "$REPO1" checkout -q -b feat/mixed "$MAIN_CODE"
make_commit "$REPO1" "README.md" "updated" "docs: update readme" >/dev/null
MIXED_HEAD="$(make_commit "$REPO1" "app/my file.kt" "class MyFile" "feat(app): add file with space")"

assert_code_changed "pr_mixed_docs_and_code" "true" "$REPO1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$MAIN_CODE" \
  PR_HEAD_SHA="$MIXED_HEAD"

# Case 5: Non-matching lookalike paths (nested LICENSE, docs_extra/, .mdx) must trigger code_changed=true
git -C "$REPO1" checkout -q -b feat/nested-license "$MAIN_CODE"
NESTED_LIC="$(make_commit "$REPO1" "app/LICENSE" "lic" "chore: add nested license")"
assert_code_changed "pr_nested_license" "true" "$REPO1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$MAIN_CODE" \
  PR_HEAD_SHA="$NESTED_LIC"

git -C "$REPO1" checkout -q -b feat/license-dir "$MAIN_CODE"
LIC_DIR="$(make_commit "$REPO1" "LICENSE/file.txt" "lic" "chore: add file under LICENSE dir")"
assert_code_changed "pr_license_dir" "true" "$REPO1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$MAIN_CODE" \
  PR_HEAD_SHA="$LIC_DIR"

git -C "$REPO1" checkout -q -b feat/docs-extra "$MAIN_CODE"
DOCS_EXTRA="$(make_commit "$REPO1" "docs_extra/file.txt" "extra" "chore: add docs_extra")"
assert_code_changed "pr_docs_extra" "true" "$REPO1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$MAIN_CODE" \
  PR_HEAD_SHA="$DOCS_EXTRA"

# Case 6: Renaming a code file into docs/ must trigger code_changed=true (--no-renames)
git -C "$REPO1" checkout -q -b feat/rename-to-docs "$MAIN_CODE"
mkdir -p "$REPO1/docs"
git -C "$REPO1" mv app/Other.kt docs/Other.md
git -C "$REPO1" commit --no-verify -q -m "refactor: move file to docs"
RENAME_HEAD="$(git -C "$REPO1" rev-parse HEAD)"

assert_code_changed "pr_rename_code_to_docs" "true" "$REPO1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$MAIN_CODE" \
  PR_HEAD_SHA="$RENAME_HEAD"

# Case 7: Push events (docs-only vs code)
REPO7="$TMP_ROOT/repo_push"
init_repo "$REPO7"
P0="$(make_commit "$REPO7" "app/Main.kt" "fun main() {}" "chore: init")"
P1="$(make_commit "$REPO7" "docs/guide.md" "guide" "docs: add guide")"
P2="$(make_commit "$REPO7" "LICENSE" "mit" "docs: add license")"
P3="$(make_commit "$REPO7" ".github/workflows/ci.yml" "name: CI" "ci: update workflow")"

assert_code_changed "push_docs_only" "false" "$REPO7" \
  EVENT_NAME="push" \
  BEFORE_SHA="$P0" \
  AFTER_SHA="$P2"

assert_code_changed "push_with_code" "true" "$REPO7" \
  EVENT_NAME="push" \
  BEFORE_SHA="$P0" \
  AFTER_SHA="$P3"

# Case 8: Empty commit diff -> code_changed=false
git -C "$REPO7" commit --allow-empty --no-verify -q -m "chore: empty commit"
P_EMPTY="$(git -C "$REPO7" rev-parse HEAD)"

assert_code_changed "push_empty_diff" "false" "$REPO7" \
  EVENT_NAME="push" \
  BEFORE_SHA="$P3" \
  AFTER_SHA="$P_EMPTY"

# Case 9: Fail-safe defaults (missing, zero, unreachable, force push, unknown event)
MISSING_SHA="deadbeefdeadbeefdeadbeefdeadbeefdeadbeef"

assert_code_changed "push_zero_before" "true" "$REPO7" \
  EVENT_NAME="push" \
  BEFORE_SHA="$ZERO_SHA" \
  AFTER_SHA="$P1"

assert_code_changed "push_empty_before" "true" "$REPO7" \
  EVENT_NAME="push" \
  BEFORE_SHA="" \
  AFTER_SHA="$P1"

assert_code_changed "push_unreachable_before" "true" "$REPO7" \
  EVENT_NAME="push" \
  BEFORE_SHA="$MISSING_SHA" \
  AFTER_SHA="$P1"

# Force push: BEFORE_SHA is on a diverged branch, not an ancestor of AFTER_SHA
git -C "$REPO7" checkout -q -b diverged "$P0"
P_DIVERGED="$(make_commit "$REPO7" "README.md" "diverged" "docs: diverged commit")"

assert_code_changed "push_force_non_ancestor" "true" "$REPO7" \
  EVENT_NAME="push" \
  BEFORE_SHA="$P_DIVERGED" \
  AFTER_SHA="$P1"

assert_code_changed "pr_zero_base" "true" "$REPO7" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$ZERO_SHA" \
  PR_HEAD_SHA="$P1"

assert_code_changed "pr_unreachable_base" "true" "$REPO7" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$MISSING_SHA" \
  PR_HEAD_SHA="$P1"

assert_code_changed "pr_empty_head" "true" "$REPO7" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$P0" \
  PR_HEAD_SHA=""

assert_code_changed "unknown_event_workflow_dispatch" "true" "$REPO7" \
  EVENT_NAME="workflow_dispatch"

echo "ALL detect_code_changes VERIFICATION CHECKS PASSED"
