use crate::{Engine, EngineError};
use entangle_core::{
    HybridIndexManifest, SemanticModel, SemanticRetrievalConfig, SemanticRetrievalMode,
};
use entangle_inference::{EmbeddingBundle, EmbeddingError, EmbeddingSession};
use std::{
    fs,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
};

#[derive(uniffi::Enum, Clone, Copy, Debug, PartialEq, Eq)]
pub enum SemanticRetrievalModeRecord {
    Fp32Exact,
    HybridBinaryInt8,
    Int8Exact,
    BinaryOnly,
}

impl From<SemanticRetrievalMode> for SemanticRetrievalModeRecord {
    fn from(mode: SemanticRetrievalMode) -> Self {
        match mode {
            SemanticRetrievalMode::Fp32Exact => Self::Fp32Exact,
            SemanticRetrievalMode::HybridBinaryInt8 => Self::HybridBinaryInt8,
            SemanticRetrievalMode::Int8Exact => Self::Int8Exact,
            SemanticRetrievalMode::BinaryOnly => Self::BinaryOnly,
        }
    }
}

impl From<SemanticRetrievalModeRecord> for SemanticRetrievalMode {
    fn from(mode: SemanticRetrievalModeRecord) -> Self {
        match mode {
            SemanticRetrievalModeRecord::Fp32Exact => Self::Fp32Exact,
            SemanticRetrievalModeRecord::HybridBinaryInt8 => Self::HybridBinaryInt8,
            SemanticRetrievalModeRecord::Int8Exact => Self::Int8Exact,
            SemanticRetrievalModeRecord::BinaryOnly => Self::BinaryOnly,
        }
    }
}

#[derive(uniffi::Record, Clone, Debug, PartialEq, Eq)]
pub struct HybridIndexStatusRecord {
    pub format_version: u32,
    pub model_id: String,
    pub model_version: String,
    pub fingerprint: String,
    pub dimensions: u32,
    pub embedding_version: u32,
    pub pooling: String,
    pub normalization: String,
    pub vectors_revision: u64,
    pub generation: u64,
    pub vector_count: u64,
    pub document_count: u32,
}

impl From<HybridIndexManifest> for HybridIndexStatusRecord {
    fn from(m: HybridIndexManifest) -> Self {
        Self {
            format_version: m.format_version,
            model_id: m.model_id,
            model_version: m.model_version,
            fingerprint: m.fingerprint,
            dimensions: m.dimensions,
            embedding_version: m.embedding_version,
            pooling: m.pooling,
            normalization: m.normalization,
            vectors_revision: m.vectors_revision,
            generation: m.generation,
            vector_count: m.vector_count as u64,
            document_count: m.document_count as u32,
        }
    }
}

#[derive(uniffi::Record)]
pub struct SemanticModelRecord {
    pub fingerprint: String,
    pub model_id: String,
    pub model_version: String,
    pub dimensions: u32,
    pub files_available: bool,
    pub auto_index: bool,
    pub last_error: Option<String>,
}

#[derive(uniffi::Record)]
pub struct SemanticProgressRecord {
    pub model: Option<SemanticModelRecord>,
    pub embedded_passages: u32,
    pub total_passages: u32,
}

impl From<EmbeddingError> for EngineError {
    fn from(error: EmbeddingError) -> Self {
        Self::Embedding {
            detail: error.to_string(),
        }
    }
}

fn file_error(error: std::io::Error) -> EngineError {
    EmbeddingError::from(error).into()
}

const INDEX_BATCH_SIZE: u32 = 32;

#[uniffi::export]
impl Engine {
    pub fn semantic_progress(&self) -> Result<SemanticProgressRecord, EngineError> {
        let progress = self.lock()?.semantic_progress()?;
        Ok(SemanticProgressRecord {
            model: progress.model.map(|model| SemanticModelRecord {
                files_available: EmbeddingBundle::files_available(
                    &self.semantic_models.join(&model.fingerprint),
                ),
                fingerprint: model.fingerprint,
                model_id: model.model_id,
                model_version: model.model_version,
                dimensions: model.dimensions,
                auto_index: model.auto_index,
                last_error: model.last_error,
            }),
            embedded_passages: progress.embedded_passages,
            total_passages: progress.total_passages,
        })
    }

    pub fn import_semantic_model(
        self: Arc<Self>,
        archive_path: String,
    ) -> Result<String, EngineError> {
        self.install_semantic_model(archive_path, true)?
            .ok_or_else(Self::semantic_lock_error)
    }

    pub fn install_bundled_semantic_model(
        self: Arc<Self>,
        archive_path: String,
    ) -> Result<Option<String>, EngineError> {
        self.install_semantic_model(archive_path, false)
    }

    fn install_semantic_model(
        &self,
        archive_path: String,
        replace: bool,
    ) -> Result<Option<String>, EngineError> {
        let _guard = self
            .semantic_files
            .lock()
            .map_err(|_| Self::semantic_lock_error())?;
        fs::create_dir_all(&self.semantic_models).map_err(file_error)?;
        let staged = tempfile::tempdir_in(&self.semantic_models).map_err(file_error)?;
        let bundle = EmbeddingBundle::unpack(archive_path.as_ref(), staged.path())?;
        if !replace
            && self
                .lock()?
                .semantic_model()?
                .is_some_and(|m| m.fingerprint != bundle.fingerprint)
        {
            return Ok(None);
        }
        // Verify the actual graph, tokenizer and output before publishing a selection.
        EmbeddingSession::load(staged.path(), &bundle, 2)?
            .embed(&["Entangle validates the local embedding model.", "Water"])?;
        let destination = self.semantic_models.join(&bundle.fingerprint);
        if destination.exists()
            && !EmbeddingBundle::open(&destination)
                .is_ok_and(|existing| existing.fingerprint == bundle.fingerprint)
        {
            fs::remove_dir_all(&destination).map_err(file_error)?;
        }
        if !destination.exists() {
            fs::rename(staged.path(), &destination).map_err(file_error)?;
        }
        let old = self.lock()?.select_semantic_model(
            &bundle.fingerprint,
            bundle.model_id(),
            bundle.model_version(),
            bundle.dimensions() as u32,
        )?;
        if let Some(old) = old {
            let _ = fs::remove_dir_all(self.semantic_models.join(old));
        }
        Ok(Some(bundle.fingerprint))
    }

    pub fn remove_semantic_model(&self) -> Result<(), EngineError> {
        let _guard = self
            .semantic_files
            .lock()
            .map_err(|_| Self::semantic_lock_error())?;
        if let Some(old) = self.lock()?.remove_semantic_model()? {
            let _ = fs::remove_dir_all(self.semantic_models.join(old));
        }
        Ok(())
    }

    pub fn set_semantic_auto_index(
        &self,
        fingerprint: String,
        enabled: bool,
    ) -> Result<bool, EngineError> {
        Ok(self
            .lock()?
            .set_semantic_auto_index(&fingerprint, enabled)?)
    }

    pub fn set_semantic_index_error(
        &self,
        fingerprint: String,
        error: String,
    ) -> Result<(), EngineError> {
        Ok(self
            .lock()?
            .set_semantic_error(&fingerprint, &error.chars().take(1024).collect::<String>())?)
    }

    pub fn open_semantic_index(
        self: Arc<Self>,
        fingerprint: String,
        threads: u32,
    ) -> Result<Option<Arc<SemanticIndexJob>>, EngineError> {
        let _guard = self
            .semantic_files
            .lock()
            .map_err(|_| Self::semantic_lock_error())?;
        let Some(model) = self
            .lock()?
            .semantic_model()?
            .filter(|model| model.auto_index && model.fingerprint == fingerprint)
        else {
            return Ok(None);
        };
        if self
            .semantic_busy
            .compare_exchange(false, true, Ordering::Acquire, Ordering::Relaxed)
            .is_err()
        {
            return Err(EngineError::IndexBusy);
        }
        let reservation = IndexReservation(Arc::clone(&self.semantic_busy));
        let directory = self.semantic_models.join(fingerprint);
        let bundle = EmbeddingBundle::open(&directory)?;
        if bundle.fingerprint != model.fingerprint || bundle.dimensions() as u32 != model.dimensions
        {
            return Err(EngineError::Embedding {
                detail: "Embedding model files changed. Import the bundle again.".into(),
            });
        }
        let session = EmbeddingSession::load(&directory, &bundle, threads as usize)?;
        self.lock()?.repair_semantic_vectors(&model)?;
        Ok(Some(Arc::new(SemanticIndexJob {
            engine: Arc::clone(&self),
            model,
            state: Mutex::new(IndexState {
                session,
                cursor: i64::MIN,
            }),
            _reservation: reservation,
        })))
    }

    pub fn set_semantic_retrieval_mode(
        &self,
        mode: SemanticRetrievalModeRecord,
        candidate_pool_size: u32,
    ) -> Result<(), EngineError> {
        let store = self.lock()?;
        let pool = if candidate_pool_size == 0 {
            entangle_core::DEFAULT_CANDIDATE_POOL_SIZE
        } else {
            candidate_pool_size as usize
        };
        store.set_semantic_retrieval_config(SemanticRetrievalConfig {
            mode: mode.into(),
            candidate_pool_size: pool,
        });
        Ok(())
    }

    pub fn semantic_retrieval_mode(&self) -> Result<SemanticRetrievalModeRecord, EngineError> {
        Ok(self.lock()?.semantic_retrieval_config().mode.into())
    }

    pub fn semantic_candidate_pool_size(&self) -> Result<u32, EngineError> {
        Ok(self.lock()?.semantic_retrieval_config().candidate_pool_size as u32)
    }

    pub fn hybrid_index_status(&self) -> Result<Option<HybridIndexStatusRecord>, EngineError> {
        Ok(self.lock()?.hybrid_index_status()?.map(Into::into))
    }

    pub fn rebuild_hybrid_semantic_index(
        &self,
    ) -> Result<Option<HybridIndexStatusRecord>, EngineError> {
        let mut store = self.lock()?;
        if store.rebuild_hybrid_semantic_index()?.is_some() {
            Ok(store.hybrid_index_status()?.map(Into::into))
        } else {
            Ok(None)
        }
    }

    pub fn validate_hybrid_semantic_index(
        &self,
    ) -> Result<Option<HybridIndexStatusRecord>, EngineError> {
        Ok(self
            .lock()?
            .validate_hybrid_semantic_index()?
            .map(Into::into))
    }
}

impl Engine {
    fn semantic_lock_error() -> EngineError {
        EngineError::Storage {
            detail: "Semantic indexing lock poisoned".into(),
        }
    }
}

struct IndexState {
    session: EmbeddingSession,
    cursor: i64,
}

struct IndexReservation(Arc<AtomicBool>);

impl Drop for IndexReservation {
    fn drop(&mut self) {
        self.0.store(false, Ordering::Release);
    }
}

#[derive(uniffi::Object)]
pub struct SemanticIndexJob {
    engine: Arc<Engine>,
    model: SemanticModel,
    state: Mutex<IndexState>,
    _reservation: IndexReservation,
}

#[uniffi::export]
impl SemanticIndexJob {
    /// Run one safe batch. Cancellation and WorkManager retries leave committed batches intact.
    pub fn advance(&self) -> Result<bool, EngineError> {
        let mut state = self
            .state
            .lock()
            .map_err(|_| Engine::semantic_lock_error())?;
        let passages = {
            let store = self.engine.lock()?;
            if !store.semantic_model()?.is_some_and(|selected| {
                selected.auto_index && selected.fingerprint == self.model.fingerprint
            }) {
                return Ok(false);
            }
            let mut batch = store.semantic_batch(&self.model, state.cursor, INDEX_BATCH_SIZE)?;
            if batch.is_empty() && state.cursor != i64::MIN {
                // A concurrent document edit may have made an earlier row eligible again.
                batch = store.semantic_batch(&self.model, i64::MIN, INDEX_BATCH_SIZE)?;
            }
            batch
        };
        let Some(last) = passages.last() else {
            let mut store = self.engine.lock()?;
            if store.semantic_retrieval_config().mode != SemanticRetrievalMode::Fp32Exact {
                let _ = store.rebuild_hybrid_semantic_index()?;
            }
            return Ok(false);
        };
        let texts = passages
            .iter()
            .map(|passage| passage.text.as_str())
            .collect::<Vec<_>>();
        let vectors = state.session.embed(&texts)?;
        self.engine
            .lock()?
            .persist_semantic_batch(&self.model, &passages, &vectors)?;
        state.cursor = last.rowid;
        Ok(true)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use entangle_core::Document;

    #[test]
    fn broken_archive_does_not_publish_a_model() {
        let directory = tempfile::tempdir().unwrap();
        let bad_archive = directory.path().join("broken.zip");
        fs::write(&bad_archive, b"broken ZIP").unwrap();
        let engine = Engine::open(
            directory
                .path()
                .join("library.sqlite")
                .to_string_lossy()
                .into(),
        )
        .unwrap();
        assert!(matches!(
            Arc::clone(&engine).import_semantic_model(bad_archive.to_string_lossy().into()),
            Err(EngineError::Embedding { .. })
        ));
        assert!(engine.semantic_progress().unwrap().model.is_none());
    }

    #[test]
    fn real_model_import_and_cancel_resume_when_fixture_available() {
        let Some(archive) = std::env::var_os("ENTANGLE_TEST_EMBEDDING_BUNDLE") else {
            return;
        };
        let archive = archive.to_string_lossy().into_owned();
        let directory = tempfile::tempdir().unwrap();
        let database = directory
            .path()
            .join("library.sqlite")
            .to_string_lossy()
            .into_owned();
        let engine = Engine::open(database.clone()).unwrap();
        let source = directory.path().join("book.txt");
        fs::write(&source, "Each passage describes a different aspect of radial nerve anatomy and clinical practice.\n\n".repeat(115)).unwrap();
        {
            let mut store = engine.lock().unwrap();
            store
                .register(&Document {
                    id: "book".into(),
                    title: "Book".into(),
                    local_path: source.to_string_lossy().into(),
                    media_type: "text/plain".into(),
                    ..Document::default()
                })
                .unwrap();
            loop {
                if store.process_document("book", 32).unwrap().state == "ready" {
                    break;
                }
            }
        }
        let fingerprint = Arc::clone(&engine)
            .import_semantic_model(archive.clone())
            .unwrap();
        assert_eq!(fingerprint.len(), 64);
        assert_eq!(
            fingerprint,
            Arc::clone(&engine).import_semantic_model(archive).unwrap()
        );
        assert!(engine
            .set_semantic_auto_index(fingerprint.clone(), true)
            .unwrap());
        let job = Arc::clone(&engine)
            .open_semantic_index(fingerprint.clone(), 2)
            .unwrap()
            .unwrap();
        assert!(matches!(
            Arc::clone(&engine).open_semantic_index(fingerprint.clone(), 2),
            Err(EngineError::IndexBusy)
        ));
        assert!(job.advance().unwrap());
        assert!(engine
            .set_semantic_auto_index(fingerprint.clone(), false)
            .unwrap());
        assert!(!job.advance().unwrap());
        drop(job);
        assert_eq!(engine.semantic_progress().unwrap().embedded_passages, 32);
        drop(engine);

        let engine = Engine::open(database).unwrap();
        assert!(Arc::clone(&engine)
            .open_semantic_index(fingerprint.clone(), 2)
            .unwrap()
            .is_none());
        assert!(engine
            .set_semantic_auto_index(fingerprint.clone(), true)
            .unwrap());
        let job = Arc::clone(&engine)
            .open_semantic_index(fingerprint, 2)
            .unwrap()
            .unwrap();
        while job.advance().unwrap() {}
        let progress = engine.semantic_progress().unwrap();
        assert!(progress.total_passages > 64);
        assert_eq!(progress.embedded_passages, progress.total_passages);
        assert_eq!(progress.model.unwrap().dimensions, 384);
        engine.remove_semantic_model().unwrap();
        assert_eq!(engine.semantic_progress().unwrap().embedded_passages, 0);
    }

    #[test]
    fn engine_exposes_hybrid_retrieval_mode_and_index_lifecycle() {
        let directory = tempfile::tempdir().unwrap();
        let db = directory.path().join("engine_hybrid.sqlite");
        let engine = Engine::open(db.to_string_lossy().into_owned()).unwrap();

        assert_eq!(
            engine.semantic_retrieval_mode().unwrap(),
            SemanticRetrievalModeRecord::Fp32Exact
        );
        assert_eq!(
            engine.semantic_candidate_pool_size().unwrap(),
            entangle_core::DEFAULT_CANDIDATE_POOL_SIZE as u32
        );
        assert!(engine.hybrid_index_status().unwrap().is_none());

        engine
            .set_semantic_retrieval_mode(SemanticRetrievalModeRecord::HybridBinaryInt8, 1000)
            .unwrap();
        assert_eq!(
            engine.semantic_retrieval_mode().unwrap(),
            SemanticRetrievalModeRecord::HybridBinaryInt8
        );
        assert_eq!(engine.semantic_candidate_pool_size().unwrap(), 1000);

        let src_a = directory.path().join("a.txt");
        let src_b = directory.path().join("b.txt");
        fs::write(
            &src_a,
            "Radial nerve passes through the spiral groove of the humerus.",
        )
        .unwrap();
        fs::write(
            &src_b,
            "Fracture of the humeral shaft may injure the radial nerve in the spiral groove.",
        )
        .unwrap();
        {
            let mut store = engine.lock().unwrap();
            for (id, path) in [("a", &src_a), ("b", &src_b)] {
                store
                    .register(&Document {
                        id: id.into(),
                        title: id.into(),
                        local_path: path.to_string_lossy().into_owned(),
                        media_type: "text/plain".into(),
                        ..Document::default()
                    })
                    .unwrap();
                while store.process_document(id, 32).unwrap().state != "ready" {}
            }
            let fp = "c".repeat(64);
            store
                .select_semantic_model(&fp, "all-MiniLM-L6-v2", "v1", 384)
                .unwrap();
            let model = store.semantic_model().unwrap().unwrap();
            let batch = store.semantic_batch(&model, i64::MIN, 32).unwrap();
            let mut v = vec![0.0_f32; 384];
            v[0] = 1.0;
            let vecs = vec![v; batch.len()];
            store.persist_semantic_batch(&model, &batch, &vecs).unwrap();
        }

        let status = engine.rebuild_hybrid_semantic_index().unwrap().unwrap();
        assert_eq!(status.vector_count, 2);
        assert_eq!(status.document_count, 2);
        assert_eq!(status.dimensions, 384);
        assert_eq!(engine.hybrid_index_status().unwrap(), Some(status.clone()));
        assert_eq!(
            engine.validate_hybrid_semantic_index().unwrap(),
            Some(status)
        );

        let a_passage = engine
            .lock()
            .unwrap()
            .passages("a", None)
            .unwrap()
            .remove(0);
        let profiled = engine
            .grouped_passage_relations_profiled(a_passage.id, true, 5)
            .unwrap();
        assert_eq!(profiled.profile.semantic_mode, "HYBRID_BINARY_INT8");
        assert!(profiled.profile.used_hybrid_index);
        assert_eq!(profiled.profile.candidate_pool_size, 1000);
        assert!(!profiled.profile.cache_hit);
        assert!(profiled.profile.total_ms >= 0.0);
    }
}
