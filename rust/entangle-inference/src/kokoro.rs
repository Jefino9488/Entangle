//! On-device Kokoro-82M INT8 ONNX synthesis backed by `misaki-rs` G2P and `ort`.

use crate::embedding::EmbeddingError;
use crate::ort_runtime::shared_ort_environment;
use misaki_rs::fallback::{Fallback, FallbackError};
use misaki_rs::{Language, MToken, G2P};
use ort::ep;
use ort::session::Session;
use ort::value::TensorRef;
use serde::Deserialize;
use std::collections::{BTreeMap, HashMap};
use std::fs::File;
use std::io::Read;
use std::num::NonZeroUsize;
use std::path::{Path, PathBuf};
use std::sync::{Mutex, OnceLock};
use std::time::Instant;

pub const KOKORO_SAMPLE_RATE_HZ: u32 = 24_000;
const STYLE_DIM: usize = 256;
const MAX_PHONEME_TOKENS: usize = 510;
const MAX_SAFE_CHUNK_TOKENS: usize = 460;
const TRAILING_OVERSHOOT_KEEP_SAMPLES: usize = 1_440; // 60 ms @ 24 kHz
const SILENCE_AMP_THRESHOLD: f32 = 0.0012;

#[derive(Debug, thiserror::Error)]
pub enum KokoroError {
    #[error("Kokoro bundle IO error: {0}")]
    Io(#[from] std::io::Error),
    #[error("Invalid Kokoro bundle: {0}")]
    InvalidBundle(String),
    #[error("Kokoro G2P error: {0}")]
    G2p(String),
    #[error("Kokoro ONNX runtime error: {0}")]
    Runtime(String),
}

impl From<EmbeddingError> for KokoroError {
    fn from(value: EmbeddingError) -> Self {
        Self::Runtime(value.to_string())
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct KokoroVoiceInfo {
    pub id: String,
    pub display_name: String,
    pub locale: String,
    pub is_british: bool,
}

#[derive(Debug, Clone, PartialEq)]
pub struct KokoroWordTiming {
    pub word: String,
    pub spoken_start_utf16: u32,
    pub spoken_end_utf16: u32,
    pub start_sec: f32,
    pub end_sec: f32,
}

#[derive(Debug, Clone)]
pub struct KokoroSynthOutput {
    pub samples: Vec<f32>,
    pub sample_rate_hz: u32,
    pub word_timings: Vec<KokoroWordTiming>,
    pub phoneme_count: u32,
    pub infer_ms: u64,
}

#[derive(Deserialize)]
struct TokenizerFile {
    model: TokenizerModel,
}

#[derive(Deserialize)]
struct TokenizerModel {
    vocab: HashMap<String, i64>,
}

/// Pure-Rust rule-based English grapheme-to-Misaki-IPA fallback for OOV proper nouns and technical terms.
/// Avoids any GPL `espeak-ng` runtime dependency while keeping rare book terms pronounceable.
struct EnglishOovFallback {
    british: bool,
}

impl EnglishOovFallback {
    fn new(british: bool) -> Self {
        Self { british }
    }
}

impl Fallback for EnglishOovFallback {
    fn phonemize(&self, word: &str) -> Result<String, FallbackError> {
        let letters: Vec<char> = word.chars().filter(|c| c.is_ascii_alphabetic()).collect();
        if letters.is_empty() {
            return Err(FallbackError::NoPhonemes {
                word: word.to_string(),
            });
        }
        // Speak short all-caps acronyms (2..=5 letters) by letter name.
        if (2..=5).contains(&letters.len()) && letters.iter().all(|c| c.is_ascii_uppercase()) {
            let mut out = String::new();
            for ch in letters {
                out.push_str(letter_name_ipa(ch));
            }
            return Ok(out);
        }

        let lower: String = letters.iter().map(|c| c.to_ascii_lowercase()).collect();
        let bytes = lower.as_bytes();
        let mut ipa = String::with_capacity(bytes.len() * 2);
        let mut i = 0usize;
        let has_magic_e = bytes.len() >= 4
            && bytes.ends_with(b"e")
            && !matches!(
                bytes[bytes.len() - 2],
                b'a' | b'e' | b'i' | b'o' | b'u' | b'y'
            );

        while i < bytes.len() {
            let rem = &bytes[i..];
            // Multi-letter suffixes and clusters
            if rem.starts_with(b"tion") {
                ipa.push_str("ʃən");
                i += 4;
                continue;
            }
            if rem.starts_with(b"sion") {
                ipa.push_str("ʒən");
                i += 4;
                continue;
            }
            if rem.starts_with(b"ture") {
                ipa.push_str("ʧəɹ");
                i += 4;
                continue;
            }
            if rem.starts_with(b"ough") {
                ipa.push('O');
                i += 4;
                continue;
            }
            if rem.starts_with(b"ight") {
                ipa.push_str("It");
                i += 4;
                continue;
            }
            if rem.starts_with(b"ph") {
                ipa.push('f');
                i += 2;
                continue;
            }
            if rem.starts_with(b"sh") {
                ipa.push('ʃ');
                i += 2;
                continue;
            }
            if rem.starts_with(b"ch") {
                ipa.push('ʧ');
                i += 2;
                continue;
            }
            if rem.starts_with(b"th") {
                ipa.push('θ');
                i += 2;
                continue;
            }
            if rem.starts_with(b"qu") {
                ipa.push_str("kw");
                i += 2;
                continue;
            }
            if rem.starts_with(b"ng") {
                ipa.push('ŋ');
                i += 2;
                continue;
            }
            if rem.starts_with(b"wh") {
                ipa.push('w');
                i += 2;
                continue;
            }
            if rem.starts_with(b"ck") {
                ipa.push('k');
                i += 2;
                continue;
            }
            // Vowel digraphs & r-controlled vowels
            if rem.starts_with(b"ee") || rem.starts_with(b"ea") || rem.starts_with(b"ie") {
                ipa.push('i');
                i += 2;
                continue;
            }
            if rem.starts_with(b"oo") {
                ipa.push('u');
                i += 2;
                continue;
            }
            if rem.starts_with(b"ai") || rem.starts_with(b"ay") || rem.starts_with(b"ei") {
                ipa.push('A');
                i += 2;
                continue;
            }
            if rem.starts_with(b"oi") || rem.starts_with(b"oy") {
                ipa.push('Y');
                i += 2;
                continue;
            }
            if rem.starts_with(b"ou") || rem.starts_with(b"ow") {
                ipa.push('W');
                i += 2;
                continue;
            }
            if rem.starts_with(b"au") || rem.starts_with(b"aw") {
                ipa.push('ɔ');
                i += 2;
                continue;
            }
            if rem.starts_with(b"oa") {
                ipa.push(if self.british { 'Q' } else { 'O' });
                i += 2;
                continue;
            }
            if rem.starts_with(b"er") || rem.starts_with(b"ir") || rem.starts_with(b"ur") {
                ipa.push_str(if self.british { "ɜ" } else { "ɜɹ" });
                i += 2;
                continue;
            }
            if rem.starts_with(b"ar") {
                ipa.push_str(if self.british { "ɑ" } else { "ɑɹ" });
                i += 2;
                continue;
            }
            if rem.starts_with(b"or") {
                ipa.push_str(if self.british { "ɔ" } else { "ɔɹ" });
                i += 2;
                continue;
            }

            let next = bytes.get(i + 1).copied();
            let is_silent_final_e = has_magic_e && i == bytes.len() - 1;
            let magic_syllable = has_magic_e && i + 3 == bytes.len();
            match bytes[i] {
                b'a' => {
                    if magic_syllable {
                        ipa.push('A');
                    } else if i > 0 && bytes.len() >= 6 && i >= bytes.len() / 2 {
                        ipa.push('ə');
                    } else {
                        ipa.push('æ');
                    }
                }
                b'e' => {
                    if is_silent_final_e {
                        // Silent final e after consonant
                    } else if i == bytes.len() - 1 {
                        ipa.push('i');
                    } else {
                        ipa.push('ɛ');
                    }
                }
                b'i' => ipa.push(if magic_syllable { 'I' } else { 'ɪ' }),
                b'o' => ipa.push(if magic_syllable {
                    if self.british {
                        'Q'
                    } else {
                        'O'
                    }
                } else if self.british {
                    'ɒ'
                } else {
                    'ɑ'
                }),
                b'u' => ipa.push_str(if magic_syllable { "ju" } else { "ʌ" }),
                b'y' => ipa.push(if i == 0 {
                    'j'
                } else if i == bytes.len() - 1 {
                    'i'
                } else {
                    'ɪ'
                }),
                b'b' => ipa.push('b'),
                b'c' => ipa.push(if matches!(next, Some(b'e' | b'i' | b'y')) {
                    's'
                } else {
                    'k'
                }),
                b'd' => ipa.push('d'),
                b'f' => ipa.push('f'),
                b'g' => {
                    if matches!(next, Some(b'e' | b'i' | b'y')) && i > 0 {
                        ipa.push('ʤ');
                    } else {
                        ipa.push('ɡ');
                    }
                }
                b'h' => ipa.push('h'),
                b'j' => ipa.push('ʤ'),
                b'k' => ipa.push('k'),
                b'l' => ipa.push('l'),
                b'm' => ipa.push('m'),
                b'n' => ipa.push('n'),
                b'p' => ipa.push('p'),
                b'q' => ipa.push('k'),
                b'r' => ipa.push('ɹ'),
                b's' => ipa.push('s'),
                b't' => ipa.push('t'),
                b'v' => ipa.push('v'),
                b'w' => ipa.push('w'),
                b'x' => ipa.push_str("ks"),
                b'z' => ipa.push('z'),
                _ => {}
            }
            // Collapse accidental doubled identical consonants ("tt" -> "t").
            if next == Some(bytes[i]) && !matches!(bytes[i], b'a' | b'e' | b'i' | b'o' | b'u') {
                i += 2;
            } else {
                i += 1;
            }
        }

        if ipa.is_empty() {
            return Err(FallbackError::NoPhonemes {
                word: word.to_string(),
            });
        }
        // Prefix primary stress so Kokoro gives OOV proper nouns natural stress instead of flat delivery.
        Ok(format!("ˈ{ipa}"))
    }
}

fn letter_name_ipa(ch: char) -> &'static str {
    match ch.to_ascii_uppercase() {
        'A' => "ˈA",
        'B' => "bˈi",
        'C' => "sˈi",
        'D' => "dˈi",
        'E' => "ˈi",
        'F' => "ˈɛf",
        'G' => "ʤˈi",
        'H' => "ˈAʧ",
        'I' => "ˈI",
        'J' => "ʤˈA",
        'K' => "kˈA",
        'L' => "ˈɛl",
        'M' => "ˈɛm",
        'N' => "ˈɛn",
        'O' => "ˈO",
        'P' => "pˈi",
        'Q' => "kjˈu",
        'R' => "ˈɑɹ",
        'S' => "ˈɛs",
        'T' => "tˈi",
        'U' => "jˈu",
        'V' => "vˈi",
        'W' => "dˈʌbᵊlju",
        'X' => "ˈɛks",
        'Y' => "wˈI",
        'Z' => "zˈi",
        _ => "",
    }
}

fn g2p_us() -> &'static G2P {
    static US: OnceLock<G2P> = OnceLock::new();
    US.get_or_init(|| {
        G2P::with_fallback(
            Language::EnglishUS,
            Some(Box::new(EnglishOovFallback::new(false))),
        )
    })
}

fn g2p_gb() -> &'static G2P {
    static GB: OnceLock<G2P> = OnceLock::new();
    GB.get_or_init(|| {
        G2P::with_fallback(
            Language::EnglishGB,
            Some(Box::new(EnglishOovFallback::new(true))),
        )
    })
}

/// Maps Kokoro phoneme symbols from `tokenizer.json` to integer token IDs.
#[derive(Clone)]
pub struct KokoroVocab {
    char_to_id: HashMap<char, i64>,
}

impl KokoroVocab {
    pub fn from_tokenizer_json(bytes: &[u8]) -> Result<Self, KokoroError> {
        let parsed: TokenizerFile = serde_json::from_slice(bytes)
            .map_err(|e| KokoroError::InvalidBundle(format!("invalid tokenizer.json: {e}")))?;
        let mut char_to_id = HashMap::with_capacity(parsed.model.vocab.len());
        for (k, v) in parsed.model.vocab {
            let mut chars = k.chars();
            if let (Some(ch), None) = (chars.next(), chars.next()) {
                char_to_id.insert(ch, v);
            }
        }
        if !char_to_id.contains_key(&' ') || !char_to_id.contains_key(&'$') {
            return Err(KokoroError::InvalidBundle(
                "tokenizer.json missing required Kokoro entries".into(),
            ));
        }
        Ok(Self { char_to_id })
    }

    pub fn encode_phonemes(&self, phonemes: &str) -> Vec<i64> {
        phonemes
            .chars()
            .filter_map(|c| self.char_to_id.get(&c).copied())
            .collect()
    }
}

/// Parses `[N, 1, 256]` little-endian float32 voice style matrices (`voices/<id>.bin`) and supports blending.
#[derive(Clone)]
pub struct KokoroStyleTable {
    vectors: Vec<[f32; STYLE_DIM]>,
}

impl KokoroStyleTable {
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, KokoroError> {
        let stride = STYLE_DIM * std::mem::size_of::<f32>();
        if bytes.is_empty() || !bytes.len().is_multiple_of(stride) {
            return Err(KokoroError::InvalidBundle(format!(
                "invalid voice bin size {} bytes",
                bytes.len()
            )));
        }
        let rows = bytes.len() / stride;
        let mut vectors = Vec::with_capacity(rows);
        for chunk in bytes.chunks_exact(stride) {
            let mut row = [0_f32; STYLE_DIM];
            for (dst, raw) in row.iter_mut().zip(chunk.chunks_exact(4)) {
                let val = f32::from_le_bytes([raw[0], raw[1], raw[2], raw[3]]);
                if !val.is_finite() {
                    return Err(KokoroError::InvalidBundle(
                        "voice embedding contains non-finite float".into(),
                    ));
                }
                *dst = val;
            }
            vectors.push(row);
        }
        Ok(Self { vectors })
    }

    pub fn vector_for_token_count(&self, phoneme_len: usize) -> [f32; STYLE_DIM] {
        let idx = phoneme_len.min(self.vectors.len().saturating_sub(1));
        self.vectors[idx]
    }
}

pub fn blend_style_vectors(
    primary: &[f32; STYLE_DIM],
    secondary: Option<&[f32; STYLE_DIM]>,
    blend_alpha: f32,
) -> [f32; STYLE_DIM] {
    let Some(sec) = secondary else {
        return *primary;
    };
    let alpha = blend_alpha.clamp(0.0, 1.0);
    let beta = 1.0 - alpha;
    let mut out = [0_f32; STYLE_DIM];
    for i in 0..STYLE_DIM {
        out[i] = primary[i] * beta + sec[i] * alpha;
    }
    out
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum KokoroEpMode {
    Cpu,
    CpuLowMem,
    Xnnpack,
    Nnapi,
}

impl KokoroEpMode {
    pub fn parse(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "cpu_lowmem" | "lowmem" => Self::CpuLowMem,
            "xnnpack" => Self::Xnnpack,
            "nnapi" => Self::Nnapi,
            _ => Self::Cpu,
        }
    }
}

pub fn warmup_g2p(is_british: bool) {
    let g2p = if is_british { g2p_gb() } else { g2p_us() };
    let _ = g2p.g2p("Warmup.");
}

pub struct KokoroSession {
    session: Mutex<Session>,
    vocab: KokoroVocab,
    voices: BTreeMap<String, KokoroStyleTable>,
    input_ids_name: String,
    style_name: String,
    speed_name: String,
    waveform_output_name: String,
    pred_dur_output_name: Option<String>,
    max_chunk_tokens: usize,
}

impl KokoroSession {
    /// Load `model_quantized.onnx` (or `model.onnx` fallback), `tokenizer.json`, and `voices/*.bin` from `bundle_dir`.
    pub fn load(bundle_dir: &Path, threads: usize) -> Result<Self, KokoroError> {
        Self::load_with_options(
            bundle_dir,
            threads,
            KokoroEpMode::Xnnpack,
            MAX_SAFE_CHUNK_TOKENS,
        )
    }

    pub fn load_with_options(
        bundle_dir: &Path,
        threads: usize,
        ep_mode: KokoroEpMode,
        max_chunk_tokens: usize,
    ) -> Result<Self, KokoroError> {
        if !bundle_dir.is_dir() {
            return Err(KokoroError::InvalidBundle(format!(
                "missing bundle directory {}",
                bundle_dir.display()
            )));
        }
        let tokenizer_bytes = std::fs::read(bundle_dir.join("tokenizer.json"))?;
        let vocab = KokoroVocab::from_tokenizer_json(&tokenizer_bytes)?;

        let model_path = resolve_model_path(bundle_dir)?;
        let voices = load_voices_dir(&bundle_dir.join("voices"))?;
        if voices.is_empty() {
            return Err(KokoroError::InvalidBundle(
                "no voice .bin files found under voices/".into(),
            ));
        }

        let n_threads = threads.clamp(1, 6);
        let env = shared_ort_environment().map_err(KokoroError::Runtime)?;
        let builder = Session::builder(&env).map_err(|e| KokoroError::Runtime(e.to_string()))?;
        let mut builder = match ep_mode {
            KokoroEpMode::Cpu => builder
                .with_intra_threads(n_threads)
                .map_err(|e| KokoroError::Runtime(e.to_string()))?,
            KokoroEpMode::CpuLowMem => builder
                .with_intra_threads(n_threads)
                .map_err(|e| KokoroError::Runtime(e.to_string()))?
                .with_memory_pattern(false)
                .map_err(|e| KokoroError::Runtime(e.to_string()))?
                .with_config_entry("session.memory.enable_arena_shrinkage", "cpu:0")
                .map_err(|e| KokoroError::Runtime(e.to_string()))?,
            KokoroEpMode::Xnnpack => {
                let nz = NonZeroUsize::new(n_threads).unwrap_or(NonZeroUsize::MIN);
                builder
                    .with_intra_op_spinning(false)
                    .map_err(|e| KokoroError::Runtime(e.to_string()))?
                    .with_intra_threads(1)
                    .map_err(|e| KokoroError::Runtime(e.to_string()))?
                    .with_memory_pattern(false)
                    .map_err(|e| KokoroError::Runtime(e.to_string()))?
                    .with_config_entry("session.memory.enable_arena_shrinkage", "cpu:0")
                    .map_err(|e| KokoroError::Runtime(e.to_string()))?
                    .with_execution_providers([ep::XNNPACK::default()
                        .with_intra_op_num_threads(nz)
                        .build()])
                    .map_err(|e| KokoroError::Runtime(e.to_string()))?
            }
            KokoroEpMode::Nnapi => builder
                .with_intra_threads(n_threads)
                .map_err(|e| KokoroError::Runtime(e.to_string()))?
                .with_memory_pattern(false)
                .map_err(|e| KokoroError::Runtime(e.to_string()))?
                .with_execution_providers([ep::NNAPI::default()
                    .with_fp16(true)
                    .with_disable_cpu(true)
                    .build()])
                .map_err(|e| KokoroError::Runtime(e.to_string()))?,
        };
        let session = builder.commit_from_file(&model_path).map_err(|e| {
            KokoroError::Runtime(format!("failed loading {}: {e}", model_path.display()))
        })?;

        let input_names: Vec<String> = session
            .inputs()
            .iter()
            .map(|i| i.name().to_string())
            .collect();
        let output_names: Vec<String> = session
            .outputs()
            .iter()
            .map(|o| o.name().to_string())
            .collect();
        let input_ids_name = pick_name(&input_names, &["input_ids", "tokens"], 0)
            .ok_or_else(|| KokoroError::InvalidBundle("ONNX graph has no input_ids".into()))?;
        let style_name = pick_name(&input_names, &["style"], 1)
            .ok_or_else(|| KokoroError::InvalidBundle("ONNX graph has no style input".into()))?;
        let speed_name = pick_name(&input_names, &["speed"], 2)
            .ok_or_else(|| KokoroError::InvalidBundle("ONNX graph has no speed input".into()))?;
        let waveform_output_name =
            pick_name(&output_names, &["waveform", "audio"], 0).ok_or_else(|| {
                KokoroError::InvalidBundle("ONNX graph has no waveform output".into())
            })?;
        let pred_dur_output_name = output_names
            .iter()
            .find(|n| {
                let low = n.to_ascii_lowercase();
                low.contains("pred_dur") || low.contains("duration")
            })
            .cloned()
            .or_else(|| output_names.get(1).cloned());

        Ok(Self {
            session: Mutex::new(session),
            vocab,
            voices,
            input_ids_name,
            style_name,
            speed_name,
            waveform_output_name,
            pred_dur_output_name,
            max_chunk_tokens: max_chunk_tokens.clamp(60, MAX_PHONEME_TOKENS),
        })
    }

    pub fn list_voices(&self) -> Vec<KokoroVoiceInfo> {
        self.voices
            .keys()
            .filter_map(|id| voice_metadata_for_id(id))
            .collect()
    }

    pub fn has_pred_dur(&self) -> bool {
        self.pred_dur_output_name.is_some()
    }

    /// Phonemize and synthesize `text` into 24 kHz mono PCM + sample-accurate word timings.
    pub fn synthesize(
        &self,
        text: &str,
        voice_id: &str,
        blend_voice_id: Option<&str>,
        blend_alpha: f32,
        speed: f32,
    ) -> Result<KokoroSynthOutput, KokoroError> {
        let trimmed = text.trim();
        if trimmed.is_empty() {
            return Ok(KokoroSynthOutput {
                samples: Vec::new(),
                sample_rate_hz: KOKORO_SAMPLE_RATE_HZ,
                word_timings: Vec::new(),
                phoneme_count: 0,
                infer_ms: 0,
            });
        }

        let resolved_voice = self
            .voices
            .get(voice_id)
            .map(|_| voice_id.to_string())
            .or_else(|| self.voices.keys().next().cloned())
            .ok_or_else(|| KokoroError::InvalidBundle("no voices loaded".into()))?;
        let primary_table = &self.voices[&resolved_voice];
        let secondary_table = blend_voice_id.and_then(|id| self.voices.get(id));
        let is_british = resolved_voice.starts_with('b');
        let g2p = if is_british { g2p_gb() } else { g2p_us() };

        let (_, tokens) = g2p
            .g2p(trimmed)
            .map_err(|e| KokoroError::G2p(e.to_string()))?;

        // Track UTF-16 word offsets of every MToken inside `trimmed`.
        let token_spans = compute_token_utf16_spans(trimmed, &tokens);
        let chunks = partition_tokens_within_budget(
            &tokens,
            &token_spans,
            &self.vocab,
            self.max_chunk_tokens,
        );

        let started = Instant::now();
        let mut all_samples: Vec<f32> = Vec::new();
        let mut all_timings: Vec<KokoroWordTiming> = Vec::new();
        let mut total_phonemes: u32 = 0;

        let clamped_speed = speed.clamp(0.5, 2.0);
        for chunk in chunks {
            if chunk.phoneme_ids.is_empty() {
                continue;
            }
            let phoneme_len = chunk.phoneme_ids.len().min(MAX_PHONEME_TOKENS);
            total_phonemes = total_phonemes.saturating_add(phoneme_len as u32);
            let mut input_ids = Vec::with_capacity(phoneme_len + 2);
            input_ids.push(0);
            input_ids.extend_from_slice(&chunk.phoneme_ids[..phoneme_len]);
            input_ids.push(0);

            let primary_vec = primary_table.vector_for_token_count(phoneme_len);
            let secondary_vec = secondary_table.map(|t| t.vector_for_token_count(phoneme_len));
            let blended = blend_style_vectors(&primary_vec, secondary_vec.as_ref(), blend_alpha);

            let (mut raw_samples, pred_dur) =
                self.run_onnx_chunk(&input_ids, &blended, clamped_speed)?;
            let original_len = raw_samples.len();
            trim_trailing_overshoot(&mut raw_samples);
            let chunk_start_sec = all_samples.len() as f32 / KOKORO_SAMPLE_RATE_HZ as f32;
            let trimmed_duration_sec = raw_samples.len() as f32 / KOKORO_SAMPLE_RATE_HZ as f32;

            let mut chunk_timings = build_word_timings_from_pred_dur(
                &chunk.words,
                pred_dur.as_deref(),
                input_ids.len(),
                original_len,
                trimmed_duration_sec,
                chunk_start_sec,
            );
            all_timings.append(&mut chunk_timings);
            all_samples.extend_from_slice(&raw_samples);
        }

        Ok(KokoroSynthOutput {
            samples: all_samples,
            sample_rate_hz: KOKORO_SAMPLE_RATE_HZ,
            word_timings: all_timings,
            phoneme_count: total_phonemes,
            infer_ms: started.elapsed().as_millis() as u64,
        })
    }

    fn run_onnx_chunk(
        &self,
        input_ids: &[i64],
        style: &[f32; STYLE_DIM],
        speed: f32,
    ) -> Result<(Vec<f32>, Option<Vec<f32>>), KokoroError> {
        let ids_tensor = TensorRef::from_array_view(([1_usize, input_ids.len()], input_ids))
            .map_err(|e| KokoroError::Runtime(e.to_string()))?;
        let style_tensor = TensorRef::from_array_view(([1_usize, STYLE_DIM], style.as_slice()))
            .map_err(|e| KokoroError::Runtime(e.to_string()))?;
        let speed_arr = [speed];
        let speed_tensor = TensorRef::from_array_view(([1_usize], speed_arr.as_slice()))
            .map_err(|e| KokoroError::Runtime(e.to_string()))?;

        let mut guard = self
            .session
            .lock()
            .map_err(|_| KokoroError::Runtime("Kokoro session mutex poisoned".into()))?;
        let outputs = guard
            .run(ort::inputs![
                self.input_ids_name.as_str() => ids_tensor,
                self.style_name.as_str() => style_tensor,
                self.speed_name.as_str() => speed_tensor,
            ])
            .map_err(|e| KokoroError::Runtime(e.to_string()))?;

        let wave_val = outputs
            .get(self.waveform_output_name.as_str())
            .unwrap_or(&outputs[0]);
        let (_, wave_slice) = wave_val
            .try_extract_tensor::<f32>()
            .map_err(|e| KokoroError::Runtime(e.to_string()))?;
        let samples = wave_slice.to_vec();

        let pred_dur = self.pred_dur_output_name.as_deref().and_then(|name| {
            outputs.get(name).and_then(|v| {
                if let Ok((_, s)) = v.try_extract_tensor::<f32>() {
                    Some(s.to_vec())
                } else if let Ok((_, s)) = v.try_extract_tensor::<i64>() {
                    Some(s.iter().map(|&x| x as f32).collect())
                } else {
                    None
                }
            })
        });

        Ok((samples, pred_dur))
    }
}

struct ChunkWordEntry<'a> {
    word: &'a str,
    start_utf16: u32,
    end_utf16: u32,
    token_id_start: usize, // index into full chunk input_ids (includes leading BOS=0)
    token_id_end: usize,
}

struct PartitionedChunk<'a> {
    phoneme_ids: Vec<i64>,
    words: Vec<ChunkWordEntry<'a>>,
}

fn partition_tokens_within_budget<'a>(
    tokens: &'a [MToken],
    spans: &[(u32, u32)],
    vocab: &KokoroVocab,
    max_tokens: usize,
) -> Vec<PartitionedChunk<'a>> {
    let mut chunks = Vec::new();
    let mut cur_ids: Vec<i64> = Vec::new();
    let mut cur_words: Vec<ChunkWordEntry<'a>> = Vec::new();

    for (idx, tk) in tokens.iter().enumerate() {
        let ph_ids = vocab.encode_phonemes(tk.phonemes.as_deref().unwrap_or(""));
        let ws_ids = vocab.encode_phonemes(&tk.whitespace);
        let needed = ph_ids.len() + ws_ids.len();

        let is_punct_boundary = tk.text.len() == 1
            && matches!(
                tk.text.chars().next(),
                Some(',' | ';' | ':' | '.' | '!' | '?')
            );
        if !cur_ids.is_empty()
            && (cur_ids.len() + needed > max_tokens
                || (is_punct_boundary && cur_ids.len() + needed > (max_tokens * 3) / 4))
        {
            chunks.push(PartitionedChunk {
                phoneme_ids: std::mem::take(&mut cur_ids),
                words: std::mem::take(&mut cur_words),
            });
        }

        let token_id_start = 1 + cur_ids.len(); // account for BOS pad `0`
        cur_ids.extend_from_slice(&ph_ids);
        let token_id_end = 1 + cur_ids.len();
        cur_ids.extend_from_slice(&ws_ids);

        let (start_u16, end_u16) = spans.get(idx).copied().unwrap_or((0, 0));
        if is_highlightable_token(&tk.text) && end_u16 > start_u16 {
            cur_words.push(ChunkWordEntry {
                word: &tk.text,
                start_utf16: start_u16,
                end_utf16: end_u16,
                token_id_start,
                token_id_end,
            });
        }
    }

    if !cur_ids.is_empty() {
        chunks.push(PartitionedChunk {
            phoneme_ids: cur_ids,
            words: cur_words,
        });
    }
    chunks
}

fn is_highlightable_token(text: &str) -> bool {
    text.chars().any(|c| c.is_alphanumeric())
}

fn compute_token_utf16_spans(text: &str, tokens: &[MToken]) -> Vec<(u32, u32)> {
    let mut utf16_prefix = Vec::with_capacity(text.len() + 1);
    let mut acc = 0_u32;
    for ch in text.chars() {
        let len = ch.len_utf16() as u32;
        for _ in 0..ch.len_utf8() {
            utf16_prefix.push(acc);
        }
        acc += len;
    }
    utf16_prefix.push(acc);

    let mut byte_cursor = 0usize;
    let mut spans = Vec::with_capacity(tokens.len());
    for tk in tokens {
        if tk.text.is_empty() {
            let u = utf16_prefix[byte_cursor.min(text.len())];
            spans.push((u, u));
            continue;
        }
        if let Some(rel) = text[byte_cursor..].find(&tk.text) {
            let start_b = byte_cursor + rel;
            let end_b = (start_b + tk.text.len()).min(text.len());
            byte_cursor = end_b;
            spans.push((utf16_prefix[start_b], utf16_prefix[end_b]));
        } else {
            let u = utf16_prefix[byte_cursor.min(text.len())];
            spans.push((u, u));
        }
    }
    spans
}

fn trim_trailing_overshoot(samples: &mut Vec<f32>) {
    if let Some(last_speech) = samples
        .iter()
        .rposition(|&s| s.abs() > SILENCE_AMP_THRESHOLD)
    {
        let keep_end = (last_speech + 1 + TRAILING_OVERSHOOT_KEEP_SAMPLES).min(samples.len());
        samples.truncate(keep_end);
    } else if samples.len() > TRAILING_OVERSHOOT_KEEP_SAMPLES {
        samples.truncate(TRAILING_OVERSHOOT_KEEP_SAMPLES);
    }
}

fn build_word_timings_from_pred_dur(
    words: &[ChunkWordEntry<'_>],
    pred_dur: Option<&[f32]>,
    input_ids_len: usize,
    original_samples_len: usize,
    trimmed_duration_sec: f32,
    chunk_offset_sec: f32,
) -> Vec<KokoroWordTiming> {
    if words.is_empty() || trimmed_duration_sec <= 0.0 {
        return Vec::new();
    }

    if let Some(durs) = pred_dur {
        if durs.len() == input_ids_len && !durs.is_empty() {
            let total_frames: f32 = durs.iter().map(|d| d.max(0.0)).sum();
            if total_frames > 0.0 {
                let raw_duration_sec = (original_samples_len as f32 / KOKORO_SAMPLE_RATE_HZ as f32)
                    .max(trimmed_duration_sec);
                let sec_per_frame = raw_duration_sec / total_frames;

                let mut prefix = Vec::with_capacity(durs.len() + 1);
                prefix.push(0.0_f32);
                let mut acc = 0.0_f32;
                for &d in durs {
                    acc += d.max(0.0);
                    prefix.push(acc);
                }

                return words
                    .iter()
                    .map(|w| {
                        let start_idx = w.token_id_start.min(durs.len());
                        let end_idx = w.token_id_end.clamp(start_idx, durs.len());
                        let rel_start =
                            (prefix[start_idx] * sec_per_frame).min(trimmed_duration_sec);
                        let rel_end = (prefix[end_idx] * sec_per_frame)
                            .clamp(rel_start, trimmed_duration_sec);
                        KokoroWordTiming {
                            word: w.word.to_string(),
                            spoken_start_utf16: w.start_utf16,
                            spoken_end_utf16: w.end_utf16,
                            start_sec: chunk_offset_sec + rel_start,
                            end_sec: chunk_offset_sec + rel_end,
                        }
                    })
                    .collect();
            }
        }
    }

    // Proportional fallback if an alternative ONNX graph omits `pred_dur`.
    let n = words.len() as f32;
    words
        .iter()
        .enumerate()
        .map(|(i, w)| {
            let s = (i as f32 / n) * trimmed_duration_sec;
            let e = ((i + 1) as f32 / n) * trimmed_duration_sec;
            KokoroWordTiming {
                word: w.word.to_string(),
                spoken_start_utf16: w.start_utf16,
                spoken_end_utf16: w.end_utf16,
                start_sec: chunk_offset_sec + s,
                end_sec: chunk_offset_sec + e,
            }
        })
        .collect()
}

fn resolve_model_path(bundle_dir: &Path) -> Result<PathBuf, KokoroError> {
    for candidate in [
        "model_quantized.onnx",
        "onnx/model_quantized.onnx",
        "model_q8f16.onnx",
        "onnx/model_q8f16.onnx",
        "model.onnx",
        "onnx/model.onnx",
    ] {
        let path = bundle_dir.join(candidate);
        if path.is_file() {
            return Ok(path);
        }
    }
    Err(KokoroError::InvalidBundle(
        "missing model_quantized.onnx in Kokoro bundle".into(),
    ))
}

fn load_voices_dir(dir: &Path) -> Result<BTreeMap<String, KokoroStyleTable>, KokoroError> {
    if !dir.is_dir() {
        return Err(KokoroError::InvalidBundle(format!(
            "missing voices directory {}",
            dir.display()
        )));
    }
    let mut map = BTreeMap::new();
    for entry in std::fs::read_dir(dir)? {
        let entry = entry?;
        let path = entry.path();
        if path.extension().and_then(|e| e.to_str()) != Some("bin") {
            continue;
        }
        let Some(stem) = path.file_stem().and_then(|s| s.to_str()) else {
            continue;
        };
        if !(stem.starts_with('a') || stem.starts_with('b')) {
            continue;
        }
        let mut bytes = Vec::new();
        File::open(&path)?.read_to_end(&mut bytes)?;
        let table = KokoroStyleTable::from_bytes(&bytes)?;
        map.insert(stem.to_string(), table);
    }
    Ok(map)
}

fn pick_name(names: &[String], preferred: &[&str], fallback_idx: usize) -> Option<String> {
    for p in preferred {
        if let Some(found) = names.iter().find(|n| n.eq_ignore_ascii_case(p)) {
            return Some(found.clone());
        }
    }
    names.get(fallback_idx).cloned()
}

pub fn voice_metadata_for_id(id: &str) -> Option<KokoroVoiceInfo> {
    let meta = match id {
        "af_heart" => ("Heart (US Female)", "en-US", false),
        "af_alloy" => ("Alloy (US Female)", "en-US", false),
        "af_aoede" => ("Aoede (US Female)", "en-US", false),
        "af_bella" => ("Bella (US Female)", "en-US", false),
        "af_jessica" => ("Jessica (US Female)", "en-US", false),
        "af_kore" => ("Kore (US Female)", "en-US", false),
        "af_nicole" => ("Nicole (US Female)", "en-US", false),
        "af_nova" => ("Nova (US Female)", "en-US", false),
        "af_river" => ("River (US Female)", "en-US", false),
        "af_sarah" => ("Sarah (US Female)", "en-US", false),
        "af_sky" => ("Sky (US Female)", "en-US", false),
        "am_adam" => ("Adam (US Male)", "en-US", false),
        "am_echo" => ("Echo (US Male)", "en-US", false),
        "am_eric" => ("Eric (US Male)", "en-US", false),
        "am_fenrir" => ("Fenrir (US Male)", "en-US", false),
        "am_liam" => ("Liam (US Male)", "en-US", false),
        "am_michael" => ("Michael (US Male)", "en-US", false),
        "am_onyx" => ("Onyx (US Male)", "en-US", false),
        "am_puck" => ("Puck (US Male)", "en-US", false),
        "am_santa" => ("Santa (US Male)", "en-US", false),
        "bf_alice" => ("Alice (UK Female)", "en-GB", true),
        "bf_emma" => ("Emma (UK Female)", "en-GB", true),
        "bf_isabella" => ("Isabella (UK Female)", "en-GB", true),
        "bf_lily" => ("Lily (UK Female)", "en-GB", true),
        "bm_daniel" => ("Daniel (UK Male)", "en-GB", true),
        "bm_fable" => ("Fable (UK Male)", "en-GB", true),
        "bm_george" => ("George (UK Male)", "en-GB", true),
        "bm_lewis" => ("Lewis (UK Male)", "en-GB", true),
        _ => return None,
    };
    Some(KokoroVoiceInfo {
        id: id.to_string(),
        display_name: meta.0.to_string(),
        locale: meta.1.to_string(),
        is_british: meta.2,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn misaki_phonemizes_atomic_habits_and_oov_terms_without_unknown_marker() {
        let g2p = g2p_us();
        let sentence = "Here's how Brailsford worked out Astrophage by the time you're done.";
        let (phonemes, tokens) = g2p.g2p(sentence).unwrap();
        assert!(
            !phonemes.contains('❓'),
            "OOV fallback should avoid unknown marker: {phonemes}"
        );
        assert!(tokens.iter().any(|t| t.text == "Brailsford"));
        assert!(tokens.iter().any(|t| t.text == "Astrophage"));

        let (read_present, _) = g2p.g2p("I read books daily.").unwrap();
        let (read_past, _) = g2p.g2p("Yesterday I read a book.").unwrap();
        assert_ne!(read_present, read_past, "POS heteronym read should differ");
    }

    #[test]
    fn misaki_gb_uses_british_phonology() {
        let g2p = g2p_gb();
        let (gb, _) = g2p.g2p("schedule and colour").unwrap();
        assert!(!gb.contains('❓'));
    }

    #[test]
    fn style_table_parses_and_blends_linearly() {
        let mut raw = Vec::with_capacity(STYLE_DIM * 4 * 2);
        for row in 0..2 {
            for col in 0..STYLE_DIM {
                let v = (row * 10 + col) as f32;
                raw.extend_from_slice(&v.to_le_bytes());
            }
        }
        let table = KokoroStyleTable::from_bytes(&raw).unwrap();
        let v0 = table.vector_for_token_count(0);
        let v1 = table.vector_for_token_count(99); // clamps to last row
        let blended = blend_style_vectors(&v0, Some(&v1), 0.25);
        assert!((blended[0] - 2.5).abs() < 1e-5);
        assert!((blended[1] - 3.5).abs() < 1e-5);
    }

    #[test]
    fn pred_dur_word_timings_preserve_utf16_offsets() {
        let text = "Pure — H₂O done.";
        let tokens = vec![
            MToken::new("Pure".into(), "JJ".into(), " ".into()),
            MToken::new("—".into(), ":".into(), " ".into()),
            MToken::new("done".into(), "VBN".into(), "".into()),
            MToken::new(".".into(), ".".into(), "".into()),
        ];
        let spans = compute_token_utf16_spans(text, &tokens);
        // "Pure" = UTF-16 [0..4], "done" = UTF-16 [11..15] ("H₂O" has 3 UTF-16 units)
        assert_eq!(spans[0], (0, 4));
        assert_eq!(spans[2], (11, 15));

        let words = vec![
            ChunkWordEntry {
                word: "Pure",
                start_utf16: 0,
                end_utf16: 4,
                token_id_start: 1,
                token_id_end: 4,
            },
            ChunkWordEntry {
                word: "done",
                start_utf16: 11,
                end_utf16: 15,
                token_id_start: 6,
                token_id_end: 9,
            },
        ];
        // input_ids len = 10: BOS(0), P-u-r(1..4), space(4), -(5), d-o-n(6..9), EOS(9)
        let pred_dur = [0.0, 4.0, 4.0, 4.0, 2.0, 4.0, 3.0, 3.0, 4.0, 2.0]; // sum = 30.0
        let timings =
            build_word_timings_from_pred_dur(&words, Some(&pred_dur), 10, 72_000, 2.8, 0.0);
        assert_eq!(timings.len(), 2);
        assert!((timings[0].start_sec - 0.0).abs() < 1e-4);
        assert!((timings[0].end_sec - 1.2).abs() < 1e-4); // 12/30 * 3.0s
        assert!((timings[1].start_sec - 1.8).abs() < 1e-4); // 18/30 * 3.0s
        assert!((timings[1].end_sec - 2.8).abs() < 1e-4); // clamped to trimmed_duration_sec
    }
}
