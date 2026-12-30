#!/usr/bin/env bash
set -euo pipefail

DEFAULT_REQUIRED_SYMBOLS=(
  "Java_com_easytier_jni_EasyTierJNI_setTunFd"
  "Java_com_easytier_jni_EasyTierJNI_refreshStunInfo"
  "Java_com_easytier_jni_EasyTierJNI_parseConfig"
  "Java_com_easytier_jni_EasyTierJNI_runNetworkInstance"
  "Java_com_easytier_jni_EasyTierJNI_startConfigServerClient"
  "Java_com_easytier_jni_EasyTierJNI_stopConfigServerClient"
  "Java_com_easytier_jni_EasyTierJNI_isConfigServerClientConnected"
  "Java_com_easytier_jni_EasyTierJNI_retainNetworkInstance"
  "Java_com_easytier_jni_EasyTierJNI_collectNetworkInfos"
  "Java_com_easytier_jni_EasyTierJNI_listInstances"
  "Java_com_easytier_jni_EasyTierJNI_callJsonRpc"
  "Java_com_easytier_jni_EasyTierJNI_getLastError"
)

error() {
  if [ "${GITHUB_ACTIONS:-}" = "true" ]; then
    printf '::error::%s\n' "$*" >&2
  else
    printf 'ERROR: %s\n' "$*" >&2
  fi
}

usage() {
  echo "Usage: $0 [--label <name>] <so-file> [symbol ...]" >&2
}

DISPLAY_NAME=""
while [ "$#" -gt 0 ]; do
  case "$1" in
    --label)
      if [ "$#" -lt 2 ] || [ -z "$2" ]; then
        usage
        exit 2
      fi
      DISPLAY_NAME="$2"
      shift 2
      ;;
    --)
      shift
      break
      ;;
    -*)
      usage
      exit 2
      ;;
    *)
      break
      ;;
  esac
done

if [ "$#" -lt 1 ]; then
  usage
  exit 2
fi

SO_FILE="$1"
shift

if [ -z "$SO_FILE" ]; then
  usage
  exit 2
fi

DISPLAY_NAME="${DISPLAY_NAME:-$(basename "$SO_FILE")}"

if [ "$#" -gt 0 ]; then
  REQUIRED_SYMBOLS=("$@")
else
  REQUIRED_SYMBOLS=("${DEFAULT_REQUIRED_SYMBOLS[@]}")
fi

for sym in "${REQUIRED_SYMBOLS[@]}"; do
  if [ -z "$sym" ]; then
    error "Symbol name must not be empty"
    exit 2
  fi
done

if [ ! -f "$SO_FILE" ]; then
  error "Shared library not found: $SO_FILE"
  exit 1
fi

if ! command -v readelf >/dev/null 2>&1; then
  error "缺少 readelf 工具，无法校验 ${DISPLAY_NAME} 的导出 JNI 符号"
  exit 1
fi

if ! dyn_syms="$(readelf --dyn-syms --wide "$SO_FILE" 2>/dev/null)"; then
  error "${DISPLAY_NAME} 不是合法的 ELF 共享库，无法校验导出 JNI 符号"
  exit 1
fi

for sym in "${REQUIRED_SYMBOLS[@]}"; do
  if ! printf '%s\n' "$dyn_syms" | awk -v sym="$sym" '
    $1 ~ /^[0-9]+:$/ && ($5 == "GLOBAL" || $5 == "WEAK") && $7 != "UND" {
      name = $8
      sub(/@.*/, "", name)
      if (name == sym) { found = 1; exit 0 }
    }
    END { exit (found ? 0 : 1) }
  '; then
    error "${DISPLAY_NAME} 缺少必需的导出 JNI 符号: ${sym}（JNI 二进制版本可能过旧，请重新运行 jni-build.yml）"
    exit 1
  fi
  echo "JNI 导出符号校验通过: ${DISPLAY_NAME} -> ${sym}"
done
