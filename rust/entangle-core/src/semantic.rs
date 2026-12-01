//! Semantic vector storage, lexical projections, neural embedding
//! integration, and configurable hybrid retrieval weights (`w1 L + w2 C + w3 R + w4 V`).
use crate::models::{EmbeddingStats, Passage, RetrievalWeights};
use crate::relevance;
use crate::{passage_row, CoreError, Store, PASSAGE_COLUMNS, PASSAGE_JOIN};
use rusqlite::{params, Connection, OptionalExtension, Transaction};
use std::collections::BTreeSet;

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
pub(crate) fn semantic_similar_passages(
    conn: &Connection,
    source: &Passage,
    other_books_only: bool,
    limit: usize,
) -> Result<Vec<SemanticHit>, CoreError> {
    if source.text.split_whitespace().count() < 4 {
        return Ok(Vec::new());
    }

    let source_neural = conn
        .query_row(
            "SELECT model_id, vector_blob FROM passage_embeddings WHERE passage_id = ?1 AND is_neural = 1",
            [&source.id],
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

    let terms = relevance::surface_terms(&source.text);
    if terms.is_empty() {
        return Ok(Vec::new());
    }
    let mut vocabulary = conn.prepare_cached("SELECT doc FROM passage_terms WHERE term=?1")?;
    let mut ranked_terms = Vec::with_capacity(terms.len());
    for (stem, word) in &terms {
        let df = vocabulary
            .query_row([word], |r| r.get::<_, u32>(0))
            .optional()?
            .unwrap_or(0);
        // Terms seen across multiple passages help BM25 discriminate. Keep inflected
        // forms and prefix matches available even if the exact form occurs only once.
        ranked_terms.push((df < 2, df, stem, word));
    }
    ranked_terms.sort_unstable();
    let expression = ranked_terms
        .iter()
        .take(20)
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
        .join(" OR ");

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

fn hydrate_semantic_hits(
    conn: &Connection,
    mut scored: Vec<(String, f64, f64)>,
    limit: usize,
    model_id: &str,
    is_neural: bool,
) -> Result<Vec<SemanticHit>, CoreError> {
    scored.sort_by(|a, b| b.2.total_cmp(&a.2).then_with(|| a.0.cmp(&b.0)));
    scored.truncate(limit);

    let mut out = Vec::with_capacity(scored.len());
    let sql = format!("SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} WHERE p.id = ?1");
    let mut stmt = conn.prepare_cached(&sql)?;
    for (id, similarity, _) in scored {
        if let Some(passage) = stmt.query_row([&id], passage_row).optional()? {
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

/// Compute cosine similarity between `source` and a specific candidate passage ID using stored embeddings.
pub(crate) fn pairwise_vector_similarity(
    conn: &Connection,
    source: &Passage,
    candidate: &Passage,
) -> f64 {
    let pair: Option<(Vec<f32>, Vec<f32>)> = (|| -> rusqlite::Result<Option<(Vec<f32>, Vec<f32>)>> {
        let s_row = conn
            .query_row(
                "SELECT model_id, is_neural, vector_blob FROM passage_embeddings WHERE passage_id = ?1",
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

    pub fn passages_needing_neural_embedding(
        &self,
        model_id: &str,
        document_id: Option<&str>,
        limit: u32,
    ) -> Result<Vec<(String, String)>, CoreError> {
        let mut stmt = self.connection.prepare(
            "SELECT p.id, p.text
             FROM passages p
             JOIN document_editions e ON e.id = p.edition_id
             WHERE (?2 IS NULL OR e.document_id = ?2)
               AND NOT EXISTS (
                   SELECT 1 FROM passage_embeddings pe
                   WHERE pe.passage_id = p.id AND pe.is_neural = 1 AND pe.model_id = ?1
               )
             ORDER BY p.ordinal ASC
             LIMIT ?3",
        )?;
        let rows = stmt.query_map(params![model_id, document_id, limit.clamp(1, 256)], |r| {
            Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))
        })?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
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

/// Compute normalized concept overlap `C` in `[0.0, 1.0]` including concept equivalences.
pub(crate) fn concept_overlap_score(
    conn: &Connection,
    source_passage_id: &str,
    candidate_passage_id: &str,
) -> Result<f64, CoreError> {
    let mut stmt =
        conn.prepare_cached("SELECT concept_id FROM concept_mentions WHERE passage_id = ?1")?;
    let src_ids: BTreeSet<String> = stmt
        .query_map([source_passage_id], |r| r.get::<_, String>(0))?
        .collect::<Result<BTreeSet<_>, _>>()?;
    let cand_ids: BTreeSet<String> = stmt
        .query_map([candidate_passage_id], |r| r.get::<_, String>(0))?
        .collect::<Result<BTreeSet<_>, _>>()?;
    if src_ids.is_empty() || cand_ids.is_empty() {
        return Ok(0.0);
    }

    let mut matched = 0.0_f64;
    for sid in &src_ids {
        if cand_ids.contains(sid) {
            matched += 1.0;
        } else {
            let equivs = crate::terminology::equivalent_concepts(conn, sid)?;
            if let Some(best_conf) = cand_ids
                .iter()
                .filter_map(|cid| equivs.get(cid).map(|(_, conf)| *conf))
                .max_by(f64::total_cmp)
            {
                matched += 0.85 * best_conf;
            }
        }
    }
    let denom = ((src_ids.len() * cand_ids.len()) as f64).sqrt().max(1.0);
    Ok((matched / denom).min(1.0))
}
