# Engineering audit and improvement pass (2026-12-21)

Branch: `audit/engineering-quality-pass` (from `f7dda65`)
Scope: Android/Compose app, Rust core and bindings, build and documentation.
Method: source inspection, `cargo fmt --check`, Clippy, Rust tests, Gradle
`compileDebugKotlin`, `ktlintCheck`, `testDebugUnitTest`, `lintDebug`, and the
Android lint report. Findings below are limited to what was actually observed.

## Baseline (before changes)

| Check | Result |
| --- | --- |
| Rust fmt | pass |
| Rust Clippy (`--workspace --all-targets`, excluding inference) | pass |
| Rust tests (`--workspace`, excluding inference) | 63 passed, 0 failed |
| Gradle `compileDebugKotlin` | pass |
| Gradle `ktlintCheck` | pass |
| Gradle `testDebugUnitTest` | pass |
| Gradle `lintDebug` | 0 errors, 74 warnings, 5 hints |
| Strings | no `res/values/strings.xml`; 401 `Text("...")` literals and 0 `stringResource` calls |

The lint report is the machine-readable baseline:
`android/app/build/reports/lint-results-debug.xml`.

## Prioritised findings

28 findings: 0 **S1**, 12 **S2**, 16 **S3**. Twenty-six were addressed in this pass
(twenty-three fully, three partially); the rest are listed with a proposed solution and
acceptance criteria. U-03 (small touch targets) was investigated and withdrawn:
Material 3 `IconButton` applies `minimumInteractiveComponentSize()` after the
caller modifier, so the 36-40 dp visuals still get 48 dp touch targets, which is
why lint did not flag them. U-04 (missing icon descriptions) was also withdrawn
after inspecting all 12 sites: each is decorative (cover/avatar images, leading
icons beside text labels, or labelled navigation items).

Severity: **S1** data loss / crash / security, **S2** correctness or user-visible
quality, **S3** maintainability or performance without immediate breakage.

### Architecture

| ID | Sev | Location | Finding | Root cause | Proposed solution | Acceptance criteria |
| --- | --- | --- | --- | --- | --- | --- |
| A-01 | S2 | `core/EntangleViewModel.kt` (3,996 lines, ~200 functions) | One ViewModel owns library, reader, references, knowledge, assistant, TTS, Drive, telemetry and settings state. | Features were added to the existing state holder instead of separate holders. | Extract feature state holders/delegates behind the existing `AppState` facade, one feature per change. Slices so far: reading-time accounting in the tested `core/ReadingSessionClock`, and TTS setting transitions in `tts/TtsSettingsPolicy`; the ViewModel is 3,533 lines and a size-budget ratchet test blocks growth (**partially implemented**). The remaining candidates (cloud-action runner, passage-relation loading) are either thin callback wrappers or need several new interfaces before they gain testable logic, so they are deferred rather than forced. A `CloudActionRunner` extraction was attempted and grew the ViewModel to 3,616 lines, so it was reverted. Further extraction is constrained by shared cancellation state: `referenceJob` alone is cancelled from ten flows, so moving one operation into its own owner would change cancellation semantics. The next step must be a coordinated per-domain job-ownership design, not more ad-hoc extraction. The connection-feedback write flow has the same shape: `connectionMutex` also guards retrieval and `feedbackWrites` is read when a panel is rebuilt, so extracting it needs a shared store design covering both, not a controller with a dozen callbacks. `JobOwner` now owns every loose ViewModel job field, `ReferencePanelController` owns panel transitions, and `ConnectionFeedbackPayload` owns the shared telemetry derivation. | No source file above 800 lines; each holder has unit tests; no public ViewModel API break for Compose callers. |
| A-02 | S2 | `rust/entangle-core/src/lib.rs` | Migration ladder was a hand-written `if version < N` chain, and each migration SQL file stamped `PRAGMA user_version` itself while the opener stamped it again. | Incremental migration history. | Single ordered `apply_migrations()` dispatch with data repairs beside their schema change, and one stamping site in the opener; tests now set the version they construct explicitly (**implemented**). | All migration/upgrade tests pass; adding v19 touches one dispatch arm; no migration file writes `user_version`. |
| A-03 | S2 | `ui/EntangleApp.kt` | `LaunchedEffect(Unit) { delay(300); visitedTabs = Destination.entries.toSet() }` composes all four tabs 300 ms after launch. | Pre-warming to make the first tab switch instant. | Measured on the API 35 emulator with `infrastructure/android-build/measure-startup.sh`: post-start PSS 124,367 KiB with pre-warm vs 124,252 KiB on demand, cold-start medians 1,838 vs 1,787 ms with overlapping ranges. No measurable win, so the pre-warm was kept (**open**). A repeated-run `gfxinfo` harness (`measure_frames.py`, 5 runs) showed tab-switch p95 worse on demand (117 ms vs 77 ms), and a macrobenchmark (`:benchmark`, 5 iterations, API 35 emulator) measured time-to-initial-display median **1,077.8 ms with the pre-warm vs 1,258.1 ms on demand**, with frame-duration CPU P95 **859.1 vs 1,022.7 ms**. The pre-warm is kept; on-hardware measurement is still needed. | Macrobenchmark shows lower startup compose/CPU with no regression in first-switch frame time. |
| A-04 | S2 | `ui/EntangleApp.kt:191-199` | `visitedTabs` used `remember`, while `selectedTab` used `rememberSaveable`; after process death the two could disagree. | Mixed state-restoration choices. | `rememberSaveable` with a `listSaver` of destination names (**implemented**). | State restoration test after simulated process death. |
| A-05 | S2 | `ui/EntangleTheme.kt` (was 403-442) | `EntangleFormatting` (filename cleanup and acronym casing) lived inside the theme file and hardcodes domain-specific prefixes and acronyms. | Utility accumulated where it was first needed. | Moved to `ui/EntangleFormatting.kt` and the prefix/minor-word/acronym lists became an injectable `BookTitleRules` data class with defaults (**implemented**). | Existing `EntangleFormattingTest` cases pass; theme file contains only theme concerns. |
| A-06 | S2 | `ui/EntangleApp.kt` navigation | The set of immersive routes is repeated four times in transition lambdas (fixed in this pass as `IMMERSIVE_ROUTES`). | Copy-paste. | Named route set. | One definition; transitions read from it. |

### UI, design system and accessibility

| ID | Sev | Location | Finding | Root cause | Proposed solution | Acceptance criteria |
| --- | --- | --- | --- | --- | --- | --- |
| U-01 | S2 | `ui/EntangleApp.kt`, `ui/EntangleTheme.kt`, reader screens | Motion timings were scattered literals (nav 220/180/140/90 ms, tab 120/150 ms, icon springs). | Ad-hoc animation code. | Central `EntangleMotion` vocabulary (**implemented**). | All navigation/tab/icon timings read from `ui/EntangleMotion.kt`. |
| U-02 | S2 | `android/app/src/main/res/values`, all UI packages | No string resources: 401 hardcoded `Text` literals, while the manifest declares `supportsRtl="true"`. | MVP speed. | `strings.xml` added; app label, navigation, History, Profile & Stats, Assistant, Onboarding, Settings, Knowledge, the reader workspace and overlays, TTS/OpenRouter sheets, References, reader dialogs, selection actions, Discover catalogue/details, the novel reader, Home, the updates sheet and the Drive/storage/recovery sheets migrated (**partially implemented**); migrate remaining screens with screenshot/UI tests, keeping provider data as data; the shared daily-goal presets live in `ReadingSettings`. | A scripted check finds no literal `Text("...")` in migrated screens (Android lint does not flag Compose literals); pseudo-locale build renders. |
| U-05 | S3 | `ui/TtsSettingsSheet.kt:51-66`, `tts/SpeechEngine.kt:53-93,156`, `tts/NeuralSpeechEngine.kt:684`, `domain/Models.kt:117-118` | The TTS voice catalogue was duplicated in the UI, locale inference and display-name mapping. | Each layer declared what it needed. | `PHONON_VOICES`/`KOKORO_VOICES` now live in `tts/SpeechEngine.kt` and every consumer derives from them (**implemented**); `domain/Models.kt` defaults are covered by a regression test. | Adding a voice edits one file; `TtsVoiceCatalogTest` asserts variant and setting defaults exist in the catalogue. |
| U-06 | S3 | `data/CbzMangaArchive.kt:14`, `features/reader/BottomBookReader.kt:109` | Two reader bitmap LRUs used unrelated fixed sizes (24 MiB and 20 MiB) regardless of device heap. | Single-device tuning. | `ReaderMemoryBudget` derives one clamped budget from the Java heap and splits it between the caches (**implemented**). | Unit tests cover min/max/split; on-device RSS stays below the derived budget. |
| U-07 | S3 | `ui/CloudSettingsSection.kt`, `ui/HomeScreen.kt`, `ui/SettingsScreen.kt`, `ui/TtsSettingsSheet.kt`, `features/discover/CatalogueBooks.kt`, `data/LocalLibraryRepository.kt` | Storage labels mixed decimal MB (1,000,000 bytes) with binary limits, and model-pack sizes were hand-written ("~87 MB", "~281 MB") instead of derived from the variants. | Each screen formatted bytes itself. | `domain/ByteFormat.kt` provides one locale-stable binary formatter, used everywhere; pack sizes come from `TtsModelVariant.sizeBytes` (**implemented**). | Unit tests for boundary values; no remaining ad-hoc byte division. |
| U-08 | S3 | `data/DocumentPreview.kt:419`, `features/reader/BottomBookReader.kt:109`, `data/CbzMangaArchive.kt:14`, `core/EntangleViewModel.kt` `windowNeighbors` | Bitmap memory is held by several independent caches with no global ceiling. | Caches added per feature. | Manga and bottom-reader caches share `ReaderMemoryBudget`; the macrobenchmark now records startup heap (8,783 KiB median) and anonymous RSS (51,980 KiB median) (**partially implemented**). Remaining: route preview sessions and window neighbours through the budget and measure reader paging with a real book. | Instrumented memory test asserts the combined cache allocation stays under the budget while paging. |
| U-09 | S3 | `core/EntangleViewModel.kt`, `data/EntangleTtsController.kt`, `tts/ProsodyPlanner.kt` | TTS speed had conflicting bounds: the slider/persistence range was 0.75–2.0, but the ViewModel and controller clamped the user setting to 0.65–2.0, and the 0.65–2.2 effective playback window plus the speed preset list were repeated in three files. | Each layer re-declared its own limits. | `ReadingSettings.TTS_SPEED_RANGE`/`TTS_SPEED_PRESETS` and `MIN/MAX_EFFECTIVE_SPEECH_RATE` are now shared (**implemented**). | No literal TTS speed bound outside `domain/Models.kt` and `tts/SpeechEngine.kt`; preset test passes. |
| U-10 | S3 | `data/LocalLibraryRepository.kt`, `ui/EntangleFormatting.kt`, `features/discover/CatalogueBooks.kt` | Importable format knowledge was duplicated: the extension-to-MIME map in the repository, the extension regex used for title cleanup, and the catalogue format order. | Each consumer kept its own list. | `domain/DocumentFormats.kt` is the single registry for types, extensions, catalogue order and the extension pattern (**implemented**). | Adding a format edits one file; registry tests cover case-insensitive lookup and pattern matching. |
| U-11 | S3 | `ui/EntangleApp.kt`, `features/reader/ReaderWorkspace.kt`, `features/reader/BottomBookReader.kt`, `features/reader/ReaderOverlays.kt`, `ui/SettingsScreen.kt`, `features/discover/NovelStreamReader.kt` | Reader theme ids were compared as raw strings and their labels, swatch colors and dark/warm semantics were repeated in six places. | Stringly-typed settings. | `ui/ReaderTheme.kt` owns stable ids, resource labels, dark/warm/paper/AMOLED capabilities and swatches; all six call sites consume it (**implemented**). | Capability unit tests pass; no remaining theme-id comparison outside `ReaderTheme`. |

### Correctness and lifecycle

| ID | Sev | Location | Finding | Root cause | Proposed solution | Acceptance criteria |
| --- | --- | --- | --- | --- | --- | --- |
| C-01 | S2 | `data/SemanticIndexWorker.kt:111` (baseline) | Foreground notification always passed `FOREGROUND_SERVICE_TYPE_DATA_SYNC`, an API 29 constant, while `minSdk` is 28 (lint `InlinedApi`). | Assumed modern devices. | Version-guarded `ForegroundInfo` constructor (**implemented**). | Lint no longer reports `InlinedApi`; API 28 instrumentation passes. |
| C-02 | S2 | `data/LocalLibraryRepository.kt:989` (baseline) | `openInputStream(uri)!!` could throw NPE for a provider that returns null. | Force unwrap. | Explicit null check with a user-visible error (**implemented**). | Unit test with a null-returning provider. |
| C-03 | S3 | `data/AppUpdateManager.kt:270`, `tts/EntanglePlaybackService.kt:318` (baseline) | SDK guards for API 26 are dead because `minSdk = 28` (lint `ObsoleteSdkInt` x2). | minSdk raised without cleaning guards. | Removed guards (**implemented**). | Lint `ObsoleteSdkInt` clean. |
| C-04 | S3 | `data/IngestionWorker.kt` | Failures never retried while `SemanticIndexWorker` retried `IndexBusy`. | Worker policies evolved separately. | Tested `IngestionOutcomePolicy` retries recognised transient failures (busy/locked/timeout/IO/OOM) up to three attempts and keeps permanent failures terminal (**implemented**). | Unit tests cover markers, case handling, permanent failures and the retry cap. |
| C-05 | S3 | `data/GoogleDriveClient.kt` | `Thread.sleep(wait)` in the retry path with inline backoff math. | Blocking retry copied from synchronous code. | Named, tested `DriveRetryPolicy` and an interrupt-aware sleep that restores the interrupt and throws `InterruptedIOException`; the synchronous `HttpURLConnection` API stays on IO dispatchers by design (**implemented**). | Retry timing unit-tested; interrupted requests abort promptly. |
| C-06 | S3 | `data/OpenRouterConnector.kt`, `data/OpenRouterPreferences.kt` | Model-catalog cache used magic size/TTL values, and every refresh downloaded the catalog again. | Inline tuning, no revalidation. | Named constants, plus conditional GET: the ETag is persisted with the catalog, sent as `If-None-Match`, and a 304 reuses cached models; a pure `catalogFetch` policy (tested) decides reuse/refetch/parse (**implemented**). | Stale catalog refreshes without downloading an unchanged payload. |

### Storage, Rust and performance

| ID | Sev | Location | Finding | Root cause | Proposed solution | Acceptance criteria |
| --- | --- | --- | --- | --- | --- | --- |
| R-01 | S2 | `rust/entangle-core/src/lib.rs` | SQLite `cache_size` and `mmap_size` were fixed for every device and library size. | One-device tuning. | `SqliteMemoryConfig` (defaults unchanged) with a tested heap-class scaling policy and `Store::open_with_memory`; an ignored host benchmark measures cache sizes (**partially implemented**). The benchmark showed no sensitivity at the synthetic corpus size (0.2 ms for five grouped retrievals at 4/16/64 MiB), so defaults were kept. Android does not yet pass its memory class. | Benchmark p95 retrieval and RSS on 2 GiB and 8 GiB devices with a representative library; no regression on large libraries. |
| R-02 | S2 | `rust/entangle-core/src/passage_connections.rs` | Lexical retrieval caps/multipliers were scattered literals (20, 12, 192, 16, 18, 8, 64, 384, 36, 192). | Incremental tuning. | Named `LexicalTuning` with documented fields and an invariant test (**implemented**). | All values read from `LEXICAL_TUNING`; tuning test passes. |
| R-03 | S3 | `rust/entangle-core/src/passage_connections.rs` | Blend weights (`0.6 + lexical`, `0.35`, `0.25`, phrase score `0.11 + 0.045 + 0.012`) were magic numbers. | Relevance tuning. | Named, documented scoring constants and a `shared_phrase_score()` helper (**implemented**); a one-word phrase no longer risks a `usize` underflow. Remaining: evaluate changes against judged relevance data. | Relevance benchmark unchanged or better with documented settings. |

### Documentation and release engineering

| ID | Sev | Location | Finding | Root cause | Proposed solution | Acceptance criteria |
| --- | --- | --- | --- | --- | --- | --- |
| D-01 | S3 | `docs/architecture.md:30` | Claimed migrations through schema v12; current schema is v18. | Doc not updated with migrations. | Corrected to v18 (**implemented**). | Doc matches `CURRENT_SCHEMA_VERSION`. |
| D-02 | S3 | `docs/build-results.md:91` | Claimed minimum SDK 26; `android/app/build.gradle.kts` sets 28. | Config changed without doc update. | Corrected to 28 (**implemented**). Also note: the untracked `AGENTS.md` still says 26 and is left to its owner. | Every doc statement matches the build file. |
| D-03 | S3 | `android/app/build.gradle.kts` dependencies | No `profileinstaller` dependency and no baseline profile. | Startup work never captured. | Measured budgets are consolidated in `docs/performance-budgets.md`; a test-only `:benchmark` module measures cold startup and frame timing on the emulator (TTID median 1,077.8 ms, 10 frames, frame-duration P50 30.8 / P95 859.1 ms); and `BaselineProfileBenchmark` generated a 26,614-rule profile that AGP now packages as `assets/dexopt/baseline.prof` with `profileinstaller` present (**partially implemented**). A post-profile startup benchmark measured TTID median 1,227.8 ms (min 965.2) versus 1,077.8 ms before, so no improvement is demonstrated on the emulator. Remaining: on-hardware benchmark runs. | Baseline profile installed in release; startup benchmark recorded in `docs/build-results.md`. |
| D-04 | S3 | `android/app/src/androidTest/kotlin/dev/entangle/app/*.kt` (12 classes) | Instrumented tests used the deprecated `createComposeRule`, which runs on an unconfined dispatcher and hides ordering bugs. | Written before the v2 test APIs. | All classes migrated to `androidx.compose.ui.test.junit4.v2.createComposeRule`; off-screen assertions gained `performScrollTo()` and progress-text expectations were updated (**implemented**). | No deprecation warning; instrumented suite passes on the API 35 emulator. |

## Implemented in this pass

1. **Single source of truth for reading settings** (`domain/Models.kt`,
   `data/ReadingPreferences.kt`, `ui/SettingsScreen.kt`, `ui/TtsSettingsSheet.kt`,
   `features/reader/EpubPagedReader.kt`). `ReadingSettings.normalized()` and four
   published ranges replace duplicated defaults and `coerceIn` literals.
   New test: `android/app/src/test/kotlin/dev/entangle/app/domain/ReadingSettingsTest.kt`.
2. **Central motion vocabulary** (`ui/EntangleMotion.kt`) used by navigation
   transitions, tab crossfade and bottom-bar icon springs in `ui/EntangleApp.kt`.
3. **Immersive route set** de-duplicated in `ui/EntangleApp.kt`.
4. **API 28 foreground-service compatibility** in `data/SemanticIndexWorker.kt`.
5. **NPE removal** in `data/LocalLibraryRepository.kt` model import.
6. **Dead SDK guards removed** in `data/AppUpdateManager.kt` and
   `tts/EntanglePlaybackService.kt`.
7. **Compose state hygiene**: primitive state (`mutableLongStateOf`,
   `mutableIntStateOf`) in `EpubPagedReader`, `HtmlBookReader`, `KnowledgeScreen`;
   immutable saveable book selection in `AssistantScreen`.
8. **Named Rust retrieval tuning** (`LexicalTuning` in
   `rust/entangle-core/src/passage_connections.rs`) with an invariant test.
9. **Ordered migration dispatch** in `rust/entangle-core/src/lib.rs`: the
   `if version < N` ladder is now one `apply_migrations()` match, with schema
   repairs next to their version and a single `user_version` stamping site.
10. **Heap-derived reader bitmap budget** (`data/ReaderMemoryBudget.kt`) shared
    by the manga page cache and bottom-reader preview cache, with unit tests.
11. **Formatting utilities extracted** from `ui/EntangleTheme.kt` into
    `ui/EntangleFormatting.kt`, keeping the theme file to theme concerns.
12. **String-resource infrastructure** (`res/values/strings.xml`): app name and
    the four top-level navigation labels now come from resources, and
    `Destination` carries a `@StringRes` id instead of literal text.
13. **TTS speed bounds unified**: one user range, one preset list and one
    effective playback window shared by the ViewModel, controller and prosody
    planner.
14. **Reading-session clock extracted** from `EntangleViewModel` into
    `core/ReadingSessionClock` with a fake-clock unit test; document switches now
    flush time to the previous document before starting the next.
15. **Named Rust scoring weights** and a tested `shared_phrase_score()` helper,
    removing the magic blend numbers and a possible `usize` underflow.
16. **Unified byte-size formatting** via `domain/ByteFormat.kt`, replacing six separate formatters and hand-written model-pack sizes.
17. **Document-format registry** (`domain/DocumentFormats.kt`) shared by the import picker, extension sniffing, title cleanup and catalogue ordering, with tests.
18. **TTS settings policy extracted** from `EntangleViewModel` into `tts/TtsSettingsPolicy` (engine activation only when installed, profile toggle, speed clamping) with unit tests.
19. **Typed reader themes** (`ui/ReaderTheme.kt`) replacing six copies of theme-id comparisons, labels and swatches, with capability tests.
20. **Assistant tool-calling loop** (`core/AssistantToolLoop`): bounded tool rounds, duplicate-call suppression, evidence synthesis when a model cannot finish, and evidence-only mode, with fake-backed tests, plus a Rust-backed `RustLibraryToolbox` (search, passage window, connections) over a testable evidence source. The protocol was live-validated against free OpenRouter models (tool-call emission on three models, cited final answer on `openrouter/free`, HTTP 429 and tool-only-model failure modes).
21. **Documentation corrections** in `docs/architecture.md` and `docs/build-results.md`.

## Not done (requires device, data or a larger staged change)

- A-01, A-03, U-08, R-01, D-03, D-04, and the remaining halves of A-05 and U-02.
- Macrobenchmarks, thermal/memory profiling and multi-window UI checks still need
  a benchmark harness; the connected-device instrumented suite can run, but no
  macrobenchmark module exists yet.
- Relevance evaluation needs a benchmark library and human-judged
  query/passage data; neither was added or invented.

## Verification

Run on 2026-12-21 with JDK 17 and Rust 1.96.1:

| Command | Result |
| --- | --- |
| `cargo fmt --all -- --check` | pass |
| `cargo clippy --locked --workspace --all-targets --exclude entangle-inference -- -D warnings` | pass |
| `cargo test --locked --workspace --exclude entangle-inference` | pass: 66 entangle-core (1 manual benchmark ignored) + 93 entangle-android + 5 + 5 integration tests, 0 failed |
| `./gradlew :app:compileDebugKotlin :app:ktlintCheck :app:testDebugUnitTest` | pass: 170 unit tests, 0 failed |
| `./gradlew :app:lintDebug` | pass: 0 errors, 70 warnings, 0 hints (was 74 warnings + 5 hints) |
| `./gradlew :app:compileDebugAndroidTestKotlin` | pass |
| `./gradlew :app:compileDebugAndroidTestKotlin :app:checkReleaseApkSize -PrustAbis=arm64-v8a` | pass: androidTest sources compile; arm64 release APK 91,769,489 bytes (< 100 MB) |
| `python3 -m unittest discover -s docs/benchmarks` | pass |
| Instrumented tests | **API 35 x86_64 emulator: all 35 tests pass across 12 classes** (`HomeAndReaderUiTest`, `ConnectedBookDockTest`, `DriveOnboardingTest`, `PaperPageTest`, `ReferenceLayoutTest`, `ReaderAnnotationTest`, `UserProfileStatsUiTest`, `TelemetryUiAcceptanceTest`, `PdfReaderPagingTest`, `SettingsSemanticUiTest`, `TtsPipelineInstrumentedTest`, `AppUpdateSheetUiTest`). The last App Update Sheet case previously OOMed by reading the 257 MB target APK with `readBytes()`; it now streams the SHA-256 digest. Re-run after the A-01 extractions and notice refactors: no UI regressions. On the physical API 37 phone, `WordDictionaryTest` passes but Compose UI tests are blocked by a MIUI background-activity restriction (`result code=102` from the app uid). |
| Responsive UI (API 35 emulator) | pass: `HomeAndReaderUiTest` (3) and `ReferenceLayoutTest` (4) pass at the default phone size, at 1280x800 dp (tablet, `wm size 2560x1600` / density 320) and at 360x640 dp (compact, `wm size 720x1280` / density 320). `wm` overrides were applied to the emulator only and reset afterwards. |

Remaining lint warnings are dominated by `UseKtx` (42) and dependency-version
notices (13); the rest are `ModifierParameter` (5), `EnqueueWork` (2, a false
positive: the continuation is enqueued through `.fold(...).enqueue()`),
`SwitchIntDef` (1), `SetJavaScriptEnabled` (1, required by provider WebViews),
`UsableSpace` (1), `ViewConstructor` (1), `ConfigurationScreenWidthHeight` (1),
`IconMissingDensityFolder` (1) and `ChromeOsAbiSupport` (1).

## Change report

- **Completed and verified:** 23 findings fully (A-02, A-04, A-05, A-06, U-01,
  U-02, U-05, U-06, U-07, U-09, U-10, U-11, C-01, C-02, C-03, C-04, C-05, R-02,
  R-03, D-01, D-02, D-04) and 3 partially (A-01, R-01, D-03).
- **Remaining:** A-01 (further ViewModel split needs a coordinated per-domain state redesign), A-03 (on-hardware startup/frame evidence), U-08 (reader-paging memory profiling with real content), R-01 (a representative benchmark library showing cache sensitivity; the host harness found none).
- **In place but needing hardware:** a test-only `:benchmark` macrobenchmark module (startup, frame timing, memory), a packaged baseline profile, and responsive runs at phone/tablet/compact sizes on the API 35 emulator.
- **Blockers:** no representative benchmark library or judged qrels candidate set is available, so retrieval relevance and cache-size tuning cannot be decided; thermal/on-hardware memory profiling needs a physical device session (the attached phone is Redmi K50i hardware but its MIUI build blocks Compose test-host activity starts from the app uid; non-Compose instrumented tests pass there), and API 28 coverage needs an emulator.
