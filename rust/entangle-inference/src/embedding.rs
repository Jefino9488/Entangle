use fastembed::{
    InitOptionsUserDefined, OutputKey, Pooling, QuantizationMode, TextEmbedding, TokenizerFiles,
    UserDefinedEmbeddingModel,
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::fs::File;
use std::io::{self, Read, Write};
use std::path::Path;
use std::sync::OnceLock;

const MODEL_ID: &str = "sentence-transformers/all-MiniLM-L6-v2";
const MAX_PACKAGE_BYTES: u64 = 192 * 1024 * 1024;
const MAX_METADATA_BYTES: u64 = 4 * 1024 * 1024;
const FIXED_FILES: [&str; 6] = [
    "config.json",
    "model.onnx",
    "special_tokens_map.json",
    "tokenizer.json",
    "tokenizer_config.json",
    "LICENSE",
];

#[derive(Debug, thiserror::Error)]
pub enum EmbeddingError {
    #[error("Embedding bundle file: {0}")]
    File(#[from] io::Error),
    #[error("Invalid embedding bundle: {0}")]
    Invalid(String),
    #[error("ONNX embedding runtime: {0}")]
    Runtime(String),
}

fn invalid(detail: impl ToString) -> EmbeddingError {
    EmbeddingError::Invalid(detail.to_string())
}

fn runtime(detail: impl ToString) -> EmbeddingError {
    EmbeddingError::Runtime(detail.to_string())
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Manifest {
    format_version: u32,
    model_id: String,
    model_version: String,
    dimensions: usize,
    max_sequence_length: usize,
    tokenizer: String,
    pooling: String,
    normalization: String,
    preprocessing: String,
    passage_prefix: String,
    quantization: Quantization,
    external_weights: Vec<String>,
    license: String,
    attribution: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "snake_case")]
enum Quantization {
    None,
    Static,
    Dynamic,
}

pub struct EmbeddingBundle {
    manifest: Manifest,
    pub fingerprint: String,
}

fn flat_name(name: &str) -> bool {
    !name.starts_with('.')
        && (1..=120).contains(&name.len())
        && name
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

fn file_limit(name: &str) -> u64 {
    if name == "model.onnx" || !FIXED_FILES.contains(&name) && name != "manifest.json" {
        MAX_PACKAGE_BYTES
    } else {
        MAX_METADATA_BYTES
    }
}

impl EmbeddingBundle {
    /// Validate and unpack an untrusted ZIP into a new, private staging directory.
    pub fn unpack(zip_path: &Path, directory: &Path) -> Result<Self, EmbeddingError> {
        let file = File::open(zip_path)?;
        if file.metadata()?.len() > MAX_PACKAGE_BYTES {
            return Err(invalid("ZIP exceeds the 192 MiB package limit"));
        }
        let mut archive = zip::ZipArchive::new(file).map_err(invalid)?;
        if !(FIXED_FILES.len() + 1..=15).contains(&archive.len()) {
            return Err(invalid("ZIP has an unexpected number of files"));
        }
        let mut seen = BTreeSet::new();
        let mut total = 0;
        for i in 0..archive.len() {
            let entry = archive.by_index(i).map_err(invalid)?;
            let name = entry.name().to_owned();
            if !entry.is_file()
                || entry.is_symlink()
                || !flat_name(&name)
                || !seen.insert(name.clone())
            {
                return Err(invalid("ZIP must contain unique, flat, regular file names"));
            }
            let max = file_limit(&name).min(MAX_PACKAGE_BYTES - total);
            if entry.size() == 0 || entry.size() > max {
                return Err(invalid(format!("{name} has an invalid size")));
            }
            let expected = entry.size();
            let mut file = File::create_new(directory.join(&name))?;
            let copied = io::copy(&mut entry.take(max + 1), &mut file)?;
            if copied != expected {
                return Err(invalid(format!("{name} has an invalid expanded size")));
            }
            file.flush()?;
            total += copied;
        }
        let bundle = Self::open(directory)?;
        let expected = bundle
            .files()
            .chain(["manifest.json"])
            .map(str::to_owned)
            .collect::<BTreeSet<_>>();
        if seen != expected {
            return Err(invalid("ZIP entries do not match the manifest"));
        }
        Ok(bundle)
    }

    pub fn open(directory: &Path) -> Result<Self, EmbeddingError> {
        let mut manifest: Manifest =
            serde_json::from_slice(&read_file(directory, "manifest.json")?).map_err(invalid)?;
        if manifest.format_version != 1
            || manifest.model_id != MODEL_ID
            || manifest.model_version.trim().is_empty()
            || manifest.model_version.len() > 120
            || manifest.dimensions != 384
            || !(32..=256).contains(&manifest.max_sequence_length)
            || manifest.tokenizer != "bert-wordpiece"
            || manifest.pooling != "mean"
            || manifest.normalization != "l2"
            || manifest.preprocessing != "trim"
            || !manifest.passage_prefix.is_empty()
            || manifest.license != "Apache-2.0"
            || manifest.attribution.trim().is_empty()
            || manifest.attribution.len() > 1024
            || manifest.external_weights.len() > 8
            || manifest.external_weights.iter().any(|name| {
                !flat_name(name) || name == "manifest.json" || FIXED_FILES.contains(&name.as_str())
            })
        {
            return Err(invalid(
                "unsupported MiniLM model or preprocessing metadata",
            ));
        }
        manifest.external_weights.sort_unstable();
        if manifest
            .external_weights
            .windows(2)
            .any(|pair| pair[0] == pair[1])
        {
            return Err(invalid("duplicate external weight name"));
        }
        let config: serde_json::Value =
            serde_json::from_slice(&read_file(directory, "config.json")?).map_err(invalid)?;
        if config["model_type"] != "bert"
            || config["hidden_size"].as_u64() != Some(manifest.dimensions as u64)
            || config["max_position_embeddings"].as_u64().unwrap_or(0)
                < manifest.max_sequence_length as u64
        {
            return Err(invalid("config.json is incompatible with the manifest"));
        }
        let license = read_file(directory, "LICENSE")?;
        if !std::str::from_utf8(&license)
            .map_err(invalid)?
            .contains("Apache License")
        {
            return Err(invalid("LICENSE must contain the Apache License"));
        }

        let mut bundle = Self {
            manifest,
            fingerprint: String::new(),
        };
        let mut hash = Sha256::new();
        hash.update(b"Entangle embedding bundle v1\0");
        let canonical = serde_json::to_vec(&bundle.manifest).map_err(invalid)?;
        hash.update((canonical.len() as u64).to_le_bytes());
        hash.update(canonical);
        let mut total = 0;
        for name in bundle.files() {
            let mut file = open_file(directory, name)?;
            let length = file.metadata()?.len();
            total += length;
            if total > MAX_PACKAGE_BYTES {
                return Err(invalid("expanded bundle exceeds the 192 MiB package limit"));
            }
            hash.update((name.len() as u64).to_le_bytes());
            hash.update(name.as_bytes());
            hash.update(length.to_le_bytes());
            io::copy(&mut file, &mut hash)?;
        }
        bundle.fingerprint = format!("{:x}", hash.finalize());
        Ok(bundle)
    }

    fn files(&self) -> impl Iterator<Item = &str> {
        FIXED_FILES
            .into_iter()
            .chain(self.manifest.external_weights.iter().map(String::as_str))
    }

    pub fn files_available(directory: &Path) -> bool {
        let manifest = read_file(directory, "manifest.json")
            .ok()
            .and_then(|bytes| serde_json::from_slice::<Manifest>(&bytes).ok());
        manifest.is_some_and(|manifest| {
            FIXED_FILES
                .into_iter()
                .chain(manifest.external_weights.iter().map(String::as_str))
                .all(|name| flat_name(name) && open_file(directory, name).is_ok())
        })
    }

    pub fn model_id(&self) -> &str {
        &self.manifest.model_id
    }

    pub fn model_version(&self) -> &str {
        &self.manifest.model_version
    }

    pub fn dimensions(&self) -> usize {
        self.manifest.dimensions
    }
}

fn open_file(directory: &Path, name: &str) -> Result<File, EmbeddingError> {
    let path = directory.join(name);
    let metadata = path.symlink_metadata()?;
    if !metadata.is_file() || metadata.len() == 0 || metadata.len() > file_limit(name) {
        return Err(invalid(format!("{name} is not a supported regular file")));
    }
    Ok(File::open(path)?)
}

fn read_file(directory: &Path, name: &str) -> Result<Vec<u8>, EmbeddingError> {
    let mut file = open_file(directory, name)?;
    let mut bytes = Vec::new();
    file.read_to_end(&mut bytes)?;
    Ok(bytes)
}

pub struct EmbeddingSession {
    model: TextEmbedding,
    dimensions: usize,
    singleton_inference: bool,
}

impl EmbeddingSession {
    pub fn load(
        directory: &Path,
        bundle: &EmbeddingBundle,
        threads: usize,
    ) -> Result<Self, EmbeddingError> {
        let environment = embedding_environment()?;
        let tokenizer = TokenizerFiles {
            tokenizer_file: read_file(directory, "tokenizer.json")?,
            config_file: read_file(directory, "config.json")?,
            special_tokens_map_file: read_file(directory, "special_tokens_map.json")?,
            tokenizer_config_file: read_file(directory, "tokenizer_config.json")?,
        };
        let quantization = match bundle.manifest.quantization {
            Quantization::None => QuantizationMode::None,
            Quantization::Static => QuantizationMode::Static,
            Quantization::Dynamic => QuantizationMode::Dynamic,
        };
        let mut model =
            UserDefinedEmbeddingModel::new(read_file(directory, "model.onnx")?, tokenizer)
                .with_pooling(Pooling::Mean)
                .with_quantization(quantization);
        model.output_key = Some(OutputKey::ByName("last_hidden_state"));
        for name in &bundle.manifest.external_weights {
            model = model.with_external_initializer(name.clone(), read_file(directory, name)?);
        }
        let options = InitOptionsUserDefined::new()
            .with_environment(environment)
            .with_auto_device(ort::session::builder::AutoDevicePolicy::PreferCPU)
            .with_intra_threads(threads.clamp(1, 8))
            .with_max_length(bundle.manifest.max_sequence_length);
        Ok(Self {
            model: TextEmbedding::try_new_from_user_defined(model, options).map_err(runtime)?,
            dimensions: bundle.dimensions(),
            singleton_inference: matches!(quantization, QuantizationMode::Dynamic),
        })
    }

    /// Reuse the same session for every batch. Dynamic quantization embeds one passage
    /// per run to keep each vector independent of its neighbors and restart boundaries.
    pub fn embed(&mut self, passages: &[impl AsRef<str>]) -> Result<Vec<Vec<f32>>, EmbeddingError> {
        let texts = passages
            .iter()
            .map(|text| text.as_ref().trim())
            .collect::<Vec<_>>();
        let batch_size = if self.singleton_inference { 1 } else { 8 };
        let mut result = Vec::with_capacity(texts.len());
        for batch in texts.chunks(batch_size) {
            result.extend(self.model.embed(batch, None).map_err(runtime)?);
        }
        if result.len() != texts.len()
            || result.iter().any(|row| !valid_vector(row, self.dimensions))
        {
            return Err(runtime("model returned malformed or unnormalized vectors"));
        }
        Ok(result)
    }
}

fn embedding_environment() -> Result<ort::environment::Environment, EmbeddingError> {
    static ENVIRONMENT: OnceLock<Result<ort::environment::Environment, String>> = OnceLock::new();
    ENVIRONMENT
        .get_or_init(|| {
            #[cfg(target_os = "android")]
            let runtime_path = std::path::PathBuf::from("libonnxruntime.so");
            #[cfg(not(target_os = "android"))]
            let runtime_path = std::env::var_os("ORT_DYLIB_PATH")
                .map(std::path::PathBuf::from)
                .unwrap_or_else(|| {
                    format!(
                        "{}onnxruntime{}",
                        std::env::consts::DLL_PREFIX,
                        std::env::consts::DLL_SUFFIX
                    )
                    .into()
                });
            ort::init_from(runtime_path)
                .map_err(|error| error.to_string())?
                .with_telemetry(false)
                .build()
                .map_err(|error| error.to_string())
        })
        .clone()
        .map_err(runtime)
}

fn valid_vector(vector: &[f32], dimensions: usize) -> bool {
    vector.len() == dimensions && (vector.iter().map(|v| v * v).sum::<f32>() - 1.0).abs() < 0.002
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use zip::write::SimpleFileOptions;

    const MANIFEST: &str = r#"{
        "format_version": 1, "model_id": "sentence-transformers/all-MiniLM-L6-v2",
        "model_version": "test", "dimensions": 384, "max_sequence_length": 256,
        "tokenizer": "bert-wordpiece", "pooling": "mean", "normalization": "l2",
        "preprocessing": "trim", "passage_prefix": "", "quantization": "none",
        "external_weights": [], "license": "Apache-2.0", "attribution": "fixture"
    }"#;

    fn zip(directory: &Path, order: &[&str], name: &str) -> std::path::PathBuf {
        let path = directory.join(name);
        let mut archive = zip::ZipWriter::new(File::create(&path).unwrap());
        for &file in order {
            let bytes: &[u8] = match file {
                "manifest.json" => MANIFEST.as_bytes(),
                "LICENSE" => b"Apache License",
                "config.json" => {
                    br#"{"model_type":"bert","hidden_size":384,"max_position_embeddings":512}"#
                }
                _ => b"nonempty fixture",
            };
            archive
                .start_file(file, SimpleFileOptions::default())
                .unwrap();
            archive.write_all(bytes).unwrap();
        }
        archive.finish().unwrap();
        path
    }

    #[test]
    fn fingerprints_depend_on_bundle_content_and_ignore_zip_entry_order() {
        let temp = tempfile::tempdir().unwrap();
        let mut files = FIXED_FILES
            .into_iter()
            .chain(["manifest.json"])
            .collect::<Vec<_>>();
        let first = zip(temp.path(), &files, "one.zip");
        files.reverse();
        let second = zip(temp.path(), &files, "two.zip");
        let unpack = |archive: &Path, dir: &str| {
            let path = temp.path().join(dir);
            fs::create_dir(&path).unwrap();
            EmbeddingBundle::unpack(archive, &path).unwrap().fingerprint
        };
        let fingerprint = unpack(&first, "one");
        assert_eq!(fingerprint, unpack(&second, "two"));
        let second_dir = temp.path().join("two");
        fs::write(second_dir.join("model.onnx"), b"changed").unwrap();
        assert_ne!(
            fingerprint,
            EmbeddingBundle::open(&second_dir).unwrap().fingerprint
        );
    }

    #[test]
    fn rejects_incomplete_and_unexpected_zips() {
        let temp = tempfile::tempdir().unwrap();
        let mut files = FIXED_FILES
            .into_iter()
            .chain(["manifest.json", "../outside"])
            .collect::<Vec<_>>();
        let unsafe_zip = zip(temp.path(), &files, "unsafe.zip");
        let output = tempfile::tempdir_in(temp.path()).unwrap();
        assert!(EmbeddingBundle::unpack(&unsafe_zip, output.path()).is_err());
        assert!(!temp.path().join("outside").exists());

        files.truncate(6); // no manifest
        let missing_zip = zip(temp.path(), &files, "missing.zip");
        let output = tempfile::tempdir_in(temp.path()).unwrap();
        assert!(EmbeddingBundle::unpack(&missing_zip, output.path()).is_err());
    }

    #[test]
    fn requires_finite_normalized_vectors_of_the_expected_size() {
        assert!(valid_vector(&[0.6, 0.8], 2));
        assert!(!valid_vector(&[0.6, 0.8], 3));
        assert!(!valid_vector(&[f32::NAN, 0.0], 2));
        assert!(!valid_vector(&[f32::INFINITY, 0.0], 2));
        assert!(!valid_vector(&[0.0, 0.0], 2));
    }
}
