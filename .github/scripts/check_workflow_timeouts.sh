#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="${1:-$(cd "$SCRIPT_DIR/../.." && pwd)}"

WORKFLOWS_DIR="$REPO_ROOT/.github/workflows"

if [ ! -d "$WORKFLOWS_DIR" ]; then
  echo "check_workflow_timeouts: '$WORKFLOWS_DIR' does not exist." >&2
  exit 1
fi

files=()
while IFS= read -r -d '' f; do
  files+=("$f")
done < <(find "$WORKFLOWS_DIR" -maxdepth 1 -type f \( -name '*.yml' -o -name '*.yaml' \) -print0 | sort -z)

checked_jobs=0
skipped_reusable=0
failed=0

finalize_job() {
  [ -n "$current_job" ] || return 0

  if [ "$is_reusable_caller" -eq 1 ] && [ "$has_runs_on" -eq 0 ]; then
    skipped_reusable=$((skipped_reusable + 1))
    return 0
  fi

  checked_jobs=$((checked_jobs + 1))
  if [ "$has_timeout" -eq 0 ]; then
    echo "::error file=${rel_path},line=${current_job_line}::Job '${current_job}' must declare a positive integer timeout-minutes" >&2
    failed=1
  elif [[ ! "$timeout_value" =~ ^[1-9][0-9]*$ ]]; then
    echo "::error file=${rel_path},line=${timeout_line}::Job '${current_job}' has invalid timeout-minutes: '${timeout_value}' (must be a positive integer)" >&2
    failed=1
  fi
}

for file in "${files[@]}"; do
  rel_path="${file#"$REPO_ROOT"/}"
  line_no=0
  in_jobs=0
  job_indent=-1
  prop_indent=-1
  current_job=""
  current_job_line=0
  has_runs_on=0
  is_reusable_caller=0
  has_timeout=0
  timeout_value=""
  timeout_line=0

  while IFS= read -r raw_line || [ -n "$raw_line" ]; do
    line_no=$((line_no + 1))
    line="${raw_line%$'\r'}"

    # Skip blank lines and pure comment lines.
    if [[ "$line" =~ ^[[:space:]]*$ ]] || [[ "$line" =~ ^[[:space:]]*# ]]; then
      continue
    fi

    stripped="${line#"${line%%[! ]*}"}"
    indent=$(( ${#line} - ${#stripped} ))

    if [ "$indent" -eq 0 ]; then
      if [[ "$stripped" =~ ^jobs:[[:space:]]*(#.*)?$ ]]; then
        finalize_job
        in_jobs=1
        job_indent=-1
        prop_indent=-1
        current_job=""
        current_job_line=0
        has_runs_on=0
        is_reusable_caller=0
        has_timeout=0
        timeout_value=""
        timeout_line=0
      elif [ "$in_jobs" -eq 1 ]; then
        finalize_job
        in_jobs=0
        job_indent=-1
        prop_indent=-1
        current_job=""
      fi
      continue
    fi

    if [ "$in_jobs" -eq 0 ]; then
      continue
    fi

    if [ "$job_indent" -eq -1 ]; then
      job_indent="$indent"
    fi

    if [ "$indent" -eq "$job_indent" ]; then
      if [[ "$stripped" =~ ^([^:#[:space:]][^:#]*):[[:space:]]*(#.*)?$ ]]; then
        job_name="${BASH_REMATCH[1]}"
        finalize_job
        job_name="${job_name%"${job_name##*[![:space:]]}"}"
        if [[ "$job_name" == \"*\" && ${#job_name} -ge 2 ]]; then
          job_name="${job_name:1:${#job_name}-2}"
        elif [[ "$job_name" == \'*\' && ${#job_name} -ge 2 ]]; then
          job_name="${job_name:1:${#job_name}-2}"
        fi
        current_job="$job_name"
        current_job_line="$line_no"
        prop_indent=-1
        has_runs_on=0
        is_reusable_caller=0
        has_timeout=0
        timeout_value=""
        timeout_line=0
      fi
      continue
    fi

    if [ "$indent" -gt "$job_indent" ] && [ -n "$current_job" ]; then
      if [ "$prop_indent" -eq -1 ]; then
        prop_indent="$indent"
      fi

      if [ "$indent" -eq "$prop_indent" ]; then
        if [[ "$stripped" =~ ^runs-on:[[:space:]]*(.*)$ ]]; then
          has_runs_on=1
        elif [[ "$stripped" =~ ^uses:[[:space:]]*(.*)$ ]]; then
          is_reusable_caller=1
        elif [[ "$stripped" =~ ^timeout-minutes:[[:space:]]*(.*)$ ]]; then
          value="${BASH_REMATCH[1]}"
          # Strip trailing YAML comment and surrounding whitespace.
          value="${value%%#*}"
          value="${value#"${value%%[![:space:]]*}"}"
          value="${value%"${value##*[![:space:]]}"}"
          has_timeout=1
          timeout_value="$value"
          timeout_line="$line_no"
        fi
      fi
    fi
  done < "$file"

  if [ "$in_jobs" -eq 1 ]; then
    finalize_job
    current_job=""
  fi
done

if [ "$failed" -ne 0 ]; then
  exit 1
fi

echo "Verified ${checked_jobs} workflow job(s) declare explicit timeout-minutes (${skipped_reusable} reusable caller job(s) skipped)."
