# Knowledge engine benchmark

## Full-library MiniLM ONNX retrieval, 2026-12-02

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
