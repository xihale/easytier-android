#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ACTION_YML="$SCRIPT_DIR/action.yml"

TMP_ROOT="$(mktemp -d)"
SERVER_PID=""
cleanup() {
  if [ -n "$SERVER_PID" ]; then
    kill "$SERVER_PID" 2>/dev/null || true
    wait "$SERVER_PID" 2>/dev/null || true
  fi
  rm -rf "$TMP_ROOT"
}
trap cleanup EXIT

EXTRACTED_SCRIPT="$TMP_ROOT/fetch_jni_step.sh"

# Extract the bash `run: |` block directly from action.yml so we test the exact script.
python3 - "$ACTION_YML" "$EXTRACTED_SCRIPT" <<'PY'
import sys

action_yml, out_path = sys.argv[1], sys.argv[2]
with open(action_yml, "r", encoding="utf-8") as f:
    lines = f.readlines()

in_run = False
base_indent = None
extracted = []
for line in lines:
    if not in_run:
        if line.strip() == "run: |":
            in_run = True
        continue
    if line.strip() == "":
        extracted.append("\n")
        continue
    indent = len(line) - len(line.lstrip(" "))
    if base_indent is None:
        base_indent = indent
    if indent < base_indent:
        break
    extracted.append(line[base_indent:])

if not extracted:
    raise SystemExit("Failed to extract run block from action.yml")

with open(out_path, "w", encoding="utf-8") as f:
    f.write("#!/usr/bin/env bash\n")
    f.writelines(extracted)
PY
chmod +x "$EXTRACTED_SCRIPT"

PORT_FILE="$TMP_ROOT/port"
CONFIG_FILE="$TMP_ROOT/server_config.json"
echo '{}' > "$CONFIG_FILE"

python3 - "$PORT_FILE" "$CONFIG_FILE" <<'PY' &
import hashlib
import http.server
import json
import socketserver
import sys

port_file, config_file = sys.argv[1], sys.argv[2]

class MockHandler(http.server.BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        pass

    def do_GET(self):
        with open(config_file, "r", encoding="utf-8") as f:
            cfg = json.load(f)

        routes = cfg.get("routes", {})
        if self.path not in routes:
            self.send_response(404)
            self.end_headers()
            self.wfile.write(b'{"message":"Not Found"}')
            return

        entry = routes[self.path]
        status = entry.get("status", 200)
        content_type = entry.get("content_type", "application/json")
        if "body_file" in entry:
            with open(entry["body_file"], "rb") as bf:
                payload = bf.read()
        else:
            body = entry.get("body", "")
            if isinstance(body, (dict, list)):
                payload = json.dumps(body).encode("utf-8")
            else:
                payload = body.encode("utf-8")

        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

class ReusableTCPServer(socketserver.TCPServer):
    allow_reuse_address = True

with ReusableTCPServer(("127.0.0.1", 0), MockHandler) as httpd:
    port = httpd.server_address[1]
    with open(port_file, "w", encoding="utf-8") as f:
        f.write(str(port))
    httpd.serve_forever()
PY
SERVER_PID=$!

for _ in $(seq 1 50); do
  if [ -s "$PORT_FILE" ]; then
    break
  fi
  sleep 0.1
done

PORT="$(cat "$PORT_FILE")"
BASE_URL="http://127.0.0.1:$PORT"

REPO_ROOT="$(cd "$SCRIPT_DIR/../../.." && pwd)"
COMPUTE_PATCHES_SCRIPT="$REPO_ROOT/.github/scripts/compute-patches-sha256.sh"

# Build minimal real ELF shared libraries for testing symbol export verification.
VALID_SO_FILE="$TMP_ROOT/valid.so"
MISSING_SYM_SO_FILE="$TMP_ROOT/missing_sym.so"
cc -shared -fPIC -x c - -o "$VALID_SO_FILE" <<'C'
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
cc -shared -fPIC -x c - -o "$MISSING_SYM_SO_FILE" <<'C'
int Java_com_easytier_jni_EasyTierJNI_getLastError(void) { return 0; }
C

VALID_SHA256="$(sha256sum "$VALID_SO_FILE" | awk '{print $1}')"
MISSING_SYM_SHA256="$(sha256sum "$MISSING_SYM_SO_FILE" | awk '{print $1}')"
UNVERIFIED_BYTES="INERT_UNVERIFIED_JNI_MARKER_BYTES"
EMPTY_SHA256="$(printf '' | sha256sum | awk '{print $1}')"

# Create a deterministic temporary patches directory fixture.
FIXTURE_PATCHES="$TMP_ROOT/patches_fixture"
mkdir -p "$FIXTURE_PATCHES"
printf '164e2db6aecd13117d840821d5b889b51cb7c463\n' > "$FIXTURE_PATCHES/UPSTREAM_REF"
printf 'diff --git a/a b/a\n' > "$FIXTURE_PATCHES/0001-first.patch"
printf 'diff --git a/b b/b\n' > "$FIXTURE_PATCHES/0002-second.patch"
FIXTURE_PATCHES_SHA256="$(bash "$COMPUTE_PATCHES_SCRIPT" "$FIXTURE_PATCHES")"

DRIFTED_PATCHES="$TMP_ROOT/patches_drifted"
cp -R "$FIXTURE_PATCHES" "$DRIFTED_PATCHES"
printf 'diff --git a/c b/c\n' > "$DRIFTED_PATCHES/0003-drifted.patch"
DRIFTED_PATCHES_SHA256="$(bash "$COMPUTE_PATCHES_SCRIPT" "$DRIFTED_PATCHES")"

run_case() {
  local name="$1"
  local workdir="$TMP_ROOT/case_$name"
  mkdir -p "$workdir"
  shift
  (
    cd "$workdir"
    env -i \
      PATH="$PATH" \
      HOME="$HOME" \
      GITHUB_API_URL="$BASE_URL" \
      JNI_PATCHES_DIR="$FIXTURE_PATCHES" \
      JNI_SCRIPTS_DIR="$REPO_ROOT/.github/scripts" \
      "$@" \
      bash "$EXTRACTED_SCRIPT"
  )
}

# Case 1: Unpinned tag + HTTP 404 for .sha256 must fail closed and never stage unverified bytes
cat > "$CONFIG_FILE" <<JSON
{
  "routes": {
    "/repos/xihale/easytier-android/releases?per_page=100": {
      "status": 200,
      "body": [{"tag_name": "jni-unpinned-test"}]
    },
    "/repos/xihale/easytier-android/releases/tags/jni-unpinned-test": {
      "status": 200,
      "body": {
        "tag_name": "jni-unpinned-test",
        "assets": [
          {
            "name": "libeasytier_android_jni-arm64-v8a.so",
            "browser_download_url": "$BASE_URL/download/unverified.so"
          }
        ]
      }
    },
    "/repos/xihale/easytier-android/releases/tags/jni-pinned-test": {
      "status": 200,
      "body": {
        "tag_name": "jni-unpinned-test",
        "assets": [
          {
            "name": "libeasytier_android_jni-arm64-v8a.so",
            "browser_download_url": "$BASE_URL/download/unverified.so"
          }
        ]
      }
    },
    "/download/unverified.so": {
      "status": 200,
      "content_type": "application/octet-stream",
      "body": "$UNVERIFIED_BYTES"
    }
  }
}
JSON

LOCK1="$TMP_ROOT/lock1.json"
cat > "$LOCK1" <<JSON
{
  "repo": "xihale/easytier-android",
  "tag": "jni-pinned-test",
  "patches_sha256": "$FIXTURE_PATCHES_SHA256",
  "assets": {
    "arm64-v8a": {
      "name": "libeasytier_android_jni-arm64-v8a.so",
      "sha256": "$VALID_SHA256"
    }
  }
}
JSON

set +e
run_case "unpinned_tag" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK1" >"$TMP_ROOT/c1.log" 2>&1
ACTION_EXIT=$?
set -e
OUT_SO="$TMP_ROOT/case_unpinned_tag/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ "$ACTION_EXIT" -eq 0 ] || { [ -f "$OUT_SO" ] && grep -q "INERT_UNVERIFIED_JNI_MARKER_BYTES" "$OUT_SO"; }; then
  echo "FAIL [unpinned_tag]: fetch-jni accepted unpinned tag or staged unverified .so bytes"
  cat "$TMP_ROOT/c1.log"
  exit 1
fi
echo "PASS [unpinned_tag]: rejected unpinned tag (exit=$ACTION_EXIT)"

# Case 2: SHA-256 mismatch on pinned tag must fail closed without staging bytes
cat > "$CONFIG_FILE" <<JSON
{
  "routes": {
    "/repos/xihale/easytier-android/releases/tags/jni-pinned-test": {
      "status": 200,
      "body": {
        "tag_name": "jni-pinned-test",
        "assets": [
          {
            "name": "libeasytier_android_jni-arm64-v8a.so",
            "browser_download_url": "$BASE_URL/download/unverified.so"
          }
        ]
      }
    },
    "/download/unverified.so": {
      "status": 200,
      "content_type": "application/octet-stream",
      "body": "$UNVERIFIED_BYTES"
    }
  }
}
JSON

set +e
run_case "sha256_mismatch" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK1" >"$TMP_ROOT/c2.log" 2>&1
ACTION_EXIT=$?
set -e
OUT_SO="$TMP_ROOT/case_sha256_mismatch/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ "$ACTION_EXIT" -eq 0 ] || [ -e "$OUT_SO" ]; then
  echo "FAIL [sha256_mismatch]: expected non-zero exit and no staged .so"
  cat "$TMP_ROOT/c2.log"
  exit 1
fi
echo "PASS [sha256_mismatch]: rejected mismatched sha256 (exit=$ACTION_EXIT)"

# Case 3: Missing expected ABI asset in release must fail closed
cat > "$CONFIG_FILE" <<JSON
{
  "routes": {
    "/repos/xihale/easytier-android/releases/tags/jni-pinned-test": {
      "status": 200,
      "body": {
        "tag_name": "jni-pinned-test",
        "assets": []
      }
    }
  }
}
JSON

set +e
run_case "missing_asset" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK1" >"$TMP_ROOT/c3.log" 2>&1
ACTION_EXIT=$?
set -e
if [ "$ACTION_EXIT" -eq 0 ]; then
  echo "FAIL [missing_asset]: expected non-zero exit"
  cat "$TMP_ROOT/c3.log"
  exit 1
fi
echo "PASS [missing_asset]: rejected release missing expected asset (exit=$ACTION_EXIT)"

# Case 4: Empty downloaded .so must fail closed even if digest matches empty hash
LOCK_EMPTY="$TMP_ROOT/lock_empty.json"
cat > "$LOCK_EMPTY" <<JSON
{
  "repo": "xihale/easytier-android",
  "tag": "jni-pinned-test",
  "patches_sha256": "$FIXTURE_PATCHES_SHA256",
  "assets": {
    "arm64-v8a": {
      "name": "libeasytier_android_jni-arm64-v8a.so",
      "sha256": "$EMPTY_SHA256"
    }
  }
}
JSON

cat > "$CONFIG_FILE" <<JSON
{
  "routes": {
    "/repos/xihale/easytier-android/releases/tags/jni-pinned-test": {
      "status": 200,
      "body": {
        "tag_name": "jni-pinned-test",
        "assets": [
          {
            "name": "libeasytier_android_jni-arm64-v8a.so",
            "browser_download_url": "$BASE_URL/download/empty.so"
          }
        ]
      }
    },
    "/download/empty.so": {
      "status": 200,
      "content_type": "application/octet-stream",
      "body": ""
    }
  }
}
JSON

set +e
run_case "empty_asset" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK_EMPTY" >"$TMP_ROOT/c4.log" 2>&1
ACTION_EXIT=$?
set -e
OUT_SO="$TMP_ROOT/case_empty_asset/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ "$ACTION_EXIT" -eq 0 ] || [ -e "$OUT_SO" ]; then
  echo "FAIL [empty_asset]: expected non-zero exit and no staged .so"
  cat "$TMP_ROOT/c4.log"
  exit 1
fi
echo "PASS [empty_asset]: rejected empty asset (exit=$ACTION_EXIT)"

# Case 5: Missing lockfile must fail closed
set +e
run_case "missing_lockfile" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$TMP_ROOT/does-not-exist.json" >"$TMP_ROOT/c5.log" 2>&1
ACTION_EXIT=$?
set -e
if [ "$ACTION_EXIT" -eq 0 ]; then
  echo "FAIL [missing_lockfile]: expected non-zero exit"
  cat "$TMP_ROOT/c5.log"
  exit 1
fi
echo "PASS [missing_lockfile]: rejected missing lockfile (exit=$ACTION_EXIT)"

# Case 6: Valid pinned tag + matching patches_sha256 + matching sha256 + required JNI symbol + extra unlisted .so asset (extra must be ignored)
cat > "$CONFIG_FILE" <<JSON
{
  "routes": {
    "/repos/xihale/easytier-android/releases/tags/jni-pinned-test": {
      "status": 200,
      "body": {
        "tag_name": "jni-pinned-test",
        "assets": [
          {
            "name": "libeasytier_android_jni-arm64-v8a.so",
            "browser_download_url": "$BASE_URL/download/valid.so"
          },
          {
            "name": "libeasytier_android_jni-x86_64.so",
            "browser_download_url": "$BASE_URL/download/unverified.so"
          }
        ]
      }
    },
    "/download/valid.so": {
      "status": 200,
      "content_type": "application/octet-stream",
      "body_file": "$VALID_SO_FILE"
    },
    "/download/unverified.so": {
      "status": 200,
      "content_type": "application/octet-stream",
      "body": "$UNVERIFIED_BYTES"
    }
  }
}
JSON

run_case "valid_pinned" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK1" >"$TMP_ROOT/c6.log" 2>&1
OUT_SO="$TMP_ROOT/case_valid_pinned/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
EXTRA_SO="$TMP_ROOT/case_valid_pinned/app/src/main/jniLibs/x86_64/libeasytier_android_jni.so"
if [ ! -f "$OUT_SO" ] || ! cmp -s "$OUT_SO" "$VALID_SO_FILE" || [ -e "$EXTRA_SO" ]; then
  echo "FAIL [valid_pinned]: expected only verified arm64-v8a .so to be staged"
  cat "$TMP_ROOT/c6.log"
  exit 1
fi
echo "PASS [valid_pinned]: staged verified pinned .so and ignored extra unlisted .so"

# Case 7: Fork fallback (primary REPO returns 404, UPSTREAM_REPO serves pinned tag)
run_case "fork_fallback" REPO="someone-fork/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK1" >"$TMP_ROOT/c7.log" 2>&1
OUT_SO="$TMP_ROOT/case_fork_fallback/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ ! -f "$OUT_SO" ] || ! cmp -s "$OUT_SO" "$VALID_SO_FILE"; then
  echo "FAIL [fork_fallback]: expected verified .so from upstream fallback"
  cat "$TMP_ROOT/c7.log"
  exit 1
fi
echo "PASS [fork_fallback]: fell back to upstream repo with same pinned tag and sha256"

# Case 8: Lockfile missing patches_sha256 must fail closed
LOCK_NO_PATCHES_HASH="$TMP_ROOT/lock_no_patches_hash.json"
cat > "$LOCK_NO_PATCHES_HASH" <<JSON
{
  "repo": "xihale/easytier-android",
  "tag": "jni-pinned-test",
  "assets": {
    "arm64-v8a": {
      "name": "libeasytier_android_jni-arm64-v8a.so",
      "sha256": "$VALID_SHA256"
    }
  }
}
JSON

set +e
run_case "patches_sha256_missing" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK_NO_PATCHES_HASH" >"$TMP_ROOT/c8.log" 2>&1
ACTION_EXIT=$?
set -e
OUT_SO="$TMP_ROOT/case_patches_sha256_missing/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ "$ACTION_EXIT" -eq 0 ] || [ -e "$OUT_SO" ]; then
  echo "FAIL [patches_sha256_missing]: expected non-zero exit and no staged .so"
  cat "$TMP_ROOT/c8.log"
  exit 1
fi
echo "PASS [patches_sha256_missing]: rejected lockfile missing patches_sha256 (exit=$ACTION_EXIT)"

# Case 9: patches_sha256 mismatch (patches/ drifted without updating jni-lock.json) must fail closed
set +e
run_case "patches_sha256_mismatch" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK1" JNI_PATCHES_DIR="$DRIFTED_PATCHES" >"$TMP_ROOT/c9.log" 2>&1
ACTION_EXIT=$?
set -e
OUT_SO="$TMP_ROOT/case_patches_sha256_mismatch/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ "$ACTION_EXIT" -eq 0 ] || [ -e "$OUT_SO" ]; then
  echo "FAIL [patches_sha256_mismatch]: expected non-zero exit and no staged .so"
  cat "$TMP_ROOT/c9.log"
  exit 1
fi
echo "PASS [patches_sha256_mismatch]: rejected drifted patches directory (exit=$ACTION_EXIT)"

# Case 10: Valid ELF .so with matching sha256 and patches_sha256 but missing required default JNI symbols must fail closed
LOCK_MISSING_SYM="$TMP_ROOT/lock_missing_sym.json"
cat > "$LOCK_MISSING_SYM" <<JSON
{
  "repo": "xihale/easytier-android",
  "tag": "jni-pinned-test",
  "patches_sha256": "$FIXTURE_PATCHES_SHA256",
  "assets": {
    "arm64-v8a": {
      "name": "libeasytier_android_jni-arm64-v8a.so",
      "sha256": "$MISSING_SYM_SHA256"
    }
  }
}
JSON

cat > "$CONFIG_FILE" <<JSON
{
  "routes": {
    "/repos/xihale/easytier-android/releases/tags/jni-pinned-test": {
      "status": 200,
      "body": {
        "tag_name": "jni-pinned-test",
        "assets": [
          {
            "name": "libeasytier_android_jni-arm64-v8a.so",
            "browser_download_url": "$BASE_URL/download/missing_sym.so"
          }
        ]
      }
    },
    "/download/missing_sym.so": {
      "status": 200,
      "content_type": "application/octet-stream",
      "body_file": "$MISSING_SYM_SO_FILE"
    }
  }
}
JSON

set +e
run_case "missing_jni_symbol" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK_MISSING_SYM" >"$TMP_ROOT/c10.log" 2>&1
ACTION_EXIT=$?
set -e
OUT_SO="$TMP_ROOT/case_missing_jni_symbol/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ "$ACTION_EXIT" -eq 0 ] || [ -e "$OUT_SO" ]; then
  echo "FAIL [missing_jni_symbol]: expected non-zero exit and no staged .so"
  cat "$TMP_ROOT/c10.log"
  exit 1
fi
echo "PASS [missing_jni_symbol]: rejected .so lacking required default JNI symbols (exit=$ACTION_EXIT)"

# Case 11: Explicit ALLOW_PATCH_DRIFT=true escape hatch bypasses patches_sha256 mismatch while still verifying sha256 and JNI symbols
cat > "$CONFIG_FILE" <<JSON
{
  "routes": {
    "/repos/xihale/easytier-android/releases/tags/jni-pinned-test": {
      "status": 200,
      "body": {
        "tag_name": "jni-pinned-test",
        "assets": [
          {
            "name": "libeasytier_android_jni-arm64-v8a.so",
            "browser_download_url": "$BASE_URL/download/valid.so"
          }
        ]
      }
    },
    "/download/valid.so": {
      "status": 200,
      "content_type": "application/octet-stream",
      "body_file": "$VALID_SO_FILE"
    }
  }
}
JSON

run_case "allow_patch_drift" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK1" JNI_PATCHES_DIR="$DRIFTED_PATCHES" ALLOW_PATCH_DRIFT="true" >"$TMP_ROOT/c11.log" 2>&1
OUT_SO="$TMP_ROOT/case_allow_patch_drift/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ ! -f "$OUT_SO" ] || ! cmp -s "$OUT_SO" "$VALID_SO_FILE"; then
  echo "FAIL [allow_patch_drift]: expected escape hatch to stage verified .so"
  cat "$TMP_ROOT/c11.log"
  exit 1
fi
if ! grep -q '^::warning::' "$TMP_ROOT/c11.log" \
  || ! grep -q "$FIXTURE_PATCHES_SHA256" "$TMP_ROOT/c11.log" \
  || ! grep -q "$DRIFTED_PATCHES_SHA256" "$TMP_ROOT/c11.log"; then
  echo "FAIL [allow_patch_drift]: expected ::warning:: annotation naming both lockfile and current patches_sha256 digests"
  cat "$TMP_ROOT/c11.log"
  exit 1
fi
echo "PASS [allow_patch_drift]: explicit ALLOW_PATCH_DRIFT=true emitted drift warning with both digests while keeping sha256 and symbol checks"

# Case 12: ALLOW_PATCH_DRIFT=true with matching patches_sha256 stages .so without emitting a drift warning
run_case "allow_patch_drift_matching" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK1" JNI_PATCHES_DIR="$FIXTURE_PATCHES" ALLOW_PATCH_DRIFT="true" >"$TMP_ROOT/c12.log" 2>&1
OUT_SO="$TMP_ROOT/case_allow_patch_drift_matching/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ ! -f "$OUT_SO" ] || ! cmp -s "$OUT_SO" "$VALID_SO_FILE"; then
  echo "FAIL [allow_patch_drift_matching]: expected verified .so to be staged"
  cat "$TMP_ROOT/c12.log"
  exit 1
fi
if grep -q '^::warning::' "$TMP_ROOT/c12.log"; then
  echo "FAIL [allow_patch_drift_matching]: unexpected drift warning when patches_sha256 matches"
  cat "$TMP_ROOT/c12.log"
  exit 1
fi
echo "PASS [allow_patch_drift_matching]: ALLOW_PATCH_DRIFT=true emitted no warning when patches_sha256 matched"

# Case 13: Explicit REQUIRED_JNI_SYMBOLS override validates custom symbols
cat > "$CONFIG_FILE" <<JSON
{
  "routes": {
    "/repos/xihale/easytier-android/releases/tags/jni-pinned-test": {
      "status": 200,
      "body": {
        "tag_name": "jni-pinned-test",
        "assets": [
          {
            "name": "libeasytier_android_jni-arm64-v8a.so",
            "browser_download_url": "$BASE_URL/download/missing_sym.so"
          }
        ]
      }
    },
    "/download/missing_sym.so": {
      "status": 200,
      "content_type": "application/octet-stream",
      "body_file": "$MISSING_SYM_SO_FILE"
    }
  }
}
JSON

run_case "required_symbols_override" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK_MISSING_SYM" REQUIRED_JNI_SYMBOLS="Java_com_easytier_jni_EasyTierJNI_getLastError" >"$TMP_ROOT/c13.log" 2>&1
OUT_SO="$TMP_ROOT/case_required_symbols_override/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ ! -f "$OUT_SO" ] || ! cmp -s "$OUT_SO" "$MISSING_SYM_SO_FILE"; then
  echo "FAIL [required_symbols_override]: expected verified .so when custom required symbol is present"
  cat "$TMP_ROOT/c13.log"
  exit 1
fi
echo "PASS [required_symbols_override]: explicit REQUIRED_JNI_SYMBOLS override validated custom symbol"

# Case 14: Empty REQUIRED_JNI_SYMBOLS skips symbol checks while still verifying sha256 and patches_sha256
run_case "required_symbols_empty_skip" REPO="xihale/easytier-android" UPSTREAM_REPO="xihale/easytier-android" JNI_LOCKFILE="$LOCK_MISSING_SYM" REQUIRED_JNI_SYMBOLS="" >"$TMP_ROOT/c14.log" 2>&1
OUT_SO="$TMP_ROOT/case_required_symbols_empty_skip/app/src/main/jniLibs/arm64-v8a/libeasytier_android_jni.so"
if [ ! -f "$OUT_SO" ] || ! cmp -s "$OUT_SO" "$MISSING_SYM_SO_FILE"; then
  echo "FAIL [required_symbols_empty_skip]: expected empty REQUIRED_JNI_SYMBOLS to skip symbol verification"
  cat "$TMP_ROOT/c14.log"
  exit 1
fi
echo "PASS [required_symbols_empty_skip]: empty REQUIRED_JNI_SYMBOLS skipped symbol verification"

echo "ALL fetch-jni VERIFICATION CHECKS PASSED"
