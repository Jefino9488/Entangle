"""Summarize ranked connections, export review TSVs, build qrels, and evaluate retrieval."""
import argparse
import csv
import json
import math
from pathlib import Path
import sqlite3
import statistics
import struct


REVIEW_COLUMNS = [
    "topic",
    "source_passage_id",
    "source_text",
    "candidate_passage_id",
    "candidate_text",
    "source_book",
    "candidate_book",
    "candidate_discovery_channel",
    "all_channels",
    "original_rank",
    "original_score",
    "human_relevance_grade",
    "relationship_classification",
    "annotation_status",
]

QREL_COLUMNS = [
    "topic",
    "source_passage_id",
    "candidate_passage_id",
    "relevance_grade",
    "relationship_classification",
    "annotation_status",
]

GROUP_CHANNELS = (
    "relationships",
    "same_concept",
    "similar_meaning",
    "wording",
    "lexical_bm25",
    "bibliographic",
)


def clean_tsv_text(text):
    return " ".join((text or "").split())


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


def read_existing_review(path):
    existing = {}
    if path is None or not path.exists():
        return existing
    with path.open(encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        for row in reader:
            key = (row["source_passage_id"], row["candidate_passage_id"])
            existing[key] = row
    return existing


def export_tsv(candidates_path, output_path, existing_path=None):
    cases = read_json_lines(candidates_path)
    prior = read_existing_review(existing_path)
    channel_order = [
        ("relationships", "TYPED_ASSERTION"),
        ("same_concept", "SAME_CONCEPT"),
        ("similar_meaning", "ONNX_DENSE"),
        ("wording", "LEXICAL_WORDING"),
        ("lexical_bm25", "LEXICAL_BM25"),
        ("dense_neighbors", "ONNX_DENSE_STANDALONE"),
        ("lexical_neighbors", "BM25_STANDALONE"),
    ]
    rows_out = []
    for case in cases:
        topic = case["case"]
        source = case["source"]
        source_id = source["id"]
        target_map = {t["id"]: t for t in case.get("targets", [])}
        dedup = {}

        for key_name, default_label in channel_order:
            for item in case["channels"].get(key_name, []):
                cid = item["id"]
                ch_label = item.get("discovery_channel") or default_label
                rank = int(item["rank"])
                score = float(item["score"])
                tag = f"{key_name}:{ch_label}@{rank}"
                entry = dedup.get(cid)
                if entry is None:
                    dedup[cid] = {
                        "candidate": item,
                        "primary_channel": ch_label,
                        "best_rank": rank,
                        "best_score": score,
                        "channels": [tag],
                    }
                else:
                    if tag not in entry["channels"]:
                        entry["channels"].append(tag)
                    if rank < entry["best_rank"] or (rank == entry["best_rank"] and score > entry["best_score"]):
                        entry["primary_channel"] = ch_label
                        entry["best_rank"] = rank
                        entry["best_score"] = score

        # Preserve every verified positive seed even if missed by all exported channels.
        for tid, target_obj in target_map.items():
            if tid not in dedup:
                dedup[tid] = {
                    "candidate": target_obj,
                    "primary_channel": "SEED_POSITIVE",
                    "best_rank": 0,
                    "best_score": 0.0,
                    "channels": ["seed_positive"],
                }

        ordered = sorted(
            dedup.items(),
            key=lambda kv: (
                0 if kv[0] in target_map else 1,
                kv[1]["best_rank"] if kv[1]["best_rank"] > 0 else 9999,
                -kv[1]["best_score"],
                kv[0],
            ),
        )
        for cid, info in ordered:
            cand = info["candidate"]
            prev = prior.get((source_id, cid), {})
            is_seed = cid in target_map
            prev_grade = (prev.get("human_relevance_grade") or "").strip()
            prev_rel = (prev.get("relationship_classification") or "").strip()
            prev_status = (prev.get("annotation_status") or "").strip()

            if is_seed:
                grade = prev_grade if prev_grade in {"0", "1", "2", "3"} else "3"
                status = "verified-positive"
            elif prev_grade in {"0", "1", "2", "3"}:
                grade = prev_grade
                status = prev_status if prev_status in {"judged", "verified-positive"} else "judged"
            else:
                grade = ""
                status = "unjudged"

            rows_out.append({
                "topic": topic,
                "source_passage_id": source_id,
                "source_text": clean_tsv_text(source["text"]),
                "candidate_passage_id": cid,
                "candidate_text": clean_tsv_text(cand["text"]),
                "source_book": clean_tsv_text(source["document_title"]),
                "candidate_book": clean_tsv_text(cand["document_title"]),
                "candidate_discovery_channel": info["primary_channel"],
                "all_channels": ";".join(info["channels"]),
                "original_rank": str(info["best_rank"]),
                "original_score": f"{info['best_score']:.6f}",
                "human_relevance_grade": grade,
                "relationship_classification": prev_rel,
                "annotation_status": status,
            })

    output_path.parent.mkdir(parents=True, exist_ok=True)
    with output_path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=REVIEW_COLUMNS, delimiter="\t", lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows_out)

    counts = {
        "rows": len(rows_out),
        "verified_positive": sum(1 for r in rows_out if r["annotation_status"] == "verified-positive"),
        "judged": sum(1 for r in rows_out if r["annotation_status"] == "judged"),
        "unjudged": sum(1 for r in rows_out if r["annotation_status"] == "unjudged"),
    }
    print(json.dumps(counts, indent=2))
    return counts


def build_qrels(review_path, qrels_path):
    qrels_rows = []
    with review_path.open(encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        for row in reader:
            grade_raw = (row.get("human_relevance_grade") or "").strip()
            status = (row.get("annotation_status") or "").strip()
            if not grade_raw:
                if status in {"judged", "verified-positive"}:
                    raise ValueError(f"Row marked {status} without grade: {row['source_passage_id']} -> {row['candidate_passage_id']}")
                continue
            if grade_raw not in {"0", "1", "2", "3"}:
                raise ValueError(f"Invalid relevance grade '{grade_raw}' for {row['source_passage_id']} -> {row['candidate_passage_id']}")
            final_status = status if status in {"verified-positive", "judged"} else "judged"
            qrels_rows.append({
                "topic": row["topic"],
                "source_passage_id": row["source_passage_id"],
                "candidate_passage_id": row["candidate_passage_id"],
                "relevance_grade": grade_raw,
                "relationship_classification": (row.get("relationship_classification") or "").strip(),
                "annotation_status": final_status,
            })

    qrels_path.parent.mkdir(parents=True, exist_ok=True)
    with qrels_path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=QREL_COLUMNS, delimiter="\t", lineterminator="\n")
        writer.writeheader()
        writer.writerows(qrels_rows)

    summary = {
        "qrel_rows": len(qrels_rows),
        "grade_counts": {g: sum(1 for r in qrels_rows if r["relevance_grade"] == g) for g in ("3", "2", "1", "0")},
    }
    print(json.dumps(summary, indent=2))
    return summary


def load_qrels(qrels_path):
    qrels = {}
    with qrels_path.open(encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        for row in reader:
            src = row["source_passage_id"]
            cand = row["candidate_passage_id"]
            grade = int(row["relevance_grade"])
            qrels.setdefault(src, {})[cand] = grade
    return qrels


def compute_ndcg(ranked, judgments, k, positive_threshold=2):
    # Rank-preserving DCG over judged items (unjudged items contribute 0 gain, never treated as negative in precision).
    ideal_grades = sorted((g for g in judgments.values() if g > 0), reverse=True)[:k]
    if not ideal_grades:
        return 0.0
    idcg = sum(((2 ** g) - 1) / math.log2(i + 2) for i, g in enumerate(ideal_grades))
    dcg = 0.0
    for i, doc in enumerate(ranked[:k]):
        g = judgments.get(doc)
        if g is not None and g > 0:
            dcg += ((2 ** g) - 1) / math.log2(i + 2)
    return dcg / idcg if idcg > 0 else 0.0


def evaluate_ranked_list_metrics(cases, get_ranked, qrels, positive_threshold=2):
    total_positives = sum(
        1 for case in cases for g in qrels.get(case["source"], {}).values() if g >= positive_threshold
    )
    out = {}
    for k in (5, 10, 20):
        hits = 0
        covered = set()
        judged_slots = 0
        judged_relevant = 0
        total_slots = 0
        ndcgs = []
        for case in cases:
            src = case["source"]
            judgments = qrels.get(src, {})
            positives = {cid for cid, g in judgments.items() if g >= positive_threshold}
            ranked = get_ranked(case)
            topk = ranked[:k]
            total_slots += len(topk)
            found = set(topk).intersection(positives)
            hits += len(found)
            covered.update(found)
            for doc in topk:
                if doc in judgments:
                    judged_slots += 1
                    if judgments[doc] >= positive_threshold:
                        judged_relevant += 1
            if k in (5, 10):
                ndcgs.append(compute_ndcg(ranked, judgments, k, positive_threshold))
        out[f"hits@{k}"] = hits
        out[f"recall@{k}"] = (hits / total_positives) if total_positives else 0.0
        out[f"unique_targets@{k}"] = len(covered)
        if k in (5, 10):
            out[f"total_slots@{k}"] = total_slots
            out[f"judged@{k}"] = judged_slots
            out[f"unjudged@{k}"] = total_slots - judged_slots
            out[f"judged_precision@{k}"] = (judged_relevant / judged_slots) if judged_slots else None
            out[f"ndcg@{k}"] = statistics.mean(ndcgs) if ndcgs else 0.0

    mrrs = []
    for case in cases:
        judgments = qrels.get(case["source"], {})
        positives = {cid for cid, g in judgments.items() if g >= positive_threshold}
        ranked = get_ranked(case)
        mrrs.append(next((1 / i for i, doc in enumerate(ranked, 1) if doc in positives), 0.0))
    out["mrr@20"] = statistics.mean(mrrs) if mrrs else 0.0
    return out


def evaluate_qrels(retrieval_path, qrels_path, profile_path=None, positive_threshold=2):
    cases = read_json_lines(retrieval_path)
    qrels = load_qrels(qrels_path)
    total_positives = sum(
        1 for case in cases for g in qrels.get(case["source"], {}).values() if g >= positive_threshold
    )
    all_positives = {
        cid for case in cases for cid, g in qrels.get(case["source"], {}).items() if g >= positive_threshold
    }

    def latency_summary(channel):
        cold = [c[channel]["cold_ms"] for c in cases]
        warm = sorted(ms for c in cases for ms in c[channel]["warm_ms"])
        return {
            "cold_median_ms": statistics.median(cold),
            "warm_median_ms": statistics.median(warm),
            "warm_p95_ms": warm[math.ceil(len(warm) * 0.95) - 1],
        }

    report = {
        "queries": len(cases),
        "positive_threshold": positive_threshold,
        "positive_labels": total_positives,
        "unique_targets": len(all_positives),
        "total_judgments": sum(len(qrels.get(c["source"], {})) for c in cases),
        "standalone": {},
        "grouped_channels": {},
        "grouped_union": {},
    }

    for channel in ("lexical", "dense"):
        metrics = evaluate_ranked_list_metrics(
            cases, lambda c, ch=channel: c[ch]["ranked"], qrels, positive_threshold
        )
        metrics["latency"] = latency_summary(channel)
        report["standalone"][channel] = metrics

    # Per-channel contribution inside grouped retrieval (plus exclusive hits vs other grouped channels).
    active_groups = [
        g for g in GROUP_CHANNELS
        if any(c["grouped"]["ranked"].get(g) for c in cases)
    ]
    for g in GROUP_CHANNELS:
        metrics = evaluate_ranked_list_metrics(
            cases, lambda c, grp=g: c["grouped"]["ranked"].get(grp, []), qrels, positive_threshold
        )
        for k in (5, 10, 20):
            exclusive = 0
            for case in cases:
                positives = {cid for cid, gr in qrels.get(case["source"], {}).items() if gr >= positive_threshold}
                mine = set(case["grouped"]["ranked"].get(g, [])[:k]).intersection(positives)
                others = set()
                for other_g in active_groups:
                    if other_g != g:
                        others.update(case["grouped"]["ranked"].get(other_g, [])[:k])
                exclusive += len(mine - others)
            metrics[f"exclusive_hits@{k}"] = exclusive
        report["grouped_channels"][g] = metrics

    # Combined grouped union across all groups @k
    grouped_union = {"latency": latency_summary("grouped")}
    for k in (5, 10, 20):
        hits = 0
        covered = set()
        judged_slots = 0
        judged_relevant = 0
        total_slots = 0
        for case in cases:
            judgments = qrels.get(case["source"], {})
            positives = {cid for cid, gr in judgments.items() if gr >= positive_threshold}
            union_docs = {
                doc
                for grp_docs in case["grouped"]["ranked"].values()
                for doc in grp_docs[:k]
            }
            total_slots += len(union_docs)
            found = union_docs.intersection(positives)
            hits += len(found)
            covered.update(found)
            for doc in union_docs:
                if doc in judgments:
                    judged_slots += 1
                    if judgments[doc] >= positive_threshold:
                        judged_relevant += 1
        grouped_union[f"hits@{k}"] = hits
        grouped_union[f"recall@{k}"] = (hits / total_positives) if total_positives else 0.0
        grouped_union[f"unique_targets@{k}"] = len(covered)
        if k in (5, 10):
            grouped_union[f"unique_candidates@{k}"] = total_slots
            grouped_union[f"judged@{k}"] = judged_slots
            grouped_union[f"unjudged@{k}"] = total_slots - judged_slots
            grouped_union[f"judged_precision@{k}"] = (judged_relevant / judged_slots) if judged_slots else None
    report["grouped_union"] = grouped_union

    # Quantify cross-channel candidate duplication across production groups.
    duplication = {}
    for k in (5, 10, 20):
        slot_total = 0
        unique_total = 0
        multi_group_total = 0
        pairwise = {}
        for case in cases:
            membership = {}
            for grp in GROUP_CHANNELS:
                docs = case["grouped"]["ranked"].get(grp, [])[:k]
                slot_total += len(docs)
                for doc in docs:
                    membership.setdefault(doc, set()).add(grp)
            unique_total += len(membership)
            for grps in membership.values():
                if len(grps) > 1:
                    multi_group_total += 1
                    ordered_grps = sorted(grps)
                    for i, g_a in enumerate(ordered_grps):
                        for g_b in ordered_grps[i + 1 :]:
                            key = f"{g_a}+{g_b}"
                            pairwise[key] = pairwise.get(key, 0) + 1
        duplication[f"@{k}"] = {
            "total_slots": slot_total,
            "unique_candidates": unique_total,
            "duplicate_slots": slot_total - unique_total,
            "duplication_rate": ((slot_total - unique_total) / slot_total) if slot_total else 0.0,
            "multi_channel_candidates": multi_group_total,
            "pairwise_overlaps": dict(sorted(pairwise.items(), key=lambda kv: (-kv[1], kv[0]))),
        }
    report["cross_channel_duplication"] = duplication

    if profile_path is not None and profile_path.exists():
        profiles = read_json_lines(profile_path)
        stage_names = [
            "source_load_ms",
            "concept_lookup_ms",
            "typed_relationships_ms",
            "same_concept_ms",
            "dense_semantic_ms",
            "dense_scan_ms",
            "dense_overlap_ms",
            "wording_phrase_ms",
            "wording_idf_ms",
            "wording_fts_ms",
            "wording_scoring_ms",
            "bm25_ms",
            "bibliographic_ms",
            "feedback_ms",
            "context_hydration_ms",
            "total_ms",
        ]
        stage_latencies = {}
        for st in stage_names:
            cold_vals = sorted(p["cold"][st] for p in profiles)
            warm_vals = sorted(w[st] for p in profiles for w in p["warm"])
            stage_latencies[st] = {
                "cold_median_ms": statistics.median(cold_vals),
                "warm_median_ms": statistics.median(warm_vals),
                "warm_p95_ms": warm_vals[math.ceil(len(warm_vals) * 0.95) - 1],
            }
        report["channel_latencies"] = stage_latencies

    print(json.dumps(report, indent=2))
    return report


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    subparsers = parser.add_subparsers(dest="mode", required=True)

    summary_parser = subparsers.add_parser("summarize")
    summary_parser.add_argument("runs", type=Path, nargs="+")

    retrieval_parser = subparsers.add_parser("summarize-retrieval")
    retrieval_parser.add_argument("run", type=Path)

    export_parser = subparsers.add_parser("export-tsv")
    export_parser.add_argument("candidates", type=Path)
    export_parser.add_argument("output", type=Path)
    export_parser.add_argument("--existing", type=Path, default=None)

    qrels_parser = subparsers.add_parser("build-qrels")
    qrels_parser.add_argument("review_tsv", type=Path)
    qrels_parser.add_argument("output_qrels", type=Path)

    eval_qrels_parser = subparsers.add_parser("evaluate-qrels")
    eval_qrels_parser.add_argument("retrieval", type=Path)
    eval_qrels_parser.add_argument("qrels", type=Path)
    eval_qrels_parser.add_argument("--profile", type=Path, default=None)
    eval_qrels_parser.add_argument("--positive-threshold", type=int, default=2)

    for mode in ("prepare", "compare"):
        subparser = subparsers.add_parser(mode)
        subparser.add_argument("database", type=Path)
        subparser.add_argument("baseline", type=Path)
        if mode == "compare":
            subparser.add_argument("vectors", type=Path)

    args = parser.parse_args(argv)
    if args.mode == "summarize":
        summarize(args.runs)
    elif args.mode == "summarize-retrieval":
        summarize_retrieval(args.run)
    elif args.mode == "export-tsv":
        export_tsv(args.candidates, args.output, args.existing)
    elif args.mode == "build-qrels":
        build_qrels(args.review_tsv, args.output_qrels)
    elif args.mode == "evaluate-qrels":
        evaluate_qrels(args.retrieval, args.qrels, args.profile, args.positive_threshold)
    elif args.mode == "prepare":
        prepare(args.database, read_json_lines(args.baseline))
    else:
        compare(args.database, read_json_lines(args.baseline), args.vectors)


if __name__ == "__main__":
    main()
