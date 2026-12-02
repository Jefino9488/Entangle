# Knowledge engine benchmark

## Human relevance annotation & qrels v2 workflow

To measure judged precision alongside recall without treating unjudged candidates as grade `0`, Entangle provides an offline-first human relevance annotation pipeline in [benchmarks/README.md](benchmarks/README.md):

- **Candidate export (6 production channels + standalone dense/lexical):** `benchmark_connections export-candidates` extracts deduplicated `(source_passage_id, candidate_passage_id)` pairs retaining `all_channels`, per-channel best rank/score (`channel_details`), and verified baseline targets while keeping passage excerpts local outside Git.
- **Standalone offline review UI:** [annotate.html](benchmarks/annotate.html) loads `candidates-review.tsv` completely offline with side-by-side book/passage cards, blind-review mode (`B`) hiding channel/rank/score until grading (`0–3`), reveal toggle (`R`), confirmation guards for `verified-positive` or saved judgments, local draft autosave, and RFC-4180 TSV export.
- **Versioned qrels & validation:** `evaluate_connections.py build-qrels` writes versioned qrels (e.g., `collected-qrels-v2.tsv`) with strict grade/status validation, duplicate detection, SQLite `--db` passage checks, explicit `label_breakdown` provenance, `precision_caveat` warnings when zero negative labels exist, `judged_coverage`, `per_query`, and optional multi-domain `per_domain` rollups while keeping the v1 [collected-qrels.tsv](benchmarks/collected-qrels.tsv) baseline reproducible.

## Optimized hybrid grouped retrieval (schema v12), 2026-12-02

After shipping FastEmbed ONNX dense retrieval, stage-level instrumentation on the full 67,397-passage seven-PDF corpus (`library.sqlite`, MiniLM INT8 fingerprint `e4976e08665e0e67ca06290eaf52c90fd1be772bc7bcb18fe5bb7c305a69b38c`) identified the exact latency and ranking bottlenecks in `grouped_passage_relations()` (all uncached via `grouped_passage_relations_uncached()`):

1. **Per-candidate graph/table scans (`equivalent_concepts` + `CO_OCCURS_WITH`):** Calling `concept_overlap_score` per candidate re-ran `equivalent_concepts`, and `SAME_AS` / typed-assertion lookups lacked partial indexes to skip 687k+ `CO_OCCURS_WITH` rows.
2. **Repeated B-tree scans in `dense_hits()` and `SourceVectorContext`:** `dense_hits()` joined `semantic_vectors` against `passages` and `document_editions` for every row before scoring cosine similarity, and `SourceVectorContext::preload` scanned `passage_embeddings_model` instead of primary-key batches.
3. **Unbounded FTS + stem-vs-surface IDF bug in `wording`:** `lexical_candidates()` queried `passage_terms` (which indexes surface tokens) with Snowball stems, giving inflected common words `df = 0` and crowding domain terms out of the FTS query, while `relevance::terms()`/`phrases()` allocated a `BTreeSet` per word and ran unbounded FTS joins.
4. **Length-truncated `same_concept` lookups:** `same_concept` queried only the top 6 concepts by string length, lacked concept specificity (IDF) weighting, blocked multi-concept bonuses at `score >= 1.5`, and scanned unfiltered `concept_mentions` in SQLite index order.
5. **Unbatched context hydration (~160 round trips/query):** `passage_context()` ran separately for each result across overlapping groups (`29.2%` duplicate slots across groups at rank 20).

Optimizations applied in `entangle-core`: partial indexes (`idx_relationships_same_as_*` and `idx_relationships_typed_*`), sequential `semantic_vectors` scan with top-K deferred hydration, per-query `SourceOverlapContext` and `SourceVectorContext` with IDF concept specificity, bounded surface+stem DF/FTS queries, batched 32-passage context hydration (`passage_contexts_batch`), bounded relevance-scaled user feedback, and `CacheEpoch` (`PRAGMA data_version` + `total_changes()`) cache invalidation.

### Relevance quality (`collected-qrels.tsv`, unjudged kept separate)

Evaluated with `evaluate_connections.py evaluate-qrels` over the 13 cross-book queries and 28 verified grade-3 targets in [collected-qrels.tsv](benchmarks/collected-qrels.tsv). Unjudged returns (`142` `@5` / `316` `@10` in the post-optimization union) are counted explicitly rather than treated as negative (`grade 0`); with zero negative judgments currently recorded, `judged_precision@5` and `judged_precision@10` remain `1.00`.

| Channel | Baseline R@5 / R@10 / R@20 | Optimized R@5 / R@10 / R@20 | Baseline -> Opt MRR@20 | Opt NDCG@5 / @10 |
| --- | --- | --- | --- | --- |
| `same_concept` | 5/28 · 7/28 · 8/28 (17.9% / 25.0% / 28.6%) | **9/28 · 13/28 · 16/28** (32.1% / 46.4% / 57.1%) | 0.148 -> **0.360** | 0.300 / 0.346 |
| `similar_meaning` (ONNX + concept) | 22/28 · 25/28 · 26/28 (78.6% / 89.3% / 92.9%) | **24/28 · 26/28 · 26/28** (85.7% / 92.9% / 92.9%) | 0.686 -> **0.684** | 0.648 / 0.688 |
| `wording` (contextual + phrase) | 15/28 · 16/28 · 18/28 (53.6% / 57.1% / 64.3%) | **15/28 · 21/28 · 24/28** (53.6% / 75.0% / 85.7%) | 0.594 -> **0.730** | 0.563 / 0.637 |
| `lexical_bm25` | 19/28 · 23/28 · 25/28 (67.9% / 82.1% / 89.3%) | 19/28 · 23/28 · 25/28 (67.9% / 82.1% / 89.3%) | 0.599 -> 0.599 | 0.543 / 0.597 |
| Standalone dense (ONNX) | 21/28 · 22/28 · 26/28 (75.0% / 78.6% / 92.9%) | 21/28 · 22/28 · 26/28 (75.0% / 78.6% / 92.9%) | 0.615 -> 0.615 | 0.589 / 0.600 |
| **Grouped union** | 25/28 · 27/28 · 28/28 (89.3% / 96.4% / 100%) | **27/28 · 27/28 · 28/28** (96.4% / 96.4% / 100%) | — | — |

At `k = 20`, the six production channels occupy `986` total slots across `698` unique candidates (`288` duplicate slots, `29.2%` duplication rate, `190` multi-channel candidates led by `lexical_bm25+wording` (`125`) and `lexical_bm25+similar_meaning` (`86`)). Batch hydration fetches context once per unique candidate ID.

### Latency comparison (host & Redmi K50i, uncached)

| Platform & workload | Recorded pre-opt baseline (warm med / p95) | Session reproduced baseline (warm med / p95) | Post-opt uncached (warm med / p95) |
| --- | --- | --- | --- |
| Host FTS5/BM25 | 17.4 ms / 37.1 ms | 14.1 ms / 28.8 ms | **14.4 ms / 31.2 ms** |
| Host Dense exact scan | 68.9 ms / 132.7 ms | 61.6 ms / 67.5 ms | **32.4 ms / 38.7 ms** |
| Host Grouped union | 178.9 ms / 717.9 ms | 141.5 ms / 515.1 ms | **74.4 ms / 97.9 ms** |
| Redmi K50i FTS5/BM25 (pooled 3 rounds) | 41.9 ms / 68.9 ms | 41.8 ms / 107.8 ms | **26.2 ms / 57.4 ms** |
| Redmi K50i Dense exact scan (pooled 3 rounds) | 238.9 ms / 243.8 ms | 241.5 ms / 1,732.2 ms | **91.6 ms / 106.4 ms** |
| **Redmi K50i Grouped union (pooled 3 rounds)** | 474.3 ms / 2,623.1 ms | 545.0 ms / 5,899.8 ms | **173.7 ms / 222.0 ms** (cold med 197.4 ms) |

Per-round Redmi K50i `evaluate-retrieval` grouped warm latencies (target `< 1,000 ms` p95): Round 1 `179.6 ms` med / `265.3 ms` p95 (cold `244.8 ms`), Round 2 `173.2 ms` med / `221.3 ms` p95 (cold `177.3 ms`), Round 3 `173.1 ms` med / `222.0 ms` p95 (cold `178.6 ms`), max across all 117 warm calls `276.3 ms`. Process peak resident memory during 67,397-passage grouped profiling on Redmi K50i stayed bounded at `VmHWM = 67,980 KiB` (~66.4 MiB).

| Redmi K50i `profile-grouped` stage (`warm med / p95`) | Pre-opt (`profile-phone-20`) | Post-opt (pooled 3 rounds) |
| --- | --- | --- |
| `source_load_ms` | 0.09 ms / 0.27 ms | **0.09 ms / 0.11 ms** |
| `concept_lookup_ms` | 3.21 ms / 5.29 ms | **0.19 ms / 0.23 ms** |
| `typed_relationships_ms` | 1.88 ms / 2.63 ms | **0.53 ms / 0.60 ms** |
| `same_concept_ms` | 151.30 ms / 508.21 ms | **5.67 ms / 12.49 ms** |
| `dense_semantic_ms` (`dense_scan` + `dense_overlap`) | 1,104.04 ms / 2,336.48 ms | **90.73 ms / 94.61 ms** (`90.06` scan + `0.77` overlap) |
| `wording_phrase_ms` (`idf` + `fts` + `scoring`) | 456.00 ms / 2,291.98 ms | **42.52 ms / 63.52 ms** (`1.92` idf + `34.93` fts + `5.43` score) |
| `bm25_ms` | 62.81 ms / 387.36 ms | **26.71 ms / 58.51 ms** |
| `bibliographic_ms` | 0.38 ms / 0.62 ms | **0.29 ms / 0.34 ms** |
| `feedback_ms` | 0.39 ms / 0.64 ms | **0.00 ms / 0.00 ms** |
| `context_hydration_ms` | 15.23 ms / 22.90 ms | **1.11 ms / 1.46 ms** |
| **Total profiled (`total_ms`)** | **1,816.56 ms / 4,899.14 ms** | **173.78 ms / 220.43 ms** |

**TextRerank assessment:** FastEmbed `TextRerank` was not added to the production path because candidate union recall is already 28/28 at rank 20 (and 27/28 at rank 5) without requiring a second cross-encoder ONNX model or adding cross-encoder inference memory/latency overhead on mobile.

### Reproducing stage profiles and candidate-review TSVs

```sh
cargo run --manifest-path rust/Cargo.toml --locked --release -p entangle-core \
  --example benchmark_connections -- evaluate-retrieval "$bench_db" docs/benchmarks/collected-connections.tsv > retrieval.jsonl
cargo run --manifest-path rust/Cargo.toml --locked --release -p entangle-core \
  --example benchmark_connections -- profile-grouped "$bench_db" docs/benchmarks/collected-connections.tsv 20 > profile.jsonl
cargo run --manifest-path rust/Cargo.toml --locked --release -p entangle-core \
  --example benchmark_connections -- export-candidates "$bench_db" docs/benchmarks/collected-connections.tsv 20 > candidates.jsonl
python3 docs/benchmarks/evaluate_connections.py export-tsv candidates.jsonl candidates-review.tsv
python3 docs/benchmarks/evaluate_connections.py build-qrels candidates-review.tsv qrels.tsv
python3 docs/benchmarks/evaluate_connections.py evaluate-qrels retrieval.jsonl qrels.tsv --profile profile.jsonl
```

## Historical baseline: Full-library MiniLM ONNX retrieval (pre-optimization), 2026-12-02

Schema v12 used the seven-PDF library with 67,397 eligible passages. The host indexed all 67,397 using the imported Xenova dynamic INT8 MiniLM bundle, ONNX Runtime 1.24.3 and six intra-op CPU threads. Initial model loading, inference and SQLite writes took 269.7 seconds (249.9 passages/s) with a maximum RSS of 98,576 KiB (~96.3 MiB). The bundle fingerprint was `e4976e08665e0e67ca06290eaf52c90fd1be772bc7bcb18fe5bb7c305a69b38c`.

For a full-corpus GGUF baseline on the same 67,397-passage copy, the legacy `llama.cpp` MiniLM-L6-v2 Q8_0 runtime took 149.3 seconds for the initial 7,168 passages (~48 passages/s, 156,316 KiB max RSS) in a single process, and finished the remaining 59,973 passages across 12 parallel workers in 689.5 seconds.

| Channel | Recall@5 | Recall@10 | Recall@20 | MRR@20 | Unique cross-book targets @20 |
| --- | --- | --- | --- | --- | --- |
| FTS5/BM25 | 19/28 (67.9%) | 23/28 (82.1%) | 25/28 (89.3%) | 0.599 | 25/28 |
| Legacy GGUF Q8_0 dense (host) | 16/28 (57.1%) | 22/28 (78.6%) | 27/28 (96.4%) | 0.644 | 27/28 |
| FastEmbed ONNX exact dense (host) | 21/28 (75.0%) | 22/28 (78.6%) | 26/28 (92.9%) | 0.615 | 26/28 |
| FastEmbed ONNX exact dense (Redmi K50i) | 21/28 (75.0%) | 22/28 (78.6%) | 26/28 (92.9%) | 0.629 | 26/28 |
| Production groups (ONNX, union up to *k* per group) | 25/28 (89.3%) | 27/28 (96.4%) | 28/28 (100%) | — | 28/28 |
| Production groups (GGUF, union up to *k* per group) | 26/28 (92.9%) | 28/28 (100%) | 28/28 (100%) | — | 28/28 |

The 13 cross-book queries have 28 positive labels and no negative judgments. Judged-only Precision@5 and Precision@10 are 100% for BM25 (19 and 23 judged results), GGUF dense (16 and 22 judged results), and ONNX dense (21 and 22 judged results). All other returns were unjudged, so these precision figures give no estimate of actual top-*k* precision. MRR is truncated at rank 20. The combined result is a coverage union across channels with no common rank. The small, topic-selected set estimates recovery of known targets in these seven books.

| Host latency | First query median | Warm median | Warm p95 |
| --- | --- | --- | --- |
| FTS5/BM25 | 31.1 ms | 17.4 ms | 37.1 ms |
| Dense exact scan (ONNX) | 69.0 ms | 68.9 ms | 132.7 ms |
| Dense exact scan (GGUF) | 67.7 ms | 66.7 ms | 84.4 ms |
| Production groups (ONNX) | 450.7 ms | 178.9 ms | 717.9 ms |

### Physical device validation (Redmi K50i, arm64-v8a)

On a connected Redmi K50i (`22041216I`, 3 intra-op ONNX threads, `RAYON_NUM_THREADS=2`), a staged resume test indexed the first 1,024 passages in 7.7 seconds (132.6 passages/s), then resumed from checkpoint in a fresh process to index all remaining 66,373 passages (67,397/67,397 embedded) in 998.7 seconds (66.5 passages/s). Across 92 `/proc` samples during the sustained run, peak `VmHWM` was 160,680 KiB (~156.9 MiB), `VmRSS` remained bounded at 112,204–157,880 KiB across 5 threads, average CPU utilization was 294.5%, and battery temperature stayed between 35.2 °C and 40.8 °C. Both host and phone databases passed `PRAGMA quick_check` (`ok`), `PRAGMA foreign_key_check` (empty), and preserved v11 assertion evaluation (21 predicted, 9/22 exact hits, 42.9% precision, 40.9% recall).

| Redmi K50i latency | First query median | Warm median | Warm p95 |
| --- | --- | --- | --- |
| FTS5/BM25 | 55.8 ms | 41.9 ms | 68.9 ms |
| Dense exact scan (ONNX) | 243.1 ms | 238.9 ms | 243.8 ms |
| Production groups (ONNX) | 742.4 ms | 474.3 ms | 2,623.1 ms |

Exact SQLite scanning over all 67,397 passages completed in ~239 ms warm median on the Redmi K50i, so no ANN index (such as USearch) or separate vector database was needed. Minor rank-order differences between x86_64 and arm64-v8a dynamic INT8 inference account for the slight MRR@20 difference (0.615 vs 0.629) with identical Recall@5/10/20.

First-query timings use a newly opened SQLite connection without evicting the OS file cache. Warm timings pool three repeats per query on that connection. Both retrieval paths use all eligible cross-book passages, with no preselected candidate pool for dense lookup. The grouped path also hydrates passage context and ranks relationship, concept, wording and citation candidates.

Reproduce on a copy of the seven-PDF database. Supply the local bundle described in [Local inference](local-inference.md) and a local native runtime path.

```sh
cargo run --manifest-path rust/Cargo.toml --locked --release -p entangle-inference \
  --example benchmark_embeddings -- onnx-index "$bench_db" "$model_zip" 6
cargo run --manifest-path rust/Cargo.toml --locked --release -p entangle-core \
  --example benchmark_connections -- evaluate-retrieval "$bench_db" docs/benchmarks/collected-connections.tsv > retrieval.jsonl
python docs/benchmarks/evaluate_connections.py summarize-retrieval retrieval.jsonl
```

## Schema v11 comparison, 2026-12-01

Run on 2026-12-01 with the seven PDFs in `~/Downloads/collected`. The baseline was commit `97fdf7e` (schema v10). Both builds used the production PDF importer and medical domain profile, then queried one library containing all seven books. The corpus totaled 922 MiB and 8,486 PDF pages. Both builds indexed 67,397 passages and reported 219 pages without indexable text.

## Full-library results

The retrieval labels cover 13 reader passages and 28 passages from other books. The labels include alternate spellings, different names for the same structure, and shared mechanisms. Recall is measured against those 28 identified targets. Labeled precision at five counts the identified targets among the 65 top-five slots for each group. Other top-five passages were unjudged, so this precision is a lower bound on the sample.

| Retrieval measure | v10 | v11 |
| --- | ---: | ---: |
| Similarity group, labeled top-five hits | 0 / 28 | 12 / 28 |
| Similarity group, labeled precision at five | 0% | 18.5% |
| Similarity group, labeled recall at five | 0% | 42.9% |
| Unique targets across the first five results of each group | 17 / 28 | 18 / 28 |
| Wording group, labeled top-five hits | 15 / 28 | 15 / 28 |
| Same-concept group, labeled top-five hits | 5 / 28 | 5 / 28 |
| Typed relationship group, labeled top-five hits | 0 / 28 | 0 / 28 |

The offline similarity ranking uses a 128-passage BM25 shortlist drawn from the full text index. It compares lexical projections with the same representation for source and candidate. The similarity group recovered one additional unique labeled passage across all groups, on troponin as a myocardial infarction marker.

The assertion labels cover 22 typed claims and 17 passages, including fragments, negation, multiple clauses, and coordinated endpoints. A hit requires exact passage, direction, predicate, subject, object, polarity and modality. The sample covers selected predicates and is small enough that a few claims change the score materially.

| Assertion measure | v10 | v11 |
| --- | ---: | ---: |
| Extracted claims on labeled passages | 24 | 21 |
| Exact hits | 9 / 22 | 9 / 22 |
| Precision | 37.5% | 42.9% |
| Recall | 40.9% | 40.9% |

Both runs found 17 bibliographic references in the PDFs and resolved zero cross-book citations. Controlled fixtures verify DOI linkage, unique exact titles, ambiguous duplicates, rejection of title overlap and navigation to the first indexed passage for document-level links.

## Migration and performance

A v10 copy refreshed all 67,397 passages in 28.1 seconds in 32-passage transactions. A separate run resumed successfully after interruption. The upgraded and original copies had identical passage IDs, editions, pages, text and reader-state rows. SQLite integrity, foreign keys and the FTS index passed checks. The populated v9 and v10 fixtures additionally verified preservation of a reading position, an annotation, a reviewed assertion and a local neural vector, plus restoration of distinct positive, negative and possible claims.

The host indexes occupied 1,143.0 MiB in v10 and 1,143.5 MiB in v11. Fresh indexing took 101.6 seconds for v10 and 162.6 seconds for v11 during differently loaded runs. The v11 import overlapped emulator and compiler activity, so these import timings record observed wall time.

With each database warmed by one pass, two alternating runs of the 13 reader queries gave a median of 65.2 ms in v10 and 80.6 ms in v11. The corresponding 95th percentiles were 409.5 ms and 417.2 ms.

### Historical GGUF embedding sample

All-MiniLM-L6-v2 Q8_0 ran through Entangle's local GGUF runtime. The run encoded 549 passages in 21.1 seconds on an Intel Core i7-14700HX. The exact ranking comparison uses the 548 passages with both vectors available, including the labeled queries and targets, baseline results as distractors, and regularly sampled passages from each book. All candidates in the source book are excluded.

| Exact vector ranking over the shared sample | Known hits at five | MRR at five |
| --- | ---: | ---: |
| Default lexical projection | 11 / 28 | 0.577 |
| MiniLM-L6-v2 Q8_0 | 26 / 28 | 0.737 |

The sample intentionally includes all labeled targets. The result measures model choice on this shared candidate pool. MiniLM remains optional and requires locally generated vectors. [GGUF model used](https://huggingface.co/second-state/All-MiniLM-L6-v2-Embedding-GGUF)

Loading the sampled vectors into the upgraded library also returned 26 of 28 targets in the production similarity group. These queries used neural candidates from the embedded subset.

## Reproduce

Run these from the project root. Use a fresh database path for each index and a copy of the v10 database for the refresh.

```sh
bench_dir=$(mktemp -d)
corpus_dir="$HOME/Downloads/collected"
cargo run --manifest-path rust/Cargo.toml --locked --release -p entangle-core \
  --example benchmark_connections -- index "$bench_dir/v11.sqlite" "$corpus_dir"
cargo run --manifest-path rust/Cargo.toml --locked --release -p entangle-core \
  --example benchmark_connections -- evaluate "$bench_dir/v11.sqlite" \
  docs/benchmarks/collected-connections.tsv > "$bench_dir/v11.jsonl"
python3 docs/benchmarks/evaluate_connections.py summarize "$bench_dir/v11.jsonl"
python3 docs/benchmarks/evaluate_assertions.py "$bench_dir/v11.sqlite"
```

For a baseline, copy `benchmark_connections.rs` into a checkout at `97fdf7e` and run the same index and evaluation commands with separate database and output paths. Keep the PDF filenames unchanged so the labeled passage IDs remain stable. The same example's `refresh` command migrates and refreshes a copy of the v10 database in batches.

With the baseline output saved as `v10.jsonl`, run the optional embedding comparison with the GGUF model path as `model_path`. The SHA-256 of the model tested was `263215c3cadd6e16740741a7624ab4cbb6c8e777688bd5331ecfbf5681c2f8ed`.

```sh
python3 docs/benchmarks/evaluate_connections.py prepare \
  "$bench_dir/v10.sqlite" "$bench_dir/v10.jsonl" > "$bench_dir/embedding-input.jsonl"
cargo run --manifest-path rust/Cargo.toml --locked -p entangle-inference \
  --example benchmark_embeddings -- "$model_path" \
  < "$bench_dir/embedding-input.jsonl" > "$bench_dir/vectors.jsonl"
python3 docs/benchmarks/evaluate_connections.py compare \
  "$bench_dir/v10.sqlite" "$bench_dir/v10.jsonl" "$bench_dir/vectors.jsonl"
```
