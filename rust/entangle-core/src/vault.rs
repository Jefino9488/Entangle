//! Portable immutable extraction artifacts and mutable user-vault snapshots.
use crate::{
    auto_classification, ensure_concept, ensure_relationship, fnv1a_64, models::RelationshipType,
    resolve_quote_span, CoreError, Store, INSERT_QUEUED_PASSAGE, PROCESSING_VERSION,
};
use rusqlite::{backup::Backup, params, Connection, OptionalExtension, TransactionBehavior};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};

const ARTIFACT_FORMAT_VERSION: u32 = 1;
const VAULT_FORMAT_VERSION: u32 = 1;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ExtractionArtifactPassage {
    pub ordinal: u32,
    pub section: Option<String>,
    pub page_number: Option<u32>,
    pub start_offset: Option<u32>,
    pub end_offset: Option<u32>,
    pub text: String,
    pub extraction_method: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ExtractionArtifact {
    pub format_version: u32,
    pub document_id: String,
    pub title: String,
    pub media_type: String,
    pub content_hash: Option<String>,
    pub file_size_bytes: u64,
    pub processing_version: String,
    pub pdf_page_count: u32,
    pub pdf_skipped_pages: u32,
    pub passages: Vec<ExtractionArtifactPassage>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultCategory {
    pub id: String,
    pub name: String,
    pub keywords: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultDocument {
    pub id: String,
    pub title: String,
    pub media_type: String,
    pub source_provider: String,
    pub source_locator: Option<String>,
    pub remote_etag: Option<String>,
    pub content_hash: Option<String>,
    pub file_size_bytes: u64,
    pub category_id: Option<String>,
    pub category_manual: bool,
    pub page_index: u32,
    pub scroll_offset: u32,
    pub last_read_at: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultAnnotation {
    pub id: String,
    pub document_id: String,
    pub content_hash: Option<String>,
    pub passage_id: Option<String>,
    pub passage_ordinal: Option<u32>,
    pub page_index: u32,
    pub kind: String,
    pub quote: String,
    pub note: String,
    pub color: String,
    pub created_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultConnectionFeedback {
    pub first_document_id: String,
    pub first_content_hash: Option<String>,
    pub first_ordinal: u32,
    pub second_document_id: String,
    pub second_content_hash: Option<String>,
    pub second_ordinal: u32,
    pub vote: i32,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct VaultReaderAssertion {
    pub source_label: String,
    pub target_label: String,
    pub relationship_type: String,
    pub document_id: String,
    pub content_hash: Option<String>,
    pub passage_ordinal: u32,
    pub excerpt_quote: String,
    pub claim_summary: String,
    pub confidence: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct UserKnowledgeVault {
    pub format_version: u32,
    pub exported_at: String,
    pub categories: Vec<VaultCategory>,
    pub documents: Vec<VaultDocument>,
    pub annotations: Vec<VaultAnnotation>,
    pub connection_feedback: Vec<VaultConnectionFeedback>,
    pub reader_assertions: Vec<VaultReaderAssertion>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct VaultRestoreReport {
    pub categories_restored: u32,
    pub documents_restored: u32,
    pub annotations_restored: u32,
    pub feedback_restored: u32,
    pub assertions_restored: u32,
}

impl Store {
    /// Copy the committed library, including the FTS, graph and vector tables, without source bytes.
    pub fn export_library_snapshot(&self, path: &str) -> Result<(), CoreError> {
        let mut copy = Connection::open(path)?;
        {
            let backup = Backup::new(&self.connection, &mut copy)?;
            backup.run_to_completion(128, std::time::Duration::from_millis(1), None)?;
        }
        copy.execute_batch(
            "PRAGMA journal_mode=DELETE;
             UPDATE documents SET local_path='/entangle-offline/' || id,cached_locally=0,last_accessed_at=NULL;",
        )?;
        Ok(())
    }

    /// Validate and install a recovered snapshot in one SQLite backup transaction.
    pub fn restore_library_snapshot(
        &mut self,
        path: &str,
    ) -> Result<VaultRestoreReport, CoreError> {
        if self.status()?.document_count > 0 {
            return Err(CoreError::Validation(
                "Restore the backup into an empty Entangle library".into(),
            ));
        }
        {
            let snapshot = Connection::open(path)?;
            let version: i32 =
                snapshot.pragma_query_value(None, "user_version", |row| row.get(0))?;
            if version > crate::CURRENT_SCHEMA_VERSION {
                return Err(CoreError::Validation(
                    "This backup was made by a newer version of Entangle. Update Entangle before restoring it."
                        .into(),
                ));
            }
        }
        let snapshot = Store::open(path)?;
        let db = &snapshot.connection;
        let integrity: String = db.pragma_query_value(None, "quick_check", |row| row.get(0))?;
        if integrity != "ok" || db.prepare("PRAGMA foreign_key_check")?.exists([])? {
            return Err(CoreError::Validation(
                "Library backup failed integrity checks".into(),
            ));
        }
        let report = db.query_row(
            "SELECT (SELECT count(*) FROM categories), (SELECT count(*) FROM documents),
                    (SELECT count(*) FROM annotations), (SELECT count(*) FROM connection_feedback),
                    (SELECT count(*) FROM assertions)",
            [],
            |row| {
                Ok(VaultRestoreReport {
                    categories_restored: row.get(0)?,
                    documents_restored: row.get(1)?,
                    annotations_restored: row.get(2)?,
                    feedback_restored: row.get(3)?,
                    assertions_restored: row.get(4)?,
                })
            },
        )?;
        {
            let backup = Backup::new(db, &mut self.connection)?;
            backup.run_to_completion(128, std::time::Duration::from_millis(1), None)?;
        }
        self.invalidate_caches();
        Ok(report)
    }

    /// Serializes a document's immutable extracted passages and source metadata.
    pub fn export_extraction_artifact(&self, document_id: &str) -> Result<String, CoreError> {
        let doc = self.document(document_id)?;
        let (pdf_page_count, pdf_skipped_pages): (u32, u32) = self.connection.query_row(
            "SELECT pdf_page_count, pdf_skipped_pages FROM documents WHERE id=?1",
            [document_id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )?;
        let passages = self
            .passages(document_id, None)?
            .into_iter()
            .map(|p| ExtractionArtifactPassage {
                ordinal: p.ordinal,
                section: p.section,
                page_number: p.page_number,
                start_offset: p.start_offset,
                end_offset: p.end_offset,
                text: p.text,
                extraction_method: p.extraction_method,
            })
            .collect();
        let artifact = ExtractionArtifact {
            format_version: ARTIFACT_FORMAT_VERSION,
            document_id: doc.id,
            title: doc.title,
            media_type: doc.media_type,
            content_hash: doc.content_hash,
            file_size_bytes: doc.file_size_bytes,
            processing_version: PROCESSING_VERSION.to_string(),
            pdf_page_count,
            pdf_skipped_pages,
            passages,
        };
        serde_json::to_string(&artifact).map_err(|e| CoreError::Processing(e.to_string()))
    }

    /// Registers/stages a document directly from an extraction artifact without needing the PDF locally.
    pub fn import_extraction_artifact(
        &mut self,
        artifact_json: &str,
        local_cache_path: &str,
        source_provider: &str,
        source_locator: Option<&str>,
        remote_etag: Option<&str>,
    ) -> Result<String, CoreError> {
        let artifact: ExtractionArtifact = serde_json::from_str(artifact_json)
            .map_err(|e| CoreError::Validation(e.to_string()))?;
        if artifact.format_version != ARTIFACT_FORMAT_VERSION {
            return Err(CoreError::Validation(
                "unsupported extraction artifact format".into(),
            ));
        }
        if artifact.document_id.is_empty() || artifact.title.trim().is_empty() {
            return Err(CoreError::Validation(
                "artifact is missing document identity or title".into(),
            ));
        }
        self.invalidate_caches();

        let existing_id = if let Some(hash) = artifact.content_hash.as_deref() {
            self.connection
                .query_row(
                    "SELECT id FROM documents WHERE id=?1 OR content_hash=?2 LIMIT 1",
                    params![artifact.document_id, hash],
                    |r| r.get::<_, String>(0),
                )
                .optional()?
        } else {
            self.connection
                .query_row(
                    "SELECT id FROM documents WHERE id=?1 LIMIT 1",
                    [&artifact.document_id],
                    |r| r.get::<_, String>(0),
                )
                .optional()?
        };

        let target_id = existing_id.unwrap_or_else(|| artifact.document_id.clone());
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;

        let doc_exists: bool = tx.query_row(
            "SELECT EXISTS(SELECT 1 FROM documents WHERE id=?1)",
            [&target_id],
            |r| r.get(0),
        )?;
        if !doc_exists {
            tx.execute(
                "INSERT INTO documents(id,title,local_path,media_type,ingestion_state,source_provider,source_locator,remote_etag,content_hash,file_size_bytes,cached_locally,pdf_page_count,pdf_skipped_pages) \
                 VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,0,?11,?12)",
                params![
                    target_id,
                    artifact.title,
                    local_cache_path,
                    artifact.media_type,
                    if artifact.passages.is_empty() { "ready" } else { "indexing" },
                    source_provider,
                    source_locator,
                    remote_etag,
                    artifact.content_hash,
                    artifact.file_size_bytes as i64,
                    artifact.pdf_page_count,
                    artifact.pdf_skipped_pages,
                ],
            )?;
            tx.execute(
                "INSERT OR IGNORE INTO document_editions(id,document_id) VALUES (?1,?2)",
                params![format!("{target_id}:initial"), target_id],
            )?;
            tx.execute(
                "INSERT OR IGNORE INTO reading_positions(document_id) VALUES (?1)",
                [&target_id],
            )?;
            auto_classification::apply(&tx, &target_id, &artifact.title, 0)?;
        } else {
            tx.execute(
                "UPDATE documents SET source_provider=?2,source_locator=coalesce(?3,source_locator),remote_etag=coalesce(?4,remote_etag),content_hash=coalesce(?5,content_hash),file_size_bytes=CASE WHEN ?6>0 THEN ?6 ELSE file_size_bytes END,pdf_page_count=CASE WHEN ?7>0 THEN ?7 ELSE pdf_page_count END,pdf_skipped_pages=?8 WHERE id=?1",
                params![
                    target_id,
                    source_provider,
                    source_locator,
                    remote_etag,
                    artifact.content_hash,
                    artifact.file_size_bytes as i64,
                    artifact.pdf_page_count,
                    artifact.pdf_skipped_pages,
                ],
            )?;
        }

        let indexed_count: u32 = tx.query_row(
            "SELECT indexed_passages FROM documents WHERE id=?1",
            [&target_id],
            |r| r.get(0),
        )?;
        let queued_count: u32 = tx.query_row(
            "SELECT count(*) FROM extraction_queue WHERE document_id=?1",
            [&target_id],
            |r| r.get(0),
        )?;
        if indexed_count == 0 && queued_count == 0 && !artifact.passages.is_empty() {
            let mut insert = tx.prepare_cached(INSERT_QUEUED_PASSAGE)?;
            for p in &artifact.passages {
                insert.execute(params![
                    target_id,
                    p.ordinal,
                    p.section,
                    p.page_number,
                    p.text,
                    p.start_offset,
                    p.end_offset,
                    p.extraction_method,
                ])?;
            }
            drop(insert);
            tx.execute(
                "UPDATE documents SET ingestion_state='indexing',error=NULL WHERE id=?1",
                [&target_id],
            )?;
        }
        tx.commit()?;
        Ok(target_id)
    }

    /// Exports mutable user knowledge state (categories, document source metadata, positions, annotations, feedback, reader claims).
    pub fn export_user_vault_json(&self) -> Result<String, CoreError> {
        let categories = self
            .categories()?
            .into_iter()
            .map(|c| VaultCategory {
                id: c.id,
                name: c.name,
                keywords: c.keywords,
            })
            .collect();

        let mut doc_hashes: HashMap<String, Option<String>> = HashMap::new();
        let mut doc_stmt = self.connection.prepare(
            "SELECT d.id,d.title,d.media_type,d.source_provider,d.source_locator,d.remote_etag,d.content_hash,d.file_size_bytes,d.category_id,d.category_manual,r.page_index,r.scroll_offset,d.last_read_at \
             FROM documents d JOIN reading_positions r ON d.id=r.document_id ORDER BY d.imported_at ASC,d.id ASC",
        )?;
        let documents = doc_stmt
            .query_map([], |r| {
                let id: String = r.get(0)?;
                let hash: Option<String> = r.get(6)?;
                Ok((
                    id.clone(),
                    hash.clone(),
                    VaultDocument {
                        id,
                        title: r.get(1)?,
                        media_type: r.get(2)?,
                        source_provider: r.get(3)?,
                        source_locator: r.get(4)?,
                        remote_etag: r.get(5)?,
                        content_hash: hash,
                        file_size_bytes: r.get::<_, i64>(7)?.max(0) as u64,
                        category_id: r.get(8)?,
                        category_manual: r.get::<_, i32>(9)? != 0,
                        page_index: r.get(10)?,
                        scroll_offset: r.get(11)?,
                        last_read_at: r.get(12)?,
                    },
                ))
            })?
            .collect::<Result<Vec<_>, _>>()?
            .into_iter()
            .map(|(id, hash, doc)| {
                doc_hashes.insert(id, hash);
                doc
            })
            .collect();

        let mut ann_stmt = self.connection.prepare(
            "SELECT a.id,a.document_id,a.passage_id,p.ordinal,a.page_index,a.kind,a.quote,a.note,a.color,a.created_at \
             FROM annotations a LEFT JOIN passages p ON p.id=a.passage_id ORDER BY a.created_at ASC,a.id ASC",
        )?;
        let annotations = ann_stmt
            .query_map([], |r| {
                let doc_id: String = r.get(1)?;
                Ok(VaultAnnotation {
                    id: r.get(0)?,
                    content_hash: doc_hashes.get(&doc_id).cloned().flatten(),
                    document_id: doc_id,
                    passage_id: r.get(2)?,
                    passage_ordinal: r.get(3)?,
                    page_index: r.get(4)?,
                    kind: r.get(5)?,
                    quote: r.get(6)?,
                    note: r.get(7)?,
                    color: r.get(8)?,
                    created_at: r.get(9)?,
                })
            })?
            .collect::<Result<Vec<_>, _>>()?;

        let mut fb_stmt = self.connection.prepare(
            "SELECT e1.document_id,p1.ordinal,e2.document_id,p2.ordinal,f.vote,f.updated_at \
             FROM connection_feedback f \
             JOIN passages p1 ON p1.id=f.first_passage_id JOIN document_editions e1 ON e1.id=p1.edition_id \
             JOIN passages p2 ON p2.id=f.second_passage_id JOIN document_editions e2 ON e2.id=p2.edition_id",
        )?;
        let connection_feedback = fb_stmt
            .query_map([], |r| {
                let d1: String = r.get(0)?;
                let d2: String = r.get(2)?;
                Ok(VaultConnectionFeedback {
                    first_content_hash: doc_hashes.get(&d1).cloned().flatten(),
                    first_document_id: d1,
                    first_ordinal: r.get(1)?,
                    second_content_hash: doc_hashes.get(&d2).cloned().flatten(),
                    second_document_id: d2,
                    second_ordinal: r.get(3)?,
                    vote: r.get(4)?,
                    updated_at: r.get(5)?,
                })
            })?
            .collect::<Result<Vec<_>, _>>()?;

        let mut assertion_stmt = self.connection.prepare(
            "SELECT cs.label,ct.label,r.relationship_type,e.document_id,p.ordinal,ev.excerpt_quote,a.claim_summary,a.confidence \
             FROM assertions a \
             JOIN relationships r ON r.id=a.relationship_id \
             JOIN concepts cs ON cs.id=r.source_concept_id \
             JOIN concepts ct ON ct.id=r.target_concept_id \
             JOIN evidence ev ON ev.assertion_id=a.id \
             JOIN passages p ON p.id=ev.passage_id \
             JOIN document_editions e ON e.id=p.edition_id \
             WHERE a.provenance='reader'",
        )?;
        let reader_assertions = assertion_stmt
            .query_map([], |r| {
                let doc_id: String = r.get(3)?;
                Ok(VaultReaderAssertion {
                    source_label: r.get(0)?,
                    target_label: r.get(1)?,
                    relationship_type: r.get(2)?,
                    content_hash: doc_hashes.get(&doc_id).cloned().flatten(),
                    document_id: doc_id,
                    passage_ordinal: r.get(4)?,
                    excerpt_quote: r.get(5)?,
                    claim_summary: r.get(6)?,
                    confidence: r.get(7)?,
                })
            })?
            .collect::<Result<Vec<_>, _>>()?;

        let exported_at: String =
            self.connection
                .query_row("SELECT strftime('%Y-%m-%dT%H:%M:%fZ','now')", [], |r| {
                    r.get(0)
                })?;
        let vault = UserKnowledgeVault {
            format_version: VAULT_FORMAT_VERSION,
            exported_at,
            categories,
            documents,
            annotations,
            connection_feedback,
            reader_assertions,
        };
        serde_json::to_string(&vault).map_err(|e| CoreError::Processing(e.to_string()))
    }

    /// Restores mutable user knowledge state idempotently, remapping documents via `id` or `content_hash`.
    pub fn import_user_vault_json(
        &mut self,
        vault_json: &str,
        cache_dir_prefix: &str,
    ) -> Result<VaultRestoreReport, CoreError> {
        let vault: UserKnowledgeVault =
            serde_json::from_str(vault_json).map_err(|e| CoreError::Validation(e.to_string()))?;
        if vault.format_version != VAULT_FORMAT_VERSION {
            return Err(CoreError::Validation(
                "unsupported user vault format".into(),
            ));
        }
        self.invalidate_caches();
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let mut report = VaultRestoreReport::default();

        let mut category_remap: BTreeMap<String, String> = BTreeMap::new();
        for cat in &vault.categories {
            let existing: Option<String> = tx
                .query_row(
                    "SELECT id FROM categories WHERE id=?1 OR lower(name)=lower(?2) LIMIT 1",
                    params![cat.id, cat.name.trim()],
                    |r| r.get(0),
                )
                .optional()?;
            if let Some(existing_id) = existing {
                category_remap.insert(cat.id.clone(), existing_id);
            } else if !cat.name.trim().is_empty() {
                let kw_json = serde_json::to_string(&cat.keywords).unwrap_or_else(|_| "[]".into());
                tx.execute(
                    "INSERT INTO categories(id,name,keywords_json) VALUES (?1,?2,?3)",
                    params![cat.id, cat.name.trim(), kw_json],
                )?;
                category_remap.insert(cat.id.clone(), cat.id.clone());
                report.categories_restored += 1;
            }
        }

        // Map vault doc IDs (and content hashes) -> local doc IDs
        let mut doc_remap: HashMap<String, String> = HashMap::new();
        for doc in &vault.documents {
            let existing_by_id: Option<String> = tx
                .query_row("SELECT id FROM documents WHERE id=?1", [&doc.id], |r| {
                    r.get(0)
                })
                .optional()?;
            let existing_by_hash = if existing_by_id.is_none() {
                if let Some(hash) = doc.content_hash.as_deref() {
                    tx.query_row(
                        "SELECT id FROM documents WHERE content_hash=?1 LIMIT 1",
                        [hash],
                        |r| r.get(0),
                    )
                    .optional()?
                } else {
                    None
                }
            } else {
                None
            };
            let target_doc_id = existing_by_id
                .or(existing_by_hash)
                .unwrap_or_else(|| doc.id.clone());
            doc_remap.insert(doc.id.clone(), target_doc_id.clone());

            let mapped_cat = doc
                .category_id
                .as_ref()
                .and_then(|cid| category_remap.get(cid).cloned());

            let exists: bool = tx.query_row(
                "SELECT EXISTS(SELECT 1 FROM documents WHERE id=?1)",
                [&target_doc_id],
                |r| r.get(0),
            )?;
            if !exists {
                let cache_path = format!(
                    "{}/{}",
                    cache_dir_prefix.trim_end_matches('/'),
                    target_doc_id
                );
                let initial_state =
                    if doc.source_provider != "local" && doc.source_locator.is_some() {
                        "pending"
                    } else {
                        "ready"
                    };
                tx.execute(
                    "INSERT INTO documents(id,title,local_path,media_type,ingestion_state,source_provider,source_locator,remote_etag,content_hash,file_size_bytes,cached_locally,category_id,category_manual,last_read_at) \
                     VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,0,?11,?12,?13)",
                    params![
                        target_doc_id,
                        doc.title,
                        cache_path,
                        doc.media_type,
                        initial_state,
                        doc.source_provider,
                        doc.source_locator,
                        doc.remote_etag,
                        doc.content_hash,
                        doc.file_size_bytes as i64,
                        mapped_cat,
                        i32::from(doc.category_manual),
                        doc.last_read_at,
                    ],
                )?;
                tx.execute(
                    "INSERT OR IGNORE INTO document_editions(id,document_id) VALUES (?1,?2)",
                    params![format!("{target_doc_id}:initial"), target_doc_id],
                )?;
                tx.execute(
                    "INSERT OR IGNORE INTO reading_positions(document_id,page_index,scroll_offset) VALUES (?1,?2,?3)",
                    params![target_doc_id, doc.page_index, doc.scroll_offset],
                )?;
                report.documents_restored += 1;
            } else {
                tx.execute(
                    "UPDATE documents SET \
                     source_provider=CASE WHEN source_provider='local' THEN ?2 ELSE source_provider END,\
                     source_locator=coalesce(source_locator,?3),\
                     remote_etag=coalesce(remote_etag,?4),\
                     content_hash=coalesce(content_hash,?5),\
                     file_size_bytes=CASE WHEN file_size_bytes=0 THEN ?6 ELSE file_size_bytes END,\
                     category_id=coalesce(category_id,?7),\
                     last_read_at=coalesce(?8,last_read_at) WHERE id=?1",
                    params![
                        target_doc_id,
                        doc.source_provider,
                        doc.source_locator,
                        doc.remote_etag,
                        doc.content_hash,
                        doc.file_size_bytes as i64,
                        mapped_cat,
                        doc.last_read_at,
                    ],
                )?;
                tx.execute(
                    "UPDATE reading_positions SET page_index=?2,scroll_offset=?3 WHERE document_id=?1 AND page_index=0 AND scroll_offset=0",
                    params![target_doc_id, doc.page_index, doc.scroll_offset],
                )?;
            }
        }

        let resolve_passage = |tx: &rusqlite::Transaction<'_>,
                               doc_id: &str,
                               content_hash: Option<&str>,
                               ordinal: Option<u32>,
                               fallback_pid: Option<&str>|
         -> Result<(String, Option<String>), CoreError> {
            let mut target_doc = doc_remap
                .get(doc_id)
                .cloned()
                .unwrap_or_else(|| doc_id.to_string());
            if let Some(hash) = content_hash {
                if let Some(by_hash) = tx
                    .query_row(
                        "SELECT id FROM documents WHERE content_hash=?1 LIMIT 1",
                        [hash],
                        |r| r.get::<_, String>(0),
                    )
                    .optional()?
                {
                    target_doc = by_hash;
                }
            }
            if let Some(ord) = ordinal {
                let pid: Option<String> = tx
                    .query_row(
                        "SELECT p.id FROM passages p JOIN document_editions e ON e.id=p.edition_id WHERE e.document_id=?1 AND p.ordinal=?2 LIMIT 1",
                        params![target_doc, ord],
                        |r| r.get(0),
                    )
                    .optional()?;
                if pid.is_some() {
                    return Ok((target_doc, pid));
                }
            }
            if let Some(pid) = fallback_pid {
                let exists: bool = tx.query_row(
                    "SELECT EXISTS(SELECT 1 FROM passages p JOIN document_editions e ON e.id=p.edition_id WHERE p.id=?1 AND e.document_id=?2)",
                    params![pid, target_doc],
                    |r| r.get(0),
                )?;
                if exists {
                    return Ok((target_doc, Some(pid.to_string())));
                }
            }
            Ok((target_doc, None))
        };

        for ann in &vault.annotations {
            if !matches!(ann.kind.as_str(), "highlight" | "note" | "bookmark") {
                continue;
            }
            let (target_doc, resolved_pid) = resolve_passage(
                &tx,
                &ann.document_id,
                ann.content_hash.as_deref(),
                ann.passage_ordinal,
                ann.passage_id.as_deref(),
            )?;
            let doc_exists: bool = tx.query_row(
                "SELECT EXISTS(SELECT 1 FROM documents WHERE id=?1)",
                [&target_doc],
                |r| r.get(0),
            )?;
            if !doc_exists {
                continue;
            }
            tx.execute(
                "INSERT INTO annotations(id,document_id,passage_id,page_index,kind,quote,note,color,created_at) \
                 VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9) \
                 ON CONFLICT(id) DO UPDATE SET passage_id=coalesce(excluded.passage_id,annotations.passage_id),page_index=excluded.page_index,kind=excluded.kind,quote=excluded.quote,note=excluded.note,color=excluded.color",
                params![
                    ann.id,
                    target_doc,
                    resolved_pid,
                    ann.page_index,
                    ann.kind,
                    ann.quote,
                    ann.note,
                    ann.color,
                    ann.created_at,
                ],
            )?;
            report.annotations_restored += 1;
        }

        for fb in &vault.connection_feedback {
            if !matches!(fb.vote, -1 | 1) {
                continue;
            }
            let (_, Some(p1)) = resolve_passage(
                &tx,
                &fb.first_document_id,
                fb.first_content_hash.as_deref(),
                Some(fb.first_ordinal),
                None,
            )?
            else {
                continue;
            };
            let (_, Some(p2)) = resolve_passage(
                &tx,
                &fb.second_document_id,
                fb.second_content_hash.as_deref(),
                Some(fb.second_ordinal),
                None,
            )?
            else {
                continue;
            };
            if p1 == p2 {
                continue;
            }
            let (first, second) = if p1 < p2 { (p1, p2) } else { (p2, p1) };
            tx.execute(
                "INSERT INTO connection_feedback(first_passage_id,second_passage_id,vote,updated_at) VALUES (?1,?2,?3,?4) \
                 ON CONFLICT(first_passage_id,second_passage_id) DO UPDATE SET vote=excluded.vote,updated_at=excluded.updated_at",
                params![first, second, fb.vote, fb.updated_at],
            )?;
            report.feedback_restored += 1;
        }

        for ra in &vault.reader_assertions {
            let Ok(rel_type) = RelationshipType::parse(&ra.relationship_type) else {
                continue;
            };
            let (target_doc, Some(pid)) = resolve_passage(
                &tx,
                &ra.document_id,
                ra.content_hash.as_deref(),
                Some(ra.passage_ordinal),
                None,
            )?
            else {
                continue;
            };
            let passage_row: Option<(String, String)> = tx
                .query_row(
                    "SELECT edition_id, text FROM passages WHERE id=?1",
                    [&pid],
                    |r| Ok((r.get(0)?, r.get(1)?)),
                )
                .optional()?;
            let Some((edition_id, passage_text)) = passage_row else {
                continue;
            };
            let _ = target_doc;
            let Some((resolved_quote, start_offset, end_offset)) =
                resolve_quote_span(&passage_text, &ra.excerpt_quote)
            else {
                continue;
            };
            let source_canonical = crate::canonical_concept_name(&ra.source_label);
            let target_canonical = crate::canonical_concept_name(&ra.target_label);
            if source_canonical.is_empty()
                || target_canonical.is_empty()
                || source_canonical == target_canonical
            {
                continue;
            }
            let source_id = ensure_concept(&tx, &source_canonical, ra.source_label.trim())?;
            let target_id = ensure_concept(&tx, &target_canonical, ra.target_label.trim())?;
            let relationship_id =
                ensure_relationship(&tx, &source_id, &target_id, rel_type.as_str())?;
            let assertion_hash = fnv1a_64(&[
                &relationship_id,
                &edition_id,
                &pid,
                "reader",
                "reader-interpreted",
                ra.claim_summary.trim(),
                &resolved_quote,
            ]);
            let assertion_id = format!("a:{assertion_hash:016x}");
            tx.execute(
                "INSERT INTO assertions(id,relationship_id,edition_id,verification_status,processing_version,provenance,claim_summary,confidence) \
                 VALUES (?1,?2,?3,'reader-interpreted','1','reader',?4,?5) \
                 ON CONFLICT(id) DO UPDATE SET confidence=excluded.confidence",
                params![
                    assertion_id,
                    relationship_id,
                    edition_id,
                    ra.claim_summary.trim(),
                    ra.confidence.clamp(0.0, 1.0),
                ],
            )?;
            tx.execute(
                "INSERT INTO evidence(assertion_id,passage_id,excerpt_quote,start_offset,end_offset) \
                 VALUES (?1,?2,?3,?4,?5) \
                 ON CONFLICT(assertion_id,passage_id) DO UPDATE SET excerpt_quote=excluded.excerpt_quote,start_offset=excluded.start_offset,end_offset=excluded.end_offset",
                params![assertion_id, pid, resolved_quote, start_offset, end_offset],
            )?;
            report.assertions_restored += 1;
        }

        tx.commit()?;
        Ok(report)
    }
}
