#!/usr/bin/env bash
set -euo pipefail

error() {
  if [ "${GITHUB_ACTIONS:-}" = "true" ]; then
    printf '::error::%s\n' "$*" >&2
  else
    printf 'ERROR: %s\n' "$*" >&2
  fi
}

usage() {
  echo "Usage: $0 <upstream-dir> [patches-dir]" >&2
  echo "       $0 --names-only [patches-dir]" >&2
}

NAMES_ONLY=false
if [ "${1:-}" = "--names-only" ]; then
  if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    usage
    exit 2
  fi
  NAMES_ONLY=true
  UPSTREAM_DIR=""
  PATCHES_DIR="${2:-patches}"
else
  if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    usage
    exit 2
  fi
  UPSTREAM_DIR="$1"
  PATCHES_DIR="${2:-patches}"
fi

if [ "$NAMES_ONLY" = "false" ] && [ ! -d "$UPSTREAM_DIR" ]; then
  error "Upstream checkout directory not found: $UPSTREAM_DIR"
  exit 1
fi

if [ ! -d "$PATCHES_DIR" ]; then
  error "Patches directory not found: $PATCHES_DIR"
  exit 1
fi

PATCHES_DIR="$(cd "$PATCHES_DIR" && pwd)"

export LC_ALL=C
shopt -s nullglob
patches=("$PATCHES_DIR"/*.patch)

if [ ${#patches[@]} -eq 0 ]; then
  echo "No patches found in $PATCHES_DIR; skipping."
  exit 0
fi

# Pass 1: Validate four-digit numeric naming rule and prefix uniqueness before applying.
prev_prefix=""
prev_name=""
for p in "${patches[@]}"; do
  name="$(basename "$p")"
  if [[ ! "$name" =~ ^([0-9]{4})-.*\.patch$ ]]; then
    error "Invalid patch filename '$name': must match ^[0-9]{4}-.*\\.patch\$ (e.g. 0001-description.patch)"
    exit 1
  fi
  prefix="${BASH_REMATCH[1]}"
  if [ "$prefix" = "$prev_prefix" ]; then
    error "Duplicate patch prefix '$prefix': '$name' collides with '$prev_name'"
    exit 1
  fi
  prev_prefix="$prefix"
  prev_name="$name"
done

if [ "$NAMES_ONLY" = "true" ]; then
  echo "Verified ${#patches[@]} patch filename(s) cleanly."
  exit 0
fi

# Pass 2: Sequentially check and apply each patch in lexicographical order.
for p in "${patches[@]}"; do
  name="$(basename "$p")"
  echo "Checking $name"
  if ! git -C "$UPSTREAM_DIR" apply --check --whitespace=nowarn "$p"; then
    error "Patch failed to apply cleanly: $name"
    exit 1
  fi
  echo "Applying $name"
  git -C "$UPSTREAM_DIR" apply --whitespace=nowarn "$p"
done

echo "Verified and applied ${#patches[@]} patch(es) cleanly."
