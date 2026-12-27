#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 1 ] || [ -z "${1:-}" ]; then
  echo "::error::check_release_tag: expected exactly one non-empty release tag argument." >&2
  exit 1
fi

TAG="$1"
SEMVER_REGEX='^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-(alpha|beta|rc)(\.(0|[1-9][0-9]*))?)?$'

if [[ ! "$TAG" =~ $SEMVER_REGEX ]]; then
  echo "::error::Invalid release tag '${TAG}': expected vMAJOR.MINOR.PATCH[-(alpha|beta|rc)[.N]] with no leading zeros." >&2
  exit 1
fi

major="${BASH_REMATCH[1]}"
minor="${BASH_REMATCH[2]}"
patch="${BASH_REMATCH[3]}"
pre_num="${BASH_REMATCH[7]:-}"

if [ "${#major}" -gt 2 ] || (( 10#$major > 20 )); then
  echo "::error::Invalid release tag '${TAG}': major version '${major}' exceeds maximum allowed value 20." >&2
  exit 1
fi

if [ "${#minor}" -gt 2 ] || (( 10#$minor > 99 )); then
  echo "::error::Invalid release tag '${TAG}': minor version '${minor}' exceeds maximum allowed value 99." >&2
  exit 1
fi

if [ "${#patch}" -gt 2 ] || (( 10#$patch > 99 )); then
  echo "::error::Invalid release tag '${TAG}': patch version '${patch}' exceeds maximum allowed value 99." >&2
  exit 1
fi

if [ -n "$pre_num" ] && { [ "${#pre_num}" -gt 2 ] || (( 10#$pre_num > 29 )); }; then
  echo "::error::Invalid release tag '${TAG}': prerelease ordinal '${pre_num}' exceeds maximum allowed value 29." >&2
  exit 1
fi

echo "Validated release tag '${TAG}'"
