# Versioning & CI/CD Workflow Guide

## Source of Truth
- Default local version lives in `version.properties` (`VERSION_NAME`, `VERSION_CODE`).
- Both can be overridden from CLI or CI using Gradle properties `-PversionName=... -PversionCode=...`.

## Channels

1. **Continuous Integration (`ci.yml`)**
   - Triggers on pushes to `main` and all pull requests.
   - Runs Rust formatting, Clippy (`-D warnings`), Rust workspace tests, Android `ktlintCheck`, Android JVM unit tests, and both `assembleDebug` and `assembleRelease`.
   - **Never publishes any GitHub Release.** Uploads only a temporary 7-day workflow verification artifact.

2. **Test / Pre-Release Builds (`release.yml`)**
   - Triggered manually via **Run workflow** (`release_channel: test-prerelease` or `rc-prerelease`) or by pushing a pre-release tag:
     - `v0.2.0-test.1` -> publishes GitHub **Pre-release** with the `debug` APK (includes in-app **Audit & Diagnostics Collector** for evaluating connection quality, double-taps, opened passages, ratings, and reading time).
     - `v0.2.0-rc.1` -> publishes GitHub **Pre-release** with a clean `release` APK (debug diagnostics code is excluded completely at compile time).

3. **Production Releases (`release.yml`)**
   - Triggered by pushing a clean SemVer tag such as `v0.2.0` (or `workflow_dispatch` with `release_channel: production`).
   - Compiles the `release` APK without any debug/audit code, runs all verification gates, generates `SHA256SUMS.txt`, and publishes a full GitHub Release.
   - Optional repository secrets for Play/production signing: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.

## Version Code Mapping
SemVer `MAJOR.MINOR.PATCH[-kind.N]` maps monotonically to Android `versionCode`:
`MAJOR * 1,000,000 + MINOR * 10,000 + PATCH * 100 + offset`
- `-test.N` -> offset `1..19`
- `-alpha.N` -> offset `20..38`
- `-beta.N` -> offset `40..58`
- `-rc.N` -> offset `60..97`
- final `MAJOR.MINOR.PATCH` -> offset `99`
