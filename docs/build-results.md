# Working MVP validation results

## Drive originals and the connected-book dock, 2026-12-08

The Redmi K50i was absent from ADB. The current Android checks used the API 35 x86_64 emulator. The historical phone results remain below and in the [retrieval benchmark](knowledge-engine-benchmark.md).

### Retrieval and storage

The Linux host indexed the same seven PDF originals used for the historical corpus (8,486 pages). The Rust PDF extractor produced 49,809 passages, where the historical Android corpus had 67,397. The fresh host database contained no imported neural vectors. The host profile used 21 passage anchors from the fresh index and 63 subsequent calls with the grouped-result cache disabled. The grouped query peaked at 62,928 KiB RSS. Times are p50 / p95.

| Grouped retrieval stage | Cold host | Warm host |
| --- | ---: | ---: |
| All channels | 52.45 / 94.57 ms | 50.05 / 92.43 ms |
| Typed relationships | 0.25 / 0.36 ms | 0.24 / 0.36 ms |
| Same concept | 1.61 / 4.47 ms | 1.36 / 3.98 ms |
| Semantic channel | 13.49 / 24.18 ms | 13.39 / 24.01 ms |
| Wording FTS | 13.02 / 33.99 ms | 13.05 / 34.25 ms |
| Wording phrases | 20.79 / 39.26 ms | 20.52 / 39.56 ms |
| BM25 | 12.51 / 27.55 ms | 12.46 / 28.26 ms |
| Bibliography | 0.10 / 0.14 ms | 0.09 / 0.15 ms |
| Context hydration | 0.21 / 0.27 ms | 0.21 / 0.28 ms |

The host database used 949,141,504 bytes, including 26,009,600 for the passages table, 9,052,160 for FTS tables, and 150,515,712 for evidence rows. The source PDFs are separate. The historical 67,397-passage Redmi run with neural vectors measured 173.7 / 222.0 ms warm grouped retrieval. The extraction method, model, and hardware differ between the runs.

For the PDF text fallback, a SQLite probe across these same seven books measured 6.42 / 14.61 ms to materialize the former full-passage query and 0.002 / 0.003 ms to read stored page counts. `EXPLAIN QUERY PLAN` used the existing document primary-key index and the edition/page index for older rows without a stored page count. The dock's bounded ordinal query used the existing `passages_edition_ordinal` index. The primary and dock readers use indexed page or ordinal windows without adding an index.

### PDF reading and ingestion

The API 35 emulator profiled original PDFs of 187 and 356 pages with two renderer sessions. Rendering at 1,100 pixels wide measured 52.0 / 136.7 ms for the first page with a fresh renderer, 24.9 / 31.8 ms for sequential page turns, and 30.6 / 151.5 ms for random pages. Peak process RSS was 286,456 KiB during the test. The profile includes local PDF reads.

An isolated 12,540,600-byte PDF produced 188 passages and reported one skipped page in each run. The pre-change emulator package took 1.749 s in one run. The updated package took 1.144, 1.387, and 1.449 s in three runs. These samples describe one local import. Bulk Drive throughput remains unmeasured.

### Release validation

The unsigned core arm64 release APK was 53,675,252 bytes and passed the 100 MB build gate. It uses R8 and resource shrinking, with the MiniLM model available as a separate import by default. The preceding local arm64 release build with MiniLM bundled was 76,844,043 bytes.

Rust formatting and all-features Clippy passed. The Rust workspace ran 162 passing tests and skipped the optional GGUF test that needs local weights. The 15 Android JVM tests, ktlint, Android lint, and the 30-test emulator suite passed. The suite includes the library import and History flow after an in-place schema-13 upgrade. Hardware, benchmark, and model-specific cases in the suite use opt-in arguments. Five Google Drive transfer fixtures exercised a 401 followed by renewal, folder access, missing files, upload, interrupted download and resume, edition-bound Range caching, and offload/rehydration with indexed data and position intact. Tablet-size checks used a 1,600 × 2,560 emulator surface at 240 dpi.

Live Picker authorization and transfers against a real account, the physical-device measurements, and a 200-book Drive run still require a signed build registered with Google and a connected physical device. Imports using the legacy parser retain the 64 MiB source limit. OCR remains outside the indexing pipeline.

## Human relevance annotation & benchmark v2 workflow, 2026-12-02

Added the offline-first human relevance annotation and versioned qrels pipeline in `docs/benchmarks/` without modifying production retrieval algorithms in `rust/entangle-core/src/`:

- **Standalone annotation UI (`docs/benchmarks/annotate.html`):** Self-contained offline HTML/CSS/JS review tool with RFC-4180 TSV import/export, side-by-side source/candidate book and passage cards, blind-review mode (`B`) hiding channel/rank/score until grades (`0`–`3`) are assigned, reveal toggle (`R`), confirmation dialogs protecting `verified-positive` and saved judgments, `localStorage` draft autosave, and keyboard-driven grading/navigation (`3`/`2`/`1`/`0`, `U`, `J`/`K`, `N`, `C`, `M`).
- **Candidate export & evaluator checks (`benchmark_connections.rs`, `evaluate_connections.py`):** Exported all 6 production channels (adding `bibliographic`) with optional multi-domain `domain` columns, strict grade (`0`–`3`) and status validation, duplicate-pair detection, SQLite `--db` passage validation, versioned `build-qrels --version --manifest`, `precision_caveat` warnings when negative labels are absent, `judged_coverage`, `per_query`, and `per_domain` metrics while keeping v1 `collected-qrels.tsv` reproducible.
- **Verification:** `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets --all-features --locked -- -D warnings`, and `cargo test --workspace --locked` passed (`156` passed, `0` failed, `1` ignored GGUF instruction-model test requiring `ENTANGLE_TEST_MODEL`). `python3 -m unittest discover -s docs/benchmarks` passed (`6` passed, `0` failed), exercising TSV quoting, grade `0` vs unjudged separation, SQLite `--db` validation errors, unjudged query metrics, and Node.js checks on the UI script. End-to-end validation against the local 67,397-passage seven-PDF corpus exported `701` deduplicated candidate pairs (`28` `verified-positive`, `673` `unjudged`, `0` missing/invalid DB references), cleanly parsed them with `annotate.html`, and reproduced the 28-target baseline metrics via `evaluate-qrels`. See [Benchmark v2 annotation guide](benchmarks/README.md).

## Hybrid retrieval optimization & evaluation workflow, 2026-12-02

Optimized `grouped_passage_relations()` without changing schema version (`v12`), adding external vector stores, or adding a second embedding/reranker model:

- **Rust workspace:** `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets --all-features --locked -- -D warnings`, and `cargo test --workspace --locked` passed (`156` passed, `0` failed, `1` ignored GGUF instruction-model test requiring `ENTANGLE_TEST_MODEL`), adding regression coverage for `>32`-item batch context hydration, cross-group duplicates, deterministic ordering, `other_books_only` isolation, empty/partial semantic fallback, bounded feedback, cache invalidation across passage/vector/model/feedback/assertion writes, and preserved quote offsets/locations.
- **Python evaluation suite:** `python3 -m unittest discover -s docs/benchmarks` passed (`2` passed, `0` failed), verifying candidate TSV export, qrels generation, strict separation of unjudged vs grade-0 candidates, and cross-channel duplication reporting.
- **Android builds & lint:** `infrastructure/android-build/build-rust.sh` and `android/gradlew -p android assembleDebug assembleAndroidTest ktlintCheck lintDebug testDebugUnitTest` passed (`6` JVM unit tests passed, `0` failed, `0` skipped).
- **Redmi K50i (`22041216I`, arm64-v8a):** With `minilm.zip` staged for the test run (`-e semanticBundle minilm.zip`), all `11` instrumentation tests across `NativeIntegrationTest`, `ConnectedPhoneRetrievalTest`, `WordDictionaryTest`, and `OpenRouterContractTest` passed (`0` failed, `0` skipped in `4.474 s`). Across 3 full-corpus (67,397-passage) benchmark rounds, uncached `grouped_passage_relations()` measured `173.7 ms` pooled warm median / `222.0 ms` pooled warm p95 (down from `474.3 ms` / `2,623.1 ms` pre-optimization baseline), `VmHWM` peaked at `67,980 KiB` (~66.4 MiB), and grouped union Recall@5 rose from `25/28` to `27/28` (Recall@20 `28/28`). See [Knowledge engine benchmark](knowledge-engine-benchmark.md).

## ONNX semantic retrieval (schema v12 baseline), 2026-12-02

Schema v12 replaces the experimental one-shot GGUF embedding action with FastEmbed 7.8.0 and ONNX Runtime 1.24.3 (`libonnxruntime.so` dynamically loaded by Rust `ort` for `arm64-v8a` and `x86_64`), keeping GGUF assistant generation separate. Validation results:

- **Rust workspace:** `cargo fmt --all -- --check`, `cargo clippy --locked --workspace --all-features --all-targets -- -D warnings`, and `cargo test --workspace --locked` passed (`153` passed, `0` failed, `1` ignored GGUF instruction-model test requiring `ENTANGLE_TEST_MODEL`), including real MiniLM bundle import, cancel/resume, v11 migration, partial-coverage lexical fallback, and untrusted ZIP checks.
- **Android builds & lint:** Debug (`137,356,706` bytes, ~131.0 MiB, `zipalign -P 16 -c 4` passed) and unsigned release APKs built for both `arm64-v8a` and `x86_64` with `libonnxruntime.so` 1.24.3 and bundled FastEmbed/ONNX Runtime licenses (`assets/licenses/`). `ktlintCheck`, `lintDebug`, and `testDebugUnitTest` (`6` passed, `0` failed) all passed.
- **API 35 x86_64 emulator:** Full instrumentation suite ran `29` tests (`25` passed, `4` skipped optional external-PDF/GGUF fixture tests, `0` failures), verifying `SemanticIndexTest` (WorkManager foreground indexing, duplicate prevention, cancel/resume, and follow-up indexing on new imports), `NativeIntegrationTest#packagedOnnxRuntimeResumesAnIsolatedLibrary`, and `SettingsSemanticUiTest`.
- **Redmi K50i (`22041216I`, arm64-v8a):** `11` isolated non-UI native/retrieval instrumentation tests passed (`0` failures), including `NativeIntegrationTest#packagedOnnxRuntimeResumesAnIsolatedLibrary` loading the packaged arm64 ONNX runtime; Compose Activity UI tests were verified on the API 35 emulator due to HyperOS background-activity launch restrictions (`result code=102`) on the physical device. Full 67,397-passage device indexing and retrieval metrics are recorded in [Knowledge engine benchmark](knowledge-engine-benchmark.md).

## Knowledge engine, 2026-12-01

Schema v11 passed 146 Rust tests, formatting and strict Clippy. The optional instruction-model generation test requires separate weights and was skipped. The on-device embedding runtime was exercised on the host with a genuine MiniLM-L6-v2 GGUF. The seven-PDF benchmark covers 67,397 indexed passages, a full populated database refresh, evidence preservation and measured retrieval and extraction quality. [Knowledge engine benchmark](knowledge-engine-benchmark.md)

The debug APK built for arm64-v8a and x86_64. ktlint, six Android JVM tests and 22 tests on a clean API 35 x86_64 emulator passed. Four optional device tests were skipped because they require separately supplied PDFs or model weights. The emulator verified document import and navigation back through nested reader connections.

## Discover, 2026-11-30

On an Android 15 emulator, a live Z-Library search for “Alice in Wonderland” opened in the browser tab. Anna’s Archive requested manual browser verification. The automated navigation test intercepts the browser intent and checks the exact search and browse URLs for both catalogues, including Unicode and reserved characters.

A free HTTPS transfer of *Alice’s Adventures in Wonderland* through Android DownloadManager produced a private library copy with the same SHA-256 as the source. The local index returned passages mentioning Alice. A separate transfer of an HTML page named as a PDF displayed a web-page warning and stayed out of the library. [Public-domain test source](https://raw.githubusercontent.com/GITenberg/Alice-s-Adventures-in-Wonderland_11/master/11-0.txt)

## Passage connections and feedback, 2026-11-30

The schema v8 debug APK builds for arm64-v8a and x86_64. Verification included 135 passing Rust tests, six passing Android JVM tests and 15 passing instrumented tests on an API 35 x86_64 emulator. The optional genuine-model test requires a separately provisioned GGUF and was skipped in this run. Rust formatting, strict Clippy, ktlint and Android lint passed. Android lint reported 20 warnings and one hint.

The tests cover two independently quoted relationships about the cerebellum, ranking changes for rated and previously unrated passage pairs, vote reversal, cache invalidation and preservation of passage IDs and notes during upgrade. Emulator checks exercised document import, the reader vote and reopen flow, graph evidence navigation, panel layout and the OpenRouter review contract with controlled responses.

## Original MVP validation

Validated on 2026-11-21. Source changes are pushed to https://github.com/Jefino9488/Entangle/tree/main. The deployed app has no demo library, fabricated graph or canned assistant responses.

## APK

App ID `dev.entangle.app`, version 0.1.0, minimum SDK 28, compile/target SDK 36. The debug APK includes arm64-v8a and x86_64 with actual Rust parsers, SQLite and llama.cpp.

- Build: `android/gradlew -p android assembleDebug` passed.
- Local artifact: `artifacts/entangle-mvp-debug.apk`.
- Size: 37,028,953 bytes, approximately 35.3 MiB.
- SHA-256: `70731f147d7dc63f2a9f494e23dc0e979c3be6fd58cc2e1d4f8e8cb2b30dc0a9`.
- APK v2 signature, ZIP alignment and all packaged native ELF LOAD segments passed 16 KiB alignment checks.
- Installed on the Redmi K50i and API 35 x86_64 emulator. Model weights are separate private files, excluded from APK and Git.

## Checks

| Check | Result |
| --- | --- |
| Rust workspace tests | 15 passed; genuine-model test skipped in default run |
| Rust core | 10 passed: real parsers, migration, UTF-8 offsets, limits, cross-connection pause, restart/resume, FTS, graph evidence and annotations |
| Explicit genuine-model host run | All 6 inference tests passed, including generation, valid citations, invented-ID rejection and fair evidence budgets |
| Rust formatting and Clippy | Passed; Clippy used all targets/features and `-D warnings` |
| Android APK and test APK builds | Passed |
| Kotlin formatting | ktlintCheck passed |
| Android lint | Passed, 0 errors and 14 warnings, mostly newer dependency notices and minor compatibility/style suggestions |
| Phone-window emulator | 5 passed: real native source processing, system picker/local copy, graph/assistant/source navigation, selected-text annotations and sheet scroll preservation |
| Tablet-window emulator | Side-panel preview/collapse preserved primary PDF scroll |
| Redmi K50i, observed model 22041216I / SDK 37 | Real native processing and genuine local-model generation both passed |

Phone emulation used 1080×1920 at 420 dpi; tablet emulation used 1920×1200 at 240 dpi. The verification script restores display overrides and rejects physical-device serials for layout changes. Fixtures are real generated documents in test code and are removed after tests.

## Actual inference

The separately provisioned Qwen2.5-0.5B-Instruct Q4_K_M model is 469 MiB, Apache-2.0; revision and checksum are in `models/README.md`. It answered the radial-nerve origin question from an actual imported passage and cited [1].

- Host: 10.9 seconds, approximately 641 MiB peak RSS.
- Redmi K50i: 8,270 ms for the tested answer with a 128-token output cap.
- Sampled phone app PSS: approximately 100–674 MiB. Sampling does not establish an exhaustive peak or a complete hardware benchmark.

The runtime caps one active request, four CPU threads, a 2,048-token context and 256 output tokens. It implements cancellation and releases model/context ownership after the request. Exact source cards accompany generated prose; citation validation establishes source identity rather than automatically verifying every claim.

## Local evidence

Generated reports are in `artifacts/verification/`: `mvp-rust-tests.txt`, `mvp-clippy.txt`, `mvp-android-checks.txt`, `mvp-emulator-matrix.txt`, `emulator-phone.txt`, `emulator-tablet.txt`, `redmi-k50i-mvp-native-model.txt`, `redmi-k50i-model-memory-samples.txt`, `inference-host-model.txt`, `inference-android-build.txt`, `mvp-apk-signature.txt`, and `mvp-native-alignment.txt`. Logs and binaries are excluded from source commits.

## Limits and next milestone

Source/text/passage/archive budgets are 64 MiB / 64 MiB / 10,000 passages / 128 MiB. Oversized inputs fail visibly, preserving the imported source. Scanned PDFs render visually but require OCR for text indexing. Protected/DRM content is not bypassed; text imports assume UTF-8.

*(Historical v1 note — superseded in schema v11/v12)*: At the initial 2026-11-21 MVP checkpoint, graph edges described co-occurrence and shared mentions while typed semantic relationship extraction and FastEmbed/ONNX dense vector retrieval were deferred. Both are now implemented in schema v12 (`grouped_passage_relations()`). OCR, rich EPUB/DOCX layout, EPUB CFIs, and optional server export/sync remain deferred.

Ferrous's reference build remains blocked by its locked Rust 1.97.1 requirement and absent Flutter configuration. Entangle's independent APK is verified. Dependency inventories and the original reference license are preserved; a production release needs a selected new-source license and artifact-specific notices.

## Startup and post-start memory measurement (API 35 emulator, 2026-12-21)

Harness: `infrastructure/android-build/measure-startup.sh` (5 cold starts, 3 s settle, PSS sampled after each start; x86_64 emulator, not the Redmi hardware).

| Build | Cold start median (min-max) | Post-start PSS median (min-max) |
| --- | --- | --- |
| Pre-warm tabs after 300 ms | 1,838 ms (1,730-2,091) | 124,367 KiB (124,085-189,293) |
| Compose tabs on demand | 1,787 ms (1,602-2,024) | 124,252 KiB (124,128-124,365) |

The cold-start ranges overlap and the median PSS differs by about 0.1%, so removing the pre-warm was not justified by measurement and was reverted. A macrobenchmark is still required to evaluate startup CPU and first tab-switch latency.

## Repeated-run tab-switch frame timing (API 35 emulator, 2026-12-21)

Harness: `infrastructure/android-build/measure_frames.py --serial emulator-5554 --runs 5` (startup `TotalTime`, then `gfxinfo` while tapping Discover → History → Settings → Home).

| Build | Start median | Janky frames median | p95 median |
| --- | --- | --- | --- |
| Pre-warm tabs after 300 ms | 1,802 ms | 10.00% | 77 ms |
| Compose tabs on demand | 1,775 ms | 9.78% | 117 ms |

Startup is unchanged within noise, but on-demand composition moves work into the first tab switches (p95 77 → 117 ms). The pre-warm is kept; these are emulator numbers, not Redmi hardware.

## SQLite page-cache measurement (host, 2026-12-21)

Harness: `cargo test -p entangle-core --release --locked sqlite_cache_size_benchmark -- --ignored --nocapture` (synthetic 20-document library indexed to tens of thousands of passages; one warm-up then five grouped retrievals per cache size).

| `cache_size` | Five grouped retrievals |
| --- | --- |
| 4 MiB (current default) | 0.2 ms |
| 16 MiB | 0.2 ms |
| 64 MiB | 0.2 ms |

No cache-size sensitivity was measurable at this corpus size, so the 4 MiB default was kept. `SqliteMemoryConfig` and `Store::open_with_memory` now allow the value to be changed when a representative library shows a difference.

## Macrobenchmark cold startup (API 35 emulator, 2026-12-21)

Harness: test-only `:benchmark` module (`StartupBenchmark`, `StartupTimingMetric` + `FrameTimingMetric`, 5 iterations, `ANDROID_SERIAL=emulator-5554 ./gradlew :benchmark:connectedBenchmarkAndroidTest`). Emulator numbers are not representative of the Redmi hardware.

| Build | TTID median (min-max) | Frames median | Frame CPU P50 / P95 / P99 |
| --- | --- | --- | --- |
| Pre-warm tabs | 1,077.8 ms (1,032.5-1,248.6) | 10 | 30.8 / 859.1 / 1,009.5 ms |
| Compose tabs on demand | 1,258.1 ms (1,136.0-1,294.5) | 10 | 34.5 / 1,022.7 / 1,071.2 ms |

The pre-warm is kept: removing it made both startup and frame CPU worse in this repeated-run harness.

## Baseline profile (API 35 emulator, 2026-12-21)

`BaselineProfileBenchmark` (test-only `:benchmark`) launched the app, walked all four tabs and generated a startup profile with 26,614 rules. AGP consumes `android/app/src/main/baselineProfiles/baseline-prof.txt` automatically: the release APK contains `assets/dexopt/baseline.prof` and `baseline.profm`, and `androidx.profileinstaller` is already on the classpath. The committed profile should be regenerated when major screens change. A repeat of the 5-iteration cold-start benchmark after packaging measured TTID median 1,227.8 ms (min 965.2, max 1,272.3) versus 1,077.8 ms before, i.e. no demonstrated improvement on the emulator within its variance; on-hardware measurement is required.

## Macrobenchmark startup memory (API 35 emulator, 2026-12-21)

`StartupBenchmark` now also collects `MemoryUsageMetric(Mode.Max, [HeapSize, RssAnon, Gpu])` over 5 cold starts (TTID median 1,189.7 ms in this run):

| Metric | Median | Min-max |
| --- | --- | --- |
| Heap max | 8,783 KiB | 8,074-9,035 KiB |
| Anonymous RSS max | 51,980 KiB | 51,320-52,516 KiB |

GPU memory was not reported on the emulator. These are startup figures; reader-paging memory still needs a book in the emulator library.

## Regression sweep after the A-01 splits (API 35 emulator, 2026-12-21)

- Instrumented suite: all 12 Compose classes pass, **35 tests** (`OK` for every class).
- `StartupBenchmark`: TTID median **1,222.9 ms** (min 1,035.8, max 1,661.7), 8 frames, heap max **8,359 KiB**, anonymous RSS max **51,288 KiB**, frame CPU P50 32.7 / P95 1,049.4 ms.
- arm64 release gate: **91,767,170 bytes**.

TTID varies by roughly ±15% between runs on this emulator, so only directional conclusions should be drawn from a single run.

## Reader regression after the page-preview split (API 35 emulator, 2026-12-21)

After moving page loading and window prefetch into `PagePreviewController`: `PdfReaderPagingTest` OK (3), `HomeAndReaderUiTest` OK (3), `ConnectedBookDockTest` OK (5).

## Verification sweep for the assistant/reader splits (API 35 emulator, 2026-12-21)

- Instrumented suite: all 12 Compose classes pass, **35 tests** (`OK` for every class).
- `StartupBenchmark`: TTID median **1,255.0 ms** (min 1,054.5, max 1,315.7), 10 frames, heap max **8,251 KiB**, anonymous RSS max **51,100 KiB**, frame CPU P50 30.7 / P95 1,004.4 ms.
- arm64 release gate: **91,767,602 bytes**.

These remain emulator numbers; TTID varies roughly ±15% between runs.

## Verification sweep for the bounds/folder policies (API 35 emulator, 2026-12-21)

- Instrumented suite: all 12 Compose classes pass, **35 tests**.
- `StartupBenchmark`: TTID median **1,274.3 ms** (min 1,086.3, max 1,614.7), 9 frames, heap max **8,811 KiB**, anonymous RSS max **51,848 KiB**, frame CPU P50 32.7 / P95 986.0 ms.
- arm64 release gate: **91,768,854 bytes**.

All metrics are within the recorded budgets; the emulator TTID still varies by roughly ±15% between runs.

## Verification sweep for the semantic-index split (API 35 emulator, 2026-12-21)

- Instrumented suite: all 12 Compose classes pass, **35 tests**.
- `StartupBenchmark`: TTID median **1,347.3 ms** (min 1,091.3, max 1,395.0), 9 frames, heap max **8,551 KiB**, anonymous RSS max **51,380 KiB**, frame CPU P50 36.2 / P95 1,101.3 ms.
- arm64 release gate: **91,769,489 bytes**.

TTID exceeded the 1,300 ms emulator budget in this run (and frame P95 exceeded 1,100 ms by 1.3 ms). The repeated-run history is 1,078 / 1,189 / 1,228 / 1,255 / 1,274 / 1,347 ms, so this is flagged for on-hardware measurement rather than treated as a confirmed regression; the budget is not being raised.

## Startup variance check (API 35 emulator, 2026-12-21)

`StartupBenchmark` with a fixed `CompilationMode.None()` and 10 iterations:

- TTID median **1,165.3 ms**, min 990.1, max 1,458.6, coefficient of variation **0.12**.
- Runs: 1,458.6 / 1,199.8 / 1,068.2 / 1,080.6 / 1,217.7 / 1,171.3 / 1,078.3 / 1,355.1 / 990.1 / 1,159.2 ms.
- Heap max 11,350.5 KiB, anonymous RSS max 49,114 KiB, frame CPU P95 998.1 ms.

With 12% run-to-run variation, the earlier 1,078-1,347 ms medians are not evidence of a regression. The 1,300 ms budget stays; on-hardware runs are still needed to measure it reliably.

## Automatic weak-label retrieval evaluation on the collected medical library (host, 2026-12-21)

Corpus: 12 user-supplied medical PDFs (781 MB), indexed with the medical domain profile into a temporary database: **62,139 passages**. No neural embedding model was installed, so `similar_meaning` used the built-in distributional fallback.

Labels: 40 randomly sampled source passages and **52 targets**, labelled when an exact 5-word phrase occurs exactly twice in the corpus, in two different books (`docs/benchmarks/auto_retrieval_eval.py build`). This is an automatic weak label, **not** a human relevance judgment, and it favours lexical channels by construction.

| Channel | Recall@5 | Recall@10 | Recall@20 | MRR |
| --- | --- | --- | --- | --- |
| relationships | 0.000 | 0.000 | 0.000 | 0.000 |
| same_concept | 0.296 | 0.358 | 0.396 | 0.297 |
| similar_meaning (distributional) | 0.433 | 0.492 | 0.592 | 0.328 |
| wording | 0.567 | 0.642 | 0.667 | 0.547 |
| lexical_bm25 | 0.517 | 0.554 | 0.567 | 0.418 |
| bibliographic | 0.000 | 0.000 | 0.000 | 0.000 |
| union, any channel | - | - | 0.717 | - |

Grouped-retrieval warm latency on this library: median **76.8 ms**, p95 **146.6 ms**, max 203.1 ms (target < 1,000 ms).

`relationships` and `bibliographic` score zero because the labels are exact-phrase twins, which do not require typed assertions or citations; this measures label suitability as much as the channels.
