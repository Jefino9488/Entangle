//! Stable Kotlin DTOs; core SQLite and parser internals never cross the boundary.
mod inference;
mod semantic;
mod speech;
use entangle_core::{self as core, Store};
use std::path::PathBuf;
use std::sync::{atomic::AtomicBool, Arc, Mutex, MutexGuard};

uniffi::setup_scaffolding!();

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum EngineError {
    #[error("{detail}")]
    Storage { detail: String },
    #[error("{detail}")]
    Validation { detail: String },
    #[error("{detail}")]
    Embedding { detail: String },
    #[error("Semantic indexing is already running")]
    IndexBusy,
}
impl From<core::CoreError> for EngineError {
    fn from(error: core::CoreError) -> Self {
        match error {
            core::CoreError::Validation(detail) => Self::Validation { detail },
            other => Self::Storage {
                detail: other.to_string(),
            },
        }
    }
}

#[derive(uniffi::Record)]
pub struct EngineStatus {
    pub engine_version: String,
    pub schema_version: u32,
    pub document_count: u32,
    pub fts5_enabled: bool,
}
#[derive(uniffi::Record)]
pub struct DocumentRecord {
    pub id: String,
    pub title: String,
    pub local_path: String,
    pub media_type: String,
    pub page_index: u32,
    pub scroll_offset: u32,
    pub ingestion_state: String,
    pub indexed_passages: u32,
    pub error: Option<String>,
    pub category_id: Option<String>,
    pub last_read_at: Option<String>,
    pub suggested_category_id: Option<String>,
    pub classification_confidence: f64,
    pub source_provider: String,
    pub source_locator: Option<String>,
    pub remote_etag: Option<String>,
    pub content_hash: Option<String>,
    pub file_size_bytes: u64,
    pub cached_locally: bool,
    pub last_accessed_at: Option<String>,
    pub reading_status: String,
    pub total_pages: u32,
    pub rating: Option<u32>,
    pub author: Option<String>,
    pub series_name: Option<String>,
    pub series_index: Option<f64>,
    pub description: Option<String>,
    pub progress_fraction: Option<f64>,
    pub finished_at: Option<String>,
}

#[derive(uniffi::Record)]
pub struct PdfDocumentMetadataRecord {
    pub title: Option<String>,
    pub author: Option<String>,
    pub subject: Option<String>,
    pub keywords: Option<String>,
}

#[derive(uniffi::Record)]
pub struct VaultRestoreReportRecord {
    pub categories_restored: u32,
    pub documents_restored: u32,
    pub annotations_restored: u32,
    pub feedback_restored: u32,
    pub assertions_restored: u32,
}

#[derive(uniffi::Record)]
pub struct DomainCategoryTemplateRecord {
    pub name: String,
    pub keywords: Vec<String>,
}

#[derive(uniffi::Record)]
pub struct DomainProfileRecord {
    pub id: String,
    pub name: String,
    pub description: String,
    pub default_categories: Vec<DomainCategoryTemplateRecord>,
    pub relationship_vocab: Vec<String>,
    pub search_lens_default: Option<String>,
    pub is_active: bool,
    pub is_builtin: bool,
}

#[derive(uniffi::Record)]
pub struct KnowledgeScopeRecord {
    pub id: String,
    pub domain_id: Option<String>,
    pub name: String,
    pub scope_type: String,
    pub parent_id: Option<String>,
}

#[derive(uniffi::Record)]
pub struct ClassificationResultRecord {
    pub document_id: String,
    pub assigned_category_id: Option<String>,
    pub suggested_category_id: Option<String>,
    pub suggested_category_name: Option<String>,
    pub confidence: f64,
    pub reason: String,
}

#[derive(uniffi::Record)]
pub struct SemanticAssertionRecord {
    pub id: String,
    pub subject_id: String,
    pub subject_label: String,
    pub predicate: String,
    pub object_id: String,
    pub object_label: String,
    pub modality: String,
    pub negated: bool,
    pub condition_text: String,
    pub review_status: String,
    pub provenance: String,
    pub confidence: f64,
    pub claim_summary: String,
    pub document_id: String,
    pub document_title: String,
    pub passage_id: String,
    pub page_number: Option<u32>,
    pub excerpt_quote: String,
}

#[derive(uniffi::Record)]
pub struct ScoreBreakdownRecord {
    pub lexical: f64,
    pub concept: f64,
    pub relation: f64,
    pub vector: f64,
    pub bibliographic: f64,
}

#[derive(uniffi::Record)]
pub struct RetrievalWeightsRecord {
    pub profile_key: String,
    pub lexical_weight: f64,
    pub concept_weight: f64,
    pub relation_weight: f64,
    pub vector_weight: f64,
}

#[derive(uniffi::Record)]
pub struct TerminologyMappingRecord {
    pub id: String,
    pub concept_id: String,
    pub system: String,
    pub code: String,
    pub preferred_term: String,
    pub confidence: f64,
    pub provenance: String,
    pub source_detail: String,
}

#[derive(uniffi::Record)]
pub struct ConceptEquivalenceRecord {
    pub id: String,
    pub source_concept_id: String,
    pub target_concept_id: String,
    pub target_label: String,
    pub relation_kind: String,
    pub confidence: f64,
    pub provenance: String,
    pub evidence_note: String,
}

#[derive(uniffi::Record)]
pub struct ConceptIdentityRecord {
    pub concept: ConceptRecord,
    pub aliases: Vec<String>,
    pub terminology_mappings: Vec<TerminologyMappingRecord>,
    pub equivalences: Vec<ConceptEquivalenceRecord>,
}

#[derive(uniffi::Record)]
pub struct DocumentIdentifierRecord {
    pub id: String,
    pub document_id: String,
    pub id_type: String,
    pub id_value: String,
    pub normalized_value: String,
    pub source: String,
}

#[derive(uniffi::Record)]
pub struct BibliographicReferenceRecord {
    pub id: String,
    pub source_document_id: String,
    pub source_document_title: String,
    pub source_passage_id: Option<String>,
    pub raw_citation: String,
    pub cited_title: Option<String>,
    pub cited_authors: Option<String>,
    pub cited_year: Option<String>,
    pub cited_doi: Option<String>,
    pub cited_pmid: Option<String>,
    pub cited_isbn: Option<String>,
    pub cited_arxiv: Option<String>,
    pub target_document_id: Option<String>,
    pub target_document_title: Option<String>,
    pub match_method: Option<String>,
    pub match_confidence: f64,
    pub start_offset: Option<u32>,
    pub end_offset: Option<u32>,
}

#[derive(uniffi::Record)]
pub struct EmbeddingStatsRecord {
    pub total_passages: u32,
    pub embedded_passages: u32,
    pub neural_passages: u32,
    pub active_model_id: Option<String>,
}

#[derive(uniffi::Record)]
pub struct RetrievalProfileRecord {
    pub total_ms: f64,
    pub source_load_ms: f64,
    pub concept_lookup_ms: f64,
    pub typed_relationships_ms: f64,
    pub same_concept_ms: f64,
    pub dense_semantic_ms: f64,
    pub dense_scan_ms: f64,
    pub dense_overlap_ms: f64,
    pub binary_scan_ms: f64,
    pub int8_rerank_ms: f64,
    pub wording_phrase_ms: f64,
    pub wording_idf_ms: f64,
    pub wording_fts_ms: f64,
    pub wording_scoring_ms: f64,
    pub bm25_ms: f64,
    pub bibliographic_ms: f64,
    pub feedback_ms: f64,
    pub context_hydration_ms: f64,
    pub candidate_pool_size: u32,
    pub binary_candidate_count: u32,
    pub semantic_candidate_count: u32,
    pub total_references: u32,
    pub semantic_mode: String,
    pub used_hybrid_index: bool,
    pub cache_hit: bool,
}

impl From<entangle_core::GroupedRetrievalProfile> for RetrievalProfileRecord {
    fn from(p: entangle_core::GroupedRetrievalProfile) -> Self {
        Self {
            total_ms: p.total_ms,
            source_load_ms: p.source_load_ms,
            concept_lookup_ms: p.concept_lookup_ms,
            typed_relationships_ms: p.typed_relationships_ms,
            same_concept_ms: p.same_concept_ms,
            dense_semantic_ms: p.dense_semantic_ms,
            dense_scan_ms: p.dense_scan_ms,
            dense_overlap_ms: p.dense_overlap_ms,
            binary_scan_ms: p.binary_scan_ms,
            int8_rerank_ms: p.int8_rerank_ms,
            wording_phrase_ms: p.wording_phrase_ms,
            wording_idf_ms: p.wording_idf_ms,
            wording_fts_ms: p.wording_fts_ms,
            wording_scoring_ms: p.wording_scoring_ms,
            bm25_ms: p.bm25_ms,
            bibliographic_ms: p.bibliographic_ms,
            feedback_ms: p.feedback_ms,
            context_hydration_ms: p.context_hydration_ms,
            candidate_pool_size: p.candidate_pool_size as u32,
            binary_candidate_count: p.binary_candidate_count as u32,
            semantic_candidate_count: p.semantic_candidate_count as u32,
            total_references: p.total_references as u32,
            semantic_mode: p.semantic_mode,
            used_hybrid_index: p.used_hybrid_index,
            cache_hit: p.cache_hit,
        }
    }
}

#[derive(uniffi::Record)]
pub struct GroupedRetrievalResultRecord {
    pub references: GroupedReferencesRecord,
    pub profile: RetrievalProfileRecord,
}

#[derive(uniffi::Record)]
pub struct ResearchTrailStepRecord {
    pub step_order: u32,
    pub step_kind: String,
    pub entity_id: String,
    pub title: String,
    pub subtitle: String,
    pub note: String,
}

#[derive(uniffi::Record)]
pub struct ResearchTrailRecord {
    pub id: String,
    pub title: String,
    pub created_at: String,
    pub steps: Vec<ResearchTrailStepRecord>,
}

#[derive(uniffi::Record)]
pub struct MultiLensSearchRecord {
    pub lens: String,
    pub query: String,
    pub occurrences: Vec<PassageRecord>,
    pub concept_matches: Vec<ConceptRecord>,
    pub semantic_assertions: Vec<SemanticAssertionRecord>,
}
#[derive(uniffi::Record)]
pub struct CategoryRecord {
    pub id: String,
    pub name: String,
}
#[derive(uniffi::Record)]
pub struct PassageLinkRecord {
    pub passage_id: String,
    pub concept_id: String,
    pub label: String,
    pub start_offset: u32,
    pub end_offset: u32,
}
#[derive(uniffi::Record)]
pub struct PdfExtractionCursor {
    pub local_path: String,
    pub next_page: u32,
}

#[derive(uniffi::Record)]
pub struct IngestionProgress {
    pub document_id: String,
    pub state: String,
    pub processed: u32,
    pub total: u32,
    pub error: Option<String>,
}
#[derive(uniffi::Record)]
pub struct PassageRecord {
    pub id: String,
    pub document_id: String,
    pub document_title: String,
    pub edition_id: String,
    pub section: Option<String>,
    pub page_number: Option<u32>,
    pub ordinal: u32,
    pub text: String,
    pub start_offset: Option<u32>,
    pub end_offset: Option<u32>,
    pub extraction_method: String,
    pub processing_version: String,
}
#[derive(uniffi::Record)]
pub struct SectionRecord {
    pub title: String,
    pub ordinal: u32,
    pub page_number: Option<u32>,
}
#[derive(Debug, uniffi::Record)]
pub struct ConceptRecord {
    pub id: String,
    pub label: String,
    pub mention_count: u32,
}
#[derive(uniffi::Record)]
pub struct ReferenceRecord {
    pub passage: PassageRecord,
    pub concept_id: String,
    pub relationship_type: String,
    pub explanation: String,
    pub verification_status: String,
    pub context: Vec<PassageRecord>,
    pub score: f64,
    pub evidence: Vec<ReferenceEvidenceRecord>,
    pub feedback: Option<ConnectionFeedback>,
    pub discovery_channel: String,
    pub epistemic_status: String,
    pub conflict_kind: Option<String>,
    pub modality_note: Option<String>,
    pub score_breakdown: Option<ScoreBreakdownRecord>,
}

#[derive(uniffi::Record)]
pub struct GroupedReferencesRecord {
    pub source_passage: PassageRecord,
    pub source_concepts: Vec<ConceptRecord>,
    pub related_relationships: Vec<ReferenceRecord>,
    pub same_concept: Vec<ReferenceRecord>,
    pub similar_meaning: Vec<ReferenceRecord>,
    pub same_phrase: Vec<ReferenceRecord>,
    pub lexical_matches: Vec<ReferenceRecord>,
    pub bibliographic: Vec<ReferenceRecord>,
}
#[derive(uniffi::Record)]
pub struct ReferenceEvidenceRecord {
    pub passage: PassageRecord,
    pub quote: String,
    pub start_offset: u32,
    pub end_offset: u32,
    pub from_reading_passage: bool,
}
#[derive(uniffi::Enum)]
pub enum ConnectionFeedback {
    Helpful,
    Unhelpful,
}
#[derive(uniffi::Record)]
pub struct GraphEdgeRecord {
    pub id: String,
    pub source: ConceptRecord,
    pub target: ConceptRecord,
    pub relationship_type: String,
    pub evidence: PassageRecord,
    pub verification_status: String,
}
#[derive(uniffi::Record)]
pub struct AnnotationRecord {
    pub id: String,
    pub document_id: String,
    pub passage_id: Option<String>,
    pub page_index: u32,
    pub kind: String,
    pub quote: String,
    pub note: String,
    pub color: String,
    pub created_at: String,
}
#[derive(uniffi::Record)]
pub struct LibraryAnnotationRecord {
    pub annotation: AnnotationRecord,
    pub document_title: String,
    pub author: Option<String>,
    pub media_type: String,
}
#[derive(uniffi::Record)]
pub struct DocumentDetailsUpdateRecord {
    pub title: Option<String>,
    pub author: Option<String>,
    pub series_name: Option<String>,
    pub series_index: Option<f64>,
    pub clear_series_index: bool,
    pub description: Option<String>,
    pub reading_status: Option<String>,
    pub rating: Option<u32>,
    pub clear_rating: bool,
}
#[derive(Debug, uniffi::Record)]
pub struct EvidenceRecord {
    pub id: i64,
    pub assertion_id: String,
    pub document_id: String,
    pub document_title: String,
    pub edition_id: String,
    pub passage_id: String,
    pub page_number: u32,
    pub section_title: String,
    pub passage_text: String,
    pub excerpt_quote: String,
    pub start_offset: Option<u32>,
    pub end_offset: Option<u32>,
}
#[derive(Debug, uniffi::Record)]
pub struct AssertionRecord {
    pub id: String,
    pub relationship_id: String,
    pub source_concept_id: String,
    pub target_concept_id: String,
    pub relationship_type: String,
    pub edition_id: String,
    pub provenance: String,
    pub verification_status: String,
    pub claim_summary: String,
    pub confidence: f64,
    pub processing_version: u32,
    pub evidence: Vec<EvidenceRecord>,
}
#[derive(Debug, uniffi::Record)]
pub struct GraphEdgeSummaryRecord {
    pub relationship_id: String,
    pub source_concept_id: String,
    pub target_concept_id: String,
    pub relationship_type: String,
    pub assertion_count: u32,
    pub evidence_count: u32,
    pub has_conflict: bool,
    pub provenances: Vec<String>,
    pub assertions: Vec<AssertionRecord>,
}
#[derive(uniffi::Record)]
pub struct GraphEvidenceRecord {
    pub id: i64,
    pub assertion_id: String,
    pub passage: PassageRecord,
    pub quote: String,
    pub claim: String,
    pub provenance: String,
    pub verification_status: String,
}
#[derive(uniffi::Record)]
pub struct GraphEvidencePageRecord {
    pub items: Vec<GraphEvidenceRecord>,
    pub next_cursor: Option<i64>,
}
#[derive(Debug, uniffi::Record)]
pub struct RankedConceptRecord {
    pub concept: ConceptRecord,
    pub score: f64,
    pub degree: u32,
    pub assertion_count: u32,
    pub evidence_count: u32,
}
#[derive(Debug, uniffi::Record)]
pub struct GraphSubgraphRecord {
    pub center_concept_id: String,
    pub nodes: Vec<RankedConceptRecord>,
    pub edges: Vec<GraphEdgeSummaryRecord>,
    pub truncated: bool,
}
#[derive(Debug, uniffi::Record)]
pub struct GraphPathRecord {
    pub found: bool,
    pub concepts: Vec<ConceptRecord>,
    pub edges: Vec<GraphEdgeSummaryRecord>,
    pub total_weight: f64,
}
#[derive(Debug, uniffi::Record)]
pub struct ConnectedComponentRecord {
    pub component_id: u32,
    pub size: u32,
    pub top_concepts: Vec<ConceptRecord>,
}
#[derive(Debug, uniffi::Record)]
pub struct InferredAssertionInput {
    pub source_concept_name: String,
    pub target_concept_name: String,
    pub relationship_type: String,
    pub passage_id: String,
    pub excerpt_quote: String,
    pub claim_summary: String,
    pub provenance: String,
    pub verification_status: String,
    pub confidence: f64,
}

#[derive(uniffi::Record)]
pub struct ReaderAssertionInput {
    pub source_concept_id: String,
    pub target_concept_id: String,
    pub relationship_type: String,
    pub passage_id: String,
    pub excerpt_quote: String,
    pub interpretation: String,
}

impl From<core::Document> for DocumentRecord {
    fn from(d: core::Document) -> Self {
        Self {
            id: d.id,
            title: d.title,
            local_path: d.local_path,
            media_type: d.media_type,
            page_index: d.page_index,
            scroll_offset: d.scroll_offset,
            ingestion_state: d.ingestion_state,
            indexed_passages: d.indexed_passages,
            error: d.error,
            category_id: d.category_id,
            last_read_at: d.last_read_at,
            suggested_category_id: d.suggested_category_id,
            classification_confidence: d.classification_confidence,
            source_provider: d.source_provider,
            source_locator: d.source_locator,
            remote_etag: d.remote_etag,
            content_hash: d.content_hash,
            file_size_bytes: d.file_size_bytes,
            cached_locally: d.cached_locally,
            last_accessed_at: d.last_accessed_at,
            reading_status: d.reading_status,
            total_pages: d.total_pages,
            rating: d.rating,
            author: d.author,
            series_name: d.series_name,
            series_index: d.series_index,
            description: d.description,
            progress_fraction: d.progress_fraction,
            finished_at: d.finished_at,
        }
    }
}
impl From<core::DomainProfile> for DomainProfileRecord {
    fn from(p: core::DomainProfile) -> Self {
        Self {
            id: p.id,
            name: p.name,
            description: p.description,
            default_categories: p
                .default_categories
                .into_iter()
                .map(|c| DomainCategoryTemplateRecord {
                    name: c.name,
                    keywords: c.keywords,
                })
                .collect(),
            relationship_vocab: p.hints.relationship_vocab,
            search_lens_default: p.hints.search_lens_default,
            is_active: p.is_active,
            is_builtin: p.is_builtin,
        }
    }
}
impl From<core::KnowledgeScope> for KnowledgeScopeRecord {
    fn from(s: core::KnowledgeScope) -> Self {
        Self {
            id: s.id,
            domain_id: s.domain_id,
            name: s.name,
            scope_type: s.scope_type,
            parent_id: s.parent_id,
        }
    }
}
impl From<core::ClassificationResult> for ClassificationResultRecord {
    fn from(c: core::ClassificationResult) -> Self {
        Self {
            document_id: c.document_id,
            assigned_category_id: c.assigned_category_id,
            suggested_category_id: c.suggested_category_id,
            suggested_category_name: c.suggested_category_name,
            confidence: c.confidence,
            reason: c.reason,
        }
    }
}
impl From<core::SemanticAssertionItem> for SemanticAssertionRecord {
    fn from(a: core::SemanticAssertionItem) -> Self {
        Self {
            id: a.id,
            subject_id: a.subject_id,
            subject_label: a.subject_label,
            predicate: a.predicate,
            object_id: a.object_id,
            object_label: a.object_label,
            modality: a.modality,
            negated: a.negated,
            condition_text: a.condition_text,
            review_status: a.review_status,
            provenance: a.provenance,
            confidence: a.confidence,
            claim_summary: a.claim_summary,
            document_id: a.document_id,
            document_title: a.document_title,
            passage_id: a.passage_id,
            page_number: a.page_number,
            excerpt_quote: a.excerpt_quote,
        }
    }
}
impl From<core::IngestionProgress> for IngestionProgress {
    fn from(p: core::IngestionProgress) -> Self {
        Self {
            document_id: p.document_id,
            state: p.state,
            processed: p.processed,
            total: p.total,
            error: p.error,
        }
    }
}
impl From<core::Passage> for PassageRecord {
    fn from(p: core::Passage) -> Self {
        Self {
            id: p.id,
            document_id: p.document_id,
            document_title: p.document_title,
            edition_id: p.edition_id,
            section: p.section,
            page_number: p.page_number,
            ordinal: p.ordinal,
            text: p.text,
            start_offset: p.start_offset,
            end_offset: p.end_offset,
            extraction_method: p.extraction_method,
            processing_version: p.processing_version,
        }
    }
}
impl From<core::Section> for SectionRecord {
    fn from(s: core::Section) -> Self {
        Self {
            title: s.title,
            ordinal: s.ordinal,
            page_number: s.page_number,
        }
    }
}
impl From<core::Concept> for ConceptRecord {
    fn from(c: core::Concept) -> Self {
        Self {
            id: c.id,
            label: c.label,
            mention_count: c.mention_count,
        }
    }
}
impl From<core::Reference> for ReferenceRecord {
    fn from(r: core::Reference) -> Self {
        Self {
            passage: r.passage.into(),
            concept_id: r.concept_id,
            relationship_type: r.relationship_type,
            explanation: r.explanation,
            verification_status: r.verification_status,
            context: r.context.into_iter().map(Into::into).collect(),
            score: r.score,
            evidence: r
                .evidence
                .into_iter()
                .map(|e| ReferenceEvidenceRecord {
                    passage: e.passage.into(),
                    quote: e.quote,
                    start_offset: e.start_offset,
                    end_offset: e.end_offset,
                    from_reading_passage: e.from_reading_passage,
                })
                .collect(),
            feedback: r.feedback.map(|vote| match vote {
                core::ConnectionFeedback::Helpful => ConnectionFeedback::Helpful,
                core::ConnectionFeedback::Unhelpful => ConnectionFeedback::Unhelpful,
            }),
            discovery_channel: r.discovery_channel,
            epistemic_status: r.epistemic_status,
            conflict_kind: r.conflict_kind,
            modality_note: r.modality_note,
            score_breakdown: r.score_breakdown.map(|b| ScoreBreakdownRecord {
                lexical: b.lexical,
                concept: b.concept,
                relation: b.relation,
                vector: b.vector,
                bibliographic: b.bibliographic,
            }),
        }
    }
}
impl From<core::GroupedReferences> for GroupedReferencesRecord {
    fn from(g: core::GroupedReferences) -> Self {
        Self {
            source_passage: g.source_passage.into(),
            source_concepts: g.source_concepts.into_iter().map(Into::into).collect(),
            related_relationships: g
                .related_relationships
                .into_iter()
                .map(Into::into)
                .collect(),
            same_concept: g.same_concept.into_iter().map(Into::into).collect(),
            similar_meaning: g.similar_meaning.into_iter().map(Into::into).collect(),
            same_phrase: g.same_phrase.into_iter().map(Into::into).collect(),
            lexical_matches: g.lexical_matches.into_iter().map(Into::into).collect(),
            bibliographic: g.bibliographic.into_iter().map(Into::into).collect(),
        }
    }
}
impl From<core::RetrievalWeights> for RetrievalWeightsRecord {
    fn from(w: core::RetrievalWeights) -> Self {
        Self {
            profile_key: w.profile_key,
            lexical_weight: w.lexical_weight,
            concept_weight: w.concept_weight,
            relation_weight: w.relation_weight,
            vector_weight: w.vector_weight,
        }
    }
}
impl From<RetrievalWeightsRecord> for core::RetrievalWeights {
    fn from(w: RetrievalWeightsRecord) -> Self {
        Self {
            profile_key: w.profile_key,
            lexical_weight: w.lexical_weight,
            concept_weight: w.concept_weight,
            relation_weight: w.relation_weight,
            vector_weight: w.vector_weight,
        }
    }
}
impl From<core::ConceptIdentity> for ConceptIdentityRecord {
    fn from(ci: core::ConceptIdentity) -> Self {
        Self {
            concept: ci.concept.into(),
            aliases: ci.aliases,
            terminology_mappings: ci
                .terminology_mappings
                .into_iter()
                .map(|tm| TerminologyMappingRecord {
                    id: tm.id,
                    concept_id: tm.concept_id,
                    system: tm.system,
                    code: tm.code,
                    preferred_term: tm.preferred_term,
                    confidence: tm.confidence,
                    provenance: tm.provenance,
                    source_detail: tm.source_detail,
                })
                .collect(),
            equivalences: ci
                .equivalences
                .into_iter()
                .map(|eq| ConceptEquivalenceRecord {
                    id: eq.id,
                    source_concept_id: eq.source_concept_id,
                    target_concept_id: eq.target_concept_id,
                    target_label: eq.target_label,
                    relation_kind: eq.relation_kind,
                    confidence: eq.confidence,
                    provenance: eq.provenance,
                    evidence_note: eq.evidence_note,
                })
                .collect(),
        }
    }
}
impl From<core::DocumentIdentifier> for DocumentIdentifierRecord {
    fn from(d: core::DocumentIdentifier) -> Self {
        Self {
            id: d.id,
            document_id: d.document_id,
            id_type: d.id_type,
            id_value: d.id_value,
            normalized_value: d.normalized_value,
            source: d.source,
        }
    }
}
impl From<core::BibliographicReference> for BibliographicReferenceRecord {
    fn from(b: core::BibliographicReference) -> Self {
        Self {
            id: b.id,
            source_document_id: b.source_document_id,
            source_document_title: b.source_document_title,
            source_passage_id: b.source_passage_id,
            raw_citation: b.raw_citation,
            cited_title: b.cited_title,
            cited_authors: b.cited_authors,
            cited_year: b.cited_year,
            cited_doi: b.cited_doi,
            cited_pmid: b.cited_pmid,
            cited_isbn: b.cited_isbn,
            cited_arxiv: b.cited_arxiv,
            target_document_id: b.target_document_id,
            target_document_title: b.target_document_title,
            match_method: b.match_method,
            match_confidence: b.match_confidence,
            start_offset: b.start_offset,
            end_offset: b.end_offset,
        }
    }
}
impl From<core::EmbeddingStats> for EmbeddingStatsRecord {
    fn from(s: core::EmbeddingStats) -> Self {
        Self {
            total_passages: s.total_passages,
            embedded_passages: s.embedded_passages,
            neural_passages: s.neural_passages,
            active_model_id: s.active_model_id,
        }
    }
}
impl From<core::ResearchTrailStep> for ResearchTrailStepRecord {
    fn from(s: core::ResearchTrailStep) -> Self {
        Self {
            step_order: s.step_order,
            step_kind: s.step_kind,
            entity_id: s.entity_id,
            title: s.title,
            subtitle: s.subtitle,
            note: s.note,
        }
    }
}
impl From<ResearchTrailStepRecord> for core::ResearchTrailStep {
    fn from(s: ResearchTrailStepRecord) -> Self {
        Self {
            step_order: s.step_order,
            step_kind: s.step_kind,
            entity_id: s.entity_id,
            title: s.title,
            subtitle: s.subtitle,
            note: s.note,
        }
    }
}
impl From<core::ResearchTrail> for ResearchTrailRecord {
    fn from(t: core::ResearchTrail) -> Self {
        Self {
            id: t.id,
            title: t.title,
            created_at: t.created_at,
            steps: t.steps.into_iter().map(Into::into).collect(),
        }
    }
}
impl From<core::GraphEdge> for GraphEdgeRecord {
    fn from(e: core::GraphEdge) -> Self {
        Self {
            id: e.id,
            source: e.source.into(),
            target: e.target.into(),
            relationship_type: e.relationship_type,
            evidence: e.evidence.into(),
            verification_status: e.verification_status,
        }
    }
}
impl From<core::Annotation> for AnnotationRecord {
    fn from(a: core::Annotation) -> Self {
        Self {
            id: a.id,
            document_id: a.document_id,
            passage_id: a.passage_id,
            page_index: a.page_index,
            kind: a.kind,
            quote: a.quote,
            note: a.note,
            color: a.color,
            created_at: a.created_at,
        }
    }
}
impl From<AnnotationRecord> for core::Annotation {
    fn from(a: AnnotationRecord) -> Self {
        Self {
            id: a.id,
            document_id: a.document_id,
            passage_id: a.passage_id,
            page_index: a.page_index,
            kind: a.kind,
            quote: a.quote,
            note: a.note,
            color: a.color,
            created_at: a.created_at,
        }
    }
}
impl From<core::EvidenceDetail> for EvidenceRecord {
    fn from(e: core::EvidenceDetail) -> Self {
        Self {
            id: e.id,
            assertion_id: e.assertion_id,
            document_id: e.document_id,
            document_title: e.document_title,
            edition_id: e.edition_id,
            passage_id: e.passage_id,
            page_number: e.page_number,
            section_title: e.section_title,
            passage_text: e.passage_text,
            excerpt_quote: e.excerpt_quote,
            start_offset: e.start_offset,
            end_offset: e.end_offset,
        }
    }
}
impl From<core::AssertionDetail> for AssertionRecord {
    fn from(a: core::AssertionDetail) -> Self {
        Self {
            id: a.id,
            relationship_id: a.relationship_id,
            source_concept_id: a.source_concept_id,
            target_concept_id: a.target_concept_id,
            relationship_type: a.relationship_type,
            edition_id: a.edition_id,
            provenance: a.provenance,
            verification_status: a.verification_status,
            claim_summary: a.claim_summary,
            confidence: a.confidence,
            processing_version: a.processing_version,
            evidence: a.evidence.into_iter().map(Into::into).collect(),
        }
    }
}
impl From<core::GraphEdgeSummary> for GraphEdgeSummaryRecord {
    fn from(e: core::GraphEdgeSummary) -> Self {
        Self {
            relationship_id: e.relationship_id,
            source_concept_id: e.source_concept_id,
            target_concept_id: e.target_concept_id,
            relationship_type: e.relationship_type,
            assertion_count: e.assertion_count,
            evidence_count: e.evidence_count,
            has_conflict: e.has_conflict,
            provenances: e.provenances,
            assertions: e.assertions.into_iter().map(Into::into).collect(),
        }
    }
}
impl From<core::RankedConcept> for RankedConceptRecord {
    fn from(r: core::RankedConcept) -> Self {
        Self {
            concept: r.concept.into(),
            score: r.score,
            degree: r.degree,
            assertion_count: r.assertion_count,
            evidence_count: r.evidence_count,
        }
    }
}
impl From<core::GraphSubgraph> for GraphSubgraphRecord {
    fn from(s: core::GraphSubgraph) -> Self {
        Self {
            center_concept_id: s.center_concept_id,
            nodes: s.nodes.into_iter().map(Into::into).collect(),
            edges: s.edges.into_iter().map(Into::into).collect(),
            truncated: s.truncated,
        }
    }
}
impl From<core::GraphPath> for GraphPathRecord {
    fn from(p: core::GraphPath) -> Self {
        Self {
            found: p.found,
            concepts: p.concepts.into_iter().map(Into::into).collect(),
            edges: p.edges.into_iter().map(Into::into).collect(),
            total_weight: p.total_weight,
        }
    }
}
impl From<core::ConnectedComponent> for ConnectedComponentRecord {
    fn from(c: core::ConnectedComponent) -> Self {
        Self {
            component_id: c.component_id,
            size: c.size,
            top_concepts: c.top_concepts.into_iter().map(Into::into).collect(),
        }
    }
}
impl From<InferredAssertionInput> for core::InferredAssertionInput {
    fn from(i: InferredAssertionInput) -> Self {
        Self {
            source_concept_name: i.source_concept_name,
            target_concept_name: i.target_concept_name,
            relationship_type: i.relationship_type,
            passage_id: i.passage_id,
            excerpt_quote: i.excerpt_quote,
            claim_summary: i.claim_summary,
            provenance: i.provenance,
            verification_status: i.verification_status,
            confidence: i.confidence,
        }
    }
}

#[derive(uniffi::Object)]
pub struct Engine {
    store: Mutex<Store>,
    semantic_models: PathBuf,
    semantic_files: Mutex<()>,
    semantic_busy: Arc<AtomicBool>,
}
impl Engine {
    fn lock(&self) -> Result<MutexGuard<'_, Store>, EngineError> {
        self.store.lock().map_err(|_| EngineError::Storage {
            detail: "Database lock poisoned".into(),
        })
    }
}

#[uniffi::export]
impl Engine {
    #[uniffi::constructor]
    pub fn open(database_path: String) -> Result<Arc<Self>, EngineError> {
        Ok(Arc::new(Self {
            store: Mutex::new(Store::open(&database_path)?),
            semantic_models: PathBuf::from(&database_path).with_extension("semantic-models"),
            semantic_files: Mutex::new(()),
            semantic_busy: Arc::default(),
        }))
    }
    pub fn status(&self) -> Result<EngineStatus, EngineError> {
        let s = self.lock()?.status()?;
        Ok(EngineStatus {
            engine_version: s.engine_version,
            schema_version: s.schema_version,
            document_count: s.document_count,
            fts5_enabled: s.fts5_enabled,
        })
    }
    pub fn register_document(
        &self,
        id: String,
        title: String,
        local_path: String,
        media_type: String,
    ) -> Result<(), EngineError> {
        self.lock()?.register(&core::Document {
            id,
            title,
            local_path,
            media_type,
            ..core::Document::default()
        })?;
        Ok(())
    }
    #[allow(clippy::too_many_arguments)]
    pub fn register_remote_document(
        &self,
        id: String,
        title: String,
        local_cache_path: String,
        media_type: String,
        source_provider: String,
        source_locator: String,
        remote_etag: Option<String>,
        content_hash: Option<String>,
        file_size_bytes: u64,
        cached_locally: bool,
        skip_indexing: bool,
    ) -> Result<(), EngineError> {
        self.lock()?.register_library_document(
            &core::Document {
                id,
                title,
                local_path: local_cache_path,
                media_type,
                ingestion_state: if skip_indexing {
                    "ready".into()
                } else {
                    "pending".into()
                },
                source_provider,
                source_locator: Some(source_locator),
                remote_etag,
                content_hash,
                file_size_bytes,
                cached_locally,
                ..core::Document::default()
            },
            skip_indexing,
        )?;
        Ok(())
    }
    pub fn register_library_document(
        &self,
        id: String,
        title: String,
        local_path: String,
        media_type: String,
        skip_indexing: bool,
    ) -> Result<(), EngineError> {
        self.lock()?.register_library_document(
            &core::Document {
                id,
                title,
                local_path,
                media_type,
                ingestion_state: if skip_indexing {
                    "ready".into()
                } else {
                    "pending".into()
                },
                ..core::Document::default()
            },
            skip_indexing,
        )?;
        Ok(())
    }
    pub fn register_read_only_document(
        &self,
        id: String,
        title: String,
        local_path: String,
        media_type: String,
    ) -> Result<(), EngineError> {
        self.lock()?.register_with_options(
            &core::Document {
                id,
                title,
                local_path,
                media_type,
                ingestion_state: "ready".into(),
                ..core::Document::default()
            },
            true,
        )?;
        Ok(())
    }
    pub fn set_document_source(
        &self,
        document_id: String,
        source_provider: String,
        source_locator: Option<String>,
        remote_etag: Option<String>,
        content_hash: Option<String>,
        file_size_bytes: u64,
    ) -> Result<(), EngineError> {
        self.lock()?.set_document_source(
            &document_id,
            &source_provider,
            source_locator.as_deref(),
            remote_etag.as_deref(),
            content_hash.as_deref(),
            file_size_bytes,
        )?;
        Ok(())
    }
    pub fn set_document_cached(
        &self,
        document_id: String,
        local_path: Option<String>,
        cached_locally: bool,
        file_size_bytes: Option<u64>,
    ) -> Result<(), EngineError> {
        self.lock()?.set_document_cached(
            &document_id,
            local_path.as_deref(),
            cached_locally,
            file_size_bytes,
        )?;
        Ok(())
    }
    pub fn touch_document_access(&self, document_id: String) -> Result<(), EngineError> {
        self.lock()?.touch_document_access(&document_id)?;
        Ok(())
    }
    pub fn rename_remote_document(
        &self,
        document_id: String,
        title: String,
        revision: String,
    ) -> Result<(), EngineError> {
        Ok(self
            .lock()?
            .rename_remote_document(&document_id, &title, &revision)?)
    }
    pub fn evictable_cached_documents(&self) -> Result<Vec<DocumentRecord>, EngineError> {
        Ok(self
            .lock()?
            .evictable_cached_documents()?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn export_extraction_artifact(&self, document_id: String) -> Result<String, EngineError> {
        Ok(self.lock()?.export_extraction_artifact(&document_id)?)
    }
    pub fn import_extraction_artifact(
        &self,
        artifact_json: String,
        local_cache_path: String,
        source_provider: String,
        source_locator: Option<String>,
        remote_etag: Option<String>,
    ) -> Result<String, EngineError> {
        Ok(self.lock()?.import_extraction_artifact(
            &artifact_json,
            &local_cache_path,
            &source_provider,
            source_locator.as_deref(),
            remote_etag.as_deref(),
        )?)
    }
    pub fn export_user_vault_json(&self) -> Result<String, EngineError> {
        Ok(self.lock()?.export_user_vault_json()?)
    }
    pub fn export_library_snapshot(&self, path: String) -> Result<(), EngineError> {
        Ok(self.lock()?.export_library_snapshot(&path)?)
    }
    pub fn restore_library_snapshot(
        &self,
        path: String,
    ) -> Result<VaultRestoreReportRecord, EngineError> {
        let r = self.lock()?.restore_library_snapshot(&path)?;
        Ok(VaultRestoreReportRecord {
            categories_restored: r.categories_restored,
            documents_restored: r.documents_restored,
            annotations_restored: r.annotations_restored,
            feedback_restored: r.feedback_restored,
            assertions_restored: r.assertions_restored,
        })
    }
    pub fn import_user_vault_json(
        &self,
        vault_json: String,
        cache_dir_prefix: String,
    ) -> Result<VaultRestoreReportRecord, EngineError> {
        let r = self
            .lock()?
            .import_user_vault_json(&vault_json, &cache_dir_prefix)?;
        Ok(VaultRestoreReportRecord {
            categories_restored: r.categories_restored,
            documents_restored: r.documents_restored,
            annotations_restored: r.annotations_restored,
            feedback_restored: r.feedback_restored,
            assertions_restored: r.assertions_restored,
        })
    }
    pub fn enable_document_indexing(&self, document_id: String) -> Result<(), EngineError> {
        self.lock()?.enable_document_indexing(&document_id)?;
        Ok(())
    }
    pub fn documents(&self) -> Result<Vec<DocumentRecord>, EngineError> {
        Ok(self
            .lock()?
            .documents()?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn find_document(
        &self,
        document_id: String,
    ) -> Result<Option<DocumentRecord>, EngineError> {
        Ok(self.lock()?.find_document(&document_id)?.map(Into::into))
    }

    pub fn pdf_document_metadata(
        &self,
        document_id: String,
    ) -> Result<PdfDocumentMetadataRecord, EngineError> {
        let metadata = self.lock()?.pdf_document_metadata(&document_id)?;
        Ok(PdfDocumentMetadataRecord {
            title: metadata.title,
            author: metadata.author,
            subject: metadata.subject,
            keywords: metadata.keywords,
        })
    }

    pub fn indexed_pdf_page_count(&self, document_id: String) -> Result<u32, EngineError> {
        Ok(self.lock()?.indexed_pdf_page_count(&document_id)?)
    }

    pub fn save_position(
        &self,
        document_id: String,
        page_index: u32,
        scroll_offset: u32,
    ) -> Result<(), EngineError> {
        self.lock()?
            .save_position(&document_id, page_index, scroll_offset)?;
        Ok(())
    }
    pub fn categories(&self) -> Result<Vec<CategoryRecord>, EngineError> {
        Ok(self
            .lock()?
            .categories()?
            .into_iter()
            .map(|c| CategoryRecord {
                id: c.id,
                name: c.name,
            })
            .collect())
    }
    pub fn create_category(&self, id: String, name: String) -> Result<(), EngineError> {
        self.lock()?.create_category(&id, &name)?;
        Ok(())
    }
    pub fn remove_category(&self, id: String) -> Result<(), EngineError> {
        self.lock()?.remove_category(&id)?;
        Ok(())
    }
    pub fn assign_category(
        &self,
        document_id: String,
        category_id: Option<String>,
    ) -> Result<(), EngineError> {
        self.lock()?
            .assign_category(&document_id, category_id.as_deref())?;
        Ok(())
    }
    pub fn set_catalog_category(
        &self,
        document_id: String,
        category_id: Option<String>,
    ) -> Result<bool, EngineError> {
        Ok(self
            .lock()?
            .set_catalog_category(&document_id, category_id.as_deref())?)
    }
    pub fn set_catalog_author(
        &self,
        document_id: String,
        author: String,
    ) -> Result<bool, EngineError> {
        Ok(self.lock()?.set_catalog_author(&document_id, &author)?)
    }
    pub fn mark_opened(&self, document_id: String) -> Result<(), EngineError> {
        self.lock()?.mark_opened(&document_id)?;
        Ok(())
    }
    pub fn set_document_progress_fraction(
        &self,
        document_id: String,
        progress_fraction: f64,
    ) -> Result<(), EngineError> {
        self.lock()?
            .set_document_progress_fraction(&document_id, progress_fraction)?;
        Ok(())
    }
    pub fn update_document_details(
        &self,
        document_id: String,
        update: DocumentDetailsUpdateRecord,
    ) -> Result<(), EngineError> {
        self.lock()?.update_document_details(
            &document_id,
            &core::DocumentDetailsUpdate {
                title: update.title,
                author: update.author,
                series_name: update.series_name,
                series_index: update.series_index,
                clear_series_index: update.clear_series_index,
                description: update.description,
                reading_status: update.reading_status,
                rating: update.rating,
                clear_rating: update.clear_rating,
            },
        )?;
        Ok(())
    }
    pub fn passage_links(
        &self,
        document_id: String,
        page_number: Option<u32>,
    ) -> Result<Vec<PassageLinkRecord>, EngineError> {
        Ok(self
            .lock()?
            .passage_links(&document_id, page_number)?
            .into_iter()
            .map(|m| PassageLinkRecord {
                passage_id: m.passage_id,
                concept_id: m.concept_id,
                label: m.label,
                start_offset: m.start_offset,
                end_offset: m.end_offset,
            })
            .collect())
    }
    pub fn passage_links_for_passage(
        &self,
        passage_id: String,
    ) -> Result<Vec<PassageLinkRecord>, EngineError> {
        Ok(self
            .lock()?
            .passage_links_for_passage(&passage_id)?
            .into_iter()
            .map(|m| PassageLinkRecord {
                passage_id: m.passage_id,
                concept_id: m.concept_id,
                label: m.label,
                start_offset: m.start_offset,
                end_offset: m.end_offset,
            })
            .collect())
    }
    pub fn reading_window(&self, passage_id: String) -> Result<Vec<PassageRecord>, EngineError> {
        Ok(self
            .lock()?
            .reading_window(&passage_id)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn passage_context(&self, passage_id: String) -> Result<Vec<PassageRecord>, EngineError> {
        Ok(self
            .lock()?
            .passage_context(&passage_id)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn passage_relations(
        &self,
        passage_id: String,
        limit: u32,
    ) -> Result<Vec<ReferenceRecord>, EngineError> {
        Ok(self
            .lock()?
            .passage_relations(&passage_id, limit)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn scoped_passage_relations(
        &self,
        passage_id: String,
        other_books_only: bool,
        limit: u32,
    ) -> Result<Vec<ReferenceRecord>, EngineError> {
        Ok(self
            .lock()?
            .scoped_passage_relations(&passage_id, other_books_only, limit)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn set_connection_feedback(
        &self,
        source: String,
        target: String,
        feedback: Option<ConnectionFeedback>,
    ) -> Result<(), EngineError> {
        let vote = feedback.map(|feedback| match feedback {
            ConnectionFeedback::Helpful => core::ConnectionFeedback::Helpful,
            ConnectionFeedback::Unhelpful => core::ConnectionFeedback::Unhelpful,
        });
        Ok(self
            .lock()?
            .set_connection_feedback(&source, &target, vote)?)
    }
    pub fn backfill_passage_assertions(&self, limit: u32) -> Result<u32, EngineError> {
        Ok(self.lock()?.backfill_passage_assertions(limit)?)
    }
    pub fn pdf_extraction_cursor(
        &self,
        document_id: String,
    ) -> Result<Option<PdfExtractionCursor>, EngineError> {
        Ok(self
            .lock()?
            .pdf_extraction_cursor(&document_id)?
            .map(|(local_path, next_page)| PdfExtractionCursor {
                local_path,
                next_page,
            }))
    }
    pub fn stage_pdf_pages(
        &self,
        document_id: String,
        first: u32,
        page_count: u32,
        pages: Vec<String>,
    ) -> Result<IngestionProgress, EngineError> {
        Ok(self
            .lock()?
            .stage_pdf_pages(
                &document_id,
                first,
                page_count,
                &pages,
                "android-pdf-text-v1",
            )?
            .into())
    }
    pub fn fail_pdf_extraction(
        &self,
        document_id: String,
        first: u32,
        message: String,
    ) -> Result<IngestionProgress, EngineError> {
        Ok(self
            .lock()?
            .fail_pdf_extraction(&document_id, first, &message)?
            .into())
    }

    pub fn process_document(
        &self,
        document_id: String,
        batch_size: u32,
    ) -> Result<IngestionProgress, EngineError> {
        Ok(self
            .lock()?
            .process_document(&document_id, batch_size)?
            .into())
    }
    pub fn process_library_document(
        &self,
        document_id: String,
        batch_size: u32,
    ) -> Result<IngestionProgress, EngineError> {
        Ok(self
            .lock()?
            .process_library_document(&document_id, batch_size)?
            .into())
    }
    pub fn set_ingestion_paused(
        &self,
        document_id: String,
        paused: bool,
    ) -> Result<(), EngineError> {
        self.lock()?.set_ingestion_paused(&document_id, paused)?;
        Ok(())
    }
    pub fn retry_document(&self, document_id: String) -> Result<(), EngineError> {
        self.lock()?.retry_document(&document_id)?;
        Ok(())
    }
    pub fn passages(
        &self,
        document_id: String,
        page_number: Option<u32>,
    ) -> Result<Vec<PassageRecord>, EngineError> {
        Ok(self
            .lock()?
            .passages(&document_id, page_number)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn passage_range(
        &self,
        document_id: String,
        first_ordinal: u32,
        count: u32,
    ) -> Result<Vec<PassageRecord>, EngineError> {
        Ok(self
            .lock()?
            .passage_range(&document_id, first_ordinal, count)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn sections(&self, document_id: String) -> Result<Vec<SectionRecord>, EngineError> {
        Ok(self
            .lock()?
            .sections(&document_id)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn search(
        &self,
        query: String,
        document_id: Option<String>,
        limit: u32,
    ) -> Result<Vec<PassageRecord>, EngineError> {
        Ok(self
            .lock()?
            .search(&query, document_id.as_deref(), limit)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn search_evidence(
        &self,
        query: String,
        limit: u32,
    ) -> Result<Vec<PassageRecord>, EngineError> {
        Ok(self
            .lock()?
            .search_evidence(&query, limit)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn concepts(&self, query: String, limit: u32) -> Result<Vec<ConceptRecord>, EngineError> {
        Ok(self
            .lock()?
            .concepts(&query, limit)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn graph(&self, concept_id: String) -> Result<Vec<GraphEdgeRecord>, EngineError> {
        Ok(self
            .lock()?
            .graph(&concept_id)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn graph_neighborhood(
        &self,
        concept_id: String,
        depth: u32,
        relationship_types: Vec<String>,
        provenance_filter: Option<String>,
        limit: u32,
    ) -> Result<GraphSubgraphRecord, EngineError> {
        Ok(self
            .lock()?
            .graph_neighborhood(
                &concept_id,
                depth,
                &relationship_types,
                provenance_filter.as_deref(),
                limit,
            )?
            .into())
    }
    pub fn shortest_path(
        &self,
        source_concept_id: String,
        target_concept_id: String,
        relationship_types: Vec<String>,
    ) -> Result<GraphPathRecord, EngineError> {
        Ok(self
            .lock()?
            .shortest_path(&source_concept_id, &target_concept_id, &relationship_types)?
            .into())
    }
    pub fn graph_overview(
        &self,
        concept_id: String,
        depth: u32,
        relationship_types: Vec<String>,
        provenance: Option<String>,
        limit: u32,
    ) -> Result<GraphSubgraphRecord, EngineError> {
        Ok(self
            .lock()?
            .graph_overview(
                &concept_id,
                depth,
                &relationship_types,
                provenance.as_deref(),
                limit,
            )?
            .into())
    }
    pub fn graph_path_overview(
        &self,
        source_concept_id: String,
        target_concept_id: String,
        relationship_types: Vec<String>,
    ) -> Result<GraphPathRecord, EngineError> {
        Ok(self
            .lock()?
            .graph_path_overview(&source_concept_id, &target_concept_id, &relationship_types)?
            .into())
    }
    pub fn graph_evidence(
        &self,
        relationship_id: String,
        provenance: Option<String>,
        cursor: Option<i64>,
        limit: u32,
    ) -> Result<GraphEvidencePageRecord, EngineError> {
        let page =
            self.lock()?
                .graph_evidence(&relationship_id, provenance.as_deref(), cursor, limit)?;
        Ok(GraphEvidencePageRecord {
            items: page
                .items
                .into_iter()
                .map(|item| GraphEvidenceRecord {
                    id: item.id,
                    assertion_id: item.assertion_id,
                    passage: item.passage.into(),
                    quote: item.quote,
                    claim: item.claim,
                    provenance: item.provenance,
                    verification_status: item.verification_status,
                })
                .collect(),
            next_cursor: page.next_cursor,
        })
    }
    pub fn connected_components(
        &self,
        limit: u32,
    ) -> Result<Vec<ConnectedComponentRecord>, EngineError> {
        Ok(self
            .lock()?
            .connected_components(limit)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn ranked_connections(
        &self,
        concept_id: Option<String>,
        limit: u32,
    ) -> Result<Vec<RankedConceptRecord>, EngineError> {
        Ok(self
            .lock()?
            .ranked_connections(concept_id.as_deref(), limit)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn relationship_assertions(
        &self,
        source_concept_id: String,
        target_concept_id: String,
        relationship_type: Option<String>,
    ) -> Result<Vec<AssertionRecord>, EngineError> {
        Ok(self
            .lock()?
            .relationship_assertions(
                &source_concept_id,
                &target_concept_id,
                relationship_type.as_deref(),
            )?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn save_inferred_assertion(
        &self,
        input: InferredAssertionInput,
    ) -> Result<AssertionRecord, EngineError> {
        Ok(self.lock()?.save_inferred_assertion(&input.into())?.into())
    }
    pub fn save_reader_assertion(&self, input: ReaderAssertionInput) -> Result<(), EngineError> {
        self.lock()?
            .save_reader_assertion(core::ReaderAssertionInput {
                source_concept_id: input.source_concept_id,
                target_concept_id: input.target_concept_id,
                relationship_type: input.relationship_type,
                passage_id: input.passage_id,
                excerpt_quote: input.excerpt_quote,
                interpretation: input.interpretation,
            })?;
        Ok(())
    }
    pub fn remove_reader_assertion(&self, id: String) -> Result<(), EngineError> {
        Ok(self.lock()?.remove_reader_assertion(&id)?)
    }
    pub fn references_for(
        &self,
        concept_id: String,
        source_document_id: Option<String>,
        limit: u32,
    ) -> Result<Vec<ReferenceRecord>, EngineError> {
        Ok(self
            .lock()?
            .references_for(&concept_id, source_document_id.as_deref(), limit)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn concepts_for_passage(
        &self,
        passage_id: String,
    ) -> Result<Vec<ConceptRecord>, EngineError> {
        Ok(self
            .lock()?
            .concepts_for_passage(&passage_id)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn annotations(&self, document_id: String) -> Result<Vec<AnnotationRecord>, EngineError> {
        Ok(self
            .lock()?
            .annotations(&document_id)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn all_annotations(&self) -> Result<Vec<LibraryAnnotationRecord>, EngineError> {
        Ok(self
            .lock()?
            .all_annotations()?
            .into_iter()
            .map(|item| LibraryAnnotationRecord {
                annotation: item.annotation.into(),
                document_title: item.document_title,
                author: item.author,
                media_type: item.media_type,
            })
            .collect())
    }
    pub fn save_annotation(&self, annotation: AnnotationRecord) -> Result<(), EngineError> {
        self.lock()?.save_annotation(&annotation.into())?;
        Ok(())
    }
    pub fn delete_annotation(&self, annotation_id: String) -> Result<(), EngineError> {
        self.lock()?.delete_annotation(&annotation_id)?;
        Ok(())
    }
    pub fn remove_document(&self, document_id: String) -> Result<(), EngineError> {
        self.lock()?.remove_document(&document_id)?;
        Ok(())
    }
    pub fn domain_profiles(&self) -> Result<Vec<DomainProfileRecord>, EngineError> {
        Ok(self
            .lock()?
            .domain_profiles()?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn apply_domain_profile(&self, profile_id: String) -> Result<(), EngineError> {
        self.lock()?.apply_domain_profile(&profile_id)?;
        Ok(())
    }
    pub fn create_domain_profile(
        &self,
        id: String,
        name: String,
        description: String,
        categories: Vec<DomainCategoryTemplateRecord>,
        relationship_vocab: Vec<String>,
    ) -> Result<DomainProfileRecord, EngineError> {
        let templates: Vec<core::DomainCategoryTemplate> = categories
            .into_iter()
            .map(|c| core::DomainCategoryTemplate {
                name: c.name,
                keywords: c.keywords,
            })
            .collect();
        let hints = core::DomainHints {
            relationship_vocab,
            search_lens_default: Some("ConceptualClarity".into()),
        };
        Ok(self
            .lock()?
            .create_domain_profile(&id, &name, &description, &templates, &hints)?
            .into())
    }
    pub fn knowledge_scopes(&self) -> Result<Vec<KnowledgeScopeRecord>, EngineError> {
        Ok(self
            .lock()?
            .knowledge_scopes()?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn classify_document(
        &self,
        document_id: String,
    ) -> Result<ClassificationResultRecord, EngineError> {
        Ok(self.lock()?.classify_document(&document_id)?.into())
    }
    pub fn search_with_lens(
        &self,
        query: String,
        lens: String,
        scope_id: Option<String>,
        limit: u32,
    ) -> Result<MultiLensSearchRecord, EngineError> {
        let parsed_lens = core::SearchLens::parse(&lens);
        let result =
            self.lock()?
                .search_with_lens(&query, parsed_lens, scope_id.as_deref(), limit)?;
        Ok(MultiLensSearchRecord {
            lens: result.lens.as_str().into(),
            query: result.query,
            occurrences: result.occurrences.into_iter().map(Into::into).collect(),
            concept_matches: result.concept_matches.into_iter().map(Into::into).collect(),
            semantic_assertions: result
                .semantic_assertions
                .into_iter()
                .map(Into::into)
                .collect(),
        })
    }
    pub fn pending_review_assertions(
        &self,
        limit: u32,
    ) -> Result<Vec<SemanticAssertionRecord>, EngineError> {
        Ok(self
            .lock()?
            .pending_review_assertions(limit)?
            .into_iter()
            .map(Into::into)
            .collect())
    }
    pub fn review_assertion(
        &self,
        assertion_id: String,
        decision: String,
        notes: String,
    ) -> Result<(), EngineError> {
        self.lock()?
            .review_assertion(&assertion_id, &decision, &notes)?;
        Ok(())
    }

    pub fn grouped_passage_relations(
        &self,
        passage_id: String,
        other_books_only: bool,
        limit_per_group: u32,
    ) -> Result<GroupedReferencesRecord, EngineError> {
        Ok(self
            .lock()?
            .grouped_passage_relations(&passage_id, other_books_only, limit_per_group)?
            .into())
    }

    pub fn grouped_passage_relations_profiled(
        &self,
        passage_id: String,
        other_books_only: bool,
        limit_per_group: u32,
    ) -> Result<GroupedRetrievalResultRecord, EngineError> {
        let (refs, profile) = self.lock()?.grouped_passage_relations_cached_profiled(
            &passage_id,
            other_books_only,
            limit_per_group,
        )?;
        Ok(GroupedRetrievalResultRecord {
            references: refs.into(),
            profile: profile.into(),
        })
    }

    pub fn graph_overview_filtered(
        &self,
        concept_id: String,
        depth: u32,
        relationship_types: Vec<String>,
        provenance: Option<String>,
        exclude_co_occurrence: bool,
        limit: u32,
    ) -> Result<GraphSubgraphRecord, EngineError> {
        Ok(self
            .lock()?
            .graph_overview_filtered(
                &concept_id,
                depth,
                &relationship_types,
                provenance.as_deref(),
                exclude_co_occurrence,
                limit,
            )?
            .into())
    }

    pub fn graph_path_overview_filtered(
        &self,
        source_concept_id: String,
        target_concept_id: String,
        relationship_types: Vec<String>,
        exclude_co_occurrence: bool,
    ) -> Result<GraphPathRecord, EngineError> {
        Ok(self
            .lock()?
            .graph_path_overview_filtered(
                &source_concept_id,
                &target_concept_id,
                &relationship_types,
                exclude_co_occurrence,
            )?
            .into())
    }

    pub fn import_terminology_json(&self, json: String) -> Result<u32, EngineError> {
        Ok(self.lock()?.import_terminology_json(&json)?)
    }

    pub fn import_terminology_tsv(&self, tsv: String) -> Result<u32, EngineError> {
        Ok(self.lock()?.import_terminology_tsv(&tsv)?)
    }

    pub fn terminology_entry_count(&self) -> Result<u32, EngineError> {
        Ok(self.lock()?.terminology_entry_count()?)
    }

    pub fn link_concept_equivalence(
        &self,
        source_concept_id: String,
        target_concept_id: String,
        relation_kind: String,
        provenance: String,
        evidence_note: String,
    ) -> Result<(), EngineError> {
        self.lock()?.link_concept_equivalence(
            &source_concept_id,
            &target_concept_id,
            &relation_kind,
            &provenance,
            &evidence_note,
        )?;
        Ok(())
    }

    pub fn concept_identity(
        &self,
        concept_id: String,
    ) -> Result<ConceptIdentityRecord, EngineError> {
        Ok(self.lock()?.concept_identity(&concept_id)?.into())
    }

    pub fn register_predicate_rule(
        &self,
        surface_form: String,
        canonical_predicate: String,
        inverse_predicate: Option<String>,
        opposite_predicate: Option<String>,
        domain_id: Option<String>,
    ) -> Result<(), EngineError> {
        self.lock()?.register_predicate_rule(
            &surface_form,
            &canonical_predicate,
            inverse_predicate.as_deref(),
            opposite_predicate.as_deref(),
            domain_id.as_deref(),
        )?;
        Ok(())
    }

    pub fn add_document_identifier(
        &self,
        document_id: String,
        id_type: String,
        id_value: String,
    ) -> Result<u32, EngineError> {
        Ok(self
            .lock()?
            .add_document_identifier(&document_id, &id_type, &id_value)?)
    }

    pub fn import_bibliography(
        &self,
        document_id: String,
        raw_bibliography: String,
    ) -> Result<u32, EngineError> {
        Ok(self
            .lock()?
            .import_bibliography(&document_id, &raw_bibliography)?)
    }

    pub fn document_identifiers(
        &self,
        document_id: String,
    ) -> Result<Vec<DocumentIdentifierRecord>, EngineError> {
        Ok(self
            .lock()?
            .document_identifiers(&document_id)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn document_bibliographic_references(
        &self,
        document_id: String,
    ) -> Result<Vec<BibliographicReferenceRecord>, EngineError> {
        Ok(self
            .lock()?
            .document_bibliographic_references(&document_id)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn store_passage_embedding(
        &self,
        passage_id: String,
        model_id: String,
        vector: Vec<f32>,
        is_neural: bool,
    ) -> Result<(), EngineError> {
        self.lock()?
            .store_passage_embedding(&passage_id, &model_id, &vector, is_neural)?;
        Ok(())
    }

    pub fn embedding_stats(&self) -> Result<EmbeddingStatsRecord, EngineError> {
        Ok(self.lock()?.embedding_stats()?.into())
    }

    pub fn retrieval_weights(
        &self,
        profile_key: String,
    ) -> Result<RetrievalWeightsRecord, EngineError> {
        Ok(self.lock()?.retrieval_weights(&profile_key)?.into())
    }

    pub fn set_retrieval_weights(
        &self,
        weights: RetrievalWeightsRecord,
    ) -> Result<(), EngineError> {
        self.lock()?.set_retrieval_weights(&weights.into())?;
        Ok(())
    }

    pub fn save_research_trail(
        &self,
        id: String,
        title: String,
        steps: Vec<ResearchTrailStepRecord>,
    ) -> Result<(), EngineError> {
        let core_steps: Vec<core::ResearchTrailStep> = steps.into_iter().map(Into::into).collect();
        self.lock()?.save_research_trail(&id, &title, &core_steps)?;
        Ok(())
    }

    pub fn research_trails(&self) -> Result<Vec<ResearchTrailRecord>, EngineError> {
        Ok(self
            .lock()?
            .research_trails()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn delete_research_trail(&self, id: String) -> Result<(), EngineError> {
        self.lock()?.delete_research_trail(&id)?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    struct TestDir(std::path::PathBuf);
    impl TestDir {
        fn new(name: &str) -> Self {
            let path = std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR"))
                .join("../target")
                .join(format!("test_{name}_{}", std::process::id()));
            let _ = std::fs::remove_dir_all(&path);
            std::fs::create_dir_all(&path).unwrap();
            Self(path)
        }
    }
    impl Drop for TestDir {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.0);
        }
    }

    #[test]
    fn engine_exposes_v6_graph_queries_and_validation_errors() {
        let dir = TestDir::new("android_bindings_v6");
        let db = dir.0.join("engine.sqlite");
        let doc_path = dir.0.join("optics.txt");
        std::fs::write(
            &doc_path,
            "Refractive glass bends incident light rays toward the normal axis.",
        )
        .unwrap();

        let engine = Engine::open(db.to_string_lossy().into_owned()).unwrap();
        assert_eq!(engine.status().unwrap().schema_version, 20);

        engine
            .register_document(
                "optics".into(),
                "Optics Primer".into(),
                doc_path.to_string_lossy().into_owned(),
                "text/plain".into(),
            )
            .unwrap();
        let progress = engine.process_document("optics".into(), 8).unwrap();
        assert_eq!(progress.state, "ready");

        let passage = &engine.passages("optics".into(), None).unwrap()[0];
        let saved = engine
            .save_inferred_assertion(InferredAssertionInput {
                source_concept_name: "Refractive Glass".into(),
                target_concept_name: "Incident Light".into(),
                relationship_type: "CAUSES".into(),
                passage_id: passage.id.clone(),
                excerpt_quote: "Refractive glass bends incident light rays".into(),
                claim_summary: "Refractive glass causes bending of incident light rays.".into(),
                provenance: "model".into(),
                verification_status: "inferred-local".into(),
                confidence: 0.93,
            })
            .unwrap();
        assert_eq!(saved.relationship_type, "CAUSES");
        assert_eq!(saved.evidence.len(), 1);
        assert_eq!(saved.evidence[0].page_number, 0);

        // Invalid quote returns Validation error with detail
        let err = engine
            .save_inferred_assertion(InferredAssertionInput {
                source_concept_name: "Refractive Glass".into(),
                target_concept_name: "Incident Light".into(),
                relationship_type: "CAUSES".into(),
                passage_id: passage.id.clone(),
                excerpt_quote: "nonexistent hallucinated quote".into(),
                claim_summary: "Invalid".into(),
                provenance: "model".into(),
                verification_status: "inferred-local".into(),
                confidence: 0.5,
            })
            .unwrap_err();
        assert!(matches!(err, EngineError::Validation { .. }));

        let subgraph = engine
            .graph_neighborhood(
                "c:refractive glass".into(),
                1,
                vec!["CAUSES".into()],
                Some("model".into()),
                20,
            )
            .unwrap();
        assert_eq!(subgraph.edges.len(), 1);
        assert_eq!(subgraph.edges[0].relationship_type, "CAUSES");

        let path = engine
            .shortest_path(
                "c:refractive glass".into(),
                "c:incident light".into(),
                vec![],
            )
            .unwrap();
        assert!(path.found);
        assert_eq!(path.concepts.len(), 2);

        let components = engine.connected_components(10).unwrap();
        assert!(!components.is_empty());

        let ranked = engine
            .ranked_connections(Some("c:refractive glass".into()), 10)
            .unwrap();
        assert!(!ranked.is_empty());

        let assertions = engine
            .relationship_assertions(
                "c:refractive glass".into(),
                "c:incident light".into(),
                Some("CAUSES".into()),
            )
            .unwrap();
        assert_eq!(assertions.len(), 1);

        // Existing Engine::graph remains backwards compatible
        assert!(!engine
            .graph("c:refractive glass".into())
            .unwrap()
            .is_empty());
    }
}
