# Performance and quality budgets

These are the ceilings a change must not regress. Each row records the measured
baseline, where it came from, and how it is checked. Values marked **TBD** have no
trustworthy baseline yet and must not be guessed: they need a macrobenchmark run
on the reference device first.

| Area | Measured baseline | Budget | Verification |
| --- | --- | --- | --- |
| Grouped retrieval, warm p95 (67,397 passages, Redmi K50i) | 222.0 ms (173.7 ms median) | p95 < 1,000 ms (published target); treat > 250 ms as a regression to explain | `entangle-core` `benchmark_connections` + `evaluate-retrieval` on the benchmark library |
| Grouped retrieval peak RSS | 66.4 MiB (`VmHWM`) | 96 MiB | Same run, `VmHWM` |
| Semantic indexing throughput (host, MiniLM INT8) | 249.9 passages/s | >= 200 passages/s | `SemanticIndexWorker` benchmark run |
| Semantic indexing peak RSS | 96.3 MiB | 128 MiB | Same run |
| Release APK, arm64 | 91,750,786 bytes | 95 MB soft budget; 100 MB hard gate | `:app:checkReleaseApkSize -PrustAbis=arm64-v8a` |
| Kotlin unit tests | 310 passing | must not decrease | `:app:testDebugUnitTest` |
| Rust workspace tests | 65 core + 93 bindings | must not decrease | `cargo test --workspace --exclude entangle-inference` |
| Android lint | 0 errors, 70 warnings | 0 errors; warnings must not increase | `:app:lintDebug` |
| `EntangleViewModel` size | 3,855 lines | 3,860 lines, lowered as slices move out | `ViewModelSizeBudgetTest` |
| Cold start, time-to-initial-display (API 35 emulator) | 1,347.3 ms median (runs vary 1,035-1,662; latest run over budget) | <= 1,300 ms median | `:benchmark:connectedBenchmarkAndroidTest` (`StartupBenchmark`) |
| Cold start, heap max | 8,551 KiB | 16 MiB | Same run, `MemoryUsageMetric` |
| Cold start, anonymous RSS max | 51,380 KiB | 96 MiB | Same run, `MemoryUsageMetric` |
| Tab switch, frame CPU p95 (API 35 emulator) | 1,101.3 ms | <= 1,100 ms | `:benchmark:connectedBenchmarkAndroidTest` |

## Rules

- A regression needs a measured explanation in the change report, not a silent
  budget increase.
- Budgets are measured on the same device and library as their baseline; host and
  phone numbers are not comparable.
- Test-count and lint-warning ratchets only move in the improving direction.
- Retrieval quality changes are evaluated with `docs/benchmarks/evaluate_connections.py`
  against judged qrels, never by latency alone.
