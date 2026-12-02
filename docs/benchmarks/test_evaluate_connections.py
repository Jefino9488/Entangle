"""Unit tests for the retrieval evaluation, TSV export, and qrels metrics."""
import csv
import json
from pathlib import Path
import tempfile
import unittest

import evaluate_connections as ec


class EvaluateConnectionsTest(unittest.TestCase):
    def test_export_tsv_preserves_verified_positives_and_leaves_unjudged_blank(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            cand_jsonl = tmp_path / "candidates.jsonl"
            review_tsv = tmp_path / "review.tsv"
            qrels_tsv = tmp_path / "qrels.tsv"

            case = {
                "case": "topic-a",
                "source": {
                    "id": "b1:p:1",
                    "document_id": "b1",
                    "document_title": "Book One",
                    "text": "Source\tpassage\ntext",
                },
                "targets": [
                    {
                        "id": "b2:p:2",
                        "document_id": "b2",
                        "document_title": "Book Two",
                        "text": "Positive target passage",
                    },
                    {
                        "id": "b3:p:9",
                        "document_id": "b3",
                        "document_title": "Book Three",
                        "text": "Unretrieved seed passage",
                    },
                ],
                "channels": {
                    "relationships": [],
                    "same_concept": [
                        {
                            "id": "b2:p:2",
                            "document_id": "b2",
                            "document_title": "Book Two",
                            "text": "Positive target passage",
                            "rank": 2,
                            "score": 1.2,
                            "discovery_channel": "SAME_CONCEPT",
                        }
                    ],
                    "similar_meaning": [
                        {
                            "id": "b2:p:2",
                            "document_id": "b2",
                            "document_title": "Book Two",
                            "text": "Positive target passage",
                            "rank": 1,
                            "score": 0.88,
                            "discovery_channel": "SEMANTIC_SIMILARITY",
                        },
                        {
                            "id": "b2:p:5",
                            "document_id": "b2",
                            "document_title": "Book Two",
                            "text": "Unjudged candidate",
                            "rank": 2,
                            "score": 0.72,
                            "discovery_channel": "SEMANTIC_SIMILARITY",
                        },
                    ],
                    "wording": [],
                    "lexical_bm25": [],
                },
            }
            cand_jsonl.write_text(json.dumps(case) + "\n", encoding="utf-8")
            counts = ec.export_tsv(cand_jsonl, review_tsv)
            self.assertEqual(counts["rows"], 3)
            self.assertEqual(counts["verified_positive"], 2)
            self.assertEqual(counts["unjudged"], 1)

            with review_tsv.open(encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle, delimiter="\t"))

            by_cid = {r["candidate_passage_id"]: r for r in rows}
            self.assertEqual(by_cid["b2:p:2"]["human_relevance_grade"], "3")
            self.assertEqual(by_cid["b2:p:2"]["annotation_status"], "verified-positive")
            self.assertIn("same_concept:SAME_CONCEPT@2", by_cid["b2:p:2"]["all_channels"])
            self.assertIn("similar_meaning:SEMANTIC_SIMILARITY@1", by_cid["b2:p:2"]["all_channels"])
            self.assertEqual(by_cid["b2:p:5"]["human_relevance_grade"], "")
            self.assertEqual(by_cid["b2:p:5"]["annotation_status"], "unjudged")
            self.assertEqual(by_cid["b3:p:9"]["human_relevance_grade"], "3")
            self.assertEqual(by_cid["b3:p:9"]["annotation_status"], "verified-positive")

            # Add one human judgment and re-export: existing judgment must be preserved.
            for r in rows:
                if r["candidate_passage_id"] == "b2:p:5":
                    r["human_relevance_grade"] = "0"
                    r["relationship_classification"] = "unrelated"
                    r["annotation_status"] = "judged"
            with review_tsv.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=ec.REVIEW_COLUMNS, delimiter="\t", lineterminator="\n")
                writer.writeheader()
                writer.writerows(rows)

            counts2 = ec.export_tsv(cand_jsonl, review_tsv, existing_path=review_tsv)
            self.assertEqual(counts2["judged"], 1)
            self.assertEqual(counts2["unjudged"], 0)

            q_summary = ec.build_qrels(review_tsv, qrels_tsv)
            self.assertEqual(q_summary["qrel_rows"], 3)
            self.assertEqual(q_summary["grade_counts"]["3"], 2)
            self.assertEqual(q_summary["grade_counts"]["0"], 1)

    def test_unjudged_candidates_do_not_act_as_negatives_in_precision_or_ndcg(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            qrels_tsv = tmp_path / "qrels.tsv"
            retrieval_jsonl = tmp_path / "retrieval.jsonl"

            with qrels_tsv.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=ec.QREL_COLUMNS, delimiter="\t", lineterminator="\n")
                writer.writeheader()
                writer.writerows([
                    {
                        "topic": "t1",
                        "source_passage_id": "s1",
                        "candidate_passage_id": "pos3",
                        "relevance_grade": "3",
                        "relationship_classification": "mechanism",
                        "annotation_status": "verified-positive",
                    },
                    {
                        "topic": "t1",
                        "source_passage_id": "s1",
                        "candidate_passage_id": "neg0",
                        "relevance_grade": "0",
                        "relationship_classification": "unrelated",
                        "annotation_status": "judged",
                    },
                ])

            # Rank 1: unjudged, Rank 2: pos3 (grade 3), Rank 3: neg0 (grade 0), Rank 4: unjudged
            run = {
                "case": "t1",
                "source": "s1",
                "targets": ["pos3"],
                "dense": {"ranked": ["unj1", "pos3", "neg0", "unj2"], "cold_ms": 10.0, "warm_ms": [8.0]},
                "lexical": {"ranked": ["unj1", "unj2"], "cold_ms": 5.0, "warm_ms": [4.0]},
                "grouped": {
                    "ranked": {
                        "relationships": [],
                        "same_concept": [],
                        "similar_meaning": ["unj1", "pos3", "neg0", "unj2"],
                        "wording": [],
                        "lexical_bm25": ["unj1", "unj2"],
                        "bibliographic": [],
                    },
                    "cold_ms": 20.0,
                    "warm_ms": [15.0],
                },
            }
            retrieval_jsonl.write_text(json.dumps(run) + "\n", encoding="utf-8")

            report = ec.evaluate_qrels(retrieval_jsonl, qrels_tsv)
            dense = report["standalone"]["dense"]
            self.assertEqual(dense["hits@5"], 1)
            self.assertEqual(dense["judged@5"], 2)
            self.assertEqual(dense["unjudged@5"], 2)
            # Only 2 of 4 results are judged (1 positive, 1 explicit negative) -> judged_precision@5 = 0.5
            self.assertAlmostEqual(dense["judged_precision@5"], 0.5)
            self.assertAlmostEqual(dense["mrr@20"], 0.5)
            # DCG@5 = 7 / log2(3) ; IDCG@5 = 7 / log2(2) = 7 -> NDCG = 1 / log2(3)
            self.assertAlmostEqual(dense["ndcg@5"], 0.6309297535714575, places=6)

            # Lexical has ONLY unjudged results: judged_precision@5 must be None, not 0.0!
            lex = report["standalone"]["lexical"]
            self.assertEqual(lex["judged@5"], 0)
            self.assertIsNone(lex["judged_precision@5"])

            # Cross-channel duplication catches unj1 + unj2 appearing in both similar_meaning and lexical_bm25.
            dup5 = report["cross_channel_duplication"]["@5"]
            self.assertEqual(dup5["total_slots"], 6)
            self.assertEqual(dup5["unique_candidates"], 4)
            self.assertEqual(dup5["duplicate_slots"], 2)
            self.assertEqual(dup5["multi_channel_candidates"], 2)
            self.assertEqual(dup5["pairwise_overlaps"]["lexical_bm25+similar_meaning"], 2)


if __name__ == "__main__":
    unittest.main()
