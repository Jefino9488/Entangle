# Persistent source and knowledge data model

The Rust-owned SQLite schema has transactional migrations through v6. The library starts empty.

| Entity | Persistent responsibility |
| --- | --- |
| Document | UUID, title, private path, media type, import timestamp, ingestion status/error, indexed count, optional category and last-read timestamp |
| Category | User-created, case-insensitively unique name; deleting a category keeps its books uncategorized |
| DocumentEdition | Specific imported edition identity, separate from logical document |
| Passage | Exact extracted text, section, actual PDF page or nullable reflow page, ordinal, offsets, extraction method/version |
| ReadingPosition | Zero-based PDF page or reflow passage ordinal, independent scroll offset |
| ExtractionQueue | Staged extraction rows and remaining indexing checkpoint |
| Concept | Canonical Unicode-normalized identity and display label |
| ConceptAlias | Actual alternative spelling observed in source text |
| ConceptMention | Concept occurrence with exact original extracted-passage UTF-8 byte offsets |
| Relationship | Domain-independent typed concept pair |
| Assertion | Source-edition-specific claim, provenance, verification status, confidence and processing version |
| Evidence | Exact passage and available quote offsets supporting an assertion |
| Annotation | Highlight/note/bookmark, original document/passage/reader page, exact quote, note, color and creation time |
| PassagesFTS | FTS5 external-content index maintained by source insert/update/delete triggers |

Each source import currently creates one initial edition and a distinct UUID. Multiple-edition reconciliation/content-hash deduplication is not implemented; separate imports remain separate sources. Removing/retrying source data cascades/prunes related mentions, evidence and graph rows while preserving unrelated documents.

## Source conventions

Reader pages are zero-based. PDF citation pages are one-based and come from the real parser. EPUB/DOCX/HTML/Markdown/text citations retain a section/passage locator with a null page rather than an invented page number.

Text offsets in Rust address UTF-8 bytes in the extracted page/section or passage. They do not address PDF file bytes or Kotlin UTF-16 indexes. Plain-text extraction offsets are verified to slice the exact original UTF-8 source after batching/restart. Rich-format extraction retains processing method/version and page/section context. PDF paragraph extraction preserves page-relative byte offsets. Android API 35+ resolves visible paragraph lines with PdfRenderer search bounds, normalized to page coordinates; these transient display bounds share the image transform. Earlier Android versions use the selectable text view for connection interaction. EPUB CFIs are not implemented.

Annotations retain exact selected quotes and passage identity. Highlight presentation currently marks matching occurrences of that quote in the passage; selection-offset disambiguation for repeated identical text is a later enhancement.

## Evidence and verification

Observed concept mentions produce `SAME_CONCEPT` references to other documents. The reader uses `CONTEXTUAL_TEXT_MATCH` retrieval across indexed books and other passages in the same book. FTS5/BM25 shortlists are ranked by full-paragraph weighted term coverage; a match needs at least three distinct terms and adequate coverage. Self-links and isolated word/alias matches are rejected. These candidates are labelled `contextual-match-unreviewed`. Short standalone headings do not provide paragraph context and are not indexed as concepts. Observed concept pairs produce `CO_OCCURS_WITH` graph relationships, with separate assertions and evidence. Verification states explicitly identify observed text/co-occurrence. No model inference is promoted into an accepted graph fact.

Different source explanations retain their own passages and assertions. Reader-saved claims use the `reader` provenance and `reader-interpreted` status. Saving requires two concepts that occur in the cited passage and a verbatim excerpt. Legacy evidence without stored quote spans displays the indexed passage text.


## Checked citation quotations

OpenRouter review responses can refer only to client-supplied source/candidate IDs. Every accepted connection carries two exact source quotations, each at least four distinct words, from different passages. Citation records contain the actual SourcePassage, reading/related-source role and exact original extracted-text UTF-8 start/end offsets. Whitespace-normalized matching maps back to original character/byte positions. A quote cannot silently drop nearby preceding negation. A book/page/passage action opens the actual cited location.

Generated relationship types and explanations remain machine-reviewed suggestions, separate from persisted observed co-occurrence assertions. Review caching is private Android cache storage keyed by prompt version, selected model, excerpt/context contents and edition identities; the Rust-owned library database remains authoritative for source locations.
