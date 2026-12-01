//! Run production indexing against a fresh on-disk library per input PDF.
//! cargo run --release -p entangle-core --example benchmark_index -- /path/to/*.pdf
use entangle_core::{Document, Store};
use std::{env, path::PathBuf, time::Instant};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    for path in env::args_os().skip(1).map(PathBuf::from) {
        let directory = tempfile::tempdir()?;
        let database = directory.path().join("library.sqlite");
        let mut store = Store::open(&database)?;
        store.apply_domain_profile("medical")?;
        let title = path
            .file_name()
            .ok_or("missing file name")?
            .to_string_lossy()
            .into_owned();
        let started = Instant::now();
        store.register(&Document {
            id: "book".into(),
            title: title.clone(),
            local_path: path.to_string_lossy().into_owned(),
            media_type: "application/pdf".into(),
            page_index: 0,
            scroll_offset: 0,
            ingestion_state: "pending".into(),
            indexed_passages: 0,
            error: None,
            category_id: None,
            last_read_at: None,
            suggested_category_id: None,
            classification_confidence: 0.0,
        })?;
        let final_state = loop {
            let progress = store.process_document("book", 64)?;
            if matches!(progress.state.as_str(), "ready" | "failed") {
                break progress;
            }
        };
        let elapsed = started.elapsed();
        let category_id = store.documents()?.pop().and_then(|doc| doc.category_id);
        let category = store
            .categories()?
            .into_iter()
            .find(|cat| Some(&cat.id) == category_id.as_ref())
            .map(|cat| cat.name);
        drop(store);
        println!(
            "{}",
            serde_json::json!({
                "file":title, "source_mib":path.metadata()?.len()/1048576, "state":final_state.state,
                "passages":final_state.processed, "seconds":elapsed.as_secs_f64(),
                "index_mib":database.metadata()?.len()/1048576, "category":category, "note":final_state.error,
            })
        );
    }
    Ok(())
}
