//! Semantic vector storage, lexical projections, neural embedding
//! integration, and configurable hybrid retrieval weights (`w1 L + w2 C + w3 R + w4 V`).
use crate::models::{EmbeddingStats, Passage, RetrievalWeights};
use crate::relevance;
use crate::{passage_row, CoreError, Store, VectorSearchProfile, PASSAGE_COLUMNS, PASSAGE_JOIN};
use rusqlite::{params, Connection, OptionalExtension, Transaction};
use std::collections::{BTreeMap, BTreeSet, HashMap};

pub(crate) const DISTRIBUTIONAL_MODEL_ID: &str = "corpus-distributional-v1";
const DISTRIBUTIONAL_DIMS: usize = 192;

#[derive(Debug, Clone)]
pub(crate) struct SemanticHit {
    pub passage: Passage,
    pub similarity: f64,
    pub is_neural: bool,
    pub model_id: String,
}

pub(crate) fn encode_f32_le(vec: &[f32]) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(vec.len() * 4);
    for &v in vec {
        bytes.extend_from_slice(&v.to_le_bytes());
    }
    bytes
}

pub(crate) fn decode_f32_le(bytes: &[u8]) -> Vec<f32> {
    bytes
        .chunks_exact(4)
        .map(|c| f32::from_le_bytes([c[0], c[1], c[2], c[3]]))
        .collect()
}

pub(crate) fn l2_normalize(vec: &mut [f32]) -> f64 {
    let sum_sq: f64 = vec.iter().map(|&v| f64::from(v) * f64::from(v)).sum();
    let norm = sum_sq.sqrt();
    if norm > 1e-12 {
        let inv = (1.0 / norm) as f32;
        for v in vec.iter_mut() {
            *v *= inv;
        }
    }
    norm
}

pub(crate) fn cosine_similarity(a: &[f32], b: &[f32]) -> f64 {
    if a.len() != b.len() || a.is_empty() {
        return 0.0;
    }
    let mut dot = 0.0_f64;
    let mut na = 0.0_f64;
    let mut nb = 0.0_f64;
    for (&x, &y) in a.iter().zip(b.iter()) {
        let xf = f64::from(x);
        let yf = f64::from(y);
        dot += xf * yf;
        na += xf * xf;
        nb += yf * yf;
    }
    let denom = na.sqrt() * nb.sqrt();
    if denom <= 1e-12 {
        0.0
    } else {
        (dot / denom).clamp(-1.0, 1.0)
    }
}

/// A fixed projection of Snowball stems and character n-grams. The same representation
/// is used on both sides of every comparison, even as the corpus changes.
fn compute_distributional_vector(text: &str) -> Vec<f32> {
    let mut vec = vec![0.0_f32; DISTRIBUTIONAL_DIMS];
    let terms = relevance::terms(text);
    if terms.is_empty() {
        return vec;
    }
    for term in &terms {
        let weight = 1.5;
        project_prefixed_feature(&mut vec, b"t:", term.as_bytes(), weight * 1.4);

        // Character 3-grams and 4-grams capture subword/root overlap across related terminology
        // (e.g. "cerebellar" <-> "cerebellum", "cardiac" <-> "cardiomyopathy").
        if term.is_ascii() {
            let mut buf = [0_u8; 64];
            let bytes = term.as_bytes();
            let padded_len = bytes.len() + 2;
            if padded_len <= buf.len() {
                buf[0] = b'^';
                buf[1..1 + bytes.len()].copy_from_slice(bytes);
                buf[1 + bytes.len()] = b'$';
                let padded = &buf[..padded_len];
                for (prefix, n) in [(b"g3:".as_slice(), 3usize), (b"g4:".as_slice(), 4usize)] {
                    if padded.len() >= n {
                        for window in padded.windows(n) {
                            project_prefixed_feature(&mut vec, prefix, window, weight * 0.35);
                        }
                    }
                }
                continue;
            }
        }
        let padded = format!("^{term}$");
        let chars: Vec<char> = padded.chars().collect();
        for n in [3usize, 4] {
            let prefix = if n == 3 { "g3:" } else { "g4:" };
            if chars.len() >= n {
                for window in chars.windows(n) {
                    let mut gram_buf = [0_u8; 16];
                    let mut pos = 0usize;
                    let mut fits = true;
                    for &ch in window {
                        if pos + ch.len_utf8() > gram_buf.len() {
                            fits = false;
                            break;
                        }
                        let encoded = ch.encode_utf8(&mut gram_buf[pos..]);
                        pos += encoded.len();
                    }
                    if fits {
                        project_prefixed_feature(
                            &mut vec,
                            prefix.as_bytes(),
                            &gram_buf[..pos],
                            weight * 0.35,
                        );
                    } else {
                        let gram: String = window.iter().collect();
                        project_prefixed_feature(
                            &mut vec,
                            prefix.as_bytes(),
                            gram.as_bytes(),
                            weight * 0.35,
                        );
                    }
                }
            }
        }
    }
    l2_normalize(&mut vec);
    vec
}

#[inline]
fn project_prefixed_feature(vec: &mut [f32], prefix: &[u8], body: &[u8], weight: f32) {
    let mut base: u64 = 0xcbf29ce484222325;
    for &b in prefix {
        base ^= u64::from(b);
        base = base.wrapping_mul(0x100000001b3);
    }
    for &b in body {
        base ^= u64::from(b);
        base = base.wrapping_mul(0x100000001b3);
    }
    base ^= 0xff;
    base = base.wrapping_mul(0x100000001b3);

    let mut h1 = base;
    for &b in b"idx1" {
        h1 ^= u64::from(b);
        h1 = h1.wrapping_mul(0x100000001b3);
    }
    let mut h2 = base;
    for &b in b"idx2" {
        h2 ^= u64::from(b);
        h2 = h2.wrapping_mul(0x100000001b3);
    }
    let dims = vec.len();
    let idx1 = (h1 as usize) % dims;
    let idx2 = (h2 as usize) % dims;
    let sign1 = if (h1 >> 63) == 0 { 1.0_f32 } else { -1.0_f32 };
    let sign2 = if (h2 >> 63) == 0 { 1.0_f32 } else { -1.0_f32 };
    vec[idx1] += sign1 * weight;
    vec[idx2] += sign2 * (weight * 0.7);
}

pub(crate) fn index_distributional_embedding_tx(
    tx: &Transaction<'_>,
    passage_id: &str,
    text: &str,
) -> Result<(), CoreError> {
    if text.split_whitespace().count() < 4 {
        return Ok(());
    }
    let has_neural_model: bool = tx.query_row(
        "SELECT EXISTS(SELECT 1 FROM semantic_model WHERE selected = 1)",
        [],
        |r| r.get(0),
    )?;
    if has_neural_model {
        return Ok(());
    }
    let vec = compute_distributional_vector(text);
    let blob = encode_f32_le(&vec);
    let mut stmt = tx.prepare_cached(
        "INSERT INTO passage_embeddings(passage_id, model_id, dimensions, vector_blob, norm, is_neural)
         VALUES (?1, ?2, ?3, ?4, 1.0, 0)
         ON CONFLICT(passage_id) DO UPDATE SET
         model_id = excluded.model_id,
         dimensions = excluded.dimensions,
         vector_blob = excluded.vector_blob,
         updated_at = CURRENT_TIMESTAMP
         WHERE passage_embeddings.is_neural = 0",
    )?;
    stmt.execute(params![
        passage_id,
        DISTRIBUTIONAL_MODEL_ID,
        DISTRIBUTIONAL_DIMS as u32,
        blob
    ])?;
    Ok(())
}

pub(crate) fn load_retrieval_weights(conn: &Connection, profile_key: &str) -> RetrievalWeights {
    conn.query_row(
        "SELECT profile_key, lexical_weight, concept_weight, relation_weight, vector_weight
         FROM retrieval_weights WHERE profile_key = ?1
         UNION ALL
         SELECT profile_key, lexical_weight, concept_weight, relation_weight, vector_weight
         FROM retrieval_weights WHERE profile_key = 'default'
         LIMIT 1",
        [profile_key],
        |r| {
            Ok(RetrievalWeights {
                profile_key: r.get(0)?,
                lexical_weight: r.get(1)?,
                concept_weight: r.get(2)?,
                relation_weight: r.get(3)?,
                vector_weight: r.get(4)?,
            })
        },
    )
    .unwrap_or(RetrievalWeights {
        profile_key: "default".into(),
        lexical_weight: 0.25,
        concept_weight: 0.25,
        relation_weight: 0.35,
        vector_weight: 0.30,
    })
}

/// Retrieve same-model neural neighbors when available. The offline fallback shortlists
/// passages across the whole FTS index and reranks their fixed lexical projections.
pub(crate) fn semantic_similar_passages_for_store(
    store: &Store,
    source: &Passage,
    other_books_only: bool,
    limit: usize,
) -> Result<Vec<SemanticHit>, CoreError> {
    semantic_similar_passages_for_store_profiled(store, source, other_books_only, limit, None)
}

pub(crate) fn semantic_similar_passages_for_store_profiled(
    store: &Store,
    source: &Passage,
    other_books_only: bool,
    limit: usize,
    profile: Option<&mut VectorSearchProfile>,
) -> Result<Vec<SemanticHit>, CoreError> {
    if let Some(hits) = store.dense_hits_configured_profiled(
        source,
        other_books_only,
        limit,
        0.42,
        None,
        profile,
    )? {
        return Ok(hits);
    }
    semantic_similar_passages_fallback(&store.connection, source, other_books_only, limit)
}

fn semantic_similar_passages_fallback(
    conn: &Connection,
    source: &Passage,
    other_books_only: bool,
    limit: usize,
) -> Result<Vec<SemanticHit>, CoreError> {
    if source.text.split_whitespace().count() < 4 {
        return Ok(Vec::new());
    }

    let selected = crate::semantic_index::onnx_selected(conn)?;
    let source_neural = conn
        .query_row(
            "SELECT model_id, vector_blob FROM passage_embeddings WHERE passage_id = ?1 AND is_neural = 1 AND NOT ?2",
            params![source.id, selected],
            |r| Ok((r.get::<_, String>(0)?, decode_f32_le(&r.get::<_, Vec<u8>>(1)?))),
        )
        .optional()?;
    let excluded_document = other_books_only.then_some(&source.document_id);
    if let Some((model_id, source_vector)) = source_neural {
        let mut stmt = conn.prepare_cached(
            "SELECT pe.passage_id, pe.vector_blob
             FROM passage_embeddings pe
             JOIN passages p ON p.id = pe.passage_id
             JOIN document_editions e ON e.id = p.edition_id
             WHERE pe.model_id = ?1 AND pe.is_neural = 1 AND pe.passage_id <> ?2
               AND (?3 IS NULL OR e.document_id <> ?3)",
        )?;
        let rows = stmt.query_map(params![model_id, source.id, excluded_document], |r| {
            Ok((r.get::<_, String>(0)?, r.get::<_, Vec<u8>>(1)?))
        })?;
        let mut hits = Vec::new();
        for row in rows {
            let (id, blob) = row?;
            let similarity = cosine_similarity(&source_vector, &decode_f32_le(&blob));
            if similarity >= 0.42 {
                hits.push((id, similarity, similarity));
            }
        }
        if !hits.is_empty() {
            return hydrate_semantic_hits(conn, hits, limit, &model_id, true);
        }
    }

    let expression = bm25_expression(conn, &source.text, 20)?;
    if expression.is_empty() {
        return Ok(Vec::new());
    }

    let mut stmt = conn.prepare_cached(
        "WITH candidates AS MATERIALIZED (
             SELECT p.rowid AS passage_rowid, bm25(passages_fts) AS rank
             FROM passages_fts
             JOIN passages p ON p.rowid=passages_fts.rowid
             JOIN document_editions e ON e.id=p.edition_id
             WHERE passages_fts MATCH ?1 AND p.id<>?2 AND (?3 IS NULL OR e.document_id<>?3)
             ORDER BY rank, p.rowid LIMIT 128
         )
         SELECT p.id, p.text, pe.vector_blob
         FROM candidates JOIN passages p ON p.rowid=candidates.passage_rowid
         LEFT JOIN passage_embeddings pe ON pe.passage_id=p.id AND pe.model_id=?4 AND pe.is_neural=0
         ORDER BY candidates.rank, candidates.passage_rowid",
    )?;
    let rows = stmt.query_map(
        params![
            expression,
            source.id,
            excluded_document,
            DISTRIBUTIONAL_MODEL_ID
        ],
        |r| {
            Ok((
                r.get::<_, String>(0)?,
                r.get::<_, String>(1)?,
                r.get::<_, Option<Vec<u8>>>(2)?,
            ))
        },
    )?;
    let source_vector = compute_distributional_vector(&source.text);
    let mut hits = Vec::new();
    for (rank, row) in rows.enumerate() {
        let (id, text, blob) = row?;
        if text.split_whitespace().count() < 4 {
            continue;
        }
        let candidate = blob
            .map(|bytes| decode_f32_le(&bytes))
            .unwrap_or_else(|| compute_distributional_vector(&text));
        let cosine = cosine_similarity(&source_vector, &candidate);
        if cosine >= 0.24 {
            // Reward lexical evidence independently of collisions in the hashed projection.
            let rank_bonus = 0.2 * 12.0 / (12.0 + rank as f64);
            hits.push((id, cosine, cosine + rank_bonus));
        }
    }
    hydrate_semantic_hits(conn, hits, limit, DISTRIBUTIONAL_MODEL_ID, false)
}

pub(crate) fn batch_passage_terms_df(
    conn: &Connection,
    terms: &[&str],
) -> Result<HashMap<String, u32>, CoreError> {
    const BATCH_SIZE: usize = 32;
    let mut unique: Vec<&str> = terms.to_vec();
    unique.sort_unstable();
    unique.dedup();
    let mut out = HashMap::with_capacity(unique.len());
    if unique.is_empty() {
        return Ok(out);
    }
    let mut stmt = conn.prepare_cached(
        "SELECT term, doc FROM passage_terms
         WHERE term IN (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,?25,?26,?27,?28,?29,?30,?31,?32)",
    )?;
    for chunk in unique.chunks(BATCH_SIZE) {
        let mut slots: [Option<&str>; BATCH_SIZE] = [None; BATCH_SIZE];
        for (slot, &term) in slots.iter_mut().zip(chunk.iter()) {
            *slot = Some(term);
        }
        let mut rows = stmt.query(rusqlite::params_from_iter(slots))?;
        while let Some(row) = rows.next()? {
            let term: String = row.get(0)?;
            let doc: u32 = row.get(1)?;
            out.insert(term, doc);
        }
    }
    Ok(out)
}

pub(crate) fn hydrate_semantic_hits_by_rowid(
    conn: &Connection,
    scored: Vec<(i64, f64)>,
    limit: usize,
    model_id: &str,
    is_neural: bool,
) -> Result<Vec<SemanticHit>, CoreError> {
    const BATCH_SIZE: usize = 32;
    if scored.is_empty() {
        return Ok(Vec::new());
    }
    let sql = format!(
        "SELECT p.rowid, {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN}
         WHERE p.rowid IN (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,?25,?26,?27,?28,?29,?30,?31,?32)"
    );
    let mut stmt = conn.prepare_cached(&sql)?;
    let mut by_rowid = HashMap::with_capacity(scored.len());
    let rowids: Vec<i64> = scored.iter().map(|(rid, _)| *rid).collect();
    for chunk in rowids.chunks(BATCH_SIZE) {
        let mut slots: [Option<i64>; BATCH_SIZE] = [None; BATCH_SIZE];
        for (slot, &rid) in slots.iter_mut().zip(chunk.iter()) {
            *slot = Some(rid);
        }
        let mut rows = stmt.query(rusqlite::params_from_iter(slots))?;
        while let Some(row) = rows.next()? {
            let rid: i64 = row.get(0)?;
            let passage = crate::passage_row_at(row, 1)?;
            by_rowid.insert(rid, passage);
        }
    }
    let mut hydrated: Vec<SemanticHit> = scored
        .into_iter()
        .filter_map(|(rid, similarity)| {
            by_rowid.remove(&rid).map(|passage| SemanticHit {
                passage,
                similarity,
                is_neural,
                model_id: model_id.to_owned(),
            })
        })
        .collect();
    hydrated.sort_by(|a, b| {
        b.similarity
            .total_cmp(&a.similarity)
            .then_with(|| a.passage.id.cmp(&b.passage.id))
    });
    hydrated.truncate(limit);
    Ok(hydrated)
}

pub(crate) fn bm25_expression(
    conn: &Connection,
    text: &str,
    limit: usize,
) -> Result<String, CoreError> {
    let terms = relevance::surface_terms(text);
    if terms.is_empty() {
        return Ok(String::new());
    }
    let words: Vec<&str> = terms.values().map(String::as_str).collect();
    let df_map = batch_passage_terms_df(conn, &words)?;
    let mut ranked_terms = Vec::with_capacity(terms.len());
    for (stem, word) in &terms {
        let df = df_map.get(word.as_str()).copied().unwrap_or(0);
        // Terms seen across multiple passages help BM25 discriminate. Keep inflected
        // forms and prefix matches available even if the exact form occurs only once.
        ranked_terms.push((df < 2, df, stem, word));
    }
    ranked_terms.sort_unstable();
    Ok(ranked_terms
        .iter()
        .take(limit)
        .map(|(_, _, stem, word)| {
            let stem = stem.replace('"', "");
            let word = word.replace('"', "");
            if stem == word {
                format!("\"{word}\"*")
            } else {
                format!("(\"{word}\" OR \"{stem}\"*)")
            }
        })
        .collect::<Vec<_>>()
        .join(" OR "))
}

pub(crate) fn hydrate_semantic_hits(
    conn: &Connection,
    mut scored: Vec<(String, f64, f64)>,
    limit: usize,
    model_id: &str,
    is_neural: bool,
) -> Result<Vec<SemanticHit>, CoreError> {
    const BATCH_SIZE: usize = 32;
    scored.sort_by(|a, b| b.2.total_cmp(&a.2).then_with(|| a.0.cmp(&b.0)));
    scored.truncate(limit);
    if scored.is_empty() {
        return Ok(Vec::new());
    }

    let sql = format!(
        "SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN}
         WHERE p.id IN (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,?25,?26,?27,?28,?29,?30,?31,?32)"
    );
    let mut stmt = conn.prepare_cached(&sql)?;
    let mut by_id = HashMap::with_capacity(scored.len());
    let ids: Vec<&str> = scored.iter().map(|(id, _, _)| id.as_str()).collect();
    for chunk in ids.chunks(BATCH_SIZE) {
        let mut slots: [Option<&str>; BATCH_SIZE] = [None; BATCH_SIZE];
        for (slot, &id) in slots.iter_mut().zip(chunk.iter()) {
            *slot = Some(id);
        }
        let mut rows = stmt.query(rusqlite::params_from_iter(slots))?;
        while let Some(row) = rows.next()? {
            let passage = passage_row(row)?;
            by_id.insert(passage.id.clone(), passage);
        }
    }

    let mut out = Vec::with_capacity(scored.len());
    for (id, similarity, _) in scored {
        if let Some(passage) = by_id.remove(&id) {
            out.push(SemanticHit {
                passage,
                similarity,
                is_neural,
                model_id: model_id.to_owned(),
            });
        }
    }
    Ok(out)
}

/// Reusable per-query lookup for `pairwise_vector_similarity`, avoiding redundant SQL
/// round trips and recomputation of the source passage's distributional vector.
pub(crate) struct SourceVectorContext {
    source_text: String,
    model_key: Option<(String, i32)>,
    stored_source_vec: Option<Vec<f32>>,
    dist_source_vec: Option<Vec<f32>>,
    cache: HashMap<String, f64>,
}

impl SourceVectorContext {
    pub(crate) fn load(conn: &Connection, source: &Passage) -> Result<Self, CoreError> {
        let s_row = conn
            .prepare_cached(
                "SELECT model_id, is_neural, vector_blob FROM passage_embeddings WHERE passage_id = ?1
                 AND (is_neural=0 OR NOT EXISTS(SELECT 1 FROM semantic_model))",
            )?
            .query_row([&source.id], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, i32>(1)?,
                    r.get::<_, Vec<u8>>(2)?,
                ))
            })
            .optional()?;
        let (model_key, stored_source_vec) = match s_row {
            Some((mid, is_neural, s_blob)) => {
                (Some((mid, is_neural)), Some(decode_f32_le(&s_blob)))
            }
            None => (None, None),
        };
        Ok(Self {
            source_text: source.text.clone(),
            model_key,
            stored_source_vec,
            dist_source_vec: None,
            cache: HashMap::new(),
        })
    }

    fn distributional_source(&mut self) -> &[f32] {
        self.dist_source_vec
            .get_or_insert_with(|| compute_distributional_vector(&self.source_text))
    }

    pub(crate) fn preload(
        &mut self,
        conn: &Connection,
        candidates: &[&Passage],
    ) -> Result<(), CoreError> {
        const BATCH_SIZE: usize = 32;
        let missing: Vec<&Passage> = candidates
            .iter()
            .copied()
            .filter(|c| !self.cache.contains_key(&c.id))
            .collect();
        if missing.is_empty() {
            return Ok(());
        }
        let mut fetched_blobs: HashMap<String, Vec<u8>> = HashMap::new();
        if let Some((mid, is_neural)) = &self.model_key {
            let mut stmt = conn.prepare_cached(
                "SELECT passage_id, model_id, is_neural, vector_blob FROM passage_embeddings
                 WHERE passage_id IN (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,?25,?26,?27,?28,?29,?30,?31,?32)",
            )?;
            let ids: Vec<&str> = missing.iter().map(|p| p.id.as_str()).collect();
            for chunk in ids.chunks(BATCH_SIZE) {
                let mut slots: [Option<&str>; BATCH_SIZE] = [None; BATCH_SIZE];
                for (slot, &id) in slots.iter_mut().zip(chunk.iter()) {
                    *slot = Some(id);
                }
                let mut rows = stmt.query(rusqlite::params_from_iter(slots))?;
                while let Some(row) = rows.next()? {
                    let pid: String = row.get(0)?;
                    let row_mid: String = row.get(1)?;
                    let row_neural: i32 = row.get(2)?;
                    if row_mid == *mid && row_neural == *is_neural {
                        fetched_blobs.insert(pid, row.get(3)?);
                    }
                }
            }
        }
        for cand in missing {
            if self.cache.contains_key(&cand.id) {
                continue;
            }
            let sim = if let (Some(sv), Some(c_blob)) =
                (&self.stored_source_vec, fetched_blobs.get(&cand.id))
            {
                let cv = decode_f32_le(c_blob);
                cosine_similarity(sv, &cv).max(0.0)
            } else {
                let sv = self.distributional_source();
                let cv = compute_distributional_vector(&cand.text);
                cosine_similarity(sv, &cv).max(0.0)
            };
            self.cache.insert(cand.id.clone(), sim);
        }
        Ok(())
    }

    pub(crate) fn similarity(
        &mut self,
        conn: &Connection,
        candidate: &Passage,
    ) -> Result<f64, CoreError> {
        if let Some(&sim) = self.cache.get(&candidate.id) {
            return Ok(sim);
        }
        self.preload(conn, &[candidate])?;
        Ok(self.cache.get(&candidate.id).copied().unwrap_or(0.0))
    }
}

/// Compute cosine similarity between `source` and a specific candidate passage ID using stored embeddings.
pub(crate) fn pairwise_vector_similarity(
    conn: &Connection,
    source: &Passage,
    candidate: &Passage,
) -> f64 {
    let pair: Option<(Vec<f32>, Vec<f32>)> = (|| -> rusqlite::Result<Option<(Vec<f32>, Vec<f32>)>> {
        let s_row = conn
            .query_row(
                "SELECT model_id, is_neural, vector_blob FROM passage_embeddings WHERE passage_id = ?1
                 AND (is_neural=0 OR NOT EXISTS(SELECT 1 FROM semantic_model))",
                [&source.id],
                |r| Ok((r.get::<_, String>(0)?, r.get::<_, i32>(1)?, r.get::<_, Vec<u8>>(2)?)),
            )
            .optional()?;
        let Some((mid, is_neural, s_blob)) = s_row else {
            return Ok(None);
        };
        let c_blob: Option<Vec<u8>> = conn
            .query_row(
                "SELECT vector_blob FROM passage_embeddings WHERE passage_id = ?1 AND model_id = ?2 AND is_neural = ?3",
                params![candidate.id, mid, is_neural],
                |r| r.get(0),
            )
            .optional()?;
        Ok(c_blob.map(|cb| (decode_f32_le(&s_blob), decode_f32_le(&cb))))
    })()
    .ok()
    .flatten();

    if let Some((sv, cv)) = pair {
        cosine_similarity(&sv, &cv).max(0.0)
    } else {
        let sv = compute_distributional_vector(&source.text);
        let cv = compute_distributional_vector(&candidate.text);
        cosine_similarity(&sv, &cv).max(0.0)
    }
}

impl Store {
    pub fn store_passage_embedding(
        &mut self,
        passage_id: &str,
        model_id: &str,
        vector: &[f32],
        is_neural: bool,
    ) -> Result<(), CoreError> {
        if vector.is_empty() || vector.iter().any(|v| !v.is_finite()) {
            return Err(CoreError::Validation(
                "Embedding vector must be non-empty and finite".into(),
            ));
        }
        let exists: bool = self.connection.query_row(
            "SELECT EXISTS(SELECT 1 FROM passages WHERE id = ?1)",
            [passage_id],
            |r| r.get(0),
        )?;
        if !exists {
            return Err(CoreError::Validation(format!(
                "Passage '{passage_id}' does not exist"
            )));
        }
        let mut normalized = vector.to_vec();
        let norm = l2_normalize(&mut normalized);
        let blob = encode_f32_le(&normalized);
        self.connection.execute(
            "INSERT INTO passage_embeddings(passage_id, model_id, dimensions, vector_blob, norm, is_neural)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(passage_id) DO UPDATE SET
             model_id = excluded.model_id,
             dimensions = excluded.dimensions,
             vector_blob = excluded.vector_blob,
             norm = excluded.norm,
             is_neural = excluded.is_neural,
             updated_at = CURRENT_TIMESTAMP",
            params![
                passage_id,
                model_id.trim(),
                normalized.len() as u32,
                blob,
                norm,
                i32::from(is_neural)
            ],
        )?;
        self.invalidate_caches();
        Ok(())
    }

    pub fn embedding_stats(&self) -> Result<EmbeddingStats, CoreError> {
        let total_passages: u32 =
            self.connection
                .query_row("SELECT count(*) FROM passages", [], |r| r.get(0))?;
        let embedded_passages: u32 =
            self.connection
                .query_row("SELECT count(*) FROM passage_embeddings", [], |r| r.get(0))?;
        let neural_passages: u32 = self.connection.query_row(
            "SELECT count(*) FROM passage_embeddings WHERE is_neural = 1",
            [],
            |r| r.get(0),
        )?;
        let active_model_id: Option<String> = self
            .connection
            .query_row(
                "SELECT model_id FROM passage_embeddings ORDER BY is_neural DESC, updated_at DESC LIMIT 1",
                [],
                |r| r.get(0),
            )
            .optional()?;
        Ok(EmbeddingStats {
            total_passages,
            embedded_passages,
            neural_passages,
            active_model_id,
        })
    }

    pub fn retrieval_weights(&self, profile_key: &str) -> Result<RetrievalWeights, CoreError> {
        Ok(load_retrieval_weights(&self.connection, profile_key))
    }

    pub fn set_retrieval_weights(&mut self, weights: &RetrievalWeights) -> Result<(), CoreError> {
        for w in [
            weights.lexical_weight,
            weights.concept_weight,
            weights.relation_weight,
            weights.vector_weight,
        ] {
            if !w.is_finite() || !(0.0..=5.0).contains(&w) {
                return Err(CoreError::Validation(
                    "Retrieval weights must be finite and between 0.0 and 5.0".into(),
                ));
            }
        }
        let key = if weights.profile_key.trim().is_empty() {
            "default"
        } else {
            weights.profile_key.trim()
        };
        self.connection.execute(
            "INSERT INTO retrieval_weights(profile_key, lexical_weight, concept_weight, relation_weight, vector_weight)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(profile_key) DO UPDATE SET
             lexical_weight = excluded.lexical_weight,
             concept_weight = excluded.concept_weight,
             relation_weight = excluded.relation_weight,
             vector_weight = excluded.vector_weight,
             updated_at = CURRENT_TIMESTAMP",
            params![
                key,
                weights.lexical_weight,
                weights.concept_weight,
                weights.relation_weight,
                weights.vector_weight
            ],
        )?;
        self.invalidate_caches();
        Ok(())
    }
}

/// Bounded specificity weight for a concept based on its inverse document frequency across passages.
/// Generic boilerplate concepts with hundreds of mentions are downweighted cleanly while small
/// test databases keep uniform specificity.
pub(crate) fn concept_specificity(
    conn: &Connection,
    concept_id: &str,
    total_passages: u64,
) -> Result<(u32, f64), CoreError> {
    let mut stmt = conn.prepare_cached(
        "SELECT count(*) FROM (SELECT 1 FROM concept_mentions WHERE concept_id = ?1 LIMIT 501)",
    )?;
    let df_capped: u32 = stmt.query_row([concept_id], |row| row.get::<_, u32>(0))?;
    let total_docs = total_passages.max(2) as f64;
    let total_ln = (1.0 + total_docs).ln().max(1.0);
    let specificity = if total_docs <= 20.0 {
        1.0
    } else {
        let df = f64::from(df_capped.max(1)).min(total_docs);
        let idf = (1.0 + (total_docs - df + 0.5) / (df + 0.5)).ln();
        (idf / total_ln).clamp(0.30, 1.0).powf(1.5)
    };
    Ok((df_capped, specificity))
}

/// Reusable per-query context for `concept_overlap_score` so source concepts and
/// equivalence maps are computed once and candidate mentions are fetched in SQL batches.
pub(crate) struct SourceOverlapContext {
    source_concepts: Vec<(String, f64, BTreeMap<String, f64>)>,
    cache: HashMap<String, f64>,
}

impl SourceOverlapContext {
    pub(crate) fn load(conn: &Connection, source_passage_id: &str) -> Result<Self, CoreError> {
        let total: u64 = conn
            .prepare_cached("SELECT count(*) FROM passages")?
            .query_row([], |row| row.get(0))?;
        Self::load_with_total(conn, source_passage_id, total)
    }

    pub(crate) fn load_with_total(
        conn: &Connection,
        source_passage_id: &str,
        total_passages: u64,
    ) -> Result<Self, CoreError> {
        let mut stmt =
            conn.prepare_cached("SELECT concept_id FROM concept_mentions WHERE passage_id = ?1")?;
        let src_ids: BTreeSet<String> = stmt
            .query_map([source_passage_id], |r| r.get::<_, String>(0))?
            .collect::<Result<BTreeSet<_>, _>>()?;
        let mut source_concepts = Vec::with_capacity(src_ids.len());
        for sid in src_ids {
            let (_, specificity) = concept_specificity(conn, &sid, total_passages)?;
            let equivs = crate::terminology::equivalent_concepts(conn, &sid)?
                .into_iter()
                .map(|(cid, (_, conf))| (cid, conf))
                .collect();
            source_concepts.push((sid, specificity, equivs));
        }
        Ok(Self {
            source_concepts,
            cache: HashMap::new(),
        })
    }

    pub(crate) fn preload(
        &mut self,
        conn: &Connection,
        candidate_ids: &[&str],
    ) -> Result<(), CoreError> {
        const BATCH_SIZE: usize = 32;
        if self.source_concepts.is_empty() {
            for &id in candidate_ids {
                self.cache.entry(id.to_owned()).or_insert(0.0);
            }
            return Ok(());
        }
        let mut missing: Vec<&str> = candidate_ids
            .iter()
            .copied()
            .filter(|id| !self.cache.contains_key(*id))
            .collect();
        missing.sort_unstable();
        missing.dedup();
        if missing.is_empty() {
            return Ok(());
        }

        let mut cand_mentions: HashMap<String, BTreeSet<String>> =
            HashMap::with_capacity(missing.len());
        let mut stmt = conn.prepare_cached(
            "SELECT passage_id, concept_id FROM concept_mentions
             WHERE passage_id IN (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,?25,?26,?27,?28,?29,?30,?31,?32)",
        )?;
        for chunk in missing.chunks(BATCH_SIZE) {
            let mut slots: [Option<&str>; BATCH_SIZE] = [None; BATCH_SIZE];
            for (slot, &id) in slots.iter_mut().zip(chunk.iter()) {
                *slot = Some(id);
            }
            let mut rows = stmt.query(rusqlite::params_from_iter(slots))?;
            while let Some(row) = rows.next()? {
                let pid: String = row.get(0)?;
                let cid: String = row.get(1)?;
                cand_mentions.entry(pid).or_default().insert(cid);
            }
        }

        let src_len = self.source_concepts.len();
        for id in missing {
            let score = match cand_mentions.get(id) {
                None => 0.0,
                Some(cand_ids) if cand_ids.is_empty() => 0.0,
                Some(cand_ids) => {
                    let mut matched = 0.0_f64;
                    for (sid, specificity, equivs) in &self.source_concepts {
                        if cand_ids.contains(sid) {
                            matched += *specificity;
                        } else if let Some(best_conf) = cand_ids
                            .iter()
                            .filter_map(|cid| equivs.get(cid).copied())
                            .max_by(f64::total_cmp)
                        {
                            matched += 0.85 * *specificity * best_conf;
                        }
                    }
                    let denom = ((src_len * cand_ids.len()) as f64).sqrt().max(1.0);
                    (matched / denom).min(1.0)
                }
            };
            self.cache.insert(id.to_owned(), score);
        }
        Ok(())
    }

    pub(crate) fn score(
        &mut self,
        conn: &Connection,
        candidate_passage_id: &str,
    ) -> Result<f64, CoreError> {
        if let Some(&cached) = self.cache.get(candidate_passage_id) {
            return Ok(cached);
        }
        self.preload(conn, &[candidate_passage_id])?;
        Ok(self.cache.get(candidate_passage_id).copied().unwrap_or(0.0))
    }
}

/// Compute normalized concept overlap `C` in `[0.0, 1.0]` including concept equivalences.
pub(crate) fn concept_overlap_score(
    conn: &Connection,
    source_passage_id: &str,
    candidate_passage_id: &str,
) -> Result<f64, CoreError> {
    SourceOverlapContext::load(conn, source_passage_id)?.score(conn, candidate_passage_id)
}
