#!/usr/bin/env bash
set -euo pipefail

REPO="${GITHUB_REPOSITORY:-}"
TARGET_REF="${TARGET_REF:-refs/heads/main}"
DRY_RUN="${DRY_RUN:-false}"
KEEP_PER_GROUP="${KEEP_PER_GROUP:-1}"
KEEP_SHARED_DEPS="${KEEP_SHARED_DEPS:-2}"

if [ -z "$REPO" ]; then
  echo "prune_gradle_caches: GITHUB_REPOSITORY must be set (owner/repo)." >&2
  exit 1
fi

if ! [[ "$KEEP_PER_GROUP" =~ ^[1-9][0-9]*$ ]]; then
  echo "prune_gradle_caches: KEEP_PER_GROUP must be a positive integer (got '${KEEP_PER_GROUP}')." >&2
  exit 1
fi

if ! [[ "$KEEP_SHARED_DEPS" =~ ^[1-9][0-9]*$ ]]; then
  echo "prune_gradle_caches: KEEP_SHARED_DEPS must be a positive integer (got '${KEEP_SHARED_DEPS}')." >&2
  exit 1
fi

encoded_ref="${TARGET_REF//\//%2F}"
caches_json="$(gh api --paginate "/repos/${REPO}/actions/caches?ref=${encoded_ref}&per_page=100" | jq -s '[.[].actions_caches[]?]')"

plan_json="$(printf '%s' "$caches_json" | jq \
  --arg target_ref "$TARGET_REF" \
  --argjson keep_default "$KEEP_PER_GROUP" \
  --argjson keep_shared_deps "$KEEP_SHARED_DEPS" '
  def cache_group:
    if test("\\|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$") then
      sub("\\|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"; "")
    elif test("\\|[0-9a-fA-F]{7,}$") then
      sub("\\|[0-9a-fA-F]{7,}$"; "")
    elif test("-[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$") then
      sub("-[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"; "")
    elif test("-[0-9a-fA-F]{7,}$") then
      sub("-[0-9a-fA-F]{7,}$"; "")
    else
      .
    end;

  def keep_limit($group):
    if ($group | test("^gradle-dependencies-v[0-9]+$")) then
      $keep_shared_deps
    else
      $keep_default
    end;

  . as $all
  | ($all | map(select(.ref == $target_ref and ((.key // "") | startswith("gradle-"))))) as $gradle
  | ($all | map(select(.ref == $target_ref and (((.key // "") | startswith("gradle-")) | not)))) as $protected
  | ($gradle
      | map(. + {group: (.key | cache_group)})
      | group_by(.group)
      | map(
          sort_by([(.created_at // ""), (.last_accessed_at // ""), (.id // 0)])
          | reverse
          | .[0].group as $g
          | keep_limit($g) as $limit
          | {
              group: $g,
              keep: .[:$limit],
              delete: .[$limit:]
            }
        )
    ) as $groups
  | {
      total_on_ref: (($gradle | length) + ($protected | length)),
      protected_count: ($protected | length),
      gradle_keep: ($groups | map(.keep[]) ),
      gradle_delete: ($groups | map(.delete[]) )
    }
')"

total_on_ref="$(printf '%s' "$plan_json" | jq -r '.total_on_ref')"
protected_count="$(printf '%s' "$plan_json" | jq -r '.protected_count')"
keep_count="$(printf '%s' "$plan_json" | jq -r '.gradle_keep | length')"
delete_count="$(printf '%s' "$plan_json" | jq -r '.gradle_delete | length')"
freed_bytes="$(printf '%s' "$plan_json" | jq -r '[.gradle_delete[].size_in_bytes // 0] | add // 0')"

echo "prune_gradle_caches: ref=${TARGET_REF} total=${total_on_ref} protected_non_gradle=${protected_count} keep_gradle=${keep_count} delete_gradle=${delete_count} reclaimable_bytes=${freed_bytes}"

deleted=0
skipped_not_found=0
failed=0

while IFS=$'\t' read -r cache_id cache_key cache_size cache_created; do
  [ -z "$cache_id" ] && continue

  # Defense-in-depth: strictly refuse to delete any non-gradle-* cache key.
  if [[ "$cache_key" != gradle-* ]]; then
    echo "prune_gradle_caches: refusing to delete non-gradle cache id=${cache_id} key=${cache_key}" >&2
    exit 1
  fi

  if [ "$DRY_RUN" = "true" ]; then
    echo "[dry-run] Would delete id=${cache_id} key=${cache_key} size=${cache_size} created_at=${cache_created}"
    continue
  fi

  echo "Deleting superseded cache id=${cache_id} key=${cache_key} size=${cache_size} created_at=${cache_created}"
  if err_out="$(gh api -X DELETE "/repos/${REPO}/actions/caches/${cache_id}" 2>&1)"; then
    deleted=$((deleted + 1))
  elif printf '%s' "$err_out" | grep -qiE '404|not found'; then
    echo "Warning: cache id=${cache_id} already absent (404), continuing." >&2
    skipped_not_found=$((skipped_not_found + 1))
  else
    echo "Error deleting cache id=${cache_id}: ${err_out}" >&2
    failed=$((failed + 1))
  fi
done < <(printf '%s' "$plan_json" | jq -r '.gradle_delete[] | [(.id | tostring), .key, ((.size_in_bytes // 0) | tostring), (.created_at // "")] | @tsv')

echo "prune_gradle_caches: completed deleted=${deleted} already_absent=${skipped_not_found} failed=${failed}"

if [ "$failed" -ne 0 ]; then
  exit 1
fi
