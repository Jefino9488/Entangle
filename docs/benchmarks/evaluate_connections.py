"""Summarize ranked connections, prepare a GGUF sample, or compare vectors on that sample."""
import argparse
import json
import math
from pathlib import Path
import sqlite3
import statistics
import struct


def read_json_lines(path):
    with path.open(encoding="utf-8") as rows:
        return [json.loads(row) for row in rows]


def read_database(path):
    return sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True)


def summarize(runs):
    for path in runs:
        cases = read_json_lines(path)
        labeled = sum(len(case["targets"]) for case in cases)
        latency = sorted(case["ms"] for case in cases)
        groups = cases[0]["results"].keys()
        hits = {
            group: sum(case["results"][group]["hits"] for case in cases)
            for group in groups
        }
        union_hits = sum(
            len(set(case["targets"]) & {
                item for group in case["results"].values() for item in group["ranked"]
            }) for case in cases
        )
        print(json.dumps({
            "file": str(path), "queries": len(cases), "labeled": labeled,
            "hits_by_group": hits, "union_hits": union_hits,
            "median_ms": statistics.median(latency),
            "p95_ms": latency[math.ceil(len(latency) * 0.95) - 1],
        }))


def prepare(database, cases):
    ids = set()
    for case in cases:
        ids.update([case["source"], *case["targets"]])
        for group in case["results"].values():
            ids.update(group["ranked"])
    with read_database(database) as db:
        ids.update(row[0] for row in db.execute(
            "SELECT id FROM passages WHERE ordinal % 119 = 17 AND length(text) >= 70"
        ))
        for passage in sorted(ids):
            text, = db.execute("SELECT text FROM passages WHERE id=?", (passage,)).fetchone()
            print(json.dumps([passage, text]))


def compare(database, cases, vector_path):
    neural = dict(read_json_lines(vector_path))
    lexical = {}
    with read_database(database) as db:
        for passage in neural:
            row = db.execute(
                "SELECT vector_blob, dimensions FROM passage_embeddings WHERE passage_id=? AND is_neural=0",
                (passage,),
            ).fetchone()
            if row:
                blob, dimensions = row
                lexical[passage] = struct.unpack(f"<{dimensions}f", blob)
    ids = neural.keys() & lexical.keys()
    for name, vectors in (("lexical projection", lexical), ("MiniLM-L6-v2", neural)):
        hits, reciprocal_ranks = 0, []
        for case in cases:
            source = case["source"]
            source_book = source.split(":")[0]
            ranked = sorted(
                (passage for passage in ids if passage.split(":")[0] != source_book),
                key=lambda passage: (
                    -math.fsum(a * b for a, b in zip(vectors[source], vectors[passage])),
                    passage,
                ),
            )[:5]
            ranks = [i + 1 for i, passage in enumerate(ranked) if passage in case["targets"]]
            hits += len(ranks)
            reciprocal_ranks.append(1 / min(ranks) if ranks else 0)
        print(json.dumps({
            "model": name, "passages": len(ids), "known_hits_at_5": hits,
            "known_mrr_at_5": statistics.mean(reciprocal_ranks),
        }))


def summarize_retrieval(path):
    cases = read_json_lines(path)
    total_labels = sum(len(case["targets"]) for case in cases)
    all_targets = {target for case in cases for target in case["targets"]}

    def latency(channel):
        cold = [c[channel]["cold_ms"] for c in cases]
        warm = sorted(ms for c in cases for ms in c[channel]["warm_ms"])
        return {
            "cold_median_ms": statistics.median(cold),
            "warm_median_ms": statistics.median(warm),
            "warm_p95_ms": warm[math.ceil(len(warm) * .95) - 1],
        }

    report = {"queries": len(cases), "labels": total_labels, "unique_targets": len(all_targets)}
    for channel in ("lexical", "dense", "grouped"):
        scores = latency(channel)
        for k in (5, 10, 20):
            covered = set()
            hits = 0
            for case in cases:
                ranked = case[channel]["ranked"]
                retrieved = {doc for group in ranked.values() for doc in group[:k]} if channel == "grouped" else set(ranked[:k])
                found = retrieved.intersection(case["targets"])
                hits += len(found)
                covered.update(found)
            scores[f"hits@{k}"] = hits
            scores[f"recall@{k}"] = hits / total_labels
            scores[f"unique_targets@{k}"] = len(covered)
            if channel != "grouped" and k != 20:
                # The TSV has positive judgments only. Unknowns provide no precision denominator.
                scores[f"judged@{k}"] = hits
                scores[f"judged_precision@{k}"] = 1.0 if hits else None
        if channel != "grouped":
            reciprocal_ranks = [
                next((1 / i for i, doc in enumerate(case[channel]["ranked"], 1) if doc in case["targets"]), 0)
                for case in cases
            ]
            scores["mrr@20"] = statistics.mean(reciprocal_ranks)
        report[channel] = scores
    print(json.dumps(report, indent=2))


parser = argparse.ArgumentParser(description=__doc__)
subparsers = parser.add_subparsers(dest="mode", required=True)
summary_parser = subparsers.add_parser("summarize")
summary_parser.add_argument("runs", type=Path, nargs="+")
retrieval_parser = subparsers.add_parser("summarize-retrieval")
retrieval_parser.add_argument("run", type=Path)
for mode in ("prepare", "compare"):
    subparser = subparsers.add_parser(mode)
    subparser.add_argument("database", type=Path)
    subparser.add_argument("baseline", type=Path)
    if mode == "compare":
        subparser.add_argument("vectors", type=Path)
args = parser.parse_args()
if args.mode == "summarize":
    summarize(args.runs)
elif args.mode == "summarize-retrieval":
    summarize_retrieval(args.run)
elif args.mode == "prepare":
    prepare(args.database, read_json_lines(args.baseline))
else:
    compare(args.database, read_json_lines(args.baseline), args.vectors)
