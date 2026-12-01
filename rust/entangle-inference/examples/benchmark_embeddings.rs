//! Index local ONNX vectors in SQLite or encode a JSONL GGUF baseline.
use entangle_core::Store;
use std::{
    io::{self, BufRead, Write},
    path::Path,
    time::Instant,
};

type BenchError = Box<dyn std::error::Error>;

fn main() -> Result<(), BenchError> {
    let mut args = std::env::args_os().skip(1);
    let model = args.next().ok_or("missing GGUF path or onnx-index")?;
    if model == "onnx-index" {
        let database = args.next().ok_or("missing SQLite database")?;
        let archive = args.next().ok_or("missing ONNX bundle ZIP")?;
        let threads: usize = args
            .next()
            .ok_or("missing thread count")?
            .to_string_lossy()
            .parse()?;
        let stop_after: usize = args
            .next()
            .map(|s| s.to_string_lossy().parse())
            .transpose()?
            .unwrap_or(usize::MAX);
        return index_onnx(database.as_ref(), archive.as_ref(), threads, stop_after);
    }
    if model == "gguf-index" {
        let database = args.next().ok_or("missing SQLite database")?;
        let weights = args.next().ok_or("missing MiniLM GGUF weights")?;
        return index_gguf(database.as_ref(), weights.as_ref());
    }
    let stdin = io::stdin().lock();
    let mut stdout = io::BufWriter::new(io::stdout().lock());
    let mut rows = stdin.lines();
    loop {
        let batch: Vec<(String, String)> = rows
            .by_ref()
            .take(32)
            .map(|line| Ok(serde_json::from_str(&line?)?))
            .collect::<Result<_, Box<dyn std::error::Error>>>()?;
        if batch.is_empty() {
            return Ok(());
        }
        let (ids, texts): (Vec<_>, Vec<_>) = batch.into_iter().unzip();
        let vectors = entangle_inference::embed_texts(&model, &texts)?;
        for (id, vector) in ids.into_iter().zip(vectors) {
            writeln!(stdout, "{}", serde_json::to_string(&(id, vector))?)?;
        }
    }
}

fn index_onnx(
    database: &Path,
    archive: &Path,
    threads: usize,
    stop_after: usize,
) -> Result<(), BenchError> {
    use entangle_inference::{EmbeddingBundle, EmbeddingSession};
    let started = Instant::now();
    let mut store = Store::open(database)?;
    let directory = tempfile::tempdir_in(database.parent().unwrap_or_else(|| Path::new(".")))?;
    let bundle = EmbeddingBundle::unpack(archive, directory.path())?;
    let mut session = EmbeddingSession::load(directory.path(), &bundle, threads)?;
    store.select_semantic_model(
        &bundle.fingerprint,
        bundle.model_id(),
        bundle.model_version(),
        bundle.dimensions() as u32,
    )?;
    index(&mut store, started, 32, stop_after, |texts| {
        Ok(session.embed(texts)?)
    })
}

fn index_gguf(database: &Path, weights: &Path) -> Result<(), BenchError> {
    use sha2::{Digest, Sha256};
    let started = Instant::now();
    let mut store = Store::open(database)?;
    let mut hash = Sha256::new();
    hash.update(b"Entangle GGUF baseline v1\0");
    io::copy(&mut std::fs::File::open(weights)?, &mut hash)?;
    store.select_semantic_model(
        &format!("{:x}", hash.finalize()),
        "MiniLM GGUF",
        "legacy-llama.cpp",
        384,
    )?;
    index(&mut store, started, 128, usize::MAX, |texts| {
        Ok(entangle_inference::embed_texts(
            weights,
            &texts.iter().map(|s| (*s).to_owned()).collect::<Vec<_>>(),
        )?)
    })
}

fn index(
    store: &mut Store,
    started: Instant,
    batch_size: u32,
    stop_after: usize,
    mut embed: impl FnMut(&[&str]) -> Result<Vec<Vec<f32>>, BenchError>,
) -> Result<(), BenchError> {
    let model = store.semantic_model()?.ok_or("model not selected")?;
    store.repair_semantic_vectors(&model)?;
    let mut written = 0;
    let mut cursor = i64::MIN;
    let mut reported = Instant::now();
    loop {
        let batch = store.semantic_batch(&model, cursor, batch_size)?;
        let Some(last) = batch.last() else { break };
        cursor = last.rowid;
        let texts = batch.iter().map(|p| p.text.as_str()).collect::<Vec<_>>();
        let embeddings = embed(&texts)?;
        written += store.persist_semantic_batch(&model, &batch, &embeddings)?;
        if reported.elapsed().as_secs() >= 15 {
            let progress = store.semantic_progress()?;
            eprintln!(
                "{} / {} passages, {:.1} s",
                progress.embedded_passages,
                progress.total_passages,
                started.elapsed().as_secs_f64()
            );
            reported = Instant::now();
        }
        if written >= stop_after {
            break;
        }
    }
    let progress = store.semantic_progress()?;
    let seconds = started.elapsed().as_secs_f64();
    println!(
        "{}",
        serde_json::json!({
            "fingerprint": model.fingerprint, "processed_this_run": written,
            "embedded": progress.embedded_passages, "total": progress.total_passages,
            "seconds": seconds, "passages_per_second": written as f64 / seconds,
        })
    );
    Ok(())
}
