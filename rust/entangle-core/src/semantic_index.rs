//! SQLite is the source of truth for the selected model and committed passage vectors.
use crate::semantic::{decode_f32_le, encode_f32_le, SemanticHit};
use crate::{passage_row, CoreError, Passage, Store, PASSAGE_COLUMNS, PASSAGE_JOIN};
use rusqlite::{params, Connection, OptionalExtension, TransactionBehavior};

/// Bump when preprocessing, pooling or the persisted vector representation changes.
const EMBEDDING_VERSION: u32 = 1;

#[derive(Clone, Debug)]
pub struct SemanticModel {
    pub fingerprint: String,
    pub model_id: String,
    pub model_version: String,
    pub dimensions: u32,
    pub auto_index: bool,
    pub last_error: Option<String>,
}

#[derive(Debug)]
pub struct SemanticProgress {
    pub model: Option<SemanticModel>,
    pub embedded_passages: u32,
    pub total_passages: u32,
}

pub struct SemanticPassage {
    pub rowid: i64,
    pub id: String,
    pub text: String,
}

impl Store {
    pub fn semantic_model(&self) -> Result<Option<SemanticModel>, CoreError> {
        Ok(self
            .connection
            .query_row(
                "SELECT fingerprint,model_id,model_version,dimensions,auto_index,last_error
             FROM semantic_model WHERE selected=1 AND embedding_version=?1",
                [EMBEDDING_VERSION],
                |row| {
                    Ok(SemanticModel {
                        fingerprint: row.get(0)?,
                        model_id: row.get(1)?,
                        model_version: row.get(2)?,
                        dimensions: row.get(3)?,
                        auto_index: row.get(4)?,
                        last_error: row.get(5)?,
                    })
                },
            )
            .optional()?)
    }

    pub fn select_semantic_model(
        &mut self,
        fingerprint: &str,
        model_id: &str,
        model_version: &str,
        dimensions: u32,
    ) -> Result<Option<String>, CoreError> {
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let previous = tx
            .query_row(
                "SELECT fingerprint,auto_index FROM semantic_model WHERE selected=1",
                [],
                |row| Ok((row.get::<_, String>(0)?, row.get::<_, bool>(1)?)),
            )
            .optional()?;
        tx.execute(
            "DELETE FROM semantic_model WHERE fingerprint<>?1 OR dimensions<>?2 OR embedding_version<>?3",
            params![fingerprint, dimensions, EMBEDDING_VERSION],
        )?;
        tx.execute(
            "INSERT INTO semantic_model(selected,fingerprint,model_id,model_version,dimensions,embedding_version,auto_index)
             VALUES (1,?1,?2,?3,?4,?5,?6) ON CONFLICT(selected) DO NOTHING",
            params![
                fingerprint, model_id, model_version, dimensions, EMBEDDING_VERSION,
                previous.as_ref().is_some_and(|(_, auto_index)| *auto_index),
            ],
        )?;
        tx.commit()?;
        self.invalidate_caches();
        Ok(previous
            .map(|(old, _)| old)
            .filter(|old| old != fingerprint))
    }

    pub fn remove_semantic_model(&mut self) -> Result<Option<String>, CoreError> {
        let previous = self
            .connection
            .query_row(
                "DELETE FROM semantic_model WHERE selected=1 RETURNING fingerprint",
                [],
                |row| row.get(0),
            )
            .optional()?;
        self.invalidate_caches();
        Ok(previous)
    }

    pub fn set_semantic_auto_index(
        &self,
        fingerprint: &str,
        enabled: bool,
    ) -> Result<bool, CoreError> {
        Ok(self.connection.execute(
            "UPDATE semantic_model SET auto_index=?2,last_error=CASE WHEN ?2 THEN NULL ELSE last_error END
             WHERE fingerprint=?1 AND embedding_version=?3",
            params![fingerprint, enabled, EMBEDDING_VERSION],
        )? != 0)
    }

    pub fn set_semantic_error(&self, fingerprint: &str, error: &str) -> Result<(), CoreError> {
        self.connection.execute(
            "UPDATE semantic_model SET last_error=?2 WHERE fingerprint=?1 AND embedding_version=?3 AND auto_index=1",
            params![fingerprint, error, EMBEDDING_VERSION],
        )?;
        Ok(())
    }

    pub fn semantic_progress(&self) -> Result<SemanticProgress, CoreError> {
        let model = self.semantic_model()?;
        let (embedded_passages, total_passages) = self.connection.query_row(
            "SELECT (SELECT count(*) FROM semantic_vectors WHERE fingerprint=?1 AND dimensions=?2
                        AND embedding_version=?3 AND length(vector_blob)=dimensions*4),
                    (SELECT count(*) FROM passages)",
            params![
                model.as_ref().map(|model| model.fingerprint.as_str()),
                model.as_ref().map(|model| model.dimensions),
                EMBEDDING_VERSION,
            ],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )?;
        Ok(SemanticProgress {
            model,
            embedded_passages,
            total_passages,
        })
    }

    /// Validate persisted records once when opening an indexing job. Read one vector at a time.
    pub fn repair_semantic_vectors(&mut self, model: &SemanticModel) -> Result<(), CoreError> {
        let mut after = i64::MIN;
        loop {
            let corrupt = {
                let mut stmt = self.connection.prepare_cached(
                    "SELECT rowid,vector_blob,checksum FROM semantic_vectors
                     WHERE rowid>?1 AND fingerprint=?2 AND dimensions=?3 AND embedding_version=?4
                     ORDER BY rowid",
                )?;
                let mut rows = stmt.query(params![
                    after,
                    model.fingerprint,
                    model.dimensions,
                    EMBEDDING_VERSION,
                ])?;
                let mut corrupt = Vec::new();
                while let Some(row) = rows.next()? {
                    let valid = row
                        .get_ref(1)?
                        .as_blob()
                        .ok()
                        .zip(row.get::<_, u32>(2).ok())
                        .is_some_and(|(blob, checksum)| {
                            valid_blob(blob, checksum, model.dimensions)
                        });
                    if !valid {
                        after = row.get(0)?;
                        corrupt.push(after);
                        if corrupt.len() == 128 {
                            break;
                        }
                    }
                }
                corrupt
            };
            if corrupt.is_empty() {
                return Ok(());
            }
            let tx = self
                .connection
                .transaction_with_behavior(TransactionBehavior::Immediate)?;
            {
                let mut delete = tx.prepare_cached(
                    "DELETE FROM semantic_vectors WHERE rowid=?1 AND fingerprint=?2",
                )?;
                for rowid in &corrupt {
                    delete.execute(params![rowid, model.fingerprint])?;
                }
            }
            tx.commit()?;
            self.invalidate_caches();
            if corrupt.len() < 128 {
                return Ok(());
            }
        }
    }

    pub fn semantic_batch(
        &self,
        model: &SemanticModel,
        after: i64,
        limit: u32,
    ) -> Result<Vec<SemanticPassage>, CoreError> {
        let mut stmt = self.connection.prepare_cached(
            "SELECT p.rowid,p.id,p.text FROM passages p
             WHERE p.rowid>?1 AND NOT EXISTS (
                SELECT 1 FROM semantic_vectors v WHERE v.passage_id=p.id AND v.fingerprint=?2
                AND v.dimensions=?3 AND v.embedding_version=?4
             ) ORDER BY p.rowid LIMIT ?5",
        )?;
        let rows = stmt.query_map(
            params![
                after,
                model.fingerprint,
                model.dimensions,
                EMBEDDING_VERSION,
                limit.clamp(1, 128)
            ],
            |row| {
                Ok(SemanticPassage {
                    rowid: row.get(0)?,
                    id: row.get(1)?,
                    text: row.get(2)?,
                })
            },
        )?;
        Ok(rows.collect::<Result<_, _>>()?)
    }

    /// A stale job can finish inference after model replacement or passage deletion.
    /// Recheck both under the write transaction before publishing any vectors.
    pub fn persist_semantic_batch(
        &mut self,
        model: &SemanticModel,
        passages: &[SemanticPassage],
        vectors: &[Vec<f32>],
    ) -> Result<usize, CoreError> {
        if passages.len() != vectors.len()
            || vectors
                .iter()
                .any(|vector| !normalized(vector, model.dimensions))
        {
            return Err(CoreError::Validation(
                "Malformed semantic vector batch".into(),
            ));
        }
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let mut written = 0;
        {
            let mut stmt = tx.prepare_cached(
                "INSERT INTO semantic_vectors(passage_id,fingerprint,dimensions,embedding_version,vector_blob,checksum)
                 SELECT p.id,m.fingerprint,m.dimensions,m.embedding_version,?6,?7
                 FROM passages p JOIN semantic_model m ON m.selected=1
                 WHERE p.id=?1 AND p.text=?2 AND m.fingerprint=?3 AND m.dimensions=?4 AND m.embedding_version=?5
                 ON CONFLICT(passage_id) DO NOTHING",
            )?;
            for (passage, vector) in passages.iter().zip(vectors) {
                let bytes = encode_f32_le(vector);
                let checksum = crc32fast::hash(&bytes);
                written += stmt.execute(params![
                    passage.id,
                    passage.text,
                    model.fingerprint,
                    model.dimensions,
                    EMBEDDING_VERSION,
                    bytes,
                    checksum,
                ])?;
            }
        }
        tx.commit()?;
        if written != 0 {
            self.invalidate_caches();
        }
        Ok(written)
    }

    pub fn dense_neighbors(
        &self,
        passage_id: &str,
        other_books_only: bool,
        limit: usize,
    ) -> Result<Vec<(Passage, f64)>, CoreError> {
        let Some(source) = read_passage(&self.connection, passage_id)? else {
            return Err(CoreError::Validation("Unknown source passage".into()));
        };
        Ok(dense_hits(
            &self.connection,
            &source,
            other_books_only,
            limit.clamp(1, 100),
            -1.0,
        )?
        .unwrap_or_default()
        .into_iter()
        .map(|hit| (hit.passage, hit.similarity))
        .collect())
    }
}

fn normalized(vector: &[f32], dimensions: u32) -> bool {
    vector.len() == dimensions as usize
        && (vector.iter().map(|v| v * v).sum::<f32>() - 1.0).abs() < 0.002
}

fn valid_blob(blob: &[u8], checksum: u32, dimensions: u32) -> bool {
    blob.len() == dimensions as usize * 4 && crc32fast::hash(blob) == checksum
}

#[inline]
fn dot_f32_le(source: &[f32], blob: &[u8]) -> f32 {
    let mut s0 = 0.0_f32;
    let mut s1 = 0.0_f32;
    let mut s2 = 0.0_f32;
    let mut s3 = 0.0_f32;
    let mut src_chunks = source.chunks_exact(4);
    let mut blob_chunks = blob.chunks_exact(16);
    for (sc, bc) in src_chunks.by_ref().zip(blob_chunks.by_ref()) {
        let b0 = f32::from_le_bytes([bc[0], bc[1], bc[2], bc[3]]);
        let b1 = f32::from_le_bytes([bc[4], bc[5], bc[6], bc[7]]);
        let b2 = f32::from_le_bytes([bc[8], bc[9], bc[10], bc[11]]);
        let b3 = f32::from_le_bytes([bc[12], bc[13], bc[14], bc[15]]);
        s0 += sc[0] * b0;
        s1 += sc[1] * b1;
        s2 += sc[2] * b2;
        s3 += sc[3] * b3;
    }
    let mut sum = (s0 + s1) + (s2 + s3);
    for (&x, y) in src_chunks
        .remainder()
        .iter()
        .zip(blob_chunks.remainder().chunks_exact(4))
    {
        sum += x * f32::from_le_bytes([y[0], y[1], y[2], y[3]]);
    }
    sum
}

fn is_other_document(
    conn: &Connection,
    passage_id: &str,
    excluded_doc: &str,
) -> Result<bool, CoreError> {
    let mut stmt = conn.prepare_cached(
        "SELECT EXISTS(
            SELECT 1 FROM passages p
            JOIN document_editions e ON e.id=p.edition_id
            WHERE p.id=?1 AND e.document_id<>?2
        )",
    )?;
    Ok(stmt.query_row(params![passage_id, excluded_doc], |r| r.get(0))?)
}

/// Some(empty) means that the selected model has a source vector but no eligible hit.
pub(crate) fn dense_hits(
    conn: &Connection,
    source: &Passage,
    other_books_only: bool,
    limit: usize,
    threshold: f32,
) -> Result<Option<Vec<SemanticHit>>, CoreError> {
    let stored = conn.query_row(
        "SELECT m.fingerprint,m.model_id,m.dimensions,v.vector_blob,v.checksum
         FROM semantic_model m JOIN semantic_vectors v USING(fingerprint,dimensions,embedding_version)
         WHERE m.selected=1 AND m.embedding_version=?1 AND v.passage_id=?2",
        params![EMBEDDING_VERSION, source.id],
        |row| {
            let Some((blob, checksum)) = row.get::<_, Vec<u8>>(3).ok().zip(row.get::<_, u32>(4).ok()) else {
                return Ok(None);
            };
            Ok(Some((row.get::<_, String>(0)?, row.get::<_, String>(1)?, row.get::<_, u32>(2)?, blob, checksum)))
        },
    ).optional()?.flatten();
    let Some((fingerprint, model_id, dimensions, source_blob, checksum)) = stored else {
        return Ok(None);
    };
    if !valid_blob(&source_blob, checksum, dimensions) {
        return Ok(None);
    }
    let source_vector = decode_f32_le(&source_blob);
    if !normalized(&source_vector, dimensions) {
        return Ok(None);
    }

    // Scan semantic_vectors sequentially without joining passages/editions on every row.
    // Only candidates that pass threshold and enter the running top-K trigger CRC and document checks.
    let mut stmt = conn.prepare_cached(
        "SELECT v.passage_id,v.vector_blob,v.checksum FROM semantic_vectors v
         WHERE v.fingerprint=?1 AND v.dimensions=?2 AND v.embedding_version=?3",
    )?;
    let excluded = other_books_only.then_some(source.document_id.as_str());
    let expected_bytes = dimensions as usize * 4;
    let mut rows = stmt.query(params![fingerprint, dimensions, EMBEDDING_VERSION])?;
    let mut top = Vec::<(String, f64, f64)>::with_capacity(limit + 1);
    while let Some(row) = rows.next()? {
        let Some((blob, checksum)) = row
            .get_ref(1)?
            .as_blob()
            .ok()
            .zip(row.get::<_, u32>(2).ok())
        else {
            continue;
        };
        if blob.len() != expected_bytes {
            continue;
        }
        // Both vectors are L2-normalized at write time. Checksum is verified before admission into top-K.
        let dot = dot_f32_le(&source_vector, blob);
        if !dot.is_finite() || dot < threshold {
            continue;
        }
        let score = f64::from(dot.clamp(-1.0, 1.0));
        if top.len() == limit && top.last().is_some_and(|last| score < last.2) {
            continue;
        }
        if !valid_blob(blob, checksum, dimensions) {
            continue;
        }
        let id: String = row.get(0)?;
        if id == source.id {
            continue;
        }
        let index = top.partition_point(|(other, _, previous)| {
            *previous > score || (*previous == score && *other < id)
        });
        if index < limit {
            if let Some(excluded_doc) = excluded {
                if !is_other_document(conn, &id, excluded_doc)? {
                    continue;
                }
            }
            top.insert(index, (id, score, score));
            top.truncate(limit);
        }
    }
    let label = format!("{model_id} · {}", &fingerprint[..12]);
    Ok(Some(crate::semantic::hydrate_semantic_hits(
        conn, top, limit, &label, true,
    )?))
}

/// Legacy GGUF rows remain available when a benchmark has explicitly loaded them.
/// A user-selected ONNX model suppresses that legacy channel, including on partial coverage.
pub(crate) fn onnx_selected(conn: &Connection) -> Result<bool, CoreError> {
    Ok(
        conn.query_row("SELECT EXISTS(SELECT 1 FROM semantic_model)", [], |row| {
            row.get(0)
        })?,
    )
}

pub(crate) fn read_passage(conn: &Connection, id: &str) -> Result<Option<Passage>, CoreError> {
    let sql = format!("SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} WHERE p.id=?1");
    Ok(conn.query_row(&sql, [id], passage_row).optional()?)
}
