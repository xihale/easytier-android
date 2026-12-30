#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: $0 [--upstream-ref <ref>] [patches-dir]" >&2
}

UPSTREAM_REF_OVERRIDE=""
HAS_UPSTREAM_REF_OVERRIDE=0

while [ "$#" -gt 0 ]; do
  case "$1" in
    --upstream-ref)
      if [ "$#" -lt 2 ]; then
        usage
        exit 2
      fi
      UPSTREAM_REF_OVERRIDE="$2"
      HAS_UPSTREAM_REF_OVERRIDE=1
      shift 2
      ;;
    --upstream-ref=*)
      UPSTREAM_REF_OVERRIDE="${1#--upstream-ref=}"
      HAS_UPSTREAM_REF_OVERRIDE=1
      shift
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

if [ "$#" -gt 1 ]; then
  usage
  exit 2
fi

if [ "$HAS_UPSTREAM_REF_OVERRIDE" -eq 1 ]; then
  if [ -z "$UPSTREAM_REF_OVERRIDE" ] || [[ "$UPSTREAM_REF_OVERRIDE" =~ [[:space:]] ]]; then
    echo "ERROR: Invalid --upstream-ref value: must be non-empty and contain no whitespace" >&2
    exit 2
  fi
fi

PATCHES_DIR="${1:-patches}"

if [ ! -d "$PATCHES_DIR" ]; then
  echo "ERROR: Patches directory not found: $PATCHES_DIR" >&2
  exit 1
fi

if [ ! -f "$PATCHES_DIR/UPSTREAM_REF" ]; then
  echo "ERROR: Missing $PATCHES_DIR/UPSTREAM_REF" >&2
  exit 1
fi

HASH_DIR="$PATCHES_DIR"
TMP_DIR=""
cleanup() {
  if [ -n "$TMP_DIR" ]; then
    rm -rf "$TMP_DIR"
  fi
}
trap cleanup EXIT

if [ "$HAS_UPSTREAM_REF_OVERRIDE" -eq 1 ]; then
  FILE_UPSTREAM_REF="$(tr -d '[:space:]' < "$PATCHES_DIR/UPSTREAM_REF")"
  if [ "$UPSTREAM_REF_OVERRIDE" != "$FILE_UPSTREAM_REF" ]; then
    ABS_PATCHES_DIR="$(cd "$PATCHES_DIR" && pwd)"
    TMP_DIR="$(mktemp -d)"
    printf '%s\n' "$UPSTREAM_REF_OVERRIDE" > "$TMP_DIR/UPSTREAM_REF"
    (
      shopt -s nullglob
      cd "$ABS_PATCHES_DIR"
      for patch_file in *.patch; do
        ln -s "$ABS_PATCHES_DIR/$patch_file" "$TMP_DIR/$patch_file"
      done
    )
    HASH_DIR="$TMP_DIR"
  fi
fi

(
  export LC_ALL=C
  shopt -s nullglob
  cd "$HASH_DIR"
  files=("UPSTREAM_REF")
  patch_files=(*.patch)
  if [ "${#patch_files[@]}" -gt 0 ]; then
    files+=("${patch_files[@]}")
  fi
  sha256sum "${files[@]}" | sha256sum | awk '{print $1}'
)
