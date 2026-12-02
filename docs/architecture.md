# Working MVP architecture

Entangle has one native Android application module and three Rust crates. All library, reader, reference, knowledge and assistant screens consume actual imported records. Product fixtures and demo content were removed when the user's scope expanded from initialization to a working MVP.

```mermaid
flowchart TD
    UI[Compose library / reader / references / graph / assistant] --> VM[ViewModel and StateFlow]
    VM --> Repo[Kotlin IO repositories]
    SAF[Android document picker] --> Files[Streamed private source / model copies]
    Repo --> FFI[Generated UniFFI / JNA]
    Worker[WorkManager ingestion worker] --> FFI
    FFI --> Core[Rust processing and SQLite ownership]
    Files --> Parsers[PDF / EPUB / DOCX / Markdown / HTML / text parsers]
    Parsers --> Queue[SQLite extraction staging / checkpoints]
    Core --> Queue
    Queue --> Index[Passages / FTS5 / concepts / source graph]
    Repo --> PDF[Android PdfRenderer bounded page preview]
    FFI --> Model[Optional local llama.cpp session]
    Index --> Evidence[Ranked source passages]
    Evidence --> Model
    Model --> Answer[Answer with valid source citation IDs]
    Evidence --> UI
    Answer --> UI
```

## Ownership and processing

`entangle-core` exclusively owns `library.sqlite`, schema migrations and source indexing. Android never opens it through Room. A native engine owns a mutex-protected connection, foreign keys, WAL, a finite busy timeout, a 64 MiB mmap window (`PRAGMA mmap_size=67108864`) and a 4 MiB SQLite cache budget (`PRAGMA cache_size=-4096`). Calls run through Kotlin IO coroutines. WorkManager owns scheduling in its separate Android database; it processes at most 32 staged passages per native call (and batches semantic vector writes cleanly) and yields between calls.

Transactional migrations through schema v12 preserve existing records, reading positions, annotations and reviewed claims. Unsupported future versions fail visibly. The import adapter streams a 64 KiB buffer into private storage and assigns a UUID. Extraction uses specialized parsers, preserves page/section locations and stages results in SQLite. Indexing batches commit passages, FTS entries, mentions, assertions and evidence together, with checkpoints surviving process restarts. A pause requested through another database connection survives extraction staging. Explicit resumes replace a finishing paused worker to avoid losing a resume request.

Parsing/indexing bounds are 64 MiB sources, 64 MiB extracted text, 10,000 passages and128 MiB expanded archive content. Exceeding a bound fails before staged indexing rather than returning a silently truncated ready document. The initial parsing step is bounded but synchronous; indexing is checkpointed after extraction. OCR is not included, and scanned-only sources retain their visual reader while reporting the indexing limitation.

## Reading and references

PDF pages are rendered with Android PdfRenderer; each bitmap is bounded to 4.5 million pixels (~18 MB RGBA) and native page/file/renderer handles are closed. Reflow formats use actual extracted passages. The reader supports contents, search, exact text selection, notes/highlights/bookmarks and persistent source locations.

Home, Discover, Reader and Settings use bottom navigation on compact windows and a rail on wider windows. Navigation is hidden while reading. Complete pages share a fit/zoom/pan transform with their original-coordinate dotted underlines. All widths use an independent reference bottom sheet opened by a passage double-tap. List/preview navigation and dismissal preserve the primary page, zoom and scroll; the explicit “Read book” action follows a source. PDF paragraph boundaries retain exact page-relative byte offsets. Settings are stored separately in private Android preferences; categories and recent-read metadata remain in Rust-owned SQLite.

## Concepts and graph

The deterministic keyphrase extractor is domain-independent: it normalizes Unicode concepts, indexes aliases and exact UTF-8 mention spans, and ranks phrase candidates using lexical evidence. It does not pretend to be a trained entity model. Mentions retain actual source passages.

The graph stores `CO_OCCURS_WITH` edges among at most eight selected concepts per passage (28 edges). The domain profile vocabulary and sentence rules also produce subject–predicate–object assertions, including detected modality and negation. Each typed assertion keeps its source edition and exact sentence. The projection accepts domain predicates and the graph shows them under “Source relationships”. Readers can inspect other explanations and differing wording at the source.

The Home graph shows ranked concepts and connected groups, and opens a bounded neighborhood or a weighted path between concepts. Android requests graph summaries and loads evidence on demand in cursor-based pages. The reader accepts a typed interpretation between two concepts indexed in the cited passage. Rust validates the quote, stores provenance on the assertion, and supports removal of reader-authored assertions.

## Assistant and inference

Ask library performs FTS retrieval and returns exact excerpts with navigation links. Results present the highest-ranked passage from each matching book before adding a second passage from any book. The user can scope a question to selected books. Optional model mode supplies numbered, bounded evidence to the local llama.cpp adapter. Generation restricts citations to source IDs retained in the prompt. Readers can inspect the corresponding source cards.

GGUF weights are imported through SAF, validated and stored privately. The runtime rejects concurrent requests, caps model file size/context/output/threads/deadline, observes cancellation between decode batches/tokens, and drops model/context/backend memory after each request. Android memory-pressure callbacks cancel inference and release reader previews. The local GGUF module creates no permanent model pool. Optional OpenRouter review is a separate HTTP connector.

## Privacy and boundaries

Local reading works without an account. The optional OpenRouter connector uses INTERNET permission and a user-entered key to review selected excerpts. No key is bundled, no application-owned backend is used, and no telemetry is sent. App storage is under `noBackupFilesDir`; cloud backup/device-transfer rules exclude application data. A cloud document provider may download a chosen file during SAF import; after the copy, Entangle reads local bytes. Model weights and user sources are excluded from Git and APK assets.

Domain/data/UI separation remains in Kotlin packages; Rust processing, bindings and inference are separate crates. Empty modules, a second database engine, DuckDB, an external ANN/vector database (such as HNSW/USearch) and a custom renderer/runtime are avoided; dense FastEmbed/ONNX embeddings live directly in SQLite `semantic_vectors` and are scanned sequentially. See the decision records, source model and dependency audit.


## Contextual retrieval and OpenRouter

The reader surfaces six epistemically distinct channels via `grouped_passage_relations()`: typed assertions/contradictions, same-concept mentions (weighted by concept specificity), semantic similarity (FastEmbed ONNX dense embeddings over `semantic_vectors`, falling back to lexical projections when unembedded), contextual wording/phrase overlap, FTS5/BM25 lexical matches, and resolved bibliographic citations. Partial indexes cover `SAME_AS` links and typed non-`CO_OCCURS_WITH` assertions to avoid co-occurrence scans during retrieval. Every unique candidate passage across all groups has its neighbouring page/ordinal context hydrated once in bounded 32-passage SQL batches while preserving duplicate appearances, scores and epistemic labels across channels.

Upvotes and downvotes apply a bounded, relevance-scaled preference nudge (and a sub-0.10 book preference adjustment after repeated net votes) so feedback breaks near-ties locally without overriding strong retrieval or grounded claim evidence. Reopening a connection sheet or mutating passages, concepts, assertions, semantic models/vectors or feedback invalidates native caches via `PRAGMA data_version` and `connection.total_changes()`.

The contextual wording channel queries `passage_terms` using observed surface tokens plus stemmed prefixes across bounded FTS5 candidate sets (`ORDER BY rank`), requiring at least three distinct shared terms or rare multi-word phrases. A 48-entry `relation_cache`, a 24-entry `grouped_cache`, retrieval metadata and the graph projection track database epochs and explicit mutations automatically. Reflow readers request anchors for the visible passage only.

OpenRouter is optional and disabled until configured. Model catalog requests are public and carry no key. Free filtering requires zero prompt, completion and request prices; dynamic/unknown prices do not qualify. Free-only completion requests enforce zero prompt/completion max_price. Selected wording matches and limited nearby context are sent in one bounded batch of up to six candidates, with a constrained JSON schema where supported.

The client requires a concrete single-sentence explanation, meaningful exact quotes from two different passages, known citation IDs, and retained negation. Pages, editions and UTF-8 quote offsets are resolved locally. Results are labelled AI-reviewed/quotations-checked rather than independently verified facts. Local candidates stay explicitly unreviewed. HTTP failures retain local results, cancellation disconnects the request, and repeated validated reviews use a bounded 24-hour private cache. Source removal/reindexing clears the review cache.

API keys use Android Keystore AES-GCM encryption in private preferences; plaintext credentials are excluded from saved Compose state and AppState. HTTPS redirects are disabled and credentials only reach the fixed official OpenRouter endpoint.

## Future server processing and cloud storage

The Android reader uses a materialized source file. `DocumentSourceStorage` manages source bytes by document ID, `DocumentIngestionProcessor` returns indexing progress to WorkManager, and `PassageConnectionRepository` serves passage connections, evidence and ratings to the ViewModel. The current adapters use private files and UniFFI. The platform-independent Rust engine can also be called by a future worker that stages source bytes on its host.

A future remote implementation can store source objects by library, document and edition ID and return versioned indexing results. Keep the original source and its locator coordinates associated with the edition, and bring both back to the client for offline reading. Use document ID, edition ID and processing version to scope retries so jobs can be safely repeated. Keep original bytes and the derived index independently replaceable.

Future sync needs a per-library authorization model and explicit upload consent. Preserve source IDs and exact quote offsets across replicas. Record rating changes and source deletions as versions or tombstones so an offline replica can reconcile them. The first rollout can provide optional source backup or remote indexing independently through the existing boundaries. Cloud storage, job transport and sync are future implementation work.
