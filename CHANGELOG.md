# Entangle Changelog

## [0.3.0] - 2026-12-20

### Highlights
- **Offline Natural Narration Engine (TTS)**: Added downloadable neural speech synthesis with **Phonon-31M** (`freya`, CPU default) and **Kokoro-82M** (Mali GPU accelerated, US & UK English voices including `am_adam` and `bf_emma`), alongside System TTS fallback, Media3 background playback notifications, and synchronized word highlighting.
- **Continuous Audiobook Prosody & Locale Fixes**: Added voice-derived US/UK locale propagation across playback and previews, syntax-aware Kokoro clause planning, sustained speech boundary trimming (`0.512` aggregate GPU RTF on corpus checks), and pitch-preserving `0.8x–2.0x` playback speed scaling.
- **Discover, QuickNovel & Reader Polish**: Added QuickNovel discovery providers, unified detail sheets, EPUB/DRM handling fixes, and refined Z-Library and bottom reader ergonomics.

### Included APK Downloads
- `entangle-0.3.0-arm64-v8a.apk` — Compact split ARM64 release APK (recommended for modern ARM64 phones).
- `entangle-0.3.0-universal.apk` — Universal release APK (`arm64-v8a` + `x86_64`, installs across ARM64 phones and x86_64 tablets/emulators).
- `entangle-0.3.0-debug.apk` — Universal debug APK (`arm64-v8a` + `x86_64`) with Privacy & Diagnostics telemetry enabled by default for evaluation.

---

## [0.2.3] - 2026-12-14

### Highlights
- **Fluid Material 3 Expressive Navigation Physics**: Rebuilt the floating bottom navigation capsule around a unified single-puck `MotionScheme.expressive().defaultSpatialSpec()` spring indicator with gentle velocity-proportional stretch (`<= 1.14x`), soft boundary cushioning, layout-free GPU icon lift/pop micro-motion, continuous horizontal drag-scrubbing with velocity handoff, and crisp press scaling without competing ripple splashes.
- **Zero-Flash Keep-Alive Tab Switching**: Moved tab crossfade transparency onto a zero-recomposition `RenderNode` `graphicsLayer` enclosing each pane's background, silently pre-warmed main tabs after startup while keeping inactive panes measured at zero draw/semantics cost, and gated `CatalogueScreen` network loads and tab `BackHandler` scopes by `isActive`.

### Included APK Downloads
- `entangle-0.2.3-arm64-v8a.apk` — Compact split ARM64 release APK (recommended for modern ARM64 phones).
- `entangle-0.2.3-universal.apk` — Universal release APK (`arm64-v8a` + `x86_64`, installs across ARM64 phones and x86_64 tablets/emulators).
- `entangle-0.2.3-debug.apk` — Universal debug APK (`arm64-v8a` + `x86_64`) with Privacy & Diagnostics telemetry enabled by default for evaluation.

---

## [0.2.2] - 2026-12-14

### Highlights
- **Edge-to-Edge Floating Navigation Dock**: Floated the navigation capsule directly over edge-to-edge scrolling content in light and dark themes, removing the opaque footer strip behind the bar while tuning list & FAB clearances across Home, Discover, History, and Settings.
- **Optimized Material 3 Expressive Pill Physics**: Replaced simple translation scaling with dual-edge asymmetric spring physics (`leftEdge` / `rightEdge`), volume-preserving gel squash-and-stretch rendered cleanly in `Modifier.layout`, elastic end-cushion damping, crisp icon jump-and-settle springs, and live horizontal thumb scrubbing with velocity transfer.

### Included APK Downloads
- `entangle-0.2.2-arm64-v8a.apk` — Compact split ARM64 release APK (~54 MB, recommended for modern ARM64 phones).
- `entangle-0.2.2-universal.apk` — Universal release APK (`arm64-v8a` + `x86_64`, installs across ARM64 phones and x86_64 tablets/emulators).
- `entangle-0.2.2-debug.apk` — Universal debug APK (`arm64-v8a` + `x86_64`) with Privacy & Diagnostics telemetry enabled by default for evaluation.

---

## [0.2.1] - 2026-12-13

### Highlights
- **Dynamic Material 3 Expressive Navigation Bar**: Added a floating pill capsule navigation dock with continuous spring-physics sliding indicator (squash-and-stretch overshoot), dual-state filled/outlined icons, tactile press scaling, and an update badge indicator on Settings.
- **Full Pre-Release APK Matrix (All Updatable In-App)**: Every pre-release now ships **Universal (`arm64-v8a` + `x86_64`)**, **Split ARM (`arm64-v8a`)**, and **Debug (`arm64-v8a` + `x86_64`)** APKs signed with the persistent release keystore so every variant updates cleanly in-place via Settings -> App Updates.
- **Smart Variant Auto-Selection & Curated Changelogs**: In-app updater automatically picks the matching split `arm64-v8a` APK, `universal` APK (on non-ARM64 devices), or `-debug` APK (when running debug builds) and verifies SHA-256 against `SHA256SUMS.txt`.

### UI, Navigation & Performance
- Smooth horizontal `AnimatedContent` transition between **Books** and **Collections** with pinned search + connected `ButtonGroup` header and memoized sorting/grouping.
- Responsive `44.dp` GPU-accelerated staggered speed-dial FAB menu (`ToggleFloatingActionButton` + `graphicsLayer` motion + animated scrim + Back dismissal).
- Material 3 Expressive motion (`MotionScheme.expressive()`), `LoadingIndicator`, shape-morphing `ButtonDefaults.shapes()`, `IconButtonDefaults.toggleableShapes()`, and connected `ToggleButton` controls across Home, Profile, Onboarding, Settings, Word Lookup, and Connections.

### Included APK Downloads
- `entangle-0.2.1-arm64-v8a.apk` — Compact split ARM64 release APK (~54 MB, recommended for modern ARM64 phones).
- `entangle-0.2.1-universal.apk` — Universal release APK (`arm64-v8a` + `x86_64`, installs across ARM64 phones and x86_64 tablets/emulators).
- `entangle-0.2.1-debug.apk` — Universal debug APK (`arm64-v8a` + `x86_64`) with Privacy & Diagnostics telemetry enabled by default for evaluation.

---

## [0.2.0] - 2026-12-13

### Highlights
- Added **Material 3 Expressive** theming (`Material3 1.5.0-alpha18`), spring physics, interactive shape-morphing buttons, and expressive loading indicators.
- Built **end-to-end In-App GitHub Releases Updater** with SemVer matching, pre-release opt-in, SHA-256 verification, `REQUEST_INSTALL_PACKAGES` handling, and `EntangleUpdateFileProvider`.
- Added **Reader Profile & Local Reading Stats**, home corner profile avatar, and bottom-right Library FAB menu.
- Added privacy-preserving **PostHog Telemetry & Connection Relevance Feedback** controls.
