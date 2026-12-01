"""Score exact typed claims on the manually labeled passages from collected."""
import argparse
import csv
import json
from pathlib import Path
import sqlite3

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("database", type=Path)
parser.add_argument("--labels", type=Path, default=Path(__file__).with_name("collected-assertions.tsv"))
args = parser.parse_args()

gold = set()
passages = set()
with args.labels.open(newline="", encoding="utf-8") as labels:
    for passage, predicate, *claim in csv.reader(labels, delimiter="\t"):
        if passage.startswith("#"):
            continue
        passages.add(passage)
        if predicate != "-":
            subject, obj, negated, modality = claim
            gold.add((passage, predicate, "c:" + subject, "c:" + obj, int(negated), modality))

predicted = []
with sqlite3.connect(args.database.resolve().as_uri() + "?mode=ro", uri=True) as database:
    for passage in sorted(passages):
        if not database.execute("SELECT 1 FROM passages WHERE id=?", (passage,)).fetchone():
            raise SystemExit(f"Missing labeled passage {passage}")
        predicted.extend(database.execute(
            """SELECT ev.passage_id, a.predicate, a.subject_concept_id, a.object_concept_id,
                      a.negated, a.modality
               FROM evidence ev JOIN assertions a ON ev.assertion_id=a.id
               WHERE ev.passage_id=? AND a.provenance='deterministic-linguistic'""",
            (passage,),
        ))
correct = len(gold.intersection(predicted))
print(json.dumps({
    "passages": len(passages),
    "labeled": len(gold),
    "predicted": len(predicted),
    "correct": correct,
    "precision": correct / max(len(predicted), 1),
    "recall": correct / max(len(gold), 1),
}))
