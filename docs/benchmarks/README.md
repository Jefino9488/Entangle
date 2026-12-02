# Entangle Benchmark v2: Offline Relevance Annotation & Qrels Workflow

This directory contains the offline evaluation and human relevance annotation tools for Entangle's cross-book retrieval engine.

- Keep all exported review TSVs (`candidates-review.tsv`) and candidate JSONL files (`candidates.jsonl`) local outside Git (never commit textbook excerpts).
- Keep the existing v1 baseline labels ([collected-connections.tsv](collected-connections.tsv) and [collected-qrels.tsv](collected-qrels.tsv)) intact so pre/post comparisons remain reproducible.

## 1. Relevance Grading Scale

| Grade | Status | Meaning |
| ---: | --- | --- |
| `3` | `judged` or `verified-positive` | Directly and strongly relevant; useful cross-book connection |
| `2` | `judged` | Meaningfully related; useful supporting context |
| `1` | `judged` | Weak topical overlap or marginal relevance |
| `0` | `judged` | Not relevant; false-positive retrieval |
| *(blank)* | `unjudged` | Not yet reviewed; never treated as grade `0` |

Baseline verified positives from `collected-connections.tsv` are automatically seeded as grade `3` with status `verified-positive`.

## 2. Export Deduplicated Candidates (Local Only)

Export deduplicated candidates across all six production channels (`relationships`, `same_concept`, `similar_meaning`, `wording`, `lexical_bm25`, `bibliographic`) plus standalone dense and lexical neighbors from a benchmark SQLite library:

```sh
cargo run --manifest-path rust/Cargo.toml --locked --release -p entangle-core \
  --example benchmark_connections -- export-candidates \
  /var/tmp/entangle-opt-bench/library.sqlite \
  docs/benchmarks/collected-connections.tsv \
  20 > /var/tmp/entangle-opt-bench/candidates.jsonl
```

Then flatten the JSONL candidates into a review TSV while preserving:
- Every discovery channel (`all_channels`)
- Best rank and score per channel (`channel_details`)
- Existing verified-positive seeds (and any previously annotated grades via `--existing`)
- Optional database reference checks (`--db`) and domain tags (`--default-domain`)

```sh
python3 docs/benchmarks/evaluate_connections.py export-tsv \
  /var/tmp/entangle-opt-bench/candidates.jsonl \
  /var/tmp/entangle-opt-bench/candidates-review.tsv \
  --existing docs/benchmarks/collected-qrels.tsv \
  --db /var/tmp/entangle-opt-bench/library.sqlite \
  --default-domain medical
```

If resuming or expanding an earlier annotation pass, pass the previous reviewed TSV to `--existing` instead of `collected-qrels.tsv` so existing human grades, relationship classifications, and notes are preserved.

## 3. Annotate Offline in Browser (`annotate.html`)

Open [annotate.html](annotate.html) directly in a local browser (`file:///.../docs/benchmarks/annotate.html`) or serve `docs/benchmarks/` locally without network access:

```sh
python3 -m http.server --directory docs/benchmarks --bind 127.0.0.1 8765
# Open http://127.0.0.1:8765/annotate.html
```

Workflow highlights:
- **Load Review TSV:** Select or drag-and-drop `/var/tmp/entangle-opt-bench/candidates-review.tsv` (supports both 17-column v2 and 14-column v1 headers).
- **Blind-Review Mode (`B`):** Enabled by default; hides `candidate_discovery_channel`, `all_channels`, `channel_details`, `original_rank`, and `original_score` until a relevance grade is assigned. Press `R` or toggle *Auto-reveal after grading* to inspect metadata afterward.
- **Keyboard shortcuts:** `3`/`2`/`1`/`0` to grade, `U` to clear/leave unjudged, `J`/`K` (or Left/Right arrows) to navigate, `N` for next unjudged, `C` for relationship classification, `M` for annotation note.
- **Partial review & loss protection:** Edits autosave locally in browser `localStorage`; clicking *Export Review TSV* writes `<name>-reviewed.tsv` at any time so partial reviews can be resumed later. Modifying existing human judgments or `verified-positive` seeds prompts for confirmation via modal dialog.

## 4. Build Versioned Qrels

Compile the completed (or partially completed) review TSV into versioned qrels without touching v1 `collected-qrels.tsv`:

```sh
python3 docs/benchmarks/evaluate_connections.py build-qrels \
  /var/tmp/entangle-opt-bench/candidates-review-reviewed.tsv \
  docs/benchmarks/collected-qrels-v2.tsv \
  --db /var/tmp/entangle-opt-bench/library.sqlite \
  --version v2 \
  --manifest /var/tmp/entangle-opt-bench/collected-qrels-v2.manifest.json
```

`build-qrels` enforces strict grade (`0`–`3`) and status consistency, rejects duplicate `(source_passage_id, candidate_passage_id)` pairs, validates passage existence against `--db` when supplied, keeps unjudged pairs omitted rather than converting them to `0`, and retains `verified-positive` vs human-judged provenance plus classifications and notes.

## 5. Evaluate Retrieval Runs

Generate retrieval JSONL (either baseline or post-optimization):

```sh
cargo run --manifest-path rust/Cargo.toml --locked --release -p entangle-core \
  --example benchmark_connections -- evaluate-retrieval \
  /var/tmp/entangle-opt-bench/library.sqlite \
  docs/benchmarks/collected-connections.tsv \
  > /var/tmp/entangle-opt-bench/retrieval.jsonl
```

Evaluate against v1 (`collected-qrels.tsv`) or versioned v2 (`collected-qrels-v2.tsv`):

```sh
python3 docs/benchmarks/evaluate_connections.py evaluate-qrels \
  /var/tmp/entangle-opt-bench/retrieval.jsonl \
  docs/benchmarks/collected-qrels-v2.tsv \
  --db /var/tmp/entangle-opt-bench/library.sqlite \
  --queries docs/benchmarks/collected-connections.tsv
```

The report includes `Recall@5/10/20`, `MRR@20`, `NDCG@5/10`, `Judged Precision@5/10` (counting judged hits strictly against judged slots, never unjudged slots), `Judged Coverage@5/10/20`, `grade_distribution`, `label_breakdown` (with an explicit `precision_caveat` if zero explicit `0` negatives exist), `cross_channel_duplication`, `per_query`, and `per_domain`.

## 6. Domain-Independent Query Files

Both `benchmark_connections` and `evaluate_connections.py` accept either 3-column or 4-column query TSVs:

```tsv
# Topic	Source passage ID	Relevant cross-book passage IDs
radial-triceps-innervation	bookA:0012	bookB:0044,bookC:0089

# Domain	Topic	Source passage ID	Relevant cross-book passage IDs
constitutional-law	commerce-clause-nexus	law1:0102	law2:0410
```

When `--default-domain` is supplied to `export-tsv`, rows without an explicit `domain` inherit that label without modifying any retrieval logic.
