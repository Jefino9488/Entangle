"""Unit tests for the retrieval evaluation, TSV export, and qrels metrics."""
import csv
import json
from pathlib import Path
import re
import sqlite3
import subprocess
import tempfile
import unittest

import evaluate_connections as ec

BENCHMARKS_DIR = Path(__file__).resolve().parent
ANNOTATE_HTML = BENCHMARKS_DIR / "annotate.html"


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

    def test_rejects_invalid_grades_mismatched_statuses_and_duplicate_pairs(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)

            def write_rows(filename, headers, rows):
                path = tmp_path / filename
                with path.open("w", encoding="utf-8", newline="") as handle:
                    writer = csv.DictWriter(handle, fieldnames=headers, delimiter="\t")
                    writer.writeheader()
                    writer.writerows(rows)
                return path

            headers = [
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
            base_row = {
                "domain": "medical",
                "topic": "t1",
                "source_passage_id": "s1",
                "source_text": "source",
                "candidate_passage_id": "c1",
                "candidate_text": "candidate",
                "source_book": "B1",
                "candidate_book": "B2",
                "candidate_discovery_channel": "LEXICAL_BM25",
                "all_channels": "LEXICAL_BM25",
                "channel_details": "[]",
                "original_rank": "1",
                "original_score": "1.0",
                "human_relevance_grade": "2",
                "relationship_classification": "shared_concept",
                "annotation_note": "good",
                "annotation_status": "judged",
            }

            invalid_grade = write_rows(
                "bad-grade.tsv", headers, [{**base_row, "human_relevance_grade": "5"}]
            )
            with self.assertRaisesRegex(ValueError, "Invalid relevance grade"):
                ec.build_qrels(invalid_grade, tmp_path / "q1.tsv")

            unjudged_with_grade = write_rows(
                "bad-unjudged.tsv", headers, [{**base_row, "annotation_status": "unjudged"}]
            )
            with self.assertRaisesRegex(ValueError, "unjudged"):
                ec.build_qrels(unjudged_with_grade, tmp_path / "q2.tsv")

            judged_blank = write_rows(
                "bad-blank.tsv", headers, [{**base_row, "human_relevance_grade": ""}]
            )
            with self.assertRaisesRegex(ValueError, "without grade"):
                ec.build_qrels(judged_blank, tmp_path / "q3.tsv")

            duplicate_pair = write_rows(
                "dup.tsv",
                headers,
                [base_row, {**base_row, "human_relevance_grade": "1"}],
            )
            with self.assertRaisesRegex(ValueError, "Duplicate source/candidate pair"):
                ec.build_qrels(duplicate_pair, tmp_path / "q4.tsv")

            bad_row_cols = tmp_path / "malformed.tsv"
            bad_row_cols.write_text(
                "\t".join(headers) + "\n" + "medical\tt1\ts1\n", encoding="utf-8"
            )
            with self.assertRaisesRegex(ValueError, "Malformed TSV row"):
                ec.build_qrels(bad_row_cols, tmp_path / "q5.tsv")

    def test_bibliographic_channel_multidomain_versioned_manifest_and_db_validation(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            db_path = tmp_path / "bench.sqlite"
            with sqlite3.connect(db_path) as conn:
                conn.executescript(
                    """
                    CREATE TABLE documents (id TEXT PRIMARY KEY, title TEXT NOT NULL);
                    CREATE TABLE document_editions (id TEXT PRIMARY KEY, document_id TEXT NOT NULL);
                    CREATE TABLE passages (id TEXT PRIMARY KEY, edition_id TEXT NOT NULL, text TEXT NOT NULL);
                    INSERT INTO documents VALUES ('doc1', 'Constitutional Cases');
                    INSERT INTO documents VALUES ('doc2', 'Statutory Interpretation');
                    INSERT INTO document_editions VALUES ('ed1', 'doc1');
                    INSERT INTO document_editions VALUES ('ed2', 'doc2');
                    INSERT INTO passages VALUES ('doc1:p:1', 'ed1', 'Interstate commerce scope.');
                    INSERT INTO passages VALUES ('doc2:p:5', 'ed2', 'Substantial effect test cited on p. 5.');
                    INSERT INTO passages VALUES ('doc2:p:9', 'ed2', 'Unrelated appendix note.');
                    """
                )

            cand_jsonl = tmp_path / "candidates.jsonl"
            review_tsv = tmp_path / "review.tsv"
            review_v2_tsv = tmp_path / "review-resumed.tsv"
            qrels_v2 = tmp_path / "collected-qrels-v2.tsv"
            manifest_json = tmp_path / "collected-qrels-v2.manifest.json"

            case = {
                "domain": "constitutional-law",
                "case": "commerce-clause",
                "source": {
                    "id": "doc1:p:1",
                    "document_id": "doc1",
                    "document_title": "Constitutional Cases",
                    "text": "Interstate\tcommerce\n\"scope\".",
                },
                "targets": [
                    {
                        "id": "doc2:p:5",
                        "document_id": "doc2",
                        "document_title": "Statutory Interpretation",
                        "text": "Substantial effect test.",
                    }
                ],
                "channels": {
                    "bibliographic": [
                        {
                            "id": "doc2:p:5",
                            "document_id": "doc2",
                            "document_title": "Statutory Interpretation",
                            "rank": 1,
                            "score": 0.9125,
                            "text": "Substantial effect test.",
                        }
                    ],
                    "lexical_bm25": [
                        {
                            "id": "doc2:p:5",
                            "document_id": "doc2",
                            "document_title": "Statutory Interpretation",
                            "rank": 3,
                            "score": 4.25,
                            "text": "Substantial effect test.",
                        },
                        {
                            "id": "doc2:p:9",
                            "document_id": "doc2",
                            "document_title": "Statutory Interpretation",
                            "rank": 1,
                            "score": 5.5,
                            "text": "Appendix note.",
                        },
                    ],
                },
            }
            cand_jsonl.write_text(json.dumps(case) + "\n", encoding="utf-8")

            summary = ec.export_tsv(cand_jsonl, review_tsv, db_path=db_path)
            self.assertEqual(summary["rows"], 2)
            self.assertEqual(summary["verified_positive"], 1)
            self.assertEqual(summary["unjudged"], 1)

            with review_tsv.open(encoding="utf-8", newline="") as handle:
                rows = list(csv.DictReader(handle, delimiter="\t"))
            by_id = {row["candidate_passage_id"]: row for row in rows}
            target_row = by_id["doc2:p:5"]
            self.assertEqual(target_row["domain"], "constitutional-law")
            self.assertEqual(target_row["candidate_discovery_channel"], "BIBLIOGRAPHIC")
            self.assertEqual(
                target_row["all_channels"],
                "lexical_bm25:LEXICAL_BM25@3;bibliographic:BIBLIOGRAPHIC@1",
            )
            details = json.loads(target_row["channel_details"])
            self.assertEqual(
                [item["channel"] for item in details],
                ["LEXICAL_BM25", "BIBLIOGRAPHIC"],
            )
            self.assertEqual(details[0]["rank"], 3)
            self.assertEqual(details[1]["rank"], 1)

            # Simulate interrupted partial annotation: annotate doc2:p:9 with embedded newline/tabs/quotes
            by_id["doc2:p:9"]["human_relevance_grade"] = "0"
            by_id["doc2:p:9"]["annotation_status"] = "judged"
            by_id["doc2:p:9"]["relationship_classification"] = "false_positive"
            by_id["doc2:p:9"]["annotation_note"] = 'Contains\t"tabs"\nand newlines'
            with review_v2_tsv.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=ec.REVIEW_COLUMNS, delimiter="\t")
                writer.writeheader()
                writer.writerows(rows)

            # Re-export with --existing must preserve partial grades, notes, and domain!
            review_reimported = tmp_path / "review-reimported.tsv"
            resumed_summary = ec.export_tsv(
                cand_jsonl, review_reimported, existing_path=review_v2_tsv, db_path=db_path
            )
            self.assertEqual(resumed_summary["verified_positive"], 1)
            self.assertEqual(resumed_summary["judged"], 1)
            self.assertEqual(resumed_summary["unjudged"], 0)

            build_summary = ec.build_qrels(
                review_reimported,
                qrels_v2,
                db_path=db_path,
                version="v2",
                manifest_path=manifest_json,
            )
            self.assertEqual(build_summary["qrel_rows"], 2)
            self.assertEqual(build_summary["qrels_version"], "v2")
            self.assertTrue(manifest_json.exists())
            manifest = json.loads(manifest_json.read_text(encoding="utf-8"))
            self.assertEqual(manifest["qrels_version"], "v2")
            self.assertEqual(manifest["db_validation"]["missing_query_ids"], [])
            self.assertEqual(manifest["db_validation"]["missing_candidate_ids"], [])

            with qrels_v2.open(encoding="utf-8", newline="") as handle:
                qrows = list(csv.DictReader(handle, delimiter="\t"))
            q_neg = next(r for r in qrows if r["candidate_passage_id"] == "doc2:p:9")
            self.assertEqual(q_neg["annotation_note"], 'Contains\t"tabs"\nand newlines')
            self.assertEqual(q_neg["relevance_grade"], "0")

            # Passing compiled qrels TSV as --existing must also preserve grades & notes cleanly
            review_from_qrels = tmp_path / "review-from-qrels.tsv"
            reseed_summary = ec.export_tsv(
                cand_jsonl, review_from_qrels, existing_path=qrels_v2, db_path=db_path
            )
            self.assertEqual(reseed_summary["verified_positive"], 1)
            self.assertEqual(reseed_summary["judged"], 1)
            self.assertEqual(reseed_summary["unjudged"], 0)

            # Now test DB validation failure on invalid candidate passage ID, missing query ID, and self-link
            bad_review = tmp_path / "bad-db-review.tsv"
            bad_rows = [
                {
                    **rows[0],
                    "candidate_passage_id": "doc2:p:missing",
                }
            ]
            with bad_review.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=ec.REVIEW_COLUMNS, delimiter="\t")
                writer.writeheader()
                writer.writerows(bad_rows)
            with self.assertRaisesRegex(ValueError, "missing_candidate_ids"):
                ec.build_qrels(bad_review, tmp_path / "fail.tsv", db_path=db_path)

            bad_query_review = tmp_path / "bad-query-review.tsv"
            with bad_query_review.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=ec.REVIEW_COLUMNS, delimiter="\t")
                writer.writeheader()
                writer.writerow({**rows[0], "source_passage_id": "doc1:p:missing"})
            with self.assertRaisesRegex(ValueError, "missing_query_ids"):
                ec.build_qrels(bad_query_review, tmp_path / "fail-q.tsv", db_path=db_path)

            self_link_review = tmp_path / "self-link-review.tsv"
            with self_link_review.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=ec.REVIEW_COLUMNS, delimiter="\t")
                writer.writeheader()
                writer.writerow({**rows[0], "candidate_passage_id": "doc1:p:1"})
            with self.assertRaisesRegex(ValueError, "same_passage_pairs"):
                ec.build_qrels(self_link_review, tmp_path / "fail-s.tsv", db_path=db_path)

    def test_evaluation_reports_precision_caveat_unjudged_queries_and_per_domain(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp_path = Path(tmp)
            qrels_tsv = tmp_path / "qrels-pos-only.tsv"
            queries_tsv = tmp_path / "queries.tsv"
            retrieval_jsonl = tmp_path / "retrieval.jsonl"

            queries_tsv.write_text(
                "\n".join(
                    [
                        "# Domain\tTopic\tSource\tTargets",
                        "medical\ttopic-med\ts_med\tc_med",
                        "history\ttopic-unjudged\ts_hist\t",
                    ]
                )
                + "\n",
                encoding="utf-8",
            )

            with qrels_tsv.open("w", encoding="utf-8", newline="") as handle:
                writer = csv.DictWriter(handle, fieldnames=ec.QREL_COLUMNS, delimiter="\t")
                writer.writeheader()
                writer.writerow(
                    {
                        "domain": "medical",
                        "topic": "topic-med",
                        "source_passage_id": "s_med",
                        "candidate_passage_id": "c_med",
                        "relevance_grade": "3",
                        "relationship_classification": "shared_concept",
                        "annotation_note": "",
                        "annotation_status": "verified-positive",
                    }
                )

            runs = [
                {
                    "domain": "medical",
                    "case": "topic-med",
                    "source": "s_med",
                    "targets": ["c_med"],
                    "lexical": {"ranked": ["c_med", "u_med"], "cold_ms": 2.0, "warm_ms": [1.5]},
                    "dense": {"ranked": ["c_med", "u_med"], "cold_ms": 4.0, "warm_ms": [3.0]},
                    "grouped": {
                        "ranked": {"lexical_bm25": ["c_med", "u_med"]},
                        "cold_ms": 6.0,
                        "warm_ms": [5.0],
                    },
                },
                {
                    "domain": "history",
                    "case": "topic-unjudged",
                    "source": "s_hist",
                    "targets": [],
                    "lexical": {"ranked": ["u_hist_1"], "cold_ms": 2.0, "warm_ms": [1.5]},
                    "dense": {"ranked": ["u_hist_1"], "cold_ms": 4.0, "warm_ms": [3.0]},
                    "grouped": {
                        "ranked": {"lexical_bm25": ["u_hist_1"]},
                        "cold_ms": 6.0,
                        "warm_ms": [5.0],
                    },
                },
            ]
            retrieval_jsonl.write_text(
                "\n".join(json.dumps(r) for r in runs) + "\n", encoding="utf-8"
            )

            report = ec.evaluate_qrels(retrieval_jsonl, qrels_tsv, queries_path=queries_tsv)
            lb = report["label_breakdown"]
            self.assertFalse(lb["has_negative_judgments"])
            self.assertIn("precision", lb["precision_caveat"].lower())
            self.assertEqual(lb["unjudged_queries"], ["s_hist"])
            self.assertEqual(report["standalone"]["lexical"]["evaluable_queries"], 1)
            self.assertAlmostEqual(report["standalone"]["lexical"]["recall@5"], 1.0)
            self.assertAlmostEqual(report["standalone"]["lexical"]["ndcg@5"], 1.0)

            per_q = {q["source_passage_id"]: q for q in report["per_query"]}
            self.assertTrue(per_q["s_med"]["has_judgments"])
            self.assertFalse(per_q["s_hist"]["has_judgments"])
            self.assertIsNone(per_q["s_hist"]["standalone"]["lexical"]["recall@5"])
            self.assertIsNone(per_q["s_hist"]["standalone"]["lexical"]["judged_precision@5"])

            self.assertIn("per_domain", report)
            self.assertEqual(report["per_domain"]["medical"]["queries"], 1)
            self.assertEqual(report["per_domain"]["history"]["queries"], 1)

    def test_offline_html_annotator_tsv_blind_review_and_loss_protection(self):
        html = ANNOTATE_HTML.read_text(encoding="utf-8")
        self.assertNotIn("http://", html)
        self.assertNotIn("https://", html)
        self.assertNotIn("innerHTML", html)

        scripts = re.findall(r"<script>(.*?)</script>", html, flags=re.DOTALL)
        self.assertEqual(len(scripts), 1)
        js_code = scripts[0]

        sample_tsv = (
            "domain\ttopic\tsource_passage_id\tsource_text\tcandidate_passage_id\t"
            "candidate_text\tsource_book\tcandidate_book\tcandidate_discovery_channel\t"
            "all_channels\tchannel_details\toriginal_rank\toriginal_score\t"
            "human_relevance_grade\trelationship_classification\tannotation_note\tannotation_status\r\n"
            'medical\tt1\ts1\t"Source\twith\nnewline"\tc1\t"Cand ""quoted"""\tBook A\tBook B\t'
            'BIBLIOGRAPHIC\tlexical_bm25:LEXICAL_BM25@3;bibliographic:BIBLIOGRAPHIC@1\t'
            '"[{""channel"":""BIBLIOGRAPHIC"",""rank"":1,""score"":0.9}]"\t1\t0.9\t3\t'
            'shared_concept\t"Seed\nnote"\tverified-positive\r\n'
            'medical\tt1\ts1\t"Source\twith\nnewline"\tc2\tCandidate two\tBook A\tBook B\t'
            'LEXICAL_BM25\tlexical_bm25:LEXICAL_BM25@2\t'
            '"[{""channel"":""LEXICAL_BM25"",""rank"":2,""score"":4.5}]"\t2\t4.5\t\t\t\tunjudged\r\n'
        )

        node_test = r"""
const assert = require('node:assert/strict');
const mod = {};
const module = { exports: mod };
eval(process.env.ANNOTATOR_JS);
const api = module.exports;

const sample = process.env.SAMPLE_TSV;
const parsed = api.parseReviewTsv(sample);
assert.equal(parsed.rows.length, 2);
assert.equal(parsed.rows[0].source_text, 'Source\twith\nnewline');
assert.equal(parsed.rows[0].candidate_text, 'Cand "quoted"');
assert.equal(parsed.rows[0].annotation_note, 'Seed\nnote');
assert.deepEqual(api.extractChannelNames(parsed.rows[0]), ['BIBLIOGRAPHIC', 'LEXICAL_BM25']);
assert.equal(api.parseChannelDetails(parsed.rows[0])[0].channel, 'BIBLIOGRAPHIC');
assert.equal(parsed.rows[1].annotation_status, 'unjudged');

// Reject duplicate pairs in HTML loader
const dupSample = sample + sample.split('\r\n')[2] + '\r\n';
assert.throws(() => api.parseReviewTsv(dupSample), /Duplicate/);

// Blind-review hides metadata until graded, even if revealed set contains the pair ID
const revealed = new Set([api.buildPairId(parsed.rows[1])]);
const unjudgedVis = api.getMetadataVisibility(parsed.rows[1], true, revealed);
assert.equal(unjudgedVis.visible, false);
assert.equal(unjudgedVis.canReveal, false);

// Grading unjudged pair updates status cleanly without losing verified-positive guard or revert on row 0
const vpGuard = api.shouldProtectExistingAnnotation(parsed.rows[0], '2', 'judged');
assert.equal(vpGuard.reason, 'verified-positive');
api.applyGradeMutation(parsed.rows[0], '2');
assert.equal(parsed.rows[0].annotation_status, 'judged');
api.applyGradeMutation(parsed.rows[0], '3');
assert.equal(parsed.rows[0].annotation_status, 'verified-positive');

api.applyGradeMutation(parsed.rows[1], '0');
assert.equal(parsed.rows[1].annotation_status, 'judged');
const judgedHidden = api.getMetadataVisibility(parsed.rows[1], true, new Set());
assert.equal(judgedHidden.visible, false);
assert.equal(judgedHidden.canReveal, true);
const judgedRevealed = api.getMetadataVisibility(parsed.rows[1], true, revealed);
assert.equal(judgedRevealed.visible, true);

// Clearing grade keeps unjudged distinct from grade 0
api.applyGradeMutation(parsed.rows[1], '');
assert.equal(parsed.rows[1].human_relevance_grade, '');
assert.equal(parsed.rows[1].annotation_status, 'unjudged');

// Channel filter matches semicolon-formatted channels only when blind mode is OFF
assert.equal(
  api.matchesFilters(parsed.rows[0], { domain: 'ALL', topic: 'ALL', status: 'ALL', channel: 'SIMILAR_MEANING', query: '' }, true),
  true
);
assert.equal(
  api.matchesFilters(parsed.rows[0], { domain: 'ALL', topic: 'ALL', status: 'ALL', channel: 'LEXICAL_BM25', query: '' }, false),
  true
);
assert.equal(
  api.matchesFilters(parsed.rows[1], { domain: 'ALL', topic: 'ALL', status: 'ALL', channel: 'BIBLIOGRAPHIC', query: '' }, false),
  false
);

// Legacy 14-column header loads cleanly and preserves notes on export
const v1Sample = [
  'topic\tsource_passage_id\tsource_text\tcandidate_passage_id\tcandidate_text\tsource_book\tcandidate_book\tcandidate_discovery_channel\tall_channels\toriginal_rank\toriginal_score\thuman_relevance_grade\trelationship_classification\tannotation_status',
  't1\ts1\tSrc\tc1\tCand\tB1\tB2\tONNX_DENSE\tONNX_DENSE\t1\t0.8\t\t\tunjudged'
].join('\n');
const v1Parsed = api.parseReviewTsv(v1Sample);
assert.equal(v1Parsed.rows.length, 1);
assert.ok(v1Parsed.headers.includes('annotation_note'));

// Export round-trip preserves exact fields including embedded quotes/tabs/newlines
const exported = api.serializeReviewTsv(parsed.headers, parsed.rows);
const reparsed = api.parseReviewTsv(exported);
assert.equal(reparsed.rows[0].annotation_note, 'Seed\nnote');
assert.equal(reparsed.rows[1].annotation_status, 'unjudged');
console.log('NODE_UI_OK');
"""
        proc = subprocess.run(
            ["node", "-e", node_test],
            env={"ANNOTATOR_JS": js_code, "SAMPLE_TSV": sample_tsv},
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(proc.returncode, 0, msg=proc.stderr + proc.stdout)
        self.assertIn("NODE_UI_OK", proc.stdout)


if __name__ == "__main__":
    unittest.main()
