//! UniFFI bindings for CLDR speech normalization and Penn Treebank POS tagging.

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SpeechNormalizationSpanRecord {
    pub original_start_utf16: u32,
    pub original_end_utf16: u32,
    pub spoken: String,
    pub class_name: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SpeechPosTokenRecord {
    pub text: String,
    pub pos: String,
    pub start_utf16: u32,
    pub end_utf16: u32,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PreparedSpeechAnalysisRecord {
    pub spoken_spans: Vec<SpeechNormalizationSpanRecord>,
    pub pos_tokens: Vec<SpeechPosTokenRecord>,
}

#[uniffi::export]
pub fn prepare_speech_analysis(text: String) -> PreparedSpeechAnalysisRecord {
    let analysis = entangle_core::prepare_speech_analysis(&text);
    PreparedSpeechAnalysisRecord {
        spoken_spans: analysis
            .spoken_spans
            .into_iter()
            .map(|span| SpeechNormalizationSpanRecord {
                original_start_utf16: span.original_start_utf16,
                original_end_utf16: span.original_end_utf16,
                spoken: span.spoken,
                class_name: span.class_name,
            })
            .collect(),
        pos_tokens: analysis
            .pos_tokens
            .into_iter()
            .map(|tok| SpeechPosTokenRecord {
                text: tok.text,
                pos: tok.pos,
                start_utf16: tok.start_utf16,
                end_utf16: tok.end_utf16,
            })
            .collect(),
    }
}

use entangle_inference::kokoro::{warmup_g2p, KokoroEpMode, KokoroError, KokoroSession};
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum KokoroRuntimeError {
    #[error("{detail}")]
    Tts { detail: String },
}

impl From<KokoroError> for KokoroRuntimeError {
    fn from(error: KokoroError) -> Self {
        Self::Tts {
            detail: error.to_string(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct KokoroVoiceRecord {
    pub id: String,
    pub display_name: String,
    pub locale: String,
    pub is_british: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct KokoroWordTimingRecord {
    pub word: String,
    pub spoken_start_utf16: u32,
    pub spoken_end_utf16: u32,
    pub start_sec: f32,
    pub end_sec: f32,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct KokoroSynthOutputRecord {
    pub pcm_f32_le: Vec<u8>,
    pub sample_rate_hz: u32,
    pub word_timings: Vec<KokoroWordTimingRecord>,
    pub phoneme_count: u32,
    pub infer_ms: u64,
    pub has_pred_dur: bool,
}

struct CachedKokoro {
    bundle_dir: PathBuf,
    threads: usize,
    ep_mode: KokoroEpMode,
    max_chunk_tokens: usize,
    session: KokoroSession,
}

fn kokoro_cache() -> &'static Mutex<Option<CachedKokoro>> {
    static CACHE: OnceLock<Mutex<Option<CachedKokoro>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(None))
}

#[uniffi::export]
pub fn kokoro_onnx_warmup_g2p(is_british: bool) {
    warmup_g2p(is_british);
}

#[uniffi::export]
pub fn kokoro_onnx_initialize(
    bundle_dir: String,
    threads: u32,
) -> Result<Vec<KokoroVoiceRecord>, KokoroRuntimeError> {
    kokoro_onnx_initialize_tuned(bundle_dir, threads, "xnnpack".into(), 460)
}

#[uniffi::export]
pub fn kokoro_onnx_initialize_tuned(
    bundle_dir: String,
    threads: u32,
    ep_mode: String,
    max_chunk_tokens: u32,
) -> Result<Vec<KokoroVoiceRecord>, KokoroRuntimeError> {
    let dir = PathBuf::from(bundle_dir);
    let clamped_threads = (threads as usize).clamp(1, 6);
    let parsed_ep = KokoroEpMode::parse(&ep_mode);
    let chunk_budget = (max_chunk_tokens as usize).clamp(60, 510);
    let mut guard = kokoro_cache().lock().map_err(|_| KokoroRuntimeError::Tts {
        detail: "Kokoro session lock poisoned".into(),
    })?;
    let reuse = guard.as_ref().is_some_and(|c| {
        c.bundle_dir == dir
            && c.threads == clamped_threads
            && c.ep_mode == parsed_ep
            && c.max_chunk_tokens == chunk_budget
    });
    if !reuse {
        *guard = None;
        let session =
            KokoroSession::load_with_options(&dir, clamped_threads, parsed_ep, chunk_budget)?;
        *guard = Some(CachedKokoro {
            bundle_dir: dir,
            threads: clamped_threads,
            ep_mode: parsed_ep,
            max_chunk_tokens: chunk_budget,
            session,
        });
    }
    let voices = guard
        .as_ref()
        .expect("cached Kokoro session")
        .session
        .list_voices()
        .into_iter()
        .map(|v| KokoroVoiceRecord {
            id: v.id,
            display_name: v.display_name,
            locale: v.locale,
            is_british: v.is_british,
        })
        .collect();
    Ok(voices)
}

#[uniffi::export]
pub fn kokoro_onnx_synthesize(
    text: String,
    voice_id: String,
    blend_voice_id: Option<String>,
    blend_alpha: f32,
    speed: f32,
) -> Result<KokoroSynthOutputRecord, KokoroRuntimeError> {
    let guard = kokoro_cache().lock().map_err(|_| KokoroRuntimeError::Tts {
        detail: "Kokoro session lock poisoned".into(),
    })?;
    let cached = guard.as_ref().ok_or_else(|| KokoroRuntimeError::Tts {
        detail: "Kokoro ONNX session is not initialized".into(),
    })?;
    let out = cached.session.synthesize(
        &text,
        &voice_id,
        blend_voice_id.as_deref(),
        blend_alpha,
        speed,
    )?;
    let mut pcm_bytes = Vec::with_capacity(out.samples.len() * 4);
    for sample in out.samples {
        pcm_bytes.extend_from_slice(&sample.to_le_bytes());
    }
    Ok(KokoroSynthOutputRecord {
        pcm_f32_le: pcm_bytes,
        sample_rate_hz: out.sample_rate_hz,
        word_timings: out
            .word_timings
            .into_iter()
            .map(|w| KokoroWordTimingRecord {
                word: w.word,
                spoken_start_utf16: w.spoken_start_utf16,
                spoken_end_utf16: w.spoken_end_utf16,
                start_sec: w.start_sec,
                end_sec: w.end_sec,
            })
            .collect(),
        phoneme_count: out.phoneme_count,
        infer_ms: out.infer_ms,
        has_pred_dur: cached.session.has_pred_dur(),
    })
}

#[uniffi::export]
pub fn kokoro_onnx_unload() {
    if let Ok(mut guard) = kokoro_cache().lock() {
        *guard = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn binding_exports_utf16_spans_and_pos_tokens() {
        let out = prepare_speech_analysis(
            "Pure H₂O costs $5.00 🔬 while they have read the report.".to_string(),
        );
        assert!(out.spoken_spans.iter().any(|s| s.spoken == "H two O"));
        assert!(out.spoken_spans.iter().any(|s| s.spoken == "five dollars"));
        assert!(out
            .pos_tokens
            .iter()
            .any(|t| t.text == "read" && t.pos == "VBN"));
    }
}
