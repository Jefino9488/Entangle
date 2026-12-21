#!/usr/bin/env python3
"""Automatic weak-label retrieval evaluation over a local library.sqlite.

`build` samples passages and labels a target when an exact 5-word phrase occurs
exactly twice in the corpus, in two different books. That label is independent of
the retrieval ranking but is NOT a human relevance judgment: it measures whether
the connection engine can recover an exact rare-phrase twin.

`score` reads the JSONL produced by
`benchmark_connections -- evaluate-retrieval <labels>` and reports recall@k and
MRR per channel plus cross-channel union recall.

Usage:
    python3 docs/benchmarks/auto_retrieval_eval.py build --db /tmp/books/library.sqlite --out /tmp/books/labels.tsv
    cargo run --release -p entangle-core --example benchmark_connections -- evaluate-retrieval /tmp/books/library.sqlite /tmp/books/labels.tsv > /tmp/books/results.jsonl
    python3 docs/benchmarks/auto_retrieval_eval.py score --labels /tmp/books/labels.tsv --results /tmp/books/results.jsonl
"""

import argparse
import json
import random
import re
import sqlite3

TOKEN = re.compile(r"[a-z0-9]+")
STOP = set(
    "a an and are as at be by for from has have in is it its of on or that the their there these this to was were will with".split()
)
CHANNELS = ("relationships", "same_concept", "similar_meaning", "wording", "lexical_bm25", "bibliographic")


def tokens(text):
    return TOKEN.findall(text.lower())


def build(args):
    con = sqlite3.connect(args.db)
    rows = con.execute(
        """SELECT p.id AS id, p.text AS text, d.id AS book
           FROM passages p
           JOIN document_editions e ON e.id = p.edition_id
           JOIN documents d ON d.id = e.document_id"""
    ).fetchall()
    rng = random.Random(args.seed)
    candidates = list(rows)
    rng.shuffle(candidates)
    labels = []
    for passage_id, text, book in candidates:
        if len(labels) >= args.queries:
            break
        toks = tokens(text)
        targets = set()
        tried = set()
        for i in range(len(toks) - 4):
            if len(tried) >= args.max_grams or len(targets) >= args.max_targets:
                break
            gram = toks[i : i + 5]
            if sum(t not in STOP for t in gram) < 3:
                continue
            phrase = " ".join(gram)
            if phrase in tried:
                continue
            tried.add(phrase)
            hits = con.execute(
                """SELECT p.id, d.id
                   FROM passages_fts f
                   JOIN passages p ON p.rowid = f.rowid
                   JOIN document_editions e ON e.id = p.edition_id
                   JOIN documents d ON d.id = e.document_id
                   WHERE passages_fts MATCH ? LIMIT 10""",
                ('"' + phrase + '"',),
            ).fetchall()
            if len(hits) == 2 and len({book_id for _, book_id in hits}) == 2:
                for target_id, target_book in hits:
                    if target_id != passage_id and target_book != book:
                        targets.add(target_id)
        if targets:
            labels.append(("auto", f"rare_phrase_{len(labels) + 1}", passage_id, sorted(targets)))
    with open(args.out, "w") as out:
        for domain, case, source, targets in labels:
            out.write(f"{domain}\t{case}\t{source}\t{','.join(targets)}\n")
    print(json.dumps({"queries": len(labels), "targets": sum(len(t) for *_, t in labels), "corpus_passages": len(rows)}))


def score(args):
    expected = {}
    for line in open(args.labels):
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        cols = line.split("\t")
        case, source, targets = cols[-3], cols[-2], cols[-1]
        expected[source] = (case, set(filter(None, targets.split(","))))

    per_channel = {channel: {5: [], 10: [], 20: []} for channel in CHANNELS}
    reciprocal = {channel: [] for channel in CHANNELS}
    union_hits = []
    queries = 0
    for line in open(args.results):
        result = json.loads(line)
        source = result["source"]
        if source not in expected:
            continue
        queries += 1
        _, targets = expected[source]
        found = set()
        for channel, ranked in result["grouped"]["ranked"].items():
            if channel not in per_channel:
                continue
            for k in (5, 10, 20):
                per_channel[channel][k].append(len(set(ranked[:k]) & targets) / len(targets))
            first = next((rank for rank, pid in enumerate(ranked, 1) if pid in targets), None)
            reciprocal[channel].append(0.0 if first is None else 1.0 / first)
            found |= set(ranked) & targets
        union_hits.append(len(found) / len(targets))

    print(f"queries={queries}")
    print(f"{'channel':16} {'recall@5':>9} {'recall@10':>9} {'recall@20':>9} {'mrr':>6}")
    for channel in CHANNELS:
        means = {k: (sum(v) / len(v) if v else 0.0) for k, v in per_channel[channel].items()}
        mrr = sum(reciprocal[channel]) / len(reciprocal[channel]) if reciprocal[channel] else 0.0
        print(f"{channel:16} {means[5]:9.3f} {means[10]:9.3f} {means[20]:9.3f} {mrr:6.3f}")
    print(f"union recall@20 (any channel): {sum(union_hits) / len(union_hits):.3f}")


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(required=True)
    b = sub.add_parser("build")
    b.add_argument("--db", required=True)
    b.add_argument("--out", required=True)
    b.add_argument("--queries", type=int, default=40)
    b.add_argument("--seed", type=int, default=7)
    b.add_argument("--max-grams", type=int, default=30)
    b.add_argument("--max-targets", type=int, default=3)
    b.set_defaults(func=build)
    s = sub.add_parser("score")
    s.add_argument("--labels", required=True)
    s.add_argument("--results", required=True)
    s.set_defaults(func=score)
    args = parser.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
