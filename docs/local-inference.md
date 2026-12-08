# Local inference

## GGUF assistant generation

The Rust crate `entangle-inference` implements a real local-generation backend with `llama-cpp-2 0.1.161` and its matching `llama-cpp-sys-2`/llama.cpp source. These bindings are MIT OR Apache-2.0; the embedded llama.cpp runtime is MIT. No custom inference engine is implemented.

The Android boundary exports:

- `validateLocalModel(modelPath)` returns a small record with filename, file size and GGUF version. It checks the header/size before model selection; full tensor/chat-template compatibility is checked when loading.
- `generateLocalAnswer(modelPath, question, evidenceText, maxTokens)` generates a concise answer from ranked numbered local source passages.
- `cancelLocalGeneration()` signals the single active generation. Model loading must complete before cancellation can be observed; prompt and output decode loops check it between bounded batches/tokens.

All calls are made from Kotlin IO coroutines. The adapter holds no model between requests, allowing the reader to reclaim memory after inference. CPU threads are capped at four. Models use a 2,048-token context and 128-token prompt batches, with output capped at 256 tokens and execution capped at two minutes. Up to eight ranked sources contribute an initial excerpt of at most 700 characters each; this per-source limit is reduced evenly if tokenization exceeds the context budget. The question and grounding instructions are retained, and citation IDs are derived only from evidence actually kept in the final prompt.

The prompt treats evidence as quoted source material, requests source-specific conflicts, and prohibits unsupported facts. Llama.cpp's grammar-constrained sampler requires a structured answer with citation IDs chosen from the actual supplied passages. The adapter parses that output and rejects incomplete output or invented source IDs. This validates source identity rather than verifying every generated claim; the UI retains exact retrieved sources separately. Deterministic evidence-only answers remain useful without a model.

## Build compatibility

The native crate detects Android and uses the configured NDK's CMake toolchain. The application builds static C++ support, so a separate `libc++_shared.so` is not required. Default crate features are disabled to avoid OpenMP and unrelated native dependencies. GPU features and llama.cpp's curl support are not enabled.

The Android build script bounds compiler concurrency to four, sets the native library profile to Release, and disables AVX assumptions for portable x86_64 emulator binaries. The arm64 build uses the portable armv8-a baseline. Faster architecture-specific kernels can be evaluated separately without changing the Kotlin/core API.

`llama-cpp-sys-2` requires CMake, a C/C++ compiler and libclang on the development host. Android compilation uses NDK 28.2.13676358. The runtime never performs network access. Model import remains user initiated through SAF.

## Validation

The crate includes unit checks for invalid files, GGUF version/file-size admission, and rejection of requests without evidence. An ignored integration test requires `ENTANGLE_TEST_MODEL` pointing to a genuine local instruction GGUF; it actually generates an answer and checks that the answer uses the supplied source.

The Qwen2.5-0.5B-Instruct Q4_K_M candidate and revision are recorded in `models/README.md`. Actual host and Android build, generation, and retrieval results are recorded in [build results](build-results.md) and the [benchmark report](knowledge-engine-benchmark.md). No synthetic model responses or model weights are shipped as application examples.

On the development host, all six inference tests passed, including actual Qwen generation from a supplied source and enforcement of its `[1]` citation. That run took approximately 10.9 seconds with a measured peak resident set of 656,316 KiB (about 641 MiB). Both arm64-v8a and x86_64 `entangle-android` shared libraries, including the actual llama.cpp adapter, cross-compiled and linked successfully against Android NDK 28.2. These host numbers are not a Redmi latency or thermal benchmark; device validation is reported separately.

## ONNX semantic indexing

In **Settings → Terminology & Embeddings**, choose **Import ZIP** and select a local MiniLM bundle in the Android file picker. Then choose **Start indexing**. Android displays progress in Settings and in a foreground notification when notification permission is granted. **Cancel indexing** lets the current transaction finish and keeps committed vectors. **Resume indexing** starts at the remaining passages. Once enabled, semantic indexing follows new document imports. **Remove model** removes its private files and vectors. Replacing the model with a different fingerprint starts a new index. The assistant has its own GGUF model selection.

The core release leaves the MiniLM bundle as a separate install. Release builders can explicitly include the approved bundle with `-PbundleSemanticModel=true`. ONNX Runtime remains in the APK so an imported bundle can index offline. The grouped benchmark records the relevance and latency measurements for that runtime. [Benchmark results](knowledge-engine-benchmark.md)

Entangle uses FastEmbed 7.8.0 with its local user-defined model API, tokenizer, attention-mask mean pooling and L2 normalization. The Android build ships the native ONNX Runtime 1.24.3 library for each supported ABI. Rust loads it by SONAME through `ort`. The indexer keeps one CPU inference session per job, defaults to three intra-op threads and commits 32 passages at a time. Dynamically quantized graphs run one passage per inference call to keep the vector independent of neighboring inputs. Floating-point and statically quantized graphs run in inference batches of up to eight. The app opens assets from private storage and performs no model downloads or inference-time network access.

### Build a MiniLM ZIP

Manually obtain an Apache-2.0 ONNX export of `sentence-transformers/all-MiniLM-L6-v2`. For the evaluated bundle, use `onnx/model_quantized.onnx` and the four JSON files from the [Xenova model repository](https://huggingface.co/Xenova/all-MiniLM-L6-v2/tree/main). Rename the graph to `model.onnx`. The evaluated graph has SHA-256 `afdb6f1a0e45b715d0bb9b11772f032c399babd23bfc31fed1c170afc848bdb1`. Include the model's Apache-2.0 license text as `LICENSE` and credit the original model and the export in the manifest. The original model card lists training details and attribution. [Sentence Transformers model card](https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2)

Place all of the following files at the ZIP root.

- `manifest.json`
- `model.onnx`
- `tokenizer.json`, `tokenizer_config.json`, `special_tokens_map.json` and `config.json`
- `LICENSE` and any declared external weights

Use the following manifest for the evaluated graph.

```json
{
  "format_version": 1,
  "model_id": "sentence-transformers/all-MiniLM-L6-v2",
  "model_version": "xenova-int8-dynamic",
  "dimensions": 384,
  "max_sequence_length": 256,
  "tokenizer": "bert-wordpiece",
  "pooling": "mean",
  "normalization": "l2",
  "preprocessing": "trim",
  "passage_prefix": "",
  "quantization": "dynamic",
  "external_weights": [],
  "license": "Apache-2.0",
  "attribution": "Sentence Transformers all-MiniLM-L6-v2, ONNX export by Xenova (https://huggingface.co/Xenova/all-MiniLM-L6-v2)"
}
```

The graph must expose BERT tokenizer inputs and the `last_hidden_state` output. A floating-point export declares `none` for quantization and a statically quantized export declares `static`. Keep tokenizer and model configuration from the same export. The tested sequence length is 256, including special tokens. The format admits limits of 32–256 tokens and up to eight flat external weight filenames matching the ONNX initializer locations. Both the ZIP and its extracted payload are limited to 192 MiB. Use regular files with no directories or extra entries. Entangle validates the metadata and runs a local inference probe before selecting the package. The SHA-256 fingerprint covers the canonical manifest and contents of each declared file.

The build stages the SHA-256-pinned Android native libraries from the official Microsoft Maven release. Host validation requires `ORT_DYLIB_PATH` pointing to a compatible installed ONNX Runtime library with C API 24 or newer. [Full-library benchmark](knowledge-engine-benchmark.md)

### Cross-encoder reranking note

FastEmbed's `TextRerank` was evaluated against the candidate pool produced by `grouped_passage_relations()` and omitted from the production path. Candidate union already recovers 28/28 benchmark targets at rank 20 (and 27/28 at rank 5 after in-channel specificity/wording fixes) while exact dense + multi-channel grouped retrieval runs in ~174 ms median / ~222 ms p95 on the Redmi K50i without requiring users to import a second cross-encoder ONNX model.
