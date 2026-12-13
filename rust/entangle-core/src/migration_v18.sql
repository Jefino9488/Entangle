-- Optimize concept_mentions storage: drop redundant indexes and rebuild WITHOUT ROWID
-- with PRIMARY KEY(concept_id, passage_id, start_offset), keeping all column names and ON DELETE CASCADE intact.
DROP INDEX IF EXISTS mentions_concept;
DROP INDEX IF EXISTS mentions_concept_passage;
DROP INDEX IF EXISTS mentions_passage;

DROP TRIGGER IF EXISTS concept_mentions_cnt_ai;
DROP TRIGGER IF EXISTS concept_mentions_cnt_ad;

CREATE TABLE concept_mentions_v18 (
    concept_id TEXT NOT NULL REFERENCES concepts(id) ON DELETE CASCADE,
    passage_id TEXT NOT NULL REFERENCES passages(id) ON DELETE CASCADE,
    start_offset INTEGER NOT NULL,
    end_offset INTEGER NOT NULL,
    id TEXT NOT NULL DEFAULT '',
    PRIMARY KEY(concept_id, passage_id, start_offset)
) WITHOUT ROWID;

INSERT OR IGNORE INTO concept_mentions_v18(concept_id, passage_id, start_offset, end_offset, id)
SELECT concept_id, passage_id, start_offset, end_offset, '' FROM concept_mentions;

DROP TABLE concept_mentions;
ALTER TABLE concept_mentions_v18 RENAME TO concept_mentions;
CREATE INDEX mentions_passage ON concept_mentions(passage_id, concept_id);

CREATE TRIGGER concept_mentions_cnt_ai AFTER INSERT ON concept_mentions BEGIN
    UPDATE concepts SET mention_count = mention_count + 1 WHERE id = new.concept_id;
END;
CREATE TRIGGER concept_mentions_cnt_ad AFTER DELETE ON concept_mentions BEGIN
    UPDATE concepts SET mention_count = max(0, mention_count - 1) WHERE id = old.concept_id;
END;

PRAGMA user_version = 18;
