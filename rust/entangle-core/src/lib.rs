//! Android-independent local document indexing, retrieval and provenance storage.
mod auto_classification;
mod bibliography;
mod clause_extraction;
mod concept_extraction;
mod extraction;
pub use extraction::PdfDocumentMetadata;
mod graph;
mod graph_sqlite;
mod models;
mod passage_connections;
mod relevance;
mod semantic;
mod semantic_index;
mod speech_prep;
pub use semantic_index::{SemanticModel, SemanticPassage, SemanticProgress};
pub use speech_prep::{
    prepare_speech_analysis, utf8_byte_to_utf16_map, PreparedSpeechAnalysis,
    SpeechNormalizationSpan, SpeechPosToken,
};
mod terminology;
mod vault;
mod vector_index;
pub use concept_extraction::{
    domain_agnostic_stopwords, extract_keyphrases_legacy, extract_keyphrases_legacy_n,
    extract_keyphrases_upgraded, extract_keyphrases_upgraded_n, resolve_spans_for_candidate,
    BenchmarkKeyphrase,
};
pub use models::*;
pub use vault::VaultRestoreReport;
pub use vector_index::{
    quantize_1bit, quantize_int8, reconstruct_int8, score_1bit, score_int8, stride_1bit,
    stride_int8, HybridIndexManifest, HybridIndexStats, HybridVectorIndex, SemanticRetrievalConfig,
    SemanticRetrievalMode, SemanticVectorRetriever, VectorSearchProfile,
    DEFAULT_CANDIDATE_POOL_SIZE, HYBRID_INDEX_FORMAT_VERSION,
};

use rusqlite::{params, Connection, OptionalExtension, Row, Transaction, TransactionBehavior};
use std::cell::RefCell;
use std::collections::{BTreeMap, BTreeSet};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;
use thiserror::Error;

const CURRENT_SCHEMA_VERSION: i32 = 20;
const PROCESSING_VERSION: &str = "entangle-keyphrases-v4";
const ASSERTION_INDEX_VERSION: u32 = 2;
const ASSERTION_PROCESSING_VERSION: &str = "entangle-assertions-v2";
const INSERT_QUEUED_PASSAGE: &str = "INSERT INTO extraction_queue(document_id,ordinal,section,page_number,text,start_offset,end_offset,extraction_method) VALUES (?1,?2,?3,?4,?5,?6,?7,?8)";
const DOCUMENT_COLUMNS: &str = "d.id,d.title,d.local_path,d.media_type,r.page_index,r.scroll_offset,d.ingestion_state,d.indexed_passages,d.error,d.category_id,d.last_read_at,d.suggested_category_id,d.classification_confidence,d.source_provider,d.source_locator,d.remote_etag,d.content_hash,d.file_size_bytes,d.cached_locally,d.last_accessed_at,coalesce(m.reading_status,'unread'),CASE WHEN d.media_type='application/pdf' THEN d.pdf_page_count ELSE 0 END,m.rating,m.author,m.series_name,m.series_index,m.description,m.progress_fraction,m.finished_at";
const DOCUMENT_JOIN: &str = "documents d JOIN reading_positions r ON d.id=r.document_id LEFT JOIN document_metadata m ON m.document_id=d.id";
const PASSAGE_COLUMNS: &str = "p.id,d.id,d.title,p.edition_id,p.section,p.page_number,p.ordinal,p.text,p.start_offset,p.end_offset,p.extraction_method,p.processing_version";
const PASSAGE_JOIN: &str = "passages p JOIN document_editions e ON e.id=p.edition_id JOIN documents d ON d.id=e.document_id";

fn schema_version(connection: &Connection) -> Result<i32, CoreError> {
    let version = connection.pragma_query_value(None, "user_version", |row| row.get(0))?;
    if !(0..=CURRENT_SCHEMA_VERSION).contains(&version) {
        return Err(CoreError::UnsupportedSchema(version));
    }
    Ok(version)
}

fn column_exists(connection: &Connection, table: &str, column: &str) -> Result<bool, CoreError> {
    Ok(connection.query_row(
        "SELECT EXISTS(SELECT 1 FROM pragma_table_info(?1) WHERE name=?2)",
        params![table, column],
        |row| row.get(0),
    )?)
}

fn table_exists(connection: &Connection, table: &str) -> Result<bool, CoreError> {
    Ok(connection.query_row(
        "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type='table' AND name=?1)",
        [table],
        |row| row.get(0),
    )?)
}

/// Early local v19 builds stored metadata fields directly on `documents` before the side table
/// shipped. Preserve those rows before later migrations assume `document_metadata` exists.
fn repair_early_v19_layout(connection: &mut Connection) -> Result<(), CoreError> {
    if schema_version(connection)? != 19 || table_exists(connection, "document_metadata")? {
        return Ok(());
    }
    let tx = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
    tx.execute_batch(include_str!("migration_v19.sql"))?;
    let legacy_columns = [
        "reading_status",
        "total_pages",
        "rating",
        "author",
        "series_name",
        "series_index",
        "description",
        "finished_at",
    ];
    let mut has_legacy_columns = true;
    for column in legacy_columns {
        has_legacy_columns = has_legacy_columns && column_exists(&tx, "documents", column)?;
    }
    if has_legacy_columns {
        let rows = tx
            .prepare(
                "SELECT d.id,d.reading_status, \
                    CASE WHEN d.total_pages>0 AND (r.page_index>0 OR d.last_read_at IS NOT NULL) \
                        THEN min(1.0,(r.page_index+1.0)/d.total_pages) ELSE NULL END, \
                    CASE WHEN d.rating BETWEEN 1 AND 5 THEN CAST(d.rating AS INTEGER) ELSE NULL END, \
                    d.author,d.series_name,d.series_index,d.description,d.finished_at \
                 FROM documents d JOIN reading_positions r ON r.document_id=d.id",
            )?
            .query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, Option<f64>>(2)?,
                    row.get::<_, Option<u32>>(3)?,
                    row.get::<_, Option<String>>(4)?,
                    row.get::<_, Option<String>>(5)?,
                    row.get::<_, Option<f64>>(6)?,
                    row.get::<_, Option<String>>(7)?,
                    row.get::<_, Option<String>>(8)?,
                ))
            })?
            .collect::<Result<Vec<_>, _>>()?;
        for row in rows {
            tx.execute(
                "INSERT INTO document_metadata( \
                    document_id,reading_status,progress_fraction,rating,author,series_name, \
                    series_index,description,finished_at \
                 ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9) \
                 ON CONFLICT(document_id) DO UPDATE SET \
                    reading_status=excluded.reading_status,progress_fraction=excluded.progress_fraction, \
                    rating=excluded.rating,author=excluded.author,series_name=excluded.series_name, \
                    series_index=excluded.series_index,description=excluded.description, \
                    finished_at=excluded.finished_at",
                params![
                    row.0, row.1, row.2, row.3, row.4, row.5, row.6, row.7, row.8
                ],
            )?;
        }
    }
    tx.commit()?;
    Ok(())
}

/// Applies every migration newer than `from` in version order.
///
/// Each step lives under the version it produces, so adding a migration means adding one arm
/// instead of threading another `if version < N` through [`Store::open`]. Data repairs stay next
/// to the schema change they depend on.
fn apply_migrations(tx: &rusqlite::Transaction<'_>, from: i32) -> Result<(), CoreError> {
    for version in (from + 1)..=CURRENT_SCHEMA_VERSION {
        match version {
            2 => tx.execute_batch(include_str!("migration_v2.sql"))?,
            3 => tx.execute_batch(include_str!("migration_v3.sql"))?,
            4 => tx.execute_batch(include_str!("migration_v4.sql"))?,
            5 => tx.execute_batch(include_str!("migration_v5.sql"))?,
            6 => tx.execute_batch(include_str!("migration_v6.sql"))?,
            7 => tx.execute_batch(include_str!("migration_v7.sql"))?,
            8 => tx.execute_batch(include_str!("migration_v8.sql"))?,
            9 => {
                tx.execute_batch(include_str!("migration_v9.sql"))?;
                let old_books = tx
                    .prepare(
                        "SELECT id,title,indexed_passages FROM documents WHERE category_id IS NULL",
                    )?
                    .query_map([], |row| {
                        Ok((
                            row.get::<_, String>(0)?,
                            row.get::<_, String>(1)?,
                            row.get::<_, u32>(2)?,
                        ))
                    })?
                    .collect::<Result<Vec<_>, _>>()?;
                for (id, title, passages) in old_books {
                    auto_classification::apply(tx, &id, &title, passages)?;
                }
            }
            10 => {
                if !column_exists(tx, "assertions", "condition_text")? {
                    tx.execute(
                        "ALTER TABLE assertions ADD COLUMN condition_text TEXT NOT NULL DEFAULT ''",
                        [],
                    )?;
                }
                tx.execute_batch(include_str!("migration_v10.sql"))?;
            }
            11 => tx.execute_batch(include_str!("migration_v11.sql"))?,
            12 => tx.execute_batch(include_str!("migration_v12.sql"))?,
            // Early schema-13 builds could stamp the version before adding the source columns.
            14 => {
                for (col, ddl) in [
                    (
                        "source_provider",
                        "ALTER TABLE documents ADD COLUMN source_provider TEXT NOT NULL DEFAULT 'local'",
                    ),
                    (
                        "source_locator",
                        "ALTER TABLE documents ADD COLUMN source_locator TEXT",
                    ),
                    (
                        "remote_etag",
                        "ALTER TABLE documents ADD COLUMN remote_etag TEXT",
                    ),
                    (
                        "content_hash",
                        "ALTER TABLE documents ADD COLUMN content_hash TEXT",
                    ),
                    (
                        "file_size_bytes",
                        "ALTER TABLE documents ADD COLUMN file_size_bytes INTEGER NOT NULL DEFAULT 0",
                    ),
                    (
                        "cached_locally",
                        "ALTER TABLE documents ADD COLUMN cached_locally INTEGER NOT NULL DEFAULT 1 CHECK(cached_locally IN (0,1))",
                    ),
                    (
                        "last_accessed_at",
                        "ALTER TABLE documents ADD COLUMN last_accessed_at TEXT",
                    ),
                ] {
                    if !column_exists(tx, "documents", col)? {
                        tx.execute(ddl, [])?;
                    }
                }
                tx.execute_batch(include_str!("migration_v13.sql"))?;
            }
            15 => tx.execute_batch(include_str!("migration_v15.sql"))?,
            16 => {
                if !column_exists(tx, "concepts", "mention_count")? {
                    tx.execute(
                        "ALTER TABLE concepts ADD COLUMN mention_count INTEGER NOT NULL DEFAULT 0",
                        [],
                    )?;
                }
                tx.execute_batch(include_str!("migration_v16.sql"))?;
            }
            17 => tx.execute_batch(include_str!("migration_v17.sql"))?,
            18 => tx.execute_batch(include_str!("migration_v18.sql"))?,
            19 => tx.execute_batch(include_str!("migration_v19.sql"))?,
            20 if !column_exists(tx, "document_metadata", "author_manual")? => {
                tx.execute_batch(include_str!("migration_v20.sql"))?;
            }
            _ => {}
        }
    }
    Ok(())
}

#[derive(Debug, Error)]
pub enum CoreError {
    #[error("SQLite: {0}")]
    Database(#[from] rusqlite::Error),
    #[error("File: {0}")]
    Io(#[from] std::io::Error),
    #[error("Unsupported database version {0}; upgrade Entangle before opening it")]
    UnsupportedSchema(i32),
    #[error("Invalid document: {0}")]
    InvalidDocument(&'static str),
    #[error("Document processing: {0}")]
    Processing(String),
    #[error("Invalid graph query or assertion: {0}")]
    Validation(String),
    #[error("Operation cancelled")]
    Cancelled,
}

pub struct Store {
    connection: Connection,
    db_path: Option<PathBuf>,
    semantic_config: RefCell<SemanticRetrievalConfig>,
    relation_cache: RefCell<(CacheEpoch, RelationCache)>,
    grouped_cache: RefCell<(CacheEpoch, GroupedCache)>,
    metadata_cache: RefCell<Option<(CacheEpoch, RetrievalMetadata)>>,
    graph_cache: RefCell<Option<(CacheEpoch, graph::GraphProjection)>>,
    hybrid_index_cache: RefCell<Option<(CacheEpoch, u64, Arc<vector_index::HybridVectorIndex>)>>,
}

type CacheEpoch = (i64, u64);
type RelationCache = BTreeMap<(String, bool), Vec<Reference>>;
type GroupedCache = BTreeMap<(String, bool, u32), GroupedReferences>;

#[derive(Clone)]
pub(crate) struct RetrievalMetadata {
    pub total_passages: u64,
    pub has_feedback: bool,
    pub default_weights: RetrievalWeights,
    pub predicate_inverses: std::collections::HashMap<String, String>,
    pub predicate_opposites: std::collections::HashMap<String, BTreeSet<String>>,
}

type BatchPassageContexts = (
    std::collections::HashMap<String, Vec<Passage>>,
    usize,
    usize,
);

/// SQLite memory settings for a connection.
///
/// The default preserves the previously fixed values. `for_memory_class` scales them from the
/// Android heap class so low-memory devices do not reserve the same cache as large ones.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SqliteMemoryConfig {
    /// Page-cache size in KiB (`PRAGMA cache_size=-N`).
    pub cache_size_kib: u32,
    /// Memory-mapped I/O window in bytes.
    pub mmap_size_bytes: u64,
}

impl Default for SqliteMemoryConfig {
    fn default() -> Self {
        Self {
            cache_size_kib: 4096,
            mmap_size_bytes: 64 * 1024 * 1024,
        }
    }
}

impl SqliteMemoryConfig {
    /// Scales with the Android heap class (MiB): a 1/16 heap page cache clamped to 2-32 MiB and
    /// a 1/4 heap mmap window clamped to 16-128 MiB.
    pub fn for_memory_class(memory_class_mb: u32) -> Self {
        let class_mib = u64::from(memory_class_mb.max(64));
        Self {
            cache_size_kib: ((class_mib * 1024) / 16).clamp(2_048, 32_768) as u32,
            mmap_size_bytes: (class_mib * 1024 * 1024 / 4)
                .clamp(16 * 1024 * 1024, 128 * 1024 * 1024),
        }
    }
}

impl Store {
    pub fn open(path: impl AsRef<Path>) -> Result<Self, CoreError> {
        Self::open_with_memory(path, SqliteMemoryConfig::default())
    }

    pub fn open_with_memory(
        path: impl AsRef<Path>,
        memory: SqliteMemoryConfig,
    ) -> Result<Self, CoreError> {
        let path_ref = path.as_ref();
        let raw_str = path_ref.to_string_lossy();
        let db_path = if raw_str.is_empty()
            || raw_str == ":memory:"
            || raw_str.starts_with("file::memory:")
            || raw_str.contains("mode=memory")
        {
            None
        } else {
            Some(path_ref.to_path_buf())
        };
        let mut connection = Connection::open(path_ref)?;
        connection.busy_timeout(Duration::from_secs(30))?;
        for attempt in 0..5 {
            match connection.execute_batch(&format!(
                "PRAGMA foreign_keys=ON;
                 PRAGMA journal_mode=WAL;
                 PRAGMA synchronous=NORMAL;
                 PRAGMA temp_store=MEMORY;
                 PRAGMA mmap_size={};
                 PRAGMA cache_size=-{};",
                memory.mmap_size_bytes, memory.cache_size_kib
            )) {
                Ok(()) => break,
                Err(rusqlite::Error::SqliteFailure(err, _))
                    if err.code == rusqlite::ErrorCode::DatabaseBusy && attempt < 4 =>
                {
                    std::thread::sleep(Duration::from_millis(25 * (attempt + 1)));
                }
                Err(err) => return Err(err.into()),
            }
        }
        repair_early_v19_layout(&mut connection)?;
        if schema_version(&connection)? < CURRENT_SCHEMA_VERSION {
            let tx = connection.transaction_with_behavior(TransactionBehavior::Immediate)?;
            // Another app or worker connection may have migrated while this connection waited.
            let version = schema_version(&tx)?;
            if version == 0 {
                tx.execute_batch(include_str!("schema.sql"))?;
            }
            apply_migrations(&tx, version)?;
            if version < CURRENT_SCHEMA_VERSION {
                tx.pragma_update(None, "user_version", CURRENT_SCHEMA_VERSION)?;
            }
            if version < 11 {
                bibliography::resolve_bibliographic_links_tx(&tx)?;
            }
            tx.commit()?;
        }
        connection.execute_batch(
            "CREATE INDEX IF NOT EXISTS idx_concepts_canonical_name ON concepts(canonical_name);
             CREATE INDEX IF NOT EXISTS idx_concept_aliases_lower_alias ON concept_aliases(lower(alias));
             CREATE INDEX IF NOT EXISTS idx_bib_refs_unresolved ON bibliographic_references(id) WHERE target_document_id IS NULL;
             CREATE INDEX IF NOT EXISTS idx_relationships_same_as_source ON relationships(source_concept_id) WHERE relationship_type='SAME_AS';
             CREATE INDEX IF NOT EXISTS idx_relationships_same_as_target ON relationships(target_concept_id) WHERE relationship_type='SAME_AS';
             CREATE INDEX IF NOT EXISTS idx_relationships_typed_source ON relationships(source_concept_id) WHERE relationship_type<>'CO_OCCURS_WITH';
             CREATE INDEX IF NOT EXISTS idx_relationships_typed_target ON relationships(target_concept_id) WHERE relationship_type<>'CO_OCCURS_WITH';",
        )?;
        Ok(Self {
            connection,
            db_path,
            semantic_config: RefCell::new(SemanticRetrievalConfig::default()),
            relation_cache: RefCell::new(((-1, 0), BTreeMap::new())),
            grouped_cache: RefCell::new(((-1, 0), BTreeMap::new())),
            metadata_cache: RefCell::new(None),
            graph_cache: RefCell::new(None),
            hybrid_index_cache: RefCell::new(None),
        })
    }

    pub(crate) fn cache_epoch(&self) -> Result<CacheEpoch, CoreError> {
        let version: i64 = self
            .connection
            .query_row("PRAGMA data_version", [], |r| r.get(0))?;
        Ok((version, self.connection.total_changes()))
    }

    pub(crate) fn retrieval_metadata(&self) -> Result<RetrievalMetadata, CoreError> {
        let epoch = self.cache_epoch()?;
        {
            let cache = self.metadata_cache.borrow();
            if let Some((cached_epoch, meta)) = cache.as_ref() {
                if *cached_epoch == epoch {
                    return Ok(meta.clone());
                }
            }
        }
        let total_passages: u64 =
            self.connection
                .query_row("SELECT count(*) FROM passages", [], |r| r.get(0))?;
        let has_feedback: bool = self.connection.query_row(
            "SELECT EXISTS(SELECT 1 FROM connection_feedback)",
            [],
            |r| r.get(0),
        )?;
        let default_weights = semantic::load_retrieval_weights(&self.connection, "default");
        let rules = terminology::load_predicate_rules(&self.connection)?;
        let mut predicate_inverses = std::collections::HashMap::new();
        let mut predicate_opposites: std::collections::HashMap<String, BTreeSet<String>> =
            std::collections::HashMap::new();
        for rule in &rules {
            let canon = rule.canonical_predicate.to_uppercase();
            if let Some(inv) = &rule.inverse_predicate {
                let inv_u = inv.to_uppercase();
                predicate_inverses.insert(canon.clone(), inv_u.clone());
                predicate_inverses.insert(inv_u, canon.clone());
            }
            if let Some(opp) = &rule.opposite_predicate {
                let opp_u = opp.to_uppercase();
                predicate_opposites
                    .entry(canon.clone())
                    .or_default()
                    .insert(opp_u.clone());
                predicate_opposites.entry(opp_u).or_default().insert(canon);
            }
        }
        let meta = RetrievalMetadata {
            total_passages,
            has_feedback,
            default_weights,
            predicate_inverses,
            predicate_opposites,
        };
        *self.metadata_cache.borrow_mut() = Some((epoch, meta.clone()));
        Ok(meta)
    }

    fn invalidate_caches(&self) {
        self.relation_cache.borrow_mut().1.clear();
        self.grouped_cache.borrow_mut().1.clear();
        *self.metadata_cache.borrow_mut() = None;
        *self.graph_cache.borrow_mut() = None;
        *self.hybrid_index_cache.borrow_mut() = None;
    }

    fn with_graph_projection<T>(
        &self,
        f: impl FnOnce(&graph::GraphProjection) -> Result<T, CoreError>,
    ) -> Result<T, CoreError> {
        let epoch = self.cache_epoch()?;
        {
            let mut cache = self.graph_cache.borrow_mut();
            let needs_reload = match cache.as_ref() {
                Some((cached_epoch, _)) => *cached_epoch != epoch,
                None => true,
            };
            if needs_reload {
                let projection = graph::GraphProjection::load(&self.connection)?;
                *cache = Some((epoch, projection));
            }
        }
        let cache = self.graph_cache.borrow();
        let (_, projection) = cache.as_ref().expect("graph_cache populated before borrow");
        f(projection)
    }

    pub fn status(&self) -> Result<Status, CoreError> {
        Ok(Status {
            engine_version: env!("CARGO_PKG_VERSION").into(),
            schema_version: self
                .connection
                .query_row("PRAGMA user_version", [], |r| r.get(0))?,
            document_count: self.connection.query_row(
                "SELECT count(*) FROM documents",
                [],
                |r| r.get(0),
            )?,
            fts5_enabled: self.connection.query_row(
                "SELECT sqlite_compileoption_used('ENABLE_FTS5')",
                [],
                |r| r.get(0),
            )?,
        })
    }

    pub fn register(&mut self, document: &Document) -> Result<(), CoreError> {
        self.register_with_options(document, false)
    }

    /// Registers a document either for full knowledge indexing or as a lightweight read-only
    /// source (`skip_indexing = true`, ideal for manga CBZ, web novels, and fast HTML reading).
    pub fn register_with_options(
        &mut self,
        document: &Document,
        skip_indexing: bool,
    ) -> Result<(), CoreError> {
        self.register_with_classification(document, skip_indexing, true)
    }

    /// Registers a library document without running deterministic keyword classification so
    /// embedded publisher subjects or online catalog lookups can categorize it cleanly.
    pub fn register_library_document(
        &mut self,
        document: &Document,
        skip_indexing: bool,
    ) -> Result<(), CoreError> {
        self.register_with_classification(document, skip_indexing, false)
    }

    fn register_with_classification(
        &mut self,
        document: &Document,
        skip_indexing: bool,
        run_heuristic: bool,
    ) -> Result<(), CoreError> {
        self.invalidate_caches();
        if document.id.is_empty() || document.title.trim().is_empty() {
            return Err(CoreError::InvalidDocument(
                "identity and title are required",
            ));
        }
        let requires_local_file = document.source_provider == "local" || document.cached_locally;
        if requires_local_file && !Path::new(&document.local_path).is_file() {
            return Err(CoreError::InvalidDocument("local file is missing"));
        }
        let file_size_bytes = if document.file_size_bytes > 0 {
            document.file_size_bytes
        } else if Path::new(&document.local_path).is_file() {
            std::fs::metadata(&document.local_path)
                .map(|m| m.len())
                .unwrap_or(0)
        } else {
            0
        };
        let is_comic = matches!(
            document.media_type.as_str(),
            "application/vnd.comicbook+zip" | "application/x-cbz"
        );
        let initial_state = if skip_indexing || is_comic {
            "ready"
        } else {
            "pending"
        };
        let tx = self.connection.transaction()?;
        tx.execute(
            "INSERT INTO documents(id,title,local_path,media_type,ingestion_state,source_provider,source_locator,remote_etag,content_hash,file_size_bytes,cached_locally,last_accessed_at) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,strftime('%Y-%m-%dT%H:%M:%fZ','now'))",
            params![
                document.id,
                document.title,
                document.local_path,
                document.media_type,
                initial_state,
                document.source_provider,
                document.source_locator,
                document.remote_etag,
                document.content_hash,
                file_size_bytes as i64,
                i32::from(document.cached_locally),
            ],
        )?;
        tx.execute(
            "INSERT INTO document_editions(id,document_id) VALUES (?1,?2)",
            params![format!("{}:initial", document.id), document.id],
        )?;
        tx.execute(
            "INSERT INTO reading_positions(document_id) VALUES (?1)",
            [&document.id],
        )?;
        tx.execute(
            "INSERT OR IGNORE INTO document_metadata(document_id) VALUES (?1)",
            [&document.id],
        )?;
        if run_heuristic {
            auto_classification::apply(&tx, &document.id, &document.title, 0)?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn enable_document_indexing(&mut self, id: &str) -> Result<(), CoreError> {
        self.invalidate_caches();
        if self.connection.execute(
            "UPDATE documents SET ingestion_state='pending',error=NULL WHERE id=?1",
            [id],
        )? != 1
        {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        Ok(())
    }

    pub fn set_document_source(
        &mut self,
        id: &str,
        source_provider: &str,
        source_locator: Option<&str>,
        remote_etag: Option<&str>,
        content_hash: Option<&str>,
        file_size_bytes: u64,
    ) -> Result<(), CoreError> {
        self.invalidate_caches();
        if self.connection.execute(
            "UPDATE documents SET source_provider=?2,source_locator=?3,remote_etag=?4,content_hash=coalesce(?5,content_hash),file_size_bytes=CASE WHEN ?6>0 THEN ?6 ELSE file_size_bytes END WHERE id=?1",
            params![
                id,
                source_provider,
                source_locator,
                remote_etag,
                content_hash,
                file_size_bytes as i64,
            ],
        )? != 1
        {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        Ok(())
    }

    pub fn set_document_cached(
        &mut self,
        id: &str,
        local_path: Option<&str>,
        cached_locally: bool,
        file_size_bytes: Option<u64>,
    ) -> Result<(), CoreError> {
        self.invalidate_caches();
        let existing = self.document(id)?;
        let target_path = local_path.unwrap_or(&existing.local_path);
        if cached_locally && !Path::new(target_path).is_file() {
            return Err(CoreError::InvalidDocument("cached local file is missing"));
        }
        let resolved_size = file_size_bytes.unwrap_or_else(|| {
            if cached_locally {
                std::fs::metadata(target_path)
                    .map(|m| m.len())
                    .unwrap_or(existing.file_size_bytes)
            } else {
                existing.file_size_bytes
            }
        });
        if cached_locally {
            self.connection.execute(
                "UPDATE documents SET local_path=?2,cached_locally=1,file_size_bytes=CASE WHEN ?3>0 THEN ?3 ELSE file_size_bytes END,last_accessed_at=strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id=?1",
                params![id, target_path, resolved_size as i64],
            )?;
        } else {
            self.connection.execute(
                "UPDATE documents SET local_path=?2,cached_locally=0 WHERE id=?1",
                params![id, target_path],
            )?;
        }
        Ok(())
    }

    pub fn touch_document_access(&self, id: &str) -> Result<(), CoreError> {
        if self.connection.execute(
            "UPDATE documents SET last_accessed_at=strftime('%Y-%m-%dT%H:%M:%fZ','now') WHERE id=?1",
            [id],
        )? != 1
        {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        Ok(())
    }

    pub fn rename_remote_document(
        &self,
        id: &str,
        title: &str,
        revision: &str,
    ) -> Result<(), CoreError> {
        let tx = self.connection.unchecked_transaction()?;
        tx.execute(
            "UPDATE documents SET title=?2,remote_etag=?3 WHERE id=?1",
            params![id, title, revision],
        )?;
        tx.execute(
            "DELETE FROM document_identifiers WHERE document_id=?1 AND id_type='TITLE_NORM'",
            [id],
        )?;
        bibliography::register_document_title_tx(&tx, id, title)?;
        tx.execute("UPDATE bibliographic_references SET target_document_id=NULL,match_method=NULL,match_confidence=0 WHERE target_document_id=?1 AND match_method='exact-title'", [id])?;
        bibliography::resolve_bibliographic_links_tx(&tx)?;
        tx.commit()?;
        self.invalidate_caches();
        Ok(())
    }

    pub fn evictable_cached_documents(&self) -> Result<Vec<Document>, CoreError> {
        let sql = format!(
            "SELECT {DOCUMENT_COLUMNS} \
             FROM {DOCUMENT_JOIN} \
             WHERE d.cached_locally=1 AND d.source_provider<>'local' AND d.source_locator IS NOT NULL AND d.ingestion_state IN ('ready','failed') \
             ORDER BY coalesce(d.last_accessed_at,d.last_read_at,d.imported_at) ASC,d.id ASC"
        );
        let mut statement = self.connection.prepare(&sql)?;
        let items = statement
            .query_map([], document_row)?
            .collect::<Result<_, _>>()?;
        Ok(items)
    }

    pub fn documents(&self) -> Result<Vec<Document>, CoreError> {
        let sql = format!(
            "SELECT {DOCUMENT_COLUMNS} FROM {DOCUMENT_JOIN} ORDER BY d.imported_at DESC,d.id"
        );
        let mut statement = self.connection.prepare(&sql)?;
        let items = statement
            .query_map([], document_row)?
            .collect::<Result<_, _>>()?;
        Ok(items)
    }

    pub fn document(&self, id: &str) -> Result<Document, CoreError> {
        self.find_document(id)?
            .ok_or(CoreError::InvalidDocument("document does not exist"))
    }

    pub fn find_document(&self, id: &str) -> Result<Option<Document>, CoreError> {
        let sql = format!("SELECT {DOCUMENT_COLUMNS} FROM {DOCUMENT_JOIN} WHERE d.id=?1");
        Ok(self
            .connection
            .query_row(&sql, [id], document_row)
            .optional()?)
    }

    pub fn pdf_document_metadata(&self, id: &str) -> Result<PdfDocumentMetadata, CoreError> {
        let path = self
            .connection
            .query_row(
                "SELECT local_path FROM documents WHERE id=?1 AND media_type='application/pdf'",
                [id],
                |row| row.get::<_, String>(0),
            )
            .optional()?;
        match path {
            Some(path) => extraction::pdf_document_metadata(&path),
            None => Err(CoreError::InvalidDocument("PDF document does not exist")),
        }
    }

    pub fn indexed_pdf_page_count(&self, id: &str) -> Result<u32, CoreError> {
        Ok(self.connection.query_row(
            "SELECT coalesce(nullif(d.pdf_page_count, 0),
                (SELECT max(p.page_number) FROM passages p
                 JOIN document_editions e ON e.id = p.edition_id WHERE e.document_id = d.id), 0)
             FROM documents d WHERE d.id = ?1",
            [id],
            |row| row.get(0),
        )?)
    }

    pub fn categories(&self) -> Result<Vec<Category>, CoreError> {
        let mut query = self
            .connection
            .prepare("SELECT id,name,keywords_json FROM categories ORDER BY name COLLATE NOCASE")?;
        let items = query
            .query_map([], |r| {
                let raw_kw: String = r.get(2)?;
                let keywords: Vec<String> = serde_json::from_str(&raw_kw).unwrap_or_default();
                Ok(Category {
                    id: r.get(0)?,
                    name: r.get(1)?,
                    keywords,
                })
            })?
            .collect::<Result<_, _>>()?;
        Ok(items)
    }

    pub fn create_category(&self, id: &str, name: &str) -> Result<(), CoreError> {
        if id.is_empty() || name.trim().is_empty() || name.chars().count() > 80 {
            return Err(CoreError::InvalidDocument(
                "category needs a name of at most 80 characters",
            ));
        }
        self.connection.execute(
            "INSERT INTO categories(id,name) VALUES (?1,?2)",
            params![id, name.trim()],
        )?;
        Ok(())
    }

    pub fn remove_category(&self, id: &str) -> Result<(), CoreError> {
        self.connection
            .execute("DELETE FROM categories WHERE id=?1", [id])?;
        Ok(())
    }

    pub fn assign_category(&self, document: &str, category: Option<&str>) -> Result<(), CoreError> {
        if self.connection.execute(
            "UPDATE documents SET category_id=?2,category_manual=1,suggested_category_id=NULL,classification_confidence=0 WHERE id=?1",
            params![document, category],
        )? != 1
        {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        Ok(())
    }

    /// Assigns an online-catalog or publisher-metadata category unless manually overridden.
    pub fn set_catalog_category(
        &self,
        document: &str,
        category: Option<&str>,
    ) -> Result<bool, CoreError> {
        let exists: bool = self.connection.query_row(
            "SELECT EXISTS(SELECT 1 FROM documents WHERE id=?1)",
            [document],
            |r| r.get(0),
        )?;
        if !exists {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        let updated = self.connection.execute(
            "UPDATE documents SET category_id=?2,category_manual=0,suggested_category_id=?2, \
             classification_confidence=CASE WHEN ?2 IS NULL THEN 0.0 ELSE 1.0 END \
             WHERE id=?1 AND category_manual=0",
            params![document, category],
        )?;
        Ok(updated == 1)
    }

    /// Updates a catalog-derived author without overwriting a value edited by the user.
    pub fn set_catalog_author(&self, document: &str, author: &str) -> Result<bool, CoreError> {
        let normalized = author.trim();
        if normalized.is_empty() || normalized.chars().count() > 200 {
            return Err(CoreError::Validation(
                "author must be between 1 and 200 characters".into(),
            ));
        }
        let exists: bool = self.connection.query_row(
            "SELECT EXISTS(SELECT 1 FROM documents WHERE id=?1)",
            [document],
            |row| row.get(0),
        )?;
        if !exists {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        self.connection.execute(
            "INSERT OR IGNORE INTO document_metadata(document_id) VALUES (?1)",
            [document],
        )?;
        let updated = self.connection.execute(
            "UPDATE document_metadata SET author=?2,author_manual=0 \
             WHERE document_id=?1 AND author_manual=0 AND author IS NOT ?2",
            params![document, normalized],
        )?;
        Ok(updated == 1)
    }

    pub fn mark_opened(&self, document: &str) -> Result<(), CoreError> {
        if self.connection.execute(
            "UPDATE documents SET last_read_at=strftime('%Y-%m-%dT%H:%M:%fZ','now') \
             WHERE id=?1",
            [document],
        )? != 1
        {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        Ok(())
    }

    pub fn set_document_progress_fraction(
        &self,
        id: &str,
        progress_fraction: f64,
    ) -> Result<(), CoreError> {
        if !progress_fraction.is_finite() || !(0.0..=1.0).contains(&progress_fraction) {
            return Err(CoreError::Validation(
                "progress_fraction must be between 0.0 and 1.0".into(),
            ));
        }
        if !self.connection.query_row(
            "SELECT EXISTS(SELECT 1 FROM documents WHERE id=?1)",
            [id],
            |row| row.get::<_, bool>(0),
        )? {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        self.connection.execute(
            "INSERT INTO document_metadata(document_id,progress_fraction) VALUES (?1,?2) \
             ON CONFLICT(document_id) DO UPDATE SET progress_fraction=excluded.progress_fraction",
            params![id, progress_fraction],
        )?;
        Ok(())
    }

    pub fn update_document_details(
        &mut self,
        id: &str,
        update: &DocumentDetailsUpdate,
    ) -> Result<(), CoreError> {
        if let Some(status) = update.reading_status.as_deref() {
            if !matches!(
                status,
                "unread" | "want_to_read" | "reading" | "finished" | "paused"
            ) {
                return Err(CoreError::Validation(format!(
                    "invalid reading_status '{status}'"
                )));
            }
        }
        if let Some(rating) = update.rating {
            if !(1..=5).contains(&rating) {
                return Err(CoreError::Validation(
                    "rating must be between 1 and 5".into(),
                ));
            }
        }
        let current = self.document(id)?;
        let next_title = update
            .title
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(&current.title)
            .to_string();
        let next_author = match &update.author {
            Some(a) => {
                let t = a.trim();
                if t.is_empty() {
                    None
                } else {
                    Some(t.to_string())
                }
            }
            None => current.author,
        };
        let next_series_name = match &update.series_name {
            Some(s) => {
                let t = s.trim();
                if t.is_empty() {
                    None
                } else {
                    Some(t.to_string())
                }
            }
            None => current.series_name,
        };
        let next_series_index = if next_series_name.is_none() || update.clear_series_index {
            None
        } else {
            update.series_index.or(current.series_index)
        };
        let next_description = match &update.description {
            Some(d) => {
                let t = d.trim();
                if t.is_empty() {
                    None
                } else {
                    Some(t.to_string())
                }
            }
            None => current.description,
        };
        let next_status = update
            .reading_status
            .clone()
            .unwrap_or(current.reading_status);
        let next_rating = if update.clear_rating {
            None
        } else {
            update.rating.or(current.rating)
        };
        let title_changed = next_title != current.title;

        let tx = self.connection.transaction()?;
        tx.execute(
            "UPDATE documents SET title=?2 WHERE id=?1",
            params![id, next_title],
        )?;
        tx.execute(
            "INSERT INTO document_metadata( \
                document_id,author,series_name,series_index,description,reading_status,rating,finished_at,author_manual \
             ) VALUES (?1,?2,?3,?4,?5,?6,?7, \
                CASE WHEN ?6='finished' THEN strftime('%Y-%m-%dT%H:%M:%fZ','now') ELSE NULL END \
                ,?8 \
             ) ON CONFLICT(document_id) DO UPDATE SET \
                author=excluded.author,series_name=excluded.series_name,series_index=excluded.series_index, \
                description=excluded.description,reading_status=excluded.reading_status,rating=excluded.rating, \
                author_manual=CASE WHEN ?8=1 THEN 1 ELSE document_metadata.author_manual END, \
                finished_at=CASE WHEN excluded.reading_status='finished' \
                    THEN coalesce(document_metadata.finished_at,excluded.finished_at) \
                    ELSE NULL END",
            params![
                id,
                next_author,
                next_series_name,
                next_series_index,
                next_description,
                next_status,
                next_rating,
                update.author.is_some()
            ],
        )?;
        if title_changed {
            tx.execute(
                "DELETE FROM document_identifiers WHERE document_id=?1 AND id_type='TITLE_NORM'",
                [id],
            )?;
            bibliography::register_document_title_tx(&tx, id, &next_title)?;
            tx.execute(
                "UPDATE bibliographic_references SET target_document_id=NULL,match_method=NULL,match_confidence=0 WHERE target_document_id=?1 AND match_method='exact-title'",
                [id],
            )?;
            bibliography::resolve_bibliographic_links_tx(&tx)?;
        }
        tx.commit()?;
        if title_changed {
            self.invalidate_caches();
        }
        Ok(())
    }

    pub fn save_position(&self, id: &str, page: u32, scroll: u32) -> Result<(), CoreError> {
        if self.connection.execute(
            "UPDATE reading_positions SET page_index=?2,scroll_offset=?3 WHERE document_id=?1",
            params![id, page, scroll],
        )? != 1
        {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        Ok(())
    }

    /// Next zero-based PDF page to extract. A pending queue is drained before more pages
    /// are requested, so early pages become searchable while later pages are still being read.
    pub fn pdf_extraction_cursor(&self, id: &str) -> Result<Option<(String, u32)>, CoreError> {
        Ok(self.connection.query_row(
            "SELECT local_path,pdf_next_page FROM documents WHERE id=?1 AND media_type='application/pdf'
             AND cached_locally=1
             AND ingestion_state IN ('pending','extracting','indexing')
             AND ((pdf_page_count=0 AND indexed_passages=0) OR pdf_next_page<pdf_page_count)
             AND NOT EXISTS(SELECT 1 FROM extraction_queue WHERE document_id=?1)",
            [id], |row| Ok((row.get(0)?, row.get(1)?)),
        ).optional()?)
    }

    pub fn fail_pdf_extraction(
        &self,
        id: &str,
        first: u32,
        message: &str,
    ) -> Result<IngestionProgress, CoreError> {
        self.connection.execute(
            "UPDATE documents SET ingestion_state='failed',error=?3 WHERE id=?1 AND pdf_next_page=?2
             AND ingestion_state IN ('pending','extracting','indexing') AND (pdf_page_count=0 OR pdf_next_page<pdf_page_count)",
            params![id, first, message],
        )?;
        self.progress(id)
    }

    /// Commits a contiguous range of page texts together with its resume position.
    /// A repeated or obsolete submission cannot replace an already committed page.
    pub fn stage_pdf_pages(
        &mut self,
        id: &str,
        first: u32,
        page_count: u32,
        pages: &[String],
        method: &str,
    ) -> Result<IngestionProgress, CoreError> {
        let end = first
            .checked_add(
                u32::try_from(pages.len())
                    .map_err(|_| CoreError::InvalidDocument("invalid page range"))?,
            )
            .ok_or(CoreError::InvalidDocument("invalid page range"))?;
        if end == first || end > page_count {
            return Err(CoreError::InvalidDocument("invalid page range"));
        }
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let advanced = tx.execute(
            "UPDATE documents SET pdf_next_page=?3,pdf_page_count=?4,ingestion_state='extracting',error=NULL
             WHERE id=?1 AND media_type='application/pdf' AND pdf_next_page=?2 AND pdf_page_count IN (0,?4)
             AND ingestion_state IN ('pending','extracting','indexing')",
            params![id, first, end, page_count],
        )?;
        if advanced != 0 {
            let mut ordinal: u32 = tx.query_row("SELECT coalesce((SELECT max(ordinal)+1 FROM extraction_queue WHERE document_id=?1),indexed_passages) FROM documents WHERE id=?1", [id], |row| row.get(0))?;
            let mut insert = tx.prepare_cached(INSERT_QUEUED_PASSAGE)?;
            let mut skipped = 0;
            for (index, text) in pages.iter().enumerate() {
                let passages = extraction::pdf_passages(text, first + index as u32 + 1, method)?;
                if passages.is_empty() {
                    skipped += 1;
                }
                for passage in passages {
                    insert.execute(params![
                        id,
                        ordinal,
                        passage.section,
                        passage.page_number,
                        passage.text,
                        passage.start_offset,
                        passage.end_offset,
                        passage.extraction_method
                    ])?;
                    ordinal += 1;
                }
            }
            drop(insert);
            tx.execute(
                "UPDATE documents SET pdf_skipped_pages=pdf_skipped_pages+?2 WHERE id=?1",
                params![id, skipped],
            )?;
            if end == page_count {
                let (state, error) = if ordinal == 0 {
                    (
                        "failed",
                        Some("No indexable text was found. Scanned pages are skipped."),
                    )
                } else {
                    ("indexing", None)
                };
                tx.execute(
                    "UPDATE documents SET ingestion_state=?2,error=?3 WHERE id=?1",
                    params![id, state, error],
                )?;
            }
        }
        tx.commit()?;
        self.progress(id)
    }

    pub fn process_document(
        &mut self,
        id: &str,
        batch_size: u32,
    ) -> Result<IngestionProgress, CoreError> {
        self.process_document_internal(id, batch_size, true)
    }

    /// Indexes document passages without triggering deterministic keyword categorization.
    pub fn process_library_document(
        &mut self,
        id: &str,
        batch_size: u32,
    ) -> Result<IngestionProgress, CoreError> {
        self.process_document_internal(id, batch_size, false)
    }

    fn process_document_internal(
        &mut self,
        id: &str,
        batch_size: u32,
        run_heuristic: bool,
    ) -> Result<IngestionProgress, CoreError> {
        self.invalidate_caches();
        if let Some((_, first)) = self.pdf_extraction_cursor(id)? {
            let document = self.document(id)?;
            let mut pages = Vec::with_capacity(16);
            let mut cursor = first;
            let mut pages_in_slice = 0u32;
            let result = extraction::visit_pdf_pages(&document, first, |page, total, text| {
                pages.push(text);
                pages_in_slice += 1;
                if pages.len() == 16 || page == total || pages_in_slice >= 128 {
                    let progress =
                        self.stage_pdf_pages(id, cursor, total, &pages, "pdf-extract-0.12.1")?;
                    cursor = page;
                    pages.clear();
                    if pages_in_slice >= 128 {
                        return Ok(false);
                    }
                    return Ok(progress.state == "extracting");
                }
                Ok(true)
            });
            if let Err(error) = result {
                return self.fail_pdf_extraction(id, cursor, &error.to_string());
            }
        }
        self.process_document_with_options(id, batch_size, extraction::extract, run_heuristic)
    }

    #[cfg(test)]
    fn process_document_with_extractor(
        &mut self,
        id: &str,
        batch_size: u32,
        extract: impl FnOnce(&Document) -> Result<Vec<extraction::ExtractedPassage>, CoreError>,
    ) -> Result<IngestionProgress, CoreError> {
        self.process_document_with_options(id, batch_size, extract, true)
    }

    fn process_document_with_options(
        &mut self,
        id: &str,
        batch_size: u32,
        extract: impl FnOnce(&Document) -> Result<Vec<extraction::ExtractedPassage>, CoreError>,
        run_heuristic: bool,
    ) -> Result<IngestionProgress, CoreError> {
        let document = self.document(id)?;
        let staged_drive_edition = document.source_provider == "google_drive_pending";
        if matches!(
            document.ingestion_state.as_str(),
            "paused" | "ready" | "failed"
        ) {
            return self.progress(id);
        }
        let queue_count: u32 = self.connection.query_row(
            "SELECT count(*) FROM extraction_queue WHERE document_id=?1",
            [id],
            |r| r.get(0),
        )?;
        if queue_count == 0 && document.indexed_passages == 0 {
            if !document.cached_locally || !Path::new(&document.local_path).is_file() {
                return Err(CoreError::InvalidDocument(
                    "source file must be cached locally before extraction",
                ));
            }
            if document.media_type == "application/pdf" && self.pdf_extraction_cursor(id)?.is_some()
            {
                return self.progress(id);
            }
            let changed = self.connection.execute(
                "UPDATE documents SET ingestion_state='extracting',error=NULL WHERE id=?1 AND ingestion_state IN ('pending','extracting','indexing')",
                [id],
            )?;
            if changed == 0 {
                return self.progress(id);
            }
            match extract(&document) {
                Ok(passages) if passages.is_empty() => {
                    self.connection.execute(
                        "UPDATE documents SET ingestion_state=CASE WHEN source_provider='google_drive_pending' THEN 'failed' ELSE 'ready' END,
                                error=CASE WHEN source_provider='google_drive_pending' THEN 'No indexable text was found.' ELSE NULL END WHERE id=?1",
                        [id],
                    )?;
                    return self.progress(id);
                }
                Ok(passages) => {
                    let tx = self.connection.transaction()?;
                    for (ordinal, passage) in passages.into_iter().enumerate() {
                        execute_cached(
                            &tx,
                            INSERT_QUEUED_PASSAGE,
                            params![
                                id,
                                ordinal as u32,
                                passage.section,
                                passage.page_number,
                                passage.text,
                                passage.start_offset,
                                passage.end_offset,
                                passage.extraction_method
                            ],
                        )?;
                    }
                    tx.execute(
                        "UPDATE documents SET ingestion_state=CASE WHEN ingestion_state='paused' THEN 'paused' ELSE 'indexing' END WHERE id=?1",
                        [id],
                    )?;
                    tx.commit()?;
                }
                Err(error) => {
                    self.connection.execute(
                        "UPDATE documents SET ingestion_state='failed',error=?2 WHERE id=?1",
                        params![id, error.to_string()],
                    )?;
                    return self.progress(id);
                }
            }
        }
        // Another connection can pause extraction while no SQLite transaction is held.
        if self.document(id)?.ingestion_state == "paused" {
            return self.progress(id);
        }
        let relation_vocab = self.active_relation_vocab();
        let predicate_rules = terminology::load_predicate_rules(&self.connection)?;
        let predicates =
            clause_extraction::precompute_predicates(&relation_vocab, &predicate_rules);
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let current: String = tx.query_row(
            "SELECT ingestion_state FROM documents WHERE id=?1",
            [id],
            |row| row.get(0),
        )?;
        if matches!(current.as_str(), "paused" | "ready" | "failed") {
            drop(tx);
            return self.progress(id);
        }
        let has_terminology_entries: bool = tx.query_row(
            "SELECT EXISTS(SELECT 1 FROM terminology_entries LIMIT 1)",
            [],
            |r| r.get(0),
        )?;
        let batch = {
            let mut statement = tx.prepare_cached("SELECT ordinal,section,page_number,text,start_offset,end_offset,extraction_method FROM extraction_queue WHERE document_id=?1 ORDER BY ordinal LIMIT ?2")?;
            let limit = batch_size.clamp(1, 128);
            let rows = statement.query_map(params![id, limit], |r| {
                Ok((
                    r.get::<_, u32>(0)?,
                    extraction::ExtractedPassage {
                        section: r.get(1)?,
                        page_number: r.get(2)?,
                        text: r.get(3)?,
                        start_offset: r.get(4)?,
                        end_offset: r.get(5)?,
                        extraction_method: r.get(6)?,
                    },
                ))
            })?;
            rows.collect::<Result<Vec<_>, _>>()?
        };
        let edition = format!("{id}:initial");
        let mut bib_changed = bibliography::register_document_title_tx(&tx, id, &document.title)?;
        for (ordinal, passage) in &batch {
            let passage_id = format!("{id}:p:{ordinal}");
            execute_cached(&tx, "INSERT INTO passages(id,edition_id,section,page_number,text,start_offset,end_offset,extraction_method,processing_version,ordinal,assertion_index_version) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11)",params![passage_id,edition,passage.section,passage.page_number,passage.text,passage.start_offset,passage.end_offset,passage.extraction_method,PROCESSING_VERSION,ordinal,ASSERTION_INDEX_VERSION])?;
            index_concepts_fast(
                &tx,
                id,
                &passage_id,
                &edition,
                &passage.text,
                &predicates,
                has_terminology_entries,
            )?;
            bib_changed |= bibliography::index_passage_bibliography_tx(
                &tx,
                id,
                &document.title,
                &passage_id,
                *ordinal,
                passage.section.as_deref(),
                &passage.text,
            )?;
            semantic::index_distributional_embedding_tx(&tx, &passage_id, &passage.text)?;
            execute_cached(
                &tx,
                "DELETE FROM extraction_queue WHERE document_id=?1 AND ordinal=?2",
                params![id, ordinal],
            )?;
        }
        execute_cached(&tx, "UPDATE documents SET indexed_passages=indexed_passages+?2,ingestion_state=CASE WHEN pdf_next_page<pdf_page_count THEN 'extracting' WHEN EXISTS(SELECT 1 FROM extraction_queue WHERE document_id=?1) THEN 'indexing' ELSE 'ready' END, error=CASE WHEN pdf_next_page=pdf_page_count AND pdf_skipped_pages>0 AND NOT EXISTS(SELECT 1 FROM extraction_queue WHERE document_id=?1) THEN printf('%d pages without indexable text were skipped.', pdf_skipped_pages) ELSE NULL END WHERE id=?1",params![id,batch.len() as u32])?;
        if staged_drive_edition {
            let published = tx.execute(
                "UPDATE documents SET source_provider='google_drive' WHERE id=?1 AND ingestion_state='ready'",
                [id],
            )?;
            if published != 0 {
                tx.execute(
                    "UPDATE bibliographic_references SET target_document_id=NULL,match_method=NULL,match_confidence=0
                     WHERE target_document_id IN (
                         SELECT id FROM documents WHERE source_provider='google_drive' AND source_locator=?1 AND id<>?2
                     )",
                    params![document.source_locator, id],
                )?;
                tx.execute(
                    "UPDATE documents SET source_provider='google_drive_archive',title=title || ' (earlier edition)'
                     WHERE source_provider='google_drive' AND source_locator=?1 AND id<>?2",
                    params![document.source_locator, id],
                )?;
                bib_changed = true;
            }
        }
        if bib_changed && (staged_drive_edition || !batch.is_empty()) {
            bibliography::resolve_bibliographic_links_tx(&tx)?;
        }
        tx.commit()?;
        self.invalidate_caches();
        let progress = self.progress(id)?;
        if run_heuristic
            && (progress.state == "ready" || (document.indexed_passages == 0 && !batch.is_empty()))
        {
            let _ = self.classify_document(id);
        }
        Ok(progress)
    }

    fn progress(&self, id: &str) -> Result<IngestionProgress, CoreError> {
        let document = self.document(id)?;
        let remaining: u32 = self.connection.query_row(
            "SELECT count(*) FROM extraction_queue WHERE document_id=?1",
            [id],
            |r| r.get(0),
        )?;
        Ok(IngestionProgress {
            document_id: id.into(),
            state: document.ingestion_state,
            processed: document.indexed_passages,
            total: document.indexed_passages + remaining,
            error: document.error,
        })
    }

    pub fn set_ingestion_paused(&self, id: &str, paused: bool) -> Result<(), CoreError> {
        self.document(id)?;
        if paused {
            self.connection.execute("UPDATE documents SET ingestion_state='paused' WHERE id=?1 AND ingestion_state IN ('pending','extracting','indexing')",[id])?;
        } else {
            self.connection.execute("UPDATE documents SET ingestion_state=CASE WHEN EXISTS(SELECT 1 FROM extraction_queue WHERE document_id=?1) THEN 'indexing' ELSE 'pending' END WHERE id=?1 AND ingestion_state='paused'",[id])?;
        }
        Ok(())
    }

    pub fn retry_document(&mut self, id: &str) -> Result<(), CoreError> {
        self.invalidate_caches();
        self.document(id)?;
        let tx = self.connection.transaction()?;
        tx.execute("DELETE FROM extraction_queue WHERE document_id=?1", [id])?;
        tx.execute("DELETE FROM passages WHERE edition_id IN (SELECT id FROM document_editions WHERE document_id=?1)",[id])?;
        prune_graph(&tx)?;
        tx.execute("UPDATE documents SET ingestion_state='pending',indexed_passages=0,pdf_next_page=0,pdf_page_count=0,pdf_skipped_pages=0,error=NULL WHERE id=?1",[id])?;
        tx.commit()?;
        Ok(())
    }

    pub fn passages(&self, id: &str, page: Option<u32>) -> Result<Vec<Passage>, CoreError> {
        self.document(id)?;
        let filter = if page.is_some() {
            "AND p.page_number=?2"
        } else {
            ""
        };
        let sql=format!("SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} WHERE d.id=?1 {filter} ORDER BY p.ordinal");
        let mut statement = self.connection.prepare_cached(&sql)?;
        let rows = if let Some(number) = page {
            statement.query_map(params![id, number], passage_row)?
        } else {
            statement.query_map([id], passage_row)?
        };
        let items = rows.collect::<Result<_, _>>()?;
        Ok(items)
    }

    pub fn passage_range(
        &self,
        id: &str,
        first: u32,
        count: u32,
    ) -> Result<Vec<Passage>, CoreError> {
        let end = first.saturating_add(count.clamp(1, 48));
        let sql = format!(
            "SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN}
             WHERE d.id = ?1 AND p.ordinal >= ?2 AND p.ordinal < ?3 ORDER BY p.ordinal"
        );
        let mut query = self.connection.prepare_cached(&sql)?;
        let rows = query.query_map(params![id, first, end], passage_row)?;
        Ok(rows.collect::<Result<_, _>>()?)
    }

    pub fn sections(&self, id: &str) -> Result<Vec<Section>, CoreError> {
        let mut statement=self.connection.prepare("SELECT coalesce(p.section,'Text'),min(p.ordinal),p.page_number FROM passages p JOIN document_editions e ON e.id=p.edition_id WHERE e.document_id=?1 GROUP BY coalesce(p.section,'Text'),p.page_number ORDER BY min(p.ordinal)")?;
        let items = statement
            .query_map([id], |r| {
                Ok(Section {
                    title: r.get(0)?,
                    ordinal: r.get(1)?,
                    page_number: r.get(2)?,
                })
            })?
            .collect::<Result<_, _>>()?;
        Ok(items)
    }

    pub fn search(
        &self,
        query: &str,
        document_id: Option<&str>,
        limit: u32,
    ) -> Result<Vec<Passage>, CoreError> {
        let expression = search_expression(query);
        if expression.is_empty() {
            return Ok(Vec::new());
        }
        let sql=format!("SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} JOIN passages_fts f ON p.rowid=f.rowid WHERE passages_fts MATCH ?1 AND (?2 IS NULL OR d.id=?2) ORDER BY bm25(passages_fts),d.id,p.ordinal LIMIT ?3");
        let mut statement = self.connection.prepare(&sql)?;
        let items = statement
            .query_map(
                params![expression, document_id, limit.clamp(1, 100)],
                passage_row,
            )?
            .collect::<Result<_, _>>()?;
        Ok(items)
    }

    /// Reserve the first round of evidence for the strongest passage from each matching book.
    pub fn search_evidence(&self, query: &str, limit: u32) -> Result<Vec<Passage>, CoreError> {
        let expression = search_expression(query);
        if expression.is_empty() {
            return Ok(Vec::new());
        }
        let sql = format!(
            "WITH matches AS MATERIALIZED (
                 SELECT p.rowid AS passage_rowid, e.document_id, p.ordinal, bm25(passages_fts) AS score
                 FROM passages_fts JOIN passages p ON p.rowid=passages_fts.rowid
                 JOIN document_editions e ON e.id=p.edition_id WHERE passages_fts MATCH ?1
             ), ranked AS (
                 SELECT *, row_number() OVER(PARTITION BY document_id ORDER BY score, ordinal, passage_rowid) AS position
                 FROM matches
             )
             SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} JOIN ranked ON ranked.passage_rowid=p.rowid
             WHERE position<=2 ORDER BY position, score, ranked.document_id, ranked.ordinal, ranked.passage_rowid LIMIT ?2",
        );
        let mut statement = self.connection.prepare(&sql)?;
        let passages = statement
            .query_map(params![expression, limit.clamp(1, 16)], passage_row)?
            .collect::<Result<_, _>>()?;
        Ok(passages)
    }

    pub fn concepts(&self, query: &str, limit: u32) -> Result<Vec<Concept>, CoreError> {
        let trimmed = query.trim();
        let cap = limit.clamp(1, 1000) as usize;
        if trimmed.is_empty() {
            let mut statement = self.connection.prepare_cached(
                "SELECT id, label, mention_count FROM concepts
                 ORDER BY mention_count DESC, length(label) DESC, label
                 LIMIT ?1",
            )?;
            let items = statement
                .query_map([cap as u32], concept_row)?
                .collect::<Result<_, _>>()?;
            return Ok(items);
        }

        let mut results: Vec<Concept> = Vec::with_capacity(cap.min(64));
        let mut seen = std::collections::HashSet::new();
        let tokens: Vec<String> = trimmed
            .split(|c: char| !c.is_alphanumeric())
            .filter(|s| !s.is_empty())
            .map(|s| format!("\"{}\"*", s.replace('"', "\"\"")))
            .collect();
        if !tokens.is_empty() {
            let fts_query = tokens.join(" ");
            let mut stmt = self.connection.prepare_cached(
                "SELECT c.id, c.label, c.mention_count
                 FROM concepts_fts f
                 JOIN concepts c ON c.rowid = f.rowid
                 WHERE concepts_fts MATCH ?1
                 ORDER BY bm25(concepts_fts), c.mention_count DESC, length(c.label) DESC, c.label
                 LIMIT ?2",
            )?;
            for row in stmt.query_map(params![fts_query, cap as u32], concept_row)? {
                let c = row?;
                if seen.insert(c.id.clone()) {
                    results.push(c);
                }
            }
        }

        if results.len() < cap {
            if trimmed.chars().count() >= 3 {
                let trigram_query = format!("\"{}\"", trimmed.replace('"', "\"\""));
                let mut stmt = self.connection.prepare_cached(
                    "SELECT c.id, c.label, c.mention_count
                     FROM concepts_trigram_fts f
                     JOIN concepts c ON c.rowid = f.rowid
                     WHERE concepts_trigram_fts MATCH ?1
                     ORDER BY c.mention_count DESC, length(c.label) DESC, c.label
                     LIMIT ?2",
                )?;
                for row in stmt.query_map(params![trigram_query, (cap * 2) as u32], concept_row)? {
                    let c = row?;
                    if seen.insert(c.id.clone()) {
                        results.push(c);
                        if results.len() >= cap {
                            break;
                        }
                    }
                }
            } else {
                let mut stmt = self.connection.prepare_cached(
                    "SELECT c.id, c.label, c.mention_count
                     FROM concepts c
                     WHERE instr(lower(c.label), lower(?1)) > 0
                        OR EXISTS(SELECT 1 FROM concept_aliases a WHERE a.concept_id = c.id AND instr(lower(a.alias), lower(?1)) > 0)
                     ORDER BY c.mention_count DESC, length(c.label) DESC, c.label
                     LIMIT ?2",
                )?;
                for row in stmt.query_map(params![trimmed, (cap * 2) as u32], concept_row)? {
                    let c = row?;
                    if seen.insert(c.id.clone()) {
                        results.push(c);
                        if results.len() >= cap {
                            break;
                        }
                    }
                }
            }
        }

        Ok(results)
    }

    pub fn concepts_for_passage(&self, id: &str) -> Result<Vec<Concept>, CoreError> {
        let mut statement=self.connection.prepare("SELECT c.id,c.label,count(*) FROM concepts c JOIN concept_mentions m ON m.concept_id=c.id WHERE m.passage_id=?1 GROUP BY c.id ORDER BY length(c.label) DESC,c.label LIMIT 16")?;
        let items = statement
            .query_map([id], concept_row)?
            .collect::<Result<_, _>>()?;
        Ok(items)
    }

    /// Anchors and results use the same context gate, so isolated word matches are not marked.
    pub fn passage_links(
        &self,
        document: &str,
        page: Option<u32>,
    ) -> Result<Vec<PassageLink>, CoreError> {
        let passages = self.passages(document, page)?;
        let mut links = Vec::new();
        for passage in passages {
            if self.passage_relations(&passage.id, 1)?.is_empty() {
                continue;
            }
            let mut query = self.connection.prepare("SELECT m.concept_id,c.label,m.start_offset,m.end_offset FROM concept_mentions m JOIN concepts c ON c.id=m.concept_id WHERE m.passage_id=?1 ORDER BY m.start_offset")?;
            let mentions = query
                .query_map([&passage.id], |r| {
                    Ok(PassageLink {
                        passage_id: passage.id.clone(),
                        concept_id: r.get(0)?,
                        label: r.get(1)?,
                        start_offset: r.get(2)?,
                        end_offset: r.get(3)?,
                    })
                })?
                .collect::<Result<Vec<_>, _>>()?;
            links.extend(mentions);
        }
        Ok(links)
    }

    pub fn passage_links_for_passage(&self, id: &str) -> Result<Vec<PassageLink>, CoreError> {
        if self.passage_relations(id, 1)?.is_empty() {
            return Ok(Vec::new());
        }
        let mut query = self.connection.prepare("SELECT m.concept_id,c.label,m.start_offset,m.end_offset FROM concept_mentions m JOIN concepts c ON c.id=m.concept_id WHERE m.passage_id=?1 ORDER BY m.start_offset")?;
        let items = query
            .query_map([id], |r| {
                Ok(PassageLink {
                    passage_id: id.into(),
                    concept_id: r.get(0)?,
                    label: r.get(1)?,
                    start_offset: r.get(2)?,
                    end_offset: r.get(3)?,
                })
            })?
            .collect::<Result<Vec<_>, _>>()?;
        Ok(items)
    }

    /// The reading window spans PDF page breaks but stays in the cited edition.
    pub fn reading_window(&self, id: &str) -> Result<Vec<Passage>, CoreError> {
        let sql = format!(
            "SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN}
             JOIN passages focus ON focus.id=?1 AND focus.edition_id=p.edition_id
             WHERE p.ordinal BETWEEN focus.ordinal-1 AND focus.ordinal+1 ORDER BY p.ordinal"
        );
        let mut query = self.connection.prepare_cached(&sql)?;
        let rows = query.query_map([id], passage_row)?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn passage_context(&self, id: &str) -> Result<Vec<Passage>, CoreError> {
        let sql = format!(
            "SELECT {PASSAGE_COLUMNS}
             FROM passages focus
             JOIN {PASSAGE_JOIN}
             WHERE focus.id=?1
               AND p.edition_id=focus.edition_id
               AND p.page_number IS focus.page_number
               AND p.ordinal BETWEEN max(0, focus.ordinal-1) AND focus.ordinal+1
             ORDER BY p.ordinal"
        );
        let mut query = self.connection.prepare_cached(&sql)?;
        let items = query
            .query_map([id], passage_row)?
            .collect::<Result<Vec<_>, _>>()?;
        Ok(items)
    }

    pub(crate) fn passage_contexts_batch<'a>(
        &self,
        ids: impl IntoIterator<Item = &'a str>,
    ) -> Result<BatchPassageContexts, CoreError> {
        const BATCH_SIZE: usize = 32;
        let mut unique: Vec<&str> = ids.into_iter().collect();
        unique.sort_unstable();
        unique.dedup();
        if unique.is_empty() {
            return Ok((std::collections::HashMap::new(), 0, 0));
        }

        let sql = format!(
            "SELECT focus.id, {PASSAGE_COLUMNS}
             FROM passages focus
             JOIN {PASSAGE_JOIN}
             WHERE focus.id IN (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22,?23,?24,?25,?26,?27,?28,?29,?30,?31,?32)
               AND p.edition_id=focus.edition_id
               AND p.page_number IS focus.page_number
               AND p.ordinal BETWEEN max(0, focus.ordinal-1) AND focus.ordinal+1
             ORDER BY focus.id, p.ordinal"
        );
        let mut stmt = self.connection.prepare_cached(&sql)?;
        let mut map: std::collections::HashMap<String, Vec<Passage>> =
            std::collections::HashMap::with_capacity(unique.len());
        let mut query_count = 0usize;

        for chunk in unique.chunks(BATCH_SIZE) {
            query_count += 1;
            let mut slot_refs: [Option<&str>; BATCH_SIZE] = [None; BATCH_SIZE];
            for (slot, &id) in slot_refs.iter_mut().zip(chunk.iter()) {
                *slot = Some(id);
            }
            let mut rows = stmt.query(rusqlite::params_from_iter(slot_refs))?;
            while let Some(row) = rows.next()? {
                let focus_id: String = row.get(0)?;
                let passage = passage_row_at(row, 1)?;
                map.entry(focus_id).or_default().push(passage);
            }
        }
        Ok((map, unique.len(), query_count))
    }

    /// Rank grounded assertion connections and bounded lexical candidates.
    pub fn passage_relations(
        &self,
        passage_id: &str,
        limit: u32,
    ) -> Result<Vec<Reference>, CoreError> {
        self.scoped_passage_relations(passage_id, false, limit)
    }

    pub fn scoped_passage_relations(
        &self,
        passage_id: &str,
        other_books_only: bool,
        limit: u32,
    ) -> Result<Vec<Reference>, CoreError> {
        let cache_key = (passage_id.to_owned(), other_books_only);
        let epoch = self.cache_epoch()?;
        {
            let mut cache = self.relation_cache.borrow_mut();
            if cache.0 != epoch {
                cache.0 = epoch;
                cache.1.clear();
            }
            if let Some(items) = cache.1.get(&cache_key) {
                return Ok(items
                    .iter()
                    .take(limit.clamp(1, 16) as usize)
                    .cloned()
                    .collect());
            }
        }
        let source_context = self.passage_context(passage_id)?;
        let Some(source) = source_context.iter().find(|p| p.id == passage_id) else {
            return Ok(Vec::new());
        };
        if relevance::terms(&source.text).len() < 2 {
            return Ok(Vec::new());
        }
        let weights = semantic::load_retrieval_weights(&self.connection, "default");
        let mut ranked_map = self.assertion_connections(source, other_books_only)?;
        for reference in ranked_map.values_mut() {
            self.enrich_hybrid_breakdown(source, reference, &weights)?;
        }

        let already_seen: BTreeSet<String> = ranked_map.keys().cloned().collect();
        for reference in
            self.lexical_candidates(source, other_books_only, &already_seen, &weights)?
        {
            ranked_map
                .entry(reference.passage.id.clone())
                .or_insert(reference);
        }

        for reference in
            bibliography::bibliographic_connections(&self.connection, source, other_books_only)?
        {
            ranked_map
                .entry(reference.passage.id.clone())
                .or_insert(reference);
        }

        for hit in semantic::semantic_similar_passages_for_store(self, source, other_books_only, 8)?
        {
            // In flat `scoped_passage_relations`, only promote neural embeddings (or distributional hits
            // backed by multi-term overlap) so isolated single-word coincidences never pass the gate.
            if !hit.is_neural || ranked_map.contains_key(&hit.passage.id) {
                continue;
            }
            let c_score =
                semantic::concept_overlap_score(&self.connection, &source.id, &hit.passage.id)?;
            let score = weights.vector_weight * hit.similarity + weights.concept_weight * c_score;
            ranked_map.insert(
                hit.passage.id.clone(),
                Reference {
                    passage: hit.passage,
                    concept_id: String::new(),
                    relationship_type: "SEMANTIC_SIMILARITY".into(),
                    explanation: if hit.is_neural {
                        format!(
                            "Similar meaning detected ({}, cosine {:.2}) — not a verified relationship.",
                            hit.model_id, hit.similarity
                        )
                    } else {
                        format!(
                            "Similar context detected ({}, cosine {:.2}) — not a verified relationship.",
                            hit.model_id, hit.similarity
                        )
                    },
                    verification_status: if hit.is_neural {
                        "semantic-embedding-candidate".into()
                    } else {
                        "semantic-distributional-candidate".into()
                    },
                    context: Vec::new(),
                    score,
                    evidence: Vec::new(),
                    feedback: None,
                    discovery_channel: "SEMANTIC_SIMILARITY".into(),
                    epistemic_status: "semantic-similarity-candidate".into(),
                    conflict_kind: None,
                    modality_note: Some("Similarity candidate, not an asserted claim".into()),
                    score_breakdown: Some(ScoreBreakdown {
                        lexical: 0.0,
                        concept: c_score,
                        relation: 0.0,
                        vector: hit.similarity,
                        bibliographic: 0.0,
                    }),
                },
            );
        }

        let mut ranked: Vec<_> = ranked_map.into_values().collect();
        self.apply_connection_feedback(source, &mut ranked)?;
        passage_connections::sort_references(&mut ranked);
        ranked.truncate(16);
        let (contexts, _, _) =
            self.passage_contexts_batch(ranked.iter().map(|r| r.passage.id.as_str()))?;
        for reference in &mut ranked {
            reference.context = contexts
                .get(&reference.passage.id)
                .cloned()
                .unwrap_or_default();
        }
        let result = ranked
            .iter()
            .take(limit.clamp(1, 16) as usize)
            .cloned()
            .collect();
        let mut cache = self.relation_cache.borrow_mut();
        if cache.1.len() >= 48 {
            cache.1.clear();
        }
        cache.1.insert(cache_key, ranked);
        Ok(result)
    }

    pub fn references_for(
        &self,
        concept_id: &str,
        source_document_id: Option<&str>,
        limit: u32,
    ) -> Result<Vec<Reference>, CoreError> {
        let label: Option<String> = self
            .connection
            .query_row(
                "SELECT label FROM concepts WHERE id=?1",
                [concept_id],
                |r| r.get(0),
            )
            .optional()?;
        let Some(label) = label else {
            return Ok(Vec::new());
        };
        let equivs = terminology::equivalent_concepts(&self.connection, concept_id)?;
        let cap = limit.clamp(1, 100) as usize;
        let fetch_cap = cap.saturating_mul(4).min(200);

        // Fetch mentions of this concept and its terminology/acronym/morphological equivalents,
        // along with mention count in each passage and whether grounded typed assertions exist.
        // Driving from `concept_mentions` uses `mentions_concept_passage` without a temp B-tree,
        // and typed passage membership uses the sparse non-co-occurrence partial indexes once per concept.
        let sql = format!(
            "SELECT {PASSAGE_COLUMNS}, count(*) AS m_cnt
             FROM concept_mentions m
             CROSS JOIN passages p ON p.id = m.passage_id
             JOIN document_editions e ON e.id = p.edition_id
             JOIN documents d ON d.id = e.document_id
             WHERE m.concept_id = ?1 AND (?2 IS NULL OR d.id <> ?2)
             GROUP BY m.passage_id
             LIMIT ?3"
        );
        let mut stmt = self.connection.prepare_cached(&sql)?;
        let mut label_stmt = self
            .connection
            .prepare_cached("SELECT label FROM concepts WHERE id=?1")?;
        let mut typed_stmt = self.connection.prepare_cached(
            "SELECT ev.passage_id FROM relationships r
             JOIN assertions a ON a.relationship_id = r.id
             JOIN evidence ev ON ev.assertion_id = a.id
             WHERE r.relationship_type <> 'CO_OCCURS_WITH'
               AND r.source_concept_id = ?1
               AND a.review_status <> 'rejected'
             UNION ALL
             SELECT ev.passage_id FROM relationships r
             JOIN assertions a ON a.relationship_id = r.id
             JOIN evidence ev ON ev.assertion_id = a.id
             WHERE r.relationship_type <> 'CO_OCCURS_WITH'
               AND r.target_concept_id = ?1
               AND a.review_status <> 'rejected'",
        )?;

        struct ScoredCandidate {
            passage: Passage,
            matched_concept_id: String,
            matched_label: String,
            eq_reason: String,
            is_exact: bool,
            raw_score: f64,
        }

        let mut by_passage: BTreeMap<String, ScoredCandidate> = BTreeMap::new();
        for (cid, (reason, eq_conf)) in &equivs {
            let matched_label = if cid == concept_id {
                label.clone()
            } else {
                let Some(lbl) = label_stmt
                    .query_row([cid], |r| r.get::<_, String>(0))
                    .optional()?
                else {
                    continue;
                };
                lbl
            };
            let typed_passages: std::collections::HashSet<String> = typed_stmt
                .query_map([cid], |r| r.get::<_, String>(0))?
                .collect::<Result<_, _>>()?;
            let rows = stmt
                .query_map(params![cid, source_document_id, fetch_cap as u32], |r| {
                    Ok((passage_row(r)?, r.get::<_, u32>(12)?))
                })?
                .collect::<Result<Vec<_>, _>>()?;

            for (passage, mention_count) in rows {
                let has_typed = typed_passages.contains(&passage.id);
                let is_exact = cid == concept_id;
                let word_count = passage.text.split_whitespace().count();
                // POS-assisted definitional/explanatory quality: copula ("is/are") + concept near start
                let definitional_bonus = if is_definitional_passage(&passage.text, &matched_label) {
                    0.45
                } else {
                    0.0
                };
                let assertion_bonus = if has_typed { 0.35 } else { 0.0 };
                let substance_bonus = ((word_count.min(120) as f64) / 120.0) * 0.25;
                let salience_bonus = (f64::from(mention_count).ln_1p()) * 0.20;
                let score = (if is_exact { 1.0 } else { 0.80 * eq_conf })
                    + definitional_bonus
                    + assertion_bonus
                    + substance_bonus
                    + salience_bonus;

                let replace = by_passage
                    .get(&passage.id)
                    .is_none_or(|prev| score > prev.raw_score);
                if replace {
                    by_passage.insert(
                        passage.id.clone(),
                        ScoredCandidate {
                            passage,
                            matched_concept_id: cid.clone(),
                            matched_label: matched_label.clone(),
                            eq_reason: reason.clone(),
                            is_exact,
                            raw_score: score,
                        },
                    );
                }
            }
        }

        // Rank with source diversity: surface strongest hit per document before second hit from same book.
        let mut per_doc: BTreeMap<String, Vec<ScoredCandidate>> = BTreeMap::new();
        for cand in by_passage.into_values() {
            per_doc
                .entry(cand.passage.document_id.clone())
                .or_default()
                .push(cand);
        }
        for list in per_doc.values_mut() {
            list.sort_by(|a, b| {
                b.raw_score
                    .total_cmp(&a.raw_score)
                    .then_with(|| a.passage.ordinal.cmp(&b.passage.ordinal))
            });
        }
        let mut round_robin: Vec<(usize, ScoredCandidate)> = Vec::new();
        for list in per_doc.into_values() {
            for (rank_in_doc, cand) in list.into_iter().enumerate() {
                round_robin.push((rank_in_doc, cand));
            }
        }
        round_robin.sort_by(|a, b| {
            a.0.cmp(&b.0)
                .then_with(|| b.1.raw_score.total_cmp(&a.1.raw_score))
                .then_with(|| a.1.passage.document_title.cmp(&b.1.passage.document_title))
                .then_with(|| a.1.passage.ordinal.cmp(&b.1.passage.ordinal))
        });

        Ok(round_robin
            .into_iter()
            .take(cap)
            .map(|(_, cand)| {
                let (rel_type, explanation, epistemic_status, ver_status) = if cand.is_exact {
                    (
                        "SAME_CONCEPT",
                        format!("This source contains an observed mention of ‘{label}’."),
                        "observed-concept-mention",
                        "observed-text-mention",
                    )
                } else {
                    (
                        "EQUIVALENT_CONCEPT",
                        format!(
                            "Mentions ‘{}’ (linked to ‘{label}’: {}).",
                            cand.matched_label, cand.eq_reason
                        ),
                        "equivalent-concept-mention",
                        "terminology-linked-mention",
                    )
                };
                Reference {
                    passage: cand.passage,
                    concept_id: cand.matched_concept_id,
                    relationship_type: rel_type.into(),
                    explanation,
                    verification_status: ver_status.into(),
                    context: Vec::new(),
                    score: cand.raw_score,
                    evidence: Vec::new(),
                    feedback: None,
                    discovery_channel: "SAME_CONCEPT".into(),
                    epistemic_status: epistemic_status.into(),
                    conflict_kind: None,
                    modality_note: (!cand.is_exact).then_some(cand.eq_reason),
                    score_breakdown: Some(ScoreBreakdown {
                        lexical: 0.0,
                        concept: cand.raw_score,
                        relation: 0.0,
                        vector: 0.0,
                        bibliographic: 0.0,
                    }),
                }
            })
            .collect())
    }

    pub fn graph(&self, concept_id: &str) -> Result<Vec<GraphEdge>, CoreError> {
        graph_sqlite::graph_edges_sqlite(&self.connection, concept_id)
    }

    pub fn graph_neighborhood(
        &self,
        concept_id: &str,
        depth: u32,
        relationship_types: &[String],
        provenance_filter: Option<&str>,
        limit: u32,
    ) -> Result<GraphSubgraph, CoreError> {
        graph_sqlite::graph_neighborhood_sqlite(
            &self.connection,
            true,
            concept_id,
            depth,
            relationship_types,
            provenance_filter,
            false,
            limit,
        )
    }

    pub fn graph_overview(
        &self,
        concept_id: &str,
        depth: u32,
        relationship_types: &[String],
        provenance_filter: Option<&str>,
        limit: u32,
    ) -> Result<GraphSubgraph, CoreError> {
        graph_sqlite::graph_neighborhood_sqlite(
            &self.connection,
            false,
            concept_id,
            depth,
            relationship_types,
            provenance_filter,
            false,
            limit,
        )
    }

    pub fn graph_overview_filtered(
        &self,
        concept_id: &str,
        depth: u32,
        relationship_types: &[String],
        provenance_filter: Option<&str>,
        exclude_co_occurrence: bool,
        limit: u32,
    ) -> Result<GraphSubgraph, CoreError> {
        graph_sqlite::graph_neighborhood_sqlite(
            &self.connection,
            false,
            concept_id,
            depth,
            relationship_types,
            provenance_filter,
            exclude_co_occurrence,
            limit,
        )
    }

    pub fn shortest_path(
        &self,
        source_concept_id: &str,
        target_concept_id: &str,
        relationship_types: &[String],
    ) -> Result<GraphPath, CoreError> {
        self.with_graph_projection(|projection| {
            projection.shortest_path(
                Some(&self.connection),
                source_concept_id,
                target_concept_id,
                relationship_types,
            )
        })
    }

    pub fn graph_path_overview_filtered(
        &self,
        source_concept_id: &str,
        target_concept_id: &str,
        relationship_types: &[String],
        exclude_co_occurrence: bool,
    ) -> Result<GraphPath, CoreError> {
        self.with_graph_projection(|projection| {
            projection.shortest_path_filtered(
                None,
                source_concept_id,
                target_concept_id,
                relationship_types,
                exclude_co_occurrence,
            )
        })
    }

    pub fn graph_path_overview(
        &self,
        source_concept_id: &str,
        target_concept_id: &str,
        relationship_types: &[String],
    ) -> Result<GraphPath, CoreError> {
        self.with_graph_projection(|projection| {
            projection.shortest_path(
                None,
                source_concept_id,
                target_concept_id,
                relationship_types,
            )
        })
    }

    pub fn graph_evidence(
        &self,
        relationship_id: &str,
        provenance: Option<&str>,
        cursor: Option<i64>,
        limit: u32,
    ) -> Result<GraphEvidencePage, CoreError> {
        graph_sqlite::graph_evidence_sqlite(
            &self.connection,
            relationship_id,
            provenance,
            cursor,
            limit,
        )
    }

    pub fn connected_components(&self, limit: u32) -> Result<Vec<ConnectedComponent>, CoreError> {
        self.with_graph_projection(|projection| Ok(projection.connected_components(limit)))
    }

    pub fn ranked_connections(
        &self,
        concept_id: Option<&str>,
        limit: u32,
    ) -> Result<Vec<RankedConcept>, CoreError> {
        if let Some(cid) = concept_id.map(str::trim).filter(|s| !s.is_empty()) {
            return graph_sqlite::ranked_neighbors_sqlite(&self.connection, cid, limit);
        }
        self.with_graph_projection(|projection| Ok(projection.ranked_connections(None, limit)))
    }

    pub fn relationship_assertions(
        &self,
        source_concept_id: &str,
        target_concept_id: &str,
        relationship_type: Option<&str>,
    ) -> Result<Vec<AssertionDetail>, CoreError> {
        graph_sqlite::relationship_assertions_sqlite(
            &self.connection,
            source_concept_id,
            target_concept_id,
            relationship_type,
        )
    }

    pub fn save_reader_assertion(
        &mut self,
        input: ReaderAssertionInput,
    ) -> Result<AssertionDetail, CoreError> {
        let canonical = |id: &str| -> Result<String, CoreError> {
            self.connection
                .query_row(
                    "SELECT c.canonical_name FROM concepts c WHERE c.id=?1 AND EXISTS (
                        SELECT 1 FROM concept_mentions m WHERE m.concept_id=c.id AND m.passage_id=?2
                     )",
                    params![id, input.passage_id],
                    |r| r.get(0),
                )
                .optional()?
                .ok_or_else(|| {
                    CoreError::Validation("Both concepts must occur in the cited passage".into())
                })
        };
        if input.interpretation.trim().is_empty() {
            return Err(CoreError::Validation(
                "Add a short explanation of the relationship".into(),
            ));
        }
        let source_concept_name = canonical(&input.source_concept_id)?;
        let target_concept_name = canonical(&input.target_concept_id)?;
        self.save_inferred_assertion(&InferredAssertionInput {
            source_concept_name,
            target_concept_name,
            relationship_type: input.relationship_type,
            passage_id: input.passage_id,
            excerpt_quote: input.excerpt_quote,
            claim_summary: input.interpretation,
            provenance: "reader".into(),
            verification_status: "reader-interpreted".into(),
            confidence: 0.5,
        })
    }

    pub fn remove_reader_assertion(&mut self, id: &str) -> Result<(), CoreError> {
        let tx = self.connection.transaction()?;
        tx.execute(
            "DELETE FROM assertions WHERE id=?1 AND provenance='reader'",
            [id],
        )?;
        tx.execute("DELETE FROM relationships WHERE NOT EXISTS(SELECT 1 FROM assertions WHERE assertions.relationship_id=relationships.id)", [])?;
        tx.commit()?;
        self.invalidate_caches();
        Ok(())
    }

    pub fn save_inferred_assertion(
        &mut self,
        input: &InferredAssertionInput,
    ) -> Result<AssertionDetail, CoreError> {
        let source_label = input.source_concept_name.trim();
        let target_label = input.target_concept_name.trim();
        let source_canonical = canonical_concept_name(source_label);
        let target_canonical = canonical_concept_name(target_label);
        if source_canonical.is_empty() || target_canonical.is_empty() {
            return Err(CoreError::Validation(
                "source_concept_name and target_concept_name must not be empty".into(),
            ));
        }
        if source_canonical == target_canonical {
            return Err(CoreError::Validation(
                "source and target concepts must be distinct".into(),
            ));
        }
        let rel_type = RelationshipType::parse(&input.relationship_type)?;
        if !input.confidence.is_finite() || !(0.0..=1.0).contains(&input.confidence) {
            return Err(CoreError::Validation(
                "confidence must be finite and between 0.0 and 1.0".into(),
            ));
        }
        let provenance = input.provenance.trim();
        if provenance.is_empty() {
            return Err(CoreError::Validation("provenance must not be empty".into()));
        }
        let verification_status = input.verification_status.trim();
        if verification_status.is_empty() {
            return Err(CoreError::Validation(
                "verification_status must not be empty".into(),
            ));
        }
        let passage_id = input.passage_id.trim();
        if passage_id.is_empty() {
            return Err(CoreError::Validation("passage_id must not be empty".into()));
        }
        let quote_trimmed = input.excerpt_quote.trim();
        if quote_trimmed.is_empty() {
            return Err(CoreError::Validation(
                "excerpt_quote must not be empty".into(),
            ));
        }

        let passage_row: Option<(String, String)> = self
            .connection
            .query_row(
                "SELECT edition_id, text FROM passages WHERE id=?1",
                [passage_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()?;
        let Some((edition_id, passage_text)) = passage_row else {
            return Err(CoreError::Validation(format!(
                "passage '{passage_id}' does not exist"
            )));
        };

        let Some((resolved_quote, start_offset, end_offset)) =
            resolve_quote_span(&passage_text, quote_trimmed)
        else {
            return Err(CoreError::Validation(
                "excerpt_quote was not found in passage text".into(),
            ));
        };

        let claim_summary = input.claim_summary.trim();
        let processing_version_text = "1";

        let tx = self.connection.transaction()?;
        let source_id = ensure_concept(&tx, &source_canonical, source_label)?;
        let target_id = ensure_concept(&tx, &target_canonical, target_label)?;
        let relationship_id = ensure_relationship(&tx, &source_id, &target_id, rel_type.as_str())?;

        let assertion_hash = fnv1a_64(&[
            &relationship_id,
            &edition_id,
            passage_id,
            provenance,
            verification_status,
            claim_summary,
            &resolved_quote,
        ]);
        let assertion_id = format!("a:{assertion_hash:016x}");

        tx.execute(
            "INSERT INTO assertions(id,relationship_id,edition_id,verification_status,processing_version,provenance,claim_summary,confidence) \
             VALUES (?1,?2,?3,?4,?5,?6,?7,?8) \
             ON CONFLICT(id) DO UPDATE SET confidence=excluded.confidence",
            params![
                assertion_id,
                relationship_id,
                edition_id,
                verification_status,
                processing_version_text,
                provenance,
                claim_summary,
                input.confidence
            ],
        )?;
        tx.execute(
            "INSERT INTO evidence(assertion_id,passage_id,excerpt_quote,start_offset,end_offset) \
             VALUES (?1,?2,?3,?4,?5) \
             ON CONFLICT(assertion_id,passage_id) DO UPDATE SET \
             excerpt_quote=excluded.excerpt_quote,start_offset=excluded.start_offset,end_offset=excluded.end_offset",
            params![
                assertion_id,
                passage_id,
                resolved_quote,
                start_offset,
                end_offset
            ],
        )?;
        tx.commit()?;
        self.invalidate_caches();

        let mut ids = BTreeSet::new();
        ids.insert(assertion_id.clone());
        let evidence_map = graph::hydrate_evidence(&self.connection, &ids)?;

        Ok(AssertionDetail {
            id: assertion_id.clone(),
            relationship_id,
            source_concept_id: source_id,
            target_concept_id: target_id,
            relationship_type: rel_type.as_str().to_string(),
            edition_id,
            provenance: provenance.to_string(),
            verification_status: verification_status.to_string(),
            claim_summary: claim_summary.to_string(),
            confidence: input.confidence,
            processing_version: graph::parse_processing_version(processing_version_text),
            evidence: evidence_map.get(&assertion_id).cloned().unwrap_or_default(),
        })
    }

    fn concept(&self, id: &str) -> Result<Concept, CoreError> {
        Ok(self.connection.query_row(
            "SELECT id,label,mention_count FROM concepts WHERE id=?1",
            [id],
            concept_row,
        )?)
    }

    pub fn annotations(&self, id: &str) -> Result<Vec<Annotation>, CoreError> {
        let mut statement=self.connection.prepare("SELECT id,document_id,passage_id,page_index,kind,quote,note,color,created_at FROM annotations WHERE document_id=?1 ORDER BY created_at DESC,id")?;
        let items = statement
            .query_map([id], annotation_row)?
            .collect::<Result<_, _>>()?;
        Ok(items)
    }

    pub fn all_annotations(&self) -> Result<Vec<LibraryAnnotation>, CoreError> {
        let mut statement = self.connection.prepare(
            "SELECT a.id,a.document_id,a.passage_id,a.page_index,a.kind,a.quote,a.note,a.color,a.created_at, \
             d.title,m.author,d.media_type \
             FROM annotations a JOIN documents d ON d.id=a.document_id \
             LEFT JOIN document_metadata m ON m.document_id=d.id \
             ORDER BY a.created_at DESC,a.id",
        )?;
        let items = statement
            .query_map([], |r| {
                Ok(LibraryAnnotation {
                    annotation: annotation_row(r)?,
                    document_title: r.get(9)?,
                    author: r.get(10)?,
                    media_type: r.get(11)?,
                })
            })?
            .collect::<Result<_, _>>()?;
        Ok(items)
    }

    pub fn save_annotation(&self, annotation: &Annotation) -> Result<(), CoreError> {
        if annotation.id.is_empty()
            || !matches!(annotation.kind.as_str(), "highlight" | "note" | "bookmark")
        {
            return Err(CoreError::InvalidDocument(
                "annotation identity/kind is invalid",
            ));
        }
        self.document(&annotation.document_id)?;
        if let Some(passage) = &annotation.passage_id {
            let matches:bool=self.connection.query_row("SELECT EXISTS(SELECT 1 FROM passages p JOIN document_editions e ON e.id=p.edition_id WHERE p.id=?1 AND e.document_id=?2)",params![passage,annotation.document_id],|r|r.get(0))?;
            if !matches {
                return Err(CoreError::InvalidDocument(
                    "annotation passage belongs to another document",
                ));
            }
        }
        self.connection.execute("INSERT INTO annotations(id,document_id,passage_id,page_index,kind,quote,note,color) VALUES (?1,?2,?3,?4,?5,?6,?7,?8) ON CONFLICT(id) DO UPDATE SET passage_id=excluded.passage_id,page_index=excluded.page_index,kind=excluded.kind,quote=excluded.quote,note=excluded.note,color=excluded.color WHERE annotations.document_id=excluded.document_id",params![annotation.id,annotation.document_id,annotation.passage_id,annotation.page_index,annotation.kind,annotation.quote,annotation.note,annotation.color])?;
        Ok(())
    }

    pub fn delete_annotation(&self, id: &str) -> Result<(), CoreError> {
        self.connection
            .execute("DELETE FROM annotations WHERE id=?1", [id])?;
        Ok(())
    }

    pub fn remove_document(&mut self, id: &str) -> Result<(), CoreError> {
        self.invalidate_caches();
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        tx.execute("DELETE FROM passages WHERE edition_id IN (SELECT id FROM document_editions WHERE document_id=?1)",[id])?;
        if tx.execute("DELETE FROM documents WHERE id=?1", [id])? == 0 {
            return Err(CoreError::InvalidDocument("document does not exist"));
        }
        prune_graph(&tx)?;
        tx.commit()?;
        Ok(())
    }

    fn active_relation_vocab(&self) -> Vec<String> {
        let hints_raw: Option<String> = self
            .connection
            .query_row(
                "SELECT hints_json FROM domain_profiles WHERE is_active = 1 LIMIT 1",
                [],
                |r| r.get(0),
            )
            .optional()
            .ok()
            .flatten();
        if let Some(raw) = hints_raw {
            if let Ok(hints) = serde_json::from_str::<DomainHints>(&raw) {
                return hints.relationship_vocab;
            }
        }
        Vec::new()
    }

    pub fn domain_profiles(&self) -> Result<Vec<DomainProfile>, CoreError> {
        let mut stmt = self.connection.prepare(
            "SELECT id, name, description, default_categories_json, hints_json, is_active, is_builtin \
             FROM domain_profiles ORDER BY is_builtin DESC, name COLLATE NOCASE",
        )?;
        let rows = stmt.query_map([], |r| {
            let cats_raw: String = r.get(3)?;
            let hints_raw: String = r.get(4)?;
            let default_categories: Vec<DomainCategoryTemplate> =
                serde_json::from_str(&cats_raw).unwrap_or_default();
            let hints: DomainHints = serde_json::from_str(&hints_raw).unwrap_or(DomainHints {
                relationship_vocab: Vec::new(),
                search_lens_default: None,
            });
            Ok(DomainProfile {
                id: r.get(0)?,
                name: r.get(1)?,
                description: r.get(2)?,
                default_categories,
                hints,
                is_active: r.get::<_, i32>(5)? != 0,
                is_builtin: r.get::<_, i32>(6)? != 0,
            })
        })?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn apply_domain_profile(&mut self, profile_id: &str) -> Result<(), CoreError> {
        let profile = self
            .domain_profiles()?
            .into_iter()
            .find(|p| p.id == profile_id)
            .ok_or_else(|| CoreError::Validation(format!("unknown domain profile {profile_id}")))?;
        let tx = self.connection.transaction()?;
        tx.execute("UPDATE domain_profiles SET is_active = 0", [])?;
        tx.execute(
            "UPDATE domain_profiles SET is_active = 1 WHERE id = ?1",
            [profile_id],
        )?;
        // Seed categories from the profile's data-driven template if they don't exist yet
        for cat in &profile.default_categories {
            let kw_json = serde_json::to_string(&cat.keywords).unwrap_or_else(|_| "[]".into());
            let cat_id = format!(
                "cat:{}:{}",
                profile.id,
                cat.name.to_lowercase().replace(' ', "-")
            );
            tx.execute(
                "INSERT INTO categories(id, name, keywords_json) VALUES (?1, ?2, ?3) \
                 ON CONFLICT(name) DO UPDATE SET keywords_json = CASE WHEN categories.keywords_json = '[]' THEN excluded.keywords_json ELSE categories.keywords_json END",
                params![cat_id, cat.name, kw_json],
            )?;
        }
        // Ensure a corresponding domain scope exists
        let scope_id = format!("scope:domain:{}", profile.id);
        tx.execute(
            "INSERT OR IGNORE INTO knowledge_scopes(id, domain_id, name, scope_type, parent_id) VALUES (?1, ?2, ?3, 'domain', 'scope:workspace')",
            params![scope_id, profile.id, profile.name],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn create_domain_profile(
        &mut self,
        id: &str,
        name: &str,
        description: &str,
        categories: &[DomainCategoryTemplate],
        hints: &DomainHints,
    ) -> Result<DomainProfile, CoreError> {
        if id.trim().is_empty() || name.trim().is_empty() {
            return Err(CoreError::Validation(
                "domain profile id and name must be non-empty".into(),
            ));
        }
        let cats_json = serde_json::to_string(categories).unwrap_or_else(|_| "[]".into());
        let hints_json = serde_json::to_string(hints).unwrap_or_else(|_| "{}".into());
        self.connection.execute(
            "INSERT INTO domain_profiles(id, name, description, default_categories_json, hints_json, is_active, is_builtin) \
             VALUES (?1, ?2, ?3, ?4, ?5, 0, 0) \
             ON CONFLICT(id) DO UPDATE SET name=excluded.name, description=excluded.description, default_categories_json=excluded.default_categories_json, hints_json=excluded.hints_json",
            params![id.trim(), name.trim(), description.trim(), cats_json, hints_json],
        )?;
        self.domain_profiles()?
            .into_iter()
            .find(|p| p.id == id.trim())
            .ok_or_else(|| CoreError::Validation("failed to read created domain profile".into()))
    }

    pub fn knowledge_scopes(&self) -> Result<Vec<KnowledgeScope>, CoreError> {
        let mut stmt = self.connection.prepare(
            "SELECT id, domain_id, name, scope_type, parent_id FROM knowledge_scopes ORDER BY scope_type DESC, name COLLATE NOCASE",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(KnowledgeScope {
                id: r.get(0)?,
                domain_id: r.get(1)?,
                name: r.get(2)?,
                scope_type: r.get(3)?,
                parent_id: r.get(4)?,
            })
        })?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn classify_document(
        &mut self,
        document_id: &str,
    ) -> Result<ClassificationResult, CoreError> {
        let doc = self.document(document_id)?;
        let tx = self
            .connection
            .transaction_with_behavior(TransactionBehavior::Immediate)?;
        let result =
            auto_classification::apply(&tx, document_id, &doc.title, doc.indexed_passages)?;
        tx.commit()?;
        Ok(result)
    }

    pub fn search_with_lens(
        &self,
        query: &str,
        lens: SearchLens,
        _scope_id: Option<&str>,
        limit: u32,
    ) -> Result<MultiLensSearchResult, CoreError> {
        let bounded_limit = limit.clamp(1, 32);
        let occurrences = self.search_evidence(query, bounded_limit)?;
        let concept_matches = self.concepts(query, bounded_limit)?;
        let mut semantic_assertions = Vec::new();

        if matches!(
            lens,
            SearchLens::ConceptualClarity | SearchLens::PassageMeaning
        ) {
            let terms = concept_extraction::searchable_terms(query);
            let mut seen_ids = BTreeSet::new();
            for c in concept_matches.iter().take(6) {
                let mut stmt = self.connection.prepare(
                    "SELECT a.id, COALESCE(a.subject_concept_id, r.source_concept_id), \
                     cs.label, COALESCE(a.predicate, r.relationship_type), \
                     COALESCE(a.object_concept_id, r.target_concept_id), co.label, \
                     a.modality, a.negated, a.condition_text, a.review_status, a.provenance, a.confidence, \
                     a.claim_summary, d.id, d.title, p.id, p.page_number, ev.excerpt_quote \
                     FROM assertions a \
                     JOIN relationships r ON r.id = a.relationship_id \
                     JOIN concepts cs ON cs.id = COALESCE(a.subject_concept_id, r.source_concept_id) \
                     JOIN concepts co ON co.id = COALESCE(a.object_concept_id, r.target_concept_id) \
                     JOIN evidence ev ON ev.assertion_id = a.id \
                     JOIN passages p ON p.id = ev.passage_id \
                     JOIN document_editions e ON e.id = p.edition_id \
                     JOIN documents d ON d.id = e.document_id \
                     WHERE (cs.id = ?1 OR co.id = ?1) AND a.review_status != 'rejected' \
                     ORDER BY CASE WHEN COALESCE(a.predicate, r.relationship_type) != 'CO_OCCURS_WITH' THEN 0 ELSE 1 END, \
                     a.confidence DESC LIMIT ?2",
                )?;
                let rows = stmt.query_map(params![c.id, bounded_limit], |r| {
                    Ok(SemanticAssertionItem {
                        id: r.get(0)?,
                        subject_id: r.get(1)?,
                        subject_label: r.get(2)?,
                        predicate: r.get(3)?,
                        object_id: r.get(4)?,
                        object_label: r.get(5)?,
                        modality: r.get(6)?,
                        negated: r.get::<_, i32>(7)? != 0,
                        condition_text: r.get(8)?,
                        review_status: r.get(9)?,
                        provenance: r.get(10)?,
                        confidence: r.get(11)?,
                        claim_summary: r.get(12)?,
                        document_id: r.get(13)?,
                        document_title: r.get(14)?,
                        passage_id: r.get(15)?,
                        page_number: r.get(16)?,
                        excerpt_quote: r.get(17)?,
                    })
                })?;
                for row in rows {
                    let item = row?;
                    if seen_ids.insert(item.id.clone()) {
                        semantic_assertions.push(item);
                    }
                }
            }
            // Fallback: if no direct concept match, search semantic claims by query terms
            if semantic_assertions.is_empty() && !terms.is_empty() {
                let pattern = format!("%{}%", terms[0]);
                let mut stmt = self.connection.prepare(
                    "SELECT a.id, COALESCE(a.subject_concept_id, r.source_concept_id), \
                     cs.label, COALESCE(a.predicate, r.relationship_type), \
                     COALESCE(a.object_concept_id, r.target_concept_id), co.label, \
                     a.modality, a.negated, a.condition_text, a.review_status, a.provenance, a.confidence, \
                     a.claim_summary, d.id, d.title, p.id, p.page_number, ev.excerpt_quote \
                     FROM assertions a \
                     JOIN relationships r ON r.id = a.relationship_id \
                     JOIN concepts cs ON cs.id = COALESCE(a.subject_concept_id, r.source_concept_id) \
                     JOIN concepts co ON co.id = COALESCE(a.object_concept_id, r.target_concept_id) \
                     JOIN evidence ev ON ev.assertion_id = a.id \
                     JOIN passages p ON p.id = ev.passage_id \
                     JOIN document_editions e ON e.id = p.edition_id \
                     JOIN documents d ON d.id = e.document_id \
                     WHERE lower(a.claim_summary) LIKE ?1 AND a.review_status != 'rejected' \
                     LIMIT ?2",
                )?;
                let rows = stmt.query_map(params![pattern, bounded_limit], |r| {
                    Ok(SemanticAssertionItem {
                        id: r.get(0)?,
                        subject_id: r.get(1)?,
                        subject_label: r.get(2)?,
                        predicate: r.get(3)?,
                        object_id: r.get(4)?,
                        object_label: r.get(5)?,
                        modality: r.get(6)?,
                        negated: r.get::<_, i32>(7)? != 0,
                        condition_text: r.get(8)?,
                        review_status: r.get(9)?,
                        provenance: r.get(10)?,
                        confidence: r.get(11)?,
                        claim_summary: r.get(12)?,
                        document_id: r.get(13)?,
                        document_title: r.get(14)?,
                        passage_id: r.get(15)?,
                        page_number: r.get(16)?,
                        excerpt_quote: r.get(17)?,
                    })
                })?;
                for row in rows {
                    let item = row?;
                    if seen_ids.insert(item.id.clone()) {
                        semantic_assertions.push(item);
                    }
                }
            }
        }

        Ok(MultiLensSearchResult {
            lens,
            query: query.to_string(),
            occurrences,
            concept_matches,
            semantic_assertions,
        })
    }

    pub fn pending_review_assertions(
        &self,
        limit: u32,
    ) -> Result<Vec<SemanticAssertionItem>, CoreError> {
        let mut stmt = self.connection.prepare(
            "SELECT a.id, COALESCE(a.subject_concept_id, r.source_concept_id), \
             cs.label, COALESCE(a.predicate, r.relationship_type), \
             COALESCE(a.object_concept_id, r.target_concept_id), co.label, \
             a.modality, a.negated, a.condition_text, a.review_status, a.provenance, a.confidence, \
             a.claim_summary, d.id, d.title, p.id, p.page_number, ev.excerpt_quote \
             FROM assertions a \
             JOIN relationships r ON r.id = a.relationship_id \
             JOIN concepts cs ON cs.id = COALESCE(a.subject_concept_id, r.source_concept_id) \
             JOIN concepts co ON co.id = COALESCE(a.object_concept_id, r.target_concept_id) \
             JOIN evidence ev ON ev.assertion_id = a.id \
             JOIN passages p ON p.id = ev.passage_id \
             JOIN document_editions e ON e.id = p.edition_id \
             JOIN documents d ON d.id = e.document_id \
             WHERE a.review_status = 'ai-proposed' \
             ORDER BY a.confidence DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map([limit.clamp(1, 100)], |r| {
            Ok(SemanticAssertionItem {
                id: r.get(0)?,
                subject_id: r.get(1)?,
                subject_label: r.get(2)?,
                predicate: r.get(3)?,
                object_id: r.get(4)?,
                object_label: r.get(5)?,
                modality: r.get(6)?,
                negated: r.get::<_, i32>(7)? != 0,
                condition_text: r.get(8)?,
                review_status: r.get(9)?,
                provenance: r.get(10)?,
                confidence: r.get(11)?,
                claim_summary: r.get(12)?,
                document_id: r.get(13)?,
                document_title: r.get(14)?,
                passage_id: r.get(15)?,
                page_number: r.get(16)?,
                excerpt_quote: r.get(17)?,
            })
        })?;
        Ok(rows.collect::<Result<Vec<_>, _>>()?)
    }

    pub fn review_assertion(
        &mut self,
        assertion_id: &str,
        decision: &str,
        notes: &str,
    ) -> Result<(), CoreError> {
        let new_status = match decision {
            "confirmed" => "user-confirmed",
            "rejected" => "rejected",
            "edited" => "user-confirmed",
            _ => {
                return Err(CoreError::Validation(format!(
                    "invalid review decision: {decision}"
                )))
            }
        };
        let tx = self.connection.transaction()?;
        let updated = tx.execute(
            "UPDATE assertions SET review_status = ?2 WHERE id = ?1",
            params![assertion_id, new_status],
        )?;
        if updated == 0 {
            return Err(CoreError::Validation("assertion does not exist".into()));
        }
        let review_id = format!("rev:{assertion_id}:{}", new_status);
        tx.execute(
            "INSERT OR REPLACE INTO assertion_reviews(id, assertion_id, decision, notes) VALUES (?1, ?2, ?3, ?4)",
            params![review_id, assertion_id, decision, notes],
        )?;
        tx.commit()?;
        self.invalidate_caches();
        Ok(())
    }

    pub fn save_research_trail(
        &mut self,
        id: &str,
        title: &str,
        steps: &[ResearchTrailStep],
    ) -> Result<(), CoreError> {
        let trimmed_title = title.trim();
        if id.trim().is_empty() || trimmed_title.is_empty() || steps.is_empty() {
            return Err(CoreError::Validation(
                "Research trail requires id, title, and at least one step".into(),
            ));
        }
        let tx = self.connection.transaction()?;
        tx.execute(
            "INSERT INTO research_trails(id, title) VALUES (?1, ?2)
             ON CONFLICT(id) DO UPDATE SET title = excluded.title",
            params![id.trim(), trimmed_title],
        )?;
        tx.execute(
            "DELETE FROM research_trail_steps WHERE trail_id = ?1",
            [id.trim()],
        )?;
        for (idx, step) in steps.iter().enumerate() {
            tx.execute(
                "INSERT INTO research_trail_steps(trail_id, step_order, step_kind, entity_id, note)
                 VALUES (?1, ?2, ?3, ?4, ?5)",
                params![
                    id.trim(),
                    idx as u32,
                    step.step_kind.trim(),
                    step.entity_id.trim(),
                    step.note.trim()
                ],
            )?;
        }
        tx.commit()?;
        Ok(())
    }

    pub fn research_trails(&self) -> Result<Vec<ResearchTrail>, CoreError> {
        let mut t_stmt = self.connection.prepare(
            "SELECT id, title, created_at FROM research_trails ORDER BY created_at DESC, id",
        )?;
        let trail_rows = t_stmt
            .query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                ))
            })?
            .collect::<Result<Vec<_>, _>>()?;

        let mut step_stmt = self.connection.prepare(
            "SELECT step_order, step_kind, entity_id, note FROM research_trail_steps
             WHERE trail_id = ?1 ORDER BY step_order ASC",
        )?;
        let mut out = Vec::with_capacity(trail_rows.len());
        for (id, title, created_at) in trail_rows {
            let raw_steps = step_stmt
                .query_map([&id], |r| {
                    Ok((
                        r.get::<_, u32>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, String>(3)?,
                    ))
                })?
                .collect::<Result<Vec<_>, _>>()?;
            let mut steps = Vec::with_capacity(raw_steps.len());
            for (step_order, step_kind, entity_id, note) in raw_steps {
                let (step_title, subtitle) = match step_kind.as_str() {
                    "concept" => self
                        .concept(&entity_id)
                        .map(|c| (c.label, format!("{} mentions", c.mention_count)))
                        .unwrap_or_else(|_| (entity_id.clone(), "Concept".into())),
                    "passage" => {
                        let sql =
                            format!("SELECT {PASSAGE_COLUMNS} FROM {PASSAGE_JOIN} WHERE p.id=?1");
                        self.connection
                            .query_row(&sql, [&entity_id], passage_row)
                            .optional()?
                            .map(|p| {
                                let loc = p
                                    .page_number
                                    .map(|pg| format!("Page {pg}"))
                                    .unwrap_or_else(|| format!("Passage {}", p.ordinal + 1));
                                (p.document_title, loc)
                            })
                            .unwrap_or_else(|| (entity_id.clone(), "Passage".into()))
                    }
                    _ => (entity_id.clone(), step_kind.clone()),
                };
                steps.push(ResearchTrailStep {
                    step_order,
                    step_kind,
                    entity_id,
                    title: step_title,
                    subtitle,
                    note,
                });
            }
            out.push(ResearchTrail {
                id,
                title,
                created_at,
                steps,
            });
        }
        Ok(out)
    }

    pub fn delete_research_trail(&mut self, id: &str) -> Result<(), CoreError> {
        self.connection
            .execute("DELETE FROM research_trails WHERE id = ?1", [id])?;
        Ok(())
    }
}

/// Detect whether a passage defines or explains `concept_label` using POS tags (copula verb + concept near start).
fn is_definitional_passage(text: &str, concept_label: &str) -> bool {
    let lower_label = concept_label.to_lowercase();
    if lower_label.is_empty() {
        return false;
    }
    let mut prefix_end = (120 + lower_label.len() * 2 + 16).min(text.len());
    while prefix_end < text.len() && !text.is_char_boundary(prefix_end) {
        prefix_end += 1;
    }
    let lower_prefix = text[..prefix_end].to_lowercase();
    let Some(pos) = lower_prefix.find(&lower_label) else {
        return false;
    };
    if pos > 120 {
        return false;
    }
    let mut after_idx = (pos + lower_label.len()).min(text.len());
    while after_idx < text.len() && !text.is_char_boundary(after_idx) {
        after_idx += 1;
    }
    let after = &text[after_idx..];
    let first_sentence = after.split(['.', '\n']).next().unwrap_or(after).trim();
    if first_sentence.is_empty() {
        return false;
    }
    let tagged = concept_extraction::pos_tagger().tag_sentence(first_sentence);
    tagged
        .iter()
        .take(4)
        .any(|t| t.lemma.as_deref() == Some("be") || t.pos.as_deref() == Some("VBZ"))
}

fn document_row(r: &Row<'_>) -> rusqlite::Result<Document> {
    Ok(Document {
        id: r.get(0)?,
        title: r.get(1)?,
        local_path: r.get(2)?,
        media_type: r.get(3)?,
        page_index: r.get(4)?,
        scroll_offset: r.get(5)?,
        ingestion_state: r.get(6)?,
        indexed_passages: r.get(7)?,
        error: r.get(8)?,
        category_id: r.get(9)?,
        last_read_at: r.get(10)?,
        suggested_category_id: r.get(11)?,
        classification_confidence: r.get(12)?,
        source_provider: r.get(13)?,
        source_locator: r.get(14)?,
        remote_etag: r.get(15)?,
        content_hash: r.get(16)?,
        file_size_bytes: r.get::<_, i64>(17)?.max(0) as u64,
        cached_locally: r.get::<_, i32>(18)? != 0,
        last_accessed_at: r.get(19)?,
        reading_status: r.get(20)?,
        total_pages: r.get::<_, i64>(21)?.max(0) as u32,
        rating: r.get(22)?,
        author: r.get(23)?,
        series_name: r.get(24)?,
        series_index: r.get(25)?,
        description: r.get(26)?,
        progress_fraction: r.get(27)?,
        finished_at: r.get(28)?,
    })
}
fn concept_row(r: &Row<'_>) -> rusqlite::Result<Concept> {
    Ok(Concept {
        id: r.get(0)?,
        label: r.get(1)?,
        mention_count: r.get(2)?,
    })
}
fn search_expression(query: &str) -> String {
    concept_extraction::searchable_terms(query)
        .iter()
        .map(|term| format!("\"{}\"", term.replace('"', "\"\"")))
        .collect::<Vec<_>>()
        .join(" OR ")
}

fn passage_row(r: &Row<'_>) -> rusqlite::Result<Passage> {
    passage_row_at(r, 0)
}
fn passage_row_at(r: &Row<'_>, i: usize) -> rusqlite::Result<Passage> {
    Ok(Passage {
        id: r.get(i)?,
        document_id: r.get(i + 1)?,
        document_title: r.get(i + 2)?,
        edition_id: r.get(i + 3)?,
        section: r.get(i + 4)?,
        page_number: r.get(i + 5)?,
        ordinal: r.get(i + 6)?,
        text: r.get(i + 7)?,
        start_offset: r.get(i + 8)?,
        end_offset: r.get(i + 9)?,
        extraction_method: r.get(i + 10)?,
        processing_version: r.get(i + 11)?,
    })
}
fn annotation_row(r: &Row<'_>) -> rusqlite::Result<Annotation> {
    Ok(Annotation {
        id: r.get(0)?,
        document_id: r.get(1)?,
        passage_id: r.get(2)?,
        page_index: r.get(3)?,
        kind: r.get(4)?,
        quote: r.get(5)?,
        note: r.get(6)?,
        color: r.get(7)?,
        created_at: r.get(8)?,
    })
}

fn execute_cached<P: rusqlite::Params>(
    tx: &Transaction<'_>,
    sql: &str,
    params: P,
) -> Result<usize, rusqlite::Error> {
    tx.prepare_cached(sql)?.execute(params)
}

fn index_concepts_fast(
    tx: &Transaction<'_>,
    document_id: &str,
    passage: &str,
    edition: &str,
    text: &str,
    predicates: &[clause_extraction::CanonicalPredicate],
    has_terminology_entries: bool,
) -> Result<(), CoreError> {
    // Short PDF headings and running headers do not provide paragraph context on their own.
    if text.split_whitespace().count() < 4 {
        return Ok(());
    }
    let (phrases, tagged_sentences) = concept_extraction::keyphrases_with_pos(text);
    for phrase in &phrases {
        let id = format!("c:{}", phrase.canonical);
        let inserted = {
            let mut stmt = tx.prepare_cached(
                "INSERT OR IGNORE INTO concepts(id,canonical_name,label) VALUES (?1,?2,?3)",
            )?;
            stmt.execute(params![id, phrase.canonical, phrase.label])?
        };
        for alias in &phrase.aliases {
            execute_cached(
                tx,
                "INSERT OR IGNORE INTO concept_aliases(concept_id,alias) VALUES (?1,?2)",
                params![id, alias],
            )?;
        }
        for (start, end) in &phrase.mentions {
            execute_cached(tx, "INSERT OR IGNORE INTO concept_mentions(concept_id,passage_id,start_offset,end_offset) VALUES (?1,?2,?3,?4)",params![id,passage,start,end])?;
        }
        terminology::resolve_concept_in_tx_fast(
            tx,
            &id,
            &phrase.canonical,
            &phrase.aliases,
            document_id,
            text,
            has_terminology_entries,
            inserted > 0,
        )?;
    }
    index_typed_assertions_cached(
        tx,
        passage,
        edition,
        text,
        &phrases,
        predicates,
        &tagged_sentences,
        false,
    )?;
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn index_typed_assertions_cached(
    tx: &Transaction<'_>,
    passage: &str,
    edition: &str,
    text: &str,
    phrases: &[concept_extraction::Keyphrase],
    predicates: &[clause_extraction::CanonicalPredicate],
    tagged_sentences: &[concept_extraction::SentencePosTokens],
    reindexing: bool,
) -> Result<(), CoreError> {
    for cand in concept_extraction::extract_semantic_candidates_cached(
        text,
        phrases,
        predicates,
        tagged_sentences,
    ) {
        let start = cand.quote_start;
        let end = cand.quote_end;
        if text.get(start as usize..end as usize) != Some(cand.sentence_quote.as_str()) {
            continue;
        }
        let subj_id = format!("c:{}", cand.subject_canonical);
        let obj_id = format!("c:{}", cand.object_canonical);
        // Libraries indexed before v7 may not contain the current extractor's endpoint phrases.
        for phrase in phrases.iter().filter(|phrase| {
            phrase.canonical == cand.subject_canonical || phrase.canonical == cand.object_canonical
        }) {
            let id = format!("c:{}", phrase.canonical);
            execute_cached(
                tx,
                "INSERT OR IGNORE INTO concepts(id,canonical_name,label) VALUES (?1,?2,?3)",
                params![id, phrase.canonical, phrase.label],
            )?;
            for (start, end) in &phrase.mentions {
                execute_cached(tx, "INSERT OR IGNORE INTO concept_mentions(concept_id,passage_id,start_offset,end_offset) VALUES (?1,?2,?3,?4)",params![id,passage,start,end])?;
            }
        }
        let rel_id = ensure_relationship(tx, &subj_id, &obj_id, &cand.predicate)?;
        let negated = i32::from(cand.negated);
        let hash = fnv1a_64(&[
            passage,
            &rel_id,
            &start.to_string(),
            &end.to_string(),
            &cand.clause_start.to_string(),
            &negated.to_string(),
            &cand.modality,
            &cand.condition_text,
        ]);
        let assertion_id = format!("a:ling:{hash:016x}");
        if reindexing {
            // Keep a reviewed or saved legacy occurrence under its original ID.
            let already_preserved: bool = tx
                .prepare_cached(
                    "SELECT EXISTS(
                    SELECT 1 FROM evidence ev JOIN assertions a ON a.id=ev.assertion_id
                    WHERE ev.passage_id=?1 AND a.relationship_id=?2
                      AND ev.start_offset=?3 AND ev.end_offset=?4 AND ev.excerpt_quote=?5
                      AND a.provenance='deterministic-linguistic' AND a.negated=?6
                      AND a.modality=?7 AND a.condition_text=?8
                )",
                )?
                .query_row(
                    params![
                        passage,
                        rel_id,
                        start,
                        end,
                        cand.sentence_quote,
                        negated,
                        cand.modality,
                        cand.condition_text
                    ],
                    |row| row.get(0),
                )?;
            if already_preserved {
                continue;
            }
        }
        let claim_summary = if cand.negated {
            format!(
                "{} does NOT {} {} ({}).",
                cand.subject_canonical,
                cand.predicate.to_lowercase(),
                cand.object_canonical,
                cand.modality
            )
        } else {
            format!(
                "{} {} {} ({}).",
                cand.subject_canonical,
                cand.predicate.to_lowercase(),
                cand.object_canonical,
                cand.modality
            )
        };
        execute_cached(
            tx,
            "INSERT OR IGNORE INTO assertions(id,relationship_id,edition_id,verification_status,\
             processing_version,provenance,claim_summary,confidence,subject_concept_id,predicate,\
             object_concept_id,modality,negated,condition_text,review_status) \
             VALUES (?1,?2,?3,'observed-semantic',?4,'deterministic-linguistic',?5,0.85,?6,?7,?8,?9,?10,?11,'observed')",
            params![
                assertion_id,
                rel_id,
                edition,
                ASSERTION_PROCESSING_VERSION,
                claim_summary,
                subj_id,
                cand.predicate,
                obj_id,
                cand.modality,
                negated,
                cand.condition_text,
            ],
        )?;
        execute_cached(
            tx,
            "INSERT OR IGNORE INTO evidence(assertion_id,passage_id,excerpt_quote,start_offset,end_offset) \
             VALUES (?1,?2,?3,?4,?5)",
            params![assertion_id, passage, cand.sentence_quote, start, end],
        )?;
    }
    Ok(())
}

fn prune_graph(tx: &Transaction<'_>) -> Result<(), CoreError> {
    tx.execute("DELETE FROM assertions WHERE NOT EXISTS(SELECT 1 FROM evidence WHERE evidence.assertion_id=assertions.id)",[])?;
    tx.execute("DELETE FROM relationships WHERE NOT EXISTS(SELECT 1 FROM assertions WHERE assertions.relationship_id=relationships.id)",[])?;
    tx.execute("DELETE FROM concepts WHERE NOT EXISTS(SELECT 1 FROM concept_mentions WHERE concept_mentions.concept_id=concepts.id) AND NOT EXISTS(SELECT 1 FROM relationships WHERE relationships.source_concept_id=concepts.id OR relationships.target_concept_id=concepts.id)",[])?;
    Ok(())
}

fn canonical_concept_name(raw: &str) -> String {
    raw.split_whitespace()
        .map(str::to_lowercase)
        .collect::<Vec<_>>()
        .join(" ")
}

fn ensure_concept(tx: &Transaction<'_>, canonical: &str, label: &str) -> Result<String, CoreError> {
    let existing: Option<String> = tx
        .query_row(
            "SELECT id FROM concepts WHERE canonical_name=?1",
            [canonical],
            |r| r.get(0),
        )
        .optional()?;
    let id = match existing {
        Some(id) => id,
        None => {
            let id = format!("c:{canonical}");
            tx.execute(
                "INSERT OR IGNORE INTO concepts(id,canonical_name,label) VALUES (?1,?2,?3)",
                params![id, canonical, label],
            )?;
            id
        }
    };
    tx.execute(
        "INSERT OR IGNORE INTO concept_aliases(concept_id,alias) VALUES (?1,?2)",
        params![id, label],
    )?;
    Ok(id)
}

fn ensure_relationship(
    tx: &Transaction<'_>,
    source_id: &str,
    target_id: &str,
    rel_type: &str,
) -> Result<String, CoreError> {
    let existing: Option<String> = tx
        .query_row(
            "SELECT id FROM relationships WHERE source_concept_id=?1 AND target_concept_id=?2 AND relationship_type=?3",
            params![source_id, target_id, rel_type],
            |r| r.get(0),
        )
        .optional()?;
    if let Some(id) = existing {
        return Ok(id);
    }
    let id = format!("r:{source_id}|{target_id}|{rel_type}");
    tx.execute(
        "INSERT INTO relationships(id,source_concept_id,target_concept_id,relationship_type) VALUES (?1,?2,?3,?4)",
        params![id, source_id, target_id, rel_type],
    )?;
    Ok(id)
}

fn fnv1a_64(parts: &[&str]) -> u64 {
    let mut hash: u64 = 0xcbf29ce484222325;
    for (idx, part) in parts.iter().enumerate() {
        if idx > 0 {
            hash ^= 0xff;
            hash = hash.wrapping_mul(0x100000001b3);
        }
        for &byte in part.as_bytes() {
            hash ^= u64::from(byte);
            hash = hash.wrapping_mul(0x100000001b3);
        }
    }
    hash
}

fn resolve_quote_span(passage_text: &str, quote_trimmed: &str) -> Option<(String, u32, u32)> {
    if let Some(start) = passage_text.find(quote_trimmed) {
        let end = start + quote_trimmed.len();
        return Some((
            passage_text[start..end].to_string(),
            start as u32,
            end as u32,
        ));
    }
    let quote_tokens: Vec<&str> = quote_trimmed.split_whitespace().collect();
    if quote_tokens.is_empty() {
        return None;
    }
    let mut passage_tokens: Vec<(usize, usize, &str)> = Vec::new();
    let mut in_token = false;
    let mut token_start = 0;
    for (idx, ch) in passage_text.char_indices() {
        if ch.is_whitespace() {
            if in_token {
                passage_tokens.push((token_start, idx, &passage_text[token_start..idx]));
                in_token = false;
            }
        } else if !in_token {
            token_start = idx;
            in_token = true;
        }
    }
    if in_token {
        passage_tokens.push((
            token_start,
            passage_text.len(),
            &passage_text[token_start..],
        ));
    }
    for window in passage_tokens.windows(quote_tokens.len()) {
        if window
            .iter()
            .zip(quote_tokens.iter())
            .all(|((_, _, p_tok), q_tok)| p_tok == q_tok)
        {
            let start = window[0].0;
            let end = window[window.len() - 1].1;
            return Some((
                passage_text[start..end].to_string(),
                start as u32,
                end as u32,
            ));
        }
    }
    None
}

fn co_occurrence_excerpt<'a>(
    text: &'a str,
    source_mentions: &[(u32, u32)],
    target_mentions: &[(u32, u32)],
) -> (&'a str, u32, u32) {
    if text.len() <= 320 {
        return (text, 0, text.len() as u32);
    }
    let mut best: Option<(usize, usize, usize)> = None;
    for &(s_start, s_end) in source_mentions {
        for &(t_start, t_end) in target_mentions {
            let start = (s_start.min(t_start)) as usize;
            let end = (s_end.max(t_end)) as usize;
            let span = end.saturating_sub(start);
            if best.is_none_or(|(_, _, best_span)| span < best_span) {
                best = Some((start, end, span));
            }
        }
    }
    let (start, end) = match best {
        Some((s, e, _))
            if e <= text.len()
                && s <= e
                && text.is_char_boundary(s)
                && text.is_char_boundary(e) =>
        {
            if e - s <= 360 {
                (s, e)
            } else {
                (s, floor_char_boundary(text, s.saturating_add(360)))
            }
        }
        _ => (0, floor_char_boundary(text, 320)),
    };
    (&text[start..end], start as u32, end as u32)
}

pub fn extract_passages_for_benchmark(
    path: &str,
    media_type: &str,
) -> Result<Vec<String>, CoreError> {
    let document = Document {
        id: "benchmark".into(),
        title: path.into(),
        local_path: path.into(),
        media_type: media_type.into(),
        ..Document::default()
    };
    Ok(extraction::extract(&document)?
        .into_iter()
        .map(|passage| passage.text)
        .collect())
}

fn floor_char_boundary(s: &str, idx: usize) -> usize {
    let mut i = idx.min(s.len());
    while i > 0 && !s.is_char_boundary(i) {
        i -= 1;
    }
    i
}

#[cfg(test)]
mod tests;
