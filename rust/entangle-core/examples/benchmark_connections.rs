//! Index the supplied PDFs together, then score the reader's cross-book connections.
//! See docs/knowledge-engine-benchmark.md for the commands and label format.

use entangle_core::{Document, Store};
use rusqlite::Connection;
use std::{
    env, fs,
    path::{Path, PathBuf},
    time::Instant,
};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut args = env::args_os().skip(1);
    let mode = args
        .next()
        .ok_or("expected index, refresh, evaluate, or load-embeddings")?;
    let database = PathBuf::from(args.next().ok_or("expected database path")?);
    let mut store = Store::open(&database)?;
    match mode.to_str() {
        Some("index") => {
            let corpus = PathBuf::from(args.next().ok_or("expected PDF directory")?);
            if store.status()?.document_count != 0 {
                return Err("index requires a fresh database".into());
            }
            index(&mut store, &corpus)?;
        }
        Some("evaluate") => {
            let labels = PathBuf::from(args.next().ok_or("expected labels path")?);
            evaluate(&store, &database, &labels)?;
        }
        Some("refresh") => {
            let started = Instant::now();
            let mut refreshed = 0;
            loop {
                let count = store.backfill_passage_assertions(32)?;
                refreshed += count;
                if count == 0 {
                    break;
                }
            }
            println!(
                "{}",
                serde_json::json!({
                    "refreshed": refreshed, "seconds": started.elapsed().as_secs_f64(),
                })
            );
        }
        Some("load-embeddings") => {
            use std::io::{self, BufRead};
            let model = args
                .next()
                .ok_or("expected model ID")?
                .into_string()
                .map_err(|_| "model ID must be valid UTF-8")?;
            for line in io::stdin().lock().lines() {
                let (id, vector): (String, Vec<f32>) = serde_json::from_str(&line?)?;
                store.store_passage_embedding(&id, &model, &vector, true)?;
            }
        }
        _ => return Err("expected index, refresh, evaluate, or load-embeddings".into()),
    }
    if args.next().is_some() {
        return Err("unexpected argument".into());
    }
    Ok(())
}

fn index(store: &mut Store, corpus: &Path) -> Result<(), Box<dyn std::error::Error>> {
    let mut books = fs::read_dir(corpus)?
        .collect::<Result<Vec<_>, _>>()?
        .into_iter()
        .map(|entry| entry.path())
        .filter(|file| {
            file.extension()
                .is_some_and(|ext| ext.eq_ignore_ascii_case("pdf"))
        })
        .collect::<Vec<_>>();
    books.sort();
    if books.is_empty() {
        return Err("no PDFs found".into());
    }
    store.apply_domain_profile("medical")?;
    for (i, path) in books.iter().enumerate() {
        let started = Instant::now();
        let id = format!("book{}", i + 1);
        let title = path
            .file_name()
            .ok_or("missing file name")?
            .to_string_lossy();
        store.register(&Document {
            id: id.clone(),
            title: title.to_string(),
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
        let progress = loop {
            let progress = store.process_document(&id, 64)?;
            if matches!(progress.state.as_str(), "ready" | "failed") {
                break progress;
            }
        };
        println!(
            "{}",
            serde_json::json!({
                "id": id, "file": title, "state": progress.state, "passages": progress.processed,
                "seconds": started.elapsed().as_secs_f64(), "note": progress.error,
            })
        );
        if progress.state != "ready" {
            return Err(format!("could not index {id}").into());
        }
    }
    Ok(())
}

fn evaluate(
    store: &Store,
    database: &Path,
    labels: &Path,
) -> Result<(), Box<dyn std::error::Error>> {
    let connection =
        Connection::open_with_flags(database, rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY)?;
    let exists = |id: &str| {
        connection.query_row(
            "SELECT EXISTS(SELECT 1 FROM passages WHERE id=?1)",
            [id],
            |row| row.get::<_, bool>(0),
        )
    };
    let lines = fs::read_to_string(labels)?;
    for line in lines
        .lines()
        .filter(|line| !line.starts_with('#') && !line.is_empty())
    {
        let [name, source, targets] = line
            .split('\t')
            .collect::<Vec<_>>()
            .try_into()
            .map_err(|_| format!("invalid label row: {line}"))?;
        let targets: Vec<_> = targets.split(',').collect();
        for id in std::iter::once(source).chain(targets.iter().copied()) {
            if !exists(id)? {
                return Err(format!("label {name} references missing passage {id}").into());
            }
        }
        let started = Instant::now();
        let grouped = store.grouped_passage_relations(source, true, 5)?;
        let elapsed = started.elapsed().as_secs_f64() * 1000.0;
        let groups = [
            ("relationships", grouped.related_relationships),
            ("same_concept", grouped.same_concept),
            ("similarity", grouped.similar_meaning),
            ("wording", grouped.same_phrase),
        ];
        let mut rankings = serde_json::Map::new();
        for (group, references) in groups {
            let ids: Vec<_> = references
                .iter()
                .map(|item| item.passage.id.as_str())
                .collect();
            let hits = ids.iter().filter(|id| targets.contains(id)).count();
            rankings.insert(
                group.into(),
                serde_json::json!({ "ranked": ids, "hits": hits }),
            );
        }
        println!(
            "{}",
            serde_json::json!({
                "case": name, "source": source, "targets": targets, "ms": elapsed, "results": rankings,
            })
        );
    }
    Ok(())
}
