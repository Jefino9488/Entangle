DROP INDEX passages_needing_assertions;
ALTER TABLE passages RENAME COLUMN assertions_indexed TO assertion_index_version;
CREATE INDEX passages_assertion_version ON passages(assertion_index_version, id);

-- A checkpoint update changes only assertion metadata.
DROP TRIGGER passages_au;
CREATE TRIGGER passages_au AFTER UPDATE OF text, rowid ON passages BEGIN
    INSERT INTO passages_fts(passages_fts, rowid, text) VALUES('delete', old.rowid, old.text);
    INSERT INTO passages_fts(rowid, text) VALUES(new.rowid, new.text);
END;

UPDATE bibliographic_references
SET target_document_id=NULL, match_method=NULL, match_confidence=0
WHERE match_method='title-match';

PRAGMA user_version = 11;
