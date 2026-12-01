use entangle_android::{
    AnnotationRecord, AssertionRecord, ConnectedComponentRecord, Engine, EngineError,
    EvidenceRecord, GraphEdgeSummaryRecord, GraphPathRecord, GraphSubgraphRecord,
    InferredAssertionInput, RankedConceptRecord, ReaderAssertionInput,
};
use std::collections::BTreeSet;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::atomic::{AtomicU64, Ordering};

static DIR_COUNTER: AtomicU64 = AtomicU64::new(0);

struct TempDir {
    path: PathBuf,
}

impl TempDir {
    fn new(prefix: &str) -> Self {
        let seq = DIR_COUNTER.fetch_add(1, Ordering::Relaxed);
        let dir = std::env::temp_dir().join(format!(
            "entangle_e2e_p1_{prefix}_{}_{}",
            std::process::id(),
            seq
        ));
        fs::create_dir_all(&dir).expect("create temp test dir");
        Self { path: dir }
    }

    fn path(&self) -> &Path {
        &self.path
    }

    fn db_path(&self, name: &str) -> String {
        self.path.join(name).to_string_lossy().into_owned()
    }

    fn write_file(&self, name: &str, contents: &str) -> String {
        let file_path = self.path.join(name);
        fs::write(&file_path, contents).expect("write fixture file");
        file_path.to_string_lossy().into_owned()
    }

    fn write_bytes(&self, name: &str, bytes: &[u8]) -> String {
        let file_path = self.path.join(name);
        fs::write(&file_path, bytes).expect("write fixture bytes");
        file_path.to_string_lossy().into_owned()
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

const V1_SCHEMA_SQL: &str = r#"
CREATE TABLE documents (
    id TEXT PRIMARY KEY NOT NULL,
    title TEXT NOT NULL,
    local_path TEXT NOT NULL UNIQUE,
    media_type TEXT NOT NULL,
    imported_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE document_editions (
    id TEXT PRIMARY KEY NOT NULL,
    document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    label TEXT
);
CREATE TABLE reading_positions (
    document_id TEXT PRIMARY KEY NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    page_index INTEGER NOT NULL DEFAULT 0 CHECK(page_index >= 0),
    scroll_offset INTEGER NOT NULL DEFAULT 0 CHECK(scroll_offset >= 0)
);
CREATE TABLE passages (
    id TEXT PRIMARY KEY NOT NULL,
    edition_id TEXT NOT NULL REFERENCES document_editions(id),
    section TEXT,
    page_number INTEGER CHECK(page_number > 0),
    start_offset INTEGER,
    end_offset INTEGER,
    text TEXT NOT NULL,
    extraction_method TEXT NOT NULL,
    processing_version TEXT NOT NULL
);
CREATE VIRTUAL TABLE passages_fts USING fts5(
    text, content='passages', content_rowid='rowid', tokenize='unicode61'
);
CREATE TRIGGER passages_ai AFTER INSERT ON passages BEGIN
    INSERT INTO passages_fts(rowid, text) VALUES (new.rowid, new.text);
END;
CREATE TRIGGER passages_ad AFTER DELETE ON passages BEGIN
    INSERT INTO passages_fts(passages_fts, rowid, text) VALUES('delete', old.rowid, old.text);
END;
CREATE TRIGGER passages_au AFTER UPDATE ON passages BEGIN
    INSERT INTO passages_fts(passages_fts, rowid, text) VALUES('delete', old.rowid, old.text);
    INSERT INTO passages_fts(rowid, text) VALUES (new.rowid, new.text);
END;
PRAGMA user_version = 1;
"#;

const V5_SCHEMA_SQL: &str = r#"
CREATE TABLE documents (
    id TEXT PRIMARY KEY NOT NULL,
    title TEXT NOT NULL,
    local_path TEXT NOT NULL UNIQUE,
    media_type TEXT NOT NULL,
    imported_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP,
    ingestion_state TEXT NOT NULL DEFAULT 'pending',
    indexed_passages INTEGER NOT NULL DEFAULT 0,
    error TEXT,
    category_id TEXT REFERENCES categories(id) ON DELETE SET NULL,
    last_read_at TEXT
);
CREATE TABLE categories (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL COLLATE NOCASE UNIQUE CHECK(length(trim(name)) > 0)
);
CREATE TABLE document_editions (
    id TEXT PRIMARY KEY NOT NULL,
    document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    label TEXT
);
CREATE TABLE reading_positions (
    document_id TEXT PRIMARY KEY NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    page_index INTEGER NOT NULL DEFAULT 0 CHECK(page_index >= 0),
    scroll_offset INTEGER NOT NULL DEFAULT 0 CHECK(scroll_offset >= 0)
);
CREATE TABLE passages (
    id TEXT PRIMARY KEY NOT NULL,
    edition_id TEXT NOT NULL REFERENCES document_editions(id),
    section TEXT,
    page_number INTEGER CHECK(page_number > 0),
    start_offset INTEGER,
    end_offset INTEGER,
    text TEXT NOT NULL,
    extraction_method TEXT NOT NULL,
    processing_version TEXT NOT NULL,
    ordinal INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX passages_edition_ordinal ON passages(edition_id, ordinal);
CREATE INDEX passages_edition_page_ordinal ON passages(edition_id, page_number, ordinal);
CREATE VIRTUAL TABLE passages_fts USING fts5(
    text, content='passages', content_rowid='rowid', tokenize='unicode61'
);
CREATE VIRTUAL TABLE passage_terms USING fts5vocab(passages_fts, 'row');
CREATE TRIGGER passages_ai AFTER INSERT ON passages BEGIN
    INSERT INTO passages_fts(rowid, text) VALUES (new.rowid, new.text);
END;
CREATE TRIGGER passages_ad AFTER DELETE ON passages BEGIN
    INSERT INTO passages_fts(passages_fts, rowid, text) VALUES('delete', old.rowid, old.text);
END;
CREATE TRIGGER passages_au AFTER UPDATE ON passages BEGIN
    INSERT INTO passages_fts(passages_fts, rowid, text) VALUES('delete', old.rowid, old.text);
    INSERT INTO passages_fts(rowid, text) VALUES (new.rowid, new.text);
END;
CREATE TABLE extraction_queue (
    document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    ordinal INTEGER NOT NULL,
    section TEXT,
    page_number INTEGER,
    text TEXT NOT NULL,
    start_offset INTEGER,
    end_offset INTEGER,
    extraction_method TEXT NOT NULL,
    PRIMARY KEY(document_id, ordinal)
);
CREATE TABLE concepts (
    id TEXT PRIMARY KEY NOT NULL,
    canonical_name TEXT NOT NULL UNIQUE,
    label TEXT NOT NULL
);
CREATE TABLE concept_aliases (
    concept_id TEXT NOT NULL REFERENCES concepts(id) ON DELETE CASCADE,
    alias TEXT NOT NULL,
    PRIMARY KEY(concept_id, alias)
);
CREATE TABLE concept_mentions (
    id TEXT PRIMARY KEY NOT NULL,
    concept_id TEXT NOT NULL REFERENCES concepts(id) ON DELETE CASCADE,
    passage_id TEXT NOT NULL REFERENCES passages(id) ON DELETE CASCADE,
    start_offset INTEGER NOT NULL,
    end_offset INTEGER NOT NULL,
    UNIQUE(concept_id, passage_id, start_offset)
);
CREATE INDEX mentions_concept ON concept_mentions(concept_id);
CREATE INDEX mentions_passage ON concept_mentions(passage_id);
CREATE INDEX mentions_concept_passage ON concept_mentions(concept_id, passage_id);
CREATE TABLE relationships (
    id TEXT PRIMARY KEY NOT NULL,
    source_concept_id TEXT NOT NULL REFERENCES concepts(id) ON DELETE CASCADE,
    target_concept_id TEXT NOT NULL REFERENCES concepts(id) ON DELETE CASCADE,
    relationship_type TEXT NOT NULL,
    UNIQUE(source_concept_id, target_concept_id, relationship_type)
);
CREATE TABLE assertions (
    id TEXT PRIMARY KEY NOT NULL,
    relationship_id TEXT NOT NULL REFERENCES relationships(id) ON DELETE CASCADE,
    edition_id TEXT NOT NULL REFERENCES document_editions(id) ON DELETE CASCADE,
    verification_status TEXT NOT NULL DEFAULT 'observed-co-occurrence',
    processing_version TEXT NOT NULL
);
CREATE TABLE evidence (
    assertion_id TEXT NOT NULL REFERENCES assertions(id) ON DELETE CASCADE,
    passage_id TEXT NOT NULL REFERENCES passages(id) ON DELETE CASCADE,
    PRIMARY KEY(assertion_id, passage_id)
);
CREATE TABLE annotations (
    id TEXT PRIMARY KEY NOT NULL,
    document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    passage_id TEXT REFERENCES passages(id) ON DELETE SET NULL,
    page_index INTEGER NOT NULL CHECK(page_index >= 0),
    kind TEXT NOT NULL CHECK(kind IN ('highlight','note','bookmark')),
    quote TEXT NOT NULL,
    note TEXT NOT NULL,
    color TEXT NOT NULL,
    created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX annotations_document ON annotations(document_id);
CREATE INDEX documents_category ON documents(category_id);
CREATE INDEX assertions_relationship ON assertions(relationship_id);
CREATE INDEX assertions_edition ON assertions(edition_id);
CREATE INDEX evidence_passage ON evidence(passage_id);
CREATE INDEX relationships_source ON relationships(source_concept_id);
CREATE INDEX relationships_target ON relationships(target_concept_id);
CREATE INDEX annotations_passage ON annotations(passage_id);
CREATE INDEX editions_document ON document_editions(document_id);
PRAGMA user_version = 5;
"#;

fn run_sqlite3(db_path: &str, sql: &str) {
    let mut child = Command::new("sqlite3")
        .arg(db_path)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .expect("spawn sqlite3 CLI");
    {
        let stdin = child.stdin.as_mut().expect("sqlite3 stdin");
        stdin
            .write_all(sql.as_bytes())
            .expect("write sql to sqlite3");
    }
    let output = child.wait_with_output().expect("wait for sqlite3");
    assert!(
        output.status.success(),
        "sqlite3 failed: {}",
        String::from_utf8_lossy(&output.stderr)
    );
}

fn ingest_all(
    engine: &Engine,
    doc_id: &str,
    batch_size: u32,
) -> entangle_android::IngestionProgress {
    loop {
        let progress = engine
            .process_document(doc_id.to_string(), batch_size)
            .expect("process_document");
        if matches!(progress.state.as_str(), "ready" | "failed" | "paused") {
            return progress;
        }
    }
}

/// Registers and ingests a text document; keeping each paragraph <= 3 words skips
/// automatic keyphrase extraction (`index_concepts` requires >= 4 words) so graph
/// topologies constructed via `save_inferred_assertion` remain 100% deterministic.
fn register_and_ingest_text(
    engine: &Engine,
    temp: &TempDir,
    doc_id: &str,
    title: &str,
    filename: &str,
    contents: &str,
) -> String {
    let path = temp.write_file(filename, contents);
    engine
        .register_document(
            doc_id.to_string(),
            title.to_string(),
            path,
            "text/plain".to_string(),
        )
        .expect("register_document");
    let progress = ingest_all(engine, doc_id, 32);
    assert_eq!(progress.state, "ready", "expected ready for {doc_id}");
    let passages = engine
        .passages(doc_id.to_string(), None)
        .expect("passages after ingestion");
    passages[0].id.clone()
}

#[test]
fn reader_graph_overview_paginates_quotes_and_preserves_indexed_relationships() {
    let temp = TempDir::new("reader_graph");
    let db = temp.db_path("reader.sqlite");
    let engine = Engine::open(db.clone()).unwrap();
    let quote = "Radial nerve supplies triceps brachii.";
    let text = format!("Radial nerve arises from posterior cord. {quote}");
    let repeated = format!("{text}\n\n").repeat(45);
    let first = register_and_ingest_text(&engine, &temp, "a", "Anatomy", "a.txt", &repeated);
    let second = register_and_ingest_text(&engine, &temp, "b", "Atlas", "b.txt", &text);
    let concepts = engine.concepts_for_passage(first.clone()).unwrap();
    let source = concepts
        .iter()
        .find(|concept| concept.id == "c:radial nerve")
        .unwrap();
    let target = concepts
        .iter()
        .find(|concept| concept.id != source.id)
        .unwrap();
    let save = |passage_id: String, excerpt_quote: String, interpretation: &str| {
        engine.save_reader_assertion(ReaderAssertionInput {
            source_concept_id: source.id.clone(),
            target_concept_id: target.id.clone(),
            relationship_type: "SUPPORTS".into(),
            passage_id,
            excerpt_quote,
            interpretation: interpretation.into(),
        })
    };
    assert!(matches!(
        save(first.clone(), "An invented quote".into(), "A claim"),
        Err(EngineError::Validation { .. })
    ));
    save(first.clone(), quote.into(), "First interpretation").unwrap();
    save(first, quote.into(), "First interpretation").unwrap();
    save(second, quote.into(), "Second interpretation").unwrap();
    assert!(engine
        .search("radial nerve".into(), None, 2)
        .unwrap()
        .iter()
        .all(|passage| passage.document_id == "a"));
    let all_evidence = engine.search_evidence("radial nerve".into(), 2).unwrap();
    assert_eq!(all_evidence.len(), 2);
    assert_ne!(all_evidence[0].document_id, all_evidence[1].document_id);
    let reopened = Engine::open(db).unwrap();
    let graph = reopened
        .graph_overview(
            source.id.clone(),
            1,
            vec!["SUPPORTS".into()],
            Some("reader".into()),
            12,
        )
        .unwrap();
    let edge = &graph.edges[0];
    assert_eq!(edge.assertion_count, 2);
    assert_eq!(edge.evidence_count, 2);
    assert!(edge.assertions.is_empty());
    let path = reopened
        .graph_path_overview(
            source.id.clone(),
            target.id.clone(),
            vec!["SUPPORTS".into()],
        )
        .unwrap();
    assert_eq!(path.edges[0].relationship_id, edge.relationship_id);
    assert!(path.edges[0].assertions.is_empty());

    let page = reopened
        .graph_evidence(edge.relationship_id.clone(), Some("reader".into()), None, 1)
        .unwrap();
    assert_eq!(page.items[0].quote, quote);
    assert_eq!(page.items[0].passage.ordinal, 0);
    assert_eq!(page.items[0].verification_status, "reader-interpreted");
    let next = reopened
        .graph_evidence(edge.relationship_id.clone(), None, page.next_cursor, 1)
        .unwrap();
    assert_ne!(next.items[0].id, page.items[0].id);
    assert_eq!(next.next_cursor, None);
    reopened
        .remove_reader_assertion(page.items[0].assertion_id.clone())
        .unwrap();
    reopened
        .remove_reader_assertion(next.items[0].assertion_id.clone())
        .unwrap();
    assert!(reopened
        .graph_evidence(edge.relationship_id.clone(), None, None, 10)
        .unwrap()
        .items
        .is_empty());
    assert!(reopened
        .graph_overview(source.id.clone(), 1, vec![], None, 12)
        .unwrap()
        .edges
        .iter()
        .any(|edge| edge.relationship_type == "CO_OCCURS_WITH"));
}

#[allow(clippy::too_many_arguments)]
fn add_edge(
    engine: &Engine,
    source: &str,
    target: &str,
    relationship_type: &str,
    passage_id: &str,
    excerpt_quote: &str,
    claim_summary: &str,
    provenance: &str,
    verification_status: &str,
    confidence: f64,
) -> AssertionRecord {
    engine
        .save_inferred_assertion(InferredAssertionInput {
            source_concept_name: source.to_string(),
            target_concept_name: target.to_string(),
            relationship_type: relationship_type.to_string(),
            passage_id: passage_id.to_string(),
            excerpt_quote: excerpt_quote.to_string(),
            claim_summary: claim_summary.to_string(),
            provenance: provenance.to_string(),
            verification_status: verification_status.to_string(),
            confidence,
        })
        .expect("save_inferred_assertion")
}

fn seed_isolated_concept_v5_db(temp: &TempDir, db_name: &str, local_file: &str) -> String {
    let db_str = temp.db_path(db_name);
    let escaped_file = local_file.replace('\'', "''");
    let sql = format!(
        "{V5_SCHEMA_SQL}
INSERT INTO documents(id, title, local_path, media_type, ingestion_state, indexed_passages)
VALUES ('doc-iso', 'Isolated Datum', '{escaped_file}', 'text/plain', 'ready', 1);
INSERT INTO document_editions(id, document_id, label)
VALUES ('doc-iso:initial', 'doc-iso', 'initial');
INSERT INTO reading_positions(document_id, page_index, scroll_offset)
VALUES ('doc-iso', 0, 0);
INSERT INTO passages(id, edition_id, section, page_number, start_offset, end_offset, text, extraction_method, processing_version, ordinal)
VALUES ('doc-iso:p:0', 'doc-iso:initial', 'Overview', 3, 0, 19, 'Magnetosphere study', 'utf8-text-v1', 'entangle-keyphrases-v2', 0);
INSERT INTO concepts(id, canonical_name, label)
VALUES ('c:magnetosphere', 'magnetosphere', 'Magnetosphere');
INSERT INTO concept_aliases(concept_id, alias)
VALUES ('c:magnetosphere', 'Magnetosphere');
INSERT INTO concept_mentions(id, concept_id, passage_id, start_offset, end_offset)
VALUES ('m-iso-1', 'c:magnetosphere', 'doc-iso:p:0', 0, 13);
"
    );
    run_sqlite3(&db_str, &sql);
    db_str
}

// ============================================================================
// TIER 1: Primary Happy-Path (8 features x 5 = 40 tests)
// ============================================================================

#[test]
fn f1_t1_01_fresh_db_status_v6_and_fts5_enabled() {
    let temp = TempDir::new("f1_t1_01");
    let engine = Engine::open(temp.db_path("fresh.sqlite")).expect("open fresh db");
    let status = engine.status().expect("status");
    assert!(!status.engine_version.is_empty());
    assert_eq!(status.schema_version, 11);
    assert_eq!(status.document_count, 0);
    assert!(status.fts5_enabled);
}

#[test]
fn f1_t1_02_reopen_persists_docs_categories_positions_and_last_read() {
    let temp = TempDir::new("f1_t1_02");
    let db_str = temp.db_path("persist.sqlite");
    let file_path = temp.write_file(
        "telemetry.txt",
        "Satellite telemetry transmits orbital inclination metrics to ground control stations.",
    );

    {
        let engine = Engine::open(db_str.clone()).expect("open db");
        engine
            .register_document(
                "doc-sat".to_string(),
                "Orbital Telemetry".to_string(),
                file_path,
                "text/plain".to_string(),
            )
            .expect("register");
        assert_eq!(ingest_all(&engine, "doc-sat", 16).state, "ready");
        engine
            .create_category("cat-astro".to_string(), "Astrodynamics".to_string())
            .expect("create_category");
        engine
            .assign_category("doc-sat".to_string(), Some("cat-astro".to_string()))
            .expect("assign_category");
        engine
            .save_position("doc-sat".to_string(), 4, 280)
            .expect("save_position");
        engine
            .mark_opened("doc-sat".to_string())
            .expect("mark_opened");
    }

    let reopened = Engine::open(db_str).expect("reopen db");
    let docs = reopened.documents().expect("documents");
    assert_eq!(docs.len(), 1);
    assert_eq!(docs[0].id, "doc-sat");
    assert_eq!(docs[0].title, "Orbital Telemetry");
    assert_eq!(docs[0].page_index, 4);
    assert_eq!(docs[0].scroll_offset, 280);
    assert_eq!(docs[0].category_id.as_deref(), Some("cat-astro"));
    assert!(docs[0].last_read_at.is_some());

    let cats = reopened.categories().expect("categories");
    assert_eq!(cats.len(), 1);
    assert_eq!(cats[0].name, "Astrodynamics");
}

#[test]
fn f1_t1_03_forward_migration_v1_and_v5_to_v6_preserves_rows() {
    let temp = TempDir::new("f1_t1_03");

    // 1. v1 -> v6 migration
    let v1_file = temp.write_file(
        "v1_source.txt",
        "Geothermal turbines convert subsurface steam.",
    );
    let v1_db = temp.db_path("v1.sqlite");
    let v1_sql = format!(
        "{V1_SCHEMA_SQL}
INSERT INTO documents(id, title, local_path, media_type)
VALUES ('doc-v1', 'Geothermal Legacy', '{}', 'text/plain');
INSERT INTO document_editions(id, document_id, label)
VALUES ('doc-v1:initial', 'doc-v1', 'first');
INSERT INTO reading_positions(document_id, page_index, scroll_offset)
VALUES ('doc-v1', 2, 75);
INSERT INTO passages(id, edition_id, section, page_number, start_offset, end_offset, text, extraction_method, processing_version)
VALUES ('doc-v1:p:0', 'doc-v1:initial', 'Turbines', 1, 0, 44, 'Geothermal turbines convert subsurface steam.', 'utf8-text-v1', 'v1');
",
        v1_file.replace('\'', "''")
    );
    run_sqlite3(&v1_db, &v1_sql);

    let v1_engine = Engine::open(v1_db).expect("migrate v1 to v6");
    let v1_status = v1_engine.status().expect("v1 status");
    assert_eq!(v1_status.schema_version, 11);
    assert_eq!(v1_status.document_count, 1);
    assert!(v1_status.fts5_enabled);
    let v1_docs = v1_engine.documents().expect("v1 docs");
    assert_eq!(v1_docs[0].page_index, 2);
    assert_eq!(v1_docs[0].scroll_offset, 75);
    let v1_hits = v1_engine
        .search("subsurface steam".to_string(), None, 5)
        .expect("v1 search");
    assert_eq!(v1_hits.len(), 1);
    assert_eq!(v1_hits[0].id, "doc-v1:p:0");

    // 2. v5 -> v6 migration
    let v5_file = temp.write_file(
        "v5_source.txt",
        "Seismic waves refract across basalt strata.",
    );
    let v5_db = temp.db_path("v5.sqlite");
    let v5_sql = format!(
        "{V5_SCHEMA_SQL}
INSERT INTO categories(id, name) VALUES ('cat-geo', 'Geology');
INSERT INTO documents(id, title, local_path, media_type, ingestion_state, indexed_passages, category_id)
VALUES ('doc-v5', 'Seismic Refraction', '{}', 'text/plain', 'ready', 1, 'cat-geo');
INSERT INTO document_editions(id, document_id, label)
VALUES ('doc-v5:initial', 'doc-v5', 'initial');
INSERT INTO reading_positions(document_id, page_index, scroll_offset)
VALUES ('doc-v5', 5, 310);
INSERT INTO passages(id, edition_id, section, page_number, start_offset, end_offset, text, extraction_method, processing_version, ordinal)
VALUES ('doc-v5:p:0', 'doc-v5:initial', 'Crustal Waves', 4, 0, 43, 'Seismic waves refract across basalt strata.', 'utf8-text-v1', 'entangle-keyphrases-v2', 0);
INSERT INTO concepts(id, canonical_name, label)
VALUES ('c:seismic waves', 'seismic waves', 'Seismic Waves'),
       ('c:basalt strata', 'basalt strata', 'Basalt Strata');
INSERT INTO concept_mentions(id, concept_id, passage_id, start_offset, end_offset)
VALUES ('m1', 'c:seismic waves', 'doc-v5:p:0', 0, 13),
       ('m2', 'c:basalt strata', 'doc-v5:p:0', 29, 42);
INSERT INTO relationships(id, source_concept_id, target_concept_id, relationship_type)
VALUES ('r:seismic|basalt', 'c:seismic waves', 'c:basalt strata', 'CO_OCCURS_WITH');
INSERT INTO assertions(id, relationship_id, edition_id, verification_status, processing_version)
VALUES ('a:v5-1', 'r:seismic|basalt', 'doc-v5:initial', 'observed-co-occurrence', 'entangle-keyphrases-v2');
INSERT INTO evidence(assertion_id, passage_id)
VALUES ('a:v5-1', 'doc-v5:p:0');
INSERT INTO annotations(id, document_id, passage_id, page_index, kind, quote, note, color)
VALUES ('ann-v5', 'doc-v5', 'doc-v5:p:0', 3, 'note', 'basalt strata', 'Legacy v5 note', '#AABBCC');
",
        v5_file.replace('\'', "''")
    );
    run_sqlite3(&v5_db, &v5_sql);

    let v5_engine = Engine::open(v5_db).expect("migrate v5 to v6");
    assert_eq!(v5_engine.status().expect("v5 status").schema_version, 11);
    assert_eq!(v5_engine.categories().expect("v5 cats").len(), 1);
    assert_eq!(
        v5_engine.annotations("doc-v5".to_string()).unwrap().len(),
        1
    );

    let assertions = v5_engine
        .relationship_assertions(
            "c:seismic waves".to_string(),
            "c:basalt strata".to_string(),
            None,
        )
        .expect("v5 migrated assertions");
    assert_eq!(assertions.len(), 1);
    assert_eq!(assertions[0].provenance, "deterministic");
    assert!((assertions[0].confidence - 1.0).abs() < 1e-9);
    assert_eq!(assertions[0].claim_summary, "");
    assert_eq!(assertions[0].processing_version, 2);
    assert_eq!(assertions[0].evidence.len(), 1);
    assert_eq!(assertions[0].evidence[0].excerpt_quote, "");
    assert_eq!(assertions[0].evidence[0].page_number, 4);
    assert_eq!(assertions[0].evidence[0].section_title, "Crustal Waves");

    let sub = v5_engine
        .graph_neighborhood(
            "c:seismic waves".to_string(),
            1,
            vec![],
            Some("deterministic".to_string()),
            10,
        )
        .expect("v5 migrated neighborhood");
    assert_eq!(sub.nodes.len(), 2);
    assert_eq!(sub.edges.len(), 1);
}

#[test]
fn f1_t1_04_fts5_search_ranks_multi_term_and_scopes_by_doc() {
    let temp = TempDir::new("f1_t1_04");
    let engine = Engine::open(temp.db_path("fts.sqlite")).expect("open");

    let f1 = temp.write_file(
        "raft.txt",
        "Raft consensus protocol elects leaders.\n\n\
         Raft consensus protocol replicates logs using quorum heartbeat packets.",
    );
    let f2 = temp.write_file(
        "turbine.txt",
        "Hydroelectric governors regulate turbine blade pitch using hydraulic packets.",
    );

    engine
        .register_document(
            "doc-raft".to_string(),
            "Consensus".to_string(),
            f1,
            "text/plain".to_string(),
        )
        .unwrap();
    engine
        .register_document(
            "doc-turbine".to_string(),
            "Turbines".to_string(),
            f2,
            "text/plain".to_string(),
        )
        .unwrap();
    assert_eq!(ingest_all(&engine, "doc-raft", 16).state, "ready");
    assert_eq!(ingest_all(&engine, "doc-turbine", 16).state, "ready");

    let global_hits = engine
        .search("Raft quorum heartbeat".to_string(), None, 10)
        .expect("global search");
    assert!(!global_hits.is_empty());
    assert!(global_hits[0].text.contains("quorum heartbeat"));

    let scoped_hits = engine
        .search("packets".to_string(), Some("doc-turbine".to_string()), 10)
        .expect("scoped search");
    assert_eq!(scoped_hits.len(), 1);
    assert_eq!(scoped_hits[0].document_id, "doc-turbine");
}

#[test]
fn f1_t1_05_remove_and_retry_cascade_clean_passages_fts5_and_orphans() {
    let temp = TempDir::new("f1_t1_05");
    let engine = Engine::open(temp.db_path("cascade.sqlite")).expect("open");

    let p_a = register_and_ingest_text(
        &engine,
        &temp,
        "doc-a",
        "Doc Alpha",
        "a.txt",
        "Quorum replication ledger",
    );
    let p_b = register_and_ingest_text(
        &engine,
        &temp,
        "doc-b",
        "Doc Beta",
        "b.txt",
        "Turbine alternator grid",
    );

    add_edge(
        &engine,
        "Quorum",
        "Ledger",
        "CAUSES",
        &p_a,
        "Quorum replication ledger",
        "quorum maintains ledger",
        "deterministic",
        "observed-claim",
        0.9,
    );
    add_edge(
        &engine,
        "Turbine",
        "Grid",
        "SUPPORTS",
        &p_b,
        "Turbine alternator grid",
        "turbine supports grid",
        "deterministic",
        "observed-claim",
        0.95,
    );

    assert_eq!(
        engine.search("Quorum".to_string(), None, 10).unwrap().len(),
        1
    );

    // Retry doc-a clears its passages, FTS5 entries, and orphan graph nodes while keeping doc-b.
    engine
        .retry_document("doc-a".to_string())
        .expect("retry doc-a");
    assert!(engine
        .passages("doc-a".to_string(), None)
        .unwrap()
        .is_empty());
    assert!(engine
        .search("Quorum".to_string(), None, 10)
        .unwrap()
        .is_empty());
    assert!(engine
        .concepts("quorum".to_string(), 10)
        .unwrap()
        .is_empty());
    assert_eq!(
        engine
            .relationship_assertions("c:turbine".to_string(), "c:grid".to_string(), None)
            .unwrap()
            .len(),
        1
    );

    // Re-ingest doc-a, re-add edge, then remove_document("doc-a") cascades completely.
    assert_eq!(ingest_all(&engine, "doc-a", 16).state, "ready");
    add_edge(
        &engine,
        "Quorum",
        "Ledger",
        "CAUSES",
        &p_a,
        "Quorum replication ledger",
        "quorum maintains ledger",
        "deterministic",
        "observed-claim",
        0.9,
    );
    engine
        .remove_document("doc-a".to_string())
        .expect("remove doc-a");
    assert!(engine
        .search("Quorum".to_string(), None, 10)
        .unwrap()
        .is_empty());
    assert!(engine
        .concepts("quorum".to_string(), 10)
        .unwrap()
        .is_empty());
    assert_eq!(engine.documents().unwrap().len(), 1);
    assert_eq!(engine.connected_components(10).unwrap().len(), 1);
}

#[test]
fn f2_t1_01_all_eight_relationship_types_persist_and_roundtrip() {
    let temp = TempDir::new("f2_t1_01");
    let engine = Engine::open(temp.db_path("rel8.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-rel8",
        "Relationship Types",
        "rel8.txt",
        "Relay anchors signal",
    );

    let all_types = [
        "CO_OCCURS_WITH",
        "MENTIONS",
        "PART_OF",
        "CAUSES",
        "ASSOCIATED_WITH",
        "CONTRADICTS",
        "SUPPORTS",
        "SAME_AS",
    ];
    for (idx, rel) in all_types.iter().enumerate() {
        let tgt = format!("Target{idx}");
        let saved = add_edge(
            &engine,
            "Relay",
            &tgt,
            rel,
            &p_id,
            "Relay anchors signal",
            &format!("claim-{idx}"),
            "model",
            "inferred-local",
            0.85,
        );
        assert_eq!(saved.relationship_type, *rel);
    }

    let sub: GraphSubgraphRecord = engine
        .graph_neighborhood("c:relay".to_string(), 1, vec![], None, 50)
        .expect("neighborhood");
    assert_eq!(sub.edges.len(), 8);
    let found_types: BTreeSet<String> = sub
        .edges
        .iter()
        .map(|e| e.relationship_type.clone())
        .collect();
    assert_eq!(found_types.len(), 8);
    for rel in all_types {
        assert!(found_types.contains(rel), "missing {rel}");
    }
}

#[test]
fn f2_t1_02_conflicting_sources_supports_vs_contradicts_stay_unmerged() {
    let temp = TempDir::new("f2_t1_02");
    let engine = Engine::open(temp.db_path("conflict.sqlite")).expect("open");

    let p1 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-1",
        "Source One",
        "s1.txt",
        "Wind aids grid",
    );
    let p2 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-2",
        "Source Two",
        "s2.txt",
        "Wind destabilizes grid",
    );

    let a1 = add_edge(
        &engine,
        "Wind",
        "Grid",
        "SUPPORTS",
        &p1,
        "Wind aids grid",
        "Wind power supports grid frequency",
        "model",
        "inferred-local",
        0.82,
    );
    let a2 = add_edge(
        &engine,
        "Wind",
        "Grid",
        "CONTRADICTS",
        &p2,
        "Wind destabilizes grid",
        "Unbuffered wind induces frequency drift",
        "model",
        "inferred-openrouter",
        0.74,
    );
    assert_ne!(a1.id, a2.id);

    let sub = engine
        .graph_neighborhood("c:wind".to_string(), 1, vec![], None, 20)
        .expect("neighborhood");
    assert_eq!(sub.edges.len(), 2);
    assert!(sub.edges.iter().all(|e| e.has_conflict));
    assert!(sub.edges.iter().all(|e| e.assertion_count == 1));
}

#[test]
fn f2_t1_03_same_relationship_across_two_docs_preserves_separate_assertions() {
    let temp = TempDir::new("f2_t1_03");
    let engine = Engine::open(temp.db_path("editions.sqlite")).expect("open");

    let p1 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-ed1",
        "Edition One",
        "e1.txt",
        "Flux drives drift",
    );
    let p2 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-ed2",
        "Edition Two",
        "e2.txt",
        "Flux drives drift",
    );

    let a1 = add_edge(
        &engine,
        "Flux",
        "Drift",
        "CAUSES",
        &p1,
        "Flux drives drift",
        "Flux induces thermal drift",
        "deterministic",
        "observed-claim",
        0.9,
    );
    let a2 = add_edge(
        &engine,
        "Flux",
        "Drift",
        "CAUSES",
        &p2,
        "Flux drives drift",
        "Flux induces thermal drift",
        "deterministic",
        "observed-claim",
        0.92,
    );
    assert_ne!(a1.id, a2.id);
    assert_ne!(a1.edition_id, a2.edition_id);

    let assertions = engine
        .relationship_assertions(
            "c:flux".to_string(),
            "c:drift".to_string(),
            Some("CAUSES".to_string()),
        )
        .expect("relationship_assertions");
    assert_eq!(assertions.len(), 2);

    let sub = engine
        .graph_neighborhood("c:flux".to_string(), 1, vec![], None, 10)
        .expect("neighborhood");
    assert_eq!(sub.edges.len(), 1);
    assert_eq!(sub.edges[0].assertion_count, 2);
    assert_eq!(sub.edges[0].evidence_count, 2);
    // Identical claim_summary with no contradiction leaves has_conflict = false.
    assert!(!sub.edges[0].has_conflict);
}

#[test]
fn f2_t1_04_evidence_record_populates_metadata_and_utf8_offsets() {
    let temp = TempDir::new("f2_t1_04");
    let engine = Engine::open(temp.db_path("evidence.sqlite")).expect("open");

    let html_path = temp.write_file(
        "telemetry.html",
        "<html><head><title>Orbital Telemetry</title></head>\
         <body><p>Café—telemetry</p></body></html>",
    );
    engine
        .register_document(
            "doc-html".to_string(),
            "HTML Telemetry".to_string(),
            html_path,
            "text/html".to_string(),
        )
        .unwrap();
    assert_eq!(ingest_all(&engine, "doc-html", 16).state, "ready");
    let passages = engine.passages("doc-html".to_string(), None).unwrap();
    let p_id = passages[0].id.clone();

    let saved = add_edge(
        &engine,
        "Telemetry",
        "Orbit",
        "SUPPORTS",
        &p_id,
        "Café—telemetry",
        "UTF-8 telemetry quote",
        "model",
        "inferred-local",
        0.88,
    );
    assert_eq!(saved.evidence.len(), 1);
    let ev: &EvidenceRecord = &saved.evidence[0];
    assert!(ev.id > 0);
    assert_eq!(ev.assertion_id, saved.id);
    assert_eq!(ev.document_id, "doc-html");
    assert_eq!(ev.document_title, "HTML Telemetry");
    assert_eq!(ev.edition_id, "doc-html:initial");
    assert_eq!(ev.passage_id, p_id);
    assert_eq!(ev.page_number, 0);
    assert_eq!(ev.section_title, "Orbital Telemetry");
    assert_eq!(ev.excerpt_quote, "Café—telemetry");
    let start = ev.start_offset.expect("start_offset") as usize;
    let end = ev.end_offset.expect("end_offset") as usize;
    assert!(ev.passage_text.is_char_boundary(start));
    assert!(ev.passage_text.is_char_boundary(end));
    assert_eq!(&ev.passage_text[start..end], "Café—telemetry");
}

#[test]
fn f2_t1_05_relationship_assertions_filters_by_optional_type() {
    let temp = TempDir::new("f2_t1_05");
    let engine = Engine::open(temp.db_path("rel_filter.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-rf",
        "Rel Filter",
        "rf.txt",
        "Node links Hub",
    );

    add_edge(
        &engine,
        "Node",
        "Hub",
        "CAUSES",
        &p_id,
        "Node links Hub",
        "causal link",
        "model",
        "inferred-local",
        0.8,
    );
    add_edge(
        &engine,
        "Node",
        "Hub",
        "ASSOCIATED_WITH",
        &p_id,
        "Node links Hub",
        "symmetric association",
        "deterministic",
        "observed-claim",
        0.9,
    );

    let all = engine
        .relationship_assertions("c:node".to_string(), "c:hub".to_string(), None)
        .expect("all assertions");
    assert_eq!(all.len(), 2);

    let causes_only = engine
        .relationship_assertions(
            "c:node".to_string(),
            "c:hub".to_string(),
            Some("CAUSES".to_string()),
        )
        .expect("causes only");
    assert_eq!(causes_only.len(), 1);
    assert_eq!(causes_only[0].relationship_type, "CAUSES");

    // Reverse lookup includes symmetric ASSOCIATED_WITH, excludes directed CAUSES.
    let reverse_all = engine
        .relationship_assertions("c:hub".to_string(), "c:node".to_string(), None)
        .expect("reverse all");
    assert_eq!(reverse_all.len(), 1);
    assert_eq!(reverse_all[0].relationship_type, "ASSOCIATED_WITH");

    let reverse_causes = engine
        .relationship_assertions(
            "c:hub".to_string(),
            "c:node".to_string(),
            Some("CAUSES".to_string()),
        )
        .expect("reverse causes");
    assert!(reverse_causes.is_empty());
}

#[test]
fn f3_t1_01_projection_node_and_edge_counts_match_ingested_graph() {
    let temp = TempDir::new("f3_t1_01");
    let engine = Engine::open(temp.db_path("proj_counts.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-p1",
        "Proj Counts",
        "p1.txt",
        "Topology edge check",
    );

    add_edge(
        &engine,
        "A",
        "B",
        "CAUSES",
        &p_id,
        "Topology",
        "e1",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "B",
        "C",
        "CAUSES",
        &p_id,
        "Topology",
        "e2",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "C",
        "D",
        "CAUSES",
        &p_id,
        "Topology",
        "e3",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "A",
        "D",
        "SUPPORTS",
        &p_id,
        "Topology",
        "e4",
        "deterministic",
        "obs",
        0.9,
    );

    let ranked = engine.ranked_connections(None, 20).expect("ranked");
    assert_eq!(ranked.len(), 4);
    let comps = engine.connected_components(10).expect("components");
    assert_eq!(comps.len(), 1);
    assert_eq!(comps[0].size, 4);
    let sub = engine
        .graph_neighborhood("c:a".to_string(), 3, vec![], None, 20)
        .expect("neighborhood");
    assert_eq!(sub.nodes.len(), 4);
    assert_eq!(sub.edges.len(), 4);
}

#[test]
fn f3_t1_02_projection_invalidates_after_process_document() {
    let temp = TempDir::new("f3_t1_02");
    let engine = Engine::open(temp.db_path("inv_proc.sqlite")).expect("open");

    let f1 = temp.write_file(
        "d1.txt",
        "Distributed consensus protocols coordinate replicated state machines across asynchronous networks.",
    );
    engine
        .register_document(
            "doc-1".to_string(),
            "Doc 1".to_string(),
            f1,
            "text/plain".to_string(),
        )
        .unwrap();
    assert_eq!(ingest_all(&engine, "doc-1", 16).state, "ready");
    let before = engine.ranked_connections(None, 100).unwrap().len();
    assert!(before >= 1);

    let f2 = temp.write_file(
        "d2.txt",
        "Cryptographic merkle trees verify immutable ledger checkpoints across peer validators.",
    );
    engine
        .register_document(
            "doc-2".to_string(),
            "Doc 2".to_string(),
            f2,
            "text/plain".to_string(),
        )
        .unwrap();
    assert_eq!(ingest_all(&engine, "doc-2", 16).state, "ready");

    let after = engine.ranked_connections(None, 100).unwrap().len();
    assert!(
        after > before,
        "expected projection reload after process_document: before={before}, after={after}"
    );
}

#[test]
fn f3_t1_03_projection_invalidates_after_save_inferred_assertion() {
    let temp = TempDir::new("f3_t1_03");
    let engine = Engine::open(temp.db_path("inv_save.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-s",
        "Doc Save",
        "s.txt",
        "Wave drives current",
    );

    // Populate projection cache while empty.
    assert!(engine.connected_components(10).unwrap().is_empty());

    add_edge(
        &engine,
        "Wave",
        "Current",
        "CAUSES",
        &p_id,
        "Wave drives current",
        "wave drives current",
        "model",
        "inferred-local",
        0.9,
    );

    let comps = engine.connected_components(10).unwrap();
    assert_eq!(comps.len(), 1);
    assert_eq!(comps[0].size, 2);
}

#[test]
fn f3_t1_04_projection_invalidates_after_remove_and_retry_document() {
    let temp = TempDir::new("f3_t1_04");
    let engine = Engine::open(temp.db_path("inv_rem.sqlite")).expect("open");

    let p_a = register_and_ingest_text(
        &engine,
        &temp,
        "doc-a",
        "Doc A",
        "a.txt",
        "Alpha drives Beta",
    );
    let p_b = register_and_ingest_text(
        &engine,
        &temp,
        "doc-b",
        "Doc B",
        "b.txt",
        "Gamma drives Delta",
    );
    add_edge(
        &engine,
        "Alpha",
        "Beta",
        "CAUSES",
        &p_a,
        "Alpha drives Beta",
        "ab",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "Gamma",
        "Delta",
        "CAUSES",
        &p_b,
        "Gamma drives Delta",
        "gd",
        "deterministic",
        "obs",
        0.9,
    );

    assert_eq!(engine.connected_components(10).unwrap().len(), 2);

    engine.retry_document("doc-a".to_string()).unwrap();
    let after_retry = engine.connected_components(10).unwrap();
    assert_eq!(after_retry.len(), 1);
    assert_eq!(after_retry[0].size, 2);

    assert_eq!(ingest_all(&engine, "doc-a", 16).state, "ready");
    add_edge(
        &engine,
        "Alpha",
        "Beta",
        "CAUSES",
        &p_a,
        "Alpha drives Beta",
        "ab",
        "deterministic",
        "obs",
        0.9,
    );
    assert_eq!(engine.connected_components(10).unwrap().len(), 2);

    engine.remove_document("doc-b".to_string()).unwrap();
    let after_remove = engine.connected_components(10).unwrap();
    assert_eq!(after_remove.len(), 1);
    assert_eq!(after_remove[0].size, 2);
    assert!(after_remove[0]
        .top_concepts
        .iter()
        .any(|c| c.id == "c:alpha"));
    assert!(after_remove[0]
        .top_concepts
        .iter()
        .any(|c| c.id == "c:beta"));
    assert!(engine.concepts("gamma".to_string(), 10).unwrap().is_empty());
}

#[test]
fn f3_t1_05_projection_invalidates_via_pragma_data_version_second_handle() {
    let temp = TempDir::new("f3_t1_05");
    let db_str = temp.db_path("multi_handle.sqlite");

    let handle_a = Engine::open(db_str.clone()).expect("open handle A");
    let handle_b = Engine::open(db_str).expect("open handle B");

    // Warm handle A's cache when DB is empty.
    assert!(handle_a.connected_components(10).unwrap().is_empty());

    let p_id = register_and_ingest_text(
        &handle_b,
        &temp,
        "doc-b",
        "Handle B Doc",
        "hb.txt",
        "Rotor spins Shaft",
    );
    add_edge(
        &handle_b,
        "Rotor",
        "Shaft",
        "CAUSES",
        &p_id,
        "Rotor spins Shaft",
        "rotor spins shaft",
        "model",
        "inferred-local",
        0.95,
    );

    // Handle A must detect PRAGMA data_version change and see the new graph.
    let comps = handle_a.connected_components(10).unwrap();
    assert_eq!(comps.len(), 1);
    assert_eq!(comps[0].size, 2);
    let path = handle_a
        .shortest_path("c:rotor".to_string(), "c:shaft".to_string(), vec![])
        .unwrap();
    assert!(path.found);
}

#[test]
fn f4_t1_01_depth_1_returns_immediate_incoming_and_outgoing_neighbors() {
    let temp = TempDir::new("f4_t1_01");
    let engine = Engine::open(temp.db_path("f4_d1.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-d1",
        "Depth 1",
        "d1.txt",
        "Chain graph edges",
    );

    add_edge(
        &engine,
        "Source",
        "Center",
        "CAUSES",
        &p_id,
        "Chain",
        "in",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "Center",
        "Target",
        "SUPPORTS",
        &p_id,
        "Chain",
        "out",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "Target",
        "Outer",
        "CAUSES",
        &p_id,
        "Chain",
        "hop2",
        "deterministic",
        "obs",
        0.9,
    );

    let sub = engine
        .graph_neighborhood("c:center".to_string(), 1, vec![], None, 20)
        .expect("depth 1");
    assert_eq!(sub.center_concept_id, "c:center");
    assert_eq!(sub.nodes[0].concept.id, "c:center");
    let ids: BTreeSet<String> = sub.nodes.iter().map(|n| n.concept.id.clone()).collect();
    assert_eq!(ids.len(), 3);
    assert!(ids.contains("c:source"));
    assert!(ids.contains("c:center"));
    assert!(ids.contains("c:target"));
    assert!(!ids.contains("c:outer"));
    assert_eq!(sub.edges.len(), 2);
}

#[test]
fn f4_t1_02_depth_2_returns_transitive_two_hop_neighborhood() {
    let temp = TempDir::new("f4_t1_02");
    let engine = Engine::open(temp.db_path("f4_d2.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-d2",
        "Depth 2",
        "d2.txt",
        "Four hop line",
    );

    add_edge(
        &engine,
        "N0",
        "N1",
        "CAUSES",
        &p_id,
        "Four",
        "e01",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "N1",
        "N2",
        "CAUSES",
        &p_id,
        "Four",
        "e12",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "N2",
        "N3",
        "CAUSES",
        &p_id,
        "Four",
        "e23",
        "deterministic",
        "obs",
        0.9,
    );

    let sub = engine
        .graph_neighborhood("c:n0".to_string(), 2, vec![], None, 20)
        .expect("depth 2");
    let ids: BTreeSet<String> = sub.nodes.iter().map(|n| n.concept.id.clone()).collect();
    assert_eq!(ids.len(), 3);
    assert!(ids.contains("c:n0"));
    assert!(ids.contains("c:n1"));
    assert!(ids.contains("c:n2"));
    assert!(!ids.contains("c:n3"));
    assert_eq!(sub.edges.len(), 2);
}

#[test]
fn f4_t1_03_relationship_types_whitelist_filters_edges_and_nodes() {
    let temp = TempDir::new("f4_t1_03");
    let engine = Engine::open(temp.db_path("f4_types.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-ft",
        "Type Filter",
        "ft.txt",
        "Hub typed links",
    );

    add_edge(
        &engine,
        "Hub",
        "CauseChild",
        "CAUSES",
        &p_id,
        "Hub",
        "c1",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "Hub",
        "PartChild",
        "PART_OF",
        &p_id,
        "Hub",
        "p1",
        "deterministic",
        "obs",
        0.9,
    );

    let sub = engine
        .graph_neighborhood("c:hub".to_string(), 1, vec!["CAUSES".to_string()], None, 20)
        .expect("filtered neighborhood");
    assert_eq!(sub.nodes.len(), 2);
    assert!(sub.nodes.iter().any(|n| n.concept.id == "c:causechild"));
    assert!(!sub.nodes.iter().any(|n| n.concept.id == "c:partchild"));
    assert_eq!(sub.edges.len(), 1);
    assert_eq!(sub.edges[0].relationship_type, "CAUSES");
}

#[test]
fn f4_t1_04_provenance_filter_isolates_deterministic_vs_model_vs_none() {
    let temp = TempDir::new("f4_t1_04");
    let engine = Engine::open(temp.db_path("f4_prov.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-fp",
        "Prov Filter",
        "fp.txt",
        "Core edge split",
    );

    add_edge(
        &engine,
        "Core",
        "DetNode",
        "CO_OCCURS_WITH",
        &p_id,
        "Core",
        "det",
        "deterministic",
        "observed-co-occurrence",
        1.0,
    );
    add_edge(
        &engine,
        "Core",
        "ModelNode",
        "SUPPORTS",
        &p_id,
        "Core",
        "mod",
        "model",
        "inferred-local",
        0.8,
    );

    let det = engine
        .graph_neighborhood(
            "c:core".to_string(),
            1,
            vec![],
            Some("deterministic".to_string()),
            20,
        )
        .unwrap();
    assert_eq!(det.nodes.len(), 2);
    assert!(det.nodes.iter().any(|n| n.concept.id == "c:detnode"));
    assert_eq!(det.edges.len(), 1);
    assert_eq!(det.edges[0].provenances, vec!["deterministic".to_string()]);

    let model = engine
        .graph_neighborhood(
            "c:core".to_string(),
            1,
            vec![],
            Some("model".to_string()),
            20,
        )
        .unwrap();
    assert_eq!(model.nodes.len(), 2);
    assert!(model.nodes.iter().any(|n| n.concept.id == "c:modelnode"));
    assert_eq!(model.edges.len(), 1);
    assert_eq!(model.edges[0].provenances, vec!["model".to_string()]);

    let all = engine
        .graph_neighborhood("c:core".to_string(), 1, vec![], None, 20)
        .unwrap();
    assert_eq!(all.nodes.len(), 3);
    assert_eq!(all.edges.len(), 2);
}

#[test]
fn f4_t1_05_limit_truncation_sets_truncated_true() {
    let temp = TempDir::new("f4_t1_05");
    let engine = Engine::open(temp.db_path("f4_trunc.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-tr",
        "Truncate",
        "tr.txt",
        "Star hub spokes",
    );

    for i in 0..5 {
        add_edge(
            &engine,
            "StarHub",
            &format!("Spoke{i}"),
            "ASSOCIATED_WITH",
            &p_id,
            "Star hub spokes",
            "spoke",
            "deterministic",
            "obs",
            0.9,
        );
    }

    let sub = engine
        .graph_neighborhood("c:starhub".to_string(), 1, vec![], None, 3)
        .expect("bounded neighborhood");
    assert!(sub.truncated);
    assert_eq!(sub.nodes.len(), 3);

    let full = engine
        .graph_neighborhood("c:starhub".to_string(), 1, vec![], None, 10)
        .expect("unbounded neighborhood");
    assert!(!full.truncated);
    assert_eq!(full.nodes.len(), 6);
}

#[test]
fn f5_t1_01_direct_one_hop_shortest_path() {
    let temp = TempDir::new("f5_t1_01");
    let engine = Engine::open(temp.db_path("f5_1hop.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-51",
        "One Hop",
        "51.txt",
        "Valve controls flow",
    );

    add_edge(
        &engine,
        "Valve",
        "Flow",
        "CAUSES",
        &p_id,
        "Valve controls flow",
        "v->f",
        "model",
        "inferred-local",
        0.9,
    );

    let path: GraphPathRecord = engine
        .shortest_path("c:valve".to_string(), "c:flow".to_string(), vec![])
        .expect("shortest_path");
    assert!(path.found);
    assert_eq!(path.concepts.len(), 2);
    assert_eq!(path.concepts[0].id, "c:valve");
    assert_eq!(path.concepts[1].id, "c:flow");
    assert_eq!(path.edges.len(), 1);
    assert!(path.total_weight > 0.0);
}

#[test]
fn f5_t1_02_multi_hop_chain_and_asymmetric_direction_respected() {
    let temp = TempDir::new("f5_t1_02");
    let engine = Engine::open(temp.db_path("f5_dir.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-52",
        "Directed",
        "52.txt",
        "Directed chain links",
    );

    // Forward chain: A -> B -> C, plus collider D -> B.
    add_edge(
        &engine,
        "A",
        "B",
        "CAUSES",
        &p_id,
        "Directed",
        "ab",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "B",
        "C",
        "PART_OF",
        &p_id,
        "Directed",
        "bc",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "D",
        "B",
        "SUPPORTS",
        &p_id,
        "Directed",
        "db",
        "model",
        "inferred-local",
        0.9,
    );

    let forward = engine
        .shortest_path("c:a".to_string(), "c:c".to_string(), vec![])
        .unwrap();
    assert!(forward.found);
    assert_eq!(forward.concepts.len(), 3);
    assert_eq!(forward.concepts[1].id, "c:b");

    // Asymmetric reverse C -> A must not be found.
    let reverse = engine
        .shortest_path("c:c".to_string(), "c:a".to_string(), vec![])
        .unwrap();
    assert!(!reverse.found);

    // Collider A -> D through B must not be traversable against D -> B direction.
    let collider = engine
        .shortest_path("c:a".to_string(), "c:d".to_string(), vec![])
        .unwrap();
    assert!(!collider.found);
}

#[test]
fn f5_t1_03_weighted_path_prefers_higher_confidence_evidence_route() {
    let temp = TempDir::new("f5_t1_03");
    let engine = Engine::open(temp.db_path("f5_weight.sqlite")).expect("open");
    let p1 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-w1",
        "W1",
        "w1.txt",
        "Diamond path route",
    );
    let p2 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-w2",
        "W2",
        "w2.txt",
        "Diamond path route",
    );

    // Low-confidence / single-evidence route: Start -> WeakRelay -> End
    add_edge(
        &engine,
        "Start",
        "WeakRelay",
        "CAUSES",
        &p1,
        "Diamond",
        "w1",
        "model",
        "inferred-local",
        0.05,
    );
    add_edge(
        &engine,
        "WeakRelay",
        "End",
        "CAUSES",
        &p1,
        "Diamond",
        "w2",
        "model",
        "inferred-local",
        0.05,
    );

    // High-confidence / multi-evidence route: Start -> StrongRelay -> End
    add_edge(
        &engine,
        "Start",
        "StrongRelay",
        "CAUSES",
        &p1,
        "Diamond",
        "s1a",
        "model",
        "inferred-local",
        1.0,
    );
    add_edge(
        &engine,
        "Start",
        "StrongRelay",
        "CAUSES",
        &p2,
        "Diamond",
        "s1b",
        "model",
        "inferred-local",
        1.0,
    );
    add_edge(
        &engine,
        "StrongRelay",
        "End",
        "CAUSES",
        &p1,
        "Diamond",
        "s2a",
        "model",
        "inferred-local",
        1.0,
    );
    add_edge(
        &engine,
        "StrongRelay",
        "End",
        "CAUSES",
        &p2,
        "Diamond",
        "s2b",
        "model",
        "inferred-local",
        1.0,
    );

    let path = engine
        .shortest_path("c:start".to_string(), "c:end".to_string(), vec![])
        .expect("weighted shortest_path");
    assert!(path.found);
    assert_eq!(path.concepts.len(), 3);
    assert_eq!(path.concepts[1].id, "c:strongrelay");
}

#[test]
fn f5_t1_04_relationship_types_filter_constrains_path_traversal() {
    let temp = TempDir::new("f5_t1_04");
    let engine = Engine::open(temp.db_path("f5_filter.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-54",
        "Path Filter",
        "54.txt",
        "Dual route",
    );

    // Direct CO_OCCURS_WITH shortcut vs 2-hop CAUSES path.
    add_edge(
        &engine,
        "Origin",
        "Dest",
        "CO_OCCURS_WITH",
        &p_id,
        "Dual",
        "direct",
        "deterministic",
        "obs",
        1.0,
    );
    add_edge(
        &engine,
        "Origin",
        "Mid",
        "CAUSES",
        &p_id,
        "Dual",
        "c1",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "Mid",
        "Dest",
        "CAUSES",
        &p_id,
        "Dual",
        "c2",
        "model",
        "inferred-local",
        0.9,
    );

    let causes_path = engine
        .shortest_path(
            "c:origin".to_string(),
            "c:dest".to_string(),
            vec!["CAUSES".to_string()],
        )
        .unwrap();
    assert!(causes_path.found);
    assert_eq!(causes_path.concepts.len(), 3);
    assert_eq!(causes_path.concepts[1].id, "c:mid");

    let cooc_path = engine
        .shortest_path(
            "c:origin".to_string(),
            "c:dest".to_string(),
            vec!["CO_OCCURS_WITH".to_string()],
        )
        .unwrap();
    assert!(cooc_path.found);
    assert_eq!(cooc_path.concepts.len(), 2);
}

#[test]
fn f5_t1_05_symmetric_reversals_and_total_weight_consistency() {
    let temp = TempDir::new("f5_t1_05");
    let engine = Engine::open(temp.db_path("f5_sym.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-55",
        "Symmetric",
        "55.txt",
        "Symmetric hops",
    );

    add_edge(
        &engine,
        "S0",
        "S1",
        "CO_OCCURS_WITH",
        &p_id,
        "Symmetric",
        "e1",
        "deterministic",
        "obs",
        0.8,
    );
    add_edge(
        &engine,
        "S1",
        "S2",
        "SAME_AS",
        &p_id,
        "Symmetric",
        "e2",
        "deterministic",
        "obs",
        0.8,
    );
    add_edge(
        &engine,
        "S2",
        "S3",
        "ASSOCIATED_WITH",
        &p_id,
        "Symmetric",
        "e3",
        "deterministic",
        "obs",
        0.8,
    );
    add_edge(
        &engine,
        "S3",
        "S4",
        "CONTRADICTS",
        &p_id,
        "Symmetric",
        "e4",
        "model",
        "inferred-local",
        0.8,
    );

    let rev = engine
        .shortest_path("c:s4".to_string(), "c:s0".to_string(), vec![])
        .expect("reverse symmetric path");
    assert!(rev.found);
    assert_eq!(rev.concepts.len(), 5);
    assert_eq!(rev.edges.len() + 1, rev.concepts.len());
    assert!(rev.total_weight.is_finite() && rev.total_weight > 0.0);
}

#[test]
fn f6_t1_01_single_connected_cluster_returns_one_component() {
    let temp = TempDir::new("f6_t1_01");
    let engine = Engine::open(temp.db_path("f6_single.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-61",
        "Single Cluster",
        "61.txt",
        "Cluster nodes",
    );

    add_edge(
        &engine,
        "N1",
        "N2",
        "CO_OCCURS_WITH",
        &p_id,
        "Cluster",
        "e1",
        "deterministic",
        "obs",
        1.0,
    );
    add_edge(
        &engine,
        "N2",
        "N3",
        "CAUSES",
        &p_id,
        "Cluster",
        "e2",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "N3",
        "N4",
        "SUPPORTS",
        &p_id,
        "Cluster",
        "e3",
        "model",
        "inferred-local",
        0.9,
    );

    let comps: Vec<ConnectedComponentRecord> = engine.connected_components(10).unwrap();
    assert_eq!(comps.len(), 1);
    assert_eq!(comps[0].component_id, 0);
    assert_eq!(comps[0].size, 4);
    assert_eq!(comps[0].top_concepts.len(), 4);
}

#[test]
fn f6_t1_02_multiple_disjoint_clusters_return_ordered_components() {
    let temp = TempDir::new("f6_t1_02");
    let engine = Engine::open(temp.db_path("f6_multi.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-62",
        "Disjoint",
        "62.txt",
        "Disjoint clusters",
    );

    // Cluster 1: size 2
    add_edge(
        &engine,
        "SmallA",
        "SmallB",
        "CO_OCCURS_WITH",
        &p_id,
        "Disjoint",
        "s",
        "deterministic",
        "obs",
        1.0,
    );
    // Cluster 2: size 4
    add_edge(
        &engine,
        "BigA",
        "BigB",
        "CO_OCCURS_WITH",
        &p_id,
        "Disjoint",
        "b1",
        "deterministic",
        "obs",
        1.0,
    );
    add_edge(
        &engine,
        "BigB",
        "BigC",
        "CO_OCCURS_WITH",
        &p_id,
        "Disjoint",
        "b2",
        "deterministic",
        "obs",
        1.0,
    );
    add_edge(
        &engine,
        "BigC",
        "BigD",
        "CO_OCCURS_WITH",
        &p_id,
        "Disjoint",
        "b3",
        "deterministic",
        "obs",
        1.0,
    );

    let comps = engine.connected_components(10).unwrap();
    assert_eq!(comps.len(), 2);
    assert_eq!(comps[0].size, 4);
    assert_eq!(comps[1].size, 2);
    assert_eq!(comps[0].component_id, 0);
    assert_eq!(comps[1].component_id, 1);
}

#[test]
fn f6_t1_03_top_concepts_populated_and_capped_at_five() {
    let temp = TempDir::new("f6_t1_03");
    let engine = Engine::open(temp.db_path("f6_cap5.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-63",
        "Cap Five",
        "63.txt",
        "Eight node star",
    );

    for i in 1..=7 {
        add_edge(
            &engine,
            "Anchor",
            &format!("Leaf{i}"),
            "CO_OCCURS_WITH",
            &p_id,
            "Eight node star",
            "link",
            "deterministic",
            "obs",
            1.0,
        );
    }

    let comps = engine.connected_components(10).unwrap();
    assert_eq!(comps.len(), 1);
    assert_eq!(comps[0].size, 8);
    assert_eq!(comps[0].top_concepts.len(), 5);
    assert_eq!(comps[0].top_concepts[0].id, "c:anchor");
}

#[test]
fn f6_t1_04_limit_caps_returned_component_count() {
    let temp = TempDir::new("f6_t1_04");
    let engine = Engine::open(temp.db_path("f6_limit.sqlite")).expect("open");
    let p_id = register_and_ingest_text(&engine, &temp, "doc-64", "Limit", "64.txt", "Four pairs");

    for i in 0..4 {
        add_edge(
            &engine,
            &format!("Left{i}"),
            &format!("Right{i}"),
            "SAME_AS",
            &p_id,
            "Four pairs",
            "pair",
            "deterministic",
            "obs",
            1.0,
        );
    }

    assert_eq!(engine.connected_components(10).unwrap().len(), 4);
    assert_eq!(engine.connected_components(2).unwrap().len(), 2);
}

#[test]
fn f6_t1_05_deleting_bridge_document_splits_component_into_two() {
    let temp = TempDir::new("f6_t1_05");
    let engine = Engine::open(temp.db_path("f6_bridge.sqlite")).expect("open");

    let p_left = register_and_ingest_text(
        &engine,
        &temp,
        "doc-left",
        "Left",
        "left.txt",
        "L1 links L2",
    );
    let p_right = register_and_ingest_text(
        &engine,
        &temp,
        "doc-right",
        "Right",
        "right.txt",
        "R1 links R2",
    );
    let p_bridge = register_and_ingest_text(
        &engine,
        &temp,
        "doc-bridge",
        "Bridge",
        "bridge.txt",
        "L2 bridges R1",
    );

    add_edge(
        &engine,
        "L1",
        "L2",
        "CO_OCCURS_WITH",
        &p_left,
        "L1 links L2",
        "l",
        "deterministic",
        "obs",
        1.0,
    );
    add_edge(
        &engine,
        "R1",
        "R2",
        "CO_OCCURS_WITH",
        &p_right,
        "R1 links R2",
        "r",
        "deterministic",
        "obs",
        1.0,
    );
    add_edge(
        &engine,
        "L2",
        "R1",
        "ASSOCIATED_WITH",
        &p_bridge,
        "L2 bridges R1",
        "b",
        "deterministic",
        "obs",
        1.0,
    );

    let before = engine.connected_components(10).unwrap();
    assert_eq!(before.len(), 1);
    assert_eq!(before[0].size, 4);

    engine.remove_document("doc-bridge".to_string()).unwrap();

    let after = engine.connected_components(10).unwrap();
    assert_eq!(after.len(), 2);
    assert_eq!(after[0].size, 2);
    assert_eq!(after[1].size, 2);
}

#[test]
fn f7_t1_01_global_ranking_ranks_hub_concepts_higher() {
    let temp = TempDir::new("f7_t1_01");
    let engine = Engine::open(temp.db_path("f7_hub.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-71",
        "Hub Rank",
        "71.txt",
        "Hub spoke topology",
    );

    for i in 0..5 {
        add_edge(
            &engine,
            "CentralHub",
            &format!("Spoke{i}"),
            "ASSOCIATED_WITH",
            &p_id,
            "Hub spoke topology",
            "spoke",
            "deterministic",
            "obs",
            0.9,
        );
    }

    let ranked: Vec<RankedConceptRecord> = engine.ranked_connections(None, 10).unwrap();
    assert_eq!(ranked.len(), 6);
    assert_eq!(ranked[0].concept.id, "c:centralhub");
    assert_eq!(ranked[0].degree, 5);
    assert!(ranked[0].score > ranked[1].score);
}

#[test]
fn f7_t1_02_local_ranking_ranks_neighbors_of_target_concept() {
    let temp = TempDir::new("f7_t1_02");
    let engine = Engine::open(temp.db_path("f7_local.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-72",
        "Local Rank",
        "72.txt",
        "Local graph test",
    );

    add_edge(
        &engine,
        "Center",
        "NeighborA",
        "CAUSES",
        &p_id,
        "Local",
        "a",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "NeighborB",
        "Center",
        "SUPPORTS",
        &p_id,
        "Local",
        "b",
        "model",
        "inferred-local",
        0.7,
    );
    add_edge(
        &engine,
        "NeighborA",
        "Remote",
        "CAUSES",
        &p_id,
        "Local",
        "r",
        "model",
        "inferred-local",
        0.9,
    );

    let local = engine
        .ranked_connections(Some("c:center".to_string()), 10)
        .unwrap();
    let ids: BTreeSet<String> = local.iter().map(|r| r.concept.id.clone()).collect();
    assert_eq!(ids.len(), 2);
    assert!(ids.contains("c:neighbora"));
    assert!(ids.contains("c:neighborb"));
    assert!(!ids.contains("c:center"));
    assert!(!ids.contains("c:remote"));
}

#[test]
fn f7_t1_03_score_degree_assertion_and_evidence_counts_accurate() {
    let temp = TempDir::new("f7_t1_03");
    let engine = Engine::open(temp.db_path("f7_counts.sqlite")).expect("open");
    let p1 = register_and_ingest_text(&engine, &temp, "doc-73a", "A", "73a.txt", "Count accuracy");
    let p2 = register_and_ingest_text(&engine, &temp, "doc-73b", "B", "73b.txt", "Count accuracy");

    add_edge(
        &engine,
        "Primary",
        "Secondary",
        "CAUSES",
        &p1,
        "Count",
        "c1",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "Primary",
        "Secondary",
        "CAUSES",
        &p2,
        "Count",
        "c2",
        "model",
        "inferred-local",
        0.8,
    );
    add_edge(
        &engine,
        "Primary",
        "Tertiary",
        "SUPPORTS",
        &p1,
        "Count",
        "c3",
        "deterministic",
        "obs",
        1.0,
    );

    let global = engine.ranked_connections(None, 10).unwrap();
    let primary = global
        .iter()
        .find(|r| r.concept.id == "c:primary")
        .expect("primary ranked");
    assert!(primary.score.is_finite() && primary.score > 0.0);
    assert_eq!(primary.degree, 2);
    assert_eq!(primary.assertion_count, 3);
    assert_eq!(primary.evidence_count, 3);

    let local = engine
        .ranked_connections(Some("c:primary".to_string()), 10)
        .unwrap();
    let secondary = local
        .iter()
        .find(|r| r.concept.id == "c:secondary")
        .expect("secondary local");
    assert_eq!(secondary.assertion_count, 2);
    assert_eq!(secondary.evidence_count, 2);
    assert!(secondary.score.is_finite() && secondary.score > 0.0);
}

#[test]
fn f7_t1_04_limit_caps_ranked_connections() {
    let temp = TempDir::new("f7_t1_04");
    let engine = Engine::open(temp.db_path("f7_limit.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-74",
        "Limit Rank",
        "74.txt",
        "Many nodes",
    );

    for i in 0..6 {
        add_edge(
            &engine,
            "Root",
            &format!("Branch{i}"),
            "CO_OCCURS_WITH",
            &p_id,
            "Many nodes",
            "b",
            "deterministic",
            "obs",
            1.0,
        );
    }

    assert_eq!(engine.ranked_connections(None, 3).unwrap().len(), 3);
    assert_eq!(
        engine
            .ranked_connections(Some("c:root".to_string()), 2)
            .unwrap()
            .len(),
        2
    );
}

#[test]
fn f7_t1_05_adding_new_evidence_elevates_concept_rank() {
    let temp = TempDir::new("f7_t1_05");
    let engine = Engine::open(temp.db_path("f7_boost.sqlite")).expect("open");
    let p1 = register_and_ingest_text(&engine, &temp, "doc-75a", "D1", "75a.txt", "Evidence boost");
    let p2 = register_and_ingest_text(&engine, &temp, "doc-75b", "D2", "75b.txt", "Evidence boost");
    let p3 = register_and_ingest_text(&engine, &temp, "doc-75c", "D3", "75c.txt", "Evidence boost");

    add_edge(
        &engine,
        "Hub",
        "AlphaLeaf",
        "ASSOCIATED_WITH",
        &p1,
        "Evidence",
        "a1",
        "deterministic",
        "obs",
        0.5,
    );
    add_edge(
        &engine,
        "Hub",
        "BetaLeaf",
        "ASSOCIATED_WITH",
        &p1,
        "Evidence",
        "b1",
        "deterministic",
        "obs",
        0.5,
    );

    let before_local = engine
        .ranked_connections(Some("c:hub".to_string()), 10)
        .unwrap();
    // Tie-break puts c:alphaleaf before c:betaleaf initially.
    assert_eq!(before_local[0].concept.id, "c:alphaleaf");
    let beta_before_score = before_local[1].score;

    add_edge(
        &engine,
        "Hub",
        "BetaLeaf",
        "ASSOCIATED_WITH",
        &p2,
        "Evidence",
        "b2",
        "model",
        "inferred-local",
        1.0,
    );
    add_edge(
        &engine,
        "Hub",
        "BetaLeaf",
        "ASSOCIATED_WITH",
        &p3,
        "Evidence",
        "b3",
        "model",
        "inferred-local",
        1.0,
    );
    add_edge(
        &engine,
        "Hub",
        "BetaLeaf",
        "SUPPORTS",
        &p2,
        "Evidence",
        "b4",
        "model",
        "inferred-local",
        1.0,
    );

    let after_local = engine
        .ranked_connections(Some("c:hub".to_string()), 10)
        .unwrap();
    assert_eq!(after_local[0].concept.id, "c:betaleaf");
    assert!(after_local[0].score > beta_before_score);
}

#[test]
fn f8_t1_01_graph_neighborhood_returns_populated_subgraph_record() {
    let temp = TempDir::new("f8_t1_01");
    let engine = Engine::open(temp.db_path("f8_sub.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-81",
        "Subgraph API",
        "81.txt",
        "Node A B",
    );

    add_edge(
        &engine,
        "NodeA",
        "NodeB",
        "MENTIONS",
        &p_id,
        "Node A B",
        "mentions",
        "deterministic",
        "observed-mention",
        0.95,
    );
    let sub = engine
        .graph_neighborhood("c:nodea".to_string(), 1, vec![], None, 10)
        .expect("graph_neighborhood");
    assert_eq!(sub.center_concept_id, "c:nodea");
    assert!(!sub.truncated);
    assert_eq!(sub.nodes.len(), 2);
    assert_eq!(sub.edges.len(), 1);
    let edge: &GraphEdgeSummaryRecord = &sub.edges[0];
    assert!(!edge.relationship_id.is_empty());
    assert_eq!(edge.assertions.len(), 1);
    assert!(!format!("{sub:?}").is_empty());
}

#[test]
fn f8_t1_02_shortest_path_returns_populated_graph_path_record() {
    let temp = TempDir::new("f8_t1_02");
    let engine = Engine::open(temp.db_path("f8_path.sqlite")).expect("open");
    let p_id =
        register_and_ingest_text(&engine, &temp, "doc-82", "Path API", "82.txt", "Path X Y Z");

    add_edge(
        &engine,
        "X",
        "Y",
        "CAUSES",
        &p_id,
        "Path X Y Z",
        "xy",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "Y",
        "Z",
        "CAUSES",
        &p_id,
        "Path X Y Z",
        "yz",
        "model",
        "inferred-local",
        0.9,
    );
    let path = engine
        .shortest_path("c:x".to_string(), "c:z".to_string(), vec![])
        .expect("shortest_path");
    assert!(path.found);
    assert_eq!(path.concepts.len(), 3);
    assert_eq!(path.edges.len(), 2);
    assert!(path.total_weight > 0.0);
    assert!(!format!("{path:?}").is_empty());
}

#[test]
fn f8_t1_03_connected_components_returns_component_records() {
    let temp = TempDir::new("f8_t1_03");
    let engine = Engine::open(temp.db_path("f8_comp.sqlite")).expect("open");
    let p_id = register_and_ingest_text(&engine, &temp, "doc-83", "Comp API", "83.txt", "Comp P Q");

    add_edge(
        &engine,
        "P",
        "Q",
        "SAME_AS",
        &p_id,
        "Comp P Q",
        "pq",
        "deterministic",
        "obs",
        1.0,
    );
    let comps = engine
        .connected_components(10)
        .expect("connected_components");
    assert_eq!(comps.len(), 1);
    assert_eq!(comps[0].component_id, 0);
    assert_eq!(comps[0].size, 2);
    assert_eq!(comps[0].top_concepts.len(), 2);
    assert!(!format!("{:?}", comps[0]).is_empty());
}

#[test]
fn f8_t1_04_ranked_connections_returns_ranked_concept_records() {
    let temp = TempDir::new("f8_t1_04");
    let engine = Engine::open(temp.db_path("f8_rank.sqlite")).expect("open");
    let p_id = register_and_ingest_text(&engine, &temp, "doc-84", "Rank API", "84.txt", "Rank U V");

    add_edge(
        &engine,
        "U",
        "V",
        "SUPPORTS",
        &p_id,
        "Rank U V",
        "uv",
        "model",
        "inferred-local",
        0.85,
    );
    let ranked = engine
        .ranked_connections(None, 10)
        .expect("ranked_connections");
    assert_eq!(ranked.len(), 2);
    assert_eq!(ranked[0].degree, 1);
    assert_eq!(ranked[0].assertion_count, 1);
    assert_eq!(ranked[0].evidence_count, 1);
    assert!(!format!("{:?}", ranked[0]).is_empty());
}

#[test]
fn f8_t1_05_assertions_save_inferred_legacy_graph_and_batch_interoperate() {
    let temp = TempDir::new("f8_t1_05");
    let engine = Engine::open(temp.db_path("f8_interop.sqlite")).expect("open");
    let doc_file = temp.write_file(
        "interop.txt",
        "Distributed consensus protocols coordinate replicated state machines across asynchronous networks.\n\n\
         Leader election maintains cluster quorum during transient network partitions.\n\n\
         Snapshot compaction bounds log growth across long-running replicas.",
    );

    engine
        .register_document(
            "doc-int".to_string(),
            "Interop Notes".to_string(),
            doc_file,
            "text/plain".to_string(),
        )
        .unwrap();

    let p1 = engine.process_document("doc-int".to_string(), 1).unwrap();
    assert_eq!(p1.state, "indexing");
    engine
        .set_ingestion_paused("doc-int".to_string(), true)
        .unwrap();
    assert_eq!(
        engine
            .process_document("doc-int".to_string(), 1)
            .unwrap()
            .state,
        "paused"
    );
    engine
        .set_ingestion_paused("doc-int".to_string(), false)
        .unwrap();
    assert_eq!(ingest_all(&engine, "doc-int", 2).state, "ready");

    let passages = engine.passages("doc-int".to_string(), None).unwrap();
    assert_eq!(passages.len(), 3);

    engine
        .save_annotation(AnnotationRecord {
            id: "ann-int".to_string(),
            document_id: "doc-int".to_string(),
            passage_id: Some(passages[0].id.clone()),
            page_index: 0,
            kind: "highlight".to_string(),
            quote: "replicated state machines".to_string(),
            note: "Core consensus mechanism".to_string(),
            color: "#FFD54F".to_string(),
            created_at: String::new(),
        })
        .unwrap();
    assert_eq!(engine.annotations("doc-int".to_string()).unwrap().len(), 1);

    let saved = add_edge(
        &engine,
        "State Machines",
        "Quorum",
        "SUPPORTS",
        &passages[0].id,
        "replicated state machines",
        "State machines preserve quorum safety",
        "model",
        "inferred-local",
        0.91,
    );
    let legacy = engine.graph(saved.source_concept_id.clone()).unwrap();
    assert!(legacy
        .iter()
        .any(|e| e.relationship_type == "SUPPORTS" && e.evidence.id == passages[0].id));
    let assertions = engine
        .relationship_assertions(
            saved.source_concept_id,
            saved.target_concept_id,
            Some("SUPPORTS".to_string()),
        )
        .unwrap();
    assert_eq!(assertions.len(), 1);
}

// ============================================================================
// TIER 2: Boundary, Corner & Error Handling (8 features x 5 = 40 tests)
// ============================================================================

#[test]
fn f1_t2_01_unsupported_user_version_99_and_corrupt_db_fail_with_storage() {
    let temp = TempDir::new("f1_t2_01");

    let future_db = temp.db_path("future_v99.sqlite");
    run_sqlite3(
        &future_db,
        "CREATE TABLE t(x INT); PRAGMA user_version = 99;",
    );
    let err_v99 = Engine::open(future_db);
    assert!(matches!(err_v99, Err(EngineError::Storage { .. })));

    let corrupt_db = temp.write_bytes("corrupt.sqlite", b"not a valid sqlite database header!");
    let err_corrupt = Engine::open(corrupt_db);
    assert!(matches!(err_corrupt, Err(EngineError::Storage { .. })));
}

#[test]
fn f1_t2_02_fts5_operator_injection_sanitized_safely() {
    let temp = TempDir::new("f1_t2_02");
    let engine = Engine::open(temp.db_path("fts_inj.sqlite")).expect("open");
    let path = temp.write_file(
        "optics.txt",
        "Chromatic dispersion separates broadband optical pulses inside fused silica prisms.",
    );
    engine
        .register_document(
            "doc-opt".to_string(),
            "Optics".to_string(),
            path,
            "text/plain".to_string(),
        )
        .unwrap();
    assert_eq!(ingest_all(&engine, "doc-opt", 16).state, "ready");

    for malicious in [
        "\"dispersion\" OR \"MATCH\" NOT \"invalid*?",
        "silica NEAR/5 prisms AND (((",
        "\"unbalanced quote * silica",
        "OR NOT AND * : ^",
    ] {
        let res = engine.search(malicious.to_string(), None, 10);
        assert!(
            res.is_ok(),
            "query '{malicious}' must not error: {:?}",
            res.err()
        );
    }
    let hits = engine
        .search(
            "What is \"dispersion\" OR silica NOT \"bogus*?".to_string(),
            None,
            10,
        )
        .unwrap();
    assert_eq!(hits.len(), 1);
}

#[test]
fn f1_t2_03_empty_whitespace_and_stopword_search_returns_empty() {
    let temp = TempDir::new("f1_t2_03");
    let engine = Engine::open(temp.db_path("fts_empty.sqlite")).expect("open");
    let path = temp.write_file(
        "acoustics.txt",
        "Acoustic resonance amplifies standing pressure waves inside cylindrical pipes.",
    );
    engine
        .register_document(
            "doc-ac".to_string(),
            "Acoustics".to_string(),
            path,
            "text/plain".to_string(),
        )
        .unwrap();
    assert_eq!(ingest_all(&engine, "doc-ac", 16).state, "ready");

    for q in ["", "   \t\n ", "the and or of in", "a b"] {
        let hits = engine.search(q.to_string(), None, 10).expect("search");
        assert!(hits.is_empty(), "expected empty hits for '{q}'");
    }
}

#[test]
fn f1_t2_04_category_empty_id_or_over_80_chars_rejected() {
    let temp = TempDir::new("f1_t2_04");
    let engine = Engine::open(temp.db_path("cat_err.sqlite")).expect("open");

    let empty_id = engine.create_category("".to_string(), "Optics".to_string());
    assert!(matches!(empty_id, Err(EngineError::Storage { .. })));

    let empty_name = engine.create_category("cat-empty".to_string(), "   ".to_string());
    assert!(matches!(empty_name, Err(EngineError::Storage { .. })));

    let over_80 = engine.create_category("cat-long".to_string(), "x".repeat(81));
    assert!(matches!(over_80, Err(EngineError::Storage { .. })));

    // Exact 80-character boundary succeeds.
    engine
        .create_category("cat-80".to_string(), "x".repeat(80))
        .expect("80-char category allowed");
}

#[test]
fn f1_t2_05_nonexistent_doc_on_position_mark_opened_remove_rejected() {
    let temp = TempDir::new("f1_t2_05");
    let engine = Engine::open(temp.db_path("missing_doc.sqlite")).expect("open");

    assert!(matches!(
        engine.save_position("missing".to_string(), 0, 0),
        Err(EngineError::Storage { .. })
    ));
    assert!(matches!(
        engine.mark_opened("missing".to_string()),
        Err(EngineError::Storage { .. })
    ));
    assert!(matches!(
        engine.remove_document("missing".to_string()),
        Err(EngineError::Storage { .. })
    ));
    assert!(matches!(
        engine.retry_document("missing".to_string()),
        Err(EngineError::Storage { .. })
    ));
    assert!(matches!(
        engine.assign_category("missing".to_string(), None),
        Err(EngineError::Storage { .. })
    ));
}

#[test]
fn f2_t2_01_invalid_and_lowercase_relationship_type_rejected_with_validation() {
    let temp = TempDir::new("f2_t2_01");
    let engine = Engine::open(temp.db_path("bad_rel.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-br",
        "Bad Rel",
        "br.txt",
        "Alpha links Beta",
    );

    for bad_rel in ["BOGUS", "causes", "co_occurs_with", ""] {
        let res = engine.save_inferred_assertion(InferredAssertionInput {
            source_concept_name: "Alpha".to_string(),
            target_concept_name: "Beta".to_string(),
            relationship_type: bad_rel.to_string(),
            passage_id: p_id.clone(),
            excerpt_quote: "Alpha links Beta".to_string(),
            claim_summary: "claim".to_string(),
            provenance: "model".to_string(),
            verification_status: "inferred-local".to_string(),
            confidence: 0.5,
        });
        assert!(
            matches!(res, Err(EngineError::Validation { .. })),
            "expected Validation error for '{bad_rel}'"
        );
    }
}

#[test]
fn f2_t2_02_confidence_nan_inf_and_out_of_range_rejected() {
    let temp = TempDir::new("f2_t2_02");
    let engine = Engine::open(temp.db_path("bad_conf.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-bc",
        "Bad Conf",
        "bc.txt",
        "Alpha links Beta",
    );

    for bad_conf in [f64::NAN, f64::INFINITY, f64::NEG_INFINITY, -0.01, 1.01] {
        let res = engine.save_inferred_assertion(InferredAssertionInput {
            source_concept_name: "Alpha".to_string(),
            target_concept_name: "Beta".to_string(),
            relationship_type: "CAUSES".to_string(),
            passage_id: p_id.clone(),
            excerpt_quote: "Alpha links Beta".to_string(),
            claim_summary: "claim".to_string(),
            provenance: "model".to_string(),
            verification_status: "inferred-local".to_string(),
            confidence: bad_conf,
        });
        assert!(
            matches!(res, Err(EngineError::Validation { .. })),
            "expected Validation error for confidence {bad_conf}"
        );
    }

    // Exact bounds 0.0 and 1.0 succeed.
    let low = add_edge(
        &engine,
        "Alpha",
        "Beta",
        "CAUSES",
        &p_id,
        "Alpha",
        "c0",
        "model",
        "inferred-local",
        0.0,
    );
    let high = add_edge(
        &engine,
        "Alpha",
        "Beta",
        "SUPPORTS",
        &p_id,
        "Beta",
        "c1",
        "model",
        "inferred-local",
        1.0,
    );
    assert!((low.confidence - 0.0).abs() < 1e-12);
    assert!((high.confidence - 1.0).abs() < 1e-12);
}

#[test]
fn f2_t2_03_deleting_contradicting_source_clears_has_conflict() {
    let temp = TempDir::new("f2_t2_03");
    let engine = Engine::open(temp.db_path("del_conflict.sqlite")).expect("open");

    let p_sup = register_and_ingest_text(
        &engine,
        &temp,
        "doc-sup",
        "Support",
        "sup.txt",
        "Alloy resists heat",
    );
    let p_con = register_and_ingest_text(
        &engine,
        &temp,
        "doc-con",
        "Contradict",
        "con.txt",
        "Alloy softens fast",
    );

    add_edge(
        &engine,
        "Alloy",
        "Heat",
        "SUPPORTS",
        &p_sup,
        "Alloy resists heat",
        "resists",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "Alloy",
        "Heat",
        "CONTRADICTS",
        &p_con,
        "Alloy softens fast",
        "softens",
        "model",
        "inferred-local",
        0.8,
    );

    let sub_before = engine
        .graph_neighborhood("c:alloy".to_string(), 1, vec![], None, 10)
        .unwrap();
    assert_eq!(sub_before.edges.len(), 2);
    assert!(sub_before.edges.iter().all(|e| e.has_conflict));

    engine.remove_document("doc-con".to_string()).unwrap();

    let sub_after = engine
        .graph_neighborhood("c:alloy".to_string(), 1, vec![], None, 10)
        .unwrap();
    assert_eq!(sub_after.edges.len(), 1);
    assert_eq!(sub_after.edges[0].relationship_type, "SUPPORTS");
    assert!(!sub_after.edges[0].has_conflict);
}

#[test]
fn f2_t2_04_duplicate_identical_inferred_assertion_is_idempotent() {
    let temp = TempDir::new("f2_t2_04");
    let engine = Engine::open(temp.db_path("idemp.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-id",
        "Idempotent",
        "id.txt",
        "Rotor drives Pump",
    );

    let first = add_edge(
        &engine,
        "Rotor",
        "Pump",
        "CAUSES",
        &p_id,
        "Rotor drives Pump",
        "drives pump",
        "model",
        "inferred-local",
        0.6,
    );
    let second = add_edge(
        &engine,
        "Rotor",
        "Pump",
        "CAUSES",
        &p_id,
        "Rotor drives Pump",
        "drives pump",
        "model",
        "inferred-local",
        0.93,
    );
    assert_eq!(first.id, second.id);
    assert!((second.confidence - 0.93).abs() < 1e-12);

    let assertions = engine
        .relationship_assertions("c:rotor".to_string(), "c:pump".to_string(), None)
        .unwrap();
    assert_eq!(assertions.len(), 1);
    assert!((assertions[0].confidence - 0.93).abs() < 1e-12);
}

#[test]
fn f2_t2_05_concept_case_whitespace_normalization_reuses_canonical_concept() {
    let temp = TempDir::new("f2_t2_05");
    let engine = Engine::open(temp.db_path("norm.sqlite")).expect("open");
    let p1 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-n1",
        "N1",
        "n1.txt",
        "Solar Wind shifts",
    );
    let p2 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-n2",
        "N2",
        "n2.txt",
        "Solar Wind drives",
    );

    let a1 = add_edge(
        &engine,
        "Solar Wind",
        "Magnetopause",
        "CAUSES",
        &p1,
        "Solar Wind",
        "c1",
        "model",
        "inferred-local",
        0.9,
    );
    let a2 = add_edge(
        &engine,
        "  solar   wind ",
        "Aurora",
        "SUPPORTS",
        &p2,
        "Solar Wind",
        "c2",
        "model",
        "inferred-local",
        0.85,
    );
    assert_eq!(a1.source_concept_id, "c:solar wind");
    assert_eq!(a2.source_concept_id, "c:solar wind");

    let matches = engine.concepts("solar wind".to_string(), 10).unwrap();
    assert_eq!(matches.len(), 1);
    assert_eq!(matches[0].id, "c:solar wind");
}

#[test]
fn f3_t2_01_empty_db_projects_empty_graph_without_panic() {
    let temp = TempDir::new("f3_t2_01");
    let engine = Engine::open(temp.db_path("empty_proj.sqlite")).expect("open");

    let sub = engine
        .graph_neighborhood("c:none".to_string(), 2, vec![], None, 10)
        .unwrap();
    assert!(sub.nodes.is_empty());
    assert!(sub.edges.is_empty());
    assert!(!sub.truncated);

    assert!(
        !engine
            .shortest_path("c:a".to_string(), "c:b".to_string(), vec![])
            .unwrap()
            .found
    );
    assert!(engine.connected_components(10).unwrap().is_empty());
    assert!(engine.ranked_connections(None, 10).unwrap().is_empty());
}

#[test]
fn f3_t2_02_isolated_concept_mentions_without_edges_project_cleanly() {
    let temp = TempDir::new("f3_t2_02");
    let iso_file = temp.write_file("iso.txt", "Magnetosphere study");
    let db_str = seed_isolated_concept_v5_db(&temp, "iso_proj.sqlite", &iso_file);
    let engine = Engine::open(db_str).expect("open migrated isolated DB");

    let comps = engine.connected_components(10).unwrap();
    assert_eq!(comps.len(), 1);
    assert_eq!(comps[0].size, 1);
    assert_eq!(comps[0].top_concepts[0].id, "c:magnetosphere");

    let ranked = engine.ranked_connections(None, 10).unwrap();
    assert_eq!(ranked.len(), 1);
    assert_eq!(ranked[0].degree, 0);
    assert_eq!(ranked[0].assertion_count, 0);
    assert!(ranked[0].score.is_finite());
}

#[test]
fn f3_t2_03_cyclic_graph_projects_and_traverses_without_infinite_loop() {
    let temp = TempDir::new("f3_t2_03");
    let engine = Engine::open(temp.db_path("cycle.sqlite")).expect("open");
    let p_id =
        register_and_ingest_text(&engine, &temp, "doc-cyc", "Cycle", "cyc.txt", "Cycle A B C");

    add_edge(
        &engine,
        "A",
        "B",
        "CAUSES",
        &p_id,
        "Cycle",
        "ab",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "B",
        "C",
        "CAUSES",
        &p_id,
        "Cycle",
        "bc",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "C",
        "A",
        "CAUSES",
        &p_id,
        "Cycle",
        "ca",
        "model",
        "inferred-local",
        0.9,
    );

    let sub = engine
        .graph_neighborhood("c:a".to_string(), 4, vec![], None, 20)
        .unwrap();
    assert_eq!(sub.nodes.len(), 3);
    assert_eq!(sub.edges.len(), 3);

    let path = engine
        .shortest_path("c:a".to_string(), "c:c".to_string(), vec![])
        .unwrap();
    assert!(path.found);
    assert_eq!(path.concepts.len(), 3);
}

#[test]
fn f3_t2_04_parallel_multi_type_edges_between_same_pair_handled_cleanly() {
    let temp = TempDir::new("f3_t2_04");
    let engine = Engine::open(temp.db_path("parallel.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-par",
        "Parallel",
        "par.txt",
        "Fuel drives Thrust",
    );

    add_edge(
        &engine,
        "Fuel",
        "Thrust",
        "CAUSES",
        &p_id,
        "Fuel drives Thrust",
        "causes",
        "model",
        "inferred-local",
        0.95,
    );
    add_edge(
        &engine,
        "Fuel",
        "Thrust",
        "CO_OCCURS_WITH",
        &p_id,
        "Fuel drives Thrust",
        "cooc",
        "deterministic",
        "obs",
        1.0,
    );

    let sub = engine
        .graph_neighborhood("c:fuel".to_string(), 1, vec![], None, 10)
        .unwrap();
    assert_eq!(sub.nodes.len(), 2);
    assert_eq!(sub.edges.len(), 2);

    let assertions = engine
        .relationship_assertions("c:fuel".to_string(), "c:thrust".to_string(), None)
        .unwrap();
    assert_eq!(assertions.len(), 2);
}

#[test]
fn f3_t2_05_repeated_identical_queries_and_reopen_stay_deterministic() {
    let temp = TempDir::new("f3_t2_05");
    let db_str = temp.db_path("det.sqlite");

    let (first_ranked, first_comps) = {
        let engine = Engine::open(db_str.clone()).expect("open");
        let p_id = register_and_ingest_text(
            &engine,
            &temp,
            "doc-det",
            "Det",
            "det.txt",
            "Deterministic graph",
        );
        add_edge(
            &engine,
            "Node1",
            "Node2",
            "CAUSES",
            &p_id,
            "Deterministic",
            "12",
            "model",
            "inferred-local",
            0.8,
        );
        add_edge(
            &engine,
            "Node2",
            "Node3",
            "SUPPORTS",
            &p_id,
            "graph",
            "23",
            "model",
            "inferred-local",
            0.9,
        );
        let r1: Vec<String> = engine
            .ranked_connections(None, 10)
            .unwrap()
            .into_iter()
            .map(|r| format!("{}:{:.6}", r.concept.id, r.score))
            .collect();
        let r2: Vec<String> = engine
            .ranked_connections(None, 10)
            .unwrap()
            .into_iter()
            .map(|r| format!("{}:{:.6}", r.concept.id, r.score))
            .collect();
        assert_eq!(r1, r2);
        let c1: Vec<(u32, u32)> = engine
            .connected_components(10)
            .unwrap()
            .into_iter()
            .map(|c| (c.component_id, c.size))
            .collect();
        (r1, c1)
    };

    let reopened = Engine::open(db_str).expect("reopen");
    let r_reopened: Vec<String> = reopened
        .ranked_connections(None, 10)
        .unwrap()
        .into_iter()
        .map(|r| format!("{}:{:.6}", r.concept.id, r.score))
        .collect();
    let c_reopened: Vec<(u32, u32)> = reopened
        .connected_components(10)
        .unwrap()
        .into_iter()
        .map(|c| (c.component_id, c.size))
        .collect();
    assert_eq!(first_ranked, r_reopened);
    assert_eq!(first_comps, c_reopened);
}

#[test]
fn f4_t2_01_unknown_concept_id_returns_empty_subgraph_without_error() {
    let temp = TempDir::new("f4_t2_01");
    let engine = Engine::open(temp.db_path("f4_unk.sqlite")).expect("open");
    let p_id = register_and_ingest_text(&engine, &temp, "doc-u", "Unknown", "u.txt", "Known A B");
    add_edge(
        &engine,
        "KnownA",
        "KnownB",
        "CAUSES",
        &p_id,
        "Known",
        "k",
        "model",
        "inferred-local",
        0.9,
    );

    let sub = engine
        .graph_neighborhood("c:nonexistent".to_string(), 2, vec![], None, 10)
        .expect("unknown concept returns Ok empty");
    assert_eq!(sub.center_concept_id, "c:nonexistent");
    assert!(sub.nodes.is_empty());
    assert!(sub.edges.is_empty());
    assert!(!sub.truncated);
}

#[test]
fn f4_t2_02_depth_zero_returns_center_only_and_depth_gt_4_clamps() {
    let temp = TempDir::new("f4_t2_02");
    let engine = Engine::open(temp.db_path("f4_d0.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-d0",
        "Depth Clamp",
        "d0.txt",
        "Six hop line",
    );

    add_edge(
        &engine,
        "H0",
        "H1",
        "CAUSES",
        &p_id,
        "Six",
        "e1",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "H1",
        "H2",
        "CAUSES",
        &p_id,
        "Six",
        "e2",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "H2",
        "H3",
        "CAUSES",
        &p_id,
        "Six",
        "e3",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "H3",
        "H4",
        "CAUSES",
        &p_id,
        "Six",
        "e4",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "H4",
        "H5",
        "CAUSES",
        &p_id,
        "Six",
        "e5",
        "model",
        "inferred-local",
        0.9,
    );

    let d0 = engine
        .graph_neighborhood("c:h0".to_string(), 0, vec![], None, 20)
        .unwrap();
    assert_eq!(d0.nodes.len(), 1);
    assert_eq!(d0.nodes[0].concept.id, "c:h0");
    assert!(d0.edges.is_empty());
    assert!(!d0.truncated);

    // depth = 99 clamps silently to 4, so H5 (5 hops away) is excluded.
    let d99 = engine
        .graph_neighborhood("c:h0".to_string(), 99, vec![], None, 20)
        .unwrap();
    let ids: BTreeSet<String> = d99.nodes.iter().map(|n| n.concept.id.clone()).collect();
    assert_eq!(ids.len(), 5);
    assert!(ids.contains("c:h4"));
    assert!(!ids.contains("c:h5"));
}

#[test]
fn f4_t2_03_limit_zero_clamps_to_one_without_crash() {
    let temp = TempDir::new("f4_t2_03");
    let engine = Engine::open(temp.db_path("f4_lim0.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-l0",
        "Limit Zero",
        "l0.txt",
        "Center Neighbor",
    );
    add_edge(
        &engine,
        "Center",
        "Neighbor",
        "CAUSES",
        &p_id,
        "Center Neighbor",
        "cn",
        "model",
        "inferred-local",
        0.9,
    );

    let sub = engine
        .graph_neighborhood("c:center".to_string(), 1, vec![], None, 0)
        .expect("limit 0 clamps to 1");
    assert_eq!(sub.nodes.len(), 1);
    assert_eq!(sub.nodes[0].concept.id, "c:center");
    assert!(sub.edges.is_empty());
    assert!(sub.truncated);
}

#[test]
fn f4_t2_04_non_matching_type_or_provenance_filter_yields_zero_edges() {
    let temp = TempDir::new("f4_t2_04");
    let engine = Engine::open(temp.db_path("f4_nomatch.sqlite")).expect("open");
    let p_id =
        register_and_ingest_text(&engine, &temp, "doc-nm", "No Match", "nm.txt", "Root Leaf");
    add_edge(
        &engine,
        "Root",
        "Leaf",
        "CAUSES",
        &p_id,
        "Root Leaf",
        "rl",
        "model",
        "inferred-local",
        0.9,
    );

    let no_type = engine
        .graph_neighborhood(
            "c:root".to_string(),
            1,
            vec!["PART_OF".to_string()],
            None,
            10,
        )
        .unwrap();
    assert_eq!(no_type.nodes.len(), 1);
    assert!(no_type.edges.is_empty());
    assert!(!no_type.truncated);

    let no_prov = engine
        .graph_neighborhood(
            "c:root".to_string(),
            1,
            vec![],
            Some("deterministic".to_string()),
            10,
        )
        .unwrap();
    assert_eq!(no_prov.nodes.len(), 1);
    assert!(no_prov.edges.is_empty());

    let bad_type = engine.graph_neighborhood(
        "c:root".to_string(),
        1,
        vec!["INVALID_TYPE".to_string()],
        None,
        10,
    );
    assert!(matches!(bad_type, Err(EngineError::Validation { .. })));
}

#[test]
fn f4_t2_05_disconnected_island_concept_yields_single_node_not_truncated() {
    let temp = TempDir::new("f4_t2_05");
    let iso_file = temp.write_file("iso4.txt", "Magnetosphere study");
    let db_str = seed_isolated_concept_v5_db(&temp, "iso_f4.sqlite", &iso_file);
    let engine = Engine::open(db_str).expect("open");

    let sub = engine
        .graph_neighborhood("c:magnetosphere".to_string(), 2, vec![], None, 10)
        .unwrap();
    assert_eq!(sub.nodes.len(), 1);
    assert_eq!(sub.nodes[0].concept.id, "c:magnetosphere");
    assert_eq!(sub.nodes[0].degree, 0);
    assert!(sub.edges.is_empty());
    assert!(!sub.truncated);
}

#[test]
fn f5_t2_01_unreachable_target_returns_found_false_empty() {
    let temp = TempDir::new("f5_t2_01");
    let engine = Engine::open(temp.db_path("f5_unreach.sqlite")).expect("open");
    let p_id =
        register_and_ingest_text(&engine, &temp, "doc-un", "Unreach", "un.txt", "Two islands");

    add_edge(
        &engine,
        "Island1A",
        "Island1B",
        "CAUSES",
        &p_id,
        "Two",
        "i1",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "Island2A",
        "Island2B",
        "CAUSES",
        &p_id,
        "islands",
        "i2",
        "model",
        "inferred-local",
        0.9,
    );

    let path = engine
        .shortest_path("c:island1a".to_string(), "c:island2b".to_string(), vec![])
        .unwrap();
    assert!(!path.found);
    assert!(path.concepts.is_empty());
    assert!(path.edges.is_empty());
    assert!((path.total_weight - 0.0).abs() < 1e-12);
}

#[test]
fn f5_t2_02_self_path_source_equals_target_returns_trivial_zero_weight_path() {
    let temp = TempDir::new("f5_t2_02");
    let engine = Engine::open(temp.db_path("f5_self.sqlite")).expect("open");
    let p_id = register_and_ingest_text(&engine, &temp, "doc-sf", "Self", "sf.txt", "Self pair");
    add_edge(
        &engine,
        "Alpha",
        "Beta",
        "CAUSES",
        &p_id,
        "Self pair",
        "ab",
        "model",
        "inferred-local",
        0.9,
    );

    let self_path = engine
        .shortest_path("c:alpha".to_string(), "c:alpha".to_string(), vec![])
        .unwrap();
    assert!(self_path.found);
    assert_eq!(self_path.concepts.len(), 1);
    assert_eq!(self_path.concepts[0].id, "c:alpha");
    assert!(self_path.edges.is_empty());
    assert!((self_path.total_weight - 0.0).abs() < 1e-12);
}

#[test]
fn f5_t2_03_cyclic_graph_shortest_path_terminates_cleanly() {
    let temp = TempDir::new("f5_t2_03");
    let engine = Engine::open(temp.db_path("f5_cyc.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-fc",
        "Cycle Path",
        "fc.txt",
        "Ring topology",
    );

    add_edge(
        &engine,
        "R1",
        "R2",
        "CAUSES",
        &p_id,
        "Ring",
        "12",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "R2",
        "R3",
        "CAUSES",
        &p_id,
        "Ring",
        "23",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "R3",
        "R1",
        "CAUSES",
        &p_id,
        "Ring",
        "31",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "R2",
        "R4",
        "SUPPORTS",
        &p_id,
        "topology",
        "24",
        "model",
        "inferred-local",
        0.9,
    );

    let path = engine
        .shortest_path("c:r1".to_string(), "c:r4".to_string(), vec![])
        .unwrap();
    assert!(path.found);
    assert_eq!(path.concepts.len(), 3);
    assert_eq!(path.concepts[2].id, "c:r4");
}

#[test]
fn f5_t2_04_unknown_source_or_target_returns_found_false() {
    let temp = TempDir::new("f5_t2_04");
    let engine = Engine::open(temp.db_path("f5_unk.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-fu",
        "Unknown Path",
        "fu.txt",
        "Known edge",
    );
    add_edge(
        &engine,
        "Known1",
        "Known2",
        "CAUSES",
        &p_id,
        "Known",
        "k",
        "model",
        "inferred-local",
        0.9,
    );

    let miss_src = engine
        .shortest_path("c:missing".to_string(), "c:known2".to_string(), vec![])
        .unwrap();
    assert!(!miss_src.found);

    let miss_tgt = engine
        .shortest_path("c:known1".to_string(), "c:missing".to_string(), vec![])
        .unwrap();
    assert!(!miss_tgt.found);

    let miss_both = engine
        .shortest_path("c:missing".to_string(), "c:missing".to_string(), vec![])
        .unwrap();
    assert!(!miss_both.found);
}

#[test]
fn f5_t2_05_empty_relationship_types_traverses_all_allowed_directions_and_invalid_type_errors() {
    let temp = TempDir::new("f5_t2_05");
    let engine = Engine::open(temp.db_path("f5_all.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-fa",
        "All Types",
        "fa.txt",
        "Mixed chain",
    );

    add_edge(
        &engine,
        "M1",
        "M2",
        "MENTIONS",
        &p_id,
        "Mixed",
        "m",
        "deterministic",
        "obs",
        0.9,
    );
    add_edge(
        &engine,
        "M2",
        "M3",
        "PART_OF",
        &p_id,
        "chain",
        "p",
        "model",
        "inferred-local",
        0.9,
    );

    let ok_path = engine
        .shortest_path("c:m1".to_string(), "c:m3".to_string(), vec![])
        .unwrap();
    assert!(ok_path.found);
    assert_eq!(ok_path.edges.len(), 2);

    let bad_filter = engine.shortest_path(
        "c:m1".to_string(),
        "c:m3".to_string(),
        vec!["NON_EXISTENT_TYPE".to_string()],
    );
    assert!(matches!(bad_filter, Err(EngineError::Validation { .. })));
}

#[test]
fn f6_t2_01_empty_graph_connected_components_returns_empty() {
    let temp = TempDir::new("f6_t2_01");
    let engine = Engine::open(temp.db_path("f6_empty.sqlite")).expect("open");
    assert!(engine.connected_components(10).unwrap().is_empty());
    assert!(engine.connected_components(0).unwrap().is_empty());
}

#[test]
fn f6_t2_02_limit_zero_clamps_to_one_safely() {
    let temp = TempDir::new("f6_t2_02");
    let engine = Engine::open(temp.db_path("f6_lim0.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-620",
        "Comp Lim0",
        "620.txt",
        "Two pairs",
    );

    add_edge(
        &engine,
        "P1A",
        "P1B",
        "SAME_AS",
        &p_id,
        "Two",
        "p1",
        "deterministic",
        "obs",
        1.0,
    );
    add_edge(
        &engine,
        "P2A",
        "P2B",
        "SAME_AS",
        &p_id,
        "pairs",
        "p2",
        "deterministic",
        "obs",
        1.0,
    );

    let clamped = engine.connected_components(0).unwrap();
    assert_eq!(clamped.len(), 1);
    assert_eq!(clamped[0].size, 2);
}

#[test]
fn f6_t2_03_isolated_single_concept_component_has_size_one() {
    let temp = TempDir::new("f6_t2_03");
    let iso_file = temp.write_file("iso6.txt", "Magnetosphere study");
    let db_str = seed_isolated_concept_v5_db(&temp, "iso_f6.sqlite", &iso_file);
    let engine = Engine::open(db_str).expect("open");

    let comps = engine.connected_components(10).unwrap();
    assert_eq!(comps.len(), 1);
    assert_eq!(comps[0].size, 1);
    assert_eq!(comps[0].top_concepts.len(), 1);
    assert_eq!(comps[0].top_concepts[0].id, "c:magnetosphere");
}

#[test]
fn f6_t2_04_directed_asymmetric_chain_groups_into_weak_component() {
    let temp = TempDir::new("f6_t2_04");
    let engine = Engine::open(temp.db_path("f6_wcc.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-6w",
        "WCC",
        "6w.txt",
        "Convergent arrows",
    );

    // Two directed edges pointing inward into Sink: SourceA -> Sink <- SourceB (no directed path between SourceA & SourceB).
    add_edge(
        &engine,
        "SourceA",
        "Sink",
        "CAUSES",
        &p_id,
        "Convergent",
        "a",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "SourceB",
        "Sink",
        "CAUSES",
        &p_id,
        "arrows",
        "b",
        "model",
        "inferred-local",
        0.9,
    );

    let comps = engine.connected_components(10).unwrap();
    assert_eq!(comps.len(), 1);
    assert_eq!(comps[0].size, 3);
}

#[test]
fn f6_t2_05_multi_component_ordering_is_deterministic_across_reopen() {
    let temp = TempDir::new("f6_t2_05");
    let db_str = temp.db_path("f6_order.sqlite");

    let first_order: Vec<(u32, u32, String)> = {
        let engine = Engine::open(db_str.clone()).expect("open");
        let p_id =
            register_and_ingest_text(&engine, &temp, "doc-6o", "Order", "6o.txt", "Multi cluster");
        add_edge(
            &engine,
            "Z1",
            "Z2",
            "SAME_AS",
            &p_id,
            "Multi",
            "z",
            "deterministic",
            "obs",
            1.0,
        );
        add_edge(
            &engine,
            "A1",
            "A2",
            "SAME_AS",
            &p_id,
            "Multi",
            "a",
            "deterministic",
            "obs",
            1.0,
        );
        add_edge(
            &engine,
            "M1",
            "M2",
            "SAME_AS",
            &p_id,
            "cluster",
            "m1",
            "deterministic",
            "obs",
            1.0,
        );
        add_edge(
            &engine,
            "M2",
            "M3",
            "SAME_AS",
            &p_id,
            "cluster",
            "m2",
            "deterministic",
            "obs",
            1.0,
        );
        engine
            .connected_components(10)
            .unwrap()
            .into_iter()
            .map(|c| (c.component_id, c.size, c.top_concepts[0].id.clone()))
            .collect()
    };

    let reopened = Engine::open(db_str).expect("reopen");
    let second_order: Vec<(u32, u32, String)> = reopened
        .connected_components(10)
        .unwrap()
        .into_iter()
        .map(|c| (c.component_id, c.size, c.top_concepts[0].id.clone()))
        .collect();
    assert_eq!(first_order, second_order);
    assert_eq!(first_order[0].1, 3);
}

#[test]
fn f7_t2_01_empty_graph_ranked_connections_returns_empty() {
    let temp = TempDir::new("f7_t2_01");
    let engine = Engine::open(temp.db_path("f7_empty.sqlite")).expect("open");
    assert!(engine.ranked_connections(None, 10).unwrap().is_empty());
    assert!(engine.ranked_connections(None, 0).unwrap().is_empty());
    assert!(engine
        .ranked_connections(Some("c:missing".to_string()), 10)
        .unwrap()
        .is_empty());
}

#[test]
fn f7_t2_02_unknown_or_blank_concept_id_behavior() {
    let temp = TempDir::new("f7_t2_02");
    let engine = Engine::open(temp.db_path("f7_blank.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-7b",
        "Blank Rank",
        "7b.txt",
        "Global edge",
    );
    add_edge(
        &engine,
        "G1",
        "G2",
        "CAUSES",
        &p_id,
        "Global edge",
        "g",
        "model",
        "inferred-local",
        0.9,
    );

    assert!(engine
        .ranked_connections(Some("c:unknown".to_string()), 10)
        .unwrap()
        .is_empty());

    // Blank concept_id trims to None -> global ranking.
    let blank_global = engine
        .ranked_connections(Some("   ".to_string()), 10)
        .unwrap();
    assert_eq!(blank_global.len(), 2);
}

#[test]
fn f7_t2_03_equal_degree_tie_break_is_deterministic() {
    let temp = TempDir::new("f7_t2_03");
    let engine = Engine::open(temp.db_path("f7_tie.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-7t",
        "Tie Break",
        "7t.txt",
        "Symmetric pair",
    );
    add_edge(
        &engine,
        "Zeta",
        "Alpha",
        "CO_OCCURS_WITH",
        &p_id,
        "Symmetric pair",
        "za",
        "deterministic",
        "obs",
        1.0,
    );

    let r1 = engine.ranked_connections(None, 10).unwrap();
    assert_eq!(r1.len(), 2);
    assert_eq!(r1[0].concept.id, "c:alpha");
    assert_eq!(r1[1].concept.id, "c:zeta");
}

#[test]
fn f7_t2_04_limit_zero_clamps_to_one_safely() {
    let temp = TempDir::new("f7_t2_04");
    let engine = Engine::open(temp.db_path("f7_lim0.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-7l0",
        "Rank Lim0",
        "7l0.txt",
        "Pair edges",
    );
    add_edge(
        &engine,
        "One",
        "Two",
        "CAUSES",
        &p_id,
        "Pair edges",
        "ot",
        "model",
        "inferred-local",
        0.9,
    );

    assert_eq!(engine.ranked_connections(None, 0).unwrap().len(), 1);
    assert_eq!(
        engine
            .ranked_connections(Some("c:one".to_string()), 0)
            .unwrap()
            .len(),
        1
    );
}

#[test]
fn f7_t2_05_zero_edge_concept_has_degree_zero_and_finite_score() {
    let temp = TempDir::new("f7_t2_05");
    let iso_file = temp.write_file("iso7.txt", "Magnetosphere study");
    let db_str = seed_isolated_concept_v5_db(&temp, "iso_f7.sqlite", &iso_file);
    let engine = Engine::open(db_str).expect("open");

    let global = engine.ranked_connections(None, 10).unwrap();
    assert_eq!(global.len(), 1);
    assert_eq!(global[0].degree, 0);
    assert_eq!(global[0].assertion_count, 0);
    assert_eq!(global[0].evidence_count, 0);
    assert!(global[0].score.is_finite() && global[0].score > 0.0);

    // Local ranking for a zero-edge concept returns empty.
    assert!(engine
        .ranked_connections(Some("c:magnetosphere".to_string()), 10)
        .unwrap()
        .is_empty());
}

#[test]
fn f8_t2_01_missing_local_file_register_returns_storage_error() {
    let temp = TempDir::new("f8_t2_01");
    let engine = Engine::open(temp.db_path("f8_miss.sqlite")).expect("open");
    let missing = temp
        .path()
        .join("absent.txt")
        .to_string_lossy()
        .into_owned();
    let res = engine.register_document(
        "doc-miss".to_string(),
        "Missing".to_string(),
        missing,
        "text/plain".to_string(),
    );
    assert!(matches!(res, Err(EngineError::Storage { .. })));
}

#[test]
fn f8_t2_02_empty_file_and_unsupported_mime_enter_failed_state() {
    let temp = TempDir::new("f8_t2_02");
    let engine = Engine::open(temp.db_path("f8_fail.sqlite")).expect("open");

    let empty = temp.write_file("empty.txt", "   \n ");
    engine
        .register_document(
            "doc-emp".to_string(),
            "Empty".to_string(),
            empty,
            "text/plain".to_string(),
        )
        .unwrap();
    let p_emp = ingest_all(&engine, "doc-emp", 16);
    assert_eq!(p_emp.state, "failed");
    assert!(p_emp.error.as_deref().is_some_and(|e| !e.is_empty()));

    let bin = temp.write_bytes("blob.bin", &[0x01, 0x02, 0x03]);
    engine
        .register_document(
            "doc-bin".to_string(),
            "Blob".to_string(),
            bin,
            "application/octet-stream".to_string(),
        )
        .unwrap();
    let p_bin = ingest_all(&engine, "doc-bin", 16);
    assert_eq!(p_bin.state, "failed");
    assert!(p_bin
        .error
        .as_deref()
        .is_some_and(|e| e.contains("Unsupported indexing media type")));
}

#[test]
fn f8_t2_03_pause_and_resume_ingestion_via_engine_api() {
    let temp = TempDir::new("f8_t2_03");
    let engine = Engine::open(temp.db_path("f8_pause.sqlite")).expect("open");
    let multi = temp.write_file(
        "multi.txt",
        "First passage token\n\nSecond passage token\n\nThird passage token",
    );
    engine
        .register_document(
            "doc-pause".to_string(),
            "Pause".to_string(),
            multi,
            "text/plain".to_string(),
        )
        .unwrap();

    let step1 = engine.process_document("doc-pause".to_string(), 1).unwrap();
    assert_eq!(step1.state, "indexing");
    assert_eq!(step1.processed, 1);

    engine
        .set_ingestion_paused("doc-pause".to_string(), true)
        .unwrap();
    let paused = engine.process_document("doc-pause".to_string(), 1).unwrap();
    assert_eq!(paused.state, "paused");
    assert_eq!(paused.processed, 1);

    engine
        .set_ingestion_paused("doc-pause".to_string(), false)
        .unwrap();
    let done = ingest_all(&engine, "doc-pause", 4);
    assert_eq!(done.state, "ready");
    assert_eq!(done.processed, 3);
}

#[test]
fn f8_t2_04_cross_doc_annotation_returns_storage_while_invalid_graph_queries_return_validation() {
    let temp = TempDir::new("f8_t2_04");
    let engine = Engine::open(temp.db_path("f8_err_split.sqlite")).expect("open");
    let p_a = register_and_ingest_text(&engine, &temp, "doc-a", "Doc A", "a.txt", "Alpha passage");
    let p_b = register_and_ingest_text(&engine, &temp, "doc-b", "Doc B", "b.txt", "Beta passage");

    let cross_ann = engine.save_annotation(AnnotationRecord {
        id: "ann-cross".to_string(),
        document_id: "doc-a".to_string(),
        passage_id: Some(p_b),
        page_index: 0,
        kind: "note".to_string(),
        quote: "Beta".to_string(),
        note: "Mismatch".to_string(),
        color: "#FFFFFF".to_string(),
        created_at: String::new(),
    });
    assert!(matches!(cross_ann, Err(EngineError::Storage { .. })));

    let bad_kind = engine.save_annotation(AnnotationRecord {
        id: "ann-kind".to_string(),
        document_id: "doc-a".to_string(),
        passage_id: Some(p_a),
        page_index: 0,
        kind: "invalid-kind".to_string(),
        quote: "Alpha".to_string(),
        note: "Bad".to_string(),
        color: "#FFFFFF".to_string(),
        created_at: String::new(),
    });
    assert!(matches!(bad_kind, Err(EngineError::Storage { .. })));

    let bad_neigh = engine.graph_neighborhood(
        "c:alpha".to_string(),
        1,
        vec!["UNKNOWN_EDGE".to_string()],
        None,
        10,
    );
    assert!(matches!(bad_neigh, Err(EngineError::Validation { .. })));

    let bad_rel_ass = engine.relationship_assertions(
        "c:alpha".to_string(),
        "c:beta".to_string(),
        Some("UNKNOWN_EDGE".to_string()),
    );
    assert!(matches!(bad_rel_ass, Err(EngineError::Validation { .. })));
}

#[test]
fn f8_t2_05_save_inferred_assertion_rejects_self_loop_missing_passage_blank_prov_and_bad_quote() {
    let temp = TempDir::new("f8_t2_05");
    let engine = Engine::open(temp.db_path("f8_val.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-v",
        "Validation",
        "v.txt",
        "Solar wind compresses magnetosphere",
    );

    // 1. Self-loop after canonical normalization ("Solar Wind" == "solar   wind").
    let self_loop = engine.save_inferred_assertion(InferredAssertionInput {
        source_concept_name: "Solar Wind".to_string(),
        target_concept_name: "solar   wind".to_string(),
        relationship_type: "CAUSES".to_string(),
        passage_id: p_id.clone(),
        excerpt_quote: "Solar wind".to_string(),
        claim_summary: "self".to_string(),
        provenance: "model".to_string(),
        verification_status: "inferred-local".to_string(),
        confidence: 0.8,
    });
    assert!(matches!(self_loop, Err(EngineError::Validation { .. })));

    // 2. Empty source/target concept.
    let empty_src = engine.save_inferred_assertion(InferredAssertionInput {
        source_concept_name: "   ".to_string(),
        target_concept_name: "Magnetosphere".to_string(),
        relationship_type: "CAUSES".to_string(),
        passage_id: p_id.clone(),
        excerpt_quote: "Solar wind".to_string(),
        claim_summary: "empty".to_string(),
        provenance: "model".to_string(),
        verification_status: "inferred-local".to_string(),
        confidence: 0.8,
    });
    assert!(matches!(empty_src, Err(EngineError::Validation { .. })));

    // 3. Missing passage_id.
    let missing_p = engine.save_inferred_assertion(InferredAssertionInput {
        source_concept_name: "Solar Wind".to_string(),
        target_concept_name: "Magnetosphere".to_string(),
        relationship_type: "CAUSES".to_string(),
        passage_id: "doc-missing:p:0".to_string(),
        excerpt_quote: "Solar wind".to_string(),
        claim_summary: "missing".to_string(),
        provenance: "model".to_string(),
        verification_status: "inferred-local".to_string(),
        confidence: 0.8,
    });
    assert!(matches!(missing_p, Err(EngineError::Validation { .. })));

    // 4. Blank provenance / verification_status.
    let blank_prov = engine.save_inferred_assertion(InferredAssertionInput {
        source_concept_name: "Solar Wind".to_string(),
        target_concept_name: "Magnetosphere".to_string(),
        relationship_type: "CAUSES".to_string(),
        passage_id: p_id.clone(),
        excerpt_quote: "Solar wind".to_string(),
        claim_summary: "blank prov".to_string(),
        provenance: "   ".to_string(),
        verification_status: "inferred-local".to_string(),
        confidence: 0.8,
    });
    assert!(matches!(blank_prov, Err(EngineError::Validation { .. })));

    let blank_status = engine.save_inferred_assertion(InferredAssertionInput {
        source_concept_name: "Solar Wind".to_string(),
        target_concept_name: "Magnetosphere".to_string(),
        relationship_type: "CAUSES".to_string(),
        passage_id: p_id.clone(),
        excerpt_quote: "Solar wind".to_string(),
        claim_summary: "blank status".to_string(),
        provenance: "model".to_string(),
        verification_status: "".to_string(),
        confidence: 0.8,
    });
    assert!(matches!(blank_status, Err(EngineError::Validation { .. })));

    // 5. Empty or non-verbatim fabricated quote.
    let empty_quote = engine.save_inferred_assertion(InferredAssertionInput {
        source_concept_name: "Solar Wind".to_string(),
        target_concept_name: "Magnetosphere".to_string(),
        relationship_type: "CAUSES".to_string(),
        passage_id: p_id.clone(),
        excerpt_quote: "   ".to_string(),
        claim_summary: "empty quote".to_string(),
        provenance: "model".to_string(),
        verification_status: "inferred-local".to_string(),
        confidence: 0.8,
    });
    assert!(matches!(empty_quote, Err(EngineError::Validation { .. })));

    let forged_quote = engine.save_inferred_assertion(InferredAssertionInput {
        source_concept_name: "Solar Wind".to_string(),
        target_concept_name: "Magnetosphere".to_string(),
        relationship_type: "CAUSES".to_string(),
        passage_id: p_id,
        excerpt_quote: "Fabricated claim absent from source text".to_string(),
        claim_summary: "forged".to_string(),
        provenance: "model".to_string(),
        verification_status: "inferred-local".to_string(),
        confidence: 0.8,
    });
    assert!(matches!(forged_quote, Err(EngineError::Validation { .. })));
}

// ============================================================================
// TIER 3: Pairwise Cross-Feature Integration (9 tests)
// ============================================================================

#[test]
fn t3_f1_f2_v5_to_v6_migration_enables_typed_assertions_and_evidence() {
    let temp = TempDir::new("t3_f1_f2");
    let src = temp.write_file("t3_v5.txt", "Oceanic currents redistribute equatorial heat");
    let db_str = temp.db_path("t3_v5.sqlite");
    let sql = format!(
        "{V5_SCHEMA_SQL}
INSERT INTO documents(id, title, local_path, media_type, ingestion_state, indexed_passages)
VALUES ('doc-ocean', 'Oceanography', '{}', 'text/plain', 'ready', 1);
INSERT INTO document_editions(id, document_id, label)
VALUES ('doc-ocean:initial', 'doc-ocean', 'initial');
INSERT INTO reading_positions(document_id, page_index, scroll_offset)
VALUES ('doc-ocean', 1, 24);
INSERT INTO passages(id, edition_id, section, page_number, start_offset, end_offset, text, extraction_method, processing_version, ordinal)
VALUES ('doc-ocean:p:0', 'doc-ocean:initial', 'Gyres', 2, 0, 44, 'Oceanic currents redistribute equatorial heat', 'utf8-text-v1', 'entangle-keyphrases-v2', 0);
INSERT INTO concepts(id, canonical_name, label)
VALUES ('c:oceanic currents', 'oceanic currents', 'Oceanic Currents'),
       ('c:equatorial heat', 'equatorial heat', 'Equatorial Heat');
INSERT INTO relationships(id, source_concept_id, target_concept_id, relationship_type)
VALUES ('r:ocean|heat', 'c:oceanic currents', 'c:equatorial heat', 'CO_OCCURS_WITH');
INSERT INTO assertions(id, relationship_id, edition_id, verification_status, processing_version)
VALUES ('a:ocean-1', 'r:ocean|heat', 'doc-ocean:initial', 'observed-co-occurrence', 'entangle-keyphrases-v2');
INSERT INTO evidence(assertion_id, passage_id)
VALUES ('a:ocean-1', 'doc-ocean:p:0');
",
        src.replace('\'', "''")
    );
    run_sqlite3(&db_str, &sql);

    let engine = Engine::open(db_str).expect("open upgraded DB");
    assert_eq!(engine.status().unwrap().schema_version, 11);

    // Add a typed v6 assertion on top of the migrated v5 passage.
    add_edge(
        &engine,
        "Oceanic Currents",
        "Equatorial Heat",
        "CAUSES",
        "doc-ocean:p:0",
        "Oceanic currents redistribute equatorial heat",
        "Currents transport heat poleward",
        "model",
        "inferred-local",
        0.92,
    );

    let assertions = engine
        .relationship_assertions(
            "c:oceanic currents".to_string(),
            "c:equatorial heat".to_string(),
            None,
        )
        .unwrap();
    assert_eq!(assertions.len(), 2);
}

#[test]
fn t3_f1_f3_multi_connection_mutation_triggers_data_version_petgraph_rebuild() {
    let temp = TempDir::new("t3_f1_f3");
    let db_str = temp.db_path("t3_dv.sqlite");

    let reader = Engine::open(db_str.clone()).expect("open reader");
    let writer = Engine::open(db_str).expect("open writer");

    let p_id = register_and_ingest_text(
        &writer,
        &temp,
        "doc-w",
        "Writer",
        "w.txt",
        "Clock drives Bus",
    );
    add_edge(
        &writer,
        "Clock",
        "Bus",
        "CAUSES",
        &p_id,
        "Clock drives Bus",
        "c->b",
        "deterministic",
        "obs",
        1.0,
    );

    let sub1 = reader
        .graph_neighborhood("c:clock".to_string(), 2, vec![], None, 10)
        .unwrap();
    assert_eq!(sub1.nodes.len(), 2);

    // Second mutation on writer triggers PRAGMA data_version refresh on reader.
    let p2 = register_and_ingest_text(
        &writer,
        &temp,
        "doc-w2",
        "Writer 2",
        "w2.txt",
        "Bus feeds Cache",
    );
    add_edge(
        &writer,
        "Bus",
        "Cache",
        "SUPPORTS",
        &p2,
        "Bus feeds Cache",
        "b->c",
        "model",
        "inferred-local",
        0.9,
    );

    let sub2 = reader
        .graph_neighborhood("c:clock".to_string(), 2, vec![], None, 10)
        .unwrap();
    assert_eq!(sub2.nodes.len(), 3);
    assert!(
        reader
            .shortest_path("c:clock".to_string(), "c:cache".to_string(), vec![])
            .unwrap()
            .found
    );
}

#[test]
fn t3_f1_f8_batch_pause_resume_and_remove_cascade_via_engine() {
    let temp = TempDir::new("t3_f1_f8");
    let engine = Engine::open(temp.db_path("t3_f1_f8.sqlite")).expect("open");

    let doc_path = temp.write_file(
        "batch_cascade.txt",
        "Turbine rotor inertia\n\nGenerator stator coils\n\nTransformer step-up windings",
    );
    engine
        .register_document(
            "doc-bc".to_string(),
            "Batch Cascade".to_string(),
            doc_path,
            "text/plain".to_string(),
        )
        .unwrap();

    assert_eq!(
        engine
            .process_document("doc-bc".to_string(), 1)
            .unwrap()
            .processed,
        1
    );
    engine
        .set_ingestion_paused("doc-bc".to_string(), true)
        .unwrap();
    assert_eq!(
        engine
            .process_document("doc-bc".to_string(), 1)
            .unwrap()
            .state,
        "paused"
    );
    engine
        .set_ingestion_paused("doc-bc".to_string(), false)
        .unwrap();
    assert_eq!(ingest_all(&engine, "doc-bc", 2).state, "ready");

    let passages = engine.passages("doc-bc".to_string(), None).unwrap();
    assert_eq!(passages.len(), 3);
    add_edge(
        &engine,
        "Turbine",
        "Generator",
        "CAUSES",
        &passages[0].id,
        "Turbine rotor inertia",
        "drives generator",
        "model",
        "inferred-local",
        0.9,
    );
    assert_eq!(engine.connected_components(10).unwrap().len(), 1);

    engine.remove_document("doc-bc".to_string()).unwrap();
    assert!(engine.documents().unwrap().is_empty());
    assert!(engine.connected_components(10).unwrap().is_empty());
    assert!(engine
        .search("stator coils".to_string(), None, 5)
        .unwrap()
        .is_empty());
}

#[test]
fn t3_f2_f3_conflicting_assertions_project_into_petgraph_summaries() {
    let temp = TempDir::new("t3_f2_f3");
    let engine = Engine::open(temp.db_path("t3_f2_f3.sqlite")).expect("open");
    let p1 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-c1",
        "C1",
        "c1.txt",
        "Membrane blocks salt",
    );
    let p2 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-c2",
        "C2",
        "c2.txt",
        "Membrane leaks salt",
    );

    add_edge(
        &engine,
        "Membrane",
        "Salt",
        "SUPPORTS",
        &p1,
        "Membrane blocks salt",
        "blocks",
        "model",
        "inferred-local",
        0.88,
    );
    add_edge(
        &engine,
        "Membrane",
        "Salt",
        "CONTRADICTS",
        &p2,
        "Membrane leaks salt",
        "leaks",
        "model",
        "inferred-openrouter",
        0.72,
    );

    let sub = engine
        .graph_neighborhood("c:membrane".to_string(), 1, vec![], None, 10)
        .unwrap();
    assert_eq!(sub.edges.len(), 2);
    assert!(sub.edges.iter().all(|e| e.has_conflict));
}

#[test]
fn t3_f2_f4_neighborhood_surfaces_conflict_and_respects_filters() {
    let temp = TempDir::new("t3_f2_f4");
    let engine = Engine::open(temp.db_path("t3_f2_f4.sqlite")).expect("open");
    let p1 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-f1",
        "F1",
        "f1.txt",
        "Ballast trims hull",
    );
    let p2 = register_and_ingest_text(
        &engine,
        &temp,
        "doc-f2",
        "F2",
        "f2.txt",
        "Ballast strains hull",
    );

    add_edge(
        &engine,
        "Ballast",
        "Hull",
        "SUPPORTS",
        &p1,
        "Ballast trims hull",
        "trims hull",
        "deterministic",
        "observed-claim",
        0.9,
    );
    add_edge(
        &engine,
        "Ballast",
        "Hull",
        "CONTRADICTS",
        &p2,
        "Ballast strains hull",
        "strains hull",
        "model",
        "inferred-local",
        0.7,
    );

    // Deterministic-only filter excludes model CONTRADICTS edge so deterministic SUPPORTS edge is unconflicted.
    let det_only = engine
        .graph_neighborhood(
            "c:ballast".to_string(),
            1,
            vec![],
            Some("deterministic".to_string()),
            10,
        )
        .unwrap();
    assert_eq!(det_only.edges.len(), 1);
    assert!(!det_only.edges[0].has_conflict);

    // Filtering by SUPPORTS without provenance filter still flags conflict from peer CONTRADICTS edge on {Ballast, Hull}.
    let sup_all_prov = engine
        .graph_neighborhood(
            "c:ballast".to_string(),
            1,
            vec!["SUPPORTS".to_string()],
            None,
            10,
        )
        .unwrap();
    assert_eq!(sup_all_prov.edges.len(), 1);
    assert!(sup_all_prov.edges[0].has_conflict);
}

#[test]
fn t3_f2_f15_save_inferred_model_assertion_coexists_with_deterministic() {
    let temp = TempDir::new("t3_f2_f15");
    let engine = Engine::open(temp.db_path("t3_f2_f15.sqlite")).expect("open");
    let p_id = register_and_ingest_text(
        &engine,
        &temp,
        "doc-hyb",
        "Hybrid",
        "hyb.txt",
        "Relay triggers Breaker",
    );

    add_edge(
        &engine,
        "Relay",
        "Breaker",
        "CO_OCCURS_WITH",
        &p_id,
        "Relay triggers Breaker",
        "co-occurrence",
        "deterministic",
        "observed-co-occurrence",
        1.0,
    );
    add_edge(
        &engine,
        "Relay",
        "Breaker",
        "CAUSES",
        &p_id,
        "Relay triggers Breaker",
        "relay trips breaker",
        "model",
        "inferred-local",
        0.87,
    );

    let assertions = engine
        .relationship_assertions("c:relay".to_string(), "c:breaker".to_string(), None)
        .unwrap();
    assert_eq!(assertions.len(), 2);
    assert!(assertions.iter().any(|a| a.provenance == "deterministic"));
    assert!(assertions.iter().any(|a| a.provenance == "model"));
}

#[test]
fn t3_f3_f5_petgraph_shortest_path_updates_after_remove_document() {
    let temp = TempDir::new("t3_f3_f5");
    let engine = Engine::open(temp.db_path("t3_f3_f5.sqlite")).expect("open");

    let p_fast = register_and_ingest_text(&engine, &temp, "doc-fast", "Fast", "fast.txt", "A to C");
    let p_slow =
        register_and_ingest_text(&engine, &temp, "doc-slow", "Slow", "slow.txt", "A via B");

    add_edge(
        &engine,
        "A",
        "C",
        "CAUSES",
        &p_fast,
        "A to C",
        "direct",
        "model",
        "inferred-local",
        0.95,
    );
    add_edge(
        &engine,
        "A",
        "B",
        "CAUSES",
        &p_slow,
        "A via B",
        "ab",
        "model",
        "inferred-local",
        0.8,
    );
    add_edge(
        &engine,
        "B",
        "C",
        "CAUSES",
        &p_slow,
        "A via B",
        "bc",
        "model",
        "inferred-local",
        0.8,
    );

    let p_before = engine
        .shortest_path("c:a".to_string(), "c:c".to_string(), vec![])
        .unwrap();
    assert!(p_before.found);
    assert_eq!(p_before.concepts.len(), 2);

    engine.remove_document("doc-fast".to_string()).unwrap();

    let p_after = engine
        .shortest_path("c:a".to_string(), "c:c".to_string(), vec![])
        .unwrap();
    assert!(p_after.found);
    assert_eq!(p_after.concepts.len(), 3);
    assert_eq!(p_after.concepts[1].id, "c:b");
}

#[test]
fn t3_f3_f6_petgraph_components_split_on_bridge_document_removal() {
    let temp = TempDir::new("t3_f3_f6");
    let engine = Engine::open(temp.db_path("t3_f3_f6.sqlite")).expect("open");

    let p1 = register_and_ingest_text(&engine, &temp, "doc-g1", "G1", "g1.txt", "C1 connects C2");
    let p2 = register_and_ingest_text(&engine, &temp, "doc-g2", "G2", "g2.txt", "C3 connects C4");
    let p_br = register_and_ingest_text(&engine, &temp, "doc-br", "BR", "br.txt", "C2 bridges C3");

    add_edge(
        &engine,
        "C1",
        "C2",
        "SAME_AS",
        &p1,
        "C1 connects C2",
        "12",
        "deterministic",
        "obs",
        1.0,
    );
    add_edge(
        &engine,
        "C3",
        "C4",
        "SAME_AS",
        &p2,
        "C3 connects C4",
        "34",
        "deterministic",
        "obs",
        1.0,
    );
    add_edge(
        &engine,
        "C2",
        "C3",
        "ASSOCIATED_WITH",
        &p_br,
        "C2 bridges C3",
        "23",
        "model",
        "inferred-local",
        0.8,
    );

    assert_eq!(engine.connected_components(10).unwrap().len(), 1);
    engine.remove_document("doc-br".to_string()).unwrap();
    let split = engine.connected_components(10).unwrap();
    assert_eq!(split.len(), 2);
    assert_eq!(split[0].size, 2);
    assert_eq!(split[1].size, 2);
}

#[test]
fn t3_f3_f7_petgraph_ranking_matches_sqlite_evidence_and_assertion_counts() {
    let temp = TempDir::new("t3_f3_f7");
    let engine = Engine::open(temp.db_path("t3_f3_f7.sqlite")).expect("open");
    let p1 = register_and_ingest_text(&engine, &temp, "doc-r1", "R1", "r1.txt", "Core node link");
    let p2 = register_and_ingest_text(&engine, &temp, "doc-r2", "R2", "r2.txt", "Core node link");

    add_edge(
        &engine,
        "Core",
        "Edge1",
        "CAUSES",
        &p1,
        "Core",
        "c1",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "Core",
        "Edge1",
        "CAUSES",
        &p2,
        "Core",
        "c2",
        "model",
        "inferred-local",
        0.9,
    );
    add_edge(
        &engine,
        "Core",
        "Edge2",
        "SUPPORTS",
        &p1,
        "link",
        "s1",
        "deterministic",
        "obs",
        1.0,
    );

    let assertions_e1 = engine
        .relationship_assertions("c:core".to_string(), "c:edge1".to_string(), None)
        .unwrap();
    let assertions_e2 = engine
        .relationship_assertions("c:core".to_string(), "c:edge2".to_string(), None)
        .unwrap();
    let total_assertions = (assertions_e1.len() + assertions_e2.len()) as u32;
    let total_evidence: u32 = assertions_e1
        .iter()
        .chain(assertions_e2.iter())
        .map(|a| a.evidence.len() as u32)
        .sum();

    let ranked = engine.ranked_connections(None, 10).unwrap();
    let core_rank = ranked.iter().find(|r| r.concept.id == "c:core").unwrap();
    assert_eq!(core_rank.assertion_count, total_assertions);
    assert_eq!(core_rank.evidence_count, total_evidence);
    assert_eq!(core_rank.degree, 2);
}

// ============================================================================
// TIER 4: Real-World Application Scenarios S3, S4, S5 (3 tests)
// ============================================================================

#[test]
fn t4_s3_multi_source_conflicting_evidence_lifecycle() {
    let temp = TempDir::new("t4_s3");
    let engine = Engine::open(temp.db_path("s3_conflict.sqlite")).expect("open");

    let p_a = register_and_ingest_text(
        &engine,
        &temp,
        "doc-grid-a",
        "Grid Report 2024",
        "grid_a.txt",
        "Flywheels stabilize voltage",
    );
    let p_b = register_and_ingest_text(
        &engine,
        &temp,
        "doc-grid-b",
        "Grid Audit 2025",
        "grid_b.txt",
        "Flywheels introduce lag",
    );

    let a_sup = add_edge(
        &engine,
        "Flywheel",
        "Voltage",
        "SUPPORTS",
        &p_a,
        "Flywheels stabilize voltage",
        "Kinetic flywheels damp voltage sags",
        "deterministic",
        "observed-claim",
        0.94,
    );
    let a_con = add_edge(
        &engine,
        "Flywheel",
        "Voltage",
        "CONTRADICTS",
        &p_b,
        "Flywheels introduce lag",
        "Mechanical lag worsens sub-cycle transients",
        "model",
        "inferred-openrouter",
        0.79,
    );

    // 1. Both assertions preserved separately in relationship_assertions and graph_neighborhood.
    let all_assertions = engine
        .relationship_assertions("c:flywheel".to_string(), "c:voltage".to_string(), None)
        .unwrap();
    assert_eq!(all_assertions.len(), 2);
    assert!(all_assertions
        .iter()
        .any(|a| a.id == a_sup.id && a.evidence[0].document_id == "doc-grid-a"));
    assert!(all_assertions
        .iter()
        .any(|a| a.id == a_con.id && a.evidence[0].document_id == "doc-grid-b"));

    let sub = engine
        .graph_neighborhood("c:flywheel".to_string(), 1, vec![], None, 10)
        .unwrap();
    assert_eq!(sub.edges.len(), 2);
    assert!(sub.edges.iter().all(|e| e.has_conflict));

    // 2. Removing conflicting source doc-grid-b clears conflict while preserving doc-grid-a.
    engine.remove_document("doc-grid-b".to_string()).unwrap();

    let remaining = engine
        .relationship_assertions("c:flywheel".to_string(), "c:voltage".to_string(), None)
        .unwrap();
    assert_eq!(remaining.len(), 1);
    assert_eq!(remaining[0].id, a_sup.id);

    let sub_after = engine
        .graph_neighborhood("c:flywheel".to_string(), 1, vec![], None, 10)
        .unwrap();
    assert_eq!(sub_after.edges.len(), 1);
    assert!(!sub_after.edges[0].has_conflict);
}

#[test]
fn t4_s4_hybrid_deterministic_and_model_inferred_graph() {
    let temp = TempDir::new("t4_s4");
    let engine = Engine::open(temp.db_path("s4_hybrid.sqlite")).expect("open");

    let doc_path = temp.write_file(
        "hydro_governor.txt",
        "Turbine governors regulate alternator frequency during pumped hydroelectric load swings.",
    );
    engine
        .register_document(
            "doc-gov".to_string(),
            "Hydroelectric Governors".to_string(),
            doc_path,
            "text/plain".to_string(),
        )
        .unwrap();
    assert_eq!(ingest_all(&engine, "doc-gov", 16).state, "ready");

    let passages = engine.passages("doc-gov".to_string(), None).unwrap();
    assert_eq!(passages.len(), 1);
    let passage_id = passages[0].id.clone();

    // Forged quote not in passage text must be rejected with Validation error.
    let forged = engine.save_inferred_assertion(InferredAssertionInput {
        source_concept_name: "Turbine Governors".to_string(),
        target_concept_name: "Alternator Frequency".to_string(),
        relationship_type: "CAUSES".to_string(),
        passage_id: passage_id.clone(),
        excerpt_quote: "Solar panels invert DC current".to_string(),
        claim_summary: "forged".to_string(),
        provenance: "model".to_string(),
        verification_status: "inferred-local".to_string(),
        confidence: 0.9,
    });
    assert!(matches!(forged, Err(EngineError::Validation { .. })));

    // Grounded quote succeeds with model provenance alongside deterministic edges.
    let model_edge = add_edge(
        &engine,
        "Turbine Governors",
        "Alternator Frequency",
        "SUPPORTS",
        &passage_id,
        "Turbine governors regulate alternator frequency",
        "Governors stabilize alternator frequency under load",
        "model",
        "inferred-local",
        0.91,
    );

    let det_only = engine
        .graph_neighborhood(
            model_edge.source_concept_id.clone(),
            2,
            vec![],
            Some("deterministic".to_string()),
            20,
        )
        .unwrap();
    assert!(det_only
        .edges
        .iter()
        .all(|e| e.provenances.iter().all(|p| p == "deterministic")));

    let model_only = engine
        .graph_neighborhood(
            model_edge.source_concept_id.clone(),
            2,
            vec![],
            Some("model".to_string()),
            20,
        )
        .unwrap();
    assert_eq!(model_only.edges.len(), 1);
    assert_eq!(model_only.edges[0].relationship_type, "SUPPORTS");

    // Removing the source document cascades across both deterministic and model assertions.
    engine.remove_document("doc-gov".to_string()).unwrap();
    assert!(engine.connected_components(20).unwrap().is_empty());
    assert!(engine.ranked_connections(None, 20).unwrap().is_empty());
}

#[test]
fn t4_s5_multi_handle_cache_invalidation_and_retry_removal() {
    let temp = TempDir::new("t4_s5");
    let db_str = temp.db_path("s5_handles.sqlite");

    let handle_a = Engine::open(db_str.clone()).expect("open handle A");
    let handle_b = Engine::open(db_str).expect("open handle B");

    // Warm handle A caches on initial corpus.
    let f1 = temp.write_file(
        "s5_base.txt",
        "Orbital inclination changes require plane-change thruster burns at nodal crossings.",
    );
    handle_a
        .register_document(
            "doc-s5-base".to_string(),
            "Base Orbital".to_string(),
            f1,
            "text/plain".to_string(),
        )
        .unwrap();
    assert_eq!(ingest_all(&handle_a, "doc-s5-base", 16).state, "ready");
    let base_passages = handle_a.passages("doc-s5-base".to_string(), None).unwrap();
    let base_pid = base_passages[0].id.clone();

    let initial_comps = handle_a.connected_components(20).unwrap().len();
    assert!(handle_a
        .passage_relations(base_pid.clone(), 8)
        .unwrap()
        .is_empty());

    // Handle B ingests a matching document and saves an inferred assertion.
    let f2 = temp.write_file(
        "s5_peer.txt",
        "Plane-change thruster burns adjust orbital inclination most efficiently at apogee nodal crossings.",
    );
    handle_b
        .register_document(
            "doc-s5-peer".to_string(),
            "Peer Orbital".to_string(),
            f2,
            "text/plain".to_string(),
        )
        .unwrap();
    assert_eq!(ingest_all(&handle_b, "doc-s5-peer", 16).state, "ready");
    let peer_pid = handle_b.passages("doc-s5-peer".to_string(), None).unwrap()[0]
        .id
        .clone();

    add_edge(
        &handle_b,
        "Thruster Burn",
        "Nodal Crossing",
        "CAUSES",
        &peer_pid,
        "Plane-change thruster burns adjust orbital inclination",
        "Thruster burns shift inclination at nodes",
        "model",
        "inferred-local",
        0.92,
    );

    // Handle A detects PRAGMA data_version change across all query surfaces.
    assert!(
        handle_a
            .shortest_path(
                "c:thruster burn".to_string(),
                "c:nodal crossing".to_string(),
                vec![],
            )
            .unwrap()
            .found
    );
    assert!(!handle_a
        .graph_neighborhood("c:thruster burn".to_string(), 1, vec![], None, 10)
        .unwrap()
        .edges
        .is_empty());
    assert!(!handle_a
        .passage_relations(base_pid.clone(), 8)
        .unwrap()
        .is_empty());
    assert!(handle_a.ranked_connections(None, 50).unwrap().len() >= 2);

    // Handle B retries then removes doc-s5-peer; Handle A refreshes cleanly.
    handle_b.retry_document("doc-s5-peer".to_string()).unwrap();
    assert!(handle_a
        .passage_relations(base_pid.clone(), 8)
        .unwrap()
        .is_empty());
    assert!(
        !handle_a
            .shortest_path(
                "c:thruster burn".to_string(),
                "c:nodal crossing".to_string(),
                vec![],
            )
            .unwrap()
            .found
    );

    handle_b.remove_document("doc-s5-peer".to_string()).unwrap();
    assert_eq!(
        handle_a.connected_components(20).unwrap().len(),
        initial_comps
    );
    assert!(handle_a.passage_relations(base_pid, 8).unwrap().is_empty());
}
