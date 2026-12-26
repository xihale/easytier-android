#!/usr/bin/env bash
set -euo pipefail

usage() {
  echo "Usage: $0 [patches-dir]" >&2
}

if [ "$#" -gt 1 ]; then
  usage
  exit 2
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

(
  export LC_ALL=C
  shopt -s nullglob
  cd "$PATCHES_DIR"
  files=("UPSTREAM_REF")
  patch_files=(*.patch)
  if [ "${#patch_files[@]}" -gt 0 ]; then
    files+=("${patch_files[@]}")
  fi
  sha256sum "${files[@]}" | sha256sum | awk '{print $1}'
)
