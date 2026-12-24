# Repository Guidelines

## Commit

- Follow Conventional Commits: `<type>(<scope>): <subject>` (e.g. `feat(ui): ...`, `fix(vpn): ...`, `ci(release): ...`, `refactor(core): ...`, `docs: ...`).
- Keep the subject imperative, lowercase, without a trailing period, and under 70 characters; keep body lines under 100 characters.

## Code Style & Local Setup

- Enable the repository Git hooks once per clone: `git config core.hooksPath .githooks` (activates `.githooks/pre-commit` for Spotless checks and `.githooks/commit-msg` for Conventional Commits validation).
- Format Kotlin and Gradle Kotlin DSL files: `./gradlew spotlessApply`

## CI Verification

- Run the same checks executed by `.github/workflows/ci.yml` locally before opening or updating a pull request:
  - `fetch-jni` action tests: `bash .github/actions/fetch-jni/test_fetch_jni.sh`
  - Kotlin formatting: `./gradlew spotlessCheck`
  - Localization verification: `./gradlew :app:verifyLocalization`
  - Unit tests: `./gradlew :app:testDebugUnitTest`
  - Android Lint: `./gradlew :app:lintDebug`
  - Debug APK build: `./gradlew :app:assembleDebug`
- Note: `.github/workflows/ci.yml` runs these commands automatically on `pull_request` and `push` events targeting `main` (along with commit message validation via `.githooks/commit-msg`, and fetching/building the pinned JNI libraries via `.github/actions/fetch-jni` before running unit tests, Android Lint, and the debug APK build).

## Release

- Every release tag (`v*`) MUST be an annotated tag with a non-empty release message (`git tag -a vX.Y.Z -m "..."`), never a lightweight tag or an empty annotation.
- Standard Release Message format:

  ```text
  vX.Y.Z: <简明概览标题>

  - <变更要点 1（新增 / 修复 / 优化）>
  - <变更要点 2>
  ```

- Pre-release checklist: ensure the working tree is clean, `bash .github/actions/fetch-jni/test_fetch_jni.sh`, `./gradlew testDebugUnitTest` and `./gradlew :app:lintDebug` pass, then push both `main` and the annotated tag (`git push origin main vX.Y.Z`).
- `.github/workflows/release.yml` validates right after checkout that the `v*` ref is an annotated tag object (`git cat-file -t refs/tags/${TAG}` == `tag`) with a non-empty message (failing fast on violations), and publishes that message into the GitHub Release notes alongside the changelog link and LGPL-3.0 §4a notice.
