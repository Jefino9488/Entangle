//! Compact hybrid vector index: 1-bit binary candidate retrieval + per-vector symmetric INT8 reranking.
use crate::semantic_index::SemanticModel;
use crate::CoreError;
use memmap2::Mmap;
use rusqlite::{params, Connection};
use serde::{Deserialize, Serialize};
use std::cmp::Ordering;
use std::collections::{BinaryHeap, HashMap};
use std::fs::{self, File, OpenOptions};
use std::io::{BufWriter, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering as AtomicOrdering};
use std::sync::{Arc, Condvar, Mutex, OnceLock};

pub const HYBRID_INDEX_FORMAT_VERSION: u32 = 1;
pub const DEFAULT_CANDIDATE_POOL_SIZE: usize = 500;
const CANCEL_CHECK_INTERVAL: usize = 4096;
static STAGING_SEQ: AtomicU64 = AtomicU64::new(0);

/// Retrieval backend abstraction so callers remain independent of vector storage/quantization format.
pub trait SemanticVectorRetriever {
    #[allow(clippy::too_many_arguments)]
    fn search_by_vector(
        &self,
        query_fp32: &[f32],
        exclude_passage_rowid: Option<i64>,
        exclude_doc_id: Option<&str>,
        config: &SemanticRetrievalConfig,
        limit: usize,
        threshold: f32,
        cancel: Option<&AtomicBool>,
    ) -> Result<Vec<(i64, f64)>, CoreError>;
}

#[derive(Debug, Clone, Default, PartialEq)]
pub struct VectorSearchProfile {
    pub mode: Option<SemanticRetrievalMode>,
    pub total_vectors: usize,
    pub candidate_pool_size: usize,
    pub binary_candidates_selected: usize,
    pub binary_scan_ms: f64,
    pub int8_rerank_ms: f64,
    pub used_hybrid_index: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SemanticRetrievalMode {
    /// Reference and fallback: exact FP32 scan over SQLite `semantic_vectors`.
    Fp32Exact,
    /// Hybrid two-stage: 1-bit binary candidate shortlist -> symmetric INT8 reranking.
    HybridBinaryInt8,
    /// Full-scan symmetric INT8 (for benchmarking and diagnostics).
    Int8Exact,
    /// Full-scan 1-bit binary only (for benchmarking and diagnostics).
    BinaryOnly,
}

impl SemanticRetrievalMode {
    /// Stable canonical telemetry identifier for retrieval mode comparisons.
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Fp32Exact => "FP32_EXACT",
            Self::HybridBinaryInt8 => "HYBRID_BINARY_INT8",
            Self::Int8Exact => "INT8_EXACT",
            Self::BinaryOnly => "BINARY_ONLY",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SemanticRetrievalConfig {
    pub mode: SemanticRetrievalMode,
    pub candidate_pool_size: usize,
}

impl Default for SemanticRetrievalConfig {
    fn default() -> Self {
        Self {
            // Keep FP32 exact as the safe default until validated on target Android hardware
            // or explicitly enabled via configuration.
            mode: SemanticRetrievalMode::Fp32Exact,
            candidate_pool_size: DEFAULT_CANDIDATE_POOL_SIZE,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HybridIndexManifest {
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
    pub vector_count: usize,
    pub document_count: usize,
    pub crc32_1bit: u32,
    pub crc32_int8: u32,
    pub crc32_rowids: u32,
    pub crc32_doc_indices: u32,
    pub crc32_documents: u32,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HybridIndexStats {
    pub generation: u64,
    pub vectors_revision: u64,
    pub vector_count: usize,
    pub document_count: usize,
    pub dimensions: u32,
    pub bit1_bytes: u64,
    pub int8_bytes: u64,
    pub metadata_bytes: u64,
}

impl HybridIndexStats {
    pub fn total_bytes(&self) -> u64 {
        self.bit1_bytes + self.int8_bytes + self.metadata_bytes
    }
}

#[inline]
pub const fn words_for_dims(dims: usize) -> usize {
    dims.div_ceil(64)
}

#[inline]
pub const fn stride_1bit(dims: usize) -> usize {
    words_for_dims(dims) * 8
}

#[inline]
pub const fn stride_int8(dims: usize) -> usize {
    dims + 4
}

pub fn quantize_1bit(vec: &[f32]) -> Result<Vec<u64>, CoreError> {
    if vec.is_empty() || vec.iter().any(|v| !v.is_finite()) {
        return Err(CoreError::Validation(
            "Cannot quantize empty or non-finite vector to 1-bit".into(),
        ));
    }
    let words = words_for_dims(vec.len());
    let mut out = vec![0_u64; words];
    for (j, &val) in vec.iter().enumerate() {
        if val >= 0.0 {
            out[j / 64] |= 1_u64 << (j % 64);
        }
    }
    Ok(out)
}

pub fn quantize_1bit_bytes(vec: &[f32], out: &mut Vec<u8>) -> Result<(), CoreError> {
    let words = quantize_1bit(vec)?;
    for w in words {
        out.extend_from_slice(&w.to_le_bytes());
    }
    Ok(())
}

#[inline]
pub fn score_1bit(query_words: &[u64], entry_bytes: &[u8], dims: usize) -> i32 {
    if entry_bytes.len() < query_words.len() * 8 {
        return i32::MIN;
    }
    let mut hamming = 0_u32;
    for (w, &qw) in query_words.iter().enumerate() {
        let o = w * 8;
        let vw = u64::from_le_bytes([
            entry_bytes[o],
            entry_bytes[o + 1],
            entry_bytes[o + 2],
            entry_bytes[o + 3],
            entry_bytes[o + 4],
            entry_bytes[o + 5],
            entry_bytes[o + 6],
            entry_bytes[o + 7],
        ]);
        hamming += (qw ^ vw).count_ones();
    }
    (dims as i32) - 2 * (hamming as i32)
}

pub fn quantize_int8(vec: &[f32]) -> Result<(Vec<i8>, f32), CoreError> {
    if vec.is_empty() || vec.iter().any(|v| !v.is_finite()) {
        return Err(CoreError::Validation(
            "Cannot quantize empty or non-finite vector to INT8".into(),
        ));
    }
    let max_abs = vec.iter().fold(0.0_f32, |m, &x| m.max(x.abs()));
    if !max_abs.is_finite() {
        return Err(CoreError::Validation(
            "Vector magnitude overflow during INT8 quantization".into(),
        ));
    }
    if max_abs <= 1e-12 {
        return Ok((vec![0_i8; vec.len()], 0.0_f32));
    }
    let scale = max_abs / 127.0_f32;
    let inv = 127.0_f32 / max_abs;
    let mut out = Vec::with_capacity(vec.len());
    for &v in vec {
        out.push((v * inv).round().clamp(-127.0, 127.0) as i8);
    }
    Ok((out, scale))
}

pub fn quantize_int8_bytes(vec: &[f32], out: &mut Vec<u8>) -> Result<(), CoreError> {
    let (vals, scale) = quantize_int8(vec)?;
    out.reserve(vals.len() + 4);
    for q in vals {
        out.push(q as u8);
    }
    out.extend_from_slice(&scale.to_le_bytes());
    Ok(())
}

#[inline]
pub fn score_int8(query_vals: &[i8], query_scale: f32, entry_bytes: &[u8], dims: usize) -> f64 {
    if !query_scale.is_finite() || query_scale <= 0.0 || entry_bytes.len() < dims + 4 {
        return 0.0;
    }
    let v_scale = f32::from_le_bytes([
        entry_bytes[dims],
        entry_bytes[dims + 1],
        entry_bytes[dims + 2],
        entry_bytes[dims + 3],
    ]);
    if !v_scale.is_finite() || v_scale <= 0.0 {
        return 0.0;
    }
    let stored = &entry_bytes[..dims];
    let mut acc0: i32 = 0;
    let mut acc1: i32 = 0;
    let mut acc2: i32 = 0;
    let mut acc3: i32 = 0;
    let mut q_chunks = query_vals.chunks_exact(4);
    let mut s_chunks = stored.chunks_exact(4);
    for (qc, sc) in q_chunks.by_ref().zip(s_chunks.by_ref()) {
        acc0 += i32::from(qc[0]) * i32::from(sc[0] as i8);
        acc1 += i32::from(qc[1]) * i32::from(sc[1] as i8);
        acc2 += i32::from(qc[2]) * i32::from(sc[2] as i8);
        acc3 += i32::from(qc[3]) * i32::from(sc[3] as i8);
    }
    let mut acc: i64 = i64::from(acc0) + i64::from(acc1) + i64::from(acc2) + i64::from(acc3);
    for (&q, &s) in q_chunks.remainder().iter().zip(s_chunks.remainder().iter()) {
        acc += i64::from(q) * i64::from(s as i8);
    }
    let score = (acc as f64) * f64::from(query_scale) * f64::from(v_scale);
    if score.is_finite() {
        score.clamp(-1.0, 1.0)
    } else {
        0.0
    }
}

pub fn reconstruct_int8(entry_bytes: &[u8], dims: usize) -> Option<Vec<f32>> {
    if entry_bytes.len() < dims + 4 {
        return None;
    }
    let scale = f32::from_le_bytes([
        entry_bytes[dims],
        entry_bytes[dims + 1],
        entry_bytes[dims + 2],
        entry_bytes[dims + 3],
    ]);
    if !scale.is_finite() || scale < 0.0 {
        return None;
    }
    Some(
        entry_bytes[..dims]
            .iter()
            .map(|&b| f32::from(b as i8) * scale)
            .collect(),
    )
}

#[derive(Clone, Copy, PartialEq, Eq)]
struct IntCand {
    vec_idx: usize,
    score: i32,
}

impl Ord for IntCand {
    fn cmp(&self, other: &Self) -> Ordering {
        // Max-heap ordered so the WORST candidate sits at the root:
        // lower score is worse; on tie, larger vec_idx (larger rowid) is worse.
        other
            .score
            .cmp(&self.score)
            .then_with(|| self.vec_idx.cmp(&other.vec_idx))
    }
}

impl PartialOrd for IntCand {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

#[derive(Clone, Copy)]
struct FloatCand {
    vec_idx: usize,
    score: f64,
}

impl PartialEq for FloatCand {
    fn eq(&self, other: &Self) -> bool {
        self.vec_idx == other.vec_idx && self.score.to_bits() == other.score.to_bits()
    }
}
impl Eq for FloatCand {}

impl Ord for FloatCand {
    fn cmp(&self, other: &Self) -> Ordering {
        // Worst at root: smaller score is worse; on tie, larger vec_idx is worse.
        other
            .score
            .total_cmp(&self.score)
            .then_with(|| self.vec_idx.cmp(&other.vec_idx))
    }
}

impl PartialOrd for FloatCand {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}

struct StagingCleanup(Option<PathBuf>);
impl Drop for StagingCleanup {
    fn drop(&mut self) {
        if let Some(path) = self.0.take() {
            let _ = fs::remove_dir_all(path);
        }
    }
}

#[derive(Default)]
struct DirBuildGate {
    busy: Mutex<bool>,
    cv: Condvar,
}

struct SidecarBuildLock {
    _os_lock: Option<File>,
    active_lock_path: Option<PathBuf>,
    dir_gate: Arc<DirBuildGate>,
}

impl Drop for SidecarBuildLock {
    fn drop(&mut self) {
        if let Some(path) = self.active_lock_path.take() {
            let _ = fs::remove_file(path);
        }
        let mut busy = self.dir_gate.busy.lock().unwrap_or_else(|e| e.into_inner());
        *busy = false;
        self.dir_gate.cv.notify_one();
    }
}

fn acquire_sidecar_build_lock(sidecar_dir: &Path) -> Result<SidecarBuildLock, CoreError> {
    static DIR_GATES: OnceLock<Mutex<HashMap<PathBuf, Arc<DirBuildGate>>>> = OnceLock::new();
    let key = fs::canonicalize(sidecar_dir).unwrap_or_else(|_| sidecar_dir.to_path_buf());
    let dir_gate = {
        let map_mutex = DIR_GATES.get_or_init(|| Mutex::new(HashMap::new()));
        let mut map = map_mutex.lock().unwrap_or_else(|e| e.into_inner());
        Arc::clone(map.entry(key).or_default())
    };
    {
        let mut busy = dir_gate.busy.lock().unwrap_or_else(|e| e.into_inner());
        while *busy {
            busy = dir_gate.cv.wait(busy).unwrap_or_else(|e| e.into_inner());
        }
        *busy = true;
    }

    let mut lock_guard = SidecarBuildLock {
        _os_lock: None,
        active_lock_path: None,
        dir_gate,
    };

    let lock_path = sidecar_dir.join(".build.lock");
    let lock_file = OpenOptions::new()
        .create(true)
        .read(true)
        .write(true)
        .truncate(false)
        .open(&lock_path)?;
    match lock_file.lock() {
        Ok(()) => {
            lock_guard._os_lock = Some(lock_file);
            Ok(lock_guard)
        }
        Err(err) if err.kind() == std::io::ErrorKind::Unsupported => {
            // Android's bionic/Rust std File::lock() returns Unsupported; fall back to
            // the in-process gate + exclusive create_new lockfile for cross-process safety.
            let active_path = sidecar_dir.join(".build.active");
            for attempt in 0..200 {
                match OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .open(&active_path)
                {
                    Ok(mut f) => {
                        let _ = writeln!(f, "{}", std::process::id());
                        lock_guard.active_lock_path = Some(active_path);
                        return Ok(lock_guard);
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {
                        if attempt == 199 {
                            if let Ok(meta) = fs::metadata(&active_path) {
                                if meta
                                    .modified()
                                    .ok()
                                    .and_then(|m| m.elapsed().ok())
                                    .is_some_and(|age| age.as_secs() > 300)
                                {
                                    let _ = fs::remove_file(&active_path);
                                    continue;
                                }
                            }
                            return Err(CoreError::Io(e));
                        }
                        std::thread::sleep(std::time::Duration::from_millis(25));
                    }
                    Err(e) => return Err(CoreError::Io(e)),
                }
            }
            Err(CoreError::Processing(
                "Timed out waiting for sidecar build lock".into(),
            ))
        }
        Err(err) => Err(CoreError::Io(err)),
    }
}

impl SemanticVectorRetriever for HybridVectorIndex {
    fn search_by_vector(
        &self,
        query_fp32: &[f32],
        exclude_passage_rowid: Option<i64>,
        exclude_doc_id: Option<&str>,
        config: &SemanticRetrievalConfig,
        limit: usize,
        threshold: f32,
        cancel: Option<&AtomicBool>,
    ) -> Result<Vec<(i64, f64)>, CoreError> {
        HybridVectorIndex::search_by_vector(
            self,
            query_fp32,
            exclude_passage_rowid,
            exclude_doc_id,
            config,
            limit,
            threshold,
            cancel,
        )
    }
}

pub struct HybridVectorIndex {
    pub manifest: HybridIndexManifest,
    mmap_1bit: Mmap,
    mmap_int8: Mmap,
    mmap_rowids: Mmap,
    mmap_doc_indices: Mmap,
    doc_id_to_idx: HashMap<String, u32>,
}

impl HybridVectorIndex {
    pub fn open_and_validate(
        sidecar_dir: &Path,
        expected_model: &SemanticModel,
        expected_embedding_version: u32,
        expected_vectors_revision: u64,
        expected_count: usize,
        verify_crc: bool,
    ) -> Result<Option<Self>, CoreError> {
        let manifest_path = sidecar_dir.join("manifest.json");
        let Ok(manifest_bytes) = fs::read(&manifest_path) else {
            return Ok(None);
        };
        let Ok(manifest) = serde_json::from_slice::<HybridIndexManifest>(&manifest_bytes) else {
            return Ok(None);
        };
        if manifest.format_version != HYBRID_INDEX_FORMAT_VERSION
            || manifest.fingerprint != expected_model.fingerprint
            || manifest.model_id != expected_model.model_id
            || manifest.model_version != expected_model.model_version
            || manifest.dimensions != expected_model.dimensions
            || manifest.dimensions == 0
            || manifest.embedding_version != expected_embedding_version
            || manifest.pooling != "mean"
            || manifest.normalization != "l2"
            || manifest.vectors_revision != expected_vectors_revision
            || manifest.vector_count != expected_count
        {
            return Ok(None);
        }
        let gen_dir = sidecar_dir.join(format!("gen_{}", manifest.generation));
        if !gen_dir.is_dir() {
            return Ok(None);
        }
        let dims = manifest.dimensions as usize;
        let n = manifest.vector_count;
        if n == 0 {
            return Ok(None);
        }
        let p_1bit = gen_dir.join("vectors_1bit.bin");
        let p_int8 = gen_dir.join("vectors_int8.bin");
        let p_rowids = gen_dir.join("passage_rowids.bin");
        let p_doc_idx = gen_dir.join("doc_indices.bin");
        let p_docs = gen_dir.join("documents.bin");

        let expected_1bit = n.checked_mul(stride_1bit(dims));
        let expected_int8 = n.checked_mul(stride_int8(dims));
        let expected_rowids = n.checked_mul(8);
        let expected_doc_idx = n.checked_mul(4);
        let (Some(exp_1bit), Some(exp_int8), Some(exp_rowids), Some(exp_doc_idx)) = (
            expected_1bit,
            expected_int8,
            expected_rowids,
            expected_doc_idx,
        ) else {
            return Ok(None);
        };

        let open_mmap = |path: &Path, expected_len: usize| -> Option<Mmap> {
            let file = File::open(path).ok()?;
            let meta = file.metadata().ok()?;
            if meta.len() != expected_len as u64 {
                return None;
            }
            // SAFETY: The generation directory is immutable once published via atomic manifest rename,
            // and superseded generations are only pruned after dropping active handles or via unlink.
            unsafe { Mmap::map(&file).ok() }
        };

        let Some(mmap_1bit) = open_mmap(&p_1bit, exp_1bit) else {
            return Ok(None);
        };
        let Some(mmap_int8) = open_mmap(&p_int8, exp_int8) else {
            return Ok(None);
        };
        let Some(mmap_rowids) = open_mmap(&p_rowids, exp_rowids) else {
            return Ok(None);
        };
        let Some(mmap_doc_indices) = open_mmap(&p_doc_idx, exp_doc_idx) else {
            return Ok(None);
        };
        let Ok(docs_bytes) = fs::read(&p_docs) else {
            return Ok(None);
        };

        if verify_crc {
            if crc32fast::hash(&mmap_1bit) != manifest.crc32_1bit
                || crc32fast::hash(&mmap_int8) != manifest.crc32_int8
                || crc32fast::hash(&mmap_rowids) != manifest.crc32_rowids
                || crc32fast::hash(&mmap_doc_indices) != manifest.crc32_doc_indices
                || crc32fast::hash(&docs_bytes) != manifest.crc32_documents
            {
                return Ok(None);
            }
        } else if crc32fast::hash(&docs_bytes) != manifest.crc32_documents {
            return Ok(None);
        }

        let Some(doc_id_to_idx) = decode_documents(&docs_bytes, manifest.document_count) else {
            return Ok(None);
        };

        Ok(Some(Self {
            manifest,
            mmap_1bit,
            mmap_int8,
            mmap_rowids,
            mmap_doc_indices,
            doc_id_to_idx,
        }))
    }

    #[inline]
    fn rowid_at(&self, vec_idx: usize) -> i64 {
        let o = vec_idx * 8;
        i64::from_le_bytes([
            self.mmap_rowids[o],
            self.mmap_rowids[o + 1],
            self.mmap_rowids[o + 2],
            self.mmap_rowids[o + 3],
            self.mmap_rowids[o + 4],
            self.mmap_rowids[o + 5],
            self.mmap_rowids[o + 6],
            self.mmap_rowids[o + 7],
        ])
    }

    #[inline]
    fn doc_idx_at(&self, vec_idx: usize) -> u32 {
        let o = vec_idx * 4;
        u32::from_le_bytes([
            self.mmap_doc_indices[o],
            self.mmap_doc_indices[o + 1],
            self.mmap_doc_indices[o + 2],
            self.mmap_doc_indices[o + 3],
        ])
    }

    pub fn find_vec_idx_by_rowid(&self, target_rowid: i64) -> Option<usize> {
        let mut lo = 0usize;
        let mut hi = self.manifest.vector_count;
        while lo < hi {
            let mid = lo + (hi - lo) / 2;
            let val = self.rowid_at(mid);
            match val.cmp(&target_rowid) {
                Ordering::Less => lo = mid + 1,
                Ordering::Greater => hi = mid,
                Ordering::Equal => return Some(mid),
            }
        }
        None
    }

    pub fn reconstruct_vector_for_rowid(&self, target_rowid: i64) -> Option<Vec<f32>> {
        let idx = self.find_vec_idx_by_rowid(target_rowid)?;
        let dims = self.manifest.dimensions as usize;
        let stride = stride_int8(dims);
        reconstruct_int8(&self.mmap_int8[idx * stride..(idx + 1) * stride], dims)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn search_by_vector(
        &self,
        query_fp32: &[f32],
        exclude_passage_rowid: Option<i64>,
        exclude_doc_id: Option<&str>,
        config: &SemanticRetrievalConfig,
        limit: usize,
        threshold: f32,
        cancel: Option<&AtomicBool>,
    ) -> Result<Vec<(i64, f64)>, CoreError> {
        self.search_by_vector_profiled(
            query_fp32,
            exclude_passage_rowid,
            exclude_doc_id,
            config,
            limit,
            threshold,
            cancel,
            None,
        )
    }

    /// Profiled hybrid vector search capturing binary scan and INT8 rerank timings.
    #[allow(clippy::too_many_arguments)]
    pub fn search_by_vector_profiled(
        &self,
        query_fp32: &[f32],
        exclude_passage_rowid: Option<i64>,
        exclude_doc_id: Option<&str>,
        config: &SemanticRetrievalConfig,
        limit: usize,
        threshold: f32,
        cancel: Option<&AtomicBool>,
        mut profile: Option<&mut VectorSearchProfile>,
    ) -> Result<Vec<(i64, f64)>, CoreError> {
        let dims = self.manifest.dimensions as usize;
        if query_fp32.len() != dims || query_fp32.iter().any(|v| !v.is_finite()) {
            return Err(CoreError::Validation(
                "Query vector dimensions or finiteness mismatch".into(),
            ));
        }
        let n = self.manifest.vector_count;
        if let Some(p) = profile.as_deref_mut() {
            p.mode = Some(config.mode);
            p.total_vectors = n;
            p.candidate_pool_size = config.candidate_pool_size;
            p.used_hybrid_index = true;
        }
        if n == 0 || limit == 0 {
            return Ok(Vec::new());
        }
        let excluded_vec_idx = exclude_passage_rowid.and_then(|r| self.find_vec_idx_by_rowid(r));
        let excluded_doc_idx = exclude_doc_id.and_then(|d| self.doc_id_to_idx.get(d).copied());

        match config.mode {
            SemanticRetrievalMode::HybridBinaryInt8 => {
                let pool_k = config.candidate_pool_size.max(limit).max(1);
                let stage1_t = profile.is_some().then(std::time::Instant::now);
                let qb = quantize_1bit(query_fp32)?;
                let (qi, q_scale) = quantize_int8(query_fp32)?;
                let b1_stride = stride_1bit(dims);
                let i8_stride = stride_int8(dims);

                let mut cand_heap: BinaryHeap<IntCand> = BinaryHeap::with_capacity(pool_k + 1);
                for i in 0..n {
                    if i.is_multiple_of(CANCEL_CHECK_INTERVAL)
                        && cancel.is_some_and(|c| c.load(AtomicOrdering::Relaxed))
                    {
                        return Err(CoreError::Cancelled);
                    }
                    if Some(i) == excluded_vec_idx {
                        continue;
                    }
                    if excluded_doc_idx.is_some_and(|d| self.doc_idx_at(i) == d) {
                        continue;
                    }
                    let s1 = score_1bit(
                        &qb,
                        &self.mmap_1bit[i * b1_stride..(i + 1) * b1_stride],
                        dims,
                    );
                    let cand = IntCand {
                        vec_idx: i,
                        score: s1,
                    };
                    if cand_heap.len() < pool_k {
                        cand_heap.push(cand);
                    } else if let Some(&worst) = cand_heap.peek() {
                        // Since Ord orders worst at root (worst > better), cand < worst means cand is better.
                        if cand < worst {
                            cand_heap.pop();
                            cand_heap.push(cand);
                        }
                    }
                }

                // Sort candidates by vec_idx ascending for sequential mmap page access during rerank.
                let mut candidates: Vec<usize> = cand_heap.into_iter().map(|c| c.vec_idx).collect();
                candidates.sort_unstable();
                if let Some(p) = profile.as_deref_mut() {
                    p.binary_scan_ms =
                        stage1_t.map_or(0.0, |t| t.elapsed().as_secs_f64() * 1_000.0);
                    p.candidate_pool_size = pool_k;
                    p.binary_candidates_selected = candidates.len();
                }

                let stage2_t = profile.is_some().then(std::time::Instant::now);
                let mut top_heap: BinaryHeap<FloatCand> = BinaryHeap::with_capacity(limit + 1);
                let thresh_f64 = f64::from(threshold);
                for (step, &vec_idx) in candidates.iter().enumerate() {
                    if step.is_multiple_of(CANCEL_CHECK_INTERVAL)
                        && cancel.is_some_and(|c| c.load(AtomicOrdering::Relaxed))
                    {
                        return Err(CoreError::Cancelled);
                    }
                    let score = score_int8(
                        &qi,
                        q_scale,
                        &self.mmap_int8[vec_idx * i8_stride..(vec_idx + 1) * i8_stride],
                        dims,
                    );
                    if !score.is_finite() || score < thresh_f64 {
                        continue;
                    }
                    let cand = FloatCand { vec_idx, score };
                    if top_heap.len() < limit {
                        top_heap.push(cand);
                    } else if let Some(&worst) = top_heap.peek() {
                        if cand < worst {
                            top_heap.pop();
                            top_heap.push(cand);
                        }
                    }
                }

                let mut ranked: Vec<FloatCand> = top_heap.into_vec();
                ranked.sort_by(|a, b| {
                    b.score
                        .total_cmp(&a.score)
                        .then_with(|| a.vec_idx.cmp(&b.vec_idx))
                });
                if let Some(p) = profile.as_deref_mut() {
                    p.int8_rerank_ms =
                        stage2_t.map_or(0.0, |t| t.elapsed().as_secs_f64() * 1_000.0);
                }
                Ok(ranked
                    .into_iter()
                    .map(|c| (self.rowid_at(c.vec_idx), c.score))
                    .collect())
            }
            SemanticRetrievalMode::Int8Exact => {
                let stage_t = profile.is_some().then(std::time::Instant::now);
                let (qi, q_scale) = quantize_int8(query_fp32)?;
                let i8_stride = stride_int8(dims);
                let thresh_f64 = f64::from(threshold);
                let mut top_heap: BinaryHeap<FloatCand> = BinaryHeap::with_capacity(limit + 1);
                for i in 0..n {
                    if i.is_multiple_of(CANCEL_CHECK_INTERVAL)
                        && cancel.is_some_and(|c| c.load(AtomicOrdering::Relaxed))
                    {
                        return Err(CoreError::Cancelled);
                    }
                    if Some(i) == excluded_vec_idx {
                        continue;
                    }
                    if excluded_doc_idx.is_some_and(|d| self.doc_idx_at(i) == d) {
                        continue;
                    }
                    let score = score_int8(
                        &qi,
                        q_scale,
                        &self.mmap_int8[i * i8_stride..(i + 1) * i8_stride],
                        dims,
                    );
                    if !score.is_finite() || score < thresh_f64 {
                        continue;
                    }
                    let cand = FloatCand { vec_idx: i, score };
                    if top_heap.len() < limit {
                        top_heap.push(cand);
                    } else if let Some(&worst) = top_heap.peek() {
                        if cand < worst {
                            top_heap.pop();
                            top_heap.push(cand);
                        }
                    }
                }
                let mut ranked: Vec<FloatCand> = top_heap.into_vec();
                ranked.sort_by(|a, b| {
                    b.score
                        .total_cmp(&a.score)
                        .then_with(|| a.vec_idx.cmp(&b.vec_idx))
                });
                if let Some(p) = profile.as_deref_mut() {
                    p.int8_rerank_ms = stage_t.map_or(0.0, |t| t.elapsed().as_secs_f64() * 1_000.0);
                }
                Ok(ranked
                    .into_iter()
                    .map(|c| (self.rowid_at(c.vec_idx), c.score))
                    .collect())
            }
            SemanticRetrievalMode::BinaryOnly => {
                let stage_t = profile.is_some().then(std::time::Instant::now);
                let qb = quantize_1bit(query_fp32)?;
                let b1_stride = stride_1bit(dims);
                let mut top_heap: BinaryHeap<IntCand> = BinaryHeap::with_capacity(limit + 1);
                for i in 0..n {
                    if i.is_multiple_of(CANCEL_CHECK_INTERVAL)
                        && cancel.is_some_and(|c| c.load(AtomicOrdering::Relaxed))
                    {
                        return Err(CoreError::Cancelled);
                    }
                    if Some(i) == excluded_vec_idx {
                        continue;
                    }
                    if excluded_doc_idx.is_some_and(|d| self.doc_idx_at(i) == d) {
                        continue;
                    }
                    let s1 = score_1bit(
                        &qb,
                        &self.mmap_1bit[i * b1_stride..(i + 1) * b1_stride],
                        dims,
                    );
                    let approx = f64::from(s1) / (dims as f64);
                    if approx < f64::from(threshold) {
                        continue;
                    }
                    let cand = IntCand {
                        vec_idx: i,
                        score: s1,
                    };
                    if top_heap.len() < limit {
                        top_heap.push(cand);
                    } else if let Some(&worst) = top_heap.peek() {
                        if cand < worst {
                            top_heap.pop();
                            top_heap.push(cand);
                        }
                    }
                }
                let mut ranked: Vec<IntCand> = top_heap.into_vec();
                ranked.sort_by(|a, b| {
                    b.score
                        .cmp(&a.score)
                        .then_with(|| a.vec_idx.cmp(&b.vec_idx))
                });
                if let Some(p) = profile {
                    p.binary_scan_ms = stage_t.map_or(0.0, |t| t.elapsed().as_secs_f64() * 1_000.0);
                    p.binary_candidates_selected = ranked.len();
                }
                Ok(ranked
                    .into_iter()
                    .map(|c| {
                        (
                            self.rowid_at(c.vec_idx),
                            (f64::from(c.score) / (dims as f64)).clamp(-1.0, 1.0),
                        )
                    })
                    .collect())
            }
            SemanticRetrievalMode::Fp32Exact => Err(CoreError::Validation(
                "HybridVectorIndex does not serve Fp32Exact mode".into(),
            )),
        }
    }

    /// Return the top-K binary candidate rowids for benchmarking candidate recall@K.
    pub fn binary_candidates(
        &self,
        query_fp32: &[f32],
        exclude_passage_rowid: Option<i64>,
        exclude_doc_id: Option<&str>,
        candidate_k: usize,
    ) -> Result<Vec<i64>, CoreError> {
        let dims = self.manifest.dimensions as usize;
        if query_fp32.len() != dims || query_fp32.iter().any(|v| !v.is_finite()) {
            return Err(CoreError::Validation(
                "Query vector dimensions or finiteness mismatch".into(),
            ));
        }
        let n = self.manifest.vector_count;
        let k = candidate_k.max(1);
        let excluded_vec_idx = exclude_passage_rowid.and_then(|r| self.find_vec_idx_by_rowid(r));
        let excluded_doc_idx = exclude_doc_id.and_then(|d| self.doc_id_to_idx.get(d).copied());
        let qb = quantize_1bit(query_fp32)?;
        let b1_stride = stride_1bit(dims);
        let mut cand_heap: BinaryHeap<IntCand> = BinaryHeap::with_capacity(k + 1);
        for i in 0..n {
            if Some(i) == excluded_vec_idx {
                continue;
            }
            if excluded_doc_idx.is_some_and(|d| self.doc_idx_at(i) == d) {
                continue;
            }
            let s1 = score_1bit(
                &qb,
                &self.mmap_1bit[i * b1_stride..(i + 1) * b1_stride],
                dims,
            );
            let cand = IntCand {
                vec_idx: i,
                score: s1,
            };
            if cand_heap.len() < k {
                cand_heap.push(cand);
            } else if let Some(&worst) = cand_heap.peek() {
                if cand < worst {
                    cand_heap.pop();
                    cand_heap.push(cand);
                }
            }
        }
        let mut sorted: Vec<IntCand> = cand_heap.into_vec();
        sorted.sort_by(|a, b| {
            b.score
                .cmp(&a.score)
                .then_with(|| a.vec_idx.cmp(&b.vec_idx))
        });
        Ok(sorted
            .into_iter()
            .map(|c| self.rowid_at(c.vec_idx))
            .collect())
    }
}

fn decode_documents(bytes: &[u8], expected_count: usize) -> Option<HashMap<String, u32>> {
    let mut pos = 0usize;
    let mut map = HashMap::with_capacity(expected_count);
    for idx in 0..expected_count {
        if pos + 4 > bytes.len() {
            return None;
        }
        let len = u32::from_le_bytes([bytes[pos], bytes[pos + 1], bytes[pos + 2], bytes[pos + 3]])
            as usize;
        pos += 4;
        if pos + len > bytes.len() {
            return None;
        }
        let doc_id = std::str::from_utf8(&bytes[pos..pos + len]).ok()?.to_owned();
        pos += len;
        if map.insert(doc_id, idx as u32).is_some() {
            return None;
        }
    }
    if pos != bytes.len() {
        return None;
    }
    Some(map)
}

pub fn build_hybrid_index_from_db(
    conn: &Connection,
    sidecar_dir: &Path,
    model: &SemanticModel,
    embedding_version: u32,
    vectors_revision: u64,
    cancel: Option<&AtomicBool>,
) -> Result<HybridIndexStats, CoreError> {
    fs::create_dir_all(sidecar_dir)?;
    let _build_lock = acquire_sidecar_build_lock(sidecar_dir)?;

    let prev_gen: u64 = fs::read(sidecar_dir.join("manifest.json"))
        .ok()
        .and_then(|b| serde_json::from_slice::<HybridIndexManifest>(&b).ok())
        .map(|m| m.generation)
        .unwrap_or(0);
    let mut next_gen = prev_gen.saturating_add(1).max(1);
    while sidecar_dir.join(format!("gen_{next_gen}")).exists() {
        next_gen = next_gen
            .checked_add(1)
            .ok_or_else(|| CoreError::Processing("Hybrid index generation overflow".into()))?;
    }

    let seq = STAGING_SEQ.fetch_add(1, AtomicOrdering::Relaxed);
    let staging_name = format!(
        "staging_{}_{}_{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0),
        seq,
    );
    let staging_dir = sidecar_dir.join(staging_name);
    fs::create_dir_all(&staging_dir)?;
    let mut staging_guard = StagingCleanup(Some(staging_dir.clone()));

    let p_1bit = staging_dir.join("vectors_1bit.bin");
    let p_int8 = staging_dir.join("vectors_int8.bin");
    let p_rowids = staging_dir.join("passage_rowids.bin");
    let p_doc_idx = staging_dir.join("doc_indices.bin");
    let p_docs = staging_dir.join("documents.bin");

    let mut w_1bit = BufWriter::new(File::create(&p_1bit)?);
    let mut w_int8 = BufWriter::new(File::create(&p_int8)?);
    let mut w_rowids = BufWriter::new(File::create(&p_rowids)?);
    let mut w_doc_idx = BufWriter::new(File::create(&p_doc_idx)?);

    let mut h_1bit = crc32fast::Hasher::new();
    let mut h_int8 = crc32fast::Hasher::new();
    let mut h_rowids = crc32fast::Hasher::new();
    let mut h_doc_idx = crc32fast::Hasher::new();

    let dims = model.dimensions as usize;
    let expected_blob_len = dims * 4;
    let mut stmt = conn.prepare(
        "SELECT p.rowid, e.document_id, v.vector_blob, v.checksum
         FROM semantic_vectors v
         JOIN passages p ON p.id = v.passage_id
         JOIN document_editions e ON e.id = p.edition_id
         WHERE v.fingerprint = ?1 AND v.dimensions = ?2 AND v.embedding_version = ?3
         ORDER BY p.rowid ASC",
    )?;
    let mut rows = stmt.query(params![
        model.fingerprint,
        model.dimensions,
        embedding_version
    ])?;

    let mut doc_map: HashMap<String, u32> = HashMap::new();
    let mut docs_ordered: Vec<String> = Vec::new();
    let mut vector_count = 0usize;
    let mut tmp_1bit = Vec::with_capacity(stride_1bit(dims));
    let mut tmp_int8 = Vec::with_capacity(stride_int8(dims));
    let mut f32_buf = vec![0.0_f32; dims];

    while let Some(row) = rows.next()? {
        if vector_count.is_multiple_of(CANCEL_CHECK_INTERVAL)
            && cancel.is_some_and(|c| c.load(AtomicOrdering::Relaxed))
        {
            return Err(CoreError::Cancelled);
        }
        let passage_rowid: i64 = row.get(0)?;
        let doc_id: String = row.get(1)?;
        let blob = row.get_ref(2)?.as_blob().map_err(|e| {
            rusqlite::Error::FromSqlConversionFailure(2, rusqlite::types::Type::Blob, Box::new(e))
        })?;
        let checksum: u32 = row.get(3)?;
        if blob.len() != expected_blob_len || crc32fast::hash(blob) != checksum {
            return Err(CoreError::Validation(format!(
                "Corrupt semantic vector encountered at passage rowid {passage_rowid}; run repair before rebuilding hybrid index"
            )));
        }
        for (dst, chunk) in f32_buf.iter_mut().zip(blob.chunks_exact(4)) {
            let v = f32::from_le_bytes([chunk[0], chunk[1], chunk[2], chunk[3]]);
            if !v.is_finite() {
                return Err(CoreError::Validation(format!(
                    "Non-finite vector component at passage rowid {passage_rowid}"
                )));
            }
            *dst = v;
        }
        tmp_1bit.clear();
        quantize_1bit_bytes(&f32_buf, &mut tmp_1bit)?;
        tmp_int8.clear();
        quantize_int8_bytes(&f32_buf, &mut tmp_int8)?;

        let doc_idx = if let Some(&existing) = doc_map.get(&doc_id) {
            existing
        } else {
            let next_idx = u32::try_from(docs_ordered.len()).map_err(|_| {
                CoreError::Validation("Document count exceeds u32 index capacity".into())
            })?;
            doc_map.insert(doc_id.clone(), next_idx);
            docs_ordered.push(doc_id);
            next_idx
        };

        let rowid_bytes = passage_rowid.to_le_bytes();
        let doc_idx_bytes = doc_idx.to_le_bytes();

        w_1bit.write_all(&tmp_1bit)?;
        h_1bit.update(&tmp_1bit);

        w_int8.write_all(&tmp_int8)?;
        h_int8.update(&tmp_int8);

        w_rowids.write_all(&rowid_bytes)?;
        h_rowids.update(&rowid_bytes);

        w_doc_idx.write_all(&doc_idx_bytes)?;
        h_doc_idx.update(&doc_idx_bytes);

        vector_count += 1;
    }

    let mut docs_bytes = Vec::new();
    for doc_id in &docs_ordered {
        let len = u32::try_from(doc_id.len())
            .map_err(|_| CoreError::Validation("Document ID too long".into()))?;
        docs_bytes.extend_from_slice(&len.to_le_bytes());
        docs_bytes.extend_from_slice(doc_id.as_bytes());
    }
    let crc32_documents = crc32fast::hash(&docs_bytes);
    {
        let mut f = File::create(&p_docs)?;
        f.write_all(&docs_bytes)?;
        f.sync_all()?;
    }

    let flush_sync = |mut w: BufWriter<File>| -> Result<(), CoreError> {
        w.flush()?;
        w.into_inner()
            .map_err(|e| CoreError::Io(e.into_error()))?
            .sync_all()?;
        Ok(())
    };
    flush_sync(w_1bit)?;
    flush_sync(w_int8)?;
    flush_sync(w_rowids)?;
    flush_sync(w_doc_idx)?;

    let bit1_bytes = fs::metadata(&p_1bit)?.len();
    let int8_bytes = fs::metadata(&p_int8)?.len();
    let rowids_bytes = fs::metadata(&p_rowids)?.len();
    let doc_idx_bytes = fs::metadata(&p_doc_idx)?.len();
    let docs_file_bytes = fs::metadata(&p_docs)?.len();

    let manifest = HybridIndexManifest {
        format_version: HYBRID_INDEX_FORMAT_VERSION,
        model_id: model.model_id.clone(),
        model_version: model.model_version.clone(),
        fingerprint: model.fingerprint.clone(),
        dimensions: model.dimensions,
        embedding_version,
        pooling: "mean".into(),
        normalization: "l2".into(),
        vectors_revision,
        generation: next_gen,
        vector_count,
        document_count: docs_ordered.len(),
        crc32_1bit: h_1bit.finalize(),
        crc32_int8: h_int8.finalize(),
        crc32_rowids: h_rowids.finalize(),
        crc32_doc_indices: h_doc_idx.finalize(),
        crc32_documents,
    };

    let final_gen_dir = sidecar_dir.join(format!("gen_{next_gen}"));
    if final_gen_dir.exists() {
        fs::remove_dir_all(&final_gen_dir)?;
    }
    fs::rename(&staging_dir, &final_gen_dir)?;
    staging_guard.0 = None;

    let manifest_tmp =
        sidecar_dir.join(format!("manifest.json.tmp.{}.{}", std::process::id(), seq));
    let manifest_json =
        serde_json::to_vec_pretty(&manifest).map_err(|e| CoreError::Processing(e.to_string()))?;
    {
        let mut f = OpenOptions::new()
            .create(true)
            .write(true)
            .truncate(true)
            .open(&manifest_tmp)?;
        f.write_all(&manifest_json)?;
        f.sync_all()?;
    }
    fs::rename(&manifest_tmp, sidecar_dir.join("manifest.json"))?;

    // Clean up any old generations and orphaned staging directories.
    if let Ok(entries) = fs::read_dir(sidecar_dir) {
        let keep_dir = format!("gen_{next_gen}");
        for entry in entries.flatten() {
            let name = entry.file_name();
            let name_str = name.to_string_lossy();
            if (name_str.starts_with("gen_") && name_str != keep_dir)
                || name_str.starts_with("staging_")
                || name_str.starts_with("manifest.json.tmp.")
            {
                let _ = fs::remove_dir_all(entry.path());
                let _ = fs::remove_file(entry.path());
            }
        }
    }

    Ok(HybridIndexStats {
        generation: next_gen,
        vectors_revision,
        vector_count,
        document_count: docs_ordered.len(),
        dimensions: model.dimensions,
        bit1_bytes,
        int8_bytes,
        metadata_bytes: rowids_bytes + doc_idx_bytes + docs_file_bytes + manifest_json.len() as u64,
    })
}
