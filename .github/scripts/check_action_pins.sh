#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="${1:-$(cd "$SCRIPT_DIR/../.." && pwd)}"

WORKFLOWS_DIR="$REPO_ROOT/.github/workflows"
ACTIONS_DIR="$REPO_ROOT/.github/actions"

if [ ! -d "$WORKFLOWS_DIR" ] && [ ! -d "$ACTIONS_DIR" ]; then
  echo "check_action_pins: neither '$WORKFLOWS_DIR' nor '$ACTIONS_DIR' exists." >&2
  exit 1
fi

files=()
if [ -d "$WORKFLOWS_DIR" ]; then
  while IFS= read -r -d '' f; do
    files+=("$f")
  done < <(find "$WORKFLOWS_DIR" -maxdepth 1 -type f \( -name '*.yml' -o -name '*.yaml' \) -print0 | sort -z)
fi

if [ -d "$ACTIONS_DIR" ]; then
  while IFS= read -r -d '' f; do
    files+=("$f")
  done < <(find "$ACTIONS_DIR" -type f \( -name '*.yml' -o -name '*.yaml' \) -print0 | sort -z)
fi

checked_external=0
skipped_local=0
failed=0

for file in "${files[@]}"; do
  rel_path="${file#"$REPO_ROOT"/}"
  line_no=0
  while IFS= read -r raw_line || [ -n "$raw_line" ]; do
    line_no=$((line_no + 1))
    line="${raw_line%$'\r'}"

    if [[ "$line" =~ ^[[:space:]]*(-[[:space:]]+)?uses:[[:space:]]*(.*)$ ]]; then
      value="${BASH_REMATCH[2]}"
      # Strip trailing YAML comment and surrounding whitespace.
      value="${value%%#*}"
      value="${value#"${value%%[![:space:]]*}"}"
      value="${value%"${value##*[![:space:]]}"}"

      # Strip matching surrounding single or double quotes.
      if [[ "$value" == \"*\" && ${#value} -ge 2 ]]; then
        value="${value:1:${#value}-2}"
      elif [[ "$value" == \'*\' && ${#value} -ge 2 ]]; then
        value="${value:1:${#value}-2}"
      fi

      # Skip local composite actions and local reusable workflows.
      if [[ "$value" == ./* ]]; then
        skipped_local=$((skipped_local + 1))
        continue
      fi

      checked_external=$((checked_external + 1))
      if [[ ! "$value" =~ ^[^[:space:]@]+@[0-9a-f]{40}$ ]]; then
        echo "::error file=${rel_path},line=${line_no}::External action must be pinned to a 40-character lowercase commit SHA: '${value}'" >&2
        failed=1
      fi
    fi
  done < "$file"
done

if [ "$failed" -ne 0 ]; then
  exit 1
fi

echo "Verified ${checked_external} external action reference(s) are SHA-pinned (${skipped_local} local reference(s) skipped)."
