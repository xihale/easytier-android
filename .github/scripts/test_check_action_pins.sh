#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CHECK_SCRIPT="$SCRIPT_DIR/check_action_pins.sh"

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

# Case 1: valid SHA-pinned workflows, local actions, quotes, and comments must pass
CASE1="$TMP_ROOT/valid"
mkdir -p "$CASE1/.github/workflows" "$CASE1/.github/actions/my-action"
cat > "$CASE1/.github/workflows/ci.yml" <<'EOF'
name: CI
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      # - uses: actions/checkout@v4
      - uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1
      - name: Quoted double
        uses: "actions/cache@55cc8345863c7cc4c66a329aec7e433d2d1c52a9" # v6.1.0
      - name: Quoted single
        uses: 'gradle/actions/setup-gradle@e8fca55a592a1b6a1217db26eec54c8faaf5aceb'
      - name: Local composite
        uses: ./.github/actions/my-action
EOF
cat > "$CASE1/.github/actions/my-action/action.yml" <<'EOF'
name: Local Action
runs:
  using: composite
  steps:
    - uses: actions/setup-java@d1374f8ac74474200d16ef8ecee22c7ae7a51880 # v6.3.0
EOF

bash "$CHECK_SCRIPT" "$CASE1" >"$TMP_ROOT/c1.log" 2>&1
if ! grep -q "Verified 4 external action reference(s)" "$TMP_ROOT/c1.log" || ! grep -q "1 local reference(s) skipped" "$TMP_ROOT/c1.log"; then
  echo "FAIL [valid]: unexpected output"
  cat "$TMP_ROOT/c1.log"
  exit 1
fi
echo "PASS [valid]: accepted valid SHA pins and skipped local action"

# Case 2: mutable tag in workflow must fail
CASE2="$TMP_ROOT/mutable_tag"
mkdir -p "$CASE2/.github/workflows"
cat > "$CASE2/.github/workflows/jni-build.yml" <<'EOF'
jobs:
  build:
    steps:
      - name: Cache cargo-ndk
        uses: actions/cache@v6
EOF

set +e
bash "$CHECK_SCRIPT" "$CASE2" >"$TMP_ROOT/c2.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "actions/cache@v6" "$TMP_ROOT/c2.log"; then
  echo "FAIL [mutable_tag]: expected failure for actions/cache@v6"
  cat "$TMP_ROOT/c2.log"
  exit 1
fi
echo "PASS [mutable_tag]: rejected mutable tag actions/cache@v6 (exit=$RC)"

# Case 3: short SHA must fail
CASE3="$TMP_ROOT/short_sha"
mkdir -p "$CASE3/.github/workflows"
cat > "$CASE3/.github/workflows/ci.yml" <<'EOF'
jobs:
  build:
    steps:
      - uses: actions/checkout@3d3c42e5aac5
EOF

set +e
bash "$CHECK_SCRIPT" "$CASE3" >"$TMP_ROOT/c3.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "3d3c42e5aac5" "$TMP_ROOT/c3.log"; then
  echo "FAIL [short_sha]: expected failure for short SHA"
  cat "$TMP_ROOT/c3.log"
  exit 1
fi
echo "PASS [short_sha]: rejected short SHA (exit=$RC)"

# Case 4: uppercase hex SHA must fail
CASE4="$TMP_ROOT/uppercase_sha"
mkdir -p "$CASE4/.github/workflows"
cat > "$CASE4/.github/workflows/ci.yml" <<'EOF'
jobs:
  build:
    steps:
      - uses: actions/checkout@3D3C42E5AAC5BA805825DA76410C181273BA90B1
EOF

set +e
bash "$CHECK_SCRIPT" "$CASE4" >"$TMP_ROOT/c4.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "3D3C42E5AAC5BA805825DA76410C181273BA90B1" "$TMP_ROOT/c4.log"; then
  echo "FAIL [uppercase_sha]: expected failure for uppercase hex SHA"
  cat "$TMP_ROOT/c4.log"
  exit 1
fi
echo "PASS [uppercase_sha]: rejected uppercase hex SHA (exit=$RC)"

# Case 5: unpinned action inside composite action under .github/actions/** must fail
CASE5="$TMP_ROOT/unpinned_composite"
mkdir -p "$CASE5/.github/actions/nested/sub"
cat > "$CASE5/.github/actions/nested/sub/action.yml" <<'EOF'
runs:
  using: composite
  steps:
    - uses: actions/checkout@main
EOF

set +e
bash "$CHECK_SCRIPT" "$CASE5" >"$TMP_ROOT/c5.log" 2>&1
RC=$?
set -e
if [ "$RC" -eq 0 ] || ! grep -q "actions/checkout@main" "$TMP_ROOT/c5.log"; then
  echo "FAIL [unpinned_composite]: expected failure for unpinned action in composite action"
  cat "$TMP_ROOT/c5.log"
  exit 1
fi
echo "PASS [unpinned_composite]: rejected unpinned action in .github/actions/** (exit=$RC)"

echo "ALL check_action_pins VERIFICATION CHECKS PASSED"
