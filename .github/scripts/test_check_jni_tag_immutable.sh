#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CHECK_SCRIPT="$SCRIPT_DIR/check_jni_tag_immutable.sh"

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

PORT_FILE="$TMP_ROOT/port"
CONFIG_FILE="$TMP_ROOT/server_config.json"
REQUEST_LOG="$TMP_ROOT/requests.jsonl"
echo '{}' > "$CONFIG_FILE"
: > "$REQUEST_LOG"

python3 - "$PORT_FILE" "$CONFIG_FILE" "$REQUEST_LOG" <<'PY' &
import http.server
import json
import socketserver
import sys

port_file, config_file, request_log = sys.argv[1], sys.argv[2], sys.argv[3]

class MockHandler(http.server.BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        pass

    def do_GET(self):
        with open(request_log, "a", encoding="utf-8") as rf:
            rf.write(json.dumps({
                "path": self.path,
                "authorization": self.headers.get("Authorization", ""),
            }) + "\n")

        with open(config_file, "r", encoding="utf-8") as f:
            cfg = json.load(f)

        routes = cfg.get("routes", {})
        if self.path not in routes:
            payload = b'{"message":"Not Found"}'
            self.send_response(404)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
            return

        entry = routes[self.path]
        status = entry.get("status", 200)
        body = entry.get("body", {})
        if isinstance(body, (dict, list)):
            payload = json.dumps(body).encode("utf-8")
        else:
            payload = str(body).encode("utf-8")

        self.send_response(status)
        self.send_header("Content-Type", "application/json")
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

if [ ! -s "$PORT_FILE" ]; then
  echo "FAIL: mock HTTP server did not start" >&2
  exit 1
fi

PORT="$(cat "$PORT_FILE")"
API_URL="http://127.0.0.1:${PORT}"
REPO="xihale/easytier-android"
TAG="jni-20261228-164e2db-a1b2c3d4"
RELEASE_PATH="/repos/${REPO}/releases/tags/${TAG}"
GIT_REF_PATH="/repos/${REPO}/git/ref/tags/${TAG}"

write_routes() {
  local json_payload="$1"
  printf '%s\n' "$json_payload" > "$CONFIG_FILE"
}

assert_pass() {
  local label="$1"
  shift
  local log="$TMP_ROOT/${label}.log"
  if ! "$@" >"$log" 2>&1; then
    echo "FAIL [${label}]: expected pass, got failure" >&2
    cat "$log" >&2
    exit 1
  fi
  echo "PASS [${label}]"
}

assert_fail() {
  local label="$1"
  local expected_pattern="$2"
  shift 2
  local log="$TMP_ROOT/${label}.log"
  set +e
  "$@" >"$log" 2>&1
  local rc=$?
  set -e
  if [ "$rc" -eq 0 ]; then
    echo "FAIL [${label}]: expected failure, got exit 0" >&2
    cat "$log" >&2
    exit 1
  fi
  if [ -n "$expected_pattern" ] && ! grep -qE "$expected_pattern" "$log"; then
    echo "FAIL [${label}]: output did not match /${expected_pattern}/" >&2
    cat "$log" >&2
    exit 1
  fi
  echo "PASS [${label}] (exit=${rc})"
}

# Case 1: Both endpoints return 404 -> passes and sends Bearer token header
: > "$REQUEST_LOG"
write_routes "$(jq -n \
  --arg rel "$RELEASE_PATH" \
  --arg ref "$GIT_REF_PATH" \
  '{routes: {($rel): {status: 404, body: {message: "Not Found"}}, ($ref): {status: 404, body: {message: "Not Found"}}}}')"
assert_pass "missing_tag_404_404" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="$REPO" GH_TOKEN="test-secret-token" \
  bash "$CHECK_SCRIPT" "$TAG"

if ! jq -e -s --arg rel "$RELEASE_PATH" --arg ref "$GIT_REF_PATH" \
  'length == 2 and .[0].path == $rel and .[1].path == $ref and .[0].authorization == "Bearer test-secret-token" and .[1].authorization == "Bearer test-secret-token"' \
  "$REQUEST_LOG" >/dev/null; then
  echo "FAIL [missing_tag_404_404]: unexpected API requests logged" >&2
  cat "$REQUEST_LOG" >&2
  exit 1
fi

# Case 2: Releases API returns 200 (existing release) -> fails
write_routes "$(jq -n \
  --arg rel "$RELEASE_PATH" \
  --arg ref "$GIT_REF_PATH" \
  '{routes: {($rel): {status: 200, body: {tag_name: "jni-20261228-164e2db-a1b2c3d4"}}, ($ref): {status: 404, body: {message: "Not Found"}}}}')"
assert_fail "existing_release_200" "already exists.*inputs\.version" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="$REPO" \
  bash "$CHECK_SCRIPT" "$TAG"

# Case 3: Releases API returns 404, Git Refs API returns 200 (existing Git tag) -> fails
write_routes "$(jq -n \
  --arg rel "$RELEASE_PATH" \
  --arg ref "$GIT_REF_PATH" \
  '{routes: {($rel): {status: 404, body: {message: "Not Found"}}, ($ref): {status: 200, body: {ref: "refs/tags/jni-20261228-164e2db-a1b2c3d4"}}}}')"
assert_fail "existing_git_ref_200" "already exists.*inputs\.version" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="$REPO" \
  bash "$CHECK_SCRIPT" "$TAG"

# Case 4: Releases API returns 500 -> fails closed
write_routes "$(jq -n \
  --arg rel "$RELEASE_PATH" \
  --arg ref "$GIT_REF_PATH" \
  '{routes: {($rel): {status: 500, body: {message: "Internal Server Error"}}, ($ref): {status: 404, body: {message: "Not Found"}}}}')"
assert_fail "releases_api_500" "HTTP 500" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="$REPO" \
  bash "$CHECK_SCRIPT" "$TAG"

# Case 5: Git Refs API returns 500 -> fails closed
write_routes "$(jq -n \
  --arg rel "$RELEASE_PATH" \
  --arg ref "$GIT_REF_PATH" \
  '{routes: {($rel): {status: 404, body: {message: "Not Found"}}, ($ref): {status: 500, body: {message: "Internal Server Error"}}}}')"
assert_fail "git_ref_api_500" "HTTP 500" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="$REPO" \
  bash "$CHECK_SCRIPT" "$TAG"

# Case 6: Releases API returns 403 -> fails closed
write_routes "$(jq -n \
  --arg rel "$RELEASE_PATH" \
  --arg ref "$GIT_REF_PATH" \
  '{routes: {($rel): {status: 403, body: {message: "API rate limit exceeded"}}, ($ref): {status: 404, body: {message: "Not Found"}}}}')"
assert_fail "releases_api_403" "HTTP 403" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="$REPO" \
  bash "$CHECK_SCRIPT" "$TAG"

# Case 7: Git Refs API returns 403 -> fails closed
write_routes "$(jq -n \
  --arg rel "$RELEASE_PATH" \
  --arg ref "$GIT_REF_PATH" \
  '{routes: {($rel): {status: 404, body: {message: "Not Found"}}, ($ref): {status: 403, body: {message: "Forbidden"}}}}')"
assert_fail "git_ref_api_403" "HTTP 403" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="$REPO" \
  bash "$CHECK_SCRIPT" "$TAG"

# Case 8: Transport error (closed local port) -> fails closed
CLOSED_PORT="$(python3 - <<'PY'
import socket
s = socket.socket()
s.bind(("127.0.0.1", 0))
port = s.getsockname()[1]
s.close()
print(port)
PY
)"
assert_fail "transport_error" "curl exit" \
  env GITHUB_API_URL="http://127.0.0.1:${CLOSED_PORT}" GITHUB_REPOSITORY="$REPO" \
  bash "$CHECK_SCRIPT" "$TAG"

# Case 9: Invalid arguments -> fail closed
assert_fail "missing_tag" "Usage:" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="$REPO" \
  bash "$CHECK_SCRIPT"

assert_fail "invalid_tag_format" "Invalid JNI tag" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="$REPO" \
  bash "$CHECK_SCRIPT" "v1.0.0"

assert_fail "missing_repo" "Invalid or missing repository" \
  env GITHUB_API_URL="$API_URL" GITHUB_REPOSITORY="" \
  bash "$CHECK_SCRIPT" "$TAG"

echo "ALL check_jni_tag_immutable VERIFICATION CHECKS PASSED"
