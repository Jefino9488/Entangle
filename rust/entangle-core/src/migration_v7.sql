-- Knowledge Engine v1: Data-driven domain profiles, scoped views, auto-classification metadata, and semantic assertions.
CREATE TABLE IF NOT EXISTS domain_profiles (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    default_categories_json TEXT NOT NULL DEFAULT '[]',
    hints_json TEXT NOT NULL DEFAULT '{}',
    is_active INTEGER NOT NULL DEFAULT 0,
    is_builtin INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS knowledge_scopes (
    id TEXT PRIMARY KEY NOT NULL,
    domain_id TEXT REFERENCES domain_profiles(id) ON DELETE SET NULL,
    name TEXT NOT NULL,
    scope_type TEXT NOT NULL CHECK(scope_type IN ('workspace', 'domain', 'collection')),
    parent_id TEXT REFERENCES knowledge_scopes(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS scope_memberships (
    scope_id TEXT NOT NULL REFERENCES knowledge_scopes(id) ON DELETE CASCADE,
    entity_type TEXT NOT NULL CHECK(entity_type IN ('document', 'concept', 'assertion')),
    entity_id TEXT NOT NULL,
    PRIMARY KEY(scope_id, entity_type, entity_id)
);

CREATE INDEX IF NOT EXISTS scope_memberships_entity ON scope_memberships(entity_type, entity_id);

ALTER TABLE categories ADD COLUMN keywords_json TEXT NOT NULL DEFAULT '[]';

ALTER TABLE documents ADD COLUMN classification_confidence REAL NOT NULL DEFAULT 0.0;
ALTER TABLE documents ADD COLUMN suggested_category_id TEXT REFERENCES categories(id) ON DELETE SET NULL;

ALTER TABLE assertions ADD COLUMN subject_concept_id TEXT REFERENCES concepts(id) ON DELETE CASCADE;
ALTER TABLE assertions ADD COLUMN predicate TEXT NOT NULL DEFAULT 'CO_OCCURS_WITH';
ALTER TABLE assertions ADD COLUMN object_concept_id TEXT REFERENCES concepts(id) ON DELETE CASCADE;
ALTER TABLE assertions ADD COLUMN modality TEXT NOT NULL DEFAULT 'asserted';
ALTER TABLE assertions ADD COLUMN negated INTEGER NOT NULL DEFAULT 0;
ALTER TABLE assertions ADD COLUMN review_status TEXT NOT NULL DEFAULT 'observed';

CREATE INDEX IF NOT EXISTS assertions_review_status ON assertions(review_status);
CREATE INDEX IF NOT EXISTS assertions_predicate ON assertions(predicate);

CREATE TABLE IF NOT EXISTS assertion_reviews (
    id TEXT PRIMARY KEY NOT NULL,
    assertion_id TEXT NOT NULL REFERENCES assertions(id) ON DELETE CASCADE,
    decision TEXT NOT NULL CHECK(decision IN ('confirmed', 'rejected', 'edited')),
    notes TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS assertion_reviews_assertion ON assertion_reviews(assertion_id);

-- Seed workspace root scope
INSERT OR IGNORE INTO knowledge_scopes (id, domain_id, name, scope_type, parent_id)
VALUES ('scope:workspace', NULL, 'All Workspace', 'workspace', NULL);

-- Seed starter data-driven domain profiles (all editable/extensible via database)
INSERT OR IGNORE INTO domain_profiles (id, name, description, default_categories_json, hints_json, is_active, is_builtin)
VALUES
(
    'medical',
    'Medical & Clinical',
    'Anatomy, physiology, pathology, pharmacology, and clinical reference texts.',
    '[{"name":"Anatomy","keywords":["anatomy","organ","muscle","nerve","artery","vein","bone","plexus","histology","tissue","cortex","cranial"]},{"name":"Physiology","keywords":["physiology","homeostasis","regulation","mechanism","membrane","action potential","cardiac output","ventilation","renal","endocrine"]},{"name":"Pathology","keywords":["pathology","disease","syndrome","lesion","inflammation","neoplasm","necrosis","ataxia","ischemia","infarction","carcinoma"]},{"name":"Pharmacology","keywords":["pharmacology","drug","agonist","antagonist","receptor","dosage","pharmacokinetics","half-life","metabolism","toxicity","inhibition"]},{"name":"Biochemistry","keywords":["biochemistry","enzyme","protein","pathway","metabolism","atp","glycolysis","synthesis","amino acid","nucleotide"]}]',
    '{"relationship_vocab":["causes","treats","regulates","inhibits","part_of","associated_with","indicates","contraindicates"],"search_lens_default":"ConceptualClarity"}',
    0,
    1
),
(
    'engineering',
    'Engineering & Tech',
    'Software, electrical circuits, mechanics, mathematics, and technical manuals.',
    '[{"name":"Software & CS","keywords":["algorithm","software","architecture","database","compiler","concurrency","network","protocol","complexity","memory"]},{"name":"Electrical & Circuits","keywords":["circuit","voltage","current","impedance","transistor","amplifier","signal","frequency","capacitor","inductor"]},{"name":"Mechanical & Systems","keywords":["mechanics","thermodynamics","stress","strain","fluid","torque","dynamics","kinematics","control system","feedback"]},{"name":"Mathematics","keywords":["theorem","proof","matrix","differential","integral","probability","vector","eigenvalue","topology","calculus"]}]',
    '{"relationship_vocab":["implements","depends_on","optimizes","controls","part_of","transforms","measures"],"search_lens_default":"ConceptualClarity"}',
    0,
    1
),
(
    'academic',
    'Academic Research',
    'Research papers, literature reviews, methodologies, and scholarly citations.',
    '[{"name":"Primary Papers","keywords":["abstract","introduction","methodology","results","discussion","conclusion","hypothesis","experiment","dataset"]},{"name":"Literature Reviews","keywords":["review","survey","meta-analysis","synthesis","state of the art","taxonomy","comparison"]},{"name":"Methodology","keywords":["protocol","statistical","regression","validation","benchmark","baseline","ablation","evaluation"]}]',
    '{"relationship_vocab":["supports","contradicts","extends","cites","evaluates","part_of"],"search_lens_default":"ConceptualClarity"}',
    0,
    1
),
(
    'general',
    'General Knowledge',
    'Books, philosophy, history, personal notes, and cross-disciplinary reading.',
    '[{"name":"Non-Fiction","keywords":["history","society","economics","biography","culture","civilization","evolution"]},{"name":"Philosophy & Ideas","keywords":["philosophy","ethics","epistemology","logic","reasoning","argument","consciousness"]},{"name":"Reference","keywords":["encyclopedia","handbook","manual","guide","glossary","index"]},{"name":"Notes & Essays","keywords":["essay","reflection","journal","note","summary","commentary"]}]',
    '{"relationship_vocab":["related_to","influences","defines","contrasts_with","part_of","supports"],"search_lens_default":"Occurrences"}',
    1,
    1
);

PRAGMA user_version = 7;
