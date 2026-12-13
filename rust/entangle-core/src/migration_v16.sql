-- Concept mention_count maintenance and FTS5 concept search (canonical names + aliases + substring trigram).
-- Note: `ALTER TABLE concepts ADD COLUMN mention_count` is applied conditionally in Store::open.
UPDATE concepts SET mention_count = (
    SELECT count(*) FROM concept_mentions m WHERE m.concept_id = concepts.id
);
CREATE INDEX IF NOT EXISTS idx_concepts_mention_rank
    ON concepts(mention_count DESC, length(label) DESC, label);

CREATE TRIGGER IF NOT EXISTS concept_mentions_cnt_ai AFTER INSERT ON concept_mentions BEGIN
    UPDATE concepts SET mention_count = mention_count + 1 WHERE id = new.concept_id;
END;
CREATE TRIGGER IF NOT EXISTS concept_mentions_cnt_ad AFTER DELETE ON concept_mentions BEGIN
    UPDATE concepts SET mention_count = max(0, mention_count - 1) WHERE id = old.concept_id;
END;

CREATE VIRTUAL TABLE IF NOT EXISTS concepts_fts USING fts5(
    canonical_name, label, aliases_text, tokenize='unicode61'
);
CREATE VIRTUAL TABLE IF NOT EXISTS concepts_trigram_fts USING fts5(
    canonical_name, label, aliases_text, tokenize='trigram'
);

DELETE FROM concepts_fts;
INSERT INTO concepts_fts(rowid, canonical_name, label, aliases_text)
SELECT c.rowid, c.canonical_name, c.label,
       COALESCE((SELECT group_concat(a.alias, ' ') FROM concept_aliases a WHERE a.concept_id = c.id), '')
FROM concepts c;

DELETE FROM concepts_trigram_fts;
INSERT INTO concepts_trigram_fts(rowid, canonical_name, label, aliases_text)
SELECT c.rowid, c.canonical_name, c.label,
       COALESCE((SELECT group_concat(a.alias, ' ') FROM concept_aliases a WHERE a.concept_id = c.id), '')
FROM concepts c;

CREATE TRIGGER IF NOT EXISTS concepts_fts_ai AFTER INSERT ON concepts BEGIN
    INSERT INTO concepts_fts(rowid, canonical_name, label, aliases_text)
    VALUES (new.rowid, new.canonical_name, new.label, '');
    INSERT INTO concepts_trigram_fts(rowid, canonical_name, label, aliases_text)
    VALUES (new.rowid, new.canonical_name, new.label, '');
END;
CREATE TRIGGER IF NOT EXISTS concepts_fts_ad AFTER DELETE ON concepts BEGIN
    DELETE FROM concepts_fts WHERE rowid = old.rowid;
    DELETE FROM concepts_trigram_fts WHERE rowid = old.rowid;
END;
CREATE TRIGGER IF NOT EXISTS concepts_fts_au AFTER UPDATE OF canonical_name, label ON concepts BEGIN
    DELETE FROM concepts_fts WHERE rowid = old.rowid;
    INSERT INTO concepts_fts(rowid, canonical_name, label, aliases_text)
    VALUES (new.rowid, new.canonical_name, new.label,
        COALESCE((SELECT group_concat(a.alias, ' ') FROM concept_aliases a WHERE a.concept_id = new.id), ''));
    DELETE FROM concepts_trigram_fts WHERE rowid = old.rowid;
    INSERT INTO concepts_trigram_fts(rowid, canonical_name, label, aliases_text)
    VALUES (new.rowid, new.canonical_name, new.label,
        COALESCE((SELECT group_concat(a.alias, ' ') FROM concept_aliases a WHERE a.concept_id = new.id), ''));
END;
CREATE TRIGGER IF NOT EXISTS concept_aliases_fts_ai AFTER INSERT ON concept_aliases BEGIN
    DELETE FROM concepts_fts WHERE rowid = (SELECT rowid FROM concepts WHERE id = new.concept_id);
    INSERT INTO concepts_fts(rowid, canonical_name, label, aliases_text)
    SELECT c.rowid, c.canonical_name, c.label,
           COALESCE((SELECT group_concat(a.alias, ' ') FROM concept_aliases a WHERE a.concept_id = c.id), '')
    FROM concepts c WHERE c.id = new.concept_id;
    DELETE FROM concepts_trigram_fts WHERE rowid = (SELECT rowid FROM concepts WHERE id = new.concept_id);
    INSERT INTO concepts_trigram_fts(rowid, canonical_name, label, aliases_text)
    SELECT c.rowid, c.canonical_name, c.label,
           COALESCE((SELECT group_concat(a.alias, ' ') FROM concept_aliases a WHERE a.concept_id = c.id), '')
    FROM concepts c WHERE c.id = new.concept_id;
END;
CREATE TRIGGER IF NOT EXISTS concept_aliases_fts_ad AFTER DELETE ON concept_aliases BEGIN
    DELETE FROM concepts_fts WHERE rowid = (SELECT rowid FROM concepts WHERE id = old.concept_id);
    INSERT INTO concepts_fts(rowid, canonical_name, label, aliases_text)
    SELECT c.rowid, c.canonical_name, c.label,
           COALESCE((SELECT group_concat(a.alias, ' ') FROM concept_aliases a WHERE a.concept_id = c.id), '')
    FROM concepts c WHERE c.id = old.concept_id;
    DELETE FROM concepts_trigram_fts WHERE rowid = (SELECT rowid FROM concepts WHERE id = old.concept_id);
    INSERT INTO concepts_trigram_fts(rowid, canonical_name, label, aliases_text)
    SELECT c.rowid, c.canonical_name, c.label,
           COALESCE((SELECT group_concat(a.alias, ' ') FROM concept_aliases a WHERE a.concept_id = c.id), '')
    FROM concepts c WHERE c.id = old.concept_id;
END;

PRAGMA user_version = 16;
