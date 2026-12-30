#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CHECK_SCRIPT="$SCRIPT_DIR/check_workflow_timeouts.sh"

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

# Case 1: valid runner jobs (including inline comments) and reusable workflow caller must pass
CASE1="$TMP_ROOT/valid"
mkdir -p "$CASE1/.github/workflows"
cat > "$CASE1/.github/workflows/ci.yml" <<'EOF'
name: CI
on: [push]
jobs:
  build:
    runs-on: ubuntu-latest
    timeout-minutes: 15 # explicit timeout
    steps:
      - name: Run step
        timeout-minutes: 5
        run: echo "ok"
  deploy:
    needs: build
    runs-on: ubuntu-latest
    timeout-minutes: 10
    steps:
      - run: echo "deploy"
  reusable-call:
    uses: ./.github/workflows/reusable.yml
    with:
      env: prod
EOF

bash "$CHECK_SCRIPT" "$CASE1" >"$TMP_ROOT/c1.log" 2>&1
if ! grep -q "Verified 2 workflow job(s)" "$TMP_ROOT/c1.log" || ! grep -q "1 reusable caller job(s) skipped" "$TMP_ROOT/c1.log"; then
  echo "FAIL [valid]: unexpected output"
  cat "$TMP_ROOT/c1.log"
  exit 1
fi
echo "PASS [valid]: accepted valid job timeouts and skipped reusable caller job"

# Case 2: job missing timeout-minutes must fail
CASE2="$TMP_ROOT/missing_timeout"
mkdir -p "$CASE2/.github/workflows"
cat > "$CASE2/.github/workflows/jni-build.yml" <<'EOF'
name: JNI Build
jobs:
  build:
    runs-on: ubuntu-latest
    timeout-minutes: 60
    steps:
      - run: echo "build"
  update-lockfile:
    needs: build
    runs-on: ubuntu-latest
    steps:
      - run: echo "update"
EOF

set +e
bash "$CHECK_SCRIPT" "$CASE2" >"$TMP_ROOT/c2.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "::error file=.github/workflows/jni-build.yml,line=8::Job 'update-lockfile'" "$TMP_ROOT/c2.log"; then
  echo "FAIL [missing_timeout]: expected failure for update-lockfile"
  cat "$TMP_ROOT/c2.log"
  exit 1
fi
echo "PASS [missing_timeout]: rejected job omitting timeout-minutes (exit=$RC)"

# Case 3: commented-out timeout-minutes must fail
CASE3="$TMP_ROOT/commented_timeout"
mkdir -p "$CASE3/.github/workflows"
cat > "$CASE3/.github/workflows/ci.yml" <<'EOF'
jobs:
  build:
    runs-on: ubuntu-latest
    # timeout-minutes: 10
    steps:
      - run: echo "build"
EOF

set +e
bash "$CHECK_SCRIPT" "$CASE3" >"$TMP_ROOT/c3.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "Job 'build' must declare a positive integer timeout-minutes" "$TMP_ROOT/c3.log"; then
  echo "FAIL [commented_timeout]: expected failure for commented-out timeout-minutes"
  cat "$TMP_ROOT/c3.log"
  exit 1
fi
echo "PASS [commented_timeout]: rejected commented-out timeout-minutes (exit=$RC)"

# Case 4: zero timeout-minutes must fail
CASE4="$TMP_ROOT/zero_timeout"
mkdir -p "$CASE4/.github/workflows"
cat > "$CASE4/.github/workflows/ci.yml" <<'EOF'
jobs:
  build:
    runs-on: ubuntu-latest
    timeout-minutes: 0
    steps:
      - run: echo "build"
EOF

set +e
bash "$CHECK_SCRIPT" "$CASE4" >"$TMP_ROOT/c4.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "::error file=.github/workflows/ci.yml,line=4::Job 'build' has invalid timeout-minutes: '0'" "$TMP_ROOT/c4.log"; then
  echo "FAIL [zero_timeout]: expected failure for timeout-minutes: 0"
  cat "$TMP_ROOT/c4.log"
  exit 1
fi
echo "PASS [zero_timeout]: rejected zero timeout-minutes (exit=$RC)"

# Case 5: non-integer timeout-minutes (float, string, negative, empty) must fail
CASE5="$TMP_ROOT/non_integer"
mkdir -p "$CASE5/.github/workflows"
cat > "$CASE5/.github/workflows/ci.yaml" <<'EOF'
jobs:
  float-job:
    runs-on: ubuntu-latest
    timeout-minutes: 10.5
    steps:
      - run: echo "a"
  string-job:
    runs-on: ubuntu-latest
    timeout-minutes: ten
    steps:
      - run: echo "b"
  negative-job:
    runs-on: ubuntu-latest
    timeout-minutes: -5
    steps:
      - run: echo "c"
  empty-job:
    runs-on: ubuntu-latest
    timeout-minutes:
    steps:
      - run: echo "d"
EOF

set +e
bash "$CHECK_SCRIPT" "$CASE5" >"$TMP_ROOT/c5.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] \
  || ! grep -q "Job 'float-job' has invalid timeout-minutes: '10.5'" "$TMP_ROOT/c5.log" \
  || ! grep -q "Job 'string-job' has invalid timeout-minutes: 'ten'" "$TMP_ROOT/c5.log" \
  || ! grep -q "Job 'negative-job' has invalid timeout-minutes: '-5'" "$TMP_ROOT/c5.log" \
  || ! grep -q "Job 'empty-job' has invalid timeout-minutes: ''" "$TMP_ROOT/c5.log"; then
  echo "FAIL [non_integer]: expected failure for all non-integer timeout-minutes values"
  cat "$TMP_ROOT/c5.log"
  exit 1
fi
echo "PASS [non_integer]: rejected float, string, negative, and empty timeout-minutes (exit=$RC)"

# Case 6: step-level timeout-minutes must not satisfy job-level requirement
CASE6="$TMP_ROOT/step_level_only"
mkdir -p "$CASE6/.github/workflows"
cat > "$CASE6/.github/workflows/ci.yml" <<'EOF'
jobs:
  step-nested:
    runs-on: ubuntu-latest
    steps:
      - name: Run tests
        timeout-minutes: 10
        run: echo "test"
  step-compact:
    runs-on: ubuntu-latest
    steps:
    - timeout-minutes: 10
      run: echo "test"
EOF

set +e
bash "$CHECK_SCRIPT" "$CASE6" >"$TMP_ROOT/c6.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] \
  || ! grep -q "Job 'step-nested' must declare a positive integer timeout-minutes" "$TMP_ROOT/c6.log" \
  || ! grep -q "Job 'step-compact' must declare a positive integer timeout-minutes" "$TMP_ROOT/c6.log"; then
  echo "FAIL [step_level_only]: expected failure when only step-level timeout-minutes is declared"
  cat "$TMP_ROOT/c6.log"
  exit 1
fi
echo "PASS [step_level_only]: rejected jobs with only step-level timeout-minutes (exit=$RC)"

# Case 7: reusable workflow caller job without runs-on is skipped cleanly
CASE7="$TMP_ROOT/reusable_caller"
mkdir -p "$CASE7/.github/workflows"
cat > "$CASE7/.github/workflows/caller.yml" <<'EOF'
name: Caller
jobs:
  call-external:
    uses: org/repo/.github/workflows/reusable.yml@3d3c42e5aac5ba805825da76410c181273ba90b1
    secrets: inherit
  call-local:
    uses: ./.github/workflows/local.yml
EOF

bash "$CHECK_SCRIPT" "$CASE7" >"$TMP_ROOT/c7.log" 2>&1
if ! grep -q "Verified 0 workflow job(s)" "$TMP_ROOT/c7.log" || ! grep -q "2 reusable caller job(s) skipped" "$TMP_ROOT/c7.log"; then
  echo "FAIL [reusable_caller]: expected reusable caller jobs to be skipped"
  cat "$TMP_ROOT/c7.log"
  exit 1
fi
echo "PASS [reusable_caller]: skipped reusable workflow caller jobs cleanly"

echo "ALL check_workflow_timeouts VERIFICATION CHECKS PASSED"
