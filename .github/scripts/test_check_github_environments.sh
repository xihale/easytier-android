#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CHECK_SCRIPT="$SCRIPT_DIR/check_github_environments.sh"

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

if [ "$#" -lt 1 ] || [ "$1" != "api" ]; then
  echo "unexpected gh subcommand: $*" >&2
  exit 1
fi
shift

endpoint=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --paginate)
      shift
      ;;
    *)
      endpoint="$1"
      shift
      ;;
  esac
done

case "$endpoint" in
  repos/*/environments)
    if [ "${FAKE_GH_FAIL_ENVS:-false}" = "true" ]; then
      echo "gh: Resource not accessible by integration (HTTP 403)" >&2
      exit 1
    fi
    cat "$FAKE_GH_ENVS_FILE"
    ;;
  repos/*/environments/release/deployment-branch-policies)
    if [ "${FAKE_GH_FAIL_RELEASE_POLICIES:-false}" = "true" ]; then
      echo "gh: Not Found (HTTP 404)" >&2
      exit 1
    fi
    cat "$FAKE_GH_RELEASE_POLICIES_FILE"
    ;;
  repos/*/environments/jni-release/deployment-branch-policies)
    if [ "${FAKE_GH_FAIL_JNI_POLICIES:-false}" = "true" ]; then
      echo "gh: Not Found (HTTP 404)" >&2
      exit 1
    fi
    cat "$FAKE_GH_JNI_POLICIES_FILE"
    ;;
  *)
    echo "unexpected gh api endpoint: ${endpoint}" >&2
    exit 1
    ;;
esac
EOF
chmod +x "$FAKE_BIN/gh"

ENVS_FILE="$TMP_ROOT/envs.json"
RELEASE_POLICIES_FILE="$TMP_ROOT/release_policies.json"
JNI_POLICIES_FILE="$TMP_ROOT/jni_policies.json"

write_compliant_fixtures() {
  cat > "$ENVS_FILE" <<'EOF'
{
  "total_count": 2,
  "environments": [
    {
      "name": "release",
      "can_admins_bypass": false,
      "protection_rules": [
        {
          "id": 1,
          "type": "branch_policy"
        }
      ],
      "deployment_branch_policy": {
        "protected_branches": false,
        "custom_branch_policies": true
      }
    },
    {
      "name": "jni-release",
      "can_admins_bypass": false,
      "protection_rules": [
        {
          "id": 2,
          "type": "required_reviewers",
          "reviewers": [
            {
              "type": "User",
              "reviewer": {
                "login": "xihale",
                "id": 12345
              }
            }
          ]
        },
        {
          "id": 3,
          "type": "branch_policy"
        }
      ],
      "deployment_branch_policy": {
        "protected_branches": false,
        "custom_branch_policies": true
      }
    }
  ]
}
EOF

  cat > "$RELEASE_POLICIES_FILE" <<'EOF'
{
  "total_count": 1,
  "branch_policies": [
    {
      "id": 101,
      "name": "v*",
      "type": "tag"
    }
  ]
}
EOF

  cat > "$JNI_POLICIES_FILE" <<'EOF'
{
  "total_count": 1,
  "branch_policies": [
    {
      "id": 102,
      "name": "main",
      "type": "branch"
    }
  ]
}
EOF
}

run_check() {
  PATH="$FAKE_BIN:$PATH" \
    FAKE_GH_ENVS_FILE="$ENVS_FILE" \
    FAKE_GH_RELEASE_POLICIES_FILE="$RELEASE_POLICIES_FILE" \
    FAKE_GH_JNI_POLICIES_FILE="$JNI_POLICIES_FILE" \
    bash "$CHECK_SCRIPT" "$@"
}

assert_pass() {
  local label="$1"
  shift
  local log="$TMP_ROOT/${label}.log"
  if ! "$@" >"$log" 2>&1; then
    echo "FAIL [${label}]: expected pass, got failure" >&2
    cat "$log" >&2
    exit 1
  fi
  echo "PASS [${label}]"
}

assert_fail() {
  local label="$1"
  local expected_pattern="$2"
  shift 2
  local log="$TMP_ROOT/${label}.log"
  local rc=0
  set +e
  "$@" >"$log" 2>&1
  rc=$?
  set -e
  if [ "$rc" -eq 0 ]; then
    echo "FAIL [${label}]: expected failure, got exit 0" >&2
    cat "$log" >&2
    exit 1
  fi
  if [ -n "$expected_pattern" ] && ! grep -qE "$expected_pattern" "$log"; then
    echo "FAIL [${label}]: output did not match /${expected_pattern}/" >&2
    cat "$log" >&2
    exit 1
  fi
  echo "PASS [${label}] (exit=${rc})"
}

# Case 1: Compliant configuration passes (default repo and explicit repo)
write_compliant_fixtures
assert_pass "compliant_default_repo" run_check
assert_pass "compliant_explicit_repo" run_check "xihale/easytier-android"

# Case 2: Compliant configuration with optional reviewers on release and paginated environments passes
cat > "$ENVS_FILE" <<'EOF'
{
  "total_count": 2,
  "environments": [
    {
      "name": "release",
      "can_admins_bypass": false,
      "protection_rules": [
        {
          "id": 1,
          "type": "required_reviewers",
          "reviewers": [
            {
              "type": "User",
              "reviewer": {
                "login": "xihale"
              }
            }
          ]
        }
      ],
      "deployment_branch_policy": {
        "protected_branches": false,
        "custom_branch_policies": true
      }
    }
  ]
}
{
  "total_count": 2,
  "environments": [
    {
      "name": "jni-release",
      "can_admins_bypass": false,
      "protection_rules": [
        {
          "id": 2,
          "type": "required_reviewers",
          "reviewers": [
            {
              "type": "Team",
              "reviewer": {
                "slug": "maintainers"
              }
            }
          ]
        }
      ],
      "deployment_branch_policy": {
        "protected_branches": false,
        "custom_branch_policies": true
      }
    }
  ]
}
EOF
assert_pass "compliant_paginated_and_optional_release_reviewers" run_check

# Case 3: Missing required_reviewers rule on jni-release fails
write_compliant_fixtures
jq '(.environments[] | select(.name == "jni-release") | .protection_rules) = [{"id": 3, "type": "branch_policy"}]' \
  "$ENVS_FILE" > "$TMP_ROOT/envs_tmp.json" && mv "$TMP_ROOT/envs_tmp.json" "$ENVS_FILE"
assert_fail "jni_missing_reviewers_rule" "jni-release.*required reviewer" run_check

# Case 4: Empty reviewers array in required_reviewers rule on jni-release fails
write_compliant_fixtures
jq '(.environments[] | select(.name == "jni-release") | .protection_rules) = [{"id": 2, "type": "required_reviewers", "reviewers": []}]' \
  "$ENVS_FILE" > "$TMP_ROOT/envs_tmp.json" && mv "$TMP_ROOT/envs_tmp.json" "$ENVS_FILE"
assert_fail "jni_empty_reviewers_array" "jni-release.*required reviewer" run_check

# Case 5: Enabled admin bypass on release fails
write_compliant_fixtures
jq '(.environments[] | select(.name == "release") | .can_admins_bypass) = true' \
  "$ENVS_FILE" > "$TMP_ROOT/envs_tmp.json" && mv "$TMP_ROOT/envs_tmp.json" "$ENVS_FILE"
assert_fail "release_admin_bypass_enabled" "release.*can_admins_bypass=false" run_check

# Case 6: Enabled admin bypass on jni-release fails
write_compliant_fixtures
jq '(.environments[] | select(.name == "jni-release") | .can_admins_bypass) = true' \
  "$ENVS_FILE" > "$TMP_ROOT/envs_tmp.json" && mv "$TMP_ROOT/envs_tmp.json" "$ENVS_FILE"
assert_fail "jni_admin_bypass_enabled" "jni-release.*can_admins_bypass=false" run_check

# Case 7: Null deployment_branch_policy on release fails
write_compliant_fixtures
jq '(.environments[] | select(.name == "release") | .deployment_branch_policy) = null' \
  "$ENVS_FILE" > "$TMP_ROOT/envs_tmp.json" && mv "$TMP_ROOT/envs_tmp.json" "$ENVS_FILE"
assert_fail "release_null_branch_policy" "release.*custom_branch_policies=true" run_check

# Case 8: protected_branches=true instead of custom_branch_policies=true on jni-release fails
write_compliant_fixtures
jq '(.environments[] | select(.name == "jni-release") | .deployment_branch_policy) = {"protected_branches": true, "custom_branch_policies": false}' \
  "$ENVS_FILE" > "$TMP_ROOT/envs_tmp.json" && mv "$TMP_ROOT/envs_tmp.json" "$ENVS_FILE"
assert_fail "jni_protected_branches_instead_of_custom" "jni-release.*custom_branch_policies=true" run_check

# Case 9: Wrong tag pattern on release fails
write_compliant_fixtures
cat > "$RELEASE_POLICIES_FILE" <<'EOF'
{
  "total_count": 1,
  "branch_policies": [
    {
      "id": 101,
      "name": "*",
      "type": "tag"
    }
  ]
}
EOF
assert_fail "release_wrong_tag_pattern" "release.*tag pattern 'v\*'" run_check

# Case 10: Wrong policy type (branch instead of tag) for v* on release fails
write_compliant_fixtures
cat > "$RELEASE_POLICIES_FILE" <<'EOF'
{
  "total_count": 1,
  "branch_policies": [
    {
      "id": 101,
      "name": "v*",
      "type": "branch"
    }
  ]
}
EOF
assert_fail "release_wrong_policy_type" "release.*tag pattern 'v\*'" run_check

# Case 11: Extra deployment policy alongside v* on release fails
write_compliant_fixtures
cat > "$RELEASE_POLICIES_FILE" <<'EOF'
{
  "total_count": 2,
  "branch_policies": [
    {
      "id": 101,
      "name": "v*",
      "type": "tag"
    },
    {
      "id": 102,
      "name": "main",
      "type": "branch"
    }
  ]
}
EOF
assert_fail "release_extra_policy" "release.*got 2 policies" run_check

# Case 12: Wrong branch pattern on jni-release fails
write_compliant_fixtures
cat > "$JNI_POLICIES_FILE" <<'EOF'
{
  "total_count": 1,
  "branch_policies": [
    {
      "id": 102,
      "name": "develop",
      "type": "branch"
    }
  ]
}
EOF
assert_fail "jni_wrong_branch_pattern" "jni-release.*branch pattern 'main'" run_check

# Case 13: Wrong policy type (tag instead of branch) for main on jni-release fails
write_compliant_fixtures
cat > "$JNI_POLICIES_FILE" <<'EOF'
{
  "total_count": 1,
  "branch_policies": [
    {
      "id": 102,
      "name": "main",
      "type": "tag"
    }
  ]
}
EOF
assert_fail "jni_wrong_policy_type" "jni-release.*branch pattern 'main'" run_check

# Case 14: Orphaned environment (release-signing) fails
write_compliant_fixtures
jq '.environments += [{"name": "release-signing", "can_admins_bypass": true, "protection_rules": [], "deployment_branch_policy": null}]' \
  "$ENVS_FILE" > "$TMP_ROOT/envs_tmp.json" && mv "$TMP_ROOT/envs_tmp.json" "$ENVS_FILE"
assert_fail "orphaned_release_signing_env" "Unexpected GitHub environment 'release-signing'" run_check

# Case 15: Missing required environment (jni-release) fails
write_compliant_fixtures
jq '.environments |= map(select(.name != "jni-release"))' \
  "$ENVS_FILE" > "$TMP_ROOT/envs_tmp.json" && mv "$TMP_ROOT/envs_tmp.json" "$ENVS_FILE"
assert_fail "missing_jni_release_env" "Missing required GitHub environment 'jni-release'" run_check

# Case 16: GitHub API error (HTTP 403) fails closed
write_compliant_fixtures
assert_fail "api_403_fails_closed" "Failed to query GitHub API.*HTTP 403" \
  env FAKE_GH_FAIL_ENVS=true \
  PATH="$FAKE_BIN:$PATH" \
  FAKE_GH_ENVS_FILE="$ENVS_FILE" \
  FAKE_GH_RELEASE_POLICIES_FILE="$RELEASE_POLICIES_FILE" \
  FAKE_GH_JNI_POLICIES_FILE="$JNI_POLICIES_FILE" \
  bash "$CHECK_SCRIPT"

# Case 17: Invalid arguments fail closed
write_compliant_fixtures
assert_fail "invalid_repo_format" "invalid or missing repository" run_check "not-a-repo"
assert_fail "too_many_args" "Usage:" run_check "xihale/easytier-android" "extra"

echo "ALL check_github_environments VERIFICATION CHECKS PASSED"
