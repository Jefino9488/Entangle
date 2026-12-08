use crate::{Engine, EngineError};
use entangle_core::SemanticModel;
use entangle_inference::{EmbeddingBundle, EmbeddingError, EmbeddingSession};
use std::{
    fs,
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc, Mutex,
    },
};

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
}
