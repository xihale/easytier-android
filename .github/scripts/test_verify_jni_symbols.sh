#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
VERIFY_SCRIPT="$SCRIPT_DIR/verify-jni-symbols.sh"

TMP_ROOT="$(mktemp -d)"
cleanup() {
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

assert_pass() {
  local label="$1"
  local expected_msg="$2"
  shift 2
  local log="$TMP_ROOT/${label}.log"

  if ! bash "$VERIFY_SCRIPT" "$@" >"$log" 2>&1; then
    echo "FAIL [${label}]: expected success"
    cat "$log"
    exit 1
  fi
  if [ -n "$expected_msg" ] && ! grep -Fq -- "$expected_msg" "$log"; then
    echo "FAIL [${label}]: expected output to contain '${expected_msg}'"
    cat "$log"
    exit 1
  fi
  echo "PASS [${label}]"
}

assert_fail() {
  local label="$1"
  local expected_rc="$2"
  local expected_msg="$3"
  shift 3
  local log="$TMP_ROOT/${label}.log"
  local rc

  set +e
  bash "$VERIFY_SCRIPT" "$@" >"$log" 2>&1
  rc=$?
  set -e

  if [ "$rc" -ne "$expected_rc" ]; then
    echo "FAIL [${label}]: expected exit=${expected_rc}, got exit=${rc}"
    cat "$log"
    exit 1
  fi
  if [ -n "$expected_msg" ] && ! grep -Fq -- "$expected_msg" "$log"; then
    echo "FAIL [${label}]: expected output to contain '${expected_msg}'"
    cat "$log"
    exit 1
  fi
  echo "PASS [${label}] (exit=${rc})"
}

# Build minimal real ELF shared libraries for symbol verification tests.
VALID_SO="$TMP_ROOT/valid.so"
MISSING_DEFAULT_SO="$TMP_ROOT/missing_default.so"
MISSING_ONE_DEFAULT_SO="$TMP_ROOT/missing_one_default.so"
LOCAL_AND_UND_SO="$TMP_ROOT/local_and_und.so"
WEAK_SO="$TMP_ROOT/weak.so"
NOT_ELF="$TMP_ROOT/not_elf.so"

cc -shared -fPIC -x c - -o "$VALID_SO" <<'C'
int Java_com_easytier_jni_EasyTierJNI_setTunFd(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_refreshStunInfo(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_parseConfig(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_runNetworkInstance(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_startConfigServerClient(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_stopConfigServerClient(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_isConfigServerClientConnected(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_retainNetworkInstance(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_collectNetworkInfos(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_listInstances(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_callJsonRpc(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_getLastError(void) { return 0; }
C

cc -shared -fPIC -x c - -o "$MISSING_DEFAULT_SO" <<'C'
int Java_com_easytier_jni_EasyTierJNI_getLastError(void) { return 0; }
C

cc -shared -fPIC -x c - -o "$MISSING_ONE_DEFAULT_SO" <<'C'
int Java_com_easytier_jni_EasyTierJNI_setTunFd(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_refreshStunInfo(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_parseConfig(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_runNetworkInstance(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_startConfigServerClient(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_stopConfigServerClient(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_isConfigServerClientConnected(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_retainNetworkInstance(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_collectNetworkInfos(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_listInstances(void) { return 0; }
int Java_com_easytier_jni_EasyTierJNI_getLastError(void) { return 0; }
C

cc -shared -fPIC -x c - -o "$LOCAL_AND_UND_SO" <<'C'
extern int Java_com_easytier_jni_EasyTierJNI_refreshStunInfo(void);
static int Java_com_easytier_jni_EasyTierJNI_localOnly(void) { return 1; }
int caller_fn(void) {
  return Java_com_easytier_jni_EasyTierJNI_refreshStunInfo() + Java_com_easytier_jni_EasyTierJNI_localOnly();
}
C

cc -shared -fPIC -x c - -o "$WEAK_SO" <<'C'
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_setTunFd(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_refreshStunInfo(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_parseConfig(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_runNetworkInstance(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_startConfigServerClient(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_stopConfigServerClient(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_isConfigServerClientConnected(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_retainNetworkInstance(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_collectNetworkInfos(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_listInstances(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_callJsonRpc(void) { return 0; }
__attribute__((weak)) int Java_com_easytier_jni_EasyTierJNI_getLastError(void) { return 0; }
C

printf 'not an elf binary\n' > "$NOT_ELF"

# 1. Invalid CLI arguments
assert_fail "cli_no_args" 2 "Usage:"
assert_fail "cli_unknown_option" 2 "Usage:" --unknown "$VALID_SO"
assert_fail "cli_label_missing_arg" 2 "Usage:" --label
assert_fail "cli_empty_symbol" 2 "Symbol name must not be empty" "$VALID_SO" ""

# 2. Missing file and non-ELF file
assert_fail "missing_so_file" 1 "Shared library not found" "$TMP_ROOT/does_not_exist.so"
assert_fail "not_elf_file" 1 "不是合法的 ELF 共享库" "$NOT_ELF"

# 3. Default required symbol check
assert_pass "default_symbol_present" "JNI 导出符号校验通过: valid.so -> Java_com_easytier_jni_EasyTierJNI_getLastError" \
  "$VALID_SO"
assert_fail "default_symbol_missing" 1 "缺少必需的导出 JNI 符号: Java_com_easytier_jni_EasyTierJNI_setTunFd" \
  "$MISSING_DEFAULT_SO"
assert_fail "default_symbol_missing_one" 1 "缺少必需的导出 JNI 符号: Java_com_easytier_jni_EasyTierJNI_callJsonRpc" \
  "$MISSING_ONE_DEFAULT_SO"

# 4. Explicit symbol overrides (single and multiple)
assert_pass "explicit_single_symbol_pass" "JNI 导出符号校验通过: missing_default.so -> Java_com_easytier_jni_EasyTierJNI_getLastError" \
  "$MISSING_DEFAULT_SO" "Java_com_easytier_jni_EasyTierJNI_getLastError"
assert_pass "explicit_multiple_symbols_pass" "JNI 导出符号校验通过: valid.so -> Java_com_easytier_jni_EasyTierJNI_getLastError" \
  "$VALID_SO" "Java_com_easytier_jni_EasyTierJNI_refreshStunInfo" "Java_com_easytier_jni_EasyTierJNI_getLastError"
assert_fail "explicit_multiple_symbols_one_missing" 1 "缺少必需的导出 JNI 符号: Java_com_easytier_jni_EasyTierJNI_nonexistent" \
  "$VALID_SO" "Java_com_easytier_jni_EasyTierJNI_refreshStunInfo" "Java_com_easytier_jni_EasyTierJNI_nonexistent"

# 5. Undefined (UND) and non-exported (LOCAL) symbols must be rejected; WEAK must be accepted
assert_fail "reject_undefined_symbol" 1 "缺少必需的导出 JNI 符号: Java_com_easytier_jni_EasyTierJNI_refreshStunInfo" \
  "$LOCAL_AND_UND_SO" "Java_com_easytier_jni_EasyTierJNI_refreshStunInfo"
assert_fail "reject_local_symbol" 1 "缺少必需的导出 JNI 符号: Java_com_easytier_jni_EasyTierJNI_localOnly" \
  "$LOCAL_AND_UND_SO" "Java_com_easytier_jni_EasyTierJNI_localOnly"
assert_pass "accept_weak_symbol" "JNI 导出符号校验通过: weak.so -> Java_com_easytier_jni_EasyTierJNI_getLastError" \
  "$WEAK_SO"

# 6. --label overrides display name in output and errors
assert_pass "label_pass" "JNI 导出符号校验通过: libeasytier_android_jni-arm64-v8a.so -> Java_com_easytier_jni_EasyTierJNI_getLastError" \
  --label "libeasytier_android_jni-arm64-v8a.so" "$VALID_SO"
assert_fail "label_fail" 1 "libeasytier_android_jni-arm64-v8a.so 缺少必需的导出 JNI 符号: Java_com_easytier_jni_EasyTierJNI_setTunFd" \
  --label "libeasytier_android_jni-arm64-v8a.so" "$MISSING_DEFAULT_SO"

# 7. GitHub Actions error annotation formatting
GHA_LOG="$TMP_ROOT/gha_error.log"
set +e
GITHUB_ACTIONS=true bash "$VERIFY_SCRIPT" "$MISSING_DEFAULT_SO" >"$GHA_LOG" 2>&1
GHA_RC=$?
set -e
if [ "$GHA_RC" -ne 1 ] || ! grep -Fq -- "::error::missing_default.so 缺少必需的导出 JNI 符号: Java_com_easytier_jni_EasyTierJNI_setTunFd" "$GHA_LOG"; then
  echo "FAIL [github_actions_error_format]: expected exit=1 and ::error:: annotation (got exit=${GHA_RC})"
  cat "$GHA_LOG"
  exit 1
fi
echo "PASS [github_actions_error_format]"

# 8. Missing readelf in PATH fails cleanly
NO_READELF_BIN="$TMP_ROOT/no_readelf_bin"
mkdir -p "$NO_READELF_BIN"
for cmd in bash basename; do
  ln -s "$(command -v "$cmd")" "$NO_READELF_BIN/$cmd"
done
NO_READELF_LOG="$TMP_ROOT/no_readelf.log"
set +e
env -i PATH="$NO_READELF_BIN" bash "$VERIFY_SCRIPT" "$VALID_SO" >"$NO_READELF_LOG" 2>&1
NO_READELF_RC=$?
set -e
if [ "$NO_READELF_RC" -ne 1 ] || ! grep -Fq -- "缺少 readelf 工具" "$NO_READELF_LOG"; then
  echo "FAIL [missing_readelf]: expected exit=1 and missing readelf message (got exit=${NO_READELF_RC})"
  cat "$NO_READELF_LOG"
  exit 1
fi
echo "PASS [missing_readelf]"

# 9. DEFAULT_REQUIRED_SYMBOLS must stay in sync with EasyTierJNI.kt external fun declarations
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
EASYTIER_JNI_KT="$REPO_ROOT/app/src/main/java/com/easytier/jni/EasyTierJNI.kt"
EXPECTED_SYMS_FILE="$TMP_ROOT/expected_jni_symbols.txt"
ACTUAL_SYMS_FILE="$TMP_ROOT/actual_jni_symbols.txt"

awk '
  /^[[:space:]]*(\/\/|\/\*|\*)/ { next }
  /(^|[[:space:]])external[[:space:]]+fun[[:space:]]+[A-Za-z0-9_]+[[:space:]]*\(/ {
    line = $0
    sub(/^.*external[[:space:]]+fun[[:space:]]+/, "", line)
    sub(/[[:space:]]*\(.*$/, "", line)
    print "Java_com_easytier_jni_EasyTierJNI_" line
  }
' "$EASYTIER_JNI_KT" > "$EXPECTED_SYMS_FILE"

awk '
  /^DEFAULT_REQUIRED_SYMBOLS=\(/ { in_arr = 1; next }
  in_arr && /^\)/ { in_arr = 0; next }
  in_arr && /"[^"]+"/ {
    line = $0
    sub(/^[^"]*"/, "", line)
    sub(/".*$/, "", line)
    print line
  }
' "$VERIFY_SCRIPT" > "$ACTUAL_SYMS_FILE"

if [ ! -s "$EXPECTED_SYMS_FILE" ] || ! diff -u "$EXPECTED_SYMS_FILE" "$ACTUAL_SYMS_FILE" >"$TMP_ROOT/sync.diff"; then
  echo "FAIL [default_symbols_sync_with_kotlin]: DEFAULT_REQUIRED_SYMBOLS in verify-jni-symbols.sh does not match EasyTierJNI.kt external fun declarations"
  cat "$TMP_ROOT/sync.diff" 2>/dev/null || true
  exit 1
fi
echo "PASS [default_symbols_sync_with_kotlin] ($(wc -l < "$ACTUAL_SYMS_FILE" | tr -d '[:space:]') symbols)"

echo "ALL verify-jni-symbols VERIFICATION CHECKS PASSED"
