#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
UPDATE_SCRIPT="$SCRIPT_DIR/update_jni_lockfile_pr.sh"
COMMIT_MSG_HOOK="$REPO_ROOT/.githooks/commit-msg"

# Isolate tests from runner environment when executed inside GitHub Actions CI.
unset GITHUB_ACTIONS GH_TOKEN GITHUB_STEP_SUMMARY

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

FAKE_BIN="$TMP_ROOT/bin"
mkdir -p "$FAKE_BIN"

cat > "$FAKE_BIN/gh" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

if [ "${1:-}" != "pr" ]; then
  echo "unexpected gh subcommand: $*" >&2
  exit 1
fi
shift

subcmd="${1:-}"
shift

case "$subcmd" in
  list)
    if [ -n "${FAKE_GH_EXISTING_PR:-}" ]; then
      printf '%s\n' "$FAKE_GH_EXISTING_PR"
    fi
    exit 0
    ;;
  create)
    printf '%s\n' "$subcmd $*" >> "$FAKE_GH_CALL_LOG"
    if [ "${FAKE_GH_CREATE_EXIT:-0}" -ne 0 ]; then
      echo "pull request create failed: GraphQL: GitHub Actions is not permitted to create or approve pull requests (createPullRequest)" >&2
      exit "${FAKE_GH_CREATE_EXIT}"
    fi
    exit 0
    ;;
  edit)
    printf '%s\n' "$subcmd $*" >> "$FAKE_GH_CALL_LOG"
    if [ "${FAKE_GH_EDIT_EXIT:-0}" -ne 0 ]; then
      echo "pull request edit failed: simulated API error" >&2
      exit "${FAKE_GH_EDIT_EXIT}"
    fi
    exit 0
    ;;
  *)
    echo "unexpected gh pr subcommand: $subcmd $*" >&2
    exit 1
    ;;
esac
EOF
chmod +x "$FAKE_BIN/gh"

OLD_PATCHES_SHA="1111111111111111111111111111111111111111111111111111111111111111"
NEW_PATCHES_SHA="fd4efc4d7479e1136ddf2030673941f294ecb8c31e1d7c16522421ebc1663283"
OLD_SO_SHA="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
NEW_SO_SHA="bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
NEW_TAG="jni-20261228-164e2db-fd4efc4d"

setup_repo() {
  local case_dir="$1"
  local remote_dir="$case_dir/remote.git"
  local work_dir="$case_dir/work"
  mkdir -p "$case_dir"
  git init --bare -b main "$remote_dir" >/dev/null 2>&1
  git init -b main "$work_dir" >/dev/null 2>&1
  git -C "$work_dir" remote add origin "$remote_dir"
  mkdir -p "$work_dir/.github/actions/fetch-jni"
  cat > "$work_dir/.github/actions/fetch-jni/jni-lock.json" <<JSON
{
  "repo": "xihale/easytier-android",
  "tag": "jni-20261227-164e2db-11111111",
  "patches_sha256": "${OLD_PATCHES_SHA}",
  "assets": {
    "arm64-v8a": {
      "name": "libeasytier_android_jni-arm64-v8a.so",
      "sha256": "${OLD_SO_SHA}"
    }
  }
}
JSON
  git -C "$work_dir" add .github/actions/fetch-jni/jni-lock.json
  git -C "$work_dir" \
    -c user.name="Test User" \
    -c user.email="test@example.com" \
    commit -m "ci(jni): seed initial lockfile" >/dev/null 2>&1
  git -C "$work_dir" push -u origin main >/dev/null 2>&1
}

NEW_LOCK="$TMP_ROOT/new-jni-lock.json"
cat > "$NEW_LOCK" <<JSON
{
  "repo": "xihale/easytier-android",
  "tag": "${NEW_TAG}",
  "patches_sha256": "${NEW_PATCHES_SHA}",
  "assets": {
    "arm64-v8a": {
      "name": "libeasytier_android_jni-arm64-v8a.so",
      "sha256": "${NEW_SO_SHA}"
    }
  }
}
JSON

# Case 1: Creates new branch, valid Conventional Commit, pushes, and opens new PR
CASE1="$TMP_ROOT/case_create"
setup_repo "$CASE1"
CALL_LOG1="$CASE1/gh_calls.log"
: > "$CALL_LOG1"

(
  cd "$CASE1/work"
  PATH="$FAKE_BIN:$PATH" \
    GENERATED_LOCKFILE="$NEW_LOCK" \
    JNI_TAG="$NEW_TAG" \
    GITHUB_SERVER_URL="https://github.com" \
    GITHUB_REPOSITORY="xihale/easytier-android" \
    GITHUB_RUN_ID="123456" \
    FAKE_GH_CALL_LOG="$CALL_LOG1" \
    bash "$UPDATE_SCRIPT" >"$CASE1/out.log" 2>&1
)

EXPECTED_BRANCH="automation/jni-lock-${NEW_TAG}"
if ! git -C "$CASE1/remote.git" show-ref --verify --quiet "refs/heads/${EXPECTED_BRANCH}"; then
  echo "FAIL [create_pr]: expected branch '${EXPECTED_BRANCH}' to be pushed to origin" >&2
  cat "$CASE1/out.log" >&2
  exit 1
fi

if ! cmp -s "$CASE1/work/.github/actions/fetch-jni/jni-lock.json" "$NEW_LOCK"; then
  echo "FAIL [create_pr]: target lockfile does not match generated lockfile" >&2
  exit 1
fi

COMMIT_MSG_FILE1="$CASE1/commit_msg.txt"
git -C "$CASE1/remote.git" log -1 --format=%B "refs/heads/${EXPECTED_BRANCH}" > "$COMMIT_MSG_FILE1"
if ! sh "$COMMIT_MSG_HOOK" "$COMMIT_MSG_FILE1"; then
  echo "FAIL [create_pr]: generated commit message failed .githooks/commit-msg" >&2
  cat "$COMMIT_MSG_FILE1" >&2
  exit 1
fi

if ! grep -q "^create --base main --head ${EXPECTED_BRANCH} --title ci(jni): update jni-lock.json for ${NEW_TAG} " "$CALL_LOG1"; then
  echo "FAIL [create_pr]: expected gh pr create call with expected branch and title" >&2
  cat "$CALL_LOG1" >&2
  exit 1
fi
echo "PASS [create_pr]: pushed branch, validated Conventional Commit, and opened PR"

# Case 2: Updates existing open PR when gh pr list returns an existing PR number
CASE2="$TMP_ROOT/case_edit"
setup_repo "$CASE2"
CALL_LOG2="$CASE2/gh_calls.log"
: > "$CALL_LOG2"

(
  cd "$CASE2/work"
  PATH="$FAKE_BIN:$PATH" \
    GENERATED_LOCKFILE="$NEW_LOCK" \
    JNI_TAG="$NEW_TAG" \
    FAKE_GH_EXISTING_PR="330" \
    FAKE_GH_CALL_LOG="$CALL_LOG2" \
    bash "$UPDATE_SCRIPT" >"$CASE2/out.log" 2>&1
)

if ! grep -q "^edit 330 --title ci(jni): update jni-lock.json for ${NEW_TAG} " "$CALL_LOG2"; then
  echo "FAIL [edit_pr]: expected gh pr edit 330 call" >&2
  cat "$CALL_LOG2" >&2
  exit 1
fi
if grep -q '^create ' "$CALL_LOG2"; then
  echo "FAIL [edit_pr]: should not call gh pr create when an open PR already exists" >&2
  cat "$CALL_LOG2" >&2
  exit 1
fi
echo "PASS [edit_pr]: updated existing open PR instead of opening duplicate"

# Case 3: No-op when lockfile already matches main
CASE3="$TMP_ROOT/case_noop"
setup_repo "$CASE3"
CALL_LOG3="$CASE3/gh_calls.log"
: > "$CALL_LOG3"
SAME_LOCK="$CASE3/same-jni-lock.json"
cp "$CASE3/work/.github/actions/fetch-jni/jni-lock.json" "$SAME_LOCK"

(
  cd "$CASE3/work"
  PATH="$FAKE_BIN:$PATH" \
    GENERATED_LOCKFILE="$SAME_LOCK" \
    JNI_TAG="jni-20261227-164e2db-11111111" \
    FAKE_GH_CALL_LOG="$CALL_LOG3" \
    bash "$UPDATE_SCRIPT" >"$CASE3/out.log" 2>&1
)

if [ -s "$CALL_LOG3" ]; then
  echo "FAIL [noop]: expected zero gh pr calls when lockfile is already up to date" >&2
  cat "$CALL_LOG3" >&2
  exit 1
fi
if git -C "$CASE3/remote.git" show-ref --verify --quiet "refs/heads/automation/jni-lock-jni-20261227-164e2db-11111111"; then
  echo "FAIL [noop]: expected no branch push when lockfile is unchanged" >&2
  exit 1
fi
echo "PASS [noop]: skipped push and PR creation when lockfile was already up to date"

# Case 4: Fails closed on mismatched JNI_TAG
CASE4="$TMP_ROOT/case_tag_mismatch"
setup_repo "$CASE4"
CALL_LOG4="$CASE4/gh_calls.log"
: > "$CALL_LOG4"

set +e
(
  cd "$CASE4/work"
  PATH="$FAKE_BIN:$PATH" \
    GENERATED_LOCKFILE="$NEW_LOCK" \
    JNI_TAG="jni-different-tag" \
    FAKE_GH_CALL_LOG="$CALL_LOG4" \
    bash "$UPDATE_SCRIPT" >"$CASE4/out.log" 2>&1
)
EXIT_CODE=$?
set -e

if [ "$EXIT_CODE" -eq 0 ] || [ -s "$CALL_LOG4" ]; then
  echo "FAIL [tag_mismatch]: expected non-zero exit and no gh calls" >&2
  cat "$CASE4/out.log" >&2
  exit 1
fi
echo "PASS [tag_mismatch]: rejected mismatched JNI_TAG (exit=$EXIT_CODE)"

# Case 5: Long custom tag still produces a commit message accepted by .githooks/commit-msg
CASE5="$TMP_ROOT/case_long_tag"
setup_repo "$CASE5"
CALL_LOG5="$CASE5/gh_calls.log"
: > "$CALL_LOG5"

LONG_TAG="jni-20261228-very-long-custom-release-version-identifier-1234567890."
LONG_LOCK="$TMP_ROOT/long-jni-lock.json"
cat > "$LONG_LOCK" <<JSON
{
  "repo": "xihale/easytier-android",
  "tag": "${LONG_TAG}",
  "patches_sha256": "${NEW_PATCHES_SHA}",
  "assets": {
    "arm64-v8a": {
      "name": "libeasytier_android_jni-arm64-v8a.so",
      "sha256": "${NEW_SO_SHA}"
    }
  }
}
JSON

(
  cd "$CASE5/work"
  PATH="$FAKE_BIN:$PATH" \
    GENERATED_LOCKFILE="$LONG_LOCK" \
    JNI_TAG="$LONG_TAG" \
    FAKE_GH_CALL_LOG="$CALL_LOG5" \
    bash "$UPDATE_SCRIPT" >"$CASE5/out.log" 2>&1
)

COMMIT_MSG_FILE5="$CASE5/commit_msg.txt"
git -C "$CASE5/remote.git" log -1 --format=%B "refs/heads/automation/jni-lock-${LONG_TAG%.}" > "$COMMIT_MSG_FILE5"
if ! sh "$COMMIT_MSG_HOOK" "$COMMIT_MSG_FILE5"; then
  echo "FAIL [long_tag]: commit message for long tag failed .githooks/commit-msg" >&2
  cat "$COMMIT_MSG_FILE5" >&2
  exit 1
fi
echo "PASS [long_tag]: clamped long tag subject to satisfy Conventional Commits hook"

# Case 6: Matching UPSTREAM_FULL_SHA omits override warning from PR body
CASE6="$TMP_ROOT/case_matching_upstream_ref"
setup_repo "$CASE6"
CALL_LOG6="$CASE6/gh_calls.log"
: > "$CALL_LOG6"
PINNED_SHA="164e2db6aecd13117d840821d5b889b51cb7c463"
mkdir -p "$CASE6/work/patches"
printf '%s\n' "$PINNED_SHA" > "$CASE6/work/patches/UPSTREAM_REF"
(
  cd "$CASE6/work"
  PATH="$FAKE_BIN:$PATH" \
    GENERATED_LOCKFILE="$NEW_LOCK" \
    JNI_TAG="$NEW_TAG" \
    UPSTREAM_FULL_SHA="$PINNED_SHA" \
    FAKE_GH_CALL_LOG="$CALL_LOG6" \
    bash "$UPDATE_SCRIPT" >"$CASE6/out.log" 2>&1
)

if grep -q "patches/UPSTREAM_REF" "$CALL_LOG6"; then
  echo "FAIL [matching_upstream_ref]: unexpected override warning in PR body when UPSTREAM_FULL_SHA matches" >&2
  cat "$CALL_LOG6" >&2
  exit 1
fi
echo "PASS [matching_upstream_ref]: omitted override warning when UPSTREAM_FULL_SHA matched patches/UPSTREAM_REF"

# Case 8: Deletes newly pushed remote branch when gh pr create fails and logs diagnostics
CASE8="$TMP_ROOT/case_create_failure_cleanup"
setup_repo "$CASE8"
CALL_LOG8="$CASE8/gh_calls.log"
SUMMARY8="$CASE8/step_summary.md"
: > "$CALL_LOG8"
: > "$SUMMARY8"

set +e
(
  cd "$CASE8/work"
  PATH="$FAKE_BIN:$PATH" \
    GENERATED_LOCKFILE="$NEW_LOCK" \
    JNI_TAG="$NEW_TAG" \
    GITHUB_STEP_SUMMARY="$SUMMARY8" \
    FAKE_GH_CREATE_EXIT="1" \
    FAKE_GH_CALL_LOG="$CALL_LOG8" \
    bash "$UPDATE_SCRIPT" >"$CASE8/out.log" 2>&1
)
EXIT_CODE=$?
set -e

if [ "$EXIT_CODE" -eq 0 ]; then
  echo "FAIL [create_failure_cleanup]: expected non-zero exit when gh pr create fails" >&2
  cat "$CASE8/out.log" >&2
  exit 1
fi
if git -C "$CASE8/remote.git" show-ref --verify --quiet "refs/heads/${EXPECTED_BRANCH}"; then
  echo "FAIL [create_failure_cleanup]: expected orphaned remote branch '${EXPECTED_BRANCH}' to be deleted" >&2
  cat "$CASE8/out.log" >&2
  exit 1
fi
if ! grep -q "Deleted orphaned remote branch \`${EXPECTED_BRANCH}\`" "$SUMMARY8"; then
  echo "FAIL [create_failure_cleanup]: expected branch cleanup note in GITHUB_STEP_SUMMARY" >&2
  cat "$SUMMARY8" >&2
  exit 1
fi
if ! grep -q "GraphQL: GitHub Actions is not permitted to create or approve pull requests" "$SUMMARY8"; then
  echo "FAIL [create_failure_cleanup]: expected gh error details in GITHUB_STEP_SUMMARY" >&2
  cat "$SUMMARY8" >&2
  exit 1
fi
echo "PASS [create_failure_cleanup]: deleted orphaned remote branch and recorded summary on gh pr create failure"

# Case 9: Preserves existing open PR remote branch when gh pr edit fails
CASE9="$TMP_ROOT/case_edit_failure_preserves_branch"
setup_repo "$CASE9"
CALL_LOG9="$CASE9/gh_calls.log"
SUMMARY9="$CASE9/step_summary.md"
: > "$CALL_LOG9"
: > "$SUMMARY9"

set +e
(
  cd "$CASE9/work"
  PATH="$FAKE_BIN:$PATH" \
    GENERATED_LOCKFILE="$NEW_LOCK" \
    JNI_TAG="$NEW_TAG" \
    GITHUB_STEP_SUMMARY="$SUMMARY9" \
    FAKE_GH_EXISTING_PR="330" \
    FAKE_GH_EDIT_EXIT="1" \
    FAKE_GH_CALL_LOG="$CALL_LOG9" \
    bash "$UPDATE_SCRIPT" >"$CASE9/out.log" 2>&1
)
EXIT_CODE=$?
set -e

if [ "$EXIT_CODE" -eq 0 ]; then
  echo "FAIL [edit_failure_preserves_branch]: expected non-zero exit when gh pr edit fails" >&2
  cat "$CASE9/out.log" >&2
  exit 1
fi
if ! git -C "$CASE9/remote.git" show-ref --verify --quiet "refs/heads/${EXPECTED_BRANCH}"; then
  echo "FAIL [edit_failure_preserves_branch]: expected existing PR branch '${EXPECTED_BRANCH}' to remain intact" >&2
  cat "$CASE9/out.log" >&2
  exit 1
fi
if ! grep -q "kept intact for existing open PR #330" "$SUMMARY9"; then
  echo "FAIL [edit_failure_preserves_branch]: expected preserved branch note in GITHUB_STEP_SUMMARY" >&2
  cat "$SUMMARY9" >&2
  exit 1
fi
echo "PASS [edit_failure_preserves_branch]: preserved existing PR branch on gh pr edit failure"

# Case 7: Overridden UPSTREAM_FULL_SHA appends warning to PR body and still commits only jni-lock.json
CASE7="$TMP_ROOT/case_overridden_upstream_ref"
setup_repo "$CASE7"
CALL_LOG7="$CASE7/gh_calls.log"
: > "$CALL_LOG7"
OVERRIDDEN_SHA="bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
mkdir -p "$CASE7/work/patches"
printf '%s\n' "$PINNED_SHA" > "$CASE7/work/patches/UPSTREAM_REF"
(
  cd "$CASE7/work"
  PATH="$FAKE_BIN:$PATH" \
    GENERATED_LOCKFILE="$NEW_LOCK" \
    JNI_TAG="$NEW_TAG" \
    UPSTREAM_FULL_SHA="$OVERRIDDEN_SHA" \
    FAKE_GH_CALL_LOG="$CALL_LOG7" \
    bash "$UPDATE_SCRIPT" >"$CASE7/out.log" 2>&1
)

if ! grep -q "patches/UPSTREAM_REF" "$CALL_LOG7" || ! grep -q "$OVERRIDDEN_SHA" "$CALL_LOG7" || ! grep -q "must be updated before release" "$CALL_LOG7"; then
  echo "FAIL [overridden_upstream_ref]: expected override warning mentioning patches/UPSTREAM_REF in PR body" >&2
  cat "$CALL_LOG7" >&2
  exit 1
fi

COMMITTED_FILES7="$(git -C "$CASE7/remote.git" diff-tree --no-commit-id --name-only -r "refs/heads/${EXPECTED_BRANCH}")"
if [ "$COMMITTED_FILES7" != ".github/actions/fetch-jni/jni-lock.json" ]; then
  echo "FAIL [overridden_upstream_ref]: expected commit to touch only jni-lock.json, got: ${COMMITTED_FILES7}" >&2
  exit 1
fi
echo "PASS [overridden_upstream_ref]: appended override warning to PR body while scoping commit to jni-lock.json"

# Case 10: Fails fast in GitHub Actions when GH_TOKEN is missing before pushing any branch
CASE10="$TMP_ROOT/case_missing_token_actions"
setup_repo "$CASE10"
CALL_LOG10="$CASE10/gh_calls.log"
: > "$CALL_LOG10"

set +e
(
  cd "$CASE10/work"
  PATH="$FAKE_BIN:$PATH" \
    GITHUB_ACTIONS="true" \
    GH_TOKEN="" \
    GENERATED_LOCKFILE="$NEW_LOCK" \
    JNI_TAG="$NEW_TAG" \
    FAKE_GH_CALL_LOG="$CALL_LOG10" \
    bash "$UPDATE_SCRIPT" >"$CASE10/out.log" 2>&1
)
EXIT_CODE=$?
set -e

if [ "$EXIT_CODE" -eq 0 ] || [ -s "$CALL_LOG10" ]; then
  echo "FAIL [missing_token_actions]: expected non-zero exit and zero gh calls when GH_TOKEN is empty in Actions" >&2
  cat "$CASE10/out.log" >&2
  exit 1
fi
if git -C "$CASE10/remote.git" show-ref --verify --quiet "refs/heads/${EXPECTED_BRANCH}"; then
  echo "FAIL [missing_token_actions]: expected no branch push when GH_TOKEN is missing in Actions" >&2
  cat "$CASE10/out.log" >&2
  exit 1
fi
if ! grep -q "JNI_LOCKFILE_APP_CLIENT_ID" "$CASE10/out.log"; then
  echo "FAIL [missing_token_actions]: expected actionable error mentioning secret names" >&2
  cat "$CASE10/out.log" >&2
  exit 1
fi
echo "PASS [missing_token_actions]: failed fast before pushing when GH_TOKEN is missing in GitHub Actions"

echo "ALL update_jni_lockfile_pr VERIFICATION CHECKS PASSED"
