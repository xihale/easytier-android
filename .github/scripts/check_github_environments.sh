#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: $0 [owner/repo]" >&2
}

if [ "$#" -gt 1 ]; then
  usage
  exit 2
fi

REPO="${1:-${GITHUB_REPOSITORY:-xihale/easytier-android}}"

if [ -z "$REPO" ] || [[ ! "$REPO" =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]]; then
  echo "check_github_environments: invalid or missing repository '${REPO}' (expected owner/repo)." >&2
  exit 1
fi

for cmd in gh jq; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "check_github_environments: required command '${cmd}' not found in PATH." >&2
    exit 1
  fi
done

errors=0

record_error() {
  echo "ERROR: $1" >&2
  errors=$((errors + 1))
}

gh_api_paginated() {
  local endpoint="$1"
  local raw_out=""
  if ! raw_out="$(gh api --paginate "$endpoint" 2>&1)"; then
    echo "ERROR: Failed to query GitHub API '${endpoint}' (ensure gh is authenticated with a maintainer token that can read repository environments): ${raw_out}" >&2
    return 1
  fi
  printf '%s' "$raw_out"
}

if ! raw_envs="$(gh_api_paginated "repos/${REPO}/environments")"; then
  exit 1
fi

if ! envs_json="$(printf '%s' "$raw_envs" | jq -e -s '
  if length == 0 or any(.[]; (type != "object") or (.environments | type != "array")) then
    error("unexpected environments payload")
  else
    [.[].environments[]]
  end
' 2>/dev/null)"; then
  echo "ERROR: Invalid JSON payload returned from repos/${REPO}/environments." >&2
  exit 1
fi

expected_envs=("release" "jni-release")

# Check for unexpected / orphaned environments.
while IFS= read -r env_name; do
  [ -z "$env_name" ] && continue
  is_expected=false
  for expected in "${expected_envs[@]}"; do
    if [ "$env_name" = "$expected" ]; then
      is_expected=true
      break
    fi
  done
  if [ "$is_expected" = "false" ]; then
    record_error "Unexpected GitHub environment '${env_name}' found in ${REPO} (expected only: release, jni-release)."
  fi
done < <(printf '%s' "$envs_json" | jq -r '.[].name // empty' | sort -u)

check_environment() {
  local env_name="$1"
  local expected_policy_name="$2"
  local expected_policy_type="$3"
  local require_reviewers="$4"

  local env_json=""
  env_json="$(printf '%s' "$envs_json" | jq -c --arg name "$env_name" '[.[] | select(.name == $name)] | .[0] // empty')"

  if [ -z "$env_json" ]; then
    record_error "Missing required GitHub environment '${env_name}' in ${REPO}."
    return 0
  fi

  local can_admins_bypass=""
  can_admins_bypass="$(printf '%s' "$env_json" | jq -r 'if has("can_admins_bypass") and (.can_admins_bypass | type == "boolean") then (.can_admins_bypass | tostring) else "missing" end')"
  if [ "$can_admins_bypass" != "false" ]; then
    record_error "Environment '${env_name}' must set can_admins_bypass=false (got '${can_admins_bypass}')."
  fi

  if [ "$require_reviewers" = "true" ]; then
    local reviewer_count=""
    reviewer_count="$(printf '%s' "$env_json" | jq -r '
      [
        (.protection_rules // [])[]
        | select(.type == "required_reviewers")
        | (.reviewers // [])[]
      ] | length
    ')"
    if ! [[ "$reviewer_count" =~ ^[0-9]+$ ]] || [ "$reviewer_count" -lt 1 ]; then
      record_error "Environment '${env_name}' must configure at least one required reviewer in protection_rules."
    fi
  fi

  local custom_policies=""
  local protected_branches=""
  custom_policies="$(printf '%s' "$env_json" | jq -r 'if (.deployment_branch_policy | type == "object") and (.deployment_branch_policy.custom_branch_policies | type == "boolean") then (.deployment_branch_policy.custom_branch_policies | tostring) else "missing" end')"
  protected_branches="$(printf '%s' "$env_json" | jq -r 'if (.deployment_branch_policy | type == "object") and (.deployment_branch_policy.protected_branches | type == "boolean") then (.deployment_branch_policy.protected_branches | tostring) else "false" end')"

  if [ "$custom_policies" != "true" ] || [ "$protected_branches" != "false" ]; then
    record_error "Environment '${env_name}' must enable custom deployment branch/tag policies (custom_branch_policies=true, protected_branches=false; got custom_branch_policies='${custom_policies}', protected_branches='${protected_branches}')."
    return 0
  fi

  local raw_policies=""
  if ! raw_policies="$(gh_api_paginated "repos/${REPO}/environments/${env_name}/deployment-branch-policies")"; then
    errors=$((errors + 1))
    return 0
  fi

  local policies_json=""
  if ! policies_json="$(printf '%s' "$raw_policies" | jq -e -s '
    if length == 0 or any(.[]; (type != "object") or (.branch_policies | type != "array")) then
      error("unexpected branch_policies payload")
    else
      [.[].branch_policies[]]
    end
  ' 2>/dev/null)"; then
    record_error "Invalid JSON payload returned from repos/${REPO}/environments/${env_name}/deployment-branch-policies."
    return 0
  fi

  local policy_count=""
  local has_expected=""
  local policies_summary=""
  policy_count="$(printf '%s' "$policies_json" | jq -r 'length')"
  has_expected="$(printf '%s' "$policies_json" | jq -r \
    --arg name "$expected_policy_name" \
    --arg type "$expected_policy_type" \
    '[.[] | select(.name == $name and .type == $type)] | length')"
  policies_summary="$(printf '%s' "$policies_json" | jq -r '[.[] | "\(.type // "unknown"):\(.name // "unknown")"] | join(", ")')"

  if [ "$policy_count" -ne 1 ] || [ "$has_expected" -ne 1 ]; then
    record_error "Environment '${env_name}' must allow only ${expected_policy_type} pattern '${expected_policy_name}' (got ${policy_count} policies: [${policies_summary}])."
  fi
}

check_environment "release" "v*" "tag" "false"
check_environment "jni-release" "main" "branch" "true"

if [ "$errors" -ne 0 ]; then
  echo "GitHub environments drift audit FAILED for ${REPO} (${errors} violation(s) found)." >&2
  exit 1
fi

echo "GitHub environments drift audit PASSED for ${REPO} (release: tag 'v*', can_admins_bypass=false; jni-release: branch 'main', required_reviewers>=1, can_admins_bypass=false)."
