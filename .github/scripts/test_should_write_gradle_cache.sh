#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TARGET_SCRIPT="$SCRIPT_DIR/should_write_gradle_cache.sh"

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

REPO="$TMP_ROOT/repo"
mkdir -p "$REPO/app/src/main" "$REPO/gradle/wrapper"
git -C "$REPO" init -q -b main
git -C "$REPO" config user.name "Test User"
git -C "$REPO" config user.email "test@example.com"

cat > "$REPO/build.gradle.kts" <<'EOF'
plugins {}
EOF
cat > "$REPO/app/build.gradle.kts" <<'EOF'
plugins {}
EOF
cat > "$REPO/settings.gradle.kts" <<'EOF'
rootProject.name = "test"
EOF
cat > "$REPO/gradle.properties" <<'EOF'
org.gradle.jvmargs=-Xmx2g
EOF
cat > "$REPO/gradle/wrapper/gradle-wrapper.properties" <<'EOF'
distributionUrl=https\://services.gradle.org/distributions/gradle-8.13-bin.zip
EOF
cat > "$REPO/app/src/main/Main.kt" <<'EOF'
fun main() {}
EOF

git -C "$REPO" add .
git -C "$REPO" commit -q -m "chore: initial commit"
SHA_INIT="$(git -C "$REPO" rev-parse HEAD)"

# Commit 2: Kotlin code-only change
cat >> "$REPO/app/src/main/Main.kt" <<'EOF'
fun helper() = 1
EOF
git -C "$REPO" add app/src/main/Main.kt
git -C "$REPO" commit -q -m "feat(app): add helper"
SHA_CODE_ONLY="$(git -C "$REPO" rev-parse HEAD)"

# Commit 3: app/build.gradle.kts change
cat >> "$REPO/app/build.gradle.kts" <<'EOF'
// dep update
EOF
git -C "$REPO" add app/build.gradle.kts
git -C "$REPO" commit -q -m "build(deps): update app dependencies"
SHA_APP_BUILD="$(git -C "$REPO" rev-parse HEAD)"

# Commit 4: another Kotlin-only change after build file change
cat >> "$REPO/app/src/main/Main.kt" <<'EOF'
fun helper2() = 2
EOF
git -C "$REPO" add app/src/main/Main.kt
git -C "$REPO" commit -q -m "feat(app): add helper2"
SHA_CODE_AFTER="$(git -C "$REPO" rev-parse HEAD)"

# Commit 5: gradle-wrapper.properties change
cat >> "$REPO/gradle/wrapper/gradle-wrapper.properties" <<'EOF'
# bump
EOF
git -C "$REPO" add gradle/wrapper/gradle-wrapper.properties
git -C "$REPO" commit -q -m "build(gradle): update wrapper"
SHA_WRAPPER="$(git -C "$REPO" rev-parse HEAD)"

assert_case() {
  local name="$1"
  local expected_write="$2"
  local expected_ro="$3"
  shift 3

  local out_file="$TMP_ROOT/${name}.out"
  : > "$out_file"
  (
    cd "$REPO"
    GITHUB_OUTPUT="$out_file" "$@" bash "$TARGET_SCRIPT" >"$TMP_ROOT/${name}.log" 2>&1
  )

  local actual_write actual_ro
  actual_write="$(grep '^write_cache=' "$out_file" | tail -n 1 | cut -d= -f2)"
  actual_ro="$(grep '^read_only=' "$out_file" | tail -n 1 | cut -d= -f2)"

  if [ "$actual_write" != "$expected_write" ] || [ "$actual_ro" != "$expected_ro" ]; then
    echo "FAIL [${name}]: expected write_cache=${expected_write} read_only=${expected_ro}, got write_cache=${actual_write} read_only=${actual_ro}" >&2
    cat "$TMP_ROOT/${name}.log" >&2
    exit 1
  fi
  echo "PASS [${name}]: write_cache=${actual_write} read_only=${actual_ro}"
}

# 1. Code-only push to main -> read-only
assert_case "code_only_push_main" "false" "true" \
  env EVENT_NAME=push REF=refs/heads/main BEFORE_SHA="$SHA_INIT" AFTER_SHA="$SHA_CODE_ONLY"

# 2. Push to main modifying app/build.gradle.kts -> write enabled
assert_case "app_build_push_main" "true" "false" \
  env EVENT_NAME=push REF=refs/heads/main BEFORE_SHA="$SHA_CODE_ONLY" AFTER_SHA="$SHA_APP_BUILD"

# 3. Multi-commit push to main where an earlier commit touched app/build.gradle.kts -> write enabled
assert_case "multi_commit_push_main" "true" "false" \
  env EVENT_NAME=push REF=refs/heads/main BEFORE_SHA="$SHA_CODE_ONLY" AFTER_SHA="$SHA_CODE_AFTER"

# 4. Push to main modifying gradle/wrapper/gradle-wrapper.properties -> write enabled
assert_case "wrapper_push_main" "true" "false" \
  env EVENT_NAME=push REF=refs/heads/main BEFORE_SHA="$SHA_CODE_AFTER" AFTER_SHA="$SHA_WRAPPER"

# 5. Pull request modifying app/build.gradle.kts -> still read-only
assert_case "pr_never_writes" "false" "true" \
  env EVENT_NAME=pull_request REF=refs/pull/42/merge BEFORE_SHA="$SHA_CODE_ONLY" AFTER_SHA="$SHA_APP_BUILD"

# 6. Push to non-main branch modifying app/build.gradle.kts -> still read-only
assert_case "feature_branch_never_writes" "false" "true" \
  env EVENT_NAME=push REF=refs/heads/feature/deps BEFORE_SHA="$SHA_CODE_ONLY" AFTER_SHA="$SHA_APP_BUILD"

# 7. Zero BEFORE_SHA fallback on build file commit -> write enabled
assert_case "zero_before_sha_build_commit" "true" "false" \
  env EVENT_NAME=push REF=refs/heads/main BEFORE_SHA="0000000000000000000000000000000000000000" AFTER_SHA="$SHA_APP_BUILD"

# 8. Zero BEFORE_SHA fallback on code-only commit -> read-only
assert_case "zero_before_sha_code_commit" "false" "true" \
  env EVENT_NAME=push REF=refs/heads/main BEFORE_SHA="0000000000000000000000000000000000000000" AFTER_SHA="$SHA_CODE_AFTER"

# 9. Manual workflow_dispatch refresh on main -> write enabled
assert_case "manual_refresh_main_true" "true" "false" \
  env EVENT_NAME=workflow_dispatch REF=refs/heads/main REFRESH_GRADLE_CACHE=true

# 10. Manual workflow_dispatch without refresh on main -> read-only
assert_case "manual_refresh_main_false" "false" "true" \
  env EVENT_NAME=workflow_dispatch REF=refs/heads/main REFRESH_GRADLE_CACHE=false

# 11. Manual workflow_dispatch refresh on non-main branch -> read-only
assert_case "manual_refresh_non_main" "false" "true" \
  env EVENT_NAME=workflow_dispatch REF=refs/heads/dev REFRESH_GRADLE_CACHE=true

echo "ALL should_write_gradle_cache VERIFICATION CHECKS PASSED"
