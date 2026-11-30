CREATE TABLE connection_feedback (
    first_passage_id TEXT NOT NULL REFERENCES passages(id) ON DELETE CASCADE,
    second_passage_id TEXT NOT NULL REFERENCES passages(id) ON DELETE CASCADE,
    vote INTEGER NOT NULL CHECK(vote IN (-1, 1)),
    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CHECK(first_passage_id < second_passage_id),
    PRIMARY KEY(first_passage_id, second_passage_id)
);
CREATE INDEX connection_feedback_second ON connection_feedback(second_passage_id);
ALTER TABLE passages ADD COLUMN assertions_indexed INTEGER NOT NULL DEFAULT 0;
CREATE INDEX passages_needing_assertions ON passages(id) WHERE assertions_indexed=0;
PRAGMA user_version = 8;
