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
    "domain",
    "topic",
    "source_passage_id",
    "source_text",
    "candidate_passage_id",
    "candidate_text",
    "source_book",
    "candidate_book",
    "candidate_discovery_channel",
    "all_channels",
    "channel_details",
    "original_rank",
    "original_score",
    "human_relevance_grade",
    "relationship_classification",
    "annotation_note",
    "annotation_status",
]

QREL_COLUMNS = [
    "domain",
    "topic",
    "source_passage_id",
    "candidate_passage_id",
    "relevance_grade",
    "relationship_classification",
    "annotation_note",
    "annotation_status",
]

REQUIRED_REVIEW_COLUMNS = {
    "topic",
    "source_passage_id",
    "candidate_passage_id",
    "human_relevance_grade",
    "annotation_status",
}
REQUIRED_QREL_COLUMNS = {
    "topic",
    "source_passage_id",
    "candidate_passage_id",
    "relevance_grade",
}
VALID_GRADES = {"0", "1", "2", "3"}
VALID_ANNOTATION_STATUSES = {"unjudged", "judged", "verified-positive"}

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


def read_tsv_rows(path, required_columns):
    with path.open(encoding="utf-8", newline="") as handle:
        reader = csv.DictReader(handle, delimiter="\t")
        if reader.fieldnames is None:
            raise ValueError(f"Empty TSV file: {path}")
        if None in reader.fieldnames or any(col == "" for col in reader.fieldnames):
            raise ValueError(f"Malformed TSV header in {path}: {reader.fieldnames}")
        missing = required_columns.difference(reader.fieldnames)
        if missing:
            raise ValueError(f"TSV {path} missing required columns: {sorted(missing)}")
        rows = []
        for idx, row in enumerate(reader, start=2):
            if None in row or any(val is None for val in row.values()):
                raise ValueError(f"Malformed TSV row at {path}:{idx} (column count mismatch)")
            rows.append((idx, row))
        return rows


def validate_pairs_against_db(database_path, pairs):
    if database_path is None:
        return None
    missing_sources = set()
    missing_candidates = set()
    same_passage_pairs = []
    same_book_pairs = []
    checked_ids = {}
    with read_database(database_path) as db:
        stmt = (
            "SELECT p.id, e.document_id FROM passages p "
            "JOIN document_editions e ON e.id = p.edition_id WHERE p.id = ?"
        )
        for pid in sorted({src for src, _ in pairs} | {cand for _, cand in pairs}):
            row = db.execute(stmt, (pid,)).fetchone()
            checked_ids[pid] = row[1] if row else None
    for src, cand in pairs:
        if checked_ids.get(src) is None:
            missing_sources.add(src)
        if checked_ids.get(cand) is None:
            missing_candidates.add(cand)
        if src == cand:
            same_passage_pairs.append((src, cand))
        elif checked_ids.get(src) is not None and checked_ids.get(src) == checked_ids.get(cand):
            same_book_pairs.append((src, cand))
    return {
        "checked_pairs": len(pairs),
        "missing_query_ids": sorted(missing_sources),
        "missing_candidate_ids": sorted(missing_candidates),
        "same_passage_pairs": same_passage_pairs,
        "same_book_pairs": same_book_pairs,
    }


def read_existing_review(path):
    existing = {}
    if path is None or not path.exists():
        return existing
    required = {"topic", "source_passage_id", "candidate_passage_id"}
    for idx, row in read_tsv_rows(path, required):
        if "human_relevance_grade" not in row and "relevance_grade" not in row:
            raise ValueError(
                f"TSV {path} must include 'human_relevance_grade' or 'relevance_grade' column"
            )
        normalized = dict(row)
        if "human_relevance_grade" not in normalized:
            normalized["human_relevance_grade"] = normalized.get("relevance_grade", "")
        if not (normalized.get("annotation_status") or "").strip():
            normalized["annotation_status"] = (
                "judged" if (normalized.get("human_relevance_grade") or "").strip() else "unjudged"
            )
        src = normalized["source_passage_id"].strip()
        cand = normalized["candidate_passage_id"].strip()
        if not src or not cand:
            raise ValueError(f"Empty passage identifier at {path}:{idx}")
        key = (src, cand)
        if key in existing:
            raise ValueError(f"Duplicate source/candidate pair in {path}:{idx}: {src} -> {cand}")
        existing[key] = normalized
    return existing


def export_tsv(candidates_path, output_path, existing_path=None, default_domain="", db_path=None):
    cases = read_json_lines(candidates_path)
    prior = read_existing_review(existing_path)
    channel_order = [
        ("relationships", "TYPED_ASSERTION"),
        ("same_concept", "SAME_CONCEPT"),
        ("similar_meaning", "ONNX_DENSE"),
        ("wording", "LEXICAL_WORDING"),
        ("lexical_bm25", "LEXICAL_BM25"),
        ("bibliographic", "BIBLIOGRAPHIC"),
        ("dense_neighbors", "ONNX_DENSE_STANDALONE"),
        ("lexical_neighbors", "BM25_STANDALONE"),
    ]
    rows_out = []
    seen_pairs = set()
    for case in cases:
        domain = (case.get("domain") or default_domain or "").strip()
        topic = (case["case"] or "").strip()
        if not topic:
            raise ValueError("Candidate case missing topic name")
        source = case["source"]
        source_id = source["id"].strip()
        target_map = {t["id"]: t for t in case.get("targets", [])}
        dedup = {}

        for key_name, default_label in channel_order:
            for item in case["channels"].get(key_name, []):
                cid = item["id"].strip()
                ch_label = (item.get("discovery_channel") or default_label).strip()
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
                        "per_channel": {
                            key_name: {
                                "group": key_name,
                                "channel": ch_label,
                                "rank": rank,
                                "score": score,
                            }
                        },
                    }
                else:
                    if tag not in entry["channels"]:
                        entry["channels"].append(tag)
                    prev_ch = entry["per_channel"].get(key_name)
                    if prev_ch is None or rank < prev_ch["rank"] or (
                        rank == prev_ch["rank"] and score > prev_ch["score"]
                    ):
                        entry["per_channel"][key_name] = {
                            "group": key_name,
                            "channel": ch_label,
                            "rank": rank,
                            "score": score,
                        }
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
                    "per_channel": {},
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
            if (source_id, cid) in seen_pairs:
                raise ValueError(f"Duplicate query/candidate pair across export cases: {source_id} -> {cid}")
            seen_pairs.add((source_id, cid))
            cand = info["candidate"]
            prev = prior.get((source_id, cid), {})
            is_seed = cid in target_map
            prev_grade = (prev.get("human_relevance_grade") or "").strip()
            prev_rel = (prev.get("relationship_classification") or "").strip()
            prev_note = (prev.get("annotation_note") or "").strip()
            prev_status = (prev.get("annotation_status") or "").strip()
            row_domain = (prev.get("domain") or domain).strip()

            if is_seed:
                # Never overwrite seed positives downward when regenerating candidate sheets.
                grade = "3"
                status = "verified-positive"
            elif prev_grade:
                if prev_grade not in VALID_GRADES:
                    raise ValueError(f"Invalid existing grade '{prev_grade}' for {source_id} -> {cid}")
                if prev_status == "unjudged":
                    raise ValueError(f"Existing row marked 'unjudged' has grade '{prev_grade}': {source_id} -> {cid}")
                grade = prev_grade
                status = prev_status if prev_status in {"judged", "verified-positive"} else "judged"
            else:
                if prev_status in {"judged", "verified-positive"}:
                    raise ValueError(f"Existing row marked '{prev_status}' without grade: {source_id} -> {cid}")
                grade = ""
                status = "unjudged"

            channel_details = [
                info["per_channel"][k]
                for k, _ in channel_order
                if k in info["per_channel"]
            ]
            rows_out.append({
                "domain": row_domain,
                "topic": topic,
                "source_passage_id": source_id,
                "source_text": clean_tsv_text(source["text"]),
                "candidate_passage_id": cid,
                "candidate_text": clean_tsv_text(cand["text"]),
                "source_book": clean_tsv_text(source["document_title"]),
                "candidate_book": clean_tsv_text(cand["document_title"]),
                "candidate_discovery_channel": info["primary_channel"],
                "all_channels": ";".join(info["channels"]),
                "channel_details": json.dumps(channel_details, separators=(",", ":")),
                "original_rank": str(info["best_rank"]),
                "original_score": f"{info['best_score']:.6f}",
                "human_relevance_grade": grade,
                "relationship_classification": prev_rel,
                "annotation_note": prev_note,
                "annotation_status": status,
            })

    db_validation = validate_pairs_against_db(
        db_path, [(r["source_passage_id"], r["candidate_passage_id"]) for r in rows_out]
    )
    if db_validation and (db_validation["missing_query_ids"] or db_validation["missing_candidate_ids"]):
        raise ValueError(
            f"Database validation failed during export: missing_query_ids={db_validation['missing_query_ids']}, "
            f"missing_candidate_ids={db_validation['missing_candidate_ids']}"
        )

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
    if db_validation is not None:
        counts["db_validation"] = db_validation
    print(json.dumps(counts, indent=2))
    return counts


def build_qrels(review_path, qrels_path, db_path=None, version=None, manifest_path=None):
    qrels_rows = []
    seen_pairs = {}
    all_pairs = []
    unjudged_count = 0
    for idx, row in read_tsv_rows(review_path, REQUIRED_REVIEW_COLUMNS):
        topic = row["topic"].strip()
        src = row["source_passage_id"].strip()
        cand = row["candidate_passage_id"].strip()
        if not topic or not src or not cand:
            raise ValueError(f"Empty topic/source/candidate identifier at {review_path}:{idx}")
        key = (src, cand)
        if key in seen_pairs:
            raise ValueError(
                f"Duplicate source/candidate pair at {review_path}:{idx} (first at line {seen_pairs[key]}): {src} -> {cand}"
            )
        seen_pairs[key] = idx
        all_pairs.append(key)

        grade_raw = row["human_relevance_grade"].strip()
        status = row["annotation_status"].strip()
        if status and status not in VALID_ANNOTATION_STATUSES:
            raise ValueError(f"Invalid annotation_status '{status}' at {review_path}:{idx}")
        if not grade_raw:
            if status in {"judged", "verified-positive"}:
                raise ValueError(f"Row marked {status} without grade at {review_path}:{idx}: {src} -> {cand}")
            unjudged_count += 1
            continue
        if grade_raw not in VALID_GRADES:
            raise ValueError(f"Invalid relevance grade '{grade_raw}' at {review_path}:{idx}: {src} -> {cand}")
        if status == "unjudged":
            raise ValueError(f"Row marked 'unjudged' has explicit grade '{grade_raw}' at {review_path}:{idx}: {src} -> {cand}")
        final_status = status if status in {"verified-positive", "judged"} else "judged"
        qrels_rows.append({
            "domain": (row.get("domain") or "").strip(),
            "topic": topic,
            "source_passage_id": src,
            "candidate_passage_id": cand,
            "relevance_grade": grade_raw,
            "relationship_classification": (row.get("relationship_classification") or "").strip(),
            "annotation_note": (row.get("annotation_note") or "").strip(),
            "annotation_status": final_status,
        })

    db_validation = validate_pairs_against_db(db_path, all_pairs)
    if db_validation and (
        db_validation["missing_query_ids"]
        or db_validation["missing_candidate_ids"]
        or db_validation["same_passage_pairs"]
    ):
        raise ValueError(
            f"Database validation failed in {review_path}: "
            f"missing_query_ids={db_validation['missing_query_ids']}, "
            f"missing_candidate_ids={db_validation['missing_candidate_ids']}, "
            f"same_passage_pairs={db_validation['same_passage_pairs']}"
        )

    qrels_path.parent.mkdir(parents=True, exist_ok=True)
    with qrels_path.open("w", encoding="utf-8", newline="") as handle:
        writer = csv.DictWriter(handle, fieldnames=QREL_COLUMNS, delimiter="\t", lineterminator="\n")
        writer.writeheader()
        writer.writerows(qrels_rows)

    summary = {
        "qrel_rows": len(qrels_rows),
        "unjudged_omitted": unjudged_count,
        "verified_positive_rows": sum(1 for r in qrels_rows if r["annotation_status"] == "verified-positive"),
        "human_judged_rows": sum(1 for r in qrels_rows if r["annotation_status"] == "judged"),
        "grade_counts": {g: sum(1 for r in qrels_rows if r["relevance_grade"] == g) for g in ("3", "2", "1", "0")},
        "domains": sorted({r["domain"] for r in qrels_rows if r["domain"]}),
    }
    if version:
        summary["qrels_version"] = version
    if db_validation is not None:
        summary["db_validation"] = db_validation
    if manifest_path is not None:
        manifest_path.parent.mkdir(parents=True, exist_ok=True)
        manifest_path.write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(summary, indent=2))
    return summary


def load_qrels_records(qrels_path):
    qrels = {}
    records = {}
    seen_pairs = {}
    for idx, row in read_tsv_rows(qrels_path, REQUIRED_QREL_COLUMNS):
        topic = row["topic"].strip()
        src = row["source_passage_id"].strip()
        cand = row["candidate_passage_id"].strip()
        grade_raw = row["relevance_grade"].strip()
        status = (row.get("annotation_status") or "").strip()
        if not topic or not src or not cand:
            raise ValueError(f"Empty topic/source/candidate identifier at {qrels_path}:{idx}")
        if grade_raw not in VALID_GRADES:
            raise ValueError(f"Invalid relevance grade '{grade_raw}' at {qrels_path}:{idx}")
        if status and status not in {"judged", "verified-positive"}:
            raise ValueError(f"Invalid qrel annotation_status '{status}' at {qrels_path}:{idx}")
        key = (src, cand)
        if key in seen_pairs:
            raise ValueError(
                f"Duplicate source/candidate pair in qrels at {qrels_path}:{idx} (first at line {seen_pairs[key]}): {src} -> {cand}"
            )
        seen_pairs[key] = idx
        grade = int(grade_raw)
        final_status = status if status else "judged"
        qrels.setdefault(src, {})[cand] = grade
        records.setdefault(src, {})[cand] = {
            "domain": (row.get("domain") or "").strip(),
            "topic": topic,
            "grade": grade,
            "status": final_status,
            "classification": (row.get("relationship_classification") or "").strip(),
            "note": (row.get("annotation_note") or "").strip(),
        }
    return qrels, records


def load_qrels(qrels_path):
    qrels, _ = load_qrels_records(qrels_path)
    return qrels


def compute_ndcg(ranked, judgments, k):
    # Rank-preserving DCG over judged items (unjudged items contribute 0 gain, never treated as negative in precision).
    ideal_grades = sorted((g for g in judgments.values() if g > 0), reverse=True)[:k]
    if not ideal_grades:
        return None
    idcg = sum(((2 ** g) - 1) / math.log2(i + 2) for i, g in enumerate(ideal_grades))
    dcg = 0.0
    for i, doc in enumerate(ranked[:k]):
        g = judgments.get(doc)
        if g is not None and g > 0:
            dcg += ((2 ** g) - 1) / math.log2(i + 2)
    return dcg / idcg if idcg > 0 else 0.0


def empty_grade_breakdown():
    return {
        "3": 0,
        "2": 0,
        "1": 0,
        "0": 0,
        "verified_positive": 0,
        "human_relevant": 0,
        "weak": 0,
        "moderate": 0,
        "strong": 0,
        "irrelevant": 0,
        "unjudged": 0,
    }


def record_slot_grade(breakdown, grade_record, positive_threshold):
    if grade_record is None:
        breakdown["unjudged"] += 1
        return
    g = grade_record["grade"]
    breakdown[str(g)] += 1
    if grade_record["status"] == "verified-positive" and g >= positive_threshold:
        breakdown["verified_positive"] += 1
    elif g >= positive_threshold:
        breakdown["human_relevant"] += 1
    if g == 0:
        breakdown["irrelevant"] += 1
    elif g == 1:
        breakdown["weak"] += 1
    elif g == 2:
        breakdown["moderate"] += 1
    elif g == 3:
        breakdown["strong"] += 1


def evaluate_ranked_list_metrics(cases, get_ranked, qrels, qrel_records, positive_threshold=2):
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
        breakdown = empty_grade_breakdown()
        for case in cases:
            src = case["source"]
            judgments = qrels.get(src, {})
            src_recs = qrel_records.get(src, {})
            positives = {cid for cid, g in judgments.items() if g >= positive_threshold}
            ranked = get_ranked(case)
            topk = ranked[:k]
            total_slots += len(topk)
            found = set(topk).intersection(positives)
            hits += len(found)
            covered.update(found)
            for doc in topk:
                rec = src_recs.get(doc)
                if k in (5, 10):
                    record_slot_grade(breakdown, rec, positive_threshold)
                if rec is not None:
                    judged_slots += 1
                    if rec["grade"] >= positive_threshold:
                        judged_relevant += 1
            if k in (5, 10):
                val = compute_ndcg(ranked, judgments, k)
                if val is not None:
                    ndcgs.append(val)
        out[f"hits@{k}"] = hits
        out[f"recall@{k}"] = (hits / total_positives) if total_positives else 0.0
        out[f"unique_targets@{k}"] = len(covered)
        out[f"total_slots@{k}"] = total_slots
        out[f"judged@{k}"] = judged_slots
        out[f"unjudged@{k}"] = total_slots - judged_slots
        out[f"judged_coverage@{k}"] = (judged_slots / total_slots) if total_slots else None
        out[f"judged_precision@{k}"] = (judged_relevant / judged_slots) if judged_slots else None
        if k in (5, 10):
            out[f"ndcg@{k}"] = statistics.mean(ndcgs) if ndcgs else 0.0
            out[f"grade_breakdown@{k}"] = breakdown

    mrrs = []
    for case in cases:
        judgments = qrels.get(case["source"], {})
        positives = {cid for cid, g in judgments.items() if g >= positive_threshold}
        if not positives:
            continue
        ranked = get_ranked(case)
        mrrs.append(next((1 / i for i, doc in enumerate(ranked, 1) if doc in positives), 0.0))
    out["mrr@20"] = statistics.mean(mrrs) if mrrs else 0.0
    out["evaluable_queries"] = len(mrrs)
    return out


def query_union_metrics(case, judgments, src_recs, positive_threshold=2):
    positives = {cid for cid, g in judgments.items() if g >= positive_threshold}
    has_judgments = len(judgments) > 0
    has_positives = len(positives) > 0
    out = {
        "domain": (case.get("domain") or next((r["domain"] for r in src_recs.values() if r["domain"]), "")).strip(),
        "topic": case["case"],
        "source_passage_id": case["source"],
        "has_judgments": has_judgments,
        "has_positives": has_positives,
        "judgments_summary": {
            "total": len(judgments),
            "verified_positive": sum(1 for r in src_recs.values() if r["status"] == "verified-positive"),
            "human_relevant": sum(
                1 for r in src_recs.values() if r["status"] == "judged" and r["grade"] >= positive_threshold
            ),
            "weak": sum(1 for r in src_recs.values() if r["grade"] == 1),
            "moderate": sum(1 for r in src_recs.values() if r["grade"] == 2),
            "strong": sum(1 for r in src_recs.values() if r["grade"] == 3),
            "irrelevant": sum(1 for r in src_recs.values() if r["grade"] == 0),
        },
        "standalone": {},
        "grouped_union": {},
    }
    for ch in ("lexical", "dense"):
        ranked = case[ch]["ranked"]
        ch_out = {}
        for k in (5, 10, 20):
            topk = ranked[:k]
            found = set(topk).intersection(positives)
            judged_items = [src_recs[d] for d in topk if d in src_recs]
            rel_items = [r for r in judged_items if r["grade"] >= positive_threshold]
            ch_out[f"hits@{k}"] = len(found)
            ch_out[f"recall@{k}"] = (len(found) / len(positives)) if has_positives else None
            ch_out[f"judged@{k}"] = len(judged_items)
            ch_out[f"unjudged@{k}"] = len(topk) - len(judged_items)
            ch_out[f"judged_coverage@{k}"] = (len(judged_items) / len(topk)) if topk else None
            ch_out[f"judged_precision@{k}"] = (len(rel_items) / len(judged_items)) if judged_items else None
            if k in (5, 10):
                ch_out[f"ndcg@{k}"] = compute_ndcg(ranked, judgments, k)
        ch_out["mrr@20"] = (
            next((1 / i for i, d in enumerate(ranked, 1) if d in positives), 0.0) if has_positives else None
        )
        out["standalone"][ch] = ch_out

    for k in (5, 10, 20):
        union_docs = {
            doc for grp_docs in case["grouped"]["ranked"].values() for doc in grp_docs[:k]
        }
        found = union_docs.intersection(positives)
        judged_items = [src_recs[d] for d in union_docs if d in src_recs]
        rel_items = [r for r in judged_items if r["grade"] >= positive_threshold]
        out["grouped_union"][f"hits@{k}"] = len(found)
        out["grouped_union"][f"recall@{k}"] = (len(found) / len(positives)) if has_positives else None
        out["grouped_union"][f"unique_candidates@{k}"] = len(union_docs)
        out["grouped_union"][f"judged@{k}"] = len(judged_items)
        out["grouped_union"][f"unjudged@{k}"] = len(union_docs) - len(judged_items)
        out["grouped_union"][f"judged_coverage@{k}"] = (len(judged_items) / len(union_docs)) if union_docs else None
        out["grouped_union"][f"judged_precision@{k}"] = (len(rel_items) / len(judged_items)) if judged_items else None
    return out


def evaluate_qrels(
    retrieval_path,
    qrels_path,
    profile_path=None,
    positive_threshold=2,
    db_path=None,
    queries_path=None,
):
    cases = read_json_lines(retrieval_path)
    qrels, qrel_records = load_qrels_records(qrels_path)
    retrieval_sources = {c["source"] for c in cases}

    total_positives = sum(
        1 for case in cases for g in qrels.get(case["source"], {}).values() if g >= positive_threshold
    )
    all_positives = {
        cid for case in cases for cid, g in qrels.get(case["source"], {}).items() if g >= positive_threshold
    }

    grade_counts = {"3": 0, "2": 0, "1": 0, "0": 0}
    verified_positive_cnt = 0
    human_relevant_cnt = 0
    human_irrelevant_cnt = 0
    weak_cnt = 0
    moderate_cnt = 0
    strong_cnt = 0
    for src in retrieval_sources:
        for rec in qrel_records.get(src, {}).values():
            g = rec["grade"]
            grade_counts[str(g)] += 1
            if rec["status"] == "verified-positive" and g >= positive_threshold:
                verified_positive_cnt += 1
            elif g >= positive_threshold:
                human_relevant_cnt += 1
            if g == 0:
                human_irrelevant_cnt += 1
            elif g == 1:
                weak_cnt += 1
            elif g == 2:
                moderate_cnt += 1
            elif g == 3:
                strong_cnt += 1

    has_negative_judgments = human_irrelevant_cnt > 0
    precision_caveat = None
    if not has_negative_judgments:
        precision_caveat = (
            "No explicit negative (grade 0) judgments present; judged_precision reflects only judged "
            "positives against unjudged coverage and must not be read as false-positive precision."
        )

    unjudged_queries = [c["source"] for c in cases if not qrels.get(c["source"])]
    queries_without_positives = [
        c["source"]
        for c in cases
        if not any(g >= positive_threshold for g in qrels.get(c["source"], {}).values())
    ]

    db_validation = None
    if db_path is not None:
        qrel_pairs = [
            (src, cand) for src, targets in qrel_records.items() for cand in targets.keys()
        ]
        db_validation = validate_pairs_against_db(db_path, qrel_pairs)
        if db_validation["missing_query_ids"] or db_validation["missing_candidate_ids"]:
            raise ValueError(
                f"Database validation failed against {db_path}: "
                f"missing_query_ids={db_validation['missing_query_ids']}, "
                f"missing_candidate_ids={db_validation['missing_candidate_ids']}"
            )

    missing_query_ids_in_retrieval = sorted(set(qrels.keys()) - retrieval_sources)
    missing_query_ids_from_labels = []
    if queries_path is not None and queries_path.exists():
        expected_sources = set()
        for raw_line in queries_path.read_text(encoding="utf-8").splitlines():
            line = raw_line.strip()
            if not line or line.startswith("#"):
                continue
            cols = line.split("\t")
            if len(cols) == 3:
                expected_sources.add(cols[1].strip())
            elif len(cols) == 4:
                expected_sources.add(cols[2].strip())
        missing_query_ids_from_labels = sorted(expected_sources - retrieval_sources)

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
        "grade_distribution": grade_counts,
        "label_breakdown": {
            "verified_positive": verified_positive_cnt,
            "human_judged_relevant": human_relevant_cnt,
            "human_judged_irrelevant": human_irrelevant_cnt,
            "weak_relevant": weak_cnt,
            "moderate_relevant": moderate_cnt,
            "strong_relevant": strong_cnt,
            "has_negative_judgments": has_negative_judgments,
            "precision_caveat": precision_caveat,
            "unjudged_queries": unjudged_queries,
            "queries_without_positives": queries_without_positives,
            "missing_query_ids_in_retrieval": missing_query_ids_in_retrieval,
            "missing_query_ids_from_labels": missing_query_ids_from_labels,
        },
        "standalone": {},
        "grouped_channels": {},
        "grouped_union": {},
    }
    if db_validation is not None:
        report["db_validation"] = db_validation

    for channel in ("lexical", "dense"):
        metrics = evaluate_ranked_list_metrics(
            cases, lambda c, ch=channel: c[ch]["ranked"], qrels, qrel_records, positive_threshold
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
            cases, lambda c, grp=g: c["grouped"]["ranked"].get(grp, []), qrels, qrel_records, positive_threshold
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
        breakdown = empty_grade_breakdown()
        for case in cases:
            judgments = qrels.get(case["source"], {})
            src_recs = qrel_records.get(case["source"], {})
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
                rec = src_recs.get(doc)
                if k in (5, 10):
                    record_slot_grade(breakdown, rec, positive_threshold)
                if rec is not None:
                    judged_slots += 1
                    if rec["grade"] >= positive_threshold:
                        judged_relevant += 1
        grouped_union[f"hits@{k}"] = hits
        grouped_union[f"recall@{k}"] = (hits / total_positives) if total_positives else 0.0
        grouped_union[f"unique_targets@{k}"] = len(covered)
        grouped_union[f"unique_candidates@{k}"] = total_slots
        grouped_union[f"judged@{k}"] = judged_slots
        grouped_union[f"unjudged@{k}"] = total_slots - judged_slots
        grouped_union[f"judged_coverage@{k}"] = (judged_slots / total_slots) if total_slots else None
        grouped_union[f"judged_precision@{k}"] = (judged_relevant / judged_slots) if judged_slots else None
        if k in (5, 10):
            grouped_union[f"grade_breakdown@{k}"] = breakdown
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

    # Per-query & per-domain rollups (domain-independent).
    per_query = [
        query_union_metrics(case, qrels.get(case["source"], {}), qrel_records.get(case["source"], {}), positive_threshold)
        for case in cases
    ]
    report["per_query"] = per_query

    domains_seen = sorted({pq["domain"] for pq in per_query if pq["domain"]})
    if domains_seen:
        per_domain = {}
        for dom in domains_seen:
            dom_cases = [
                case for case, pq in zip(cases, per_query) if pq["domain"] == dom
            ]
            dom_positives = sum(
                1 for c in dom_cases for g in qrels.get(c["source"], {}).values() if g >= positive_threshold
            )
            dom_negatives = sum(
                1 for c in dom_cases for g in qrels.get(c["source"], {}).values() if g == 0
            )
            dom_union = {}
            for k in (5, 10, 20):
                d_hits = 0
                d_judged = 0
                d_slots = 0
                for c in dom_cases:
                    judgments = qrels.get(c["source"], {})
                    positives = {cid for cid, g in judgments.items() if g >= positive_threshold}
                    udocs = {doc for grp in c["grouped"]["ranked"].values() for doc in grp[:k]}
                    d_slots += len(udocs)
                    d_hits += len(udocs & positives)
                    d_judged += sum(1 for doc in udocs if doc in judgments)
                dom_union[f"hits@{k}"] = d_hits
                dom_union[f"recall@{k}"] = (d_hits / dom_positives) if dom_positives else 0.0
                dom_union[f"judged_coverage@{k}"] = (d_judged / d_slots) if d_slots else None
            per_domain[dom] = {
                "queries": len(dom_cases),
                "positive_labels": dom_positives,
                "negative_labels": dom_negatives,
                "grouped_union": dom_union,
            }
        report["per_domain"] = per_domain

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
    export_parser.add_argument("--default-domain", type=str, default="")
    export_parser.add_argument("--db", type=Path, default=None)

    qrels_parser = subparsers.add_parser("build-qrels")
    qrels_parser.add_argument("review_tsv", type=Path)
    qrels_parser.add_argument("output_qrels", type=Path)
    qrels_parser.add_argument("--db", type=Path, default=None)
    qrels_parser.add_argument("--version", type=str, default=None)
    qrels_parser.add_argument("--manifest", type=Path, default=None)

    eval_qrels_parser = subparsers.add_parser("evaluate-qrels")
    eval_qrels_parser.add_argument("retrieval", type=Path)
    eval_qrels_parser.add_argument("qrels", type=Path)
    eval_qrels_parser.add_argument("--profile", type=Path, default=None)
    eval_qrels_parser.add_argument("--positive-threshold", type=int, default=2)
    eval_qrels_parser.add_argument("--db", type=Path, default=None)
    eval_qrels_parser.add_argument("--queries", type=Path, default=None)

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
        export_tsv(args.candidates, args.output, args.existing, args.default_domain, args.db)
    elif args.mode == "build-qrels":
        build_qrels(args.review_tsv, args.output_qrels, args.db, args.version, args.manifest)
    elif args.mode == "evaluate-qrels":
        evaluate_qrels(
            args.retrieval,
            args.qrels,
            args.profile,
            args.positive_threshold,
            args.db,
            args.queries,
        )
    elif args.mode == "prepare":
        prepare(args.database, read_json_lines(args.baseline))
    else:
        compare(args.database, read_json_lines(args.baseline), args.vectors)


if __name__ == "__main__":
    main()
