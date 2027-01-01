#[derive(Debug, Clone, PartialEq)]
pub struct Document {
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

impl Default for Document {
    fn default() -> Self {
        Self {
            id: String::new(),
            title: String::new(),
            local_path: String::new(),
            media_type: String::new(),
            page_index: 0,
            scroll_offset: 0,
            ingestion_state: "pending".into(),
            indexed_passages: 0,
            error: None,
            category_id: None,
            last_read_at: None,
            suggested_category_id: None,
            classification_confidence: 0.0,
            source_provider: "local".into(),
            source_locator: None,
            remote_etag: None,
            content_hash: None,
            file_size_bytes: 0,
            cached_locally: true,
            last_accessed_at: None,
            reading_status: "unread".into(),
            total_pages: 0,
            rating: None,
            author: None,
            series_name: None,
            series_index: None,
            description: None,
            progress_fraction: None,
            finished_at: None,
        }
    }
}

#[derive(Debug, Clone)]
pub struct Category {
    pub id: String,
    pub name: String,
    pub keywords: Vec<String>,
}

/// Original UTF-8 mention offsets. An anchor exists only when another passage shares its concept.
#[derive(Debug, Clone)]
pub struct PassageLink {
    pub passage_id: String,
    pub concept_id: String,
    pub label: String,
    pub start_offset: u32,
    pub end_offset: u32,
}

#[derive(Debug)]
pub struct Status {
    pub engine_version: String,
    pub schema_version: u32,
    pub document_count: u32,
    pub fts5_enabled: bool,
}

#[derive(Debug, Clone)]
pub struct IngestionProgress {
    pub document_id: String,
    pub state: String,
    pub processed: u32,
    pub total: u32,
    pub error: Option<String>,
}

#[derive(Debug, Clone)]
pub struct Passage {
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

#[derive(Debug, Clone)]
pub struct Section {
    pub title: String,
    pub ordinal: u32,
    pub page_number: Option<u32>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Concept {
    pub id: String,
    pub label: String,
    pub mention_count: u32,
}

#[derive(Debug, Clone, PartialEq)]
pub struct ScoreBreakdown {
    pub lexical: f64,
    pub concept: f64,
    pub relation: f64,
    pub vector: f64,
    pub bibliographic: f64,
}

#[derive(Debug, Clone)]
pub struct Reference {
    pub passage: Passage,
    pub concept_id: String,
    pub relationship_type: String,
    pub explanation: String,
    pub verification_status: String,
    pub context: Vec<Passage>,
    pub score: f64,
    pub evidence: Vec<ReferenceEvidence>,
    pub feedback: Option<ConnectionFeedback>,
    pub discovery_channel: String,
    pub epistemic_status: String,
    pub conflict_kind: Option<String>,
    pub modality_note: Option<String>,
    pub score_breakdown: Option<ScoreBreakdown>,
}

#[derive(Debug, Clone)]
pub struct GroupedReferences {
    pub source_passage: Passage,
    pub source_concepts: Vec<Concept>,
    pub related_relationships: Vec<Reference>,
    pub same_concept: Vec<Reference>,
    pub similar_meaning: Vec<Reference>,
    pub same_phrase: Vec<Reference>,
    pub lexical_matches: Vec<Reference>,
    pub bibliographic: Vec<Reference>,
}

#[derive(Debug, Clone)]
pub struct ReferenceEvidence {
    pub passage: Passage,
    pub quote: String,
    pub start_offset: u32,
    pub end_offset: u32,
    pub from_reading_passage: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConnectionFeedback {
    Helpful,
    Unhelpful,
}

#[derive(Debug, Clone)]
pub struct GraphEdge {
    pub id: String,
    pub source: Concept,
    pub target: Concept,
    pub relationship_type: String,
    pub evidence: Passage,
    pub verification_status: String,
}

#[derive(Debug, Clone)]
pub struct Annotation {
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

#[derive(Debug, Clone)]
pub struct LibraryAnnotation {
    pub annotation: Annotation,
    pub document_title: String,
    pub author: Option<String>,
    pub media_type: String,
}

#[derive(Debug, Clone, Default)]
pub struct DocumentDetailsUpdate {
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

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum RelationshipType {
    CoOccursWith,
    Mentions,
    PartOf,
    Causes,
    AssociatedWith,
    Contradicts,
    Supports,
    SameAs,
}

impl RelationshipType {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::CoOccursWith => "CO_OCCURS_WITH",
            Self::Mentions => "MENTIONS",
            Self::PartOf => "PART_OF",
            Self::Causes => "CAUSES",
            Self::AssociatedWith => "ASSOCIATED_WITH",
            Self::Contradicts => "CONTRADICTS",
            Self::Supports => "SUPPORTS",
            Self::SameAs => "SAME_AS",
        }
    }

    pub fn parse(raw: &str) -> Result<Self, crate::CoreError> {
        match raw.trim() {
            "CO_OCCURS_WITH" => Ok(Self::CoOccursWith),
            "MENTIONS" => Ok(Self::Mentions),
            "PART_OF" => Ok(Self::PartOf),
            "CAUSES" => Ok(Self::Causes),
            "ASSOCIATED_WITH" => Ok(Self::AssociatedWith),
            "CONTRADICTS" => Ok(Self::Contradicts),
            "SUPPORTS" => Ok(Self::Supports),
            "SAME_AS" => Ok(Self::SameAs),
            other => Err(crate::CoreError::Validation(format!(
                "invalid relationship_type '{other}'"
            ))),
        }
    }

    pub fn is_symmetric(self) -> bool {
        matches!(
            self,
            Self::CoOccursWith | Self::SameAs | Self::AssociatedWith | Self::Contradicts
        )
    }
}

impl std::fmt::Display for RelationshipType {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(self.as_str())
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EvidenceDetail {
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

#[derive(Debug, Clone, PartialEq)]
pub struct AssertionDetail {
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
    pub evidence: Vec<EvidenceDetail>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct GraphEdgeSummary {
    pub relationship_id: String,
    pub source_concept_id: String,
    pub target_concept_id: String,
    pub relationship_type: String,
    pub assertion_count: u32,
    pub evidence_count: u32,
    pub has_conflict: bool,
    pub provenances: Vec<String>,
    pub assertions: Vec<AssertionDetail>,
}

#[derive(Debug, Clone)]
pub struct GraphEvidence {
    pub id: i64,
    pub assertion_id: String,
    pub passage: Passage,
    pub quote: String,
    pub claim: String,
    pub provenance: String,
    pub verification_status: String,
}

#[derive(Debug, Clone)]
pub struct GraphEvidencePage {
    pub items: Vec<GraphEvidence>,
    pub next_cursor: Option<i64>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct RankedConcept {
    pub concept: Concept,
    pub score: f64,
    pub degree: u32,
    pub assertion_count: u32,
    pub evidence_count: u32,
}

#[derive(Debug, Clone, PartialEq)]
pub struct GraphSubgraph {
    pub center_concept_id: String,
    pub nodes: Vec<RankedConcept>,
    pub edges: Vec<GraphEdgeSummary>,
    pub truncated: bool,
}

#[derive(Debug, Clone, PartialEq)]
pub struct GraphPath {
    pub found: bool,
    pub concepts: Vec<Concept>,
    pub edges: Vec<GraphEdgeSummary>,
    pub total_weight: f64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConnectedComponent {
    pub component_id: u32,
    pub size: u32,
    pub top_concepts: Vec<Concept>,
}

#[derive(Debug, Clone, PartialEq)]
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

#[derive(Debug)]
pub struct ReaderAssertionInput {
    pub source_concept_id: String,
    pub target_concept_id: String,
    pub relationship_type: String,
    pub passage_id: String,
    pub excerpt_quote: String,
    pub interpretation: String,
}

#[derive(Debug, Clone, serde::Serialize, serde::Deserialize, PartialEq, Eq)]
pub struct DomainCategoryTemplate {
    pub name: String,
    pub keywords: Vec<String>,
}

#[derive(Debug, Clone, serde::Serialize, serde::Deserialize, PartialEq, Eq)]
pub struct DomainHints {
    #[serde(default)]
    pub relationship_vocab: Vec<String>,
    #[serde(default)]
    pub search_lens_default: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DomainProfile {
    pub id: String,
    pub name: String,
    pub description: String,
    pub default_categories: Vec<DomainCategoryTemplate>,
    pub hints: DomainHints,
    pub is_active: bool,
    pub is_builtin: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct KnowledgeScope {
    pub id: String,
    pub domain_id: Option<String>,
    pub name: String,
    pub scope_type: String,
    pub parent_id: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SearchLens {
    Occurrences,
    PassageMeaning,
    ConceptualClarity,
}

impl SearchLens {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Occurrences => "Occurrences",
            Self::PassageMeaning => "PassageMeaning",
            Self::ConceptualClarity => "ConceptualClarity",
        }
    }

    pub fn parse(value: &str) -> Self {
        match value.trim().to_ascii_lowercase().as_str() {
            "passagemeaning" | "passage_meaning" | "meaning" => Self::PassageMeaning,
            "conceptualclarity" | "conceptual_clarity" | "conceptual" => Self::ConceptualClarity,
            _ => Self::Occurrences,
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct ClassificationResult {
    pub document_id: String,
    pub assigned_category_id: Option<String>,
    pub suggested_category_id: Option<String>,
    pub suggested_category_name: Option<String>,
    pub confidence: f64,
    pub reason: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct SemanticAssertionItem {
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

#[derive(Debug, Clone)]
pub struct MultiLensSearchResult {
    pub lens: SearchLens,
    pub query: String,
    pub occurrences: Vec<Passage>,
    pub concept_matches: Vec<Concept>,
    pub semantic_assertions: Vec<SemanticAssertionItem>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct RetrievalWeights {
    pub profile_key: String,
    pub lexical_weight: f64,
    pub concept_weight: f64,
    pub relation_weight: f64,
    pub vector_weight: f64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct TerminologyMappingInput {
    pub term: String,
    pub system: String,
    pub code: String,
    pub preferred_term: String,
    pub synonyms: Vec<String>,
    pub confidence: f64,
    pub source_detail: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct TerminologyMapping {
    pub id: String,
    pub concept_id: String,
    pub system: String,
    pub code: String,
    pub preferred_term: String,
    pub confidence: f64,
    pub provenance: String,
    pub source_detail: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct ConceptEquivalence {
    pub id: String,
    pub source_concept_id: String,
    pub target_concept_id: String,
    pub target_label: String,
    pub relation_kind: String,
    pub confidence: f64,
    pub provenance: String,
    pub evidence_note: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct ConceptIdentity {
    pub concept: Concept,
    pub aliases: Vec<String>,
    pub terminology_mappings: Vec<TerminologyMapping>,
    pub equivalences: Vec<ConceptEquivalence>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PredicateRule {
    pub id: String,
    pub surface_form: String,
    pub canonical_predicate: String,
    pub inverse_predicate: Option<String>,
    pub opposite_predicate: Option<String>,
    pub domain_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DocumentIdentifier {
    pub id: String,
    pub document_id: String,
    pub id_type: String,
    pub id_value: String,
    pub normalized_value: String,
    pub source: String,
}

#[derive(Debug, Clone, PartialEq)]
pub struct BibliographicReference {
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

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmbeddingStats {
    pub total_passages: u32,
    pub embedded_passages: u32,
    pub neural_passages: u32,
    pub active_model_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResearchTrailStep {
    pub step_order: u32,
    pub step_kind: String,
    pub entity_id: String,
    pub title: String,
    pub subtitle: String,
    pub note: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ResearchTrail {
    pub id: String,
    pub title: String,
    pub created_at: String,
    pub steps: Vec<ResearchTrailStep>,
}

#[derive(Debug, Clone, Default, PartialEq, serde::Serialize)]
pub struct GroupedRetrievalProfile {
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
    pub total_ms: f64,
    pub total_references: usize,
    pub unique_context_passages: usize,
    pub context_queries: usize,
    pub candidate_pool_size: usize,
    pub binary_candidate_count: usize,
    pub semantic_candidate_count: usize,
    pub semantic_mode: String,
    pub used_hybrid_index: bool,
    pub cache_hit: bool,
}
