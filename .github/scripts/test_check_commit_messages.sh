#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CHECK_SCRIPT="$SCRIPT_DIR/check_commit_messages.sh"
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
  printf '%s\n' "$content" > "$repo_dir/$file_name"
  git -C "$repo_dir" add "$file_name"
  git -C "$repo_dir" commit --no-verify -q -m "$message"
  git -C "$repo_dir" rev-parse HEAD
}

make_commit_as() {
  local repo_dir="$1"
  local author_name="$2"
  local author_email="$3"
  local file_name="$4"
  local content="$5"
  local message="$6"
  printf '%s\n' "$content" > "$repo_dir/$file_name"
  git -C "$repo_dir" add "$file_name"
  GIT_AUTHOR_NAME="$author_name" \
    GIT_AUTHOR_EMAIL="$author_email" \
    GIT_COMMITTER_NAME="$author_name" \
    GIT_COMMITTER_EMAIL="$author_email" \
    git -C "$repo_dir" commit --no-verify -q -m "$message"
  git -C "$repo_dir" rev-parse HEAD
}

run_check() {
  local repo_dir="$1"
  shift
  (
    cd "$repo_dir"
    env -i \
      PATH="$PATH" \
      HOME="$HOME" \
      "$@" \
      bash "$CHECK_SCRIPT"
  )
}

# Case 1: pull_request open with an invalid commit and a synthetic merge commit at HEAD must fail
REPO1="$TMP_ROOT/repo_pr_open_invalid"
init_repo "$REPO1"
BASE1="$(make_commit "$REPO1" "README.md" "base" "chore: initial commit")"
git -C "$REPO1" checkout -q -b feature/bad-pr
BAD1="$(make_commit "$REPO1" "app.txt" "bad" "Update app without conventional prefix")"
git -C "$REPO1" checkout -q main
git -C "$REPO1" merge --no-ff --no-verify -q feature/bad-pr -m "Merge $BAD1 into $BASE1"
MERGE1="$(git -C "$REPO1" rev-parse HEAD)"

set +e
run_check "$REPO1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$BASE1" \
  PR_HEAD_SHA="$BAD1" \
  BEFORE_SHA="" \
  AFTER_SHA="$MERGE1" \
  >"$TMP_ROOT/c1.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "Commit message rejected" "$TMP_ROOT/c1.log"; then
  echo "FAIL [pr_open_invalid]: expected non-zero exit with commit-msg rejection"
  cat "$TMP_ROOT/c1.log"
  exit 1
fi
echo "PASS [pr_open_invalid]: rejected invalid PR commit despite synthetic merge commit at HEAD (exit=$RC)"

# Case 2: pull_request synchronize with an earlier invalid commit followed by a valid fixup commit must fail
REPO2="$TMP_ROOT/repo_pr_sync_earlier_invalid"
init_repo "$REPO2"
BASE2="$(make_commit "$REPO2" "README.md" "base" "chore: initial commit")"
git -C "$REPO2" checkout -q -b feature/sync-bad
BAD2="$(make_commit "$REPO2" "first.txt" "first" "Broken commit message.")"
FIXUP2="$(make_commit "$REPO2" "second.txt" "second" "fix(ci): add valid follow-up commit")"

set +e
run_check "$REPO2" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$BASE2" \
  PR_HEAD_SHA="$FIXUP2" \
  BEFORE_SHA="$BAD2" \
  AFTER_SHA="$FIXUP2" \
  >"$TMP_ROOT/c2.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "$BAD2" "$TMP_ROOT/c2.log" || ! grep -q "Commit message rejected" "$TMP_ROOT/c2.log"; then
  echo "FAIL [pr_sync_earlier_invalid]: expected non-zero exit catching earlier invalid commit $BAD2"
  cat "$TMP_ROOT/c2.log"
  exit 1
fi
echo "PASS [pr_sync_earlier_invalid]: caught earlier invalid commit on PR synchronize (exit=$RC)"

# Case 3: pull_request with multiple valid commits and synthetic merge commit at HEAD must pass
REPO3="$TMP_ROOT/repo_pr_valid_multi"
init_repo "$REPO3"
BASE3="$(make_commit "$REPO3" "README.md" "base" "chore: initial commit")"
git -C "$REPO3" checkout -q -b feature/valid-multi
C3_1="$(make_commit "$REPO3" "a.txt" "a" "feat(ci): add commit check script")"
C3_2="$(make_commit "$REPO3" "b.txt" "b" "test(ci): cover commit check script")"
C3_3="$(make_commit "$REPO3" "c.txt" "c" "docs: document local commit check")"
git -C "$REPO3" checkout -q main
git -C "$REPO3" merge --no-ff --no-verify -q feature/valid-multi -m "Merge $C3_3 into $BASE3"
MERGE3="$(git -C "$REPO3" rev-parse HEAD)"

run_check "$REPO3" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$BASE3" \
  PR_HEAD_SHA="$C3_3" \
  BEFORE_SHA="" \
  AFTER_SHA="$MERGE3" \
  >"$TMP_ROOT/c3.log" 2>&1
if ! grep -q "$C3_1" "$TMP_ROOT/c3.log" || ! grep -q "$C3_2" "$TMP_ROOT/c3.log" || ! grep -q "$C3_3" "$TMP_ROOT/c3.log"; then
  echo "FAIL [pr_valid_multi]: expected all three PR commits to be checked"
  cat "$TMP_ROOT/c3.log"
  exit 1
fi
if grep -q "$BASE3" "$TMP_ROOT/c3.log"; then
  echo "FAIL [pr_valid_multi]: base commit $BASE3 should not be checked"
  cat "$TMP_ROOT/c3.log"
  exit 1
fi
echo "PASS [pr_valid_multi]: validated all commits in multi-commit PR"

# Case 4a: pull_request with empty PR_BASE_SHA must fail closed
set +e
run_check "$REPO3" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="" \
  PR_HEAD_SHA="$C3_3" \
  >"$TMP_ROOT/c4a.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "PR_BASE_SHA" "$TMP_ROOT/c4a.log"; then
  echo "FAIL [pr_empty_base]: expected non-zero exit mentioning PR_BASE_SHA"
  cat "$TMP_ROOT/c4a.log"
  exit 1
fi
echo "PASS [pr_empty_base]: failed closed on empty PR_BASE_SHA (exit=$RC)"

# Case 4b: pull_request with empty PR_HEAD_SHA must fail closed
set +e
run_check "$REPO3" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$BASE3" \
  PR_HEAD_SHA="" \
  >"$TMP_ROOT/c4b.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "PR_HEAD_SHA" "$TMP_ROOT/c4b.log"; then
  echo "FAIL [pr_empty_head]: expected non-zero exit mentioning PR_HEAD_SHA"
  cat "$TMP_ROOT/c4b.log"
  exit 1
fi
echo "PASS [pr_empty_head]: failed closed on empty PR_HEAD_SHA (exit=$RC)"

# Case 4c: pull_request with all-zero PR_BASE_SHA must fail closed
set +e
run_check "$REPO3" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$ZERO_SHA" \
  PR_HEAD_SHA="$C3_3" \
  >"$TMP_ROOT/c4c.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "PR_BASE_SHA" "$TMP_ROOT/c4c.log"; then
  echo "FAIL [pr_zero_base]: expected non-zero exit mentioning PR_BASE_SHA"
  cat "$TMP_ROOT/c4c.log"
  exit 1
fi
echo "PASS [pr_zero_base]: failed closed on zero PR_BASE_SHA (exit=$RC)"

# Case 4d: pull_request with missing/unresolvable PR_BASE_SHA must fail closed
MISSING_SHA="deadbeefdeadbeefdeadbeefdeadbeefdeadbeef"
set +e
run_check "$REPO3" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$MISSING_SHA" \
  PR_HEAD_SHA="$C3_3" \
  >"$TMP_ROOT/c4d.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "PR_BASE_SHA" "$TMP_ROOT/c4d.log"; then
  echo "FAIL [pr_missing_base]: expected non-zero exit mentioning PR_BASE_SHA"
  cat "$TMP_ROOT/c4d.log"
  exit 1
fi
echo "PASS [pr_missing_base]: failed closed on unresolvable PR_BASE_SHA (exit=$RC)"

# Case 4e: pull_request with missing/unresolvable PR_HEAD_SHA must fail closed
set +e
run_check "$REPO3" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$BASE3" \
  PR_HEAD_SHA="$MISSING_SHA" \
  >"$TMP_ROOT/c4e.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "PR_HEAD_SHA" "$TMP_ROOT/c4e.log"; then
  echo "FAIL [pr_missing_head]: expected non-zero exit mentioning PR_HEAD_SHA"
  cat "$TMP_ROOT/c4e.log"
  exit 1
fi
echo "PASS [pr_missing_head]: failed closed on unresolvable PR_HEAD_SHA (exit=$RC)"

# Case 5a: push event with valid BEFORE_SHA..AFTER_SHA range must pass
REPO5="$TMP_ROOT/repo_push_range"
init_repo "$REPO5"
P_BASE="$(make_commit "$REPO5" "base.txt" "base" "chore: initial commit")"
P_VALID1="$(make_commit "$REPO5" "v1.txt" "v1" "feat(core): add first change")"
P_VALID2="$(make_commit "$REPO5" "v2.txt" "v2" "fix(core): refine first change")"

run_check "$REPO5" \
  EVENT_NAME="push" \
  BEFORE_SHA="$P_BASE" \
  AFTER_SHA="$P_VALID2" \
  >"$TMP_ROOT/c5a.log" 2>&1
if ! grep -q "$P_VALID1" "$TMP_ROOT/c5a.log" || ! grep -q "$P_VALID2" "$TMP_ROOT/c5a.log" || grep -q "$P_BASE" "$TMP_ROOT/c5a.log"; then
  echo "FAIL [push_valid_range]: expected only commits in BEFORE_SHA..AFTER_SHA to be checked"
  cat "$TMP_ROOT/c5a.log"
  exit 1
fi
echo "PASS [push_valid_range]: validated BEFORE_SHA..AFTER_SHA range on push"

# Case 5b: push event with an invalid commit inside BEFORE_SHA..AFTER_SHA must fail
P_BAD="$(make_commit "$REPO5" "bad.txt" "bad" "Invalid push commit message")"
P_AFTER_BAD="$(make_commit "$REPO5" "ok.txt" "ok" "chore: valid commit after bad one")"

set +e
run_check "$REPO5" \
  EVENT_NAME="push" \
  BEFORE_SHA="$P_VALID2" \
  AFTER_SHA="$P_AFTER_BAD" \
  >"$TMP_ROOT/c5b.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "$P_BAD" "$TMP_ROOT/c5b.log" || ! grep -q "Commit message rejected" "$TMP_ROOT/c5b.log"; then
  echo "FAIL [push_invalid_range]: expected non-zero exit catching invalid commit $P_BAD"
  cat "$TMP_ROOT/c5b.log"
  exit 1
fi
echo "PASS [push_invalid_range]: rejected invalid commit in push range (exit=$RC)"

# Case 6a: initial branch push (all-zero BEFORE_SHA) with valid AFTER_SHA must pass
run_check "$REPO5" \
  EVENT_NAME="push" \
  BEFORE_SHA="$ZERO_SHA" \
  AFTER_SHA="$P_VALID1" \
  >"$TMP_ROOT/c6a.log" 2>&1
if ! grep -q "$P_VALID1" "$TMP_ROOT/c6a.log" || grep -q "$P_BASE" "$TMP_ROOT/c6a.log"; then
  echo "FAIL [push_initial_valid]: expected fallback to check only AFTER_SHA ($P_VALID1)"
  cat "$TMP_ROOT/c6a.log"
  exit 1
fi
echo "PASS [push_initial_valid]: fell back to AFTER_SHA on initial branch push"

# Case 6b: initial branch push (all-zero BEFORE_SHA) with invalid AFTER_SHA must fail
set +e
run_check "$REPO5" \
  EVENT_NAME="push" \
  BEFORE_SHA="$ZERO_SHA" \
  AFTER_SHA="$P_BAD" \
  >"$TMP_ROOT/c6b.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "Commit message rejected" "$TMP_ROOT/c6b.log"; then
  echo "FAIL [push_initial_invalid]: expected non-zero exit for invalid AFTER_SHA on initial branch push"
  cat "$TMP_ROOT/c6b.log"
  exit 1
fi
echo "PASS [push_initial_invalid]: rejected invalid AFTER_SHA on initial branch push (exit=$RC)"

# Case 7a: pull_request with Dependabot body containing Markdown table rows and URLs over 100 chars must pass
REPO7="$TMP_ROOT/repo_body_url_exemption"
init_repo "$REPO7"
B7_BASE="$(make_commit "$REPO7" "README.md" "base" "chore: initial commit")"
git -C "$REPO7" checkout -q -b dependabot/github-actions
DEPENDABOT_MSG="$(cat <<'EOF'
chore(deps): bump the github-actions group with 2 updates

Bumps the github-actions group with 2 updates: actions/checkout and gradle/actions.

Updates `actions/checkout` from 6.0.0 to 7.0.1
- [Release notes](https://github.com/actions/checkout/releases/tag/v7.0.1)
- [Commits](https://github.com/actions/checkout/compare/v6.0.0...v7.0.1)

| Package | From | To | Compare |
| --- | --- | --- | --- |
| actions/checkout | 6.0.0 | 7.0.1 | https://github.com/actions/checkout/compare/11bd71901bbe5b1630ceea73d27597364c9af683...3d3c42e5aac5ba805825da76410c181273ba90b1 |
| gradle/actions | 6.4.0 | 6.5.0 | http://example.com/gradle/actions/compare/0000000000000000000000000000000000000000...e8fca55a592a1b6a1217db26eec54c8faaf5aceb |
EOF
)"
B7_URL_OK="$(make_commit "$REPO7" "ci.yml" "updated" "$DEPENDABOT_MSG")"

run_check "$REPO7" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$B7_BASE" \
  PR_HEAD_SHA="$B7_URL_OK" \
  >"$TMP_ROOT/c7a.log" 2>&1
if ! grep -q "$B7_URL_OK" "$TMP_ROOT/c7a.log"; then
  echo "FAIL [body_url_exempt]: expected Dependabot commit with long URL lines to be checked and pass"
  cat "$TMP_ROOT/c7a.log"
  exit 1
fi
echo "PASS [body_url_exempt]: allowed Dependabot body lines over 100 chars containing URLs"

# Case 7b: pull_request with a plain prose body line over 100 chars and no URL must still fail
PROSE_TOO_LONG_MSG="$(cat <<'EOF'
docs: explain long prose body rejection

This plain prose body line intentionally exceeds one hundred characters without containing any link or address so the hook rejects it.
EOF
)"
B7_PROSE_BAD="$(make_commit "$REPO7" "notes.txt" "long prose" "$PROSE_TOO_LONG_MSG")"

set +e
run_check "$REPO7" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$B7_URL_OK" \
  PR_HEAD_SHA="$B7_PROSE_BAD" \
  >"$TMP_ROOT/c7b.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "$B7_PROSE_BAD" "$TMP_ROOT/c7b.log" || ! grep -q "Commit message rejected" "$TMP_ROOT/c7b.log" || ! grep -q "must be 100 characters or fewer" "$TMP_ROOT/c7b.log"; then
  echo "FAIL [body_prose_too_long]: expected non-zero exit rejecting plain prose body line over 100 chars"
  cat "$TMP_ROOT/c7b.log"
  exit 1
fi
echo "PASS [body_prose_too_long]: rejected plain prose body line over 100 chars without URL (exit=$RC)"

# Case 8a: pull_request with verified dependabot[bot] 71-char bump subject (PR #154 exact subject) must pass
DEPENDABOT_NAME="dependabot[bot]"
DEPENDABOT_EMAIL="49699333+dependabot[bot]@users.noreply.github.com"
PR154_SUBJECT="build(deps): bump the gradle-minor-and-patch group across 1 directory with 3 updates"

REPO8="$TMP_ROOT/repo_dependabot_long_subject"
init_repo "$REPO8"
B8_BASE="$(make_commit "$REPO8" "README.md" "base" "chore: initial commit")"
git -C "$REPO8" checkout -q -b dependabot/gradle/gradle-minor-and-patch
B8_BOT_OK="$(make_commit_as "$REPO8" "$DEPENDABOT_NAME" "$DEPENDABOT_EMAIL" "libs.versions.toml" "v2" "$PR154_SUBJECT")"

run_check "$REPO8" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$B8_BASE" \
  PR_HEAD_SHA="$B8_BOT_OK" \
  >"$TMP_ROOT/c8a.log" 2>&1
if ! grep -q "$B8_BOT_OK" "$TMP_ROOT/c8a.log"; then
  echo "FAIL [dependabot_long_bump_ok]: expected verified dependabot[bot] 71-char bump subject to pass"
  cat "$TMP_ROOT/c8a.log"
  exit 1
fi
echo "PASS [dependabot_long_bump_ok]: allowed verified dependabot[bot] 71-char bump subject"

# Case 8b: pull_request with dependabot[bot] commit using an invalid Conventional Commits prefix must still fail
B8_BOT_BAD_PREFIX="$(make_commit_as "$REPO8" "$DEPENDABOT_NAME" "$DEPENDABOT_EMAIL" "invalid.txt" "bad" "deps: bump the gradle-minor-and-patch group across 1 directory with 3 updates")"

set +e
run_check "$REPO8" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$B8_BOT_OK" \
  PR_HEAD_SHA="$B8_BOT_BAD_PREFIX" \
  >"$TMP_ROOT/c8b.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "$B8_BOT_BAD_PREFIX" "$TMP_ROOT/c8b.log" || ! grep -q "Commit message rejected" "$TMP_ROOT/c8b.log" || ! grep -q "Invalid Conventional Commits prefix" "$TMP_ROOT/c8b.log"; then
  echo "FAIL [dependabot_invalid_prefix]: expected non-zero exit rejecting dependabot[bot] commit with invalid prefix"
  cat "$TMP_ROOT/c8b.log"
  exit 1
fi
echo "PASS [dependabot_invalid_prefix]: rejected dependabot[bot] commit with invalid prefix (exit=$RC)"

# Case 8c: pull_request with a human 71-char bump subject pushed on a Dependabot branch must still fail
git -C "$REPO8" checkout -q "$B8_BOT_OK"
git -C "$REPO8" checkout -q -b dependabot/human-followup
B8_HUMAN_LONG="$(make_commit "$REPO8" "human.txt" "human" "$PR154_SUBJECT")"

set +e
run_check "$REPO8" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$B8_BASE" \
  PR_HEAD_SHA="$B8_HUMAN_LONG" \
  >"$TMP_ROOT/c8c.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "$B8_HUMAN_LONG" "$TMP_ROOT/c8c.log" || ! grep -q "Commit message rejected" "$TMP_ROOT/c8c.log" || ! grep -q "must be 70 characters or fewer" "$TMP_ROOT/c8c.log"; then
  echo "FAIL [human_long_subject]: expected non-zero exit rejecting human 71-char bump subject"
  cat "$TMP_ROOT/c8c.log"
  exit 1
fi
echo "PASS [human_long_subject]: rejected human 71-char bump subject on Dependabot branch (exit=$RC)"

# Case 8d: pull_request with dependabot[bot] commit over 70 chars not starting with 'bump ' must still fail
git -C "$REPO8" checkout -q "$B8_BASE"
git -C "$REPO8" checkout -q -b dependabot/non-bump
B8_BOT_NON_BUMP="$(make_commit_as "$REPO8" "$DEPENDABOT_NAME" "$DEPENDABOT_EMAIL" "nonbump.txt" "x" "build(deps): update the gradle-minor-and-patch group across 1 directory with 3 updates")"

set +e
run_check "$REPO8" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$B8_BASE" \
  PR_HEAD_SHA="$B8_BOT_NON_BUMP" \
  >"$TMP_ROOT/c8d.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "$B8_BOT_NON_BUMP" "$TMP_ROOT/c8d.log" || ! grep -q "must be 70 characters or fewer" "$TMP_ROOT/c8d.log"; then
  echo "FAIL [dependabot_long_non_bump]: expected non-zero exit rejecting dependabot[bot] non-bump subject over 70 chars"
  cat "$TMP_ROOT/c8d.log"
  exit 1
fi
echo "PASS [dependabot_long_non_bump]: rejected dependabot[bot] non-bump subject over 70 chars (exit=$RC)"

# Case 8e: pull_request with dependabot[bot] long bump subject and non-URL body line over 100 chars must still fail
BOT_LONG_BODY_MSG="$(cat <<'EOF'
build(deps): bump the gradle-minor-and-patch group across 1 directory with 3 updates

This plain prose body line intentionally exceeds one hundred characters without containing any link or address so the hook rejects it.
EOF
)"
B8_BOT_BAD_BODY="$(make_commit_as "$REPO8" "$DEPENDABOT_NAME" "$DEPENDABOT_EMAIL" "body.txt" "y" "$BOT_LONG_BODY_MSG")"

set +e
run_check "$REPO8" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$B8_BOT_NON_BUMP" \
  PR_HEAD_SHA="$B8_BOT_BAD_BODY" \
  >"$TMP_ROOT/c8e.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "$B8_BOT_BAD_BODY" "$TMP_ROOT/c8e.log" || ! grep -q "must be 100 characters or fewer" "$TMP_ROOT/c8e.log"; then
  echo "FAIL [dependabot_long_body]: expected non-zero exit rejecting dependabot[bot] non-URL body line over 100 chars"
  cat "$TMP_ROOT/c8e.log"
  exit 1
fi
echo "PASS [dependabot_long_body]: rejected dependabot[bot] non-URL body line over 100 chars (exit=$RC)"

# Case 8f: human 71-char bump subject must still fail even if ALLOW_DEPENDABOT_LONG_SUBJECT=1 is set externally
set +e
run_check "$REPO8" \
  ALLOW_DEPENDABOT_LONG_SUBJECT="1" \
  EVENT_NAME="pull_request" \
  PR_BASE_SHA="$B8_BOT_OK" \
  PR_HEAD_SHA="$B8_HUMAN_LONG" \
  >"$TMP_ROOT/c8f.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "$B8_HUMAN_LONG" "$TMP_ROOT/c8f.log" || ! grep -q "must be 70 characters or fewer" "$TMP_ROOT/c8f.log"; then
  echo "FAIL [human_env_leak]: expected non-zero exit for human commit even with leaked ALLOW_DEPENDABOT_LONG_SUBJECT=1"
  cat "$TMP_ROOT/c8f.log"
  exit 1
fi
echo "PASS [human_env_leak]: ignored leaked ALLOW_DEPENDABOT_LONG_SUBJECT=1 for human commit (exit=$RC)"

echo "ALL check_commit_messages VERIFICATION CHECKS PASSED"
