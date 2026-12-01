-- Knowledge Engine v2: Terminology adapter, predicate normalization rules, semantic embeddings,
-- configurable hybrid retrieval weights, bibliographic references, and multi-hop research trails.
-- Note: assertions.condition_text column is added conditionally in Store::open before running this script.

CREATE TABLE IF NOT EXISTS terminology_entries (
    id TEXT PRIMARY KEY NOT NULL,
    term_normalized TEXT NOT NULL,
    system TEXT NOT NULL,
    code TEXT NOT NULL,
    preferred_term TEXT NOT NULL,
    synonyms_json TEXT NOT NULL DEFAULT '[]',
    confidence REAL NOT NULL DEFAULT 1.0,
    source_detail TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(term_normalized, system, code)
);
CREATE INDEX IF NOT EXISTS terminology_entries_term ON terminology_entries(term_normalized);

CREATE TABLE IF NOT EXISTS terminology_mappings (
    id TEXT PRIMARY KEY NOT NULL,
    concept_id TEXT NOT NULL REFERENCES concepts(id) ON DELETE CASCADE,
    system TEXT NOT NULL,
    code TEXT NOT NULL,
    preferred_term TEXT NOT NULL,
    confidence REAL NOT NULL DEFAULT 1.0,
    provenance TEXT NOT NULL DEFAULT 'terminology-adapter',
    source_detail TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(concept_id, system, code)
);
CREATE INDEX IF NOT EXISTS terminology_concept ON terminology_mappings(concept_id);
CREATE INDEX IF NOT EXISTS terminology_system_code ON terminology_mappings(system, code);

CREATE TABLE IF NOT EXISTS concept_equivalences (
    id TEXT PRIMARY KEY NOT NULL,
    source_concept_id TEXT NOT NULL REFERENCES concepts(id) ON DELETE CASCADE,
    target_concept_id TEXT NOT NULL REFERENCES concepts(id) ON DELETE CASCADE,
    relation_kind TEXT NOT NULL CHECK(relation_kind IN ('SYNONYM','ABBREVIATION','TERMINOLOGY_MATCH','MORPHOLOGICAL','BROADER','NARROWER')),
    confidence REAL NOT NULL DEFAULT 1.0,
    provenance TEXT NOT NULL DEFAULT 'terminology-adapter',
    evidence_note TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE(source_concept_id, target_concept_id, relation_kind)
);
CREATE INDEX IF NOT EXISTS concept_equiv_source ON concept_equivalences(source_concept_id);
CREATE INDEX IF NOT EXISTS concept_equiv_target ON concept_equivalences(target_concept_id);

CREATE TABLE IF NOT EXISTS predicate_rules (
    id TEXT PRIMARY KEY NOT NULL,
    surface_form TEXT NOT NULL,
    canonical_predicate TEXT NOT NULL,
    inverse_predicate TEXT,
    opposite_predicate TEXT,
    domain_id TEXT REFERENCES domain_profiles(id) ON DELETE CASCADE,
    UNIQUE(surface_form, canonical_predicate)
);
CREATE INDEX IF NOT EXISTS predicate_rules_canon ON predicate_rules(canonical_predicate);

-- Seed canonical predicate opposition/inverse metadata (inflections & nominalizations are resolved by POS+WordNet+Snowball).
INSERT OR IGNORE INTO predicate_rules(id, surface_form, canonical_predicate, inverse_predicate, opposite_predicate, domain_id) VALUES
('pr:causes', 'causes', 'CAUSES', 'CAUSED_BY', 'PREVENTS', NULL),
('pr:prevents', 'prevents', 'PREVENTS', 'PREVENTED_BY', 'CAUSES', NULL),
('pr:regulates', 'regulates', 'REGULATES', 'REGULATED_BY', NULL, NULL),
('pr:coordinates', 'coordinates', 'COORDINATES', 'COORDINATED_BY', NULL, NULL),
('pr:inhibits', 'inhibits', 'INHIBITS', 'INHIBITED_BY', 'SUPPORTS', NULL),
('pr:activates', 'activates', 'ACTIVATES', 'ACTIVATED_BY', 'INHIBITS', NULL),
('pr:treats', 'treats', 'TREATS', 'TREATED_BY', 'CONTRAINDICATES', NULL),
('pr:contraindicates', 'contraindicates', 'CONTRAINDICATES', 'CONTRAINDICATED_BY', 'TREATS', NULL),
('pr:supports', 'supports', 'SUPPORTS', 'SUPPORTED_BY', 'CONTRADICTS', NULL),
('pr:contradicts', 'contradicts', 'CONTRADICTS', 'CONTRADICTED_BY', 'SUPPORTS', NULL),
('pr:part_of', 'part of', 'PART_OF', 'HAS_PART', NULL, NULL),
('pr:controls', 'controls', 'CONTROLS', 'CONTROLLED_BY', NULL, NULL),
('pr:influences', 'influences', 'INFLUENCES', 'INFLUENCED_BY', NULL, NULL),
('pr:affects', 'affects', 'AFFECTS', 'AFFECTED_BY', NULL, NULL),
('pr:depends_on', 'depends on', 'DEPENDS_ON', 'REQUIRED_BY', NULL, NULL),
('pr:requires', 'requires', 'REQUIRES', 'REQUIRED_BY', NULL, NULL),
('pr:produces', 'produces', 'PRODUCES', 'PRODUCED_BY', NULL, NULL),
('pr:implements', 'implements', 'IMPLEMENTS', 'IMPLEMENTED_BY', NULL, NULL),
('pr:associated_with', 'associated with', 'ASSOCIATED_WITH', 'ASSOCIATED_WITH', NULL, NULL);

CREATE TABLE IF NOT EXISTS passage_embeddings (
    passage_id TEXT PRIMARY KEY NOT NULL REFERENCES passages(id) ON DELETE CASCADE,
    model_id TEXT NOT NULL,
    dimensions INTEGER NOT NULL CHECK(dimensions > 0),
    vector_blob BLOB NOT NULL,
    norm REAL NOT NULL DEFAULT 1.0,
    is_neural INTEGER NOT NULL DEFAULT 0,
    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS passage_embeddings_model ON passage_embeddings(model_id);

CREATE TABLE IF NOT EXISTS retrieval_weights (
    profile_key TEXT PRIMARY KEY NOT NULL,
    lexical_weight REAL NOT NULL DEFAULT 0.25,
    concept_weight REAL NOT NULL DEFAULT 0.25,
    relation_weight REAL NOT NULL DEFAULT 0.35,
    vector_weight REAL NOT NULL DEFAULT 0.30,
    updated_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
INSERT OR IGNORE INTO retrieval_weights(profile_key, lexical_weight, concept_weight, relation_weight, vector_weight)
VALUES ('default', 0.25, 0.25, 0.35, 0.30);

CREATE TABLE IF NOT EXISTS document_identifiers (
    id TEXT PRIMARY KEY NOT NULL,
    document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    id_type TEXT NOT NULL CHECK(id_type IN ('DOI','PMID','PMCID','ISBN','ARXIV','URL','TITLE_NORM')),
    id_value TEXT NOT NULL,
    normalized_value TEXT NOT NULL,
    source TEXT NOT NULL DEFAULT 'extracted',
    UNIQUE(document_id, id_type, normalized_value)
);
CREATE INDEX IF NOT EXISTS doc_ids_norm ON document_identifiers(id_type, normalized_value);
CREATE INDEX IF NOT EXISTS doc_ids_doc ON document_identifiers(document_id);

CREATE TABLE IF NOT EXISTS bibliographic_references (
    id TEXT PRIMARY KEY NOT NULL,
    source_document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    source_passage_id TEXT REFERENCES passages(id) ON DELETE CASCADE,
    raw_citation TEXT NOT NULL,
    cited_title TEXT,
    cited_authors TEXT,
    cited_year TEXT,
    cited_doi TEXT,
    cited_pmid TEXT,
    cited_isbn TEXT,
    cited_arxiv TEXT,
    target_document_id TEXT REFERENCES documents(id) ON DELETE SET NULL,
    match_method TEXT,
    match_confidence REAL NOT NULL DEFAULT 0.0,
    start_offset INTEGER,
    end_offset INTEGER,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS bib_refs_source_doc ON bibliographic_references(source_document_id);
CREATE INDEX IF NOT EXISTS bib_refs_target_doc ON bibliographic_references(target_document_id);
CREATE INDEX IF NOT EXISTS bib_refs_passage ON bibliographic_references(source_passage_id);

CREATE TABLE IF NOT EXISTS research_trails (
    id TEXT PRIMARY KEY NOT NULL,
    title TEXT NOT NULL,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS research_trail_steps (
    trail_id TEXT NOT NULL REFERENCES research_trails(id) ON DELETE CASCADE,
    step_order INTEGER NOT NULL,
    step_kind TEXT NOT NULL CHECK(step_kind IN ('passage','concept','bibliographic','assertion')),
    entity_id TEXT NOT NULL,
    note TEXT NOT NULL DEFAULT '',
    PRIMARY KEY(trail_id, step_order)
);

PRAGMA user_version = 10;
