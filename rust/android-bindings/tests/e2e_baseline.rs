use entangle_android::{AnnotationRecord, Engine, EngineError};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

static DIR_COUNTER: AtomicU64 = AtomicU64::new(0);

struct TempDir {
    path: PathBuf,
}

impl TempDir {
    fn new(prefix: &str) -> Self {
        let seq = DIR_COUNTER.fetch_add(1, Ordering::Relaxed);
        let dir = std::env::temp_dir().join(format!(
            "entangle_e2e_{prefix}_{}_{}",
            std::process::id(),
            seq
        ));
        fs::create_dir_all(&dir).expect("create temp test dir");
        Self { path: dir }
    }

    fn path(&self) -> &Path {
        &self.path
    }

    fn write_file(&self, name: &str, contents: &str) -> String {
        let file_path = self.path.join(name);
        fs::write(&file_path, contents).expect("write fixture file");
        file_path.to_string_lossy().into_owned()
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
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

#[test]
fn f1_sqlite_fts5_persistence_and_reopen() {
    let temp = TempDir::new("f1_persist");
    let db_path = temp.path().join("library.sqlite");
    let db_str = db_path.to_string_lossy().into_owned();

    let consensus_doc = temp.write_file(
        "consensus.txt",
        "Distributed consensus protocols coordinate replicated state machines across asynchronous networks.\n\n\
         Leader election mechanisms ensure quorum agreement even when minority replicas experience partitions or restarts.\n\n\
         Snapshot compaction reduces write-ahead log growth during prolonged cluster recovery.",
    );

    {
        let engine = Engine::open(db_str.clone()).expect("open fresh engine");
        let status = engine.status().expect("engine status");
        assert!(!status.engine_version.is_empty());
        assert!(status.schema_version >= 5);
        assert_eq!(status.document_count, 0);
        assert!(status.fts5_enabled);

        engine
            .register_document(
                "doc-consensus".to_string(),
                "Distributed Consensus Notes".to_string(),
                consensus_doc.clone(),
                "text/plain".to_string(),
            )
            .expect("register document");

        let progress = ingest_all(&engine, "doc-consensus", 32);
        assert_eq!(progress.state, "ready");
        assert!(progress.error.is_none());
        assert_eq!(progress.processed, 3);
        assert_eq!(progress.total, 3);

        engine
            .create_category("cat-systems".to_string(), "Systems Engineering".to_string())
            .expect("create category");
        engine
            .assign_category("doc-consensus".to_string(), Some("cat-systems".to_string()))
            .expect("assign category");
        engine
            .save_position("doc-consensus".to_string(), 2, 140)
            .expect("save reading position");
        engine
            .mark_opened("doc-consensus".to_string())
            .expect("mark opened");
    }

    // Reopen database and confirm full SQLite + FTS5 persistence across restarts.
    let reopened = Engine::open(db_str).expect("reopen engine");
    let status = reopened.status().expect("reopened status");
    assert_eq!(status.document_count, 1);
    assert!(status.fts5_enabled);

    let categories = reopened.categories().expect("categories");
    let systems = categories
        .iter()
        .find(|c| c.id == "cat-systems")
        .expect("manual shelf survived reopen");
    assert_eq!(systems.name, "Systems Engineering");
    assert!(categories.iter().any(|c| c.name == "Notes & Essays"));

    let docs = reopened.documents().expect("documents");
    assert_eq!(docs.len(), 1);
    assert_eq!(docs[0].id, "doc-consensus");
    assert_eq!(docs[0].title, "Distributed Consensus Notes");
    assert_eq!(docs[0].media_type, "text/plain");
    assert_eq!(docs[0].ingestion_state, "ready");
    assert_eq!(docs[0].indexed_passages, 3);
    assert_eq!(docs[0].page_index, 2);
    assert_eq!(docs[0].scroll_offset, 140);
    assert_eq!(docs[0].category_id.as_deref(), Some("cat-systems"));
    assert!(docs[0].last_read_at.is_some());

    // Normal FTS5 search and document-scoped search.
    let hits = reopened
        .search(
            "quorum agreement".to_string(),
            Some("doc-consensus".to_string()),
            10,
        )
        .expect("fts5 search");
    assert_eq!(hits.len(), 1);
    assert!(hits[0].text.contains("quorum agreement"));

    // FTS5 operator-sanitization: quotes and boolean keywords in user questions must not fail.
    let sanitized_hits = reopened
        .search(
            "What is \"consensus\" OR quorum NOT \"invalid*?".to_string(),
            None,
            10,
        )
        .expect("sanitized fts5 query");
    assert!(!sanitized_hits.is_empty());

    // Empty / stopword-only query returns empty results without error.
    let empty_hits = reopened
        .search("the and or".to_string(), None, 10)
        .expect("stopword-only search");
    assert!(empty_hits.is_empty());

    // Removing category clears assignment without removing document.
    reopened
        .remove_category("cat-systems".to_string())
        .expect("remove category");
    let docs_after_cat_del = reopened.documents().expect("docs after category delete");
    assert_eq!(docs_after_cat_del.len(), 1);
    assert!(docs_after_cat_del[0].category_id.is_none());
}

#[test]
fn f2_baseline_observed_graph_and_pruning() {
    let temp = TempDir::new("f2_graph");
    let db_str = temp
        .path()
        .join("graph.sqlite")
        .to_string_lossy()
        .into_owned();

    let doc1 = temp.write_file(
        "hydro_grid.txt",
        "Pumped hydroelectric storage stabilizes transmission frequency during peak renewable demand.\n\n\
         Battery inverter arrays complement pumped hydroelectric storage by damping rapid frequency oscillations.",
    );
    let doc2 = temp.write_file(
        "wind_grid.txt",
        "Offshore wind turbines feed high-voltage direct-current substations connected to pumped hydroelectric storage.\n\n\
         Grid operators balance transmission frequency across regional interconnectors.",
    );

    let engine = Engine::open(db_str).expect("open engine");
    engine
        .register_document(
            "doc-hydro".to_string(),
            "Hydro Storage Architecture".to_string(),
            doc1,
            "text/plain".to_string(),
        )
        .expect("register doc 1");
    engine
        .register_document(
            "doc-wind".to_string(),
            "Offshore Wind Integration".to_string(),
            doc2,
            "text/plain".to_string(),
        )
        .expect("register doc 2");

    assert_eq!(ingest_all(&engine, "doc-hydro", 32).state, "ready");
    assert_eq!(ingest_all(&engine, "doc-wind", 32).state, "ready");

    let concepts = engine
        .concepts("hydroelectric".to_string(), 50)
        .expect("query concepts");
    assert!(
        !concepts.is_empty(),
        "expected dynamically extracted concepts matching 'hydroelectric'"
    );

    let shared_concept = concepts
        .iter()
        .find(|c| c.mention_count >= 2)
        .expect("shared concept across two documents must aggregate mention_count >= 2");

    let edges = engine
        .graph(shared_concept.id.clone())
        .expect("graph edges");
    assert!(
        !edges.is_empty(),
        "expected observed CO_OCCURS_WITH edges for shared concept"
    );
    for edge in &edges {
        assert_eq!(edge.relationship_type, "CO_OCCURS_WITH");
        assert_eq!(edge.verification_status, "observed-co-occurrence");
        assert!(!edge.evidence.text.is_empty());
        assert!(
            edge.source.id == shared_concept.id || edge.target.id == shared_concept.id,
            "edge must touch queried concept"
        );
    }

    // Cross-document references excluding doc-hydro should surface doc-wind passages.
    let cross_refs = engine
        .references_for(shared_concept.id.clone(), Some("doc-hydro".to_string()), 20)
        .expect("cross-doc references_for");
    assert!(!cross_refs.is_empty());
    for item in &cross_refs {
        assert_eq!(item.passage.document_id, "doc-wind");
        assert_eq!(item.concept_id, shared_concept.id);
        assert_eq!(item.verification_status, "observed-text-mention");
    }

    // Cascade cleanup on remove_document must prune doc-hydro evidence while preserving doc-wind.
    engine
        .remove_document("doc-hydro".to_string())
        .expect("remove doc-hydro");

    let remaining_docs = engine.documents().expect("remaining documents");
    assert_eq!(remaining_docs.len(), 1);
    assert_eq!(remaining_docs[0].id, "doc-wind");

    let post_remove_edges = engine
        .graph(shared_concept.id.clone())
        .expect("graph after doc-hydro removal");
    assert!(
        !post_remove_edges.is_empty(),
        "doc-wind edges should remain after removing doc-hydro"
    );
    for edge in &post_remove_edges {
        assert_eq!(edge.evidence.document_id, "doc-wind");
    }

    let doc_hydro_search = engine
        .search("Battery inverter".to_string(), None, 10)
        .expect("search removed doc text");
    assert!(doc_hydro_search.is_empty());
}

#[test]
fn f8_baseline_batching_pause_retry_annotations_and_errors() {
    let temp = TempDir::new("f8_batch");
    let db_str = temp
        .path()
        .join("batch.sqlite")
        .to_string_lossy()
        .into_owned();

    let orbital_a = temp.write_file(
        "orbital_a.txt",
        "Hohmann transfer orbits minimize propellant expenditure between coplanar circular trajectories.\n\n\
         Bi-elliptic transfers outperform single-impulse maneuvers when the final-to-initial radius ratio exceeds twelve.\n\n\
         Oberth effect burns at periapsis maximize specific orbital energy gain per unit propellant mass.\n\n\
         Station-keeping thrusters counteract solar radiation pressure and third-body gravitational perturbations.",
    );
    let orbital_b = temp.write_file(
        "orbital_b.txt",
        "Periapsis maneuvers leverage the Oberth effect to maximize specific orbital energy gain during planetary capture.\n\n\
         Coplanar circular trajectories connect cleanly via elliptical Hohmann transfer orbits with minimal propellant mass.",
    );

    let engine = Engine::open(db_str).expect("open engine");
    engine
        .register_document(
            "doc-orb-a".to_string(),
            "Astrodynamics Transfers".to_string(),
            orbital_a,
            "text/plain".to_string(),
        )
        .expect("register doc-orb-a");
    engine
        .register_document(
            "doc-orb-b".to_string(),
            "Planetary Capture Notes".to_string(),
            orbital_b,
            "text/plain".to_string(),
        )
        .expect("register doc-orb-b");

    // Batch size = 1 incremental ingestion + pause/resume check.
    let step1 = engine
        .process_document("doc-orb-a".to_string(), 1)
        .expect("first batch");
    assert_eq!(step1.state, "indexing");
    assert_eq!(step1.processed, 1);
    assert_eq!(step1.total, 4);

    engine
        .set_ingestion_paused("doc-orb-a".to_string(), true)
        .expect("pause doc-orb-a");
    let paused = engine
        .process_document("doc-orb-a".to_string(), 1)
        .expect("process while paused");
    assert_eq!(paused.state, "paused");
    assert_eq!(paused.processed, 1);

    engine
        .set_ingestion_paused("doc-orb-a".to_string(), false)
        .expect("resume doc-orb-a");
    let finished_a = ingest_all(&engine, "doc-orb-a", 1);
    assert_eq!(finished_a.state, "ready");
    assert_eq!(finished_a.processed, 4);
    assert_eq!(ingest_all(&engine, "doc-orb-b", 32).state, "ready");

    let passages_a = engine
        .passages("doc-orb-a".to_string(), None)
        .expect("passages_a");
    assert_eq!(passages_a.len(), 4);

    let sections_a = engine
        .sections("doc-orb-a".to_string())
        .expect("sections_a");
    assert!(!sections_a.is_empty());

    // Middle passage should have surrounding context (ordinal 0, 1, 2).
    let ctx = engine
        .passage_context(passages_a[1].id.clone())
        .expect("passage_context");
    assert_eq!(ctx.len(), 3);
    assert_eq!(ctx[0].ordinal, 0);
    assert_eq!(ctx[1].ordinal, 1);
    assert_eq!(ctx[2].ordinal, 2);

    // Cross-document passage_relations between doc-orb-a and doc-orb-b.
    let relations = engine
        .passage_relations(passages_a[0].id.clone(), 8)
        .expect("passage_relations");
    assert!(!relations.is_empty());
    assert!(relations
        .iter()
        .any(|r| r.passage.document_id == "doc-orb-b"));
    assert!(relations
        .iter()
        .all(|r| r.score > 0.0 && !r.context.is_empty()));

    // Annotations CRUD + cross-document passage guard.
    engine
        .save_annotation(AnnotationRecord {
            id: "ann-1".to_string(),
            document_id: "doc-orb-a".to_string(),
            passage_id: Some(passages_a[0].id.clone()),
            page_index: 0,
            kind: "highlight".to_string(),
            quote: "Hohmann transfer orbits".to_string(),
            note: "Baseline transfer orbit note".to_string(),
            color: "#F5D76E".to_string(),
            created_at: String::new(),
        })
        .expect("save annotation");

    let anns = engine
        .annotations("doc-orb-a".to_string())
        .expect("list annotations");
    assert_eq!(anns.len(), 1);
    assert_eq!(anns[0].id, "ann-1");
    assert_eq!(anns[0].note, "Baseline transfer orbit note");

    let passages_b = engine
        .passages("doc-orb-b".to_string(), None)
        .expect("passages_b");
    let cross_ann_err = engine.save_annotation(AnnotationRecord {
        id: "ann-bad".to_string(),
        document_id: "doc-orb-a".to_string(),
        passage_id: Some(passages_b[0].id.clone()),
        page_index: 0,
        kind: "note".to_string(),
        quote: "Periapsis".to_string(),
        note: "Wrong document".to_string(),
        color: "#FFFFFF".to_string(),
        created_at: String::new(),
    });
    assert!(matches!(cross_ann_err, Err(EngineError::Storage { .. })));

    engine
        .delete_annotation("ann-1".to_string())
        .expect("delete annotation");
    assert!(engine
        .annotations("doc-orb-a".to_string())
        .expect("empty annotations")
        .is_empty());

    // Retry resets document cleanly and re-indexes.
    engine
        .retry_document("doc-orb-a".to_string())
        .expect("retry_document");
    assert!(engine
        .passages("doc-orb-a".to_string(), None)
        .expect("passages cleared after retry")
        .is_empty());
    let reindexed = ingest_all(&engine, "doc-orb-a", 32);
    assert_eq!(reindexed.state, "ready");
    assert_eq!(reindexed.processed, 4);

    // Error paths: missing local file, empty text file, unsupported media type.
    let missing_err = engine.register_document(
        "doc-missing".to_string(),
        "Missing".to_string(),
        temp.path()
            .join("does_not_exist.txt")
            .to_string_lossy()
            .into_owned(),
        "text/plain".to_string(),
    );
    assert!(matches!(missing_err, Err(EngineError::Storage { .. })));

    let empty_file = temp.write_file("empty.txt", "   \n  ");
    engine
        .register_document(
            "doc-empty".to_string(),
            "Empty File".to_string(),
            empty_file,
            "text/plain".to_string(),
        )
        .expect("register empty file");
    let empty_progress = ingest_all(&engine, "doc-empty", 32);
    assert_eq!(empty_progress.state, "failed");
    assert!(empty_progress.error.is_some());

    let binary_file = temp.write_file("raw.bin", "arbitrary binary content");
    engine
        .register_document(
            "doc-unsupported".to_string(),
            "Unsupported Binary".to_string(),
            binary_file,
            "application/octet-stream".to_string(),
        )
        .expect("register unsupported type");
    let unsupported_progress = ingest_all(&engine, "doc-unsupported", 32);
    assert_eq!(unsupported_progress.state, "failed");
    assert!(unsupported_progress
        .error
        .as_deref()
        .is_some_and(|e| e.contains("Unsupported indexing media type")));
}

#[test]
fn f14_baseline_multiformat_utf8_offsets_and_short_text_guard() {
    let temp = TempDir::new("f14_formats");
    let db_str = temp
        .path()
        .join("formats.sqlite")
        .to_string_lossy()
        .into_owned();

    let txt_path = temp.write_file(
        "utf8.txt",
        "Short heading\n\n\
         Café solar microgrids—and naïve battery controllers—stabilize distributed microgrid voltage across seasonal cycles.",
    );
    let md_path = temp.write_file(
        "notes.md",
        "# Microgrid Control\n\n\
         **Distributed microgrid** voltage stability improves when **solar microgrids** coordinate battery controllers across cycles.",
    );
    let html_path = temp.write_file(
        "report.html",
        "<html><head><script>window.evilTracker = 123;</script><style>body{color:black}</style></head>\
         <body><h1>Coastal Desalination</h1><p>Reverse osmosis membranes recover hydraulic energy through pressure exchangers.</p></body></html>",
    );
    let xhtml_path = temp.write_file(
        "chapter.xhtml",
        "<html xmlns=\"http://www.w3.org/1999/xhtml\"><body>\
         <p>Pressure exchangers paired with reverse osmosis membranes lower coastal desalination electricity demand.</p>\
         </body></html>",
    );

    let engine = Engine::open(db_str).expect("open engine");
    for (id, title, path, mime) in [
        ("doc-txt", "UTF-8 Microgrids", txt_path, "text/plain"),
        ("doc-md", "Markdown Microgrids", md_path, "text/markdown"),
        ("doc-html", "HTML Desalination", html_path, "text/html"),
        (
            "doc-xhtml",
            "XHTML Desalination",
            xhtml_path,
            "application/xhtml+xml",
        ),
    ] {
        engine
            .register_document(id.to_string(), title.to_string(), path, mime.to_string())
            .expect("register multi-format doc");
        let progress = ingest_all(&engine, id, 32);
        assert_eq!(progress.state, "ready", "expected ready for {id}");
    }

    // Verify < 4-word passage produces zero concepts.
    let txt_passages = engine
        .passages("doc-txt".to_string(), None)
        .expect("txt passages");
    let short_passage = txt_passages
        .iter()
        .find(|p| p.text.trim() == "Short heading")
        .expect("short heading passage present");
    assert!(engine
        .concepts_for_passage(short_passage.id.clone())
        .expect("concepts for short passage")
        .is_empty());

    // Verify UTF-8 multibyte offsets in passage_links slice exact valid UTF-8 substrings.
    let links = engine
        .passage_links("doc-txt".to_string(), None)
        .expect("passage_links for doc-txt");
    assert!(
        !links.is_empty(),
        "expected passage_links on doc-txt given shared terms with doc-md"
    );
    for link in &links {
        let passage = txt_passages
            .iter()
            .find(|p| p.id == link.passage_id)
            .expect("link passage exists");
        let start = link.start_offset as usize;
        let end = link.end_offset as usize;
        assert!(start < end && end <= passage.text.len());
        assert!(passage.text.is_char_boundary(start));
        assert!(passage.text.is_char_boundary(end));
        let slice = &passage.text[start..end];
        assert!(
            slice.eq_ignore_ascii_case(&link.label)
                || slice.to_lowercase() == link.label.to_lowercase(),
            "UTF-8 slice '{slice}' should match label '{}'",
            link.label
        );
    }

    // Verify Markdown formatting stripped and HTML <script>/<style> stripped.
    let md_passages = engine
        .passages("doc-md".to_string(), None)
        .expect("md passages");
    assert!(md_passages.iter().all(|p| !p.text.contains("**")));
    assert!(md_passages
        .iter()
        .any(|p| p.text.contains("Distributed microgrid")));

    let html_passages = engine
        .passages("doc-html".to_string(), None)
        .expect("html passages");
    assert!(html_passages
        .iter()
        .all(|p| !p.text.contains("evilTracker") && !p.text.contains("color:black")));
    assert!(html_passages
        .iter()
        .any(|p| p.text.contains("Reverse osmosis membranes")));

    let xhtml_hits = engine
        .search(
            "desalination electricity".to_string(),
            Some("doc-xhtml".to_string()),
            5,
        )
        .expect("search xhtml");
    assert_eq!(xhtml_hits.len(), 1);
}

#[test]
fn f15_baseline_disabled_inference_safety_and_f16_generality() {
    let temp = TempDir::new("f15_disabled");
    let db_str = temp
        .path()
        .join("general_domain.sqlite")
        .to_string_lossy()
        .into_owned();

    // Completely inference-free corpus spanning economics, astrophysics, and compiler design.
    let econ = temp.write_file(
        "monetary_policy.txt",
        "Central bank liquidity facilities stabilize overnight interbank lending rates during sovereign bond volatility.\n\n\
         Fiscal multipliers expand when infrastructure capital spending targets capacity-constrained supply chains.",
    );
    let astro = temp.write_file(
        "exoplanets.txt",
        "Radial velocity spectroscopy detects gravitational wobbles induced by gas giant exoplanets orbiting main-sequence stars.\n\n\
         Transit photometry measures periodic stellar flux dips to determine planetary radius and orbital inclination.",
    );
    let compilers = temp.write_file(
        "ssa_ir.txt",
        "Static single assignment intermediate representation simplifies dead-code elimination and global value numbering.\n\n\
         Dominance frontier calculation places phi nodes accurately at control-flow merge blocks.",
    );

    let engine = Engine::open(db_str).expect("open engine without any model");
    for (id, title, path) in [
        ("doc-econ", "Macroeconomic Policy", econ),
        ("doc-astro", "Exoplanet Detection", astro),
        ("doc-comp", "Compiler Optimization", compilers),
    ] {
        engine
            .register_document(
                id.to_string(),
                title.to_string(),
                path,
                "text/plain".to_string(),
            )
            .expect("register general-domain doc");
        let res = ingest_all(&engine, id, 32);
        assert_eq!(res.state, "ready");
    }

    // Core FTS5 search, concept discovery, graph queries, and annotations all function with zero LLMs.
    let econ_hits = engine
        .search("interbank lending".to_string(), None, 5)
        .expect("search econ");
    assert_eq!(econ_hits.len(), 1);
    assert_eq!(econ_hits[0].document_id, "doc-econ");

    let astro_hits = engine
        .search("transit photometry".to_string(), None, 5)
        .expect("search astro");
    assert_eq!(astro_hits.len(), 1);
    assert_eq!(astro_hits[0].document_id, "doc-astro");

    let comp_concepts = engine
        .concepts("assignment".to_string(), 10)
        .expect("compiler concepts");
    assert!(!comp_concepts.is_empty());
    let edges = engine
        .graph(comp_concepts[0].id.clone())
        .expect("compiler graph");
    assert!(!edges.is_empty());
    assert!(edges
        .iter()
        .all(|e| e.verification_status == "observed-co-occurrence"));
}
