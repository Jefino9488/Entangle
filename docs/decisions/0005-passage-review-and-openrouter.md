# Passage review and OpenRouter

Decision date: 2026-11-25 (updated 2026-12-02 for schema v12 hybrid retrieval). OpenRouter is the initial remote connector; credentials start empty and are entered by the user. The supplied chat key was not used, stored or embedded.

> **Status (2026-12-02):** FastEmbed-rs 7.8.0 + ONNX Runtime 1.24.3 dense semantic retrieval (using user-imported MiniLM weights in SQLite `semantic_vectors`) and multi-channel grouped retrieval (`grouped_passage_relations()`) are now implemented in schema v12, superseding the original lexical-only limitation noted below. Cross-encoder reranking (`TextRerank`) was assessed against the benchmark candidate pool and omitted from production because candidate recall@20 is already 28/28 without requiring a second model.

The earlier reader inferred useful connections from a shared keyphrase, including nested single-word aliases. That establishes topical overlap, not passage meaning. The replacement separates retrieval, semantic review and quotation validation.

## Chosen pipeline

1. Rust/SQLite retrieves at most 64 BM25 candidates from full paragraph text. Weighted term coverage and density reject isolated word matches and require at least three independent shared terms. FTS5 vocabulary statistics discount common terms. Same-page neighbouring passages provide explicit, separately located context.
2. A bounded native cache reuses results for visible passages, invalidating when source indexing changes. Reflow books query only the visible passage. No model request runs while merely reading or seeing underlines.
3. On double-tap, configured OpenRouter reviews up to six candidates in one bounded request. It must explain a specific relationship in one sentence and return an exact quote from each side using only supplied citation IDs.
4. The client rejects unknown IDs, same-passage double citations, short/invented quotations, generic “both mention” explanations, incomplete responses and quotes that omit preceding negation. Whitespace matching maps quotes back to exact original UTF-8 offsets. Book, edition, page and passage identities are resolved locally.
5. Validated reviews are cached privately for 24 hours, with at most 32 files. Model, prompt version, source/context text and edition identities participate in the cache key. Source deletion/reindexing clears cached reviews.

A local lexical candidate is labelled unreviewed. AI-reviewed results explicitly state that source quotations were checked; quotation provenance does not prove that every generated inference is true. No generated clinical claim becomes a verified graph assertion.

## Options researched

| Option | Fit for this app | Decision |
| --- | --- | --- |
| SQLite BM25 plus bounded remote semantic review | Uses the existing offline index; one small request per uncached interaction; no additional model weights | Implemented now |
| Sentence Transformers retrieve-and-rerank | Mature reference design for efficient retrieval followed by pairwise relevance scoring | Adopted the staged architecture |
| FastEmbed-rs / ONNX embeddings and rerankers | Apache-2.0 Rust library with quantized models; embeddings shipped in schema v12, reranker omitted for now | Embeddings implemented (schema v12); `TextRerank` deferred (recall@20 already 28/28 without a second model) |
| pgvector / hosted vector database | Useful server-side retrieval; introduces a PostgreSQL service and data synchronization for a local SQLite Android reader | Deferred |

*(Historical 2026-11-25 note — superseded by schema v12 ONNX dense retrieval)*: At decision time the native stage was purely lexical; dense embeddings are now implemented alongside BM25, wording, same-concept, typed assertions and bibliographic channels, with lexical projections used as a fallback for passages awaiting embedding. Semantic review still considers the full candidate/context excerpts, not a single shared word.

## OpenRouter configuration

Settings offer an empty password field, encrypted key storage/removal, live model refresh/search, a free-only toggle, explicit model selection, connection testing and an opt-in review toggle. Keys are encrypted with Android Keystore AES-GCM and are absent from source code, logs, saved Compose state and AppState.

The catalog is fetched without a key. Free status requires zero input, output and request pricing; negative dynamic-router prices and unknown prices are excluded. Free-only requests include a zero prompt/completion provider price ceiling. There is no automatic paid model fallback. Structured output is requested where the chosen model supports it; the same client validation applies to all responses.

The selected paragraph, bounded neighbouring excerpts, candidate excerpts and source labels are sent to the official HTTPS endpoint when review is enabled. The source PDF files and local filesystem paths are not uploaded. Timeouts, cancellable connections, response limits and cached reviews keep this optional step bounded. Network failures leave contextual matches clearly unreviewed.

## Primary sources

- [Sentence Transformers: retrieve and rerank](https://www.sbert.net/examples/sentence_transformer/applications/retrieve_rerank/README.html)
- [FastEmbed-rs implementation and dependencies](https://github.com/Anush008/fastembed-rs)
- [Qdrant: using cross-encoder rerankers on a candidate subset](https://qdrant.tech/documentation/fastembed/fastembed-rerankers/)
- [OpenRouter model catalog, pricing and sentinel values](https://openrouter.ai/docs/api_reference/models)
- [OpenRouter structured outputs](https://openrouter.ai/docs/guides/features/structured-outputs)
- [OpenRouter provider price limits](https://openrouter.ai/docs/guides/routing/provider-selection)
- [pgvector: PostgreSQL vector similarity search](https://github.com/pgvector/pgvector)

## Validation

Native regression tests cover isolated words/nested aliases, contextual matches, UTF-8 offsets, cache invalidation and migrations. Phone contract tests cover empty/encrypted credentials, free pricing, request guards, quotation/negation checks, invented IDs, duplicate citations, incomplete responses and review cache reuse. Public model catalog requests need no credential.

On the connected Redmi K50i with both supplied medical PDFs indexed, a full-paragraph lookup measured 47 ms cold and 2 ms cached. No emulator was used for this feature's checks. Live authenticated generation requires the user to enter their own key; the review protocol is tested with controlled responses without using the posted credential.
