use entangle_core::{SemanticRetrievalConfig, SemanticRetrievalMode, Store};
use rusqlite::Connection;
use serde::Serialize;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs::{self, File};
use std::io::{BufRead, BufReader};
use std::path::{Path, PathBuf};
use std::time::Instant;

#[cfg(target_os = "linux")]
fn advise_dontneed(path: &Path) {
    use std::os::unix::io::AsRawFd;
    const POSIX_FADV_DONTNEED: i32 = 4;
    extern "C" {
        fn posix_fadvise(fd: i32, offset: i64, len: i64, advice: i32) -> i32;
    }
    if let Ok(file) = File::open(path) {
        if let Ok(meta) = file.metadata() {
            unsafe {
                let _ = posix_fadvise(file.as_raw_fd(), 0, meta.len() as i64, POSIX_FADV_DONTNEED);
            }
        }
    }
}

#[cfg(not(target_os = "linux"))]
fn advise_dontneed(_path: &Path) {}

fn read_vm_hwm_kib() -> Option<u64> {
    let status = fs::read_to_string("/proc/self/status").ok()?;
    for line in status.lines() {
        if let Some(rest) = line.strip_prefix("VmHWM:") {
            let num = rest.split_whitespace().next()?.parse::<u64>().ok()?;
            return Some(num);
        }
    }
    None
}

fn dir_size_bytes(path: &Path) -> u64 {
    if !path.exists() {
        return 0;
    }
    let mut total = 0_u64;
    if let Ok(entries) = fs::read_dir(path) {
        for entry in entries.flatten() {
            let p = entry.path();
            if p.is_dir() {
                total += dir_size_bytes(&p);
            } else if let Ok(meta) = p.metadata() {
                total += meta.len();
            }
        }
    }
    total
}

fn percentile_ms(samples: &[f64], p: f64) -> f64 {
    if samples.is_empty() {
        return 0.0;
    }
    let mut sorted = samples.to_vec();
    sorted.sort_by(|a, b| a.total_cmp(b));
    let idx = (((sorted.len() - 1) as f64) * p).round() as usize;
    sorted[idx.min(sorted.len() - 1)]
}

#[derive(Clone)]
struct QrelQuery {
    _topic: String,
    source_passage_id: String,
    positives: HashMap<String, f64>,
    negatives: HashSet<String>,
}

fn load_qrels(path: &Path) -> Result<Vec<QrelQuery>, Box<dyn std::error::Error>> {
    let f = File::open(path)?;
    let rdr = BufReader::new(f);
    let mut by_key: BTreeMap<(String, String), QrelQuery> = BTreeMap::new();
    for (line_no, line) in rdr.lines().enumerate() {
        let line = line?;
        if line_no == 0 || line.trim().is_empty() {
            continue;
        }
        let cols: Vec<&str> = line.split('\t').collect();
        if cols.len() < 4 {
            continue;
        }
        let topic = cols[0].trim().to_string();
        let src = cols[1].trim().to_string();
        let cand = cols[2].trim().to_string();
        let grade: f64 = cols[3].trim().parse().unwrap_or(0.0);
        let entry = by_key
            .entry((topic.clone(), src.clone()))
            .or_insert_with(|| QrelQuery {
                _topic: topic,
                source_passage_id: src,
                positives: HashMap::new(),
                negatives: HashSet::new(),
            });
        if grade > 0.0 {
            entry.positives.insert(cand, grade);
        } else {
            entry.negatives.insert(cand);
        }
    }
    Ok(by_key.into_values().collect())
}

#[derive(Serialize)]
struct QualityMetrics {
    queries: usize,
    total_positives: usize,
    total_explicit_negatives: usize,
    recall_at_5: f64,
    recall_at_20: f64,
    macro_recall_at_5: f64,
    macro_recall_at_20: f64,
    judged_precision_at_5: Option<f64>,
    judged_precision_at_20: Option<f64>,
    precision_at_5_judged_treated_unjudged_as_0: f64,
    precision_at_20_judged_treated_unjudged_as_0: f64,
    avg_unjudged_in_top5: f64,
    avg_unjudged_in_top20: f64,
    known_irrelevant_in_top20: usize,
    precision_caveat: Option<String>,
    mrr_at_20: f64,
    ndcg_at_10: f64,
    ndcg_at_20: f64,
    candidate_recall_at_k: Option<f64>,
}

#[derive(Serialize)]
struct Fp32FidelityRow {
    label: String,
    mode: String,
    candidate_pool_size: usize,
    queries: usize,
    fp32_top5_overlap: f64,
    fp32_top20_overlap: f64,
    fp32_top20_in_binary_candidates_recall: Option<f64>,
    fp32_ndcg_at_10: f64,
}

#[derive(Serialize)]
struct ModeBenchmarkRow {
    label: String,
    mode: String,
    candidate_pool_size: usize,
    quality: QualityMetrics,
    cold_p50_ms: f64,
    cold_p95_ms: f64,
    warm_p50_ms: f64,
    warm_p95_ms: f64,
    e2e_grouped_warm_p50_ms: f64,
    e2e_grouped_warm_p95_ms: f64,
}

#[derive(Serialize)]
struct TableStorageRow {
    name: String,
    before_bytes: u64,
    after_bytes: u64,
}

#[derive(Serialize)]
struct BenchmarkReport {
    source_db: String,
    bench_db: String,
    schema_before: i32,
    schema_after: u32,
    migration_wall_ms: f64,
    db_bytes_before: u64,
    db_bytes_after_pre_vacuum: u64,
    db_bytes_after_vacuum: u64,
    fk_check_errors: i64,
    integrity_check: String,
    storage_tables: Vec<TableStorageRow>,
    hybrid_build_wall_ms: f64,
    hybrid_vector_count: usize,
    hybrid_document_count: usize,
    hybrid_bit1_bytes: u64,
    hybrid_int8_bytes: u64,
    hybrid_metadata_bytes: u64,
    hybrid_total_bytes: u64,
    sqlite_semantic_vectors_bytes_after: u64,
    peak_rss_kib: Option<u64>,
    concept_fts_warm_p50_ms: f64,
    graph_neighborhood_warm_p50_ms: f64,
    results: Vec<ModeBenchmarkRow>,
    fp32_fidelity_120_queries: Vec<Fp32FidelityRow>,
}

fn dcg(rels: &[f64], k: usize) -> f64 {
    rels.iter()
        .take(k)
        .enumerate()
        .map(|(idx, &g)| {
            if g <= 0.0 {
                0.0
            } else {
                (2.0_f64.powf(g) - 1.0) / ((idx + 2) as f64).log2()
            }
        })
        .sum()
}

fn evaluate_rankings(
    queries: &[QrelQuery],
    ranked_top20: &[Vec<String>],
    candidates_k: Option<&[Vec<String>]>,
) -> QualityMetrics {
    let mut micro_hits5 = 0_usize;
    let mut micro_hits20 = 0_usize;
    let mut macro_r5 = 0.0;
    let mut macro_r20 = 0.0;
    let mut p5 = 0.0;
    let mut p20 = 0.0;
    let mut judged5 = 0_usize;
    let mut judged20 = 0_usize;
    let mut judged_rel5 = 0_usize;
    let mut judged_rel20 = 0_usize;
    let mut unjudged5_sum = 0_usize;
    let mut unjudged20_sum = 0_usize;
    let mut mrr20 = 0.0;
    let mut ndcg10 = 0.0;
    let mut ndcg20 = 0.0;
    let mut known_neg = 0_usize;
    let mut total_pos = 0_usize;
    let mut total_neg = 0_usize;
    let mut cand_hits = 0_usize;

    for (qi, q) in queries.iter().enumerate() {
        let pos_count = q.positives.len();
        total_pos += pos_count;
        total_neg += q.negatives.len();
        let top20 = &ranked_top20[qi];

        let mut rels = Vec::with_capacity(top20.len());
        let mut hits5 = 0_usize;
        let mut hits20 = 0_usize;
        let mut first_rr = 0.0;

        for (rank, pid) in top20.iter().take(20).enumerate() {
            if let Some(&grade) = q.positives.get(pid) {
                if rank < 5 {
                    hits5 += 1;
                    judged5 += 1;
                    judged_rel5 += 1;
                }
                hits20 += 1;
                judged20 += 1;
                judged_rel20 += 1;
                if first_rr == 0.0 {
                    first_rr = 1.0 / ((rank + 1) as f64);
                }
                rels.push(grade);
            } else {
                if q.negatives.contains(pid) {
                    known_neg += 1;
                    if rank < 5 {
                        judged5 += 1;
                    }
                    judged20 += 1;
                } else {
                    if rank < 5 {
                        unjudged5_sum += 1;
                    }
                    unjudged20_sum += 1;
                }
                rels.push(0.0);
            }
        }

        let mut ideal: Vec<f64> = q.positives.values().copied().collect();
        ideal.sort_by(|a, b| b.total_cmp(a));
        let idcg10 = dcg(&ideal, 10);
        let idcg20 = dcg(&ideal, 20);

        micro_hits5 += hits5;
        micro_hits20 += hits20;
        macro_r5 += (hits5 as f64) / (pos_count as f64);
        macro_r20 += (hits20 as f64) / (pos_count as f64);
        p5 += (hits5 as f64) / 5.0;
        p20 += (hits20 as f64) / 20.0;
        mrr20 += first_rr;
        if idcg10 > 0.0 {
            ndcg10 += dcg(&rels, 10) / idcg10;
        }
        if idcg20 > 0.0 {
            ndcg20 += dcg(&rels, 20) / idcg20;
        }

        if let Some(cands) = candidates_k {
            let cand_set: HashSet<&str> = cands[qi].iter().map(String::as_str).collect();
            for pid in q.positives.keys() {
                if cand_set.contains(pid.as_str()) {
                    cand_hits += 1;
                }
            }
        }
    }

    let qn = queries.len().max(1) as f64;
    let precision_caveat = if total_neg == 0 {
        Some("No explicit negative (grade 0) judgments in qrels; judged_precision reflects only judged positives against unjudged coverage.".to_string())
    } else {
        None
    };
    QualityMetrics {
        queries: queries.len(),
        total_positives: total_pos,
        total_explicit_negatives: total_neg,
        recall_at_5: (micro_hits5 as f64) / (total_pos.max(1) as f64),
        recall_at_20: (micro_hits20 as f64) / (total_pos.max(1) as f64),
        macro_recall_at_5: macro_r5 / qn,
        macro_recall_at_20: macro_r20 / qn,
        judged_precision_at_5: (judged5 > 0).then(|| (judged_rel5 as f64) / (judged5 as f64)),
        judged_precision_at_20: (judged20 > 0).then(|| (judged_rel20 as f64) / (judged20 as f64)),
        precision_at_5_judged_treated_unjudged_as_0: p5 / qn,
        precision_at_20_judged_treated_unjudged_as_0: p20 / qn,
        avg_unjudged_in_top5: (unjudged5_sum as f64) / qn,
        avg_unjudged_in_top20: (unjudged20_sum as f64) / qn,
        known_irrelevant_in_top20: known_neg,
        precision_caveat,
        mrr_at_20: mrr20 / qn,
        ndcg_at_10: ndcg10 / qn,
        ndcg_at_20: ndcg20 / qn,
        candidate_recall_at_k: candidates_k.map(|_| (cand_hits as f64) / (total_pos.max(1) as f64)),
    }
}

fn query_dbstat(conn: &Connection) -> BTreeMap<String, u64> {
    let mut map = BTreeMap::new();
    let Ok(mut stmt) = conn
        .prepare("SELECT name, sum(pgsize) FROM dbstat GROUP BY name ORDER BY sum(pgsize) DESC")
    else {
        return map;
    };
    if let Ok(rows) = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?))) {
        for r in rows.flatten() {
            map.insert(r.0, r.1.max(0) as u64);
        }
    }
    map
}

fn bench_mode(
    bench_db: &Path,
    sidecar_dir: &Path,
    queries: &[QrelQuery],
    label: &str,
    mode: SemanticRetrievalMode,
    candidate_pool_size: usize,
) -> Result<ModeBenchmarkRow, Box<dyn std::error::Error>> {
    let cfg = SemanticRetrievalConfig {
        mode,
        candidate_pool_size,
    };

    // Cold timing: advise OS page cache DONTNEED on DB (and sidecar) and reopen a fresh Store per query
    let mut cold_ms = Vec::with_capacity(queries.len());
    let mut ranked20: Vec<Vec<String>> = Vec::with_capacity(queries.len());
    let mut cand_k_lists: Option<Vec<Vec<String>>> = match mode {
        SemanticRetrievalMode::HybridBinaryInt8 | SemanticRetrievalMode::BinaryOnly => {
            Some(Vec::with_capacity(queries.len()))
        }
        _ => None,
    };

    for q in queries {
        advise_dontneed(bench_db);
        if sidecar_dir.exists() {
            for entry in fs::read_dir(sidecar_dir).into_iter().flatten().flatten() {
                if entry.path().is_dir() {
                    for f in fs::read_dir(entry.path()).into_iter().flatten().flatten() {
                        advise_dontneed(&f.path());
                    }
                }
            }
        }
        let store = Store::open(bench_db)?;
        store.set_semantic_retrieval_config(cfg);
        let t0 = Instant::now();
        let hits = store.dense_neighbors(&q.source_passage_id, true, 20)?;
        cold_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
        ranked20.push(hits.into_iter().map(|(p, _)| p.id).collect());
        if let Some(ref mut cands) = cand_k_lists {
            cands.push(store.binary_candidate_passage_ids(
                &q.source_passage_id,
                true,
                candidate_pool_size,
            )?);
        }
    }

    // Warm dense retrieval (1 warmup + 3 rounds = 39 timed invocations per config)
    let store = Store::open(bench_db)?;
    store.set_semantic_retrieval_config(cfg);
    let _ = store.dense_neighbors(&queries[0].source_passage_id, true, 20)?;
    let mut warm_ms = Vec::with_capacity(queries.len() * 3);
    for _ in 0..3 {
        for q in queries {
            let t0 = Instant::now();
            let _ = store.dense_neighbors(&q.source_passage_id, true, 20)?;
            warm_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
        }
    }

    // Warm end-to-end grouped fusion retrieval (1 warmup + 2 rounds)
    let _ = store.grouped_passage_relations_uncached(&queries[0].source_passage_id, true, 12)?;
    let mut e2e_ms = Vec::with_capacity(queries.len() * 2);
    for _ in 0..2 {
        for q in queries {
            let t0 = Instant::now();
            let _ = store.grouped_passage_relations_uncached(&q.source_passage_id, true, 12)?;
            e2e_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
        }
    }

    let quality = evaluate_rankings(queries, &ranked20, cand_k_lists.as_deref());

    Ok(ModeBenchmarkRow {
        label: label.to_string(),
        mode: format!("{mode:?}"),
        candidate_pool_size,
        quality,
        cold_p50_ms: percentile_ms(&cold_ms, 0.50),
        cold_p95_ms: percentile_ms(&cold_ms, 0.95),
        warm_p50_ms: percentile_ms(&warm_ms, 0.50),
        warm_p95_ms: percentile_ms(&warm_ms, 0.95),
        e2e_grouped_warm_p50_ms: percentile_ms(&e2e_ms, 0.50),
        e2e_grouped_warm_p95_ms: percentile_ms(&e2e_ms, 0.95),
    })
}

fn eval_fp32_fidelity(bench_db: &Path) -> Result<Vec<Fp32FidelityRow>, Box<dyn std::error::Error>> {
    let sample_ids: Vec<String> = {
        let conn = Connection::open(bench_db)?;
        let mut doc_stmt = conn.prepare("SELECT id FROM documents ORDER BY id")?;
        let doc_ids: Vec<String> = doc_stmt
            .query_map([], |r| r.get(0))?
            .collect::<Result<_, _>>()?;
        let mut p_stmt = conn.prepare(
            "SELECT p.id
             FROM passages p
             JOIN document_editions e ON e.id = p.edition_id
             JOIN semantic_vectors sv ON sv.passage_id = p.id
             WHERE e.document_id = ?1 AND length(p.text) >= 180
             ORDER BY p.ordinal",
        )?;
        let mut out = Vec::new();
        for doc_id in doc_ids {
            let ids: Vec<String> = p_stmt
                .query_map([&doc_id], |r| r.get(0))?
                .collect::<Result<_, _>>()?;
            if ids.is_empty() {
                continue;
            }
            let step = (ids.len() / 10).max(1);
            for pid in ids.into_iter().step_by(step).take(10) {
                out.push(pid);
            }
        }
        out
    };
    let store = Store::open(bench_db)?;
    store.set_semantic_retrieval_config(SemanticRetrievalConfig {
        mode: SemanticRetrievalMode::Fp32Exact,
        candidate_pool_size: 500,
    });
    let mut fp32_top20: Vec<Vec<String>> = Vec::with_capacity(sample_ids.len());
    for pid in &sample_ids {
        let hits = store.dense_neighbors(pid, true, 20)?;
        fp32_top20.push(hits.into_iter().map(|(p, _)| p.id).collect());
    }

    let configs: Vec<(&str, SemanticRetrievalMode, usize)> = vec![
        ("hybrid_k100", SemanticRetrievalMode::HybridBinaryInt8, 100),
        ("hybrid_k250", SemanticRetrievalMode::HybridBinaryInt8, 250),
        ("hybrid_k500", SemanticRetrievalMode::HybridBinaryInt8, 500),
        (
            "hybrid_k1000",
            SemanticRetrievalMode::HybridBinaryInt8,
            1000,
        ),
        (
            "hybrid_k2000",
            SemanticRetrievalMode::HybridBinaryInt8,
            2000,
        ),
        ("int8_full", SemanticRetrievalMode::Int8Exact, 500),
        ("binary_only", SemanticRetrievalMode::BinaryOnly, 500),
    ];

    let mut rows = Vec::with_capacity(configs.len());
    let qn = sample_ids.len().max(1) as f64;
    for (label, mode, k) in configs {
        store.set_semantic_retrieval_config(SemanticRetrievalConfig {
            mode,
            candidate_pool_size: k,
        });
        let mut overlap5_sum = 0.0;
        let mut overlap20_sum = 0.0;
        let mut cand_rec_sum = 0.0;
        let mut ndcg10_sum = 0.0;
        let has_cands = matches!(
            mode,
            SemanticRetrievalMode::HybridBinaryInt8 | SemanticRetrievalMode::BinaryOnly
        );
        for (qi, pid) in sample_ids.iter().enumerate() {
            let ref20 = &fp32_top20[qi];
            let ref5_set: HashSet<&str> = ref20.iter().take(5).map(String::as_str).collect();
            let ref20_set: HashSet<&str> = ref20.iter().map(String::as_str).collect();
            let got: Vec<String> = store
                .dense_neighbors(pid, true, 20)?
                .into_iter()
                .map(|(p, _)| p.id)
                .collect();
            let got5: HashSet<&str> = got.iter().take(5).map(String::as_str).collect();
            let got20: HashSet<&str> = got.iter().map(String::as_str).collect();
            overlap5_sum +=
                (ref5_set.intersection(&got5).count() as f64) / (ref5_set.len().max(1) as f64);
            overlap20_sum +=
                (ref20_set.intersection(&got20).count() as f64) / (ref20_set.len().max(1) as f64);

            // Rank-weighted graded relevance against FP32 top-20 (grade = 20 - rank)
            let grade_map: HashMap<&str, f64> = ref20
                .iter()
                .enumerate()
                .map(|(r, id)| (id.as_str(), ((20 - r) as f64) / 6.0))
                .collect();
            let got_rels: Vec<f64> = got
                .iter()
                .take(10)
                .map(|id| *grade_map.get(id.as_str()).unwrap_or(&0.0))
                .collect();
            let ideal_rels: Vec<f64> = (0..ref20.len().min(10))
                .map(|r| ((20 - r) as f64) / 6.0)
                .collect();
            let idcg10 = dcg(&ideal_rels, 10);
            if idcg10 > 0.0 {
                ndcg10_sum += dcg(&got_rels, 10) / idcg10;
            }

            if has_cands {
                let cands = store.binary_candidate_passage_ids(pid, true, k)?;
                let cand_set: HashSet<&str> = cands.iter().map(String::as_str).collect();
                let hits = ref20
                    .iter()
                    .filter(|id| cand_set.contains(id.as_str()))
                    .count();
                cand_rec_sum += (hits as f64) / (ref20.len().max(1) as f64);
            }
        }
        rows.push(Fp32FidelityRow {
            label: label.to_string(),
            mode: format!("{mode:?}"),
            candidate_pool_size: k,
            queries: sample_ids.len(),
            fp32_top5_overlap: overlap5_sum / qn,
            fp32_top20_overlap: overlap20_sum / qn,
            fp32_top20_in_binary_candidates_recall: has_cands.then(|| cand_rec_sum / qn),
            fp32_ndcg_at_10: ndcg10_sum / qn,
        });
    }
    Ok(rows)
}

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let args: Vec<String> = std::env::args().collect();
    let src_db = args
        .get(1)
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("../.tmp_realtime_probe/collected12_fp32.sqlite"));
    let qrels_path = args
        .get(2)
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("../.tmp_realtime_probe/qrels12_mapped.tsv"));
    let work_dir = args
        .get(3)
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("/tmp/entangle_hybrid_bench"));
    let report_out = work_dir.join("bench_report.json");

    if !src_db.is_file() {
        return Err(format!("Source DB not found: {}", src_db.display()).into());
    }
    if !qrels_path.is_file() {
        return Err(format!("Qrels file not found: {}", qrels_path.display()).into());
    }

    if work_dir.exists() {
        fs::remove_dir_all(&work_dir)?;
    }
    fs::create_dir_all(&work_dir)?;
    let bench_db = work_dir.join("collected12_bench.sqlite");
    fs::copy(&src_db, &bench_db)?;

    let db_bytes_before = fs::metadata(&bench_db)?.len();
    let (schema_before, dbstat_before) = {
        let conn = Connection::open(&bench_db)?;
        let ver: i32 = conn.query_row("PRAGMA user_version", [], |r| r.get(0))?;
        let stats = query_dbstat(&conn);
        (ver, stats)
    };

    let t_mig = Instant::now();
    let store = Store::open(&bench_db)?;
    let migration_wall_ms = t_mig.elapsed().as_secs_f64() * 1000.0;
    let schema_after = store.status()?.schema_version;
    let db_bytes_after_pre_vacuum = fs::metadata(&bench_db)?.len();

    // Run VACUUM to measure actual compacted footprint on disk after v15..v18 optimization
    drop(store);
    Connection::open(&bench_db)?.execute_batch("VACUUM;")?;
    let db_bytes_after_vacuum = fs::metadata(&bench_db)?.len();

    let (fk_check_errors, integrity_check, dbstat_after) = {
        let conn = Connection::open(&bench_db)?;
        let fk: i64 = conn.query_row("SELECT count(*) FROM pragma_foreign_key_check", [], |r| {
            r.get(0)
        })?;
        let integ: String = conn.query_row("PRAGMA integrity_check", [], |r| r.get(0))?;
        let stats = query_dbstat(&conn);
        (fk, integ, stats)
    };

    let mut all_names: HashSet<String> = dbstat_before.keys().cloned().collect();
    all_names.extend(dbstat_after.keys().cloned());
    let mut storage_tables: Vec<TableStorageRow> = all_names
        .into_iter()
        .map(|name| TableStorageRow {
            before_bytes: *dbstat_before.get(&name).unwrap_or(&0),
            after_bytes: *dbstat_after.get(&name).unwrap_or(&0),
            name,
        })
        .collect();
    storage_tables.sort_by(|a, b| {
        b.before_bytes
            .cmp(&a.before_bytes)
            .then_with(|| a.name.cmp(&b.name))
    });

    let sqlite_semantic_vectors_bytes_after = *dbstat_after.get("semantic_vectors").unwrap_or(&0);

    // Build hybrid index using production Store::rebuild_hybrid_semantic_index
    let mut store = Store::open(&bench_db)?;
    let t_build = Instant::now();
    let stats = store
        .rebuild_hybrid_semantic_index()?
        .ok_or("No semantic model/vectors found in source database")?;
    let hybrid_build_wall_ms = t_build.elapsed().as_secs_f64() * 1000.0;
    let sidecar_dir = store
        .sidecar_vector_dir()
        .ok_or("No sidecar directory computed")?;
    let hybrid_total_bytes = dir_size_bytes(&sidecar_dir);

    // Benchmark FTS5 concept search & lazy graph neighborhood queries
    let concept_queries = ["nerve", "humerus", "artery", "trachea", "dopamine", "gluc"];
    let mut fts_ms = Vec::new();
    for _ in 0..5 {
        for q in concept_queries {
            let t0 = Instant::now();
            let _ = store.concepts(q, 20)?;
            fts_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
        }
    }
    let graph_centers = ["c:radial nerve", "c:humerus", "c:trachea", "c:dopamine"];
    let mut graph_ms = Vec::new();
    for _ in 0..5 {
        for c in graph_centers {
            let t0 = Instant::now();
            let _ = store.graph_neighborhood(c, 1, &[], None, 40)?;
            graph_ms.push(t0.elapsed().as_secs_f64() * 1000.0);
        }
    }
    drop(store);

    let queries = load_qrels(&qrels_path)?;

    let mut results = Vec::new();
    results.push(bench_mode(
        &bench_db,
        &sidecar_dir,
        &queries,
        "fp32_sqlite",
        SemanticRetrievalMode::Fp32Exact,
        500,
    )?);
    for &k in &[100_usize, 250, 500, 1000, 2000] {
        results.push(bench_mode(
            &bench_db,
            &sidecar_dir,
            &queries,
            &format!("hybrid_k{k}"),
            SemanticRetrievalMode::HybridBinaryInt8,
            k,
        )?);
    }
    results.push(bench_mode(
        &bench_db,
        &sidecar_dir,
        &queries,
        "int8_full",
        SemanticRetrievalMode::Int8Exact,
        500,
    )?);
    results.push(bench_mode(
        &bench_db,
        &sidecar_dir,
        &queries,
        "binary_only",
        SemanticRetrievalMode::BinaryOnly,
        500,
    )?);

    // 120-query stratified FP32-fidelity evaluation across all 12 books (10 passages per book)
    let fp32_fidelity_120_queries = eval_fp32_fidelity(&bench_db)?;

    let report = BenchmarkReport {
        source_db: src_db.display().to_string(),
        bench_db: bench_db.display().to_string(),
        schema_before,
        schema_after,
        migration_wall_ms,
        db_bytes_before,
        db_bytes_after_pre_vacuum,
        db_bytes_after_vacuum,
        fk_check_errors,
        integrity_check,
        storage_tables,
        hybrid_build_wall_ms,
        hybrid_vector_count: stats.vector_count,
        hybrid_document_count: stats.document_count,
        hybrid_bit1_bytes: stats.bit1_bytes,
        hybrid_int8_bytes: stats.int8_bytes,
        hybrid_metadata_bytes: stats.metadata_bytes,
        hybrid_total_bytes,
        sqlite_semantic_vectors_bytes_after,
        peak_rss_kib: read_vm_hwm_kib(),
        concept_fts_warm_p50_ms: percentile_ms(&fts_ms, 0.50),
        graph_neighborhood_warm_p50_ms: percentile_ms(&graph_ms, 0.50),
        results,
        fp32_fidelity_120_queries,
    };

    let json = serde_json::to_string_pretty(&report)?;
    fs::write(&report_out, &json)?;
    println!("{json}");
    Ok(())
}
