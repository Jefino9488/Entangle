use ort::environment::Environment;
use std::sync::OnceLock;

/// Returns the process-wide ONNX Runtime environment shared by embeddings and neural TTS.
pub(crate) fn shared_ort_environment() -> Result<Environment, String> {
    static ENVIRONMENT: OnceLock<Result<Environment, String>> = OnceLock::new();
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
}
