#!/usr/bin/env bash
set -euo pipefail

ZERO_SHA="0000000000000000000000000000000000000000"

emit_result() {
  local value="$1"
  local reason="$2"
  echo "detect_code_changes: code_changed=${value} (${reason})"
  if [ -n "${GITHUB_OUTPUT:-}" ]; then
    printf 'code_changed=%s\n' "$value" >> "$GITHUB_OUTPUT"
  fi
}

is_valid_commit() {
  local ref="$1"
  case "$ref" in
    ""|-*)
      return 1
      ;;
  esac
  git cat-file -e "${ref}^{commit}" 2>/dev/null
}

is_docs_only_path() {
  local path="$1"
  case "$path" in
    *.md|docs/*)
      return 0
      ;;
    LICENSE*)
      case "$path" in
        */*) return 1 ;;
        *) return 0 ;;
      esac
      ;;
    *)
      return 1
      ;;
  esac
}

EVENT_NAME="${EVENT_NAME:-${GITHUB_EVENT_NAME:-}}"
diff_range=""

case "$EVENT_NAME" in
  pull_request|pull_request_target)
    PR_BASE_SHA="${PR_BASE_SHA:-}"
    PR_HEAD_SHA="${PR_HEAD_SHA:-}"

    if [ -z "$PR_BASE_SHA" ] || [ "$PR_BASE_SHA" = "$ZERO_SHA" ] || ! is_valid_commit "$PR_BASE_SHA"; then
      emit_result "true" "PR_BASE_SHA is missing, zero, or unreachable; defaulting to full CI"
      exit 0
    fi
    if [ -z "$PR_HEAD_SHA" ] || [ "$PR_HEAD_SHA" = "$ZERO_SHA" ] || ! is_valid_commit "$PR_HEAD_SHA"; then
      emit_result "true" "PR_HEAD_SHA is missing, zero, or unreachable; defaulting to full CI"
      exit 0
    fi
    if ! git merge-base "$PR_BASE_SHA" "$PR_HEAD_SHA" >/dev/null 2>&1; then
      emit_result "true" "no common ancestor between PR_BASE_SHA and PR_HEAD_SHA; defaulting to full CI"
      exit 0
    fi

    diff_range="${PR_BASE_SHA}...${PR_HEAD_SHA}"
    ;;
  push|"")
    BEFORE_SHA="${BEFORE_SHA:-}"
    target_sha="${AFTER_SHA:-HEAD}"

    if [ -z "$BEFORE_SHA" ] || [ "$BEFORE_SHA" = "$ZERO_SHA" ] || ! is_valid_commit "$BEFORE_SHA"; then
      emit_result "true" "BEFORE_SHA is missing, zero, or unreachable; defaulting to full CI"
      exit 0
    fi
    if ! is_valid_commit "$target_sha"; then
      emit_result "true" "AFTER_SHA is missing or unreachable; defaulting to full CI"
      exit 0
    fi
    if ! git merge-base --is-ancestor "$BEFORE_SHA" "$target_sha" 2>/dev/null; then
      emit_result "true" "BEFORE_SHA is not an ancestor of AFTER_SHA (force push or rewritten history); defaulting to full CI"
      exit 0
    fi

    diff_range="${BEFORE_SHA}..${target_sha}"
    ;;
  *)
    emit_result "true" "unsupported EVENT_NAME '${EVENT_NAME}'; defaulting to full CI"
    exit 0
    ;;
esac

tmp_paths="$(mktemp)"
trap 'rm -f "$tmp_paths"' EXIT

if ! git diff --no-renames --name-only -z "$diff_range" > "$tmp_paths" 2>/dev/null; then
  emit_result "true" "git diff failed for '${diff_range}'; defaulting to full CI"
  exit 0
fi

code_changed="false"
first_code_path=""
total_files=0

while IFS= read -r -d '' path; do
  total_files=$((total_files + 1))
  if ! is_docs_only_path "$path"; then
    code_changed="true"
    first_code_path="$path"
    break
  fi
done < "$tmp_paths"

if [ "$code_changed" = "true" ]; then
  emit_result "true" "matched non-docs path '${first_code_path}'"
else
  emit_result "false" "all ${total_files} changed path(s) match docs-only patterns"
fi
