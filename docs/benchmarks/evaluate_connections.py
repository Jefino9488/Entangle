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


parser = argparse.ArgumentParser(description=__doc__)
subparsers = parser.add_subparsers(dest="mode", required=True)
summary_parser = subparsers.add_parser("summarize")
summary_parser.add_argument("runs", type=Path, nargs="+")
for mode in ("prepare", "compare"):
    subparser = subparsers.add_parser(mode)
    subparser.add_argument("database", type=Path)
    subparser.add_argument("baseline", type=Path)
    if mode == "compare":
        subparser.add_argument("vectors", type=Path)
args = parser.parse_args()
if args.mode == "summarize":
    summarize(args.runs)
elif args.mode == "prepare":
    prepare(args.database, read_json_lines(args.baseline))
else:
    compare(args.database, read_json_lines(args.baseline), args.vectors)
