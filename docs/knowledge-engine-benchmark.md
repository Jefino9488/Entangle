# Knowledge engine benchmark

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

## Neural embedding sample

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
