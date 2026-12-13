# Versioning & CI/CD Workflow Guide

## Source of Truth
- Default local version lives in `version.properties` (`VERSION_NAME`, `VERSION_CODE`).
- Both can be overridden from CLI or CI using Gradle properties `-PversionName=... -PversionCode=...`.

## Channels

1. **Continuous Integration (`ci.yml`)**
   - Triggers on pushes to `main` and all pull requests.
   - Runs Rust formatting, Clippy (`-D warnings`), Rust workspace tests, Android `ktlintCheck`, Android JVM unit tests, and both `assembleDebug` and `assembleRelease`.
   - **Never publishes any GitHub Release.** Uploads only a temporary 7-day workflow verification artifact.

2. **Pre-Release Builds (`release.yml`)**
   - Clean pre-1.0 versions such as `v0.2.1` or `v0.2.2` publish all APK variants as a GitHub **Pre-release** (`prerelease-all`):
     - `entangle-<version>-arm64-v8a.apk` — split ARM64 release APK (~54 MB).
     - `entangle-<version>-universal.apk` — universal release APK (`arm64-v8a` + `x86_64`).
     - `entangle-<version>-debug.apk` — universal debug APK (`arm64-v8a` + `x86_64`, telemetry enabled by default for evaluation).
     - `SHA256SUMS.txt` — SHA-256 verification manifest used automatically by the in-app updater.
   - All three CI variants share the persistent keystore (`ANDROID_KEYSTORE_BASE64`) so every variant can update cleanly in-place via Settings -> App Updates.
   - Release notes are extracted directly from `CHANGELOG.md` under `## [<version>]`.
   - Single-channel manual dispatches (`prerelease-debug`, `prerelease-release`) and legacy suffixes (`-test.N`, `-alpha.N`, `-beta.N`, `-rc.N`) remain supported.

3. **Production Releases (`release.yml`)**
   - Triggered by pushing a `v1.0.0+` SemVer tag or running `workflow_dispatch` with `release_channel: production`.
   - Builds split `arm64-v8a`, `universal`, and `debug` artifacts as configured (`build_mode: all`), runs all verification gates, extracts `CHANGELOG.md`, generates `SHA256SUMS.txt`, and publishes a full GitHub Release.
   - Repository secrets for consistent signing: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.

## Version Code Mapping
SemVer `MAJOR.MINOR.PATCH[-kind.N]` maps monotonically to Android `versionCode`:
`MAJOR * 1,000,000 + MINOR * 10,000 + PATCH * 100 + offset`
- `-test.N` -> offset `1..19`
- `-alpha.N` -> offset `20..38`
- `-beta.N` -> offset `40..58`
- `-rc.N` -> offset `60..78`
- clean version on `prerelease-debug` -> offset `80`
- clean version on `prerelease-all` -> offset `85`
- clean version on `prerelease-release` -> offset `90`
- clean version on `production` -> offset `99`
