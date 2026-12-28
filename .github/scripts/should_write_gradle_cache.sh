#!/usr/bin/env bash
set -euo pipefail

ZERO_SHA="0000000000000000000000000000000000000000"

EVENT_NAME="${EVENT_NAME:-${GITHUB_EVENT_NAME:-}}"
REF="${REF:-${GITHUB_REF:-}}"
BEFORE_SHA="${BEFORE_SHA:-}"
AFTER_SHA="${AFTER_SHA:-${GITHUB_SHA:-HEAD}}"
REFRESH_GRADLE_CACHE="${REFRESH_GRADLE_CACHE:-}"

emit_outputs() {
  local write_cache="$1"
  local reason="$2"
  local read_only="true"
  if [ "$write_cache" = "true" ]; then
    read_only="false"
  fi

  echo "should_write_gradle_cache: write_cache=${write_cache} read_only=${read_only} (${reason})"
  if [ -n "${GITHUB_OUTPUT:-}" ]; then
    printf 'write_cache=%s\n' "$write_cache" >> "$GITHUB_OUTPUT"
    printf 'read_only=%s\n' "$read_only" >> "$GITHUB_OUTPUT"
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

is_build_file() {
  case "$1" in
    build.gradle.kts|app/build.gradle.kts|settings.gradle.kts|gradle.properties|gradle/wrapper/gradle-wrapper.properties)
      return 0
      ;;
    *)
      return 1
      ;;
  esac
}

if [ "$REF" != "refs/heads/main" ]; then
  emit_outputs "false" "ref '${REF:-<unset>}' is not refs/heads/main"
  exit 0
fi

case "$EVENT_NAME" in
  workflow_dispatch)
    if [ "$REFRESH_GRADLE_CACHE" = "true" ]; then
      emit_outputs "true" "manual refresh_gradle_cache requested on refs/heads/main"
    else
      emit_outputs "false" "workflow_dispatch without refresh_gradle_cache=true"
    fi
    exit 0
    ;;
  push)
    if ! is_valid_commit "$AFTER_SHA"; then
      emit_outputs "false" "AFTER_SHA '${AFTER_SHA}' is not a valid commit"
      exit 0
    fi

    if [ -n "$BEFORE_SHA" ] && [ "$BEFORE_SHA" != "$ZERO_SHA" ] && is_valid_commit "$BEFORE_SHA"; then
      changed_files="$(git diff --name-only "$BEFORE_SHA" "$AFTER_SHA")"
    elif git rev-parse --verify --quiet "${AFTER_SHA}^1" >/dev/null 2>&1; then
      changed_files="$(git diff --name-only "${AFTER_SHA}^1" "$AFTER_SHA")"
    else
      changed_files="$(git diff-tree --no-commit-id --name-only -r --root "$AFTER_SHA")"
    fi

    matched_files=()
    while IFS= read -r file; do
      [ -z "$file" ] && continue
      if is_build_file "$file"; then
        matched_files+=("$file")
      fi
    done <<< "$changed_files"

    if [ "${#matched_files[@]}" -gt 0 ]; then
      emit_outputs "true" "build files changed: ${matched_files[*]}"
    else
      emit_outputs "false" "no Gradle build or wrapper files changed"
    fi
    exit 0
    ;;
  *)
    emit_outputs "false" "event '${EVENT_NAME:-<unset>}' does not write Gradle caches"
    exit 0
    ;;
esac
