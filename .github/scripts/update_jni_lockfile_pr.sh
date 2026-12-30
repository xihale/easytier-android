#!/usr/bin/env bash
set -euo pipefail

GENERATED_LOCKFILE="${GENERATED_LOCKFILE:-}"
TARGET_LOCKFILE="${TARGET_LOCKFILE:-.github/actions/fetch-jni/jni-lock.json}"
BASE_BRANCH="${BASE_BRANCH:-main}"
BRANCH_PREFIX="${BRANCH_PREFIX:-automation/jni-lock-}"
EXPECTED_JNI_TAG="${JNI_TAG:-}"
UPSTREAM_FULL_SHA="${UPSTREAM_FULL_SHA:-}"
UPSTREAM_REF_FILE="${UPSTREAM_REF_FILE:-patches/UPSTREAM_REF}"
GIT_AUTHOR_NAME="${GIT_AUTHOR_NAME:-github-actions[bot]}"
GIT_AUTHOR_EMAIL="${GIT_AUTHOR_EMAIL:-41898282+github-actions[bot]@users.noreply.github.com}"
GIT_COMMITTER_NAME="${GIT_COMMITTER_NAME:-$GIT_AUTHOR_NAME}"
GIT_COMMITTER_EMAIL="${GIT_COMMITTER_EMAIL:-$GIT_AUTHOR_EMAIL}"

if [ -z "$GENERATED_LOCKFILE" ] || [ ! -f "$GENERATED_LOCKFILE" ]; then
  echo "update_jni_lockfile_pr: GENERATED_LOCKFILE not found: '${GENERATED_LOCKFILE}'" >&2
  exit 1
fi

if ! jq -e 'type == "object"' "$GENERATED_LOCKFILE" >/dev/null 2>&1; then
  echo "update_jni_lockfile_pr: GENERATED_LOCKFILE is not a valid JSON object: '${GENERATED_LOCKFILE}'" >&2
  exit 1
fi

TAG="$(jq -r '.tag // empty' "$GENERATED_LOCKFILE")"
LOCK_REPO="$(jq -r '.repo // empty' "$GENERATED_LOCKFILE")"
PATCHES_SHA256="$(jq -r '.patches_sha256 // empty' "$GENERATED_LOCKFILE")"
ASSET_COUNT="$(jq -r 'if (.assets | type) == "object" then (.assets | length) else 0 end' "$GENERATED_LOCKFILE")"

if [ -z "$TAG" ] || [[ ! "$TAG" =~ ^jni-[A-Za-z0-9._-]+$ ]]; then
  echo "update_jni_lockfile_pr: invalid or missing jni-* tag in lockfile: '${TAG}'" >&2
  exit 1
fi

if [ -n "$EXPECTED_JNI_TAG" ] && [ "$TAG" != "$EXPECTED_JNI_TAG" ]; then
  echo "update_jni_lockfile_pr: lockfile tag '${TAG}' does not match JNI_TAG '${EXPECTED_JNI_TAG}'" >&2
  exit 1
fi

if [ -z "$LOCK_REPO" ] || [[ ! "$LOCK_REPO" =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]]; then
  echo "update_jni_lockfile_pr: invalid or missing repo in lockfile: '${LOCK_REPO}'" >&2
  exit 1
fi

if [[ ! "$PATCHES_SHA256" =~ ^[0-9a-f]{64}$ ]]; then
  echo "update_jni_lockfile_pr: invalid or missing patches_sha256 in lockfile: '${PATCHES_SHA256}'" >&2
  exit 1
fi

if [ "$ASSET_COUNT" -eq 0 ]; then
  echo "update_jni_lockfile_pr: lockfile declares no ABI assets" >&2
  exit 1
fi

mkdir -p "$(dirname "$TARGET_LOCKFILE")"
if [ ! -f "$TARGET_LOCKFILE" ] || ! cmp -s "$GENERATED_LOCKFILE" "$TARGET_LOCKFILE"; then
  cp "$GENERATED_LOCKFILE" "$TARGET_LOCKFILE"
fi

if [ -z "$(git status --porcelain -- "$TARGET_LOCKFILE")" ]; then
  echo "update_jni_lockfile_pr: ${TARGET_LOCKFILE} is already up to date for ${TAG}; skipping PR."
  exit 0
fi

BRANCH_TAG="$TAG"
while [[ "$BRANCH_TAG" == *. ]]; do
  BRANCH_TAG="${BRANCH_TAG%.}"
done
BRANCH_NAME="${BRANCH_PREFIX}${BRANCH_TAG}"

COMMIT_SUBJECT="update jni-lock.json for ${TAG}"
while [[ "$COMMIT_SUBJECT" == *. ]]; do
  COMMIT_SUBJECT="${COMMIT_SUBJECT%.}"
done
if [ "${#COMMIT_SUBJECT}" -gt 70 ]; then
  COMMIT_SUBJECT="${COMMIT_SUBJECT:0:70}"
  while [[ "$COMMIT_SUBJECT" == *. ]]; do
    COMMIT_SUBJECT="${COMMIT_SUBJECT%.}"
  done
fi
COMMIT_HEADER="ci(jni): ${COMMIT_SUBJECT}"
COMMIT_BODY="$(printf 'Update %s:\n- tag: %s\n- patches_sha256: %s' "$TARGET_LOCKFILE" "$TAG" "$PATCHES_SHA256")"

git checkout -B "$BRANCH_NAME"
git add -- "$TARGET_LOCKFILE"
GIT_AUTHOR_NAME="$GIT_AUTHOR_NAME" \
  GIT_AUTHOR_EMAIL="$GIT_AUTHOR_EMAIL" \
  GIT_COMMITTER_NAME="$GIT_COMMITTER_NAME" \
  GIT_COMMITTER_EMAIL="$GIT_COMMITTER_EMAIL" \
  git commit -m "$COMMIT_HEADER" -m "$COMMIT_BODY"

git push --force origin "HEAD:refs/heads/${BRANCH_NAME}"

PR_TITLE="$COMMIT_HEADER"
PR_BODY="$(printf "Automated lockfile update after publishing JNI release \`%s\`.\n\n- Target file: \`%s\`\n- Release tag: \`%s\`\n- \`patches_sha256\`: \`%s\`" \
  "$TAG" "$TARGET_LOCKFILE" "$TAG" "$PATCHES_SHA256")"
if [ -n "${GITHUB_SERVER_URL:-}" ] && [ -n "${GITHUB_REPOSITORY:-}" ] && [ -n "${GITHUB_RUN_ID:-}" ]; then
  PR_BODY="${PR_BODY}"$'\n'"- Workflow run: ${GITHUB_SERVER_URL}/${GITHUB_REPOSITORY}/actions/runs/${GITHUB_RUN_ID}"
fi
if [ -n "$UPSTREAM_FULL_SHA" ]; then
  PINNED_UPSTREAM_REF=""
  if [ -f "$UPSTREAM_REF_FILE" ]; then
    PINNED_UPSTREAM_REF="$(tr -d '[:space:]' < "$UPSTREAM_REF_FILE")"
  fi
  if [ "$UPSTREAM_FULL_SHA" != "$PINNED_UPSTREAM_REF" ]; then
    PR_BODY="${PR_BODY}"$'\n\n'"Warning: This JNI build used an overridden upstream commit (\`${UPSTREAM_FULL_SHA}\`) that differs from \`${UPSTREAM_REF_FILE}\` (\`${PINNED_UPSTREAM_REF:-<missing>}\`). \`patches/UPSTREAM_REF\` must be updated before release so \`fetch-jni\` drift verification passes."
  fi
fi

EXISTING_PR="$(gh pr list --base "$BASE_BRANCH" --head "$BRANCH_NAME" --state open --json number --jq '.[0].number // empty')"
if [ -n "$EXISTING_PR" ]; then
  echo "update_jni_lockfile_pr: updating existing PR #${EXISTING_PR} for branch ${BRANCH_NAME}"
  gh pr edit "$EXISTING_PR" --title "$PR_TITLE" --body "$PR_BODY"
else
  echo "update_jni_lockfile_pr: creating PR for branch ${BRANCH_NAME} -> ${BASE_BRANCH}"
  gh pr create --base "$BASE_BRANCH" --head "$BRANCH_NAME" --title "$PR_TITLE" --body "$PR_BODY"
fi
