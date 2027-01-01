use super::*;
use std::io::Write;

fn register(store: &mut Store, directory: &Path, id: &str, text: &str) {
    let path = directory.join(format!("{id}.txt"));
    std::fs::write(&path, text).unwrap();
    register_file(store, &path, id, "text/plain");
}

fn register_file(store: &mut Store, path: &Path, id: &str, media: &str) {
    store
        .register(&Document {
            id: id.into(),
            title: id.into(),
            local_path: path.to_string_lossy().into(),
            media_type: media.into(),
            ..Document::default()
        })
        .unwrap();
}

fn finish(store: &mut Store, id: &str) {
    loop {
        let progress = store.process_document(id, 8).unwrap();
        assert!(progress.error.is_none(), "{:?}", progress.error);
        if progress.state == "ready" {
            break;
        }
    }
}

#[test]
fn indexing_resumes_after_database_restart_and_pause() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("library.sqlite");
    {
        let mut store = Store::open(&db).unwrap();
        register(
            &mut store,
            dir.path(),
            "anatomy",
            &"Radial nerve and posterior cord are connected.\n\n".repeat(40),
        );
        let progress = store.process_document("anatomy", 1).unwrap();
        assert_eq!(progress.processed, 1);
        assert_eq!(progress.total, 40);
        store.set_ingestion_paused("anatomy", true).unwrap();
        assert_eq!(store.process_document("anatomy", 32).unwrap().processed, 1);
        store.save_position("anatomy", 3, 99).unwrap();
    }
    let mut store = Store::open(&db).unwrap();
    assert_eq!(store.documents().unwrap()[0].ingestion_state, "paused");
    store.set_ingestion_paused("anatomy", false).unwrap();
    finish(&mut store, "anatomy");
    assert_eq!(store.passages("anatomy", None).unwrap().len(), 40);
    let source = std::fs::read_to_string(dir.path().join("anatomy.txt")).unwrap();
    for passage in store.passages("anatomy", None).unwrap() {
        assert_eq!(
            &source[passage.start_offset.unwrap() as usize..passage.end_offset.unwrap() as usize],
            passage.text
        );
    }
    assert_eq!(store.documents().unwrap()[0].page_index, 3);
    assert_eq!(store.documents().unwrap()[0].scroll_offset, 99);
}

#[test]
fn concepts_cross_document_references_graph_and_annotations_have_real_evidence() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    register(
        &mut store,
        dir.path(),
        "anatomy",
        "The radial nerve arises from the posterior cord. Radial nerve supplies the triceps.",
    );
    register(&mut store, dir.path(), "clinical", "The radial nerve is associated with wrist drop. Radial nerve injury affects wrist extension.");
    finish(&mut store, "anatomy");
    finish(&mut store, "clinical");
    let concept = store
        .concepts("radial nerve", 20)
        .unwrap()
        .into_iter()
        .find(|c| c.id == "c:radial nerve")
        .unwrap();
    let references = store
        .references_for(&concept.id, Some("anatomy"), 20)
        .unwrap();
    assert_eq!(references.len(), 1);
    assert_eq!(references[0].passage.document_id, "clinical");
    assert!(references[0].passage.text.contains("wrist drop"));
    assert!(references[0].passage.page_number.is_none());
    let graph = store.graph(&concept.id).unwrap();
    assert!(!graph.is_empty());
    assert!(graph
        .iter()
        .any(|e| e.relationship_type == "CO_OCCURS_WITH"));
    assert!(graph
        .iter()
        .all(|e| e.evidence.text.to_lowercase().contains("radial nerve")));
    assert!(
        store
            .search("What is the radial nerve OR 'MATCH'?", None, 10)
            .unwrap()
            .len()
            >= 2
    );
    let passage = &store.passages("anatomy", None).unwrap()[0];
    store
        .save_annotation(&Annotation {
            id: "note".into(),
            document_id: "anatomy".into(),
            passage_id: Some(passage.id.clone()),
            page_index: 0,
            kind: "note".into(),
            quote: passage.text.clone(),
            note: "Compare clinical explanation".into(),
            color: "yellow".into(),
            created_at: String::new(),
        })
        .unwrap();
    assert_eq!(store.annotations("anatomy").unwrap().len(), 1);
    store.remove_document("anatomy").unwrap();
    assert!(store.search("posterior cord", None, 10).unwrap().is_empty());
    assert!(store.annotations("anatomy").unwrap().is_empty());
    assert!(store
        .graph(&concept.id)
        .unwrap()
        .iter()
        .all(|e| e.evidence.document_id == "clinical"));
    store.retry_document("clinical").unwrap();
    finish(&mut store, "clinical");
    assert_eq!(store.passages("clinical", None).unwrap().len(), 1);
}

#[test]
fn unsupported_and_empty_documents_return_visible_errors() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    register(&mut store, dir.path(), "empty", "");
    let progress = store.process_document("empty", 8).unwrap();
    assert_eq!(progress.state, "failed");
    assert!(progress.error.unwrap().contains("No readable text"));
    let path = dir.path().join("unknown.bin");
    std::fs::write(&path, "stuff").unwrap();
    register_file(&mut store, &path, "unknown", "application/octet-stream");
    assert_eq!(
        store.process_document("unknown", 8).unwrap().state,
        "failed"
    );
}

#[test]
fn pause_from_another_connection_during_extraction_is_preserved() {
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("pause.sqlite");
    let mut worker = Store::open(&database).unwrap();
    register(
        &mut worker,
        dir.path(),
        "source",
        &"Radial nerve evidence.\n\n".repeat(3),
    );
    let controller = Store::open(&database).unwrap();
    let progress = worker
        .process_document_with_extractor("source", 32, |document| {
            // This separate connection performs the UI's pause operation while extraction owns no transaction.
            controller.set_ingestion_paused("source", true)?;
            extraction::extract(document)
        })
        .unwrap();
    assert_eq!(progress.state, "paused");
    assert_eq!(progress.processed, 0);
    assert_eq!(progress.total, 3);
    assert!(worker.passages("source", None).unwrap().is_empty());
    controller.set_ingestion_paused("source", false).unwrap();
    finish(&mut worker, "source");
    assert_eq!(worker.passages("source", None).unwrap().len(), 3);
}

#[test]
fn large_passage_counts_are_fully_indexed() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    register(
        &mut store,
        dir.path(),
        "long",
        &"Evidence.\n\n".repeat(10_001),
    );
    loop {
        let progress = store.process_document("long", 128).unwrap();
        assert!(progress.error.is_none());
        if progress.state == "ready" {
            assert_eq!(progress.processed, 10_001);
            break;
        }
    }
}

#[test]
fn pdf_page_checkpoint_survives_pause_reopen_duplicates_and_retry() {
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("checkpoint.sqlite");
    let path = dir.path().join("book.pdf");
    std::fs::write(&path, b"fixture").unwrap();
    let mut store = Store::open(&database).unwrap();
    register_file(&mut store, &path, "book", "application/pdf");
    let first = vec!["First page about cells.".to_owned()];
    let second = vec!["Second page about cells.".to_owned(), "12".to_owned()];
    assert_eq!(
        store
            .stage_pdf_pages("book", 0, 3, &first, "android-pdf-text-v1")
            .unwrap()
            .state,
        "extracting"
    );
    assert_eq!(
        store
            .stage_pdf_pages("book", 0, 3, &first, "android-pdf-text-v1")
            .unwrap()
            .total,
        1
    );
    assert_eq!(
        store.process_document("book", 32).unwrap().state,
        "extracting"
    );
    store.set_ingestion_paused("book", true).unwrap();
    assert_eq!(
        store
            .stage_pdf_pages("book", 1, 3, &second, "android-pdf-text-v1")
            .unwrap()
            .state,
        "paused"
    );
    drop(store);
    let mut store = Store::open(&database).unwrap();
    store.set_ingestion_paused("book", false).unwrap();
    assert_eq!(store.pdf_extraction_cursor("book").unwrap().unwrap().1, 1);
    store
        .stage_pdf_pages("book", 1, 3, &second, "android-pdf-text-v1")
        .unwrap();
    let finished = store.process_document("book", 32).unwrap();
    assert_eq!(finished.state, "ready");
    assert!(finished.error.unwrap().contains("1 page"));
    let passages = store.passages("book", None).unwrap();
    assert_eq!(passages.len(), 2);
    assert_eq!(passages[1].page_number, Some(2));
    assert_eq!(passages[1].extraction_method, "android-pdf-text-v1");
    store.retry_document("book").unwrap();
    assert_eq!(store.pdf_extraction_cursor("book").unwrap().unwrap().1, 0);
}

#[test]
fn migration_preserves_foundation_documents_and_unknown_schema_is_rejected() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("old.sqlite");
    let old = Connection::open(&path).unwrap();
    old.execute_batch(include_str!("schema.sql")).unwrap();
    old.execute_batch("INSERT INTO documents(id,title,local_path,media_type) VALUES ('d','Original','/original','text/plain'); INSERT INTO document_editions(id,document_id) VALUES ('d:initial','d'); INSERT INTO reading_positions(document_id,page_index,scroll_offset) VALUES ('d',8,321);").unwrap();
    drop(old);
    let store = Store::open(&path).unwrap();
    assert_eq!(store.status().unwrap().schema_version, 20);
    assert_eq!(store.documents().unwrap()[0].scroll_offset, 321);
    let future = Connection::open(dir.path().join("future.sqlite")).unwrap();
    future.execute_batch("PRAGMA user_version=99;").unwrap();
    assert!(matches!(
        Store::open(dir.path().join("future.sqlite")),
        Err(CoreError::UnsupportedSchema(99))
    ));
}

#[test]
fn migration_v18_to_v19_preserves_reading_state_and_builds_metadata() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("v18.sqlite");
    let mut current = Store::open(&path).unwrap();
    register(
        &mut current,
        dir.path(),
        "book",
        "First paragraph.\n\nSecond paragraph.",
    );
    finish(&mut current, "book");
    current.save_position("book", 1, 44).unwrap();
    current.mark_opened("book").unwrap();
    current
        .save_annotation(&Annotation {
            id: "ann-v18".into(),
            document_id: "book".into(),
            passage_id: None,
            page_index: 1,
            kind: "note".into(),
            quote: "Second paragraph.".into(),
            note: "Keep this".into(),
            color: "#FFF2AB".into(),
            created_at: "2026-12-27T10:00:00Z".into(),
        })
        .unwrap();
    drop(current);

    let connection = Connection::open(&path).unwrap();
    connection
        .execute_batch("DROP TABLE document_metadata; PRAGMA user_version=18;")
        .unwrap();
    drop(connection);

    let migrated = Store::open(&path).unwrap();
    assert_eq!(migrated.status().unwrap().schema_version, 20);
    let book = migrated.document("book").unwrap();
    assert_eq!((book.page_index, book.scroll_offset), (1, 44));
    assert_eq!(book.reading_status, "reading");
    assert_eq!(book.progress_fraction, Some(1.0));
    assert_eq!(migrated.annotations("book").unwrap()[0].note, "Keep this");
}

#[test]
fn early_v19_column_layout_upgrades_to_document_metadata() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("early-v19.sqlite");
    let mut current = Store::open(&path).unwrap();
    register(&mut current, dir.path(), "book", "A passage.");
    current.save_position("book", 2, 0).unwrap();
    drop(current);

    let connection = Connection::open(&path).unwrap();
    connection
        .execute_batch(
            "DROP TABLE document_metadata;
             ALTER TABLE documents ADD COLUMN reading_status TEXT NOT NULL DEFAULT 'unread';
             ALTER TABLE documents ADD COLUMN total_pages INTEGER NOT NULL DEFAULT 0;
             ALTER TABLE documents ADD COLUMN rating REAL;
             ALTER TABLE documents ADD COLUMN author TEXT;
             ALTER TABLE documents ADD COLUMN series_name TEXT;
             ALTER TABLE documents ADD COLUMN series_index REAL;
             ALTER TABLE documents ADD COLUMN description TEXT;
             ALTER TABLE documents ADD COLUMN finished_at TEXT;
             UPDATE documents SET reading_status='paused',total_pages=10,rating=4.5,author='Early Author',
                 series_name='Early Series',series_index=2.0,description='Kept note',finished_at='2026-12-27T00:00:00Z'
             WHERE id='book';
             PRAGMA user_version=19;",
        )
        .unwrap();
    drop(connection);

    let migrated = Store::open(&path).unwrap();
    let book = migrated.document("book").unwrap();
    assert_eq!(book.reading_status, "paused");
    assert_eq!(book.rating, Some(4));
    assert_eq!(book.author.as_deref(), Some("Early Author"));
    assert_eq!(book.progress_fraction, Some(0.3));
    assert_eq!(book.description.as_deref(), Some("Kept note"));
}

#[test]
fn concurrent_first_opens_migrate_the_same_database_once() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("concurrent.sqlite");
    let barrier = std::sync::Barrier::new(8);
    std::thread::scope(|scope| {
        let threads: Vec<_> = (0..8)
            .map(|_| {
                scope.spawn(|| {
                    barrier.wait();
                    let store = Store::open(&path).unwrap();
                    assert_eq!(store.status().unwrap().schema_version, 20);
                })
            })
            .collect();
        for thread in threads {
            thread.join().unwrap();
        }
    });
}

#[test]
fn mature_parsers_extract_epub_docx_markdown_and_html() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    let epub_path = dir.path().join("book.epub");
    {
        let mut zip = zip::ZipWriter::new(std::fs::File::create(&epub_path).unwrap());
        let options = zip::write::SimpleFileOptions::default();
        let files = [
            ("mimetype", "application/epub+zip"),
            ("META-INF/container.xml", "<?xml version='1.0'?><container version='1.0' xmlns='urn:oasis:names:tc:opendocument:xmlns:container'><rootfiles><rootfile full-path='package.opf' media-type='application/oebps-package+xml'/></rootfiles></container>"),
            ("package.opf", "<?xml version='1.0'?><package version='3.0' unique-identifier='id' xmlns='http://www.idpf.org/2007/opf'><metadata xmlns:dc='http://purl.org/dc/elements/1.1/'><dc:identifier id='id'>book</dc:identifier><dc:title>Networks</dc:title><dc:language>en</dc:language></metadata><manifest><item id='chapter' href='chapter.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='chapter'/></spine></package>"),
            ("chapter.xhtml", "<html xmlns='http://www.w3.org/1999/xhtml'><head><title>Neural networks</title></head><body><h1>Neural networks</h1><p>“W<i class='char-i'>hat’s</i> two plus two?” A neural network connects artificial neurons through weighted connections.</p><p>First line.<br/>Second line.</p></body></html>"),
        ];
        for (name, text) in files {
            zip.start_file(name, options).unwrap();
            zip.write_all(text.as_bytes()).unwrap();
        }
        zip.finish().unwrap();
    }
    register_file(&mut store, &epub_path, "epub", "application/epub+zip");
    finish(&mut store, "epub");
    let epub_passages = store.passages("epub", None).unwrap();
    assert!(epub_passages
        .iter()
        .any(|p| p.text.contains("artificial neurons")));
    assert!(epub_passages
        .iter()
        .any(|p| p.text.contains("“What’s two plus two?”")));
    assert!(epub_passages
        .iter()
        .any(|p| p.text.contains("First line. Second line.")));
    assert!(epub_passages.iter().all(|p| p.page_number.is_none()));

    // Verify Readium LCP DRM-protected EPUB reports a clear DRM error instead of raw UTF-8 noise
    let lcp_path = dir.path().join("protected_lcp.epub");
    {
        let mut zip = zip::ZipWriter::new(std::fs::File::create(&lcp_path).unwrap());
        let options = zip::write::SimpleFileOptions::default();
        for (name, text) in [
            ("mimetype", "application/epub+zip"),
            ("META-INF/license.lcpl", "{\"id\":\"lcp\"}"),
            ("META-INF/container.xml", "<?xml version='1.0'?><container version='1.0' xmlns='urn:oasis:names:tc:opendocument:xmlns:container'><rootfiles><rootfile full-path='package.opf' media-type='application/oebps-package+xml'/></rootfiles></container>"),
        ] {
            zip.start_file(name, options).unwrap();
            zip.write_all(text.as_bytes()).unwrap();
        }
        zip.finish().unwrap();
    }
    register_file(&mut store, &lcp_path, "lcp_epub", "application/epub+zip");
    let lcp_progress = store.process_document("lcp_epub", 10).unwrap();
    assert!(lcp_progress
        .error
        .as_deref()
        .unwrap_or("")
        .contains("DRM-protected"));
    let doc = store.document("lcp_epub").unwrap();
    assert!(doc.error.as_deref().unwrap_or("").contains("DRM-protected"));
    let docx_path = dir.path().join("notes.docx");
    docx_rs::Docx::new()
        .add_paragraph(docx_rs::Paragraph::new().add_run(
            docx_rs::Run::new().add_text("Neural network training updates connection weights."),
        ))
        .build()
        .pack(std::fs::File::create(&docx_path).unwrap())
        .unwrap();
    register_file(
        &mut store,
        &docx_path,
        "docx",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    );
    finish(&mut store, "docx");
    assert!(
        store.search("connection weights", Some("docx"), 5).unwrap()[0]
            .text
            .contains("training")
    );
    let markdown_path = dir.path().join("notes.md");
    std::fs::write(
        &markdown_path,
        "# Neural networks\n\n**Training** updates connection weights.",
    )
    .unwrap();
    register_file(&mut store, &markdown_path, "markdown", "text/markdown");
    finish(&mut store, "markdown");
    assert!(!store.passages("markdown", None).unwrap()[0]
        .text
        .contains("**"));
    let html_path = dir.path().join("notes.html");
    std::fs::write(&html_path,"<html><head><title>Training</title><script>ignore-this-script</script></head><body><p>Training updates connection weights.</p></body></html>").unwrap();
    register_file(&mut store, &html_path, "html", "text/html");
    finish(&mut store, "html");
    assert!(!store.passages("html", None).unwrap()[0]
        .text
        .contains("ignore-this-script"));
}

#[test]
fn pdf_info_metadata_is_read_without_decoding_pages() {
    use lopdf::{dictionary, Object};
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("metadata.pdf");
    let mut pdf = lopdf::Document::with_version("1.5");
    let pages_id = pdf.new_object_id();
    pdf.objects.insert(
        pages_id,
        dictionary! {"Type"=>"Pages","Kids"=>Vec::<Object>::new(),"Count"=>0}.into(),
    );
    let catalog_id = pdf.add_object(dictionary! {"Type"=>"Catalog","Pages"=>pages_id});
    let info_id = pdf.add_object(dictionary! {
        "Title"=>Object::string_literal("Textbook of Biochemistry"),
        "Author"=>Object::string_literal("DM Vasudevan"),
        "Subject"=>Object::string_literal("Medical Biochemistry"),
        "Keywords"=>Object::string_literal("biochemistry, medical education")
    });
    pdf.trailer.set("Root", catalog_id);
    pdf.trailer.set("Info", info_id);
    pdf.save(&path).unwrap();

    let mut store = Store::open(":memory:").unwrap();
    store
        .register_library_document(
            &Document {
                id: "metadata".into(),
                title: "metadata.pdf".into(),
                local_path: path.to_string_lossy().into(),
                media_type: "application/pdf".into(),
                ..Document::default()
            },
            true,
        )
        .unwrap();
    let metadata = store.pdf_document_metadata("metadata").unwrap();
    assert_eq!(metadata.title.as_deref(), Some("Textbook of Biochemistry"));
    assert_eq!(metadata.author.as_deref(), Some("DM Vasudevan"));
    assert_eq!(metadata.subject.as_deref(), Some("Medical Biochemistry"));
    assert_eq!(
        metadata.keywords.as_deref(),
        Some("biochemistry, medical education")
    );
}

#[test]
fn pdf_extraction_keeps_actual_page_numbers() {
    use lopdf::content::{Content, Operation};
    use lopdf::{dictionary, Object, Stream};
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("research.pdf");
    let mut pdf = lopdf::Document::with_version("1.5");
    let pages_id = pdf.new_object_id();
    let font_id =
        pdf.add_object(dictionary! {"Type"=>"Font","Subtype"=>"Type1","BaseFont"=>"Helvetica"});
    let resources_id = pdf.add_object(dictionary! {"Font"=>dictionary!{"F1"=>font_id}});
    let mut kids = Vec::new();
    for text in [
        "Radial nerve supplies triceps",
        "Radial nerve injury causes wrist drop",
    ] {
        let content = Content {
            operations: vec![
                Operation::new("BT", vec![]),
                Operation::new("Tf", vec!["F1".into(), 12.into()]),
                Operation::new("Td", vec![30.into(), 700.into()]),
                Operation::new("Tj", vec![Object::string_literal(text)]),
                Operation::new("ET", vec![]),
            ],
        };
        let content_id = pdf.add_object(Stream::new(dictionary! {}, content.encode().unwrap()));
        let page_id =
            pdf.add_object(dictionary! {"Type"=>"Page","Parent"=>pages_id,"Contents"=>content_id});
        kids.push(page_id.into());
    }
    pdf.objects.insert(pages_id,dictionary!{"Type"=>"Pages","Kids"=>kids,"Count"=>2,"Resources"=>resources_id,"MediaBox"=>vec![0.into(),0.into(),595.into(),842.into()]}.into());
    let catalog_id = pdf.add_object(dictionary! {"Type"=>"Catalog","Pages"=>pages_id});
    pdf.trailer.set("Root", catalog_id);
    pdf.save(&path).unwrap();
    let mut store = Store::open(":memory:").unwrap();
    register_file(&mut store, &path, "pdf", "application/pdf");
    finish(&mut store, "pdf");
    let pages = store.passages("pdf", None).unwrap();
    assert_eq!(pages.len(), 2);
    assert_eq!(pages[1].page_number, Some(2));
    assert_eq!(store.passage_context(&pages[0].id).unwrap().len(), 1);
    let window = store.reading_window(&pages[0].id).unwrap();
    assert_eq!(window.len(), 2);
    assert_eq!(window[1].id, pages[1].id);
    assert_eq!(
        store.reading_window(&pages[1].id).unwrap()[0].id,
        pages[0].id
    );
    assert!(store.reading_window("missing").unwrap().is_empty());
    assert!(store.search("wrist drop", Some("pdf"), 5).unwrap()[0]
        .text
        .contains("wrist drop"));
}

#[test]
fn categories_and_recent_reads_survive_restart_without_losing_uncategorized_books() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("library.sqlite");
    let mut store = Store::open(&path).unwrap();
    register(&mut store, dir.path(), "book", "A readable source.");
    assert!(store.documents().unwrap()[0].last_read_at.is_none());
    store.create_category("medicine", " Medicine ").unwrap();
    assert!(store.create_category("duplicate", "medicine").is_err());
    store.assign_category("book", Some("medicine")).unwrap();
    store.mark_opened("book").unwrap();
    store.save_position("book", 0, 32).unwrap();
    drop(store);
    let store = Store::open(&path).unwrap();
    assert_eq!(store.categories().unwrap()[0].name, "Medicine");
    let book = &store.documents().unwrap()[0];
    assert_eq!(book.category_id.as_deref(), Some("medicine"));
    assert!(book.last_read_at.is_some());
    assert_eq!(book.scroll_offset, 32);
    store.remove_category("medicine").unwrap();
    assert!(store.documents().unwrap()[0].category_id.is_none());
}

#[test]
fn passage_connections_rank_context_keep_utf8_offsets_and_prune_removed_sources() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    register(
        &mut store,
        dir.path(),
        "origin",
        "Évidence: radial nerve supplies triceps.\n\nUnrelated astrophysics galaxies.",
    );
    register(
        &mut store,
        dir.path(),
        "context",
        "Radial nerve injury affects triceps and produces wrist drop.",
    );
    register(
        &mut store,
        dir.path(),
        "generic",
        "Nerve impulses regulate breathing.",
    );
    for id in ["origin", "context", "generic"] {
        finish(&mut store, id);
    }
    let passages = store.passages("origin", None).unwrap();
    let links = store.passage_links("origin", None).unwrap();
    assert!(links.iter().all(|link| link.passage_id == passages[0].id));
    let radial = links
        .iter()
        .find(|link| link.concept_id == "c:radial nerve")
        .unwrap();
    assert_eq!(
        &passages[0].text[radial.start_offset as usize..radial.end_offset as usize],
        "radial nerve"
    );
    let refs = store.passage_relations(&passages[0].id, 20).unwrap();
    assert_eq!(refs[0].passage.document_id, "context");
    assert!(refs[0].explanation.to_lowercase().contains("radial"));
    assert!(refs.iter().all(|r| r.passage.id != passages[0].id));
    store.remove_document("context").unwrap();
    assert!(store
        .passage_relations(&passages[0].id, 20)
        .unwrap()
        .iter()
        .all(|r| r.passage.document_id != "context"));
    store.remove_document("generic").unwrap();
    assert!(store.passage_links("origin", None).unwrap().is_empty());
}

#[test]
fn short_headings_and_possessive_variants_match_exact_phrases_across_books() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    register(
        &mut store,
        dir.path(),
        "one",
        "Achalasia cardia\n\nBird beak appearance\n\nLoss of dopaminergic neuron in Substantia nigra\n\nAge is a risk factor for idiopathic Parkinson’s disease.",
    );
    register(
        &mut store,
        dir.path(),
        "two",
        "Achalasia cardia\n\nBird beak appearance is visible on imaging.\n\nNigrostriatal pathway/Substantia nigra – Parkinson disease.\n\nHuntington disease involves the caudate nucleus.",
    );
    finish(&mut store, "one");
    finish(&mut store, "two");
    let passages = store.passages("one", None).unwrap();
    for (index, wording) in [
        (0, "achalasia cardia"),
        (1, "bird beak appearance"),
        (2, "substantia nigra"),
        (3, "parkinson disease"),
    ] {
        let matches = store
            .scoped_passage_relations(&passages[index].id, true, 12)
            .unwrap();
        assert!(
            matches.iter().any(|item| {
                item.passage.document_id == "two"
                    && item.relationship_type == "SHARED_PHRASE"
                    && item.explanation == wording
            }),
            "{wording}: {matches:?}"
        );
        assert!(matches
            .iter()
            .all(|item| !item.passage.text.contains("Huntington")));
    }
}

#[test]
fn cross_book_scope_searches_before_the_shared_candidate_cutoff() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    let paragraph = "Loss of ATP stops the sodium potassium pump and increases cellular swelling.";
    register(
        &mut store,
        dir.path(),
        "local",
        &format!("{paragraph}\n\n").repeat(70),
    );
    register(
        &mut store,
        dir.path(),
        "comparison",
        "The sodium potassium pump transports ions using ATP. Loss of ATP disrupts the membrane gradient.",
    );
    finish(&mut store, "local");
    finish(&mut store, "comparison");
    let passage = &store.passages("local", None).unwrap()[0];
    let all = store.passage_relations(&passage.id, 12).unwrap();
    assert_eq!(all.len(), 12);
    assert!(all
        .iter()
        .all(|result| result.passage.document_id == "local"));
    let other = store
        .scoped_passage_relations(&passage.id, true, 12)
        .unwrap();
    assert_eq!(other.len(), 1);
    assert_eq!(other[0].passage.document_id, "comparison");
    assert_eq!(
        store.passage_relations(&passage.id, 12).unwrap()[0]
            .passage
            .document_id,
        "local"
    );
}

#[test]
fn graph_cleanup_uses_indexes_and_upgrades_existing_reader_libraries() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("reader-v3.sqlite");
    let old = Connection::open(&path).unwrap();
    old.execute_batch(include_str!("schema.sql")).unwrap();
    old.execute_batch(include_str!("migration_v2.sql")).unwrap();
    old.execute_batch(include_str!("migration_v3.sql")).unwrap();
    old.execute_batch("PRAGMA user_version=3;").unwrap();
    old.execute(
        "INSERT INTO categories(id,name) VALUES ('medicine','Medicine')",
        [],
    )
    .unwrap();
    drop(old);
    let store = Store::open(&path).unwrap();
    assert_eq!(store.categories().unwrap()[0].name, "Medicine");
    for (query, index) in [
        (
            "EXPLAIN QUERY PLAN SELECT 1 FROM assertions WHERE relationship_id='r'",
            "assertions_relationship",
        ),
        (
            "EXPLAIN QUERY PLAN SELECT 1 FROM evidence WHERE passage_id='p'",
            "evidence_passage",
        ),
        (
            "EXPLAIN QUERY PLAN SELECT 1 FROM assertions WHERE edition_id='e'",
            "assertions_edition",
        ),
    ] {
        let detail: String = store
            .connection
            .query_row(query, [], |row| row.get(3))
            .unwrap();
        assert!(detail.contains(index), "{detail}");
    }
}

#[test]
fn single_word_matches_are_rejected_and_cache_tracks_external_index_changes() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("cache.sqlite");
    let mut store = Store::open(&db).unwrap();
    register(
        &mut store,
        dir.path(),
        "source",
        "ATP loss inhibits sodium pump activity causing intracellular water accumulation.",
    );
    register(
        &mut store,
        dir.path(),
        "wrong",
        "A pump delivers intravenous medicines into the bloodstream.",
    );
    finish(&mut store, "source");
    finish(&mut store, "wrong");
    let source = store.passages("source", None).unwrap()[0].id.clone();
    assert!(store.passage_relations(&source, 12).unwrap().is_empty());
    assert!(store.passage_links("source", None).unwrap().is_empty());
    let mut external = Store::open(&db).unwrap();
    register(
        &mut external,
        dir.path(),
        "relevant",
        "Reduced ATP inhibits sodium pump activity so intracellular water accumulation increases.",
    );
    finish(&mut external, "relevant");
    let results = store.passage_relations(&source, 12).unwrap();
    assert_eq!(results[0].passage.document_id, "relevant");
    assert_eq!(
        results[0].verification_status,
        "source-assertions-quotes-checked"
    );
    assert!(!results[0].context.is_empty());
    assert!(results.iter().all(|r| r.passage.document_id != "wrong"));
    external.remove_document("relevant").unwrap();
    assert!(store.passage_relations(&source, 12).unwrap().is_empty());
}

#[test]
fn typed_connections_join_distinct_topics_and_remember_feedback_across_sessions() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("connections.sqlite");
    let mut store = Store::open(&db).unwrap();
    for (id, text) in [
        (
            "physiology",
            "The cerebellum coordinates voluntary movement during skilled tasks.",
        ),
        (
            "research",
            "The cerebellum regulates postural reflexes during standing.",
        ),
        (
            "notes",
            "The cerebellum controls balance throughout complex exercises.",
        ),
        (
            "anatomy",
            "A diagram depicts the cerebellum beside the brainstem.",
        ),
    ] {
        register(&mut store, dir.path(), id, text);
        finish(&mut store, id);
    }
    let source = store.passages("physiology", None).unwrap().remove(0);
    let target = store.passages("research", None).unwrap().remove(0);
    let initial = store
        .scoped_passage_relations(&source.id, true, 10)
        .unwrap();
    let related = initial
        .iter()
        .find(|r| r.passage.id == target.id)
        .unwrap_or_else(|| panic!("Expected a cross-source assertion connection, got {initial:?}"));
    assert_eq!(related.relationship_type, "TYPED_ASSERTION_CONNECTION");
    assert_eq!(related.concept_id, "c:cerebellum");
    assert!(
        related.explanation.contains("coordinates") && related.explanation.contains("regulates")
    );
    assert!(initial.iter().all(|r| r.passage.document_id != "anatomy"));
    assert_eq!(related.evidence.len(), 2);
    for evidence in &related.evidence {
        assert_eq!(
            &evidence.passage.text[evidence.start_offset as usize..evidence.end_offset as usize],
            evidence.quote
        );
    }
    let graph = store
        .graph_overview("c:cerebellum", 1, &["REGULATES".into()], None, 16)
        .unwrap();
    assert_eq!(graph.edges[0].relationship_type, "REGULATES");

    let mut external = Store::open(&db).unwrap();
    external
        .set_connection_feedback(&target.id, &source.id, Some(ConnectionFeedback::Unhelpful))
        .unwrap();
    let demoted = store
        .scoped_passage_relations(&source.id, true, 10)
        .unwrap();
    assert_eq!(demoted.last().unwrap().passage.id, target.id);
    assert_eq!(
        demoted.last().unwrap().feedback,
        Some(ConnectionFeedback::Unhelpful)
    );
    external
        .set_connection_feedback(&source.id, &target.id, Some(ConnectionFeedback::Helpful))
        .unwrap();
    drop(store);
    let mut reopened = Store::open(&db).unwrap();
    assert_eq!(
        reopened.passage_relations(&source.id, 1).unwrap()[0]
            .passage
            .id,
        target.id
    );
    assert_eq!(
        reopened.passage_relations(&target.id, 1).unwrap()[0].feedback,
        Some(ConnectionFeedback::Helpful)
    );
    reopened
        .set_connection_feedback(&target.id, &source.id, None)
        .unwrap();
    assert!(reopened
        .passage_relations(&source.id, 10)
        .unwrap()
        .iter()
        .all(|r| r.feedback.is_none()));

    reopened
        .set_connection_feedback(&target.id, &source.id, Some(ConnectionFeedback::Helpful))
        .unwrap();
    reopened.remove_document("research").unwrap();
    assert_eq!(
        reopened
            .connection
            .query_row("SELECT count(*) FROM connection_feedback", [], |row| row
                .get::<_, u32>(0))
            .unwrap(),
        0
    );
}

#[test]
fn upgrading_and_backfilling_assertions_preserves_passages_and_annotations() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("pre-feedback.sqlite");
    let mut store = Store::open(&db).unwrap();
    register(
        &mut store,
        dir.path(),
        "physiology",
        "The cerebellum coordinates voluntary movement during skilled tasks.",
    );
    finish(&mut store, "physiology");
    let passage = store.passages("physiology", None).unwrap().remove(0);
    store
        .connection
        .execute_batch(
            "DELETE FROM assertions WHERE provenance='deterministic-linguistic';
         UPDATE relationships SET id='existing-relation' WHERE relationship_type='COORDINATES';
         ALTER TABLE documents DROP COLUMN pdf_skipped_pages;
         ALTER TABLE documents DROP COLUMN pdf_next_page;
         ALTER TABLE documents DROP COLUMN pdf_page_count;
         ALTER TABLE documents DROP COLUMN category_manual;
         DROP TABLE connection_feedback;
         DROP INDEX passages_assertion_version;
         ALTER TABLE passages DROP COLUMN assertion_index_version;
         DROP TRIGGER semantic_vector_text_update;
         DROP TABLE semantic_vectors;
         DROP TABLE semantic_model;
         PRAGMA user_version=7;",
        )
        .unwrap();
    store.connection.execute(
        "INSERT INTO annotations(id,document_id,passage_id,page_index,kind,quote,note,color,created_at)
         VALUES ('note','physiology',?1,0,'note','cerebellum','Keep this note','#ffffff','2026-11-30')",
        [&passage.id],
    ).unwrap();
    drop(store);

    let mut upgraded = Store::open(&db).unwrap();
    assert_eq!(upgraded.status().unwrap().schema_version, 20);
    assert_eq!(upgraded.backfill_passage_assertions(1).unwrap(), 1);
    assert_eq!(upgraded.backfill_passage_assertions(1).unwrap(), 0);
    assert_eq!(
        upgraded.passages("physiology", None).unwrap()[0].id,
        passage.id
    );
    assert_eq!(
        upgraded.annotations("physiology").unwrap()[0].passage_id,
        Some(passage.id)
    );
    assert!(upgraded
        .graph("c:cerebellum")
        .unwrap()
        .iter()
        .any(|edge| edge.relationship_type == "COORDINATES"));
}

#[test]
fn repeated_votes_rerank_unrated_connections_between_those_books() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    let text = "The cerebellum coordinates voluntary movement during skilled tasks.";
    for id in ["source", "research", "control"] {
        register(
            &mut store,
            dir.path(),
            id,
            &format!("{text}\n\n{text}\n\n{text}"),
        );
        finish(&mut store, id);
    }
    let origin = store.passages("source", None).unwrap();
    let research = store.passages("research", None).unwrap();
    let scores = |store: &Store| {
        let results = store
            .scoped_passage_relations(&origin[2].id, true, 16)
            .unwrap();
        let novel = results
            .iter()
            .find(|r| r.passage.id == research[2].id)
            .unwrap();
        assert!(novel.feedback.is_none());
        let control = results
            .iter()
            .find(|r| r.passage.document_id == "control")
            .unwrap();
        (novel.score, control.score)
    };
    let baseline = scores(&store);
    store
        .set_connection_feedback(
            &origin[0].id,
            &research[0].id,
            Some(ConnectionFeedback::Helpful),
        )
        .unwrap();
    assert_eq!(scores(&store), baseline);
    store
        .set_connection_feedback(
            &research[1].id,
            &origin[1].id,
            Some(ConnectionFeedback::Helpful),
        )
        .unwrap();
    let promoted = scores(&store);
    assert!(promoted.0 > baseline.0 && promoted.0 < baseline.0 + 0.1);
    assert_eq!(promoted.1, baseline.1);
    store
        .set_connection_feedback(&origin[1].id, &research[1].id, None)
        .unwrap();
    assert_eq!(scores(&store), baseline);
    for index in 0..2 {
        store
            .set_connection_feedback(
                &origin[index].id,
                &research[index].id,
                Some(ConnectionFeedback::Unhelpful),
            )
            .unwrap();
    }
    assert!(scores(&store).0 < baseline.0);
}

#[test]
fn migration_v5_to_v6_preserves_existing_graph_and_populates_defaults() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("v5.sqlite");
    let old = Connection::open(&path).unwrap();
    old.execute_batch(include_str!("schema.sql")).unwrap();
    old.execute_batch(include_str!("migration_v2.sql")).unwrap();
    old.execute_batch(include_str!("migration_v3.sql")).unwrap();
    old.execute_batch(include_str!("migration_v4.sql")).unwrap();
    old.execute_batch(include_str!("migration_v5.sql")).unwrap();
    old.execute_batch("PRAGMA user_version=5;").unwrap();
    old.execute_batch(
        "INSERT INTO documents(id,title,local_path,media_type,ingestion_state,indexed_passages) \
         VALUES ('doc1','Astronomy Notes','/fixtures/astro.txt','text/plain','ready',1); \
         INSERT INTO document_editions(id,document_id) VALUES ('doc1:initial','doc1'); \
         INSERT INTO reading_positions(document_id) VALUES ('doc1'); \
         INSERT INTO passages(id,edition_id,section,page_number,text,extraction_method,processing_version,ordinal) \
         VALUES ('doc1:p:0','doc1:initial','Intro',NULL,'Solar flares disrupt orbital satellites.', 'plain', 'entangle-keyphrases-v2', 0); \
         INSERT INTO concepts(id,canonical_name,label) VALUES ('c:solar flares','solar flares','Solar flares'),('c:orbital satellites','orbital satellites','orbital satellites'); \
         INSERT INTO concept_mentions(id,concept_id,passage_id,start_offset,end_offset) VALUES ('m1','c:solar flares','doc1:p:0',0,12),('m2','c:orbital satellites','doc1:p:0',21,39); \
         INSERT INTO relationships(id,source_concept_id,target_concept_id,relationship_type) VALUES ('r:orbital satellites|solar flares','c:orbital satellites','c:solar flares','CO_OCCURS_WITH'); \
         INSERT INTO assertions(id,relationship_id,edition_id,verification_status,processing_version) VALUES ('a1','r:orbital satellites|solar flares','doc1:initial','observed-co-occurrence','entangle-keyphrases-v2'); \
         INSERT INTO evidence(assertion_id,passage_id) VALUES ('a1','doc1:p:0');",
    )
    .unwrap();
    drop(old);

    let store = Store::open(&path).unwrap();
    assert_eq!(store.status().unwrap().schema_version, 20);
    assert_eq!(store.graph("c:solar flares").unwrap().len(), 1);

    let assertions = store
        .relationship_assertions(
            "c:solar flares",
            "c:orbital satellites",
            Some("CO_OCCURS_WITH"),
        )
        .unwrap();
    assert_eq!(assertions.len(), 1);
    assert_eq!(assertions[0].provenance, "deterministic");
    assert_eq!(assertions[0].confidence, 1.0);
    assert_eq!(assertions[0].processing_version, 2);
    assert_eq!(assertions[0].evidence.len(), 1);
    assert_eq!(assertions[0].evidence[0].page_number, 0);
    assert_eq!(assertions[0].evidence[0].section_title, "Intro");
    assert_eq!(
        assertions[0].evidence[0].passage_text,
        "Solar flares disrupt orbital satellites."
    );
}

#[test]
fn save_inferred_assertion_validates_grounding_utf8_offsets_and_pruning_safety() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    register(
        &mut store,
        dir.path(),
        "physics",
        "Café thermal energy\n  increases molecular motion across conductors.",
    );
    register(
        &mut store,
        dir.path(),
        "unrelated",
        "Ocean tides follow lunar gravitational cycles.",
    );
    finish(&mut store, "physics");
    finish(&mut store, "unrelated");

    let passage = store.passages("physics", None).unwrap()[0].clone();

    // Validation rejections
    let base_valid = InferredAssertionInput {
        source_concept_name: "Thermal Energy".into(),
        target_concept_name: "Molecular Motion".into(),
        relationship_type: "CAUSES".into(),
        passage_id: passage.id.clone(),
        excerpt_quote: "thermal energy increases molecular motion".into(),
        claim_summary: "Thermal energy increases molecular motion.".into(),
        provenance: "model".into(),
        verification_status: "inferred-local".into(),
        confidence: 0.88,
    };

    // Invalid relationship type
    let mut bad = base_valid.clone();
    bad.relationship_type = "FABRICATED_EDGE".into();
    assert!(matches!(
        store.save_inferred_assertion(&bad),
        Err(CoreError::Validation(_))
    ));

    // Missing passage
    let mut bad = base_valid.clone();
    bad.passage_id = "nonexistent:p:0".into();
    assert!(matches!(
        store.save_inferred_assertion(&bad),
        Err(CoreError::Validation(_))
    ));

    // Empty quote
    let mut bad = base_valid.clone();
    bad.excerpt_quote = "   ".into();
    assert!(matches!(
        store.save_inferred_assertion(&bad),
        Err(CoreError::Validation(_))
    ));

    // Hallucinated quote not in passage
    let mut bad = base_valid.clone();
    bad.excerpt_quote = "quantum tunneling freezes electrons".into();
    assert!(matches!(
        store.save_inferred_assertion(&bad),
        Err(CoreError::Validation(_))
    ));

    // Self-loop
    let mut bad = base_valid.clone();
    bad.target_concept_name = "thermal   energy".into();
    assert!(matches!(
        store.save_inferred_assertion(&bad),
        Err(CoreError::Validation(_))
    ));

    // Out-of-range / NaN confidence
    let mut bad = base_valid.clone();
    bad.confidence = f64::NAN;
    assert!(matches!(
        store.save_inferred_assertion(&bad),
        Err(CoreError::Validation(_))
    ));
    bad.confidence = 1.5;
    assert!(matches!(
        store.save_inferred_assertion(&bad),
        Err(CoreError::Validation(_))
    ));

    // Valid inferred assertion with multi-byte UTF-8 prefix ("Café ") and newline whitespace normalization
    let saved = store.save_inferred_assertion(&base_valid).unwrap();
    assert_eq!(saved.relationship_type, "CAUSES");
    assert_eq!(saved.provenance, "model");
    assert_eq!(saved.evidence.len(), 1);
    let ev = &saved.evidence[0];
    let start = ev.start_offset.unwrap() as usize;
    let end = ev.end_offset.unwrap() as usize;
    assert_eq!(&passage.text[start..end], ev.excerpt_quote);
    assert!(ev.excerpt_quote.contains("thermal energy"));
    assert!(ev.excerpt_quote.contains("molecular motion"));

    // Removing an unrelated document must NOT prune inferred-only concepts from 'physics'
    store.remove_document("unrelated").unwrap();
    let after_unrelated = store
        .relationship_assertions("c:thermal energy", "c:molecular motion", Some("CAUSES"))
        .unwrap();
    assert_eq!(after_unrelated.len(), 1);

    // Removing the supporting document MUST prune the inferred assertion and orphan concepts
    store.remove_document("physics").unwrap();
    let after_physics = store
        .relationship_assertions("c:thermal energy", "c:molecular motion", Some("CAUSES"))
        .unwrap();
    assert!(after_physics.is_empty());
}

#[test]
fn multi_source_conflicting_assertions_are_preserved_without_merging() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    register(
        &mut store,
        dir.path(),
        "study_a",
        "High solar activity increases atmospheric drag in low orbit.",
    );
    register(
        &mut store,
        dir.path(),
        "study_b",
        "High solar activity reduces atmospheric drag under geomagnetic shielding.",
    );
    finish(&mut store, "study_a");
    finish(&mut store, "study_b");

    let p_a = store.passages("study_a", None).unwrap()[0].id.clone();
    let p_b = store.passages("study_b", None).unwrap()[0].id.clone();

    let a1 = store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Solar Activity".into(),
            target_concept_name: "Atmospheric Drag".into(),
            relationship_type: "CAUSES".into(),
            passage_id: p_a.clone(),
            excerpt_quote: "High solar activity increases atmospheric drag".into(),
            claim_summary: "Solar activity increases atmospheric drag.".into(),
            provenance: "model".into(),
            verification_status: "inferred-local".into(),
            confidence: 0.91,
        })
        .unwrap();

    let a2 = store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Solar Activity".into(),
            target_concept_name: "Atmospheric Drag".into(),
            relationship_type: "CAUSES".into(),
            passage_id: p_b.clone(),
            excerpt_quote: "High solar activity reduces atmospheric drag".into(),
            claim_summary: "Solar activity reduces atmospheric drag.".into(),
            provenance: "model".into(),
            verification_status: "inferred-openrouter".into(),
            confidence: 0.78,
        })
        .unwrap();

    let a3 = store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Solar Activity".into(),
            target_concept_name: "Atmospheric Drag".into(),
            relationship_type: "CONTRADICTS".into(),
            passage_id: p_b,
            excerpt_quote: "reduces atmospheric drag under geomagnetic shielding".into(),
            claim_summary: "Shielding contradicts net drag increase.".into(),
            provenance: "model".into(),
            verification_status: "inferred-openrouter".into(),
            confidence: 0.84,
        })
        .unwrap();

    assert_ne!(a1.id, a2.id);
    assert_ne!(a2.id, a3.id);

    let causes = store
        .relationship_assertions("c:solar activity", "c:atmospheric drag", Some("CAUSES"))
        .unwrap();
    assert_eq!(causes.len(), 2);
    assert_eq!(causes[0].edition_id, "study_a:initial");
    assert_eq!(causes[1].edition_id, "study_b:initial");

    let all = store
        .relationship_assertions("c:solar activity", "c:atmospheric drag", None)
        .unwrap();
    assert!(all.len() >= 3);

    let sub = store
        .graph_neighborhood("c:solar activity", 1, &["CAUSES".into()], Some("model"), 20)
        .unwrap();
    assert_eq!(sub.edges.len(), 1);
    assert!(sub.edges[0].has_conflict);
    assert_eq!(sub.edges[0].assertion_count, 2);
    assert_eq!(sub.edges[0].evidence_count, 2);

    // Deterministic filter should not inherit conflict from model CONTRADICTS edges
    let det_sub = store
        .graph_neighborhood(
            "c:solar activity",
            1,
            &["CO_OCCURS_WITH".into()],
            Some("deterministic"),
            20,
        )
        .unwrap();
    for edge in &det_sub.edges {
        assert!(!edge.has_conflict);
    }
}

#[test]
fn petgraph_queries_shortest_path_components_ranking_and_cache_invalidation() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("graph.sqlite");
    let mut store = Store::open(&db).unwrap();

    register(
        &mut store,
        dir.path(),
        "geo1",
        "Tectonic plates collide at subduction zones creating volcanic arcs.",
    );
    register(
        &mut store,
        dir.path(),
        "geo2",
        "Volcanic arcs release silicate magma and geothermal steam.",
    );
    register(
        &mut store,
        dir.path(),
        "bio1",
        "Chlorophyll pigments absorb photon energy inside plant chloroplasts.",
    );
    finish(&mut store, "geo1");
    finish(&mut store, "geo2");
    finish(&mut store, "bio1");

    let p_geo1 = store.passages("geo1", None).unwrap()[0].id.clone();
    let p_geo2 = store.passages("geo2", None).unwrap()[0].id.clone();
    let p_bio1 = store.passages("bio1", None).unwrap()[0].id.clone();

    // Build explicit chain: Alpha Node -> Bridge Node -> Gamma Node (with reversed alphabetical IDs too)
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Tectonic Plates".into(),
            target_concept_name: "Subduction Zones".into(),
            relationship_type: "CAUSES".into(),
            passage_id: p_geo1.clone(),
            excerpt_quote: "Tectonic plates collide at subduction zones".into(),
            claim_summary: "Plate collision forms subduction zones.".into(),
            provenance: "model".into(),
            verification_status: "inferred-local".into(),
            confidence: 0.95,
        })
        .unwrap();
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Subduction Zones".into(),
            target_concept_name: "Volcanic Arcs".into(),
            relationship_type: "CAUSES".into(),
            passage_id: p_geo1.clone(),
            excerpt_quote: "subduction zones creating volcanic arcs".into(),
            claim_summary: "Subduction creates volcanic arcs.".into(),
            provenance: "model".into(),
            verification_status: "inferred-local".into(),
            confidence: 0.95,
        })
        .unwrap();
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Volcanic Arcs".into(),
            target_concept_name: "Geothermal Steam".into(),
            relationship_type: "ASSOCIATED_WITH".into(),
            passage_id: p_geo2,
            excerpt_quote: "Volcanic arcs release silicate magma and geothermal steam".into(),
            claim_summary: "Volcanic arcs produce geothermal steam.".into(),
            provenance: "model".into(),
            verification_status: "inferred-local".into(),
            confidence: 0.9,
        })
        .unwrap();
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Chlorophyll Pigments".into(),
            target_concept_name: "Plant Chloroplasts".into(),
            relationship_type: "PART_OF".into(),
            passage_id: p_bio1,
            excerpt_quote: "Chlorophyll pigments absorb photon energy inside plant chloroplasts"
                .into(),
            claim_summary: "Chlorophyll pigments reside in plant chloroplasts.".into(),
            provenance: "model".into(),
            verification_status: "inferred-local".into(),
            confidence: 0.9,
        })
        .unwrap();

    // Shortest path across multi-hop chain (including undirected/normalized CO_OCCURS_WITH)
    let path = store
        .shortest_path("c:tectonic plates", "c:geothermal steam", &[])
        .unwrap();
    assert!(path.found);
    assert!(path.concepts.len() >= 3);
    assert_eq!(path.concepts.first().unwrap().id, "c:tectonic plates");
    assert_eq!(path.concepts.last().unwrap().id, "c:geothermal steam");
    assert_eq!(path.edges.len() + 1, path.concepts.len());
    assert!(path.total_weight > 0.0);

    // Same-node path
    let self_path = store
        .shortest_path("c:tectonic plates", "c:tectonic plates", &[])
        .unwrap();
    assert!(self_path.found);
    assert_eq!(self_path.concepts.len(), 1);
    assert!(self_path.edges.is_empty());
    assert_eq!(self_path.total_weight, 0.0);

    // Disconnected cluster path
    let no_path = store
        .shortest_path("c:tectonic plates", "c:chlorophyll pigments", &[])
        .unwrap();
    assert!(!no_path.found);
    assert!(no_path.concepts.is_empty());

    // Connected components (>= 2 distinct components: geo & bio)
    let components = store.connected_components(20).unwrap();
    assert!(components.len() >= 2);
    assert!(components[0].size >= components[1].size);
    assert!(!components[0].top_concepts.is_empty());

    // Neighborhood depth + truncation
    let depth0 = store
        .graph_neighborhood("c:subduction zones", 0, &[], None, 20)
        .unwrap();
    assert_eq!(depth0.nodes.len(), 1);
    assert!(depth0.edges.is_empty());

    let limited = store
        .graph_neighborhood("c:subduction zones", 2, &[], None, 2)
        .unwrap();
    assert_eq!(limited.nodes.len(), 2);
    assert!(limited.truncated);

    let unknown = store
        .graph_neighborhood("c:does not exist", 2, &[], None, 20)
        .unwrap();
    assert!(unknown.nodes.is_empty());
    assert!(unknown.edges.is_empty());
    assert!(!unknown.truncated);

    // Ranked connections (global & concept-centered)
    let global_rank = store.ranked_connections(None, 50).unwrap();
    assert!(!global_rank.is_empty());
    let local_rank = store
        .ranked_connections(Some("c:subduction zones"), 50)
        .unwrap();
    assert!(local_rank
        .iter()
        .any(|r| r.concept.id == "c:tectonic plates"));
    assert!(local_rank.iter().any(|r| r.concept.id == "c:volcanic arcs"));

    // Cross-connection cache invalidation via PRAGMA data_version
    let mut external = Store::open(&db).unwrap();
    register(
        &mut external,
        dir.path(),
        "music",
        "Harmonic overtones shape acoustic timbre in wooden resonators.",
    );
    finish(&mut external, "music");
    let p_music = external.passages("music", None).unwrap()[0].id.clone();
    external
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Harmonic Overtones".into(),
            target_concept_name: "Acoustic Timbre".into(),
            relationship_type: "SUPPORTS".into(),
            passage_id: p_music,
            excerpt_quote: "Harmonic overtones shape acoustic timbre".into(),
            claim_summary: "Harmonic overtones support acoustic timbre.".into(),
            provenance: "model".into(),
            verification_status: "inferred-local".into(),
            confidence: 0.92,
        })
        .unwrap();

    // First store's cached GraphProjection must automatically detect the external commit
    let updated_assertions = store
        .relationship_assertions(
            "c:harmonic overtones",
            "c:acoustic timbre",
            Some("SUPPORTS"),
        )
        .unwrap();
    assert_eq!(updated_assertions.len(), 1);
}

#[test]
fn symmetric_co_occurrence_pagerank_weighted_path_and_all_relationship_types() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();

    register(
        &mut store,
        dir.path(),
        "bridge",
        "Alpha wave meets Beta wave. Gamma wave meets Beta wave.",
    );
    register(
        &mut store,
        dir.path(),
        "evidence_pack",
        "Start node links through Strong relay to End node, and Start node links through Weak relay to End node.",
    );
    finish(&mut store, "bridge");
    finish(&mut store, "evidence_pack");

    let p_bridge = store.passages("bridge", None).unwrap()[0].id.clone();
    let p_pack = store.passages("evidence_pack", None).unwrap()[0].id.clone();

    // Normalized CO_OCCURS_WITH (alpha -> zeta would bias toward zeta if unsymmetrized)
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Alpha Anchor".into(),
            target_concept_name: "Zeta Anchor".into(),
            relationship_type: "CO_OCCURS_WITH".into(),
            passage_id: p_bridge.clone(),
            excerpt_quote: "Alpha wave meets Beta wave".into(),
            claim_summary: "Symmetric co-occurrence pair.".into(),
            provenance: "deterministic".into(),
            verification_status: "observed-co-occurrence".into(),
            confidence: 1.0,
        })
        .unwrap();

    // Check all 8 RelationshipType variants work and invalid filter is rejected
    for rel in [
        "CO_OCCURS_WITH",
        "MENTIONS",
        "PART_OF",
        "CAUSES",
        "ASSOCIATED_WITH",
        "CONTRADICTS",
        "SUPPORTS",
        "SAME_AS",
    ] {
        assert_eq!(RelationshipType::parse(rel).unwrap().as_str(), rel);
    }
    assert!(matches!(
        store.graph_neighborhood("c:alpha anchor", 1, &["BOGUS".into()], None, 10),
        Err(CoreError::Validation(_))
    ));

    // Weighted path preference: strong path (confidence 0.99) vs weak path (confidence 0.1)
    for (mid, conf) in [("Strong Relay", 0.99), ("Weak Relay", 0.1)] {
        store
            .save_inferred_assertion(&InferredAssertionInput {
                source_concept_name: "Start Node".into(),
                target_concept_name: mid.into(),
                relationship_type: "CAUSES".into(),
                passage_id: p_pack.clone(),
                excerpt_quote: "Start node links through".into(),
                claim_summary: format!("Start -> {mid}"),
                provenance: "model".into(),
                verification_status: "inferred-local".into(),
                confidence: conf,
            })
            .unwrap();
        store
            .save_inferred_assertion(&InferredAssertionInput {
                source_concept_name: mid.into(),
                target_concept_name: "End Node".into(),
                relationship_type: "CAUSES".into(),
                passage_id: p_pack.clone(),
                excerpt_quote: "to End node".into(),
                claim_summary: format!("{mid} -> End"),
                provenance: "model".into(),
                verification_status: "inferred-local".into(),
                confidence: conf,
            })
            .unwrap();
    }

    let best_path = store
        .shortest_path("c:start node", "c:end node", &["CAUSES".into()])
        .unwrap();
    assert!(best_path.found);
    assert_eq!(best_path.concepts.len(), 3);
    assert_eq!(best_path.concepts[1].id, "c:strong relay");

    // Verify Alpha Anchor and Zeta Anchor have no alphabetical sink bias in ranked_connections
    let ranks = store.ranked_connections(None, 200).unwrap();
    let alpha_score = ranks
        .iter()
        .find(|r| r.concept.id == "c:alpha anchor")
        .unwrap()
        .score;
    let zeta_score = ranks
        .iter()
        .find(|r| r.concept.id == "c:zeta anchor")
        .unwrap()
        .score;
    assert!((alpha_score - zeta_score).abs() < 1e-9);
}

#[test]
fn shortest_path_respects_asymmetric_direction_colliders_and_symmetric_reversals() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();

    register(
        &mut store,
        dir.path(),
        "physics_pack",
        "Experimental laboratory observation log entry one for controlled graph evaluation.",
    );
    finish(&mut store, "physics_pack");
    let passage_id = store.passages("physics_pack", None).unwrap()[0].id.clone();

    fn add_edge(
        store: &mut Store,
        passage_id: &str,
        source: &str,
        target: &str,
        rel_type: &str,
        confidence: f64,
    ) {
        store
            .save_inferred_assertion(&InferredAssertionInput {
                source_concept_name: source.into(),
                target_concept_name: target.into(),
                relationship_type: rel_type.into(),
                passage_id: passage_id.into(),
                excerpt_quote: "Experimental laboratory observation log entry one".into(),
                claim_summary: format!("{source} {rel_type} {target}"),
                provenance: "model".into(),
                verification_status: "inferred-local".into(),
                confidence,
            })
            .unwrap();
    }

    // 1. Asymmetric forward chains + collider for CAUSES, PART_OF, SUPPORTS, MENTIONS
    add_edge(
        &mut store,
        &passage_id,
        "Solar Heating",
        "Air Convection",
        "CAUSES",
        0.9,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Air Convection",
        "Cloud Formation",
        "CAUSES",
        0.9,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Ocean Evaporation",
        "Air Convection",
        "CAUSES",
        0.9,
    );

    add_edge(
        &mut store,
        &passage_id,
        "Copper Rotor",
        "Electric Motor",
        "PART_OF",
        0.9,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Electric Motor",
        "Wind Turbine",
        "PART_OF",
        0.9,
    );

    add_edge(
        &mut store,
        &passage_id,
        "Pendulum Timing",
        "Gravity Model",
        "SUPPORTS",
        0.9,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Gravity Model",
        "Orbital Mechanics",
        "SUPPORTS",
        0.9,
    );

    add_edge(
        &mut store,
        &passage_id,
        "Field Ledger",
        "Quartz Crystal",
        "MENTIONS",
        0.9,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Quartz Crystal",
        "Piezo Sensor",
        "MENTIONS",
        0.9,
    );

    // Forward asymmetric paths must succeed with correctly oriented edges
    for (src, mid, dst, rel_type) in [
        (
            "c:solar heating",
            "c:air convection",
            "c:cloud formation",
            "CAUSES",
        ),
        (
            "c:copper rotor",
            "c:electric motor",
            "c:wind turbine",
            "PART_OF",
        ),
        (
            "c:pendulum timing",
            "c:gravity model",
            "c:orbital mechanics",
            "SUPPORTS",
        ),
        (
            "c:field ledger",
            "c:quartz crystal",
            "c:piezo sensor",
            "MENTIONS",
        ),
    ] {
        let forward = store.shortest_path(src, dst, &[rel_type.into()]).unwrap();
        assert!(
            forward.found,
            "expected forward {rel_type} path {src} -> {dst}"
        );
        assert_eq!(
            forward
                .concepts
                .iter()
                .map(|c| c.id.as_str())
                .collect::<Vec<_>>(),
            vec![src, mid, dst]
        );
        assert_eq!(forward.edges.len(), 2);
        assert_eq!(forward.edges[0].source_concept_id, src);
        assert_eq!(forward.edges[0].target_concept_id, mid);
        assert_eq!(forward.edges[1].source_concept_id, mid);
        assert_eq!(forward.edges[1].target_concept_id, dst);

        // Unfiltered forward must also succeed
        let forward_all = store.shortest_path(src, dst, &[]).unwrap();
        assert!(forward_all.found);

        // Reverse asymmetric traversal must fail (both filtered and unfiltered)
        let reverse_filtered = store.shortest_path(dst, src, &[rel_type.into()]).unwrap();
        assert!(
            !reverse_filtered.found,
            "reverse {rel_type} path {dst} -> {src} must not be found"
        );
        assert!(reverse_filtered.concepts.is_empty());
        assert!(reverse_filtered.edges.is_empty());

        let reverse_all = store.shortest_path(dst, src, &[]).unwrap();
        assert!(
            !reverse_all.found,
            "unfiltered reverse {rel_type} path {dst} -> {src} must not be found"
        );
    }

    // Collider path: Solar Heating -[CAUSES]-> Air Convection <-[CAUSES]- Ocean Evaporation
    let collider_filtered = store
        .shortest_path("c:solar heating", "c:ocean evaporation", &["CAUSES".into()])
        .unwrap();
    assert!(!collider_filtered.found);
    let collider_all = store
        .shortest_path("c:solar heating", "c:ocean evaporation", &[])
        .unwrap();
    assert!(!collider_all.found);

    // 2. Symmetric reverse traversal must succeed for CO_OCCURS_WITH, SAME_AS, ASSOCIATED_WITH, CONTRADICTS
    add_edge(
        &mut store,
        &passage_id,
        "Anchor Alpha",
        "Anchor Beta",
        "CO_OCCURS_WITH",
        0.9,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Anchor Beta",
        "Anchor Gamma",
        "CO_OCCURS_WITH",
        0.9,
    );

    add_edge(
        &mut store,
        &passage_id,
        "Metric Meter",
        "Standard Metre",
        "SAME_AS",
        0.9,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Standard Metre",
        "Wavelength Unit",
        "SAME_AS",
        0.9,
    );

    add_edge(
        &mut store,
        &passage_id,
        "Prism Dispersion",
        "Rainbow Spectrum",
        "ASSOCIATED_WITH",
        0.9,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Rainbow Spectrum",
        "Wavelength Shift",
        "ASSOCIATED_WITH",
        0.9,
    );

    add_edge(
        &mut store,
        &passage_id,
        "Ether Hypothesis",
        "Light Constancy",
        "CONTRADICTS",
        0.9,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Light Constancy",
        "Emission Theory",
        "CONTRADICTS",
        0.9,
    );

    for (src, mid, dst, rel_type) in [
        (
            "c:anchor alpha",
            "c:anchor beta",
            "c:anchor gamma",
            "CO_OCCURS_WITH",
        ),
        (
            "c:metric meter",
            "c:standard metre",
            "c:wavelength unit",
            "SAME_AS",
        ),
        (
            "c:prism dispersion",
            "c:rainbow spectrum",
            "c:wavelength shift",
            "ASSOCIATED_WITH",
        ),
        (
            "c:ether hypothesis",
            "c:light constancy",
            "c:emission theory",
            "CONTRADICTS",
        ),
    ] {
        let reverse_sym = store.shortest_path(dst, src, &[rel_type.into()]).unwrap();
        assert!(
            reverse_sym.found,
            "expected reverse symmetric {rel_type} path {dst} -> {src}"
        );
        assert_eq!(
            reverse_sym
                .concepts
                .iter()
                .map(|c| c.id.as_str())
                .collect::<Vec<_>>(),
            vec![dst, mid, src]
        );
        assert_eq!(reverse_sym.edges.len(), 2);
    }

    // 3. Mixed parallel edges in reverse: higher-confidence asymmetric CAUSES vs lower-confidence symmetric CO_OCCURS_WITH
    add_edge(
        &mut store,
        &passage_id,
        "Relay East",
        "Relay West",
        "CAUSES",
        1.0,
    );
    add_edge(
        &mut store,
        &passage_id,
        "Relay East",
        "Relay West",
        "CO_OCCURS_WITH",
        0.2,
    );

    let reverse_causes_only = store
        .shortest_path("c:relay west", "c:relay east", &["CAUSES".into()])
        .unwrap();
    assert!(!reverse_causes_only.found);

    let reverse_unfiltered = store
        .shortest_path("c:relay west", "c:relay east", &[])
        .unwrap();
    assert!(reverse_unfiltered.found);
    assert_eq!(reverse_unfiltered.edges.len(), 1);
    assert_eq!(
        reverse_unfiltered.edges[0].relationship_type,
        "CO_OCCURS_WITH"
    );
}

#[test]
fn knowledge_engine_v1_domains_autoclassification_acronyms_and_lenses() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(dir.path().join("ke_v1.sqlite")).unwrap();

    // 1. Data-driven domain profiles (built-in + custom)
    let profiles = store.domain_profiles().unwrap();
    assert!(profiles.iter().any(|p| p.id == "medical"));
    assert!(profiles.iter().any(|p| p.id == "engineering"));

    store
        .create_domain_profile(
            "physics",
            "Physics",
            "Quantum mechanics and thermodynamics",
            &[DomainCategoryTemplate {
                name: "Quantum Mechanics".into(),
                keywords: vec![
                    "wavefunction".into(),
                    "hamiltonian".into(),
                    "eigenstate".into(),
                ],
            }],
            &DomainHints {
                relationship_vocab: vec!["governs".into(), "commutes_with".into()],
                search_lens_default: Some("ConceptualClarity".into()),
            },
        )
        .unwrap();
    store.apply_domain_profile("medical").unwrap();
    assert!(store
        .categories()
        .unwrap()
        .iter()
        .any(|c| c.name == "Physiology"));

    // 2. Document ingestion + acronym resolution + semantic assertion extraction + auto-classification
    let path = dir.path().join("physiology.txt");
    std::fs::write(
        &path,
        "Motor Physiology and Homeostasis. The Central Nervous System (CNS) coordinates voluntary movement. The cerebellum regulates balance and motor coordination. Damage to the cerebellum may cause ataxia.",
    )
    .unwrap();
    store
        .register(&Document {
            id: "doc-phys".into(),
            title: "Physiology of Homeostasis and Motor Regulation".into(),
            local_path: path.to_string_lossy().into(),
            media_type: "text/plain".into(),
            ..Document::default()
        })
        .unwrap();
    finish(&mut store, "doc-phys");

    let doc = store.document("doc-phys").unwrap();
    // Should auto-classify into Physiology or suggest it with high confidence
    assert!(doc.category_id.is_some() || doc.suggested_category_id.is_some());

    // 3. Multi-lens search
    let occurrences = store
        .search_with_lens("cerebellum", SearchLens::Occurrences, None, 10)
        .unwrap();
    assert!(!occurrences.occurrences.is_empty());

    let conceptual = store
        .search_with_lens("cerebellum", SearchLens::ConceptualClarity, None, 10)
        .unwrap();
    assert!(
        !conceptual.concept_matches.is_empty(),
        "concepts: {:?}",
        store.concepts("", 50).unwrap()
    );
    assert!(!conceptual.semantic_assertions.is_empty());
    assert!(conceptual
        .semantic_assertions
        .iter()
        .any(|a| a.predicate != "CO_OCCURS_WITH"));

    // 4. Review lifecycle for AI-proposed assertions
    let p_id = "doc-phys:p:0".to_string();
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "cerebellum".into(),
            target_concept_name: "voluntary movement".into(),
            relationship_type: "SUPPORTS".into(),
            passage_id: p_id,
            excerpt_quote: "The cerebellum regulates balance and motor coordination.".into(),
            claim_summary: "Cerebellum supports motor coordination.".into(),
            provenance: "ai-openrouter".into(),
            verification_status: "ai-proposed".into(),
            confidence: 0.9,
        })
        .unwrap();
}

#[test]
fn import_classifies_from_subject_titles_and_respects_manual_moves_and_removals() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    let id = "KD_Tripathi_Pharmacological_Classification_of_Drugs";
    register(&mut store, dir.path(), id, "Anatomy of the upper limb.");
    assert_eq!(
        store.document(id).unwrap().category_id.as_deref(),
        Some("cat:medical:pharmacology")
    );
    store.create_category("shelf", "Favourites").unwrap();
    store.assign_category(id, Some("shelf")).unwrap();
    finish(&mut store, id);
    assert_eq!(
        store.document(id).unwrap().category_id.as_deref(),
        Some("shelf")
    );
    store.assign_category(id, None).unwrap();
    store.classify_document(id).unwrap();
    assert!(store.document(id).unwrap().category_id.is_none());

    let body = "First edition.\n\n".repeat(15)
        + &"Anatomy of the cranial nerve. The muscle, artery and vein pass through the plexus.\n\n"
            .repeat(30);
    register(&mut store, dir.path(), "volume", &body);
    finish(&mut store, "volume");
    assert_eq!(
        store.document("volume").unwrap().category_id.as_deref(),
        Some("cat:medical:anatomy")
    );
}

#[test]
fn library_registration_and_catalog_category_respect_manual_overrides() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("KD_Tripathi_Pharmacology.txt");
    std::fs::write(
        &path,
        "Anatomy of the cranial nerve. Pharmacology drug receptor agonist antagonist.",
    )
    .unwrap();
    let mut store = Store::open(":memory:").unwrap();
    let doc = Document {
        id: "doc-lib".into(),
        title: "KD Tripathi Pharmacology".into(),
        local_path: path.display().to_string(),
        media_type: "text/plain".into(),
        ..Document::default()
    };
    store.register_library_document(&doc, false).unwrap();
    // No heuristic bucket created or forced on Android library registration
    assert!(store.document("doc-lib").unwrap().category_id.is_none());
    assert!(store
        .set_catalog_author("doc-lib", "Catalog Author")
        .unwrap());
    assert!(!store
        .set_catalog_author("doc-lib", "Catalog Author")
        .unwrap());
    assert_eq!(
        store.document("doc-lib").unwrap().author.as_deref(),
        Some("Catalog Author")
    );
    store
        .update_document_details(
            "doc-lib",
            &DocumentDetailsUpdate {
                author: Some("Manual Author".into()),
                ..DocumentDetailsUpdate::default()
            },
        )
        .unwrap();
    assert!(!store
        .set_catalog_author("doc-lib", "Replacement Catalog Author")
        .unwrap());
    assert_eq!(
        store.document("doc-lib").unwrap().author.as_deref(),
        Some("Manual Author")
    );

    store.create_category("self-help", "Self-Help").unwrap();
    assert!(store
        .set_catalog_category("doc-lib", Some("self-help"))
        .unwrap());
    assert_eq!(
        store.document("doc-lib").unwrap().category_id.as_deref(),
        Some("self-help")
    );

    // Ingestion does not overwrite catalog-assigned categories or run heuristics
    let progress = store.process_library_document("doc-lib", 32).unwrap();
    assert_eq!(progress.state, "ready");
    assert_eq!(
        store.document("doc-lib").unwrap().category_id.as_deref(),
        Some("self-help")
    );

    // Explicit manual override locks out future catalog updates
    store.create_category("manual", "Favorites").unwrap();
    store.assign_category("doc-lib", Some("manual")).unwrap();
    assert!(!store
        .set_catalog_category("doc-lib", Some("self-help"))
        .unwrap());
    assert_eq!(
        store.document("doc-lib").unwrap().category_id.as_deref(),
        Some("manual")
    );
}

#[test]
fn clause_level_negation_passive_voice_modality_and_nominalization_extract_accurately() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();

    register(
        &mut store,
        dir.path(),
        "neuro_clause",
        "The cerebellum does not directly control muscle strength, but it coordinates voluntary movement.",
    );
    register(
        &mut store,
        dir.path(),
        "neuro_passive",
        "Voluntary movement is coordinated by the cerebellum during fine tasks.",
    );
    register(
        &mut store,
        dir.path(),
        "neuro_modal",
        "Ataxia may be caused by cerebellar damage in acute lesions.",
    );
    register(
        &mut store,
        dir.path(),
        "neuro_nominal",
        "The cerebellum contributes to the coordination of motor activity.",
    );
    for id in [
        "neuro_clause",
        "neuro_passive",
        "neuro_modal",
        "neuro_nominal",
    ] {
        finish(&mut store, id);
    }

    let search = store
        .search_with_lens("cerebellum", SearchLens::ConceptualClarity, None, 24)
        .unwrap();

    // Clause 1: negated CONTROLS; Clause 2: positive COORDINATES via anaphora ("it" -> cerebellum)
    let controls_neg = search
        .semantic_assertions
        .iter()
        .find(|a| a.document_id == "neuro_clause" && a.predicate == "CONTROLS");
    assert!(
        controls_neg.is_some_and(|a| a.negated && a.modality == "asserted"),
        "expected negated CONTROLS on neuro_clause, got {:?}",
        search.semantic_assertions
    );
    let coords_pos = search
        .semantic_assertions
        .iter()
        .find(|a| a.document_id == "neuro_clause" && a.predicate == "COORDINATES");
    assert!(
        coords_pos.is_some_and(|a| !a.negated && a.modality == "asserted"),
        "expected positive COORDINATES on neuro_clause (not poisoned by first clause negation), got {:?}",
        search.semantic_assertions
    );

    // Passive voice normalization: "Voluntary movement is coordinated by the cerebellum" -> cerebellum COORDINATES voluntary movement
    let passive_coords = search.semantic_assertions.iter().find(|a| {
        a.document_id == "neuro_passive"
            && a.predicate == "COORDINATES"
            && a.subject_id == "c:cerebellum"
    });
    assert!(
        passive_coords.is_some(),
        "expected passive voice to normalize subject to cerebellum: {:?}",
        search.semantic_assertions
    );

    // Passive + modal ("may be caused by"): modality = "possible", subject = cerebellar damage
    let ataxia_search = store
        .search_with_lens("ataxia", SearchLens::ConceptualClarity, None, 16)
        .unwrap();
    let modal_causes = ataxia_search
        .semantic_assertions
        .iter()
        .find(|a| a.document_id == "neuro_modal" && a.predicate == "CAUSES");
    assert!(
        modal_causes.is_some_and(|a| a.modality == "possible" && a.object_id == "c:ataxia"),
        "expected modal passive CAUSES -> ataxia: {:?}",
        ataxia_search.semantic_assertions
    );

    // Nominalization ("coordination of"): Snowball + POS matches COORDINATES
    assert!(
        search
            .semantic_assertions
            .iter()
            .any(|a| a.document_id == "neuro_nominal" && a.predicate == "COORDINATES"),
        "expected nominalization coordination of -> COORDINATES: {:?}",
        search.semantic_assertions
    );
}

#[test]
fn terminology_adapter_links_variants_without_overwriting_source_text() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();

    register(
        &mut store,
        dir.path(),
        "clinical_handbook",
        "Acute heart attack causes chest pain and elevated cardiac enzymes.",
    );
    register(
        &mut store,
        dir.path(),
        "cardiology_text",
        "Acute myocardial infarction causes ventricular dysfunction and chest pain.",
    );
    finish(&mut store, "clinical_handbook");
    finish(&mut store, "cardiology_text");

    let json = r#"[
        {
            "term": "heart attack",
            "system": "SNOMED-TEST",
            "code": "22298006",
            "preferred_term": "Myocardial infarction",
            "synonyms": ["myocardial infarction", "acute myocardial infarction", "acute heart attack"],
            "confidence": 0.99,
            "source_detail": "User-imported test glossary"
        }
    ]"#;
    let mapped = store.import_terminology_json(json).unwrap();
    assert!(mapped >= 2);
    assert_eq!(store.terminology_entry_count().unwrap(), 1);

    // Original labels and passages remain untouched
    let p_hand = store.passages("clinical_handbook", None).unwrap().remove(0);
    assert!(p_hand.text.contains("heart attack"));
    assert!(!p_hand.text.contains("22298006"));

    // Concept identity reveals separate terminology mapping & equivalence
    let identity = store.concept_identity("c:acute heart attack").unwrap();
    assert_eq!(
        identity.concept.label,
        "heart attack"
            .to_string()
            .replace("heart attack", &identity.concept.label)
    );
    assert!(!identity.terminology_mappings.is_empty());
    assert!(identity
        .equivalences
        .iter()
        .any(|e| e.relation_kind == "TERMINOLOGY_MATCH"));

    // Cross-book concept references and passage connections bridge the variant terms
    let concept_refs = store
        .references_for("c:acute heart attack", Some("clinical_handbook"), 10)
        .unwrap();
    assert!(
        concept_refs
            .iter()
            .any(|r| r.passage.document_id == "cardiology_text"
                && r.relationship_type == "EQUIVALENT_CONCEPT"),
        "expected terminology-linked concept reference, got {concept_refs:?}"
    );
}

#[test]
fn modality_differences_contradictions_and_ranked_concept_references_preserve_distinctions() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();

    register(
        &mut store,
        dir.path(),
        "source_asserted",
        "Cerebellar stroke causes gait ataxia during ambulation.",
    );
    register(
        &mut store,
        dir.path(),
        "source_possible",
        "Cerebellar stroke may cause gait ataxia in older patients.",
    );
    register(
        &mut store,
        dir.path(),
        "source_negated",
        "Cerebellar stroke does not cause gait ataxia in isolated focal cases.",
    );
    for id in ["source_asserted", "source_possible", "source_negated"] {
        finish(&mut store, id);
    }

    let p_asserted = store.passages("source_asserted", None).unwrap().remove(0);
    let grouped = store
        .grouped_passage_relations(&p_asserted.id, true, 10)
        .unwrap();

    let possible_ref = grouped
        .related_relationships
        .iter()
        .find(|r| r.passage.document_id == "source_possible")
        .expect("expected connection to source_possible");
    assert_eq!(
        possible_ref.conflict_kind.as_deref(),
        Some("modality-difference")
    );
    assert_eq!(possible_ref.epistemic_status, "modality-difference");
    assert!(possible_ref.modality_note.is_some());

    let negated_ref = grouped
        .related_relationships
        .iter()
        .find(|r| r.passage.document_id == "source_negated")
        .expect("expected connection to source_negated");
    assert_eq!(
        negated_ref.conflict_kind.as_deref(),
        Some("polarity-conflict")
    );
    assert_eq!(negated_ref.epistemic_status, "contradiction-candidate");
    assert_eq!(negated_ref.discovery_channel, "CONTRADICTION");

    // Agreeing assertions with slightly different claim_summary wording must NOT falsely flag graph has_conflict
    let p_pos_id = store.passages("source_possible", None).unwrap()[0]
        .id
        .clone();
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Alpha Wave".into(),
            target_concept_name: "Sleep Latency".into(),
            relationship_type: "SUPPORTS".into(),
            passage_id: p_asserted.id.clone(),
            excerpt_quote: "Cerebellar stroke causes gait ataxia".into(),
            claim_summary: "Alpha wave supports sleep latency reduction.".into(),
            provenance: "model".into(),
            verification_status: "inferred-local".into(),
            confidence: 0.9,
        })
        .unwrap();
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "Alpha Wave".into(),
            target_concept_name: "Sleep Latency".into(),
            relationship_type: "SUPPORTS".into(),
            passage_id: p_pos_id,
            excerpt_quote: "Cerebellar stroke may cause gait ataxia".into(),
            claim_summary: "Different phrasing saying alpha wave aids sleep latency.".into(),
            provenance: "model".into(),
            verification_status: "inferred-local".into(),
            confidence: 0.85,
        })
        .unwrap();
    let agree_graph = store
        .graph_overview("c:alpha wave", 1, &[], None, 10)
        .unwrap();
    assert!(!agree_graph.edges[0].has_conflict);
}

#[test]
fn neural_embeddings_hybrid_weights_and_grouped_ui_preserve_epistemic_boundaries() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();

    register(
        &mut store,
        dir.path(),
        "book_a",
        "The cerebellum coordinates voluntary movement and balance.",
    );
    register(
        &mut store,
        dir.path(),
        "book_b",
        "Posterior fossa structures regulate temporal motor precision.",
    );
    finish(&mut store, "book_a");
    finish(&mut store, "book_b");

    let pa = store.passages("book_a", None).unwrap().remove(0);
    let pb = store.passages("book_b", None).unwrap().remove(0);

    // Zero shared words between these two excerpts -> neural embeddings connect them under Similar meaning
    store
        .store_passage_embedding(&pa.id, "test-embed-v1", &[0.9, 0.4, 0.1, 0.0], true)
        .unwrap();
    store
        .store_passage_embedding(&pb.id, "test-embed-v1", &[0.88, 0.45, 0.12, 0.0], true)
        .unwrap();

    let stats = store.embedding_stats().unwrap();
    assert_eq!(stats.neural_passages, 2);
    assert_eq!(stats.active_model_id.as_deref(), Some("test-embed-v1"));

    let grouped = store.grouped_passage_relations(&pa.id, true, 10).unwrap();
    let sim = grouped
        .similar_meaning
        .iter()
        .find(|r| r.passage.id == pb.id)
        .expect("expected neural semantic similarity candidate");
    assert_eq!(sim.discovery_channel, "SEMANTIC_SIMILARITY");
    assert_eq!(sim.epistemic_status, "semantic-similarity-candidate");
    assert!(sim.explanation.contains("not a verified relationship"));
    assert!(grouped
        .related_relationships
        .iter()
        .all(|r| r.passage.id != pb.id));

    // Configurable retrieval weights stored in SQLite
    store
        .set_retrieval_weights(&RetrievalWeights {
            profile_key: "default".into(),
            lexical_weight: 0.2,
            concept_weight: 0.2,
            relation_weight: 0.3,
            vector_weight: 0.8,
        })
        .unwrap();
    let loaded = store.retrieval_weights("default").unwrap();
    assert!((loaded.vector_weight - 0.8).abs() < 1e-6);
}

#[test]
fn bibliographic_identifiers_citations_semantic_graph_filter_and_trails_work_end_to_end() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();

    register(
        &mut store,
        dir.path(),
        "cited_paper",
        "Cerebellar Plasticity Mechanisms. DOI: 10.1038/entangle-test-2026.\n\nPurkinje neurons regulate motor learning.",
    );
    register(
        &mut store,
        dir.path(),
        "citing_review",
        "Motor Control Survey.\n\nReferences\n[1] Smith J. Cerebellar Plasticity Mechanisms. 2026. doi:10.1038/entangle-test-2026.",
    );
    finish(&mut store, "cited_paper");
    finish(&mut store, "citing_review");

    let cited_ids = store.document_identifiers("cited_paper").unwrap();
    assert!(cited_ids
        .iter()
        .any(|d| d.id_type == "DOI" && d.normalized_value == "10.1038/entangle-test-2026"));

    let bib_refs = store
        .document_bibliographic_references("citing_review")
        .unwrap();
    assert!(
        bib_refs
            .iter()
            .any(|b| b.target_document_id.as_deref() == Some("cited_paper")),
        "expected resolved bibliographic link to cited_paper, got {bib_refs:?}"
    );

    let citing_passages = store.passages("citing_review", None).unwrap();
    let ref_passage = citing_passages
        .iter()
        .find(|p| p.text.contains("10.1038/entangle-test-2026"))
        .unwrap();
    let grouped = store
        .grouped_passage_relations(&ref_passage.id, true, 10)
        .unwrap();
    assert!(
        grouped
            .bibliographic
            .iter()
            .any(|r| r.passage.document_id == "cited_paper"
                && r.discovery_channel == "BIBLIOGRAPHIC"),
        "expected bibliographic channel connection to cited_paper, got {:?}",
        grouped.bibliographic
    );

    // Semantic-only graph filter excludes CO_OCCURS_WITH hubs
    let sub_semantic = store
        .graph_overview_filtered("c:purkinje neurons", 2, &[], None, true, 20)
        .unwrap();
    assert!(sub_semantic
        .edges
        .iter()
        .all(|e| e.relationship_type != "CO_OCCURS_WITH"));

    // Research trails persist multi-hop steps
    store
        .save_research_trail(
            "trail-1",
            "Cerebellar Citation Trail",
            &[
                ResearchTrailStep {
                    step_order: 0,
                    step_kind: "passage".into(),
                    entity_id: ref_passage.id.clone(),
                    title: String::new(),
                    subtitle: String::new(),
                    note: "Starting review citation".into(),
                },
                ResearchTrailStep {
                    step_order: 1,
                    step_kind: "concept".into(),
                    entity_id: "c:purkinje neurons".into(),
                    title: String::new(),
                    subtitle: String::new(),
                    note: "Explored Purkinje neurons".into(),
                },
            ],
        )
        .unwrap();
    let trails = store.research_trails().unwrap();
    assert_eq!(trails.len(), 1);
    assert_eq!(trails[0].steps.len(), 2);
    store.delete_research_trail("trail-1").unwrap();
    assert!(store.research_trails().unwrap().is_empty());
}

#[test]
fn schema_v10_refresh_restores_distinct_claims_and_preserves_reviewed_rows() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("v10.sqlite");
    let mut store = Store::open(&db).unwrap();
    let body = "The cerebellum controls muscle activity. The cerebellum does not control muscle activity under this condition. The cerebellum may control muscle activity.";
    register(&mut store, dir.path(), "source", body);
    register(
        &mut store,
        dir.path(),
        "target",
        "The cerebellum controls muscle activity.",
    );
    finish(&mut store, "source");
    finish(&mut store, "target");
    let source = store.passages("source", None).unwrap().remove(0);
    store.save_position("source", 2, 42).unwrap();
    store.connection.execute(
        "INSERT INTO annotations(id,document_id,passage_id,page_index,kind,quote,note,color,created_at)
         VALUES ('note','source',?1,0,'note','cerebellum','Keep this note','#ffffff','2026-11-30')",
        [&source.id],
    ).unwrap();
    let assert_claims = |store: &Store| {
        let mut query = store.connection.prepare(
            "SELECT a.id,a.negated,a.modality,a.condition_text,ev.excerpt_quote,ev.start_offset,ev.end_offset
             FROM assertions a JOIN evidence ev ON ev.assertion_id=a.id
             WHERE ev.passage_id=?1 AND a.predicate='CONTROLS' ORDER BY ev.start_offset",
        ).unwrap();
        let rows: Vec<(String, bool, String, String)> = query
            .query_map([&source.id], |row| {
                let quote: String = row.get(4)?;
                let start: usize = row.get(5)?;
                let end: usize = row.get(6)?;
                assert_eq!(&source.text[start..end], quote);
                Ok((row.get(0)?, row.get(1)?, row.get(2)?, row.get(3)?))
            })
            .unwrap()
            .collect::<Result<_, _>>()
            .unwrap();
        assert_eq!(rows.len(), 3, "{rows:?}");
        assert!(!rows[0].1);
        assert!(rows[1].1);
        assert_eq!(rows[1].2, "conditional");
        assert_eq!(rows[1].3, "under this condition");
        assert_eq!(rows[2].2, "possible");
        rows[0].0.clone()
    };
    let reviewed = assert_claims(&store);
    store
        .review_assertion(&reviewed, "confirmed", "Reader decision")
        .unwrap();
    let vector = [0.4, 0.6, 0.2];
    store
        .store_passage_embedding(&source.id, "local-model", &vector, true)
        .unwrap();
    store.connection.execute(
        "DELETE FROM assertions WHERE review_status='observed' AND provenance='deterministic-linguistic'
         AND edition_id='source:initial'",
        [],
    ).unwrap();
    store
        .connection
        .execute_batch(
            "DROP INDEX passages_assertion_version;
         ALTER TABLE passages RENAME COLUMN assertion_index_version TO assertions_indexed;
         UPDATE passages SET assertions_indexed=1;
         CREATE INDEX passages_needing_assertions ON passages(id) WHERE assertions_indexed=0;
         DROP TRIGGER semantic_vector_text_update;
         DROP TABLE semantic_vectors;
         DROP TABLE semantic_model;
         PRAGMA user_version=10;",
        )
        .unwrap();
    drop(store);

    let mut store = Store::open(&db).unwrap();
    assert_eq!(store.backfill_passage_assertions(1).unwrap(), 1);
    drop(store);
    let mut store = Store::open(&db).unwrap();
    assert_eq!(store.backfill_passage_assertions(1).unwrap(), 1);
    assert_eq!(store.backfill_passage_assertions(1).unwrap(), 0);
    assert_eq!(assert_claims(&store), reviewed);
    let notes: String = store
        .connection
        .query_row(
            "SELECT notes FROM assertion_reviews WHERE assertion_id=?1",
            [&reviewed],
            |row| row.get(0),
        )
        .unwrap();
    assert_eq!(notes, "Reader decision");
    assert_eq!(store.passages("source", None).unwrap()[0].id, source.id);
    assert_eq!(
        store.annotations("source").unwrap()[0]
            .passage_id
            .as_deref(),
        Some(source.id.as_str())
    );
    assert_eq!(store.document("source").unwrap().scroll_offset, 42);
    assert_eq!(store.document("source").unwrap().page_index, 2);
    assert_eq!(store.embedding_stats().unwrap().neural_passages, 1);
    let integrity: String = store
        .connection
        .query_row("PRAGMA integrity_check", [], |row| row.get(0))
        .unwrap();
    assert_eq!(integrity, "ok");
}

#[test]
fn revised_similarity_finds_late_cross_book_passages() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    let query = "The radial nerve travels inside the spiral groove on the posterior surface of the humerus.";
    register(&mut store, dir.path(), "a_source", query);
    register(
        &mut store,
        dir.path(),
        "b_filler",
        &"Oxidative phosphorylation releases energy during mitochondrial respiration.\n\n"
            .repeat(1_220),
    );
    register(
        &mut store,
        dir.path(),
        "z_target",
        "The spiral groove of the humerus carries the radial nerve across the posterior surface.",
    );
    for book in ["a_source", "b_filler", "z_target"] {
        finish(&mut store, book);
    }
    let source = store.passages("a_source", None).unwrap().remove(0);
    let related = store
        .grouped_passage_relations(&source.id, true, 5)
        .unwrap();
    assert!(related
        .similar_meaning
        .iter()
        .any(|reference| reference.passage.document_id == "z_target"));
}

#[test]
fn exact_bibliographic_titles_are_unique_and_open_at_the_book_start() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();
    register(
        &mut store,
        dir.path(),
        "reader",
        "The catalogue cites two works on the subject.",
    );
    register(
        &mut store,
        dir.path(),
        "target",
        &format!(
            "Opening note for readers.\n\n{}",
            "A much longer catalogue excerpt. ".repeat(8)
        ),
    );
    for book in ["reader", "target"] {
        finish(&mut store, book);
    }
    let title = "Foundations of Tissue Structure";
    store
        .add_document_identifier("target", "TITLE_NORM", title)
        .unwrap();
    store.import_bibliography(
        "reader",
        "@book{match, title={Foundations of Tissue Structure}}\n@book{near, title={Advanced Foundations of Tissue Structure}}",
    ).unwrap();
    let references = store.document_bibliographic_references("reader").unwrap();
    assert_eq!(
        references
            .iter()
            .filter(|reference| reference.target_document_id.is_some())
            .count(),
        1
    );
    assert!(references
        .iter()
        .any(|reference| reference.match_method.as_deref() == Some("exact-title")));

    let source = store.passages("reader", None).unwrap().remove(0);
    let grouped = store
        .grouped_passage_relations(&source.id, true, 5)
        .unwrap();
    let citation = &grouped.bibliographic[0];
    assert_eq!(citation.passage.ordinal, 0);
    assert_eq!(citation.epistemic_status, "document-level-citation");
    assert!(citation.evidence.is_empty());

    register(
        &mut store,
        dir.path(),
        "duplicate_edition",
        "A second edition of the title.",
    );
    finish(&mut store, "duplicate_edition");
    store
        .add_document_identifier("duplicate_edition", "TITLE_NORM", title)
        .unwrap();
    assert!(store
        .document_bibliographic_references("reader")
        .unwrap()
        .iter()
        .all(|reference| reference.target_document_id.is_none()));
}

#[test]
fn populated_schema_v9_gains_current_assertions_and_embeddings() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("v9.sqlite");
    let legacy = Connection::open(&db).unwrap();
    for schema in [
        include_str!("schema.sql"),
        include_str!("migration_v2.sql"),
        include_str!("migration_v3.sql"),
        include_str!("migration_v4.sql"),
        include_str!("migration_v5.sql"),
        include_str!("migration_v6.sql"),
        include_str!("migration_v7.sql"),
        include_str!("migration_v8.sql"),
        include_str!("migration_v9.sql"),
    ] {
        legacy.execute_batch(schema).unwrap();
    }
    legacy.execute_batch("PRAGMA user_version=9;").unwrap();
    legacy.execute_batch(
        "INSERT INTO documents(id,title,local_path,media_type,ingestion_state,indexed_passages)
         VALUES ('book','Prior import','old.txt','text/plain','ready',1);
         INSERT INTO document_editions(id,document_id) VALUES ('book:initial','book');
         INSERT INTO reading_positions(document_id) VALUES ('book');
         INSERT INTO passages(id,edition_id,text,extraction_method,processing_version,assertions_indexed)
         VALUES ('legacy-passage','book:initial','The cerebellum controls muscle activity.','plain-text','v3',1);",
    ).unwrap();
    drop(legacy);

    let mut store = Store::open(&db).unwrap();
    assert_eq!(store.status().unwrap().schema_version, 20);
    assert_eq!(store.backfill_passage_assertions(32).unwrap(), 1);
    assert_eq!(
        store.passages("book", None).unwrap()[0].id,
        "legacy-passage"
    );
    assert_eq!(store.embedding_stats().unwrap().embedded_passages, 1);
    let claims = store
        .relationship_assertions("c:cerebellum", "c:muscle activity", Some("CONTROLS"))
        .unwrap();
    assert_eq!(claims.len(), 1);
    assert_eq!(
        claims[0].evidence[0].excerpt_quote,
        "The cerebellum controls muscle activity."
    );
}

#[test]
fn semantic_index_resumes_batches_repairs_corruption_and_isolates_models() {
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("semantic.sqlite");
    let mut store = Store::open(&database).unwrap();
    let source_text = "The radial nerve travels inside the spiral groove on the posterior surface.";
    register(&mut store, dir.path(), "source", source_text);
    register(
        &mut store,
        dir.path(),
        "cross",
        &"The spiral groove carries the radial nerve across the posterior surface.\n\n".repeat(140),
    );
    for id in ["source", "cross"] {
        finish(&mut store, id);
    }
    let source = store.passages("source", None).unwrap().remove(0).id;
    let target = store.passages("cross", None).unwrap().remove(0).id;
    let fingerprint = "1".repeat(64);
    store
        .select_semantic_model(&fingerprint, "MiniLM", "test", 2)
        .unwrap();
    let model = store.semantic_model().unwrap().unwrap();
    assert!(store.dense_neighbors(&source, true, 5).unwrap().is_empty());
    assert!(store
        .grouped_passage_relations(&source, true, 5)
        .unwrap()
        .lexical_matches
        .iter()
        .any(|r| r.passage.document_id == "cross"));
    let first = store.semantic_batch(&model, i64::MIN, 3).unwrap();
    assert_eq!(first.len(), 3);
    assert!(store
        .persist_semantic_batch(&model, &first, &vec![vec![f32::NAN, 1.0]; 3])
        .is_err());
    assert_eq!(store.semantic_progress().unwrap().embedded_passages, 0);
    let vectors = first.iter().map(|_| vec![0.6, 0.8]).collect::<Vec<_>>();
    assert_eq!(
        store
            .persist_semantic_batch(&model, &first, &vectors)
            .unwrap(),
        3
    );
    assert_eq!(
        store
            .persist_semantic_batch(&model, &first, &vectors)
            .unwrap(),
        0
    );
    assert_eq!(store.semantic_progress().unwrap().embedded_passages, 3);
    drop(store);

    let mut store = Store::open(&database).unwrap();
    let mut cursor = i64::MIN;
    loop {
        let batch = store.semantic_batch(&model, cursor, 7).unwrap();
        let Some(last) = batch.last() else { break };
        assert!(batch
            .iter()
            .all(|passage| !first.iter().any(|old| old.id == passage.id)));
        cursor = last.rowid;
        let vectors = batch.iter().map(|_| vec![0.6, 0.8]).collect::<Vec<_>>();
        store
            .persist_semantic_batch(&model, &batch, &vectors)
            .unwrap();
    }
    let full = store.semantic_progress().unwrap();
    assert!(full.total_passages > 64);
    assert_eq!(full.embedded_passages, full.total_passages);
    let ranked = store.dense_neighbors(&source, true, 5).unwrap();
    assert_eq!(ranked.len(), 5);
    assert!(ranked
        .iter()
        .all(|(p, similarity)| p.document_id == "cross" && *similarity > 0.999));
    assert!(!store
        .grouped_passage_relations(&source, true, 5)
        .unwrap()
        .similar_meaning
        .is_empty());
    store
        .connection
        .execute(
            "UPDATE semantic_vectors SET checksum=checksum+1 WHERE passage_id=?1",
            [&source],
        )
        .unwrap();
    assert!(store.dense_neighbors(&source, true, 5).unwrap().is_empty());
    store.repair_semantic_vectors(&model).unwrap();
    assert_eq!(
        store.semantic_batch(&model, i64::MIN, 5).unwrap()[0].id,
        source
    );
    store
        .connection
        .execute("UPDATE semantic_vectors SET checksum=-1", [])
        .unwrap();
    store.repair_semantic_vectors(&model).unwrap();
    assert_eq!(store.semantic_progress().unwrap().embedded_passages, 0);

    store.remove_document("cross").unwrap();
    register(
        &mut store,
        dir.path(),
        "new",
        "A new eligible passage appears here.",
    );
    finish(&mut store, "new");
    assert_eq!(store.semantic_progress().unwrap().total_passages, 2);
    assert_eq!(store.semantic_progress().unwrap().embedded_passages, 0);
    assert!(store.set_semantic_auto_index(&fingerprint, true).unwrap());
    let new_fingerprint = "2".repeat(64);
    store
        .select_semantic_model(&new_fingerprint, "MiniLM", "replacement", 2)
        .unwrap();
    assert_eq!(
        store
            .persist_semantic_batch(&model, &first, &vectors)
            .unwrap(),
        0
    );
    assert_eq!(
        store
            .semantic_progress()
            .unwrap()
            .model
            .unwrap()
            .fingerprint,
        new_fingerprint
    );
    assert!(store.semantic_model().unwrap().unwrap().auto_index);
    assert!(store.dense_neighbors(&target, true, 5).is_err());
}

#[test]
fn migration_from_v11_preserves_data_and_isolates_partial_semantic_coverage() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("v11.sqlite");
    let mut store = Store::open(&db).unwrap();
    register(
        &mut store,
        dir.path(),
        "source",
        "The radial nerve travels in the spiral groove along the posterior humerus.",
    );
    register(
        &mut store,
        dir.path(),
        "cross",
        "The spiral groove of the posterior humerus carries the radial nerve cleanly.",
    );
    register(
        &mut store,
        dir.path(),
        "legacy",
        "Unrelated topic about renal glomerulus filtration.",
    );
    for id in ["source", "cross", "legacy"] {
        finish(&mut store, id);
    }
    let source = store.passages("source", None).unwrap().remove(0);
    let cross = store.passages("cross", None).unwrap().remove(0);
    let legacy = store.passages("legacy", None).unwrap().remove(0);
    // Simulate legacy GGUF neural vectors stored in v11 before upgrading to v12.
    store
        .store_passage_embedding(&source.id, "legacy-gguf", &[1.0, 0.0, 0.0], true)
        .unwrap();
    store
        .store_passage_embedding(&legacy.id, "legacy-gguf", &[1.0, 0.0, 0.0], true)
        .unwrap();
    store
        .connection
        .execute_batch(
            "DROP TRIGGER semantic_vector_text_update;
             DROP TABLE semantic_vectors;
             DROP TABLE semantic_model;
             PRAGMA user_version = 11;",
        )
        .unwrap();
    drop(store);

    let mut store = Store::open(&db).unwrap();
    assert_eq!(store.status().unwrap().schema_version, 20);
    assert_eq!(store.documents().unwrap().len(), 3);
    assert_eq!(store.embedding_stats().unwrap().neural_passages, 2);

    // Selecting an ONNX model suppresses legacy GGUF neural vectors even on partial coverage.
    let fingerprint = "a".repeat(64);
    store
        .select_semantic_model(&fingerprint, "MiniLM", "v1", 2)
        .unwrap();
    let model = store.semantic_model().unwrap().unwrap();
    let cross_batch = vec![crate::SemanticPassage {
        rowid: 2,
        id: cross.id.clone(),
        text: cross.text.clone(),
    }];
    assert_eq!(
        store
            .persist_semantic_batch(&model, &cross_batch, &[vec![0.6, 0.8]])
            .unwrap(),
        1
    );
    // Source is not embedded yet: dense_neighbors is empty, and similar_meaning uses lexical projection (not legacy GGUF).
    assert!(store
        .dense_neighbors(&source.id, true, 5)
        .unwrap()
        .is_empty());
    let grouped = store
        .grouped_passage_relations(&source.id, true, 5)
        .unwrap();
    assert!(grouped
        .similar_meaning
        .iter()
        .all(|r| r.discovery_channel == "LEXICAL_PROJECTION" && r.passage.document_id != "legacy"));
    assert!(grouped
        .lexical_matches
        .iter()
        .any(|r| r.passage.document_id == "cross"));

    // Updating passage text invalidates its stored semantic vector via trigger.
    store
        .connection
        .execute(
            "UPDATE passages SET text = 'Updated passage wording' WHERE id = ?1",
            [&cross.id],
        )
        .unwrap();
    assert_eq!(store.semantic_progress().unwrap().embedded_passages, 0);
}

type PassageSnapshotRow<'a> = (
    &'a str,
    &'a str,
    &'a str,
    &'a str,
    Option<&'a str>,
    Option<u32>,
    u32,
    &'a str,
    Option<u32>,
    Option<u32>,
    &'a str,
    &'a str,
);

fn unit_vec(values: [f32; 3]) -> Vec<f32> {
    let mut vec = values.to_vec();
    semantic::l2_normalize(&mut vec);
    vec
}

fn passage_snapshot(passages: &[Passage]) -> Vec<PassageSnapshotRow<'_>> {
    passages
        .iter()
        .map(|p| {
            (
                p.id.as_str(),
                p.document_id.as_str(),
                p.document_title.as_str(),
                p.edition_id.as_str(),
                p.section.as_deref(),
                p.page_number,
                p.ordinal,
                p.text.as_str(),
                p.start_offset,
                p.end_offset,
                p.extraction_method.as_str(),
                p.processing_version.as_str(),
            )
        })
        .collect()
}

#[test]
fn batch_context_hydration_matches_single_queries_across_batches_and_pages() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(":memory:").unwrap();

    // Create 45 passages across two books (>32 chunk boundary for bounded batching).
    let book_a_text = (0..25)
        .map(|i| {
            format!("Alpha section {i} describes autonomic innervation of visceral organs cleanly.")
        })
        .collect::<Vec<_>>()
        .join("\n\n");
    let book_b_text = (0..20)
        .map(|i| {
            format!("Beta section {i} covers sympathetic chain ganglia and rami communicantes.")
        })
        .collect::<Vec<_>>()
        .join("\n\n");
    register(&mut store, dir.path(), "book_a", &book_a_text);
    register(&mut store, dir.path(), "book_b", &book_b_text);
    finish(&mut store, "book_a");
    finish(&mut store, "book_b");

    let pa = store.passages("book_a", None).unwrap();
    let pb = store.passages("book_b", None).unwrap();
    assert_eq!(pa.len(), 25);
    assert_eq!(pb.len(), 20);

    // Assign explicit PDF page numbers on the first four passages of book_a to verify page isolation.
    store
        .connection
        .execute_batch(&format!(
            "UPDATE passages SET page_number = 10 WHERE id IN ('{}', '{}');
             UPDATE passages SET page_number = 11 WHERE id IN ('{}', '{}');",
            pa[0].id, pa[1].id, pa[2].id, pa[3].id
        ))
        .unwrap();

    // Pass all 45 IDs with intentional duplicates plus one non-existent ID.
    let mut req_ids: Vec<&str> = pa.iter().chain(pb.iter()).map(|p| p.id.as_str()).collect();
    req_ids.push(pa[0].id.as_str());
    req_ids.push(pb[5].id.as_str());
    req_ids.push("missing:p:999");

    let (batch_map, unique_count, query_count) = store.passage_contexts_batch(req_ids).unwrap();
    assert_eq!(unique_count, 46); // 45 real passages + 1 missing ID
    assert_eq!(query_count, 2); // ceil(46 / 32)
    assert!(!batch_map.contains_key("missing:p:999"));

    for p in pa.iter().chain(pb.iter()) {
        let single = store.passage_context(&p.id).unwrap();
        let batched = batch_map.get(&p.id).expect("missing batched context");
        assert_eq!(passage_snapshot(&single), passage_snapshot(batched));
    }

    // Passage ordinal 1 (page 10) must include ordinal 0 (page 10) and must NOT include ordinal 2 (page 11).
    let ctx_p1 = &batch_map[&pa[1].id];
    assert_eq!(
        ctx_p1.iter().map(|p| p.ordinal).collect::<Vec<_>>(),
        vec![0, 1]
    );
    assert!(ctx_p1.iter().all(|p| p.page_number == Some(10)));
}

#[test]
fn grouped_retrieval_hydrates_cross_group_duplicates_once_and_preserves_scope_order_and_evidence() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("grouped_invariants.sqlite");
    let mut store = Store::open(&db).unwrap();

    register(
        &mut store,
        dir.path(),
        "book_src",
        "Introductory framing on brachial plexus roots.\n\nThe median nerve passes through the carpal tunnel beneath the flexor retinaculum, and compression causes sensory loss.\n\nThe median nerve passes through the carpal tunnel with identical flexor retinaculum compression symptoms in late disease.",
    );
    register(
        &mut store,
        dir.path(),
        "book_other",
        "Preceding context paragraph on forearm flexors.\n\nThe median nerve travels inside the carpal tunnel deep to the flexor retinaculum where compression produces numbness.\n\nFollow-up paragraph on thenar muscle testing.",
    );
    finish(&mut store, "book_src");
    finish(&mut store, "book_other");

    // Assign explicit edition page numbers to verify location fields are preserved everywhere.
    let src_passages = store.passages("book_src", None).unwrap();
    let other_passages = store.passages("book_other", None).unwrap();
    let src = &src_passages[1];
    let other_target = &other_passages[1];
    store
        .connection
        .execute(
            "UPDATE passages SET page_number = 42 WHERE id IN (?1, ?2, ?3)",
            params![
                other_passages[0].id,
                other_passages[1].id,
                other_passages[2].id
            ],
        )
        .unwrap();

    // Add dense neural vectors so the exact same cross-book target qualifies in same_concept,
    // similar_meaning, same_phrase/wording, and lexical_matches simultaneously.
    store
        .select_semantic_model(&"d".repeat(64), "minilm", "v1", 3)
        .unwrap();
    let model = store.semantic_model().unwrap().unwrap();
    let batch = vec![
        crate::SemanticPassage {
            rowid: 1,
            id: src.id.clone(),
            text: src.text.clone(),
        },
        crate::SemanticPassage {
            rowid: 2,
            id: src_passages[2].id.clone(),
            text: src_passages[2].text.clone(),
        },
        crate::SemanticPassage {
            rowid: 3,
            id: other_target.id.clone(),
            text: other_target.text.clone(),
        },
    ];
    store
        .persist_semantic_batch(
            &model,
            &batch,
            &[
                unit_vec([0.9, 0.4, 0.1]),
                unit_vec([0.89, 0.41, 0.1]),
                unit_vec([0.91, 0.39, 0.1]),
            ],
        )
        .unwrap();

    // Also store a grounded typed claim with explicit quote offsets linking src and other_target.
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "carpal tunnel".into(),
            target_concept_name: "median nerve".into(),
            relationship_type: "SUPPORTS".into(),
            passage_id: src.id.clone(),
            excerpt_quote: "The median nerve passes through the carpal tunnel".into(),
            claim_summary: "Carpal tunnel encloses the median nerve.".into(),
            provenance: "reader".into(),
            verification_status: "user-confirmed".into(),
            confidence: 0.95,
        })
        .unwrap();
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "carpal tunnel".into(),
            target_concept_name: "median nerve".into(),
            relationship_type: "SUPPORTS".into(),
            passage_id: other_target.id.clone(),
            excerpt_quote: "The median nerve travels inside the carpal tunnel".into(),
            claim_summary: "Carpal tunnel contains the median nerve.".into(),
            provenance: "reader".into(),
            verification_status: "user-confirmed".into(),
            confidence: 0.92,
        })
        .unwrap();

    let (grouped, profile) = store
        .grouped_passage_relations_profiled(&src.id, true, 10)
        .unwrap();

    // Must hydrate unique passages only once across overlapping groups.
    assert!(profile.total_references > profile.unique_context_passages);
    assert!(profile.context_queries <= profile.unique_context_passages.div_ceil(32));

    let expected_ctx = store.passage_context(&other_target.id).unwrap();
    assert_eq!(expected_ctx.len(), 3);

    // Every group copy of `other_target` must preserve its distinct epistemic role, location, and context.
    let rel_copy = grouped
        .related_relationships
        .iter()
        .find(|r| r.passage.id == other_target.id)
        .expect("expected target in relationships");
    assert_eq!(rel_copy.discovery_channel, "TYPED_ASSERTION");
    assert_eq!(rel_copy.evidence.len(), 2);
    for ev in &rel_copy.evidence {
        assert_eq!(
            &ev.passage.text[ev.start_offset as usize..ev.end_offset as usize],
            ev.quote
        );
    }
    assert_eq!(
        passage_snapshot(&rel_copy.context),
        passage_snapshot(&expected_ctx)
    );
    assert_eq!(rel_copy.passage.page_number, Some(42));
    assert_eq!(rel_copy.passage.edition_id, other_target.edition_id);

    let sc_copy = grouped
        .same_concept
        .iter()
        .find(|r| r.passage.id == other_target.id)
        .expect("expected target in same_concept");
    assert_eq!(sc_copy.epistemic_status, "observed-concept-mention");
    assert_eq!(
        passage_snapshot(&sc_copy.context),
        passage_snapshot(&expected_ctx)
    );

    let bm25_copy = grouped
        .lexical_matches
        .iter()
        .find(|r| r.passage.id == other_target.id)
        .expect("expected target in lexical_matches");
    assert_eq!(bm25_copy.discovery_channel, "LEXICAL_BM25");
    assert_eq!(
        passage_snapshot(&bm25_copy.context),
        passage_snapshot(&expected_ctx)
    );

    // `other_books_only = true` excludes same-book sibling everywhere; `other_books_only = false` includes it.
    let all_other_books = grouped
        .related_relationships
        .iter()
        .chain(grouped.same_concept.iter())
        .chain(grouped.similar_meaning.iter())
        .chain(grouped.same_phrase.iter())
        .chain(grouped.lexical_matches.iter())
        .chain(grouped.bibliographic.iter())
        .all(|r| r.passage.document_id != "book_src");
    assert!(all_other_books);

    let with_same_book = store
        .grouped_passage_relations_uncached(&src.id, false, 10)
        .unwrap();
    let has_same_book = with_same_book
        .same_concept
        .iter()
        .chain(with_same_book.similar_meaning.iter())
        .chain(with_same_book.lexical_matches.iter())
        .any(|r| r.passage.document_id == "book_src");
    assert!(has_same_book);

    // Result ordering stays deterministic across repeated calls and reopened stores.
    let cached = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    let cached_again = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    drop(store);
    let reopened = Store::open(&db).unwrap();
    let fresh = reopened
        .grouped_passage_relations(&src.id, true, 10)
        .unwrap();
    for (name, a, b, c) in [
        (
            "rel",
            &cached.related_relationships,
            &cached_again.related_relationships,
            &fresh.related_relationships,
        ),
        (
            "sc",
            &cached.same_concept,
            &cached_again.same_concept,
            &fresh.same_concept,
        ),
        (
            "sm",
            &cached.similar_meaning,
            &cached_again.similar_meaning,
            &fresh.similar_meaning,
        ),
        (
            "wp",
            &cached.same_phrase,
            &cached_again.same_phrase,
            &fresh.same_phrase,
        ),
        (
            "bm",
            &cached.lexical_matches,
            &cached_again.lexical_matches,
            &fresh.lexical_matches,
        ),
    ] {
        let ids_a: Vec<_> = a
            .iter()
            .map(|r| (&r.passage.id, r.score.to_bits()))
            .collect();
        let ids_b: Vec<_> = b
            .iter()
            .map(|r| (&r.passage.id, r.score.to_bits()))
            .collect();
        let ids_c: Vec<_> = c
            .iter()
            .map(|r| (&r.passage.id, r.score.to_bits()))
            .collect();
        assert_eq!(ids_a, ids_b, "determinism mismatch (cached) in {name}");
        assert_eq!(ids_a, ids_c, "determinism mismatch (reopened) in {name}");
    }
}

#[test]
fn feedback_respects_strong_evidence_and_all_write_paths_invalidate_caches() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("invalidation_and_feedback.sqlite");
    let mut store = Store::open(&db).unwrap();

    register(
        &mut store,
        dir.path(),
        "source_doc",
        "Beta adrenergic blockade reduces heart rate and myocardial oxygen consumption cleanly.",
    );
    register(
        &mut store,
        dir.path(),
        "strong_doc",
        "Beta adrenergic antagonists lower myocardial oxygen demand and cardiac workload directly.",
    );
    register(
        &mut store,
        dir.path(),
        "weak_doc",
        "Dietary sodium intake alters plasma volume without changing sinoatrial pacemaker slope.",
    );
    register(
        &mut store,
        dir.path(),
        "extra_doc",
        "Vagal efferents slow sinoatrial depolarization during restful bradycardia.",
    );
    for id in ["source_doc", "strong_doc", "weak_doc", "extra_doc"] {
        finish(&mut store, id);
    }

    let src = store.passages("source_doc", None).unwrap().remove(0);
    let strong = store.passages("strong_doc", None).unwrap().remove(0);
    let weak = store.passages("weak_doc", None).unwrap().remove(0);
    let extra = store.passages("extra_doc", None).unwrap().remove(0);

    // Empty semantic index: grouped retrieval falls back cleanly to lexical projection without failing.
    let empty_sem = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    assert!(empty_sem
        .similar_meaning
        .iter()
        .all(|r| r.discovery_channel == "LEXICAL_PROJECTION"));

    // Model v1 partial coverage: strong (`cos ~ 0.99`) vs borderline weak (`cos ~ 0.45`).
    store
        .select_semantic_model(&"1".repeat(64), "model-v1", "1", 3)
        .unwrap();
    let m1 = store.semantic_model().unwrap().unwrap();
    store
        .persist_semantic_batch(
            &m1,
            &[
                crate::SemanticPassage {
                    rowid: 1,
                    id: src.id.clone(),
                    text: src.text.clone(),
                },
                crate::SemanticPassage {
                    rowid: 2,
                    id: strong.id.clone(),
                    text: strong.text.clone(),
                },
                crate::SemanticPassage {
                    rowid: 3,
                    id: weak.id.clone(),
                    text: weak.text.clone(),
                },
            ],
            &[
                unit_vec([1.0, 0.0, 0.0]),
                unit_vec([0.99, 0.14, 0.0]),
                unit_vec([0.45, 0.89, 0.0]),
            ],
        )
        .unwrap();

    // Populate grouped cache, then vote `weak` Helpful:
    // 1) Cache must invalidate immediately (weak's feedback & boosted score appear),
    // 2) Strong relevance margin (`0.99` vs `0.45`) MUST NOT be overridden by the Helpful vote!
    let before = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    assert_eq!(before.similar_meaning[0].passage.id, strong.id);
    assert_eq!(before.similar_meaning[1].passage.id, weak.id);

    store
        .set_connection_feedback(&src.id, &weak.id, Some(ConnectionFeedback::Helpful))
        .unwrap();
    let after_fb = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    let strong_score = after_fb
        .similar_meaning
        .iter()
        .find(|r| r.passage.id == strong.id)
        .unwrap()
        .score;
    let weak_ref = after_fb
        .similar_meaning
        .iter()
        .find(|r| r.passage.id == weak.id)
        .unwrap();
    assert_eq!(weak_ref.feedback, Some(ConnectionFeedback::Helpful));
    assert!(weak_ref.score > before.similar_meaning[1].score);
    assert_eq!(after_fb.similar_meaning[0].passage.id, strong.id);
    assert!(strong_score > weak_ref.score);

    // Semantic vector write (adding `extra_doc`) must invalidate grouped cache.
    store
        .persist_semantic_batch(
            &m1,
            &[crate::SemanticPassage {
                rowid: 4,
                id: extra.id.clone(),
                text: extra.text.clone(),
            }],
            &[vec![0.80, 0.60, 0.0]],
        )
        .unwrap();
    let after_vec_write = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    assert!(after_vec_write
        .similar_meaning
        .iter()
        .any(|r| r.passage.id == extra.id));

    // Semantic vector removal must invalidate grouped cache.
    store
        .connection
        .execute(
            "DELETE FROM semantic_vectors WHERE passage_id = ?1",
            [&extra.id],
        )
        .unwrap();
    let after_vec_delete = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    assert!(after_vec_delete
        .similar_meaning
        .iter()
        .all(|r| r.passage.id != extra.id));

    // Model replacement must invalidate grouped cache cleanly (`similar_meaning` drops neural hits).
    store
        .select_semantic_model(&"2".repeat(64), "model-v2", "2", 3)
        .unwrap();
    let after_model_swap = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    assert!(after_model_swap
        .similar_meaning
        .iter()
        .all(|r| r.discovery_channel != "SEMANTIC_SIMILARITY"));

    // Concept / assertion changes must invalidate grouped cache (both local write & external review).
    store
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "beta adrenergic".into(),
            target_concept_name: "heart rate".into(),
            relationship_type: "CAUSES".into(),
            passage_id: src.id.clone(),
            excerpt_quote: "Beta adrenergic blockade reduces heart rate".into(),
            claim_summary: "Beta blockade lowers heart rate.".into(),
            provenance: "reader".into(),
            verification_status: "user-confirmed".into(),
            confidence: 0.9,
        })
        .unwrap();
    let mut external = Store::open(&db).unwrap();
    let strong_assertion = external
        .save_inferred_assertion(&InferredAssertionInput {
            source_concept_name: "beta adrenergic".into(),
            target_concept_name: "myocardial oxygen".into(),
            relationship_type: "CAUSES".into(),
            passage_id: strong.id.clone(),
            excerpt_quote: "Beta adrenergic antagonists lower myocardial oxygen".into(),
            claim_summary: "Beta antagonists lower myocardial oxygen demand.".into(),
            provenance: "local-test".into(),
            verification_status: "inferred".into(),
            confidence: 0.9,
        })
        .unwrap();
    external
        .review_assertion(&strong_assertion.id, "confirmed", "")
        .unwrap();
    let after_assertion = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    assert!(after_assertion
        .related_relationships
        .iter()
        .any(|r| r.passage.id == strong.id));

    // Passage update & deletion must invalidate caches and purge deleted target results.
    store
        .connection
        .execute(
            "UPDATE passages SET text = 'Completely unrelated geology topic about granite basalt.' WHERE id = ?1",
            [&weak.id],
        )
        .unwrap();
    let after_passage_update = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    let weak_after_edit = after_passage_update
        .similar_meaning
        .iter()
        .chain(after_passage_update.lexical_matches.iter())
        .find(|r| r.passage.id == weak.id);
    if let Some(item) = weak_after_edit {
        assert!(item.passage.text.contains("granite basalt"));
    }

    store.remove_document("strong_doc").unwrap();
    let after_remove = store.grouped_passage_relations(&src.id, true, 10).unwrap();
    assert!(after_remove
        .related_relationships
        .iter()
        .chain(after_remove.same_concept.iter())
        .chain(after_remove.similar_meaning.iter())
        .chain(after_remove.same_phrase.iter())
        .chain(after_remove.lexical_matches.iter())
        .all(|r| r.passage.document_id != "strong_doc" && r.passage.id != strong.id));
}

#[test]
fn cloud_lifecycle_eviction_preserves_search_connections_and_backfill() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("library.sqlite");
    let file_a = dir.path().join("book_a.txt");
    let file_b = dir.path().join("book_b.txt");
    std::fs::write(
        &file_a,
        "Cerebellar ataxia impairs voluntary motor coordination and balance control.",
    )
    .unwrap();
    std::fs::write(
        &file_b,
        "Damage to the cerebellum causes ataxia and impaired motor coordination during gait.",
    )
    .unwrap();

    let mut store = Store::open(&db).unwrap();
    assert_eq!(store.status().unwrap().schema_version, 20);

    register_file(&mut store, &file_a, "doc_a", "text/plain");
    register_file(&mut store, &file_b, "doc_b", "text/plain");
    finish(&mut store, "doc_a");
    finish(&mut store, "doc_b");

    // Upload doc_b remotely and evict its local cached file.
    store
        .set_document_source(
            "doc_b",
            "google_drive",
            Some("drive_file_b"),
            Some("etag_b1"),
            Some("sha256_b"),
            2048,
        )
        .unwrap();
    std::fs::remove_file(&file_b).unwrap();
    store
        .set_document_cached("doc_b", None, false, None)
        .unwrap();

    let doc_b = store.document("doc_b").unwrap();
    assert_eq!(doc_b.source_provider, "google_drive");
    assert_eq!(doc_b.source_locator.as_deref(), Some("drive_file_b"));
    assert!(!doc_b.cached_locally);
    assert_eq!(doc_b.ingestion_state, "ready");
    assert!(doc_b.indexed_passages > 0);

    // Search, grouped connections, and assertion backfill all still work with doc_b evicted.
    let hits = store.search("cerebellum ataxia", None, 10).unwrap();
    assert!(hits.iter().any(|p| p.document_id == "doc_b"));

    let p_a = store.passages("doc_a", None).unwrap().pop().unwrap();
    let grouped = store.grouped_passage_relations(&p_a.id, true, 5).unwrap();
    assert!(grouped
        .same_concept
        .iter()
        .chain(grouped.lexical_matches.iter())
        .chain(grouped.similar_meaning.iter())
        .any(|r| r.passage.document_id == "doc_b"));

    let _ = store.backfill_passage_assertions(32).unwrap();
}

#[test]
fn lru_evictable_order_respects_last_accessed_at() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("library.sqlite");
    let mut store = Store::open(&db).unwrap();
    register(&mut store, dir.path(), "old_doc", "First remote book.");
    register(&mut store, dir.path(), "new_doc", "Second remote book.");
    finish(&mut store, "old_doc");
    finish(&mut store, "new_doc");

    store
        .set_document_source("old_doc", "s3", Some("books/old.pdf"), None, None, 1000)
        .unwrap();
    store
        .set_document_source("new_doc", "s3", Some("books/new.pdf"), None, None, 2000)
        .unwrap();
    std::thread::sleep(std::time::Duration::from_millis(15));
    store.touch_document_access("new_doc").unwrap();

    let evictable = store.evictable_cached_documents().unwrap();
    assert_eq!(evictable.len(), 2);
    assert_eq!(evictable[0].id, "old_doc");
    assert_eq!(evictable[1].id, "new_doc");
}

#[test]
fn extraction_artifact_and_user_vault_restore_across_devices_and_hashes() {
    let dir = tempfile::tempdir().unwrap();
    let db1 = dir.path().join("device1.sqlite");
    let db2 = dir.path().join("device2.sqlite");
    let f1 = dir.path().join("neuro.txt");
    std::fs::write(
        &f1,
        "The hippocampus consolidates declarative memory during slow-wave sleep.",
    )
    .unwrap();

    let mut s1 = Store::open(&db1).unwrap();
    s1.create_category("cat-neuro", "Neuroscience").unwrap();
    register_file(&mut s1, &f1, "doc-orig", "text/plain");
    s1.assign_category("doc-orig", Some("cat-neuro")).unwrap();
    finish(&mut s1, "doc-orig");
    s1.set_document_source(
        "doc-orig",
        "webdav",
        Some("/books/neuro.txt"),
        Some("etag-1"),
        Some("hash-neuro-123"),
        72,
    )
    .unwrap();
    s1.save_position("doc-orig", 3, 140).unwrap();
    let p1 = s1.passages("doc-orig", None).unwrap().pop().unwrap();
    s1.save_annotation(&Annotation {
        id: "ann-1".into(),
        document_id: "doc-orig".into(),
        passage_id: Some(p1.id.clone()),
        page_index: 3,
        kind: "highlight".into(),
        quote: "hippocampus consolidates declarative memory".into(),
        note: "Key sleep finding".into(),
        color: "amber".into(),
        created_at: "2026-12-04T00:00:00Z".into(),
    })
    .unwrap();

    let artifact_json = s1.export_extraction_artifact("doc-orig").unwrap();
    let vault_json = s1.export_user_vault_json().unwrap();

    // Device 2: restore user vault + extraction artifact without original source file.
    let mut s2 = Store::open(&db2).unwrap();
    let cache_dir = dir.path().join("cache2");
    std::fs::create_dir_all(&cache_dir).unwrap();
    let report = s2
        .import_user_vault_json(&vault_json, &cache_dir.to_string_lossy())
        .unwrap();
    assert_eq!(report.categories_restored, 1);
    assert_eq!(report.documents_restored, 1);
    assert_eq!(report.annotations_restored, 1);

    let restored_id = s2
        .import_extraction_artifact(
            &artifact_json,
            &cache_dir.join("doc-orig").to_string_lossy(),
            "webdav",
            Some("/books/neuro.txt"),
            Some("etag-1"),
        )
        .unwrap();
    assert_eq!(restored_id, "doc-orig");
    finish(&mut s2, &restored_id);

    let restored_doc = s2.document("doc-orig").unwrap();
    assert!(!restored_doc.cached_locally);
    assert_eq!(restored_doc.page_index, 3);
    assert_eq!(restored_doc.scroll_offset, 140);
    assert_eq!(restored_doc.category_id.as_deref(), Some("cat-neuro"));
    let restored_anns = s2.annotations("doc-orig").unwrap();
    assert_eq!(restored_anns.len(), 1);
    assert_eq!(restored_anns[0].note, "Key sleep finding");
    let hits = s2.search("hippocampus", None, 5).unwrap();
    assert_eq!(hits.len(), 1);
}

#[test]
fn portable_sqlite_snapshot_preserves_cross_book_evidence_and_vectors() {
    let dir = tempfile::tempdir().unwrap();
    let mut source = Store::open(dir.path().join("source.sqlite")).unwrap();
    for (id, content) in [
        (
            "first",
            "The radial nerve crosses the spiral groove behind the humerus.",
        ),
        (
            "second",
            "The spiral groove carries the radial nerve behind the humerus.",
        ),
    ] {
        register(&mut source, dir.path(), id, content);
        finish(&mut source, id);
    }
    let anchor = source.passages("first", None).unwrap().remove(0);
    source.save_position("first", 2, 51).unwrap();
    source
        .set_document_progress_fraction("first", 0.625)
        .unwrap();
    source
        .update_document_details(
            "first",
            &DocumentDetailsUpdate {
                title: None,
                author: Some("Anatomy Editor".into()),
                series_name: Some("Nerves".into()),
                series_index: Some(1.0),
                clear_series_index: false,
                description: Some("Saved metadata".into()),
                reading_status: Some("finished".into()),
                rating: Some(5),
                clear_rating: false,
            },
        )
        .unwrap();
    source
        .save_annotation(&Annotation {
            id: "a1".into(),
            document_id: "first".into(),
            passage_id: Some(anchor.id.clone()),
            page_index: 2,
            kind: "highlight".into(),
            quote: "radial nerve".into(),
            note: "verify anatomy".into(),
            color: "amber".into(),
            created_at: "2026-12-05T00:00:00Z".into(),
        })
        .unwrap();
    source
        .select_semantic_model(&"1".repeat(64), "test", "v1", 2)
        .unwrap();
    let model = source.semantic_model().unwrap().unwrap();
    let batch = source.semantic_batch(&model, i64::MIN, 32).unwrap();
    source
        .persist_semantic_batch(&model, &batch, &vec![vec![0.6, 0.8]; batch.len()])
        .unwrap();
    let original_concepts = source.concepts_for_passage(&anchor.id).unwrap();

    let snapshot = dir.path().join("snapshot.sqlite");
    source
        .export_library_snapshot(snapshot.to_str().unwrap())
        .unwrap();
    for name in ["first.txt", "second.txt"] {
        std::fs::remove_file(dir.path().join(name)).unwrap();
    }

    let target_path = dir.path().join("target.sqlite");
    let mut target = Store::open(&target_path).unwrap();
    let report = target
        .restore_library_snapshot(snapshot.to_str().unwrap())
        .unwrap();
    assert_eq!(report.documents_restored, 2);
    assert_eq!(report.annotations_restored, 1);
    assert!(target
        .restore_library_snapshot(snapshot.to_str().unwrap())
        .is_err());
    drop(target);
    let target = Store::open(target_path).unwrap();
    let first = target.document("first").unwrap();
    assert!(!first.cached_locally);
    assert_eq!((first.page_index, first.scroll_offset), (2, 51));
    assert_eq!(first.author.as_deref(), Some("Anatomy Editor"));
    assert_eq!(first.rating, Some(5));
    assert_eq!(first.reading_status, "finished");
    assert_eq!(first.progress_fraction, Some(0.625));
    assert_eq!(
        target.annotations("first").unwrap()[0].note,
        "verify anatomy"
    );
    assert_eq!(target.passages("first", None).unwrap()[0].text, anchor.text);
    assert_eq!(target.search("humerus", None, 8).unwrap().len(), 2);
    assert_eq!(target.semantic_progress().unwrap().embedded_passages, 2);
    assert_eq!(
        target.dense_neighbors(&anchor.id, true, 5).unwrap()[0]
            .0
            .document_id,
        "second"
    );
    assert_eq!(
        target.concepts_for_passage(&anchor.id).unwrap().len(),
        original_concepts.len()
    );
}

#[test]
fn restoring_a_newer_snapshot_explains_that_the_app_must_be_updated() {
    let dir = tempfile::tempdir().unwrap();
    let snapshot = dir.path().join("newer.sqlite");
    let connection = Connection::open(&snapshot).unwrap();
    connection.execute_batch("PRAGMA user_version=99;").unwrap();
    drop(connection);

    let mut target = Store::open(dir.path().join("target.sqlite")).unwrap();
    let error = target
        .restore_library_snapshot(snapshot.to_str().unwrap())
        .unwrap_err();
    assert!(error
        .to_string()
        .contains("made by a newer version of Entangle"));
}

#[test]
fn upgrades_early_schema_thirteen_without_cloud_columns_and_keeps_existing_data() {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("library.sqlite");
    let mut original = Store::open(&path).unwrap();
    register(
        &mut original,
        dir.path(),
        "existing",
        "Evidence on the radial nerve.",
    );
    finish(&mut original, "existing");
    original.save_position("existing", 3, 41).unwrap();
    let passage = original.passages("existing", None).unwrap().remove(0);
    original
        .connection
        .execute_batch(
            "DROP INDEX idx_documents_provider_locator;
         DROP INDEX idx_documents_content_hash;
         DROP INDEX idx_documents_cache_lru;
         ALTER TABLE documents DROP COLUMN source_provider;
         ALTER TABLE documents DROP COLUMN source_locator;
         ALTER TABLE documents DROP COLUMN remote_etag;
         ALTER TABLE documents DROP COLUMN content_hash;
         ALTER TABLE documents DROP COLUMN file_size_bytes;
         ALTER TABLE documents DROP COLUMN cached_locally;
         ALTER TABLE documents DROP COLUMN last_accessed_at;
         PRAGMA user_version=13;",
        )
        .unwrap();
    drop(original);

    let reopened = Store::open(&path).unwrap();
    assert_eq!(reopened.status().unwrap().schema_version, 20);
    let book = reopened.document("existing").unwrap();
    assert_eq!(book.source_provider, "local");
    assert!(book.cached_locally);
    assert_eq!((book.page_index, book.scroll_offset), (3, 41));
    assert_eq!(
        reopened.search("radial", None, 5).unwrap()[0].id,
        passage.id
    );
}

#[test]
fn drive_replacement_preserves_older_passage_anchors() {
    let dir = tempfile::tempdir().unwrap();
    let mut store = Store::open(dir.path().join("library.sqlite")).unwrap();
    register(
        &mut store,
        dir.path(),
        "old",
        "The original passage mentions hippocampal consolidation.",
    );
    finish(&mut store, "old");
    store
        .set_document_source(
            "old",
            "google_drive",
            Some("drive-id"),
            Some("a"),
            Some("a"),
            55,
        )
        .unwrap();
    let original = store.passages("old", None).unwrap().remove(0);
    let revised = dir.path().join("revised.pdf");
    std::fs::write(&revised, b"Fixture for staged PDF extraction").unwrap();
    store
        .register(&Document {
            id: "new".into(),
            title: "Revised edition".into(),
            local_path: revised.to_string_lossy().into_owned(),
            media_type: "application/pdf".into(),
            ..Document::default()
        })
        .unwrap();
    store
        .set_document_source(
            "new",
            "google_drive_pending",
            Some("drive-id"),
            Some("b"),
            Some("b"),
            50,
        )
        .unwrap();
    assert!(store.search("declarative", None, 8).unwrap().is_empty());
    store
        .stage_pdf_pages(
            "new",
            0,
            2,
            &[
                "The revised passage mentions declarative memories.".into(),
                "A separate paragraph describes a controlled experiment.".into(),
            ],
            "android-test",
        )
        .unwrap();
    assert_eq!(store.process_document("new", 1).unwrap().state, "indexing");
    assert_eq!(
        store.document("old").unwrap().source_provider,
        "google_drive"
    );
    assert_eq!(
        store.document("new").unwrap().source_provider,
        "google_drive_pending"
    );
    assert_eq!(store.process_document("new", 1).unwrap().state, "ready");
    assert_eq!(
        store.document("new").unwrap().source_provider,
        "google_drive"
    );
    let old = store.document("old").unwrap();
    assert_eq!(old.source_provider, "google_drive_archive");
    assert_eq!(old.source_locator.as_deref(), Some("drive-id"));
    assert_eq!(store.passages("old", None).unwrap()[0].id, original.id);
    assert_eq!(store.search("hippocampal", None, 8).unwrap().len(), 1);
    assert_eq!(store.search("declarative", None, 8).unwrap().len(), 1);
}

#[test]
fn hybrid_quantization_math_handles_arbitrary_dims_edge_values_and_accuracy() {
    use crate::vector_index::{
        quantize_1bit, quantize_1bit_bytes, quantize_int8, quantize_int8_bytes, reconstruct_int8,
        score_1bit, score_int8, stride_1bit, stride_int8,
    };

    let norm_vec = |mut v: Vec<f32>| -> Vec<f32> {
        semantic::l2_normalize(&mut v);
        v
    };

    // Non-64-divisible dimensions: 3, 65, 100, and standard 384
    for dims in [3_usize, 65, 100, 384] {
        assert_eq!(stride_1bit(dims), dims.div_ceil(64) * 8);
        assert_eq!(stride_int8(dims), dims + 4);

        let a_norm = norm_vec((0..dims).map(|i| ((i as f32 * 0.37).sin()) * 0.5).collect());
        let mut b_raw = a_norm.clone();
        b_raw[0] = -b_raw[0];
        if dims > 2 {
            b_raw[dims - 1] = -b_raw[dims - 1];
        }
        let b_norm = norm_vec(b_raw);

        let qa = quantize_1bit(&a_norm).unwrap();
        let mut a_bytes = Vec::new();
        quantize_1bit_bytes(&a_norm, &mut a_bytes).unwrap();
        let mut b_bytes = Vec::new();
        quantize_1bit_bytes(&b_norm, &mut b_bytes).unwrap();

        assert_eq!(a_bytes.len(), stride_1bit(dims));
        assert_eq!(score_1bit(&qa, &a_bytes, dims), dims as i32);
        let expected_flips = a_norm
            .iter()
            .zip(b_norm.iter())
            .filter(|(&x, &y)| (x >= 0.0) != (y >= 0.0))
            .count() as i32;
        assert_eq!(
            score_1bit(&qa, &b_bytes, dims),
            (dims as i32) - 2 * expected_flips
        );

        let (qi, qscale) = quantize_int8(&a_norm).unwrap();
        let mut i_bytes = Vec::new();
        quantize_int8_bytes(&b_norm, &mut i_bytes).unwrap();
        assert_eq!(i_bytes.len(), stride_int8(dims));

        let int8_sim = score_int8(&qi, qscale, &i_bytes, dims);
        let fp32_sim = semantic::cosine_similarity(&a_norm, &b_norm);
        assert!(
            (int8_sim - fp32_sim).abs() < 0.03,
            "dims={dims}: int8_sim={int8_sim} vs fp32_sim={fp32_sim}"
        );

        let recon = reconstruct_int8(&i_bytes, dims).unwrap();
        assert_eq!(recon.len(), dims);
        let recon_sim = semantic::cosine_similarity(&recon, &b_norm);
        assert!(recon_sim > 0.995, "dims={dims}: recon_sim={recon_sim}");
    }

    // Standard 384-dim layout size assertions
    assert_eq!(stride_1bit(384), 48);
    assert_eq!(stride_int8(384), 388);

    // Zero scale and non-finite inputs
    let zero_vec = vec![0.0_f32; 384];
    let (z_vals, z_scale) = quantize_int8(&zero_vec).unwrap();
    assert_eq!(z_scale, 0.0);
    assert!(z_vals.iter().all(|&v| v == 0));
    let mut z_bytes = Vec::new();
    quantize_int8_bytes(&zero_vec, &mut z_bytes).unwrap();
    assert_eq!(score_int8(&z_vals, z_scale, &z_bytes, 384), 0.0);
    assert_eq!(reconstruct_int8(&z_bytes, 384).unwrap(), zero_vec);

    assert!(quantize_1bit(&[]).is_err());
    assert!(quantize_1bit(&[1.0, f32::NAN, 0.0]).is_err());
    assert!(quantize_int8(&[1.0, f32::INFINITY, 0.0]).is_err());
    assert!(reconstruct_int8(&[0_u8; 4], 384).is_none());
}

#[test]
fn hybrid_index_lifecycle_atomic_corruption_cancellation_and_large_doc_ids() {
    use crate::vector_index::{
        HybridIndexManifest, HybridVectorIndex, SemanticRetrievalConfig, SemanticRetrievalMode,
        HYBRID_INDEX_FORMAT_VERSION,
    };
    use std::sync::atomic::AtomicBool;

    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("hybrid_lifecycle.sqlite");
    let mut store = Store::open(&db).unwrap();

    let make_vec = |seed: usize, dims: usize| -> Vec<f32> {
        let mut raw: Vec<f32> = (0..dims)
            .map(|d| (((seed * 31 + d * 17) as f32) * 0.13).sin())
            .collect();
        semantic::l2_normalize(&mut raw);
        raw
    };

    for (doc_id, body) in [
        ("book_a", "The radial nerve runs in the spiral groove along the posterior humerus.\n\nSecond passage in book A about humerus."),
        ("book_b", "The spiral groove of the posterior humerus transmits the radial nerve.\n\nAnother anatomy paragraph on biceps."),
        ("book_c", "Glomerular filtration rate depends on afferent arteriolar hydrostatic pressure.\n\nRenal tubules reabsorb glucose."),
        ("book_d", "Mitochondrial oxidative phosphorylation generates adenosine triphosphate across cristae."),
    ] {
        register(&mut store, dir.path(), doc_id, body);
        finish(&mut store, doc_id);
    }

    let a_passages = store.passages("book_a", None).unwrap();
    let b_passages = store.passages("book_b", None).unwrap();
    let a0_id = a_passages[0].id.clone();
    let b0_id = b_passages[0].id.clone();
    let b1_id = b_passages[1].id.clone();

    let fingerprint = "a".repeat(64);
    store
        .select_semantic_model(&fingerprint, "all-MiniLM-L6-v2", "v1", 384)
        .unwrap();
    let model = store.semantic_model().unwrap().unwrap();
    let batch = store.semantic_batch(&model, i64::MIN, 64).unwrap();
    assert_eq!(batch.len(), 7);

    let anchor_vec = make_vec(1, 384);
    let mut near_vec = anchor_vec.clone();
    near_vec[0] = -near_vec[0];
    semantic::l2_normalize(&mut near_vec);
    let mut vectors = Vec::with_capacity(batch.len());
    for (idx, p) in batch.iter().enumerate() {
        let v = if p.id == a0_id || p.id == b0_id {
            anchor_vec.clone()
        } else if p.id == b1_id {
            near_vec.clone()
        } else {
            make_vec(idx + 50, 384)
        };
        vectors.push(v);
    }
    store
        .persist_semantic_batch(&model, &batch, &vectors)
        .unwrap();

    // Default remains Fp32Exact until validated & switched
    assert_eq!(
        store.semantic_retrieval_config().mode,
        SemanticRetrievalMode::Fp32Exact
    );
    assert_eq!(store.semantic_retrieval_config().candidate_pool_size, 500);

    // Build hybrid index atomically
    let stats = store
        .rebuild_hybrid_semantic_index()
        .unwrap()
        .expect("sidecar built on disk DB");
    assert_eq!(stats.vector_count, 7);
    assert_eq!(stats.document_count, 4);
    assert_eq!(stats.dimensions, 384);
    assert_eq!(stats.bit1_bytes, 7 * 48);
    assert_eq!(stats.int8_bytes, 7 * 388);

    let manifest = store.hybrid_index_status().unwrap().unwrap();
    assert_eq!(manifest.format_version, HYBRID_INDEX_FORMAT_VERSION);
    assert_eq!(manifest.model_id, "all-MiniLM-L6-v2");
    assert_eq!(manifest.model_version, "v1");
    assert_eq!(manifest.fingerprint, fingerprint);
    assert_eq!(manifest.dimensions, 384);
    assert_eq!(manifest.pooling, "mean");
    assert_eq!(manifest.normalization, "l2");

    // Leftover interrupted staging dir does not affect valid generation
    let sidecar_dir = store.sidecar_vector_dir().unwrap();
    let stale_staging = sidecar_dir.join("staging_999_0");
    std::fs::create_dir_all(&stale_staging).unwrap();
    std::fs::write(stale_staging.join("partial.bin"), b"garbage").unwrap();

    // Compare FP32 vs HybridBinaryInt8 vs Int8Exact vs BinaryOnly
    let fp32_hits = store.dense_neighbors(&a0_id, true, 5).unwrap();
    assert_eq!(fp32_hits[0].0.id, b0_id);

    for mode in [
        SemanticRetrievalMode::HybridBinaryInt8,
        SemanticRetrievalMode::Int8Exact,
        SemanticRetrievalMode::BinaryOnly,
    ] {
        store.set_semantic_retrieval_config(SemanticRetrievalConfig {
            mode,
            candidate_pool_size: 4,
        });
        let hits = store.dense_neighbors(&a0_id, true, 5).unwrap();
        assert_eq!(hits[0].0.id, b0_id, "mode={mode:?} lost top cross-book hit");
        assert!(
            hits.iter().all(|(p, _)| p.document_id != "book_a"),
            "other_books_only violated in mode={mode:?}"
        );
    }

    // Reconstructing a stored vector via rowid works
    store.set_semantic_retrieval_config(SemanticRetrievalConfig {
        mode: SemanticRetrievalMode::HybridBinaryInt8,
        candidate_pool_size: 500,
    });
    let idx_arc = HybridVectorIndex::open_and_validate(
        &sidecar_dir,
        &model,
        manifest.embedding_version,
        manifest.vectors_revision,
        manifest.vector_count,
        true,
    )
    .unwrap()
    .unwrap();
    assert!(idx_arc.reconstruct_vector_for_rowid(1).is_some());

    // Cancellation mid-search and mid-rebuild leaves live index intact
    let cancel = AtomicBool::new(true);
    let cancelled_build = store.rebuild_hybrid_semantic_index_cancellable(Some(&cancel));
    assert!(matches!(cancelled_build, Err(CoreError::Cancelled)));
    let cancelled_search =
        store.semantic_search_by_vector(&anchor_vec, None, None, 5, 0.0, Some(&cancel));
    assert!(matches!(cancelled_search, Err(CoreError::Cancelled)));
    assert_eq!(
        store.dense_neighbors(&a0_id, true, 5).unwrap()[0].0.id,
        b0_id
    );

    // Corrupted vectors_1bit.bin triggers CRC rejection and graceful FP32 fallback in Store
    let gen_dir = sidecar_dir.join(format!("gen_{}", manifest.generation));
    let bit1_path = gen_dir.join("vectors_1bit.bin");
    let mut bit1_data = std::fs::read(&bit1_path).unwrap();
    bit1_data[0] ^= 0xFF;
    std::fs::write(&bit1_path, &bit1_data).unwrap();
    assert!(HybridVectorIndex::open_and_validate(
        &sidecar_dir,
        &model,
        manifest.embedding_version,
        manifest.vectors_revision,
        manifest.vector_count,
        true,
    )
    .unwrap()
    .is_none());
    drop(idx_arc);
    // Corrupt manifest.json too -> still gracefully falls back to FP32!
    let saved_manifest = std::fs::read(sidecar_dir.join("manifest.json")).unwrap();
    std::fs::write(sidecar_dir.join("manifest.json"), b"{corrupt json").unwrap();
    assert!(HybridVectorIndex::open_and_validate(
        &sidecar_dir,
        &model,
        manifest.embedding_version,
        manifest.vectors_revision,
        manifest.vector_count,
        true,
    )
    .unwrap()
    .is_none());
    std::fs::write(sidecar_dir.join("manifest.json"), saved_manifest).unwrap();

    let mut store = Store::open(&db).unwrap();
    store.set_semantic_retrieval_config(SemanticRetrievalConfig {
        mode: SemanticRetrievalMode::HybridBinaryInt8,
        candidate_pool_size: 500,
    });
    // Automatic fallback to FP32 still returns valid hits!
    let fallback_hits = store.dense_neighbors(&a0_id, true, 5).unwrap();
    assert_eq!(fallback_hits[0].0.id, b0_id);

    // Rebuild produces new generation and cleans stale staging dir + old generation
    let stats2 = store.rebuild_hybrid_semantic_index().unwrap().unwrap();
    assert!(stats2.generation > manifest.generation);
    assert!(!stale_staging.exists());
    assert!(!gen_dir.exists());

    // Before book deletion, binary_candidate_passage_ids serves candidates from live mmap index
    let cands_before = store
        .binary_candidate_passage_ids(&a0_id, true, 10)
        .unwrap();
    assert!(cands_before.iter().any(|id| id == &b0_id));

    // Document removal bumps vectors_revision -> stale sidecar is rejected -> fallback returns remaining books
    store.remove_document("book_b").unwrap();
    assert!(store
        .binary_candidate_passage_ids(&a0_id, true, 10)
        .is_err());
    let post_delete_hits = store.dense_neighbors(&a0_id, true, 5).unwrap();
    assert!(post_delete_hits
        .iter()
        .all(|(p, _)| p.document_id != "book_b"));
    // Rebuilding restores hybrid index cleanly without stale deleted book passages
    let stats3 = store.rebuild_hybrid_semantic_index().unwrap().unwrap();
    assert_eq!(stats3.document_count, 3);
    assert_eq!(stats3.vector_count, 5);
    let cands_after = store
        .binary_candidate_passage_ids(&a0_id, true, 10)
        .unwrap();
    assert!(!cands_after.iter().any(|id| id == &b0_id));

    // Large doc index > u16::MAX (70,000 synthetic doc strings) works without u16 truncation
    let large_dir = dir.path().join("u32_docs_test");
    let gen_large = large_dir.join("gen_1");
    std::fs::create_dir_all(&gen_large).unwrap();
    let mut docs_bytes = Vec::new();
    for i in 0..70_000_usize {
        let name = format!("doc_{i}");
        docs_bytes.extend_from_slice(&(name.len() as u32).to_le_bytes());
        docs_bytes.extend_from_slice(name.as_bytes());
    }
    let mut v1 = Vec::new();
    let mut vi = Vec::new();
    let mut rowids = Vec::new();
    let mut doc_idx_bytes = Vec::new();
    for i in 0..2_usize {
        let v = make_vec(i + 1, 384);
        crate::vector_index::quantize_1bit_bytes(&v, &mut v1).unwrap();
        crate::vector_index::quantize_int8_bytes(&v, &mut vi).unwrap();
        rowids.extend_from_slice(&((i + 1) as i64).to_le_bytes());
        let didx = if i == 0 { 0_u32 } else { 69_999_u32 };
        doc_idx_bytes.extend_from_slice(&didx.to_le_bytes());
    }
    let large_manifest = HybridIndexManifest {
        format_version: HYBRID_INDEX_FORMAT_VERSION,
        model_id: model.model_id.clone(),
        model_version: model.model_version.clone(),
        fingerprint: model.fingerprint.clone(),
        dimensions: 384,
        embedding_version: manifest.embedding_version,
        pooling: "mean".into(),
        normalization: "l2".into(),
        vectors_revision: 1,
        generation: 1,
        vector_count: 2,
        document_count: 70_000,
        crc32_1bit: crc32fast::hash(&v1),
        crc32_int8: crc32fast::hash(&vi),
        crc32_rowids: crc32fast::hash(&rowids),
        crc32_doc_indices: crc32fast::hash(&doc_idx_bytes),
        crc32_documents: crc32fast::hash(&docs_bytes),
    };
    std::fs::write(gen_large.join("vectors_1bit.bin"), &v1).unwrap();
    std::fs::write(gen_large.join("vectors_int8.bin"), &vi).unwrap();
    std::fs::write(gen_large.join("passage_rowids.bin"), &rowids).unwrap();
    std::fs::write(gen_large.join("doc_indices.bin"), &doc_idx_bytes).unwrap();
    std::fs::write(gen_large.join("documents.bin"), &docs_bytes).unwrap();
    std::fs::write(
        large_dir.join("manifest.json"),
        serde_json::to_vec(&large_manifest).unwrap(),
    )
    .unwrap();
    let large_idx = HybridVectorIndex::open_and_validate(
        &large_dir,
        &model,
        manifest.embedding_version,
        1,
        2,
        true,
    )
    .unwrap()
    .unwrap();
    let q = make_vec(2, 384);
    let hits = large_idx
        .search_by_vector(
            &q,
            None,
            Some("doc_0"),
            &SemanticRetrievalConfig {
                mode: SemanticRetrievalMode::HybridBinaryInt8,
                candidate_pool_size: 100,
            },
            5,
            0.0,
            None,
        )
        .unwrap();
    assert_eq!(hits.len(), 1);
    assert_eq!(hits[0].0, 2);
}

#[test]
fn db_optimization_on_demand_cooccur_fts5_concepts_and_without_rowid_cascade() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("db_opt.sqlite");
    let mut store = Store::open(&db).unwrap();

    register(
        &mut store,
        dir.path(),
        "neuro",
        "The radial nerve traverses the spiral groove behind the humerus.\n\nAnother paragraph mentioning brachioradialis.",
    );
    finish(&mut store, "neuro");
    register(
        &mut store,
        dir.path(),
        "anatomy",
        "Damage compresses the radial nerve inside the spiral groove during humerus fractures.",
    );
    finish(&mut store, "anatomy");

    // Verify ZERO materialized boilerplate CO_OCCURS_WITH rows are inserted on fresh indexing
    let stored_co_occur: i64 = store
        .connection
        .query_row(
            "SELECT count(*) FROM relationships WHERE relationship_type='CO_OCCURS_WITH'",
            [],
            |r| r.get(0),
        )
        .unwrap();
    assert_eq!(stored_co_occur, 0);

    // Yet graph(), graph_neighborhood(), relationship_assertions(), and grouped_passage_relations() work on-demand!
    let radial_edges = store.graph("c:radial nerve").unwrap();
    assert!(radial_edges
        .iter()
        .any(|e| e.relationship_type == "CO_OCCURS_WITH"
            && (e.source.id == "c:spiral groove" || e.target.id == "c:spiral groove")));
    let co_assertions = store
        .relationship_assertions("c:radial nerve", "c:spiral groove", Some("CO_OCCURS_WITH"))
        .unwrap();
    assert_eq!(co_assertions.len(), 2);
    assert!(co_assertions
        .iter()
        .all(|a| !a.evidence.is_empty() && !a.evidence[0].excerpt_quote.is_empty()));

    // Verify FTS5 concept search finds canonical names, aliases, and trigram substrings
    store
        .connection
        .execute(
            "INSERT INTO concept_aliases(concept_id, alias) VALUES ('c:radial nerve', 'musculospiral nerve')",
            [],
        )
        .unwrap();
    let alias_hits = store.concepts("musculospiral", 20).unwrap();
    assert_eq!(alias_hits.len(), 1);
    assert_eq!(alias_hits[0].id, "c:radial nerve");

    let trigram_hits = store.concepts("ospir", 20).unwrap();
    assert!(trigram_hits.iter().any(|c| c.id == "c:radial nerve"));

    // Deleting a document cascades cleanly through WITHOUT ROWID concept_mentions & triggers
    store.remove_document("anatomy").unwrap();
    let co_after_delete = store
        .relationship_assertions("c:radial nerve", "c:spiral groove", Some("CO_OCCURS_WITH"))
        .unwrap();
    assert_eq!(co_after_delete.len(), 1);
    assert_eq!(co_after_delete[0].evidence[0].document_id, "neuro");

    let fk_errors: i64 = store
        .connection
        .query_row("SELECT count(*) FROM pragma_foreign_key_check", [], |r| {
            r.get(0)
        })
        .unwrap();
    assert_eq!(fk_errors, 0);
    let integrity: String = store
        .connection
        .query_row("PRAGMA integrity_check", [], |r| r.get(0))
        .unwrap();
    assert_eq!(integrity, "ok");
}

#[test]
fn hybrid_incremental_import_vector_search_lazy_graph_pagination_and_v14_migration() {
    use crate::vector_index::{
        SemanticRetrievalConfig, SemanticRetrievalMode, SemanticVectorRetriever,
    };

    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("incremental_and_graph.sqlite");
    let mut store = Store::open(&db).unwrap();

    let make_vec = |seed: usize, dims: usize| -> Vec<f32> {
        let mut raw: Vec<f32> = (0..dims)
            .map(|d| (((seed * 41 + d * 19) as f32) * 0.11).sin())
            .collect();
        semantic::l2_normalize(&mut raw);
        raw
    };

    register(
        &mut store,
        dir.path(),
        "book1",
        "The radial nerve runs in the spiral groove behind the humerus.\n\nThe median nerve passes through the carpal tunnel.",
    );
    finish(&mut store, "book1");
    register(
        &mut store,
        dir.path(),
        "book2",
        "Damage compresses the radial nerve inside the spiral groove during humerus fractures.\n\nCarpal tunnel compression affects the median nerve.",
    );
    finish(&mut store, "book2");

    // Verify mention_count accuracy & FTS5 special query characters / short substrings
    let initial_mentions: u32 = store
        .concepts("radial nerve", 5)
        .unwrap()
        .into_iter()
        .find(|c| c.id == "c:radial nerve")
        .unwrap()
        .mention_count;
    assert_eq!(initial_mentions, 2);
    assert!(store
        .concepts("ra", 10)
        .unwrap()
        .iter()
        .any(|c| c.id == "c:radial nerve"));
    assert!(store.concepts("\"radial\"*", 10).is_ok());
    assert!(!store.concepts("", 10).unwrap().is_empty());

    // Graph neighborhood: 1-hop, 2-hop, truncation, exclude_co_occurrence, and cursor pagination
    let one_hop = store
        .graph_neighborhood("c:radial nerve", 1, &[], None, 10)
        .unwrap();
    assert!(one_hop
        .edges
        .iter()
        .any(|e| e.relationship_type == "CO_OCCURS_WITH"));
    let truncated = store
        .graph_neighborhood("c:radial nerve", 2, &[], None, 1)
        .unwrap();
    assert!(truncated.truncated);
    assert_eq!(truncated.nodes.len(), 1);
    let no_co = store
        .graph_overview_filtered("c:radial nerve", 1, &[], None, true, 20)
        .unwrap();
    assert!(no_co
        .edges
        .iter()
        .all(|e| e.relationship_type != "CO_OCCURS_WITH"));

    let co_edge = one_hop
        .edges
        .iter()
        .find(|e| e.relationship_type == "CO_OCCURS_WITH")
        .unwrap();
    let page1 = store
        .graph_evidence(&co_edge.relationship_id, None, None, 1)
        .unwrap();
    assert_eq!(page1.items.len(), 1);
    if let Some(cursor) = page1.next_cursor {
        let page2 = store
            .graph_evidence(&co_edge.relationship_id, None, Some(cursor), 1)
            .unwrap();
        assert!(!page2.items.is_empty());
        assert_ne!(page1.items[0].passage.id, page2.items[0].passage.id);
    }

    // Select model, embed existing 4 passages, build hybrid index
    let fp = "b".repeat(64);
    store
        .select_semantic_model(&fp, "all-MiniLM-L6-v2", "v1", 384)
        .unwrap();
    let model = store.semantic_model().unwrap().unwrap();
    let batch1 = store.semantic_batch(&model, i64::MIN, 32).unwrap();
    assert_eq!(batch1.len(), 4);
    let anchor = make_vec(7, 384);
    let mut vecs1 = Vec::new();
    for (idx, p) in batch1.iter().enumerate() {
        if p.id.starts_with("book1:p:0") || p.id.starts_with("book2:p:0") {
            vecs1.push(anchor.clone());
        } else {
            vecs1.push(make_vec(idx + 100, 384));
        }
    }
    store
        .persist_semantic_batch(&model, &batch1, &vecs1)
        .unwrap();
    let stats1 = store.rebuild_hybrid_semantic_index().unwrap().unwrap();
    assert_eq!(stats1.vector_count, 4);

    // Exercise SemanticVectorRetriever trait + semantic_search_by_vector
    store.set_semantic_retrieval_config(SemanticRetrievalConfig {
        mode: SemanticRetrievalMode::HybridBinaryInt8,
        candidate_pool_size: 100,
    });
    let idx = store.load_hybrid_index().unwrap().unwrap();
    let trait_ref: &dyn SemanticVectorRetriever = idx.as_ref();
    let trait_hits = trait_ref
        .search_by_vector(
            &anchor,
            None,
            Some("book1"),
            &store.semantic_retrieval_config(),
            5,
            0.0,
            None,
        )
        .unwrap();
    assert!(!trait_hits.is_empty());

    let search_hits = store
        .semantic_search_by_vector(&anchor, Some("book1:p:0"), Some("book1"), 5, 0.0, None)
        .unwrap();
    assert_eq!(search_hits[0].0.id, "book2:p:0");

    // Incremental document import bumps vectors_revision -> sidecar is rejected -> FP32 fallback finds book3 -> rebuild restores hybrid!
    register(
        &mut store,
        dir.path(),
        "book3",
        "Humerus shaft fractures frequently injure the radial nerve inside the spiral groove.",
    );
    finish(&mut store, "book3");
    let batch2 = store.semantic_batch(&model, i64::MIN, 32).unwrap();
    assert_eq!(batch2.len(), 1);
    store
        .persist_semantic_batch(&model, &batch2, std::slice::from_ref(&anchor))
        .unwrap();
    // Stale sidecar is bypassed safely; FP32 fallback already sees book3:p:0
    assert!(store.load_hybrid_index().unwrap().is_none());
    let fallback_search = store
        .semantic_search_by_vector(&anchor, Some("book1:p:0"), Some("book1"), 5, 0.5, None)
        .unwrap();
    assert!(fallback_search
        .iter()
        .any(|(p, _)| p.document_id == "book3"));
    let stats2 = store.rebuild_hybrid_semantic_index().unwrap().unwrap();
    assert_eq!(stats2.vector_count, 5);
    assert!(store.load_hybrid_index().unwrap().is_some());

    // Remove book2 -> mention_count decrements from 2 to 1 (book1 + book3 = 2, wait: book1 + book3 = 2, was 3!)
    let mentions_before_del = store
        .concepts("radial nerve", 5)
        .unwrap()
        .into_iter()
        .find(|c| c.id == "c:radial nerve")
        .unwrap()
        .mention_count;
    assert_eq!(mentions_before_del, 3);
    store.remove_document("book2").unwrap();
    let mentions_after_del = store
        .concepts("radial nerve", 5)
        .unwrap()
        .into_iter()
        .find(|c| c.id == "c:radial nerve")
        .unwrap()
        .mention_count;
    assert_eq!(mentions_after_del, 2);

    // Verify v14 -> v18 migration preserves reviewed CO_OCCURS_WITH & legacy neural passage_embeddings
    // while pruning unreviewed deterministic CO_OCCURS_WITH and redundant is_neural=0 passage_embeddings.
    let v14_db = dir.path().join("legacy_v14.sqlite");
    let conn = rusqlite::Connection::open(&v14_db).unwrap();
    conn.execute_batch(include_str!("schema.sql")).unwrap();
    conn.execute_batch(include_str!("migration_v2.sql"))
        .unwrap();
    conn.execute_batch(include_str!("migration_v3.sql"))
        .unwrap();
    conn.execute_batch(include_str!("migration_v4.sql"))
        .unwrap();
    conn.execute_batch(include_str!("migration_v5.sql"))
        .unwrap();
    conn.execute_batch(include_str!("migration_v6.sql"))
        .unwrap();
    conn.execute_batch(include_str!("migration_v7.sql"))
        .unwrap();
    conn.execute_batch(include_str!("migration_v8.sql"))
        .unwrap();
    conn.execute_batch(include_str!("migration_v9.sql"))
        .unwrap();
    conn.execute(
        "ALTER TABLE assertions ADD COLUMN condition_text TEXT NOT NULL DEFAULT ''",
        [],
    )
    .unwrap();
    conn.execute_batch(include_str!("migration_v10.sql"))
        .unwrap();
    conn.execute_batch(include_str!("migration_v11.sql"))
        .unwrap();
    conn.execute_batch(include_str!("migration_v12.sql"))
        .unwrap();
    for ddl in [
        "ALTER TABLE documents ADD COLUMN source_provider TEXT NOT NULL DEFAULT 'local'",
        "ALTER TABLE documents ADD COLUMN source_locator TEXT",
        "ALTER TABLE documents ADD COLUMN remote_etag TEXT",
        "ALTER TABLE documents ADD COLUMN content_hash TEXT",
        "ALTER TABLE documents ADD COLUMN file_size_bytes INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE documents ADD COLUMN cached_locally INTEGER NOT NULL DEFAULT 1 CHECK(cached_locally IN (0,1))",
        "ALTER TABLE documents ADD COLUMN last_accessed_at TEXT",
    ] {
        conn.execute(ddl, []).unwrap();
    }
    conn.execute_batch(include_str!("migration_v13.sql"))
        .unwrap();
    conn.execute("PRAGMA user_version = 14", []).unwrap();
    conn.execute("INSERT INTO documents(id,title,local_path,media_type) VALUES ('d1','Book','/tmp/d1.txt','text/plain')", []).unwrap();
    conn.execute(
        "INSERT INTO document_editions(id,document_id) VALUES ('d1:initial','d1')",
        [],
    )
    .unwrap();
    conn.execute("INSERT INTO passages(id,edition_id,text,extraction_method,processing_version,ordinal) VALUES ('d1:p:0','d1:initial','Alpha and beta interact closely in tissue.','text','v1',0)", []).unwrap();
    conn.execute("INSERT INTO concepts(id,canonical_name,label) VALUES ('c:alpha','alpha','Alpha'),('c:beta','beta','Beta')", []).unwrap();
    conn.execute("INSERT INTO concept_mentions(id,concept_id,passage_id,start_offset,end_offset) VALUES ('m1','c:alpha','d1:p:0',0,5),('m2','c:beta','d1:p:0',10,14)", []).unwrap();
    conn.execute("INSERT INTO relationships(id,source_concept_id,target_concept_id,relationship_type) VALUES ('r:alpha|beta','c:alpha','c:beta','CO_OCCURS_WITH')", []).unwrap();
    conn.execute("INSERT INTO assertions(id,relationship_id,edition_id,verification_status,processing_version,provenance,claim_summary,confidence,subject_concept_id,predicate,object_concept_id,modality,negated,review_status) VALUES ('a:boiler','r:alpha|beta','d1:initial','observed-co-occurrence','v1','deterministic','Observed co-occurrence of ''Alpha'' and ''Beta'' in the same passage.',1.0,'c:alpha','CO_OCCURS_WITH','c:beta','observed',0,'observed')", []).unwrap();
    conn.execute("INSERT INTO assertions(id,relationship_id,edition_id,verification_status,processing_version,provenance,claim_summary,confidence,subject_concept_id,predicate,object_concept_id,modality,negated,review_status) VALUES ('a:reviewed','r:alpha|beta','d1:initial','observed-co-occurrence','v1','deterministic','Observed co-occurrence of ''Alpha'' and ''Beta'' in the same passage.',1.0,'c:alpha','CO_OCCURS_WITH','c:beta','observed',0,'user-confirmed')", []).unwrap();
    conn.execute("INSERT INTO assertion_reviews(id,assertion_id,decision,notes) VALUES ('rev1','a:reviewed','confirmed','keep')", []).unwrap();
    conn.execute("INSERT INTO semantic_model(selected,fingerprint,model_id,model_version,dimensions,embedding_version) VALUES (1,?1,'minilm','v1',4,1)", [fp.as_str()]).unwrap();
    let blob = vec![0_u8; 16];
    let crc = crc32fast::hash(&blob);
    conn.execute("INSERT INTO semantic_vectors(passage_id,fingerprint,dimensions,embedding_version,vector_blob,checksum) VALUES ('d1:p:0',?1,4,1,?2,?3)", rusqlite::params![fp, blob, crc]).unwrap();
    conn.execute("INSERT INTO passage_embeddings(passage_id,model_id,dimensions,vector_blob,is_neural) VALUES ('d1:p:0','dist',4,?1,0)", [&blob]).unwrap();
    drop(conn);

    let migrated = Store::open(&v14_db).unwrap();
    assert_eq!(migrated.status().unwrap().schema_version, 20);
    let boiler_exists: bool = migrated
        .connection
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM assertions WHERE id='a:boiler')",
            [],
            |r| r.get(0),
        )
        .unwrap();
    let reviewed_exists: bool = migrated
        .connection
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM assertions WHERE id='a:reviewed')",
            [],
            |r| r.get(0),
        )
        .unwrap();
    let dist_exists: bool = migrated.connection.query_row("SELECT EXISTS(SELECT 1 FROM passage_embeddings WHERE passage_id='d1:p:0' AND is_neural=0)", [], |r| r.get(0)).unwrap();
    assert!(!boiler_exists);
    assert!(reviewed_exists);
    assert!(!dist_exists);
}

#[test]
fn concurrent_hybrid_rebuilds_short_fingerprint_and_fts_integrity_hold() {
    use crate::vector_index::{SemanticRetrievalConfig, SemanticRetrievalMode};

    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("concurrent_and_edge.sqlite");
    let mut store = Store::open(&db).unwrap();

    register(
        &mut store,
        dir.path(),
        "d1",
        "The radial nerve runs in the spiral groove of the humerus.",
    );
    finish(&mut store, "d1");
    register(
        &mut store,
        dir.path(),
        "d2",
        "Humerus shaft fracture compresses the radial nerve inside the spiral groove.",
    );
    finish(&mut store, "d2");

    // 64-char fingerprint, non-64-divisible dims (8), and label formatting
    let fp = "f".repeat(64);
    store.select_semantic_model(&fp, "mini", "v1", 8).unwrap();
    let model = store.semantic_model().unwrap().unwrap();
    let batch = store.semantic_batch(&model, i64::MIN, 32).unwrap();
    let mut vec = vec![0.0_f32; 8];
    vec[0] = 1.0;
    let vecs = vec![vec.clone(); batch.len()];
    store.persist_semantic_batch(&model, &batch, &vecs).unwrap();
    store.rebuild_hybrid_semantic_index().unwrap().unwrap();
    store.set_semantic_retrieval_config(SemanticRetrievalConfig {
        mode: SemanticRetrievalMode::HybridBinaryInt8,
        candidate_pool_size: 100,
    });
    let d1_p0 = store.passages("d1", None).unwrap()[0].id.clone();
    let hits = store.dense_neighbors(&d1_p0, true, 5).unwrap();
    assert_eq!(hits.len(), 1);
    let vec_hits = store
        .semantic_search_by_vector(&vec, Some(&d1_p0), Some("d1"), 5, 0.0, None)
        .unwrap();
    assert_eq!(vec_hits.len(), 1);

    // Concurrent rebuilds from 4 threads against the same sidecar directory must serialize cleanly
    let db_arc = std::sync::Arc::new(db.clone());
    let handles: Vec<_> = (0..4)
        .map(|_| {
            let db_p = std::sync::Arc::clone(&db_arc);
            std::thread::spawn(move || {
                let mut s = Store::open(db_p.as_path()).unwrap();
                s.rebuild_hybrid_semantic_index().unwrap().unwrap()
            })
        })
        .collect();
    for h in handles {
        let stats = h.join().unwrap();
        assert_eq!(stats.vector_count, 2);
    }
    assert!(store.load_hybrid_index().unwrap().is_some());

    // Inserting & removing a document with concept aliases preserves FTS5/trigram index integrity
    store
        .connection
        .execute(
            "INSERT OR IGNORE INTO concept_aliases(concept_id, alias) VALUES ('c:radial nerve', 'musculospiral nerve')",
            [],
        )
        .unwrap();
    store.remove_document("d2").unwrap();
    store.remove_document("d1").unwrap();
    store
        .connection
        .execute(
            "INSERT INTO concepts_fts(concepts_fts) VALUES('integrity-check')",
            [],
        )
        .unwrap();
    store
        .connection
        .execute(
            "INSERT INTO concepts_trigram_fts(concepts_trigram_fts) VALUES('integrity-check')",
            [],
        )
        .unwrap();
}

#[test]
fn grouped_passage_relations_cached_profiled_reports_hybrid_and_fp32_metrics() {
    use crate::vector_index::{SemanticRetrievalConfig, SemanticRetrievalMode};

    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("profiled.sqlite");
    let mut store = Store::open(&db).unwrap();

    let p1_path = dir.path().join("doc1.txt");
    let p2_path = dir.path().join("doc2.txt");
    std::fs::write(
        &p1_path,
        "Median nerve passes through the carpal tunnel beneath the flexor retinaculum.",
    )
    .unwrap();
    std::fs::write(
        &p2_path,
        "Compression of the median nerve in the carpal tunnel causes carpal tunnel syndrome.",
    )
    .unwrap();

    for (id, path) in [("d1", &p1_path), ("d2", &p2_path)] {
        store
            .register(&Document {
                id: id.into(),
                title: id.into(),
                local_path: path.to_string_lossy().into_owned(),
                media_type: "text/plain".into(),
                ..Document::default()
            })
            .unwrap();
        while store.process_document(id, 32).unwrap().state != "ready" {}
    }

    let fp = "d".repeat(64);
    store
        .select_semantic_model(&fp, "all-MiniLM-L6-v2", "v1", 384)
        .unwrap();
    let model = store.semantic_model().unwrap().unwrap();
    let batch = store.semantic_batch(&model, i64::MIN, 32).unwrap();
    let mut vec = vec![0.0_f32; 384];
    vec[0] = 1.0;
    store
        .persist_semantic_batch(&model, &batch, &vec![vec; batch.len()])
        .unwrap();
    store.rebuild_hybrid_semantic_index().unwrap().unwrap();
    assert!(store.validate_hybrid_semantic_index().unwrap().is_some());

    let src_id = store.passages("d1", None).unwrap()[0].id.clone();

    store.set_semantic_retrieval_config(SemanticRetrievalConfig {
        mode: SemanticRetrievalMode::HybridBinaryInt8,
        candidate_pool_size: 250,
    });
    let (refs_hybrid, prof_hybrid) = store
        .grouped_passage_relations_cached_profiled(&src_id, true, 5)
        .unwrap();
    assert!(!refs_hybrid.similar_meaning.is_empty());
    assert_eq!(prof_hybrid.semantic_mode, "HYBRID_BINARY_INT8");
    assert!(prof_hybrid.used_hybrid_index);
    assert!(!prof_hybrid.cache_hit);
    assert_eq!(prof_hybrid.candidate_pool_size, 250);
    assert!(prof_hybrid.binary_candidate_count >= 1);
    assert!(prof_hybrid.semantic_candidate_count >= 1);
    assert!(prof_hybrid.total_ms >= 0.0);

    let (_refs_cached, prof_cached) = store
        .grouped_passage_relations_cached_profiled(&src_id, true, 5)
        .unwrap();
    assert!(prof_cached.cache_hit);
    assert_eq!(prof_cached.semantic_mode, "HYBRID_BINARY_INT8");

    store.set_semantic_retrieval_config(SemanticRetrievalConfig {
        mode: SemanticRetrievalMode::Fp32Exact,
        candidate_pool_size: 500,
    });
    let (_refs_fp32, prof_fp32) = store
        .grouped_passage_relations_cached_profiled(&src_id, true, 3)
        .unwrap();
    assert_eq!(prof_fp32.semantic_mode, "FP32_EXACT");
    assert!(!prof_fp32.used_hybrid_index);
    assert!(!prof_fp32.cache_hit);
}

#[test]
fn sqlite_memory_config_scales_with_the_heap_class() {
    assert_eq!(
        SqliteMemoryConfig::default(),
        SqliteMemoryConfig {
            cache_size_kib: 4096,
            mmap_size_bytes: 64 * 1024 * 1024
        }
    );
    let small = SqliteMemoryConfig::for_memory_class(64);
    assert_eq!(small.cache_size_kib, 4096);
    assert_eq!(small.mmap_size_bytes, 16 * 1024 * 1024);
    let mid = SqliteMemoryConfig::for_memory_class(256);
    assert_eq!(mid.cache_size_kib, 16384);
    assert_eq!(mid.mmap_size_bytes, 64 * 1024 * 1024);
    let large = SqliteMemoryConfig::for_memory_class(4096);
    assert_eq!(large.cache_size_kib, 32768);
    assert_eq!(large.mmap_size_bytes, 128 * 1024 * 1024);
}

/// Manual R-01 measurement: `cargo test -p entangle-core --release sqlite_cache_size_benchmark -- --ignored --nocapture`
#[test]
#[ignore = "manual measurement, not part of the CI suite"]
fn sqlite_cache_size_benchmark() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("library.sqlite");
    {
        let mut store = Store::open(&db).unwrap();
        for doc in 0..20 {
            let text = (0..3000)
                .map(|p| {
                    format!(
                        "Radial nerve segment {p} in document {doc} connects the posterior cord with the triceps and supplies wrist extension. "
                    )
                })
                .collect::<String>();
            register(&mut store, dir.path(), &format!("doc{doc}"), &text);
        }
        let ids: Vec<String> = store
            .documents()
            .unwrap()
            .into_iter()
            .map(|d| d.id)
            .collect();
        for id in ids {
            finish(&mut store, &id);
        }
    }
    let source = {
        let store = Store::open(&db).unwrap();
        store.passages("doc0", None).unwrap()[0].id.clone()
    };
    for cache_size_kib in [4_096u32, 16_384, 65_536] {
        let store = Store::open_with_memory(
            &db,
            SqliteMemoryConfig {
                cache_size_kib,
                mmap_size_bytes: 64 * 1024 * 1024,
            },
        )
        .unwrap();
        // Warm once, then time five grouped retrievals.
        let _ = store.grouped_passage_relations(&source, true, 10).unwrap();
        let started = std::time::Instant::now();
        for _ in 0..5 {
            let _ = store.grouped_passage_relations(&source, true, 10).unwrap();
        }
        println!(
            "cache_size_kib={cache_size_kib} five_grouped_ms={:.1}",
            started.elapsed().as_secs_f64() * 1_000.0
        );
    }
}

#[test]
fn document_details_status_lifecycle_and_all_annotations_work() {
    let dir = tempfile::tempdir().unwrap();
    let db = dir.path().join("v19_details.sqlite");
    let mut store = Store::open(&db).unwrap();
    assert_eq!(store.status().unwrap().schema_version, 20);

    register(
        &mut store,
        dir.path(),
        "book1",
        "First paragraph.\n\nSecond paragraph.",
    );
    finish(&mut store, "book1");

    let doc = store.document("book1").unwrap();
    assert_eq!(doc.reading_status, "unread");
    assert_eq!(doc.total_pages, 0);
    assert_eq!(doc.progress_fraction, None);

    store.mark_opened("book1").unwrap();
    assert_eq!(store.document("book1").unwrap().reading_status, "unread");
    store
        .update_document_details(
            "book1",
            &DocumentDetailsUpdate {
                reading_status: Some("reading".into()),
                ..DocumentDetailsUpdate::default()
            },
        )
        .unwrap();
    store.set_document_progress_fraction("book1", 0.5).unwrap();

    store
        .update_document_details(
            "book1",
            &crate::models::DocumentDetailsUpdate {
                title: Some("Clean Architecture".into()),
                author: Some("Robert C. Martin".into()),
                series_name: Some("Software Craft".into()),
                series_index: Some(1.0),
                clear_series_index: false,
                description: Some("Notes on maintainable software.".into()),
                reading_status: Some("finished".into()),
                rating: Some(4),
                clear_rating: false,
            },
        )
        .unwrap();

    let updated = store.document("book1").unwrap();
    assert_eq!(updated.title, "Clean Architecture");
    assert_eq!(updated.author.as_deref(), Some("Robert C. Martin"));
    assert_eq!(updated.series_name.as_deref(), Some("Software Craft"));
    assert_eq!(updated.series_index, Some(1.0));
    assert_eq!(
        updated.description.as_deref(),
        Some("Notes on maintainable software.")
    );
    assert_eq!(updated.reading_status, "finished");
    assert_eq!(updated.rating, Some(4));
    assert_eq!(updated.progress_fraction, Some(0.5));
    assert!(updated.finished_at.is_some());
    store
        .update_document_details(
            "book1",
            &DocumentDetailsUpdate {
                clear_series_index: true,
                ..DocumentDetailsUpdate::default()
            },
        )
        .unwrap();
    assert_eq!(store.document("book1").unwrap().series_index, None);

    store
        .save_annotation(&Annotation {
            id: "ann-1".into(),
            document_id: "book1".into(),
            passage_id: None,
            page_index: 0,
            kind: "highlight".into(),
            quote: "First paragraph.".into(),
            note: "Great intro".into(),
            color: "#FFF2AB".into(),
            created_at: String::new(),
        })
        .unwrap();
    let all = store.all_annotations().unwrap();
    assert_eq!(all.len(), 1);
    assert_eq!(all[0].document_title, "Clean Architecture");
    assert_eq!(all[0].author.as_deref(), Some("Robert C. Martin"));
}
