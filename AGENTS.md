# Repository Guidelines

## Commit

- Follow Conventional Commits: `<type>(<scope>): <subject>` (e.g. `feat(ui): ...`, `fix(vpn): ...`, `ci(release): ...`, `refactor(core): ...`, `docs: ...`).
- Keep the subject imperative, lowercase, without a trailing period, and under 70 characters (CI exempts verified `dependabot[bot]` `bump ` subjects from the 70-character cap); keep body lines under 100 characters (body lines containing `http://` or `https://` URLs are exempt).

## Code Style & Local Setup

- Enable the repository Git hooks once per clone: `git config core.hooksPath .githooks` (activates `.githooks/pre-commit` for Spotless, app version verification (`:app:verifyAppVersion`), localization verification, `patches/` filename/prefix checks, workflow action-pin checks, workflow job-timeout checks, `fetch-jni` tests, commit-message script tests, release-tag script tests, JNI tag immutability script tests, code-change detection script tests, Gradle cache script tests, patch-verification script tests, JNI symbol verification script tests, JNI lockfile PR script tests, GitHub environments audit script tests, and optional local `shellcheck`/`actionlint` linting when installed, and `.githooks/commit-msg` for Conventional Commits validation).
- Format Kotlin and Gradle Kotlin DSL files: `./gradlew spotlessApply`

## CI Verification

- Run the same checks executed by `.github/workflows/ci.yml` locally before opening or updating a pull request:
  - `fetch-jni` action tests: `bash .github/actions/fetch-jni/test_fetch_jni.sh`
  - Commit-message check regression tests: `bash .github/scripts/test_check_commit_messages.sh`
  - Action-pin check regression tests: `bash .github/scripts/test_check_action_pins.sh`
  - Workflow timeout check regression tests: `bash .github/scripts/test_check_workflow_timeouts.sh`
  - Release-tag check regression tests: `bash .github/scripts/test_check_release_tag.sh`
  - JNI tag immutability check regression tests: `bash .github/scripts/test_check_jni_tag_immutable.sh`
  - Code-change detection regression tests: `bash .github/scripts/test_detect_code_changes.sh`
  - Gradle cache write-gating regression tests: `bash .github/scripts/test_should_write_gradle_cache.sh`
  - Gradle cache pruning regression tests: `bash .github/scripts/test_prune_gradle_caches.sh`
  - Patch verification regression tests: `bash .github/scripts/test_verify_patches.sh`
  - Patches SHA-256 script regression tests: `bash .github/scripts/test_compute_patches_sha256.sh`
  - JNI symbol verification regression tests: `bash .github/scripts/test_verify_jni_symbols.sh`
  - JNI lockfile PR script regression tests: `bash .github/scripts/test_update_jni_lockfile_pr.sh`
  - GitHub environments drift-audit regression tests: `bash .github/scripts/test_check_github_environments.sh`
  - Workflow action SHA pin verification: `bash .github/scripts/check_action_pins.sh`
  - Workflow job timeout verification: `bash .github/scripts/check_workflow_timeouts.sh`
  - Shell script static analysis: `shellcheck .githooks/* .github/actions/fetch-jni/test_fetch_jni.sh .github/scripts/*.sh`
  - GitHub Actions workflow static analysis: `actionlint`
  - Commit-message range check: `EVENT_NAME=pull_request PR_BASE_SHA=origin/main PR_HEAD_SHA=HEAD bash .github/scripts/check_commit_messages.sh`
  - Kotlin formatting: `./gradlew spotlessCheck`
  - App version calculation verification: `./gradlew :app:verifyAppVersion`
  - Localization verification: `./gradlew :app:verifyLocalization`
  - Unit tests: `./gradlew :app:testDebugUnitTest`
  - Android Lint: `./gradlew :app:lintDebug`
  - Debug APK build: `./gradlew :app:assembleDebug`
  - Release R8 and vital lint verification: `./gradlew :app:minifyReleaseWithR8 :app:lintVitalRelease`
- Note: `.github/workflows/ci.yml` runs on every `pull_request` and `push` targeting `main` (without top-level `paths-ignore`) so the required `build` status check on `main` always reports on docs-only pull requests as well as code changes:
  - `changes` runs `.github/scripts/detect_code_changes.sh` and outputs `code_changed=false` only when every changed path matches `**/*.md`, `docs/**`, or top-level `LICENSE*` (defaulting fail-safe to `code_changed=true` when a base commit is missing, zero, unreachable, or non-ancestor).
  - `checks` always runs the lightweight shell script tests (`test_fetch_jni.sh`, `test_check_commit_messages.sh`, `test_check_action_pins.sh`, `test_check_workflow_timeouts.sh`, `test_check_release_tag.sh`, `test_check_jni_tag_immutable.sh`, `test_detect_code_changes.sh`, `test_should_write_gradle_cache.sh`, `test_prune_gradle_caches.sh`, `test_verify_patches.sh`, `test_compute_patches_sha256.sh`, `test_verify_jni_symbols.sh`, `test_update_jni_lockfile_pr.sh`, `test_check_github_environments.sh`), workflow action SHA pin check (`check_action_pins.sh`), workflow job timeout check (`check_workflow_timeouts.sh`), `shellcheck` on `.github/` and `.githooks/` shell scripts, `actionlint` on `.github/workflows/`, and commit-message range check (`check_commit_messages.sh`), and conditionally runs `./gradlew spotlessCheck`, `./gradlew :app:verifyAppVersion`, and `./gradlew :app:verifyLocalization` only when `code_changed == 'true'`.
  - `unit-tests` runs `./gradlew :app:testDebugUnitTest` when `code_changed == 'true'` (without `.github/actions/fetch-jni`) and always uploads HTML/XML test reports as `unit-test-reports`.
  - `lint-debug` runs `./gradlew :app:lintDebug` when `code_changed == 'true'` (without `.github/actions/fetch-jni`) and always uploads HTML/XML lint reports as `lint-debug-reports`.
  - `release-check` runs `./gradlew :app:minifyReleaseWithR8 :app:lintVitalRelease` when `code_changed == 'true'` (without `.github/actions/fetch-jni`) and always uploads HTML/XML lint reports as `lint-release-reports`.
  - `debug-apk` runs when `code_changed == 'true'`, fetches the pinned JNI library via `.github/actions/fetch-jni` with `allow-patch-drift: 'true'` (logging a `::warning::` annotation with both lockfile and current `patches_sha256` digests whenever `patches/` drifts while still verifying pinned tags, SHA-256 checksums, and exported JNI symbols), runs `./gradlew :app:assembleDebug`, and uploads `easytier-android-debug`.
  - `build` is the final aggregator job (and required status check on `main`): it always requires `changes` and `checks` to equal `success`, requires all four Gradle jobs to equal `success` when `code_changed == 'true'`, and accepts `skipped` or `success` for those four jobs only when `code_changed == 'false'`.
- Main branch ruleset (`.github/rulesets/main-branch-protection.json`):
  - Defines the versioned GitHub Repository Ruleset for `~DEFAULT_BRANCH` (`main`) in `xihale/easytier-android`: requires pull requests before merging, blocks branch deletion and non-fast-forward force pushes, requires the GitHub Actions `build` status check (`integration_id: 15368`), and keeps `bypass_actors: []` so repository administrators cannot accidentally merge red or pending pull requests.
  - Do not require individual conditional jobs (`unit-tests`, `lint-debug`, `release-check`, `debug-apk`) directly because they are skipped on docs-only pull requests; keep `.github/workflows/ci.yml` without top-level `paths-ignore` so `build` always reports.
  - Rollout sequencing: coordinate initial activation with the `AutoTunnelServiceBroadcastTest` flakiness fix so the required `build` check does not block valid pull requests.
  - Create the ruleset via GitHub REST API (or update an existing ruleset by replacing `POST` with `PUT` and appending `/<RULESET_ID>`):
    ```bash
    gh api --method POST \
      -H "Accept: application/vnd.github+json" \
      -H "X-GitHub-Api-Version: 2022-11-28" \
      repos/xihale/easytier-android/rulesets \
      --input .github/rulesets/main-branch-protection.json
    ```
    ```bash
    gh api --method PUT \
      -H "Accept: application/vnd.github+json" \
      -H "X-GitHub-Api-Version: 2022-11-28" \
      "repos/xihale/easytier-android/rulesets/${RULESET_ID}" \
      --input .github/rulesets/main-branch-protection.json
    ```
  - Read-only verification (list active rulesets and inspect the full rule configuration to compare against `.github/rulesets/main-branch-protection.json`):
    ```bash
    gh api repos/xihale/easytier-android/rulesets
    gh api "repos/xihale/easytier-android/rulesets/${RULESET_ID}"
    ```
- Upstream patch validation (when modifying `patches/`):
  - Every `patches/*.patch` file must use a unique four-digit numeric prefix matching `^[0-9]{4}-.*\.patch$` (e.g. `0001-description.patch`); duplicate prefixes or non-matching filenames fail validation.
  - Run a fast local filename and prefix check without an upstream checkout (also run automatically by `.githooks/pre-commit` whenever changes under `patches/` are staged):
    ```bash
    bash .github/scripts/verify-patches.sh --names-only patches
    ```
  - Validate patches locally against a clean checkout of `EasyTier/EasyTier` at `patches/UPSTREAM_REF` using the same script run by `.github/workflows/patch-check.yml` and `.github/workflows/jni-build.yml`:
    ```bash
    git clone https://github.com/EasyTier/EasyTier.git /tmp/easytier-upstream
    git -C /tmp/easytier-upstream checkout "$(tr -d '[:space:]' < patches/UPSTREAM_REF)"
    bash .github/scripts/verify-patches.sh /tmp/easytier-upstream patches
    ```
  - `.github/workflows/patch-check.yml` runs this check automatically on `pull_request` and `push` to `main` whenever `patches/**`, `.github/scripts/verify-patches.sh`, or `.github/workflows/patch-check.yml` changes.
  - JNI binary lockfile & drift gate (`.github/actions/fetch-jni/jni-lock.json`):
    - `.github/actions/fetch-jni` defaults to `allow-patch-drift: 'false'` and verifies `patches_sha256` (computed by `bash .github/scripts/compute-patches-sha256.sh patches` over `patches/UPSTREAM_REF` and sorted `patches/*.patch`), pinned `jni-*` tags, SHA-256 digests, and all 12 required `EasyTierJNI` JNI symbol exports by default.
    - `.github/workflows/ci.yml` (`debug-apk`) passes `allow-patch-drift: 'true'` so PRs modifying `patches/` and unrelated PRs remain unblocked during patch drift; `.github/actions/fetch-jni` still computes `patches_sha256` and emits a `::warning::` annotation naming both the lockfile and current digests whenever they differ, while continuing to enforce pinned tags, SHA-256 checksums, and exported JNI symbols.
    - `.github/workflows/release.yml` strictly enforces `allow-patch-drift: 'false'` so production releases fail closed before decoding signing secrets if `patches/` does not match `.github/actions/fetch-jni/jni-lock.json`.
    - `.github/workflows/jni-build.yml` triggers automatically on `push` to `main` touching `patches/**` (as well as manual `workflow_dispatch`), generates collision-free `jni-YYYYMMDD-<upstream_sha>-<patches_sha8>` tags when `version` is omitted, and after `jni-release` approval publishes the `jni-*` release and runs `update-lockfile` (`.github/scripts/update_jni_lockfile_pr.sh`) to open or update a Conventional Commit pull request updating `.github/actions/fetch-jni/jni-lock.json`.
    - `update-lockfile` authentication & cleanup: the job keeps `permissions: contents: read` and authenticates `actions/checkout` and `GH_TOKEN` using a short-lived GitHub App token minted via SHA-pinned `actions/create-github-app-token` when both `JNI_LOCKFILE_APP_CLIENT_ID` and `JNI_LOCKFILE_APP_PRIVATE_KEY` secrets are configured, falling back to a fine-grained bot PAT secret (`JNI_LOCKFILE_BOT_TOKEN`) when neither App secret is set. Grant only `contents: write` and `pull-requests: write` on this single repository to the GitHub App or fallback PAT so automated PRs trigger `.github/workflows/ci.yml` (`pull_request` on `main`). If neither credential set is configured (or only one App secret is set), the job fails fast before checkout or push; if `gh pr create` fails after pushing, `.github/scripts/update_jni_lockfile_pr.sh` deletes the newly pushed `automation/jni-lock-<tag>` remote branch and writes diagnostics to `$GITHUB_STEP_SUMMARY` (while keeping existing open PR branches intact on `gh pr edit` errors).

## Release

- Every release tag (`v*`) MUST be an annotated tag with a non-empty release message (`git tag -a vX.Y.Z -m "..."`), never a lightweight tag or an empty annotation, MUST point to a commit that is an ancestor of `origin/main` (never tag an unmerged branch), and MUST match `^v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)(-(alpha|beta|rc)(\.(0|[1-9][0-9]*))?)?$` with component limits `major <= 20`, `minor <= 99`, `patch <= 99`, and `preNum <= 29` (validated by `bash .github/scripts/check_release_tag.sh "${TAG}"`).
- Standard Release Message format:

  ```text
  vX.Y.Z: <简明概览标题>

  - <变更要点 1（新增 / 修复 / 优化）>
  - <变更要点 2>
  ```

- Pre-release checklist: ensure the working tree is clean, `bash .github/actions/fetch-jni/test_fetch_jni.sh`, `bash .github/scripts/test_check_release_tag.sh`, `./gradlew spotlessCheck`, `./gradlew :app:verifyAppVersion`, `./gradlew :app:verifyLocalization`, `./gradlew testDebugUnitTest`, `./gradlew :app:lintDebug`, and `./gradlew :app:minifyReleaseWithR8 :app:lintVitalRelease` pass, then push both `main` and the annotated tag (`git push origin main vX.Y.Z`).
- `.github/workflows/release.yml` queues runs per tag ref with `concurrency` (`group: release-${{ github.ref }}`, `cancel-in-progress: false`) and runs three sequential least-privilege jobs:
  - `verify` (`permissions: contents: read`, no deployment environment or signing secrets): validates right after checkout that the `v*` ref matches the semver tag format and component limits (`bash .github/scripts/check_release_tag.sh "${TAG}"`), is an annotated tag object (`git cat-file -t refs/tags/${TAG}` == `tag`) with a non-empty message, and is an ancestor of `origin/main` (`git fetch --force --no-tags origin "refs/heads/main:refs/remotes/origin/main"` and `git merge-base --is-ancestor HEAD origin/main`), and runs all pre-release checks (`bash .github/actions/fetch-jni/test_fetch_jni.sh`, `bash .github/scripts/test_check_release_tag.sh`, `./gradlew spotlessCheck`, `./gradlew :app:verifyAppVersion`, `./gradlew :app:verifyLocalization`, `.github/actions/fetch-jni`, `./gradlew testDebugUnitTest --stacktrace`, and `./gradlew :app:lintDebug`).
  - `build-and-sign` (`needs: verify`, `environment: release`, `permissions: contents: read, id-token: write, attestations: write`): re-fetches `refs/tags/${TAG}` and the verified JNI binary, decodes the signing keystore from `release` secrets, builds and signs the release APK (`./gradlew :app:assembleRelease`), generates its SHA-256 checksum, attests build provenance (`actions/attest-build-provenance`), prepares `release-notes.md` with the tag message, changelog link, and LGPL-3.0 §4a notice, and uploads `release-artifacts`.
  - `publish` (`needs: build-and-sign`, `environment: release`, `permissions: contents: write`): downloads `release-artifacts`, verifies the SHA-256 checksum, and creates the GitHub Release via `softprops/action-gh-release`.
- GitHub Environment approvals:
  - Production Android releases (`.github/workflows/release.yml`):
    - `release` (targeted by both `build-and-sign` and `publish`, holding `SIGNING_KEYSTORE_BASE64`, `SIGNING_KEYSTORE_PASSWORD`, `SIGNING_KEY_ALIAS`, and `SIGNING_KEY_PASSWORD`): must enforce a custom deployment policy restricted to `v*` tags and admin bypass disabled (`can_admins_bypass: false`), with optional required reviewers.
  - Prebuilt JNI releases (`.github/workflows/jni-build.yml`): triggers automatically on `main` pushes touching `patches/**` (or manually via `workflow_dispatch`); the `build` job verifies `GITHUB_REF == refs/heads/main` and `origin/main` ancestry (`git merge-base --is-ancestor HEAD origin/main`) right after checkout before compiling and attesting `libeasytier_android_jni-arm64-v8a.so`, and the `publish` job targets the dedicated `jni-release` environment, which must enforce required reviewers, a deployment branch policy restricted to `main`, and admin bypass disabled (`can_admins_bypass: false`). After `build` compiles and attests `libeasytier_android_jni-arm64-v8a.so`, a designated maintainer must approve the pending `jni-release` environment deployment before the public `jni-*` release is created; once published, the `update-lockfile` job authenticates via repository GitHub App secrets (`JNI_LOCKFILE_APP_CLIENT_ID` and `JNI_LOCKFILE_APP_PRIVATE_KEY`) or fallback fine-grained PAT (`JNI_LOCKFILE_BOT_TOKEN`) scoped only to `contents: write` and `pull-requests: write` on this repository so the automated `.github/actions/fetch-jni/jni-lock.json` pull request triggers required `CI` checks automatically.
  - Live drift audit (run locally with an authenticated maintainer `gh` token before releases or after changing repository settings; default PR `GITHUB_TOKEN` permissions cannot read environment protection rules):
    ```bash
    bash .github/scripts/check_github_environments.sh
    ```
    Run its offline regression test suite via `bash .github/scripts/test_check_github_environments.sh` (also executed in `.github/workflows/ci.yml`).
