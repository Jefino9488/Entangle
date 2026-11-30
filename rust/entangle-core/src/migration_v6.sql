-- Evolve assertions and evidence for typed multi-source provenance and verbatim quote grounding.
ALTER TABLE assertions ADD COLUMN provenance TEXT NOT NULL DEFAULT 'deterministic';
ALTER TABLE assertions ADD COLUMN claim_summary TEXT NOT NULL DEFAULT '';
ALTER TABLE assertions ADD COLUMN confidence REAL NOT NULL DEFAULT 1.0;

ALTER TABLE evidence ADD COLUMN excerpt_quote TEXT NOT NULL DEFAULT '';
ALTER TABLE evidence ADD COLUMN start_offset INTEGER;
ALTER TABLE evidence ADD COLUMN end_offset INTEGER;

CREATE INDEX IF NOT EXISTS assertions_provenance ON assertions(provenance);
CREATE INDEX IF NOT EXISTS assertions_rel_edition_prov ON assertions(relationship_id, edition_id, provenance);
PRAGMA user_version = 6;
