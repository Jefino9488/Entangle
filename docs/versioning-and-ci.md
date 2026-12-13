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
   - Clean pre-1.0 versions such as `v0.2.0` or `v0.2.1` work directly without needing `-test.1` / `-rc.1` suffixes.
   - Triggered manually via **Run workflow** (`release_channel: prerelease-debug` or `prerelease-release`) or by pushing a pre-1.0 tag (`v0.x.y`):
     - `prerelease-debug` (default when `ANDROID_KEYSTORE_BASE64` is not set) -> publishes a GitHub **Pre-release** with `entangle-<version>-debug.apk` (includes in-app **Privacy & Diagnostics** telemetry enabled by default for evaluation).
     - `prerelease-release` (used on `v0.x.y` tag push when `ANDROID_KEYSTORE_BASE64` is configured) -> publishes a GitHub **Pre-release** with a release APK (debug diagnostics telemetry disabled by default).
   - Optional pre-release suffixes (`-test.N`, `-alpha.N`, `-beta.N`, `-rc.N`) remain supported for backwards compatibility.

3. **Production Releases (`release.yml`)**
   - Triggered by pushing a `v1.0.0+` SemVer tag or running `workflow_dispatch` with `release_channel: production`.
   - Compiles the `release` APK without default debug telemetry, runs all verification gates, generates `SHA256SUMS.txt`, and publishes a full GitHub Release.
   - Optional repository secrets for Play/production signing: `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`.

## Version Code Mapping
SemVer `MAJOR.MINOR.PATCH[-kind.N]` maps monotonically to Android `versionCode`:
`MAJOR * 1,000,000 + MINOR * 10,000 + PATCH * 100 + offset`
- `-test.N` -> offset `1..19`
- `-alpha.N` -> offset `20..38`
- `-beta.N` -> offset `40..58`
- `-rc.N` -> offset `60..78`
- clean version on `prerelease-debug` -> offset `80`
- clean version on `prerelease-release` -> offset `90`
- clean version on `production` -> offset `99`
