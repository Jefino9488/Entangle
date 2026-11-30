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
