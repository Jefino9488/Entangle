-- Index graph lookups and child foreign keys used by cleanup/cascades.
CREATE INDEX assertions_relationship ON assertions(relationship_id);
CREATE INDEX assertions_edition ON assertions(edition_id);
CREATE INDEX evidence_passage ON evidence(passage_id);
CREATE INDEX relationships_source ON relationships(source_concept_id);
CREATE INDEX relationships_target ON relationships(target_concept_id);
CREATE INDEX annotations_passage ON annotations(passage_id);
CREATE INDEX editions_document ON document_editions(document_id);
PRAGMA user_version = 4;
