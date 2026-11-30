//! Read and index explicitly supplied local sources. No fixtures are shipped in the app.
use entangle_core::{Document, Store};
use std::{env, time::Instant};
fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut store = Store::open(":memory:")?;
    for (index, path) in env::args().skip(1).enumerate() {
        let id = format!("book-{index}");
        store.register(&Document {
            id: id.clone(),
            title: path.clone(),
            local_path: path,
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
        let start = Instant::now();
        loop {
            let result = store.process_document(&id, 32)?;
            if let Some(error) = result.error {
                return Err(error.into());
            }
            if result.state == "ready" {
                println!(
                    "{id}: {} passages in {:?}",
                    result.processed,
                    start.elapsed()
                );
                break;
            }
        }
    }
    let documents = store.documents()?;
    for book in &documents {
        let passages = store.passages(&book.id, None)?;
        println!(
            "{}: {} passages; first: {:?}",
            book.title,
            passages.len(),
            passages.first().map(|p| &p.text)
        );
        if let Some(passage) = passages.iter().find(|p| {
            p.text.len() > 60
                && p.text.to_lowercase().contains("atp")
                && p.text.to_lowercase().contains("pump")
        }) {
            let start = Instant::now();
            let references = store.passage_relations(&passage.id, 5)?;
            let cold = start.elapsed();
            let start = Instant::now();
            let _ = store.passage_relations(&passage.id, 5)?;
            println!(
                "Full paragraph page {:?}: cold {:?}, cached {:?}, {} candidates",
                passage.page_number,
                cold,
                start.elapsed(),
                references.len()
            );
            for reference in references {
                println!(
                    "  {} page {:?}: {:.3} {}",
                    reference.passage.document_title,
                    reference.passage.page_number,
                    reference.score,
                    reference.explanation
                );
            }
        }
        let start = Instant::now();
        let links = store.passage_links(&book.id, Some(1))?;
        println!("Page 1: {} anchors in {:?}", links.len(), start.elapsed());
    }
    Ok(())
}
