# Entangle

Entangle is an offline-first personal knowledge environment for textbooks, papers, references and notes. Read original pages, annotate them, and explore how different sources describe the same concept. A Rust engine maintains the local text index, concepts and evidence graph.

The reader, graph and assistant use your imported documents. No sample library, demo passages, fabricated graph or canned assistant responses are shipped. Local reading needs no account. Optional OpenRouter review uses a user-entered API key; no key is supplied or bundled. There is no analytics or application-owned cloud backend.

## Reading and research

- **Home:** first-page bookshelf covers, recent reads, title search, persistent categories, and optional uncategorized imports. Android document picker imports PDF, EPUB, DOCX, UTF-8 text, Markdown and HTML into private storage. WorkManager schedules checkpointed extraction/indexing with pause/resume and retry.
- **Discover** lets you search Anna’s Archive and Z-Library by title, author or ISBN, or browse either catalogue in a browser tab. Choose a free download offered on the book’s page. Each provider sets its speed, queues and sign-in requirements. Anna’s fast-download API requires paid membership. [Anna’s Archive API](https://annas-archive.gl/dyn/api/fast_download.json)
- **Google Drive:** connect in onboarding, the library, or Settings. Select multiple books with Google Picker, or upload local originals to the Entangle Library folder. Entangle keeps each book's indexed text and connections on this device. [Android OAuth setup](docs/development-setup.md#enable-google-drive-for-an-android-build)
- **Reader:** swipe left to turn a PDF page or right to draw the previous sheet back over the current page. The paper follows the drag and settles when released. The reader fits complete pages, supports 1–5× zoom and pan, and saves reading positions and annotations.
- **Word lookup:** hold a word to see offline English definitions from Princeton WordNet 3.1 and matching excerpts from your books. Printed-word selection is available on Android 15/API 35+ for PDFs with selectable text. Text view supports lookup on earlier versions.
- **Connections:** double-tap a passage to inspect six epistemically distinct channels: typed assertion relationships/contradictions, same-concept mentions ranked by concept specificity, ONNX dense semantic similarity (or lexical projection when unembedded), contextual wording/phrase overlap, FTS5/BM25 matches, and resolved bibliographic citations. Open Details to inspect both excerpts. Choose **Read Book** to open the cited location in the bottom reader dock. Optional OpenRouter review can explain wording candidates. Use the book filter to focus on other sources. Thumbs up and down apply a bounded local preference boost/demotion without overriding strong retrieval or grounded claim evidence. Repeated ratings between the same two books also gently nudge unrated pairs between those books. Tap the selected thumb to clear the rating.
- **Knowledge graph:** open it from Home or from a reader passage. Search for a concept such as Cerebellum, select “Source relationships” to browse the predicates extracted from your imported sources, and open an edge to inspect its evidence. The graph also supports co-occurrence, saved reader interpretations and paths between concepts.
- **Ask library:** retrieve and compare exact passages across the library or a chosen set of books. Every source links to its location. Optionally import a supported GGUF for on-device answers that cite the retrieved passages.
- **Settings:** persisted paper/light/night/system appearance, paper fold, screen-awake behavior, original PDF defaults, connection underlines, text size/typeface/spacing, and OpenRouter configuration with a free-model filter and encrypted BYOK storage.
- **Storage:** Rust owns SQLite/FTS5 and transactional migrations. Existing libraries refresh generated assertions in background batches while keeping passage IDs, reading positions, annotations and reviewed claims.

### Read a connected book

Open a connection and choose **Read Book**. The bottom dock opens at the cited page. Expand it to scroll, zoom, or jump to another page in the same book. Collapse it to continue in the primary reader and expand it again to pick up where you left off. Phones and tablets use the same controls. If Drive cannot supply the original, the dock shows the indexed text available on the device.

### Keep a recovery file

Use **Settings → Recovery files** to export an encrypted `.etg2` file. Keep the file and its recovery code somewhere you can access after reinstalling. The file contains your library index, annotations, and positions. Keep original books separately. A new or empty library can verify and import the file.

### Bringing a Discover download into your library

For a browser download, return to Discover and choose **Import a file from device**. For a direct HTTPS file link, choose **Download from link**. Android transfers the file in the background. Open **Discover → Downloads** to see progress and choose **Add to library** when a supported document finishes downloading. Both paths make a private copy for reading and indexing.

Discover’s download list shows transfers started with **Download from link**. Your browser keeps its own download history. On Android 10 and later the direct transfers are saved under `Downloads/Entangle/`, with a separate folder per transfer to preserve duplicate filenames. On Android 8 and 9 they use Entangle’s app-specific external downloads directory.

## Build and run

See [development setup](docs/development-setup.md) for the pinned SDK/NDK/Rust dependencies.

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk # adapt to your host
android/gradlew -p android assembleDebug
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n dev.entangle.app/.MainActivity
```

The debug APK includes `arm64-v8a` and `x86_64`. Use `-PrustAbis=arm64-v8a` or `-PrustAbis=x86_64` for one ABI. Gradle generates the Kotlin UniFFI bindings and compiles the Rust/SQLite/llama.cpp libraries. Linux builds require CMake, Clang/libclang, cargo-ndk 4.1.2, Rust 1.96.1 and NDK 28.2.13676358.

```bash
cd rust
cargo test --workspace --locked
cargo clippy --workspace --all-targets --all-features --locked -- -D warnings
cargo fmt --all --check
cd ..
android/gradlew -p android ktlintCheck lintDebug testDebugUnitTest
python3 -m unittest discover -s docs/benchmarks
# Connected physical phone: no display size/density overrides.
adb -s YOUR_PHONE_SERIAL shell am instrument -w -r \
  -e class dev.entangle.app.NativeIntegrationTest,dev.entangle.app.ConnectedPhoneRetrievalTest,dev.entangle.app.WordDictionaryTest,dev.entangle.app.OpenRouterContractTest,dev.entangle.app.ConnectedPhoneMedicalTest \
  dev.entangle.app.test/androidx.test.runner.AndroidJUnitRunner
```

A genuine model smoke test can be run separately; it never downloads a model automatically:

```bash
cd rust
ENTANGLE_TEST_MODEL=/absolute/path/model.gguf cargo test -p entangle-inference --locked -- --include-ignored
```

## Repository

```text
android/app/                Native Android app with layered domain/data/core/feature/UI packages
rust/entangle-core/         Parsers, chunking, checkpointing, SQLite/FTS5, concepts, graph and annotations
rust/android-bindings/     UniFFI DTOs and Kotlin-facing storage/inference APIs
rust/entangle-inference/    Modular optional llama.cpp GGUF adapter
infrastructure/android-build/  Builds, reference checkout, dependency audit and device tests
models/                    Model policy and tested candidate; no committed weights
docs/                      Architecture, data model, setup, decisions, dependency audit and results
Refrence/Ferrous/           Intact upstream reference clone, excluded from this repository
```

## Current limits

Android 15 and later index PDFs in small page batches. Drive originals must fit the selected cache budget to be indexed or fully downloaded. Imports that use the legacy parser have a 64 MiB source limit and bounded text and archive extraction. Entangle can display scanned pages in original PDFs. Text search covers selectable text because Entangle does not perform OCR. Protected PDFs/EPUB DRM are not bypassed. Text input is UTF-8; automatic legacy-encoding detection is not included.

Local assertion connections use the concepts and predicates detected by clause rules, so coverage depends on the source wording and active domain vocabulary. Passage connections keep BM25 text matches, wording/context matches, concept mentions, typed relationships, bibliographic citations and ONNX dense similarity as distinct channels over SQLite (without an external vector index), hydrating unique candidate contexts in bounded batches. Import a local MiniLM ONNX ZIP from **Settings → Terminology & Embeddings** to index the whole library in the background. WorkManager resumes from committed batches. The reader uses lexical projections for passages that await embedding. [Model bundle and import instructions](docs/local-inference.md) Optional OpenRouter explanations require quotes from two distinct passages, reject invented locations and retain negation. The internal local-model adapter accepts supported instruction GGUFs below 512 MiB, uses a 2,048-token context and at most 256 output tokens, and permits one request at a time. [Knowledge engine benchmark](docs/knowledge-engine-benchmark.md) and [candidate evaluation workflow](docs/benchmarks/evaluate_connections.py) are kept up to date with host and Redmi K50i validation results.

Legacy S3 and WebDAV records remain in the library. If an original is still on the device, its book menu can upload it to Google Drive. [Drive document lifecycle](docs/architecture.md#google-drive-and-originals)

Removing the app removes its private library; keep original source documents. Duplicate imports create separate entries. Highlights retain exact quotes and passage identity; repeated identical quote text in a passage is highlighted at each matching occurrence.

See the [OpenRouter and retrieval decision](docs/decisions/0005-passage-review-and-openrouter.md), [reader redesign and PDF validation](docs/reader-redesign.md), [architecture](docs/architecture.md), [data model](docs/data-model.md), [dependency review](docs/dependencies.md), [local inference](docs/local-inference.md), [build results](docs/build-results.md), and [base audit](docs/base-project-review.md).

The bundled English dictionary is derived from the [Princeton WordNet 3.1 archive](https://wordnetcode.princeton.edu/wn3.1.dict.tar.gz). The generator and original license are included. [Generator](infrastructure/android-build/build-dictionary.py) · [WordNet license](android/app/src/main/assets/dictionary/LICENSE-WordNet.txt)

Ferrous's MIT copyright and license remain in its clone and [docs/ferrous-LICENSE](docs/ferrous-LICENSE). No Ferrous implementation is copied; its Flutter/Hive stack is a reader reference. The new Entangle source distribution license remains unselected; dependency notices do not automatically license unrelated new source.
