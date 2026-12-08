# Persistent source and knowledge data model

The Rust-owned SQLite schema has transactional migrations through v14. The library starts empty.

| Entity | Persistent responsibility |
| --- | --- |
| Document | UUID, title, private path, media type, import timestamp, ingestion status/error, indexed count, category and last-read timestamp. Source fields record the provider, Drive file ID, revision signature, original SHA-256, size and local cache state. |
| Category | User-created, case-insensitively unique name; deleting a category keeps its books uncategorized |
| DocumentEdition | Specific imported edition identity, separate from logical document |
| Passage | Exact extracted text, section, actual PDF page or nullable reflow page, ordinal, offsets, extraction method and independent assertion-index version |
| ReadingPosition | Primary reader's zero-based PDF page or reflow passage ordinal and scroll offset. The secondary dock saves its active citation, page and detent separately in Android saved state. |
| ExtractionQueue | Staged extraction rows and remaining indexing checkpoint |
| Concept | Canonical Unicode-normalized identity and display label |
| ConceptAlias | Actual alternative spelling observed in source text |
| ConceptMention | Concept occurrence with exact original extracted-passage UTF-8 byte offsets |
| Relationship | Domain-independent typed concept pair |
| Assertion | One occurrence of a source-edition relationship with condition, modality, negation, provenance, review status, confidence and processing version |
| Evidence | Exact passage and available quote offsets supporting an assertion |
| ConnectionFeedback | One reversible helpful or unhelpful vote per unordered passage pair, with an update timestamp and foreign keys to both passages |
| Annotation | Highlight/note/bookmark, original document/passage/reader page, exact quote, note, color and creation time |
| Terminology | Imported term/code mappings and separate synonym, abbreviation, morphology and broader/narrower links |
| PassageEmbedding | Legacy lexical projections and experimental GGUF rows |
| SemanticModel | Selected ONNX bundle fingerprint, model ID, model version, dimensions, embedding version, automatic indexing state and last error |
| SemanticVector | One L2-normalized float32 vector per passage for the selected fingerprint, dimensions and embedding version, with a byte checksum |
| BibliographicReference | Citation text, source passage when available, identifiers and resolved target document |
| PassagesFTS | FTS5 external-content index maintained by source insert/update/delete triggers |

Each import creates one initial edition and a distinct UUID. Separate imports remain separate sources. Removing or retrying source data prunes related mentions, evidence, graph rows and passage ratings. The v11 migration retains legacy assertion-index values and schedules them for a refresh. Each transaction updates the assertion rows and advances at most 32 passage checkpoints. It preserves passages, reading positions, annotations, neural vectors, reader claims and assertions with reviews or saved references.

## Source conventions

Reader pages are zero-based. PDF citation pages are one-based and come from the real parser. EPUB/DOCX/HTML/Markdown/text citations retain a section/passage locator with a null page rather than an invented page number.

Text offsets in Rust address UTF-8 bytes in the extracted page/section or passage. They do not address PDF file bytes or Kotlin UTF-16 indexes. Plain-text extraction offsets are verified to slice the exact original UTF-8 source after batching/restart. Rich-format extraction retains processing method/version and page/section context. PDF paragraph extraction preserves page-relative byte offsets. Android API 35+ resolves visible paragraph lines with PdfRenderer search bounds, normalized to page coordinates; these transient display bounds share the image transform. Earlier Android versions use the selectable text view for connection interaction. EPUB CFIs are not implemented.

Annotations retain exact selected quotes and passage identity. Highlight presentation currently marks matching occurrences of that quote in the passage; selection-offset disambiguation for repeated identical text is a later enhancement.

## Evidence and verification

Observed concept mentions produce `SAME_CONCEPT` references to other documents. Passage connections first collect typed assertions that share a concept and carry exact evidence in two passages. They also include `CONTEXTUAL_TEXT_MATCH` or `SHARED_PHRASE` candidates from the wording index. Co-occurring concept pairs retain separate `CO_OCCURS_WITH` assertions and evidence. Ratings affect passage ranking and record usefulness independently of assertion review.

Generated typed assertion IDs incorporate the passage, relationship, clause start, evidence span, polarity, modality and condition. Opposing claims with different conditions or certainty receive a qualification difference. Terminology joins accept exact concepts, synonyms, abbreviations and terminology mappings. Morphological and hierarchical links remain available for inspection.

The v12 migration creates new model and vector tables and retains existing passage and embedding rows. Indexing finds passages with no compatible vector and commits each batch in a single SQLite transaction. Foreign keys delete vectors when a passage or model is removed. A passage text change invalidates its vector. The writer verifies the fingerprint, dimensions, embedding version and passage text again before committing. A job audits persisted vector checksums before resuming, and dense retrieval independently checks bytes before scoring.

The dense channel exactly scans eligible vectors for the selected model. It excludes the source and applies the cross-book constraint before scoring. A source without a valid vector uses the existing BM25 and lexical projection fallback. Independently ranked BM25 text matches and phrase/context matches are available throughout indexing. Bibliographic title matching requires a unique normalized title. Outgoing citation cards with a document-level target open its first indexed passage and label the destination as the book start.

Different source explanations retain their own passages and assertions. Reader-saved claims use the `reader` provenance and `reader-interpreted` status. Saving requires two concepts that occur in the cited passage and a verbatim excerpt. Legacy evidence without stored quote spans displays the indexed passage text.


## Checked citation quotations

OpenRouter review responses can refer only to client-supplied source/candidate IDs. Every accepted connection carries two exact source quotations, each at least four distinct words, from different passages. Citation records contain the actual SourcePassage, reading/related-source role and exact original extracted-text UTF-8 start/end offsets. Whitespace-normalized matching maps back to original character/byte positions. A quote cannot silently drop nearby preceding negation. A book/page/passage action opens the actual cited location.

Generated relationship types and explanations remain machine-reviewed suggestions, separate from persisted observed co-occurrence assertions. Review caching is private Android cache storage keyed by prompt version, selected model, excerpt/context contents and edition identities; the Rust-owned library database remains authoritative for source locations.

## Remote source compatibility

Earlier source provider values and locators are retained. Schema v14 adds missing source columns to early schema-13 databases. S3 and WebDAV locators are archival metadata. Entangle can read their cached files and indexed passages. Existing Drive MD5 or revision fingerprints remain valid when they identify the same bytes. New imports record the current revision and Drive checksum when available, along with a locally computed SHA-256.
