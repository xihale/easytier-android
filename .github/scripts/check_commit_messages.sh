#!/usr/bin/env sh
set -eu

ZERO_SHA="0000000000000000000000000000000000000000"

SCRIPT_DIR="$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)"
REPO_ROOT="$(CDPATH='' cd -- "$SCRIPT_DIR/../.." && pwd)"
HOOK_PATH="${COMMIT_MSG_HOOK:-$REPO_ROOT/.githooks/commit-msg}"

fail() {
    echo "check_commit_messages: $1" >&2
    exit 1
}

is_valid_commit() {
    ref="$1"
    case "$ref" in
        ""|-*)
            return 1
            ;;
    esac
    git cat-file -e "${ref}^{commit}" 2>/dev/null
}

if [ ! -r "$HOOK_PATH" ]; then
    fail "commit-msg hook not found or unreadable at '$HOOK_PATH'."
fi

EVENT_NAME="${EVENT_NAME:-${GITHUB_EVENT_NAME:-}}"

case "$EVENT_NAME" in
    pull_request|pull_request_target)
        PR_BASE_SHA="${PR_BASE_SHA:-}"
        PR_HEAD_SHA="${PR_HEAD_SHA:-}"

        if [ -z "$PR_BASE_SHA" ] || [ "$PR_BASE_SHA" = "$ZERO_SHA" ]; then
            fail "PR_BASE_SHA is empty or zero for $EVENT_NAME event."
        fi
        if [ -z "$PR_HEAD_SHA" ] || [ "$PR_HEAD_SHA" = "$ZERO_SHA" ]; then
            fail "PR_HEAD_SHA is empty or zero for $EVENT_NAME event."
        fi
        if ! is_valid_commit "$PR_BASE_SHA"; then
            fail "PR_BASE_SHA '$PR_BASE_SHA' is not a valid commit in the local repository."
        fi
        if ! is_valid_commit "$PR_HEAD_SHA"; then
            fail "PR_HEAD_SHA '$PR_HEAD_SHA' is not a valid commit in the local repository."
        fi

        commits="$(git rev-list "${PR_BASE_SHA}..${PR_HEAD_SHA}")"
        ;;
    push|"")
        BEFORE_SHA="${BEFORE_SHA:-}"
        target_sha="${AFTER_SHA:-HEAD}"

        if ! is_valid_commit "$target_sha"; then
            fail "AFTER_SHA '$target_sha' is not a valid commit in the local repository."
        fi

        if [ -n "$BEFORE_SHA" ] && [ "$BEFORE_SHA" != "$ZERO_SHA" ] && is_valid_commit "$BEFORE_SHA"; then
            commits="$(git rev-list "${BEFORE_SHA}..${target_sha}")"
        else
            commits="$(git rev-list -n 1 "$target_sha")"
        fi
        ;;
    *)
        fail "Unsupported EVENT_NAME '$EVENT_NAME'."
        ;;
esac

if [ -z "$commits" ]; then
    echo "No commits to check."
    exit 0
fi

tmp_msg="$(mktemp)"
trap 'rm -f "$tmp_msg"' EXIT

failed=0
while IFS= read -r sha; do
    [ -n "$sha" ] || continue
    echo "Checking commit $sha..."
    git log -1 --format=%B "$sha" > "$tmp_msg"
    author_identity="$(git log -1 --format='%an|%ae' "$sha")"
    allow_dependabot_long_subject=0
    if [ "$author_identity" = "dependabot[bot]|49699333+dependabot[bot]@users.noreply.github.com" ]; then
        allow_dependabot_long_subject=1
    fi
    if [ -x "$HOOK_PATH" ]; then
        if ! ALLOW_DEPENDABOT_LONG_SUBJECT="$allow_dependabot_long_subject" "$HOOK_PATH" "$tmp_msg"; then
            failed=1
        fi
    else
        if ! ALLOW_DEPENDABOT_LONG_SUBJECT="$allow_dependabot_long_subject" sh "$HOOK_PATH" "$tmp_msg"; then
            failed=1
        fi
    fi
done <<EOF
$commits
EOF

if [ "$failed" -ne 0 ]; then
    exit 1
fi
