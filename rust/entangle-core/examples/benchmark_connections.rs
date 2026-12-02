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
        .ok_or("expected index, refresh, evaluate, evaluate-retrieval, profile-grouped, export-candidates, or load-embeddings")?;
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
        Some("evaluate-retrieval") => {
            let labels = PathBuf::from(args.next().ok_or("expected labels path")?);
            evaluate_retrieval(&database, &labels)?;
        }
        Some("profile-grouped") => {
            let labels = PathBuf::from(args.next().ok_or("expected labels path")?);
            let limit: u32 = args
                .next()
                .map(|s| s.to_string_lossy().parse())
                .transpose()?
                .unwrap_or(20);
            profile_grouped(&database, &labels, limit)?;
        }
        Some("export-candidates") => {
            let labels = PathBuf::from(args.next().ok_or("expected labels path")?);
            let limit: u32 = args
                .next()
                .map(|s| s.to_string_lossy().parse())
                .transpose()?
                .unwrap_or(20);
            export_candidates(&store, &database, &labels, limit)?;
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
        _ => {
            return Err(
                "expected index, refresh, evaluate, evaluate-retrieval, profile-grouped, export-candidates, or load-embeddings".into(),
            )
        }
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

struct LabelRow<'a> {
    domain: &'a str,
    case: &'a str,
    source: &'a str,
    targets: Vec<&'a str>,
}

fn parse_label_row(line: &str) -> Result<LabelRow<'_>, Box<dyn std::error::Error>> {
    let cols: Vec<&str> = line.split('\t').collect();
    match cols.as_slice() {
        [case, source, targets] => Ok(LabelRow {
            domain: "",
            case: case.trim(),
            source: source.trim(),
            targets: targets
                .split(',')
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .collect(),
        }),
        [domain, case, source, targets] => Ok(LabelRow {
            domain: domain.trim(),
            case: case.trim(),
            source: source.trim(),
            targets: targets
                .split(',')
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .collect(),
        }),
        _ => Err(format!("invalid label row (expected 3 or 4 TSV columns): {line}").into()),
    }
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
        let LabelRow {
            domain,
            case: name,
            source,
            targets,
        } = parse_label_row(line)?;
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
                "domain": domain, "case": name, "source": source, "targets": targets, "ms": elapsed, "results": rankings,
            })
        );
    }
    Ok(())
}

fn evaluate_retrieval(database: &Path, labels: &Path) -> Result<(), Box<dyn std::error::Error>> {
    for line in fs::read_to_string(labels)?
        .lines()
        .filter(|line| !line.starts_with('#') && !line.is_empty())
    {
        let LabelRow {
            domain,
            case,
            source,
            targets,
        } = parse_label_row(line)?;
        let dense = |store: &Store| {
            Ok(store
                .dense_neighbors(source, true, 20)?
                .into_iter()
                .map(|(p, _)| p.id)
                .collect::<Vec<_>>())
        };
        let lexical = |store: &Store| {
            Ok(store
                .lexical_neighbors(source, true, 20)?
                .into_iter()
                .map(|p| p.id)
                .collect::<Vec<_>>())
        };
        let grouped = |store: &Store| {
            let refs = store.grouped_passage_relations_uncached(source, true, 20)?;
            Ok([
                ("relationships", refs.related_relationships),
                ("same_concept", refs.same_concept),
                ("similar_meaning", refs.similar_meaning),
                ("wording", refs.same_phrase),
                ("lexical_bm25", refs.lexical_matches),
                ("bibliographic", refs.bibliographic),
            ]
            .map(|(group, refs)| {
                (
                    group,
                    refs.into_iter().map(|r| r.passage.id).collect::<Vec<_>>(),
                )
            }))
        };
        let (dense, dense_cold, dense_warm) = timed(database, dense)?;
        let (lexical, lexical_cold, lexical_warm) = timed(database, lexical)?;
        let (grouped, grouped_cold, grouped_warm) = timed(database, grouped)?;
        println!(
            "{}",
            serde_json::json!({
                "domain": domain, "case": case, "source": source, "targets": targets,
                "dense": {"ranked": dense, "cold_ms": dense_cold, "warm_ms": dense_warm},
                "lexical": {"ranked": lexical, "cold_ms": lexical_cold, "warm_ms": lexical_warm},
                "grouped": {"ranked": grouped.into_iter().collect::<std::collections::BTreeMap<_,_>>(), "cold_ms": grouped_cold, "warm_ms": grouped_warm},
            })
        );
    }
    Ok(())
}

fn export_candidates(
    store: &Store,
    database: &Path,
    labels: &Path,
    limit: u32,
) -> Result<(), Box<dyn std::error::Error>> {
    let conn = Connection::open_with_flags(database, rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY)?;
    let mut passage_stmt = conn.prepare(
        "SELECT p.id, d.id, d.title, p.text
         FROM passages p
         JOIN document_editions e ON e.id = p.edition_id
         JOIN documents d ON d.id = e.document_id
         WHERE p.id = ?1",
    )?;
    let serialize_ref = |rank: usize, r: &entangle_core::Reference| {
        serde_json::json!({
            "id": r.passage.id,
            "document_id": r.passage.document_id,
            "document_title": r.passage.document_title,
            "text": r.passage.text,
            "rank": rank + 1,
            "score": r.score,
            "discovery_channel": r.discovery_channel,
            "explanation": r.explanation,
        })
    };

    for line in fs::read_to_string(labels)?
        .lines()
        .filter(|line| !line.starts_with('#') && !line.is_empty())
    {
        let LabelRow {
            domain,
            case,
            source: source_id,
            targets: target_ids,
        } = parse_label_row(line)?;
        let (grouped, profile) =
            store.grouped_passage_relations_profiled(source_id, true, limit)?;
        let dense = store.dense_neighbors(source_id, true, limit as usize)?;
        let bm25 = store.lexical_neighbors(source_id, true, limit as usize)?;

        let mut target_rows = Vec::with_capacity(target_ids.len());
        for tid in &target_ids {
            let row = passage_stmt.query_row([tid], |r| {
                Ok(serde_json::json!({
                    "id": r.get::<_, String>(0)?,
                    "document_id": r.get::<_, String>(1)?,
                    "document_title": r.get::<_, String>(2)?,
                    "text": r.get::<_, String>(3)?,
                }))
            })?;
            target_rows.push(row);
        }

        let channels = serde_json::json!({
            "relationships": grouped.related_relationships.iter().enumerate().map(|(i, r)| serialize_ref(i, r)).collect::<Vec<_>>(),
            "same_concept": grouped.same_concept.iter().enumerate().map(|(i, r)| serialize_ref(i, r)).collect::<Vec<_>>(),
            "similar_meaning": grouped.similar_meaning.iter().enumerate().map(|(i, r)| serialize_ref(i, r)).collect::<Vec<_>>(),
            "wording": grouped.same_phrase.iter().enumerate().map(|(i, r)| serialize_ref(i, r)).collect::<Vec<_>>(),
            "lexical_bm25": grouped.lexical_matches.iter().enumerate().map(|(i, r)| serialize_ref(i, r)).collect::<Vec<_>>(),
            "bibliographic": grouped.bibliographic.iter().enumerate().map(|(i, r)| serialize_ref(i, r)).collect::<Vec<_>>(),
            "dense_neighbors": dense.iter().enumerate().map(|(i, (p, s))| serde_json::json!({
                "id": p.id, "document_id": p.document_id, "document_title": p.document_title, "text": p.text,
                "rank": i + 1, "score": s, "discovery_channel": "ONNX_DENSE", "explanation": "Dense cosine neighbor",
            })).collect::<Vec<_>>(),
            "lexical_neighbors": bm25.iter().enumerate().map(|(i, p)| serde_json::json!({
                "id": p.id, "document_id": p.document_id, "document_title": p.document_title, "text": p.text,
                "rank": i + 1, "score": 1.0 / (i as f64 + 1.0), "discovery_channel": "LEXICAL_BM25", "explanation": "BM25 neighbor",
            })).collect::<Vec<_>>(),
        });

        println!(
            "{}",
            serde_json::json!({
                "domain": domain,
                "case": case,
                "source": {
                    "id": grouped.source_passage.id,
                    "document_id": grouped.source_passage.document_id,
                    "document_title": grouped.source_passage.document_title,
                    "text": grouped.source_passage.text,
                },
                "targets": target_rows,
                "profile": profile,
                "channels": channels,
            })
        );
    }
    Ok(())
}

fn profile_grouped(
    database: &Path,
    labels: &Path,
    limit: u32,
) -> Result<(), Box<dyn std::error::Error>> {
    for line in fs::read_to_string(labels)?
        .lines()
        .filter(|line| !line.starts_with('#') && !line.is_empty())
    {
        let LabelRow {
            domain,
            case,
            source,
            targets: _targets,
        } = parse_label_row(line)?;
        let store = Store::open(database)?;
        let (_, cold) = store.grouped_passage_relations_profiled(source, true, limit)?;
        let mut warm = Vec::with_capacity(3);
        for _ in 0..3 {
            let (_, w) = store.grouped_passage_relations_profiled(source, true, limit)?;
            warm.push(w);
        }
        println!(
            "{}",
            serde_json::json!({
                "domain": domain,
                "case": case,
                "source": source,
                "limit": limit,
                "cold": cold,
                "warm": warm,
            })
        );
    }
    Ok(())
}

fn timed<T>(
    database: &Path,
    query: impl Fn(&Store) -> Result<T, entangle_core::CoreError>,
) -> Result<(T, f64, Vec<f64>), Box<dyn std::error::Error>> {
    let store = Store::open(database)?;
    let start = Instant::now();
    let result = query(&store)?;
    let cold_ms = start.elapsed().as_secs_f64() * 1_000.0;
    let mut warm_ms = Vec::new();
    for _ in 0..3 {
        let start = Instant::now();
        query(&store)?;
        warm_ms.push(start.elapsed().as_secs_f64() * 1_000.0);
    }
    Ok((result, cold_ms, warm_ms))
}
