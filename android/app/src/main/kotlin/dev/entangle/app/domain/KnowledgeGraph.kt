package dev.entangle.app.domain

enum class KnowledgeRelation(
    val label: String,
) {
    CO_OCCURS_WITH("co-occurs with"),
    MENTIONS("mentions"),
    PART_OF("is part of"),
    CAUSES("causes"),
    ASSOCIATED_WITH("is associated with"),
    CONTRADICTS("contradicts"),
    SUPPORTS("supports"),
    SAME_AS("is the same as"),
}

data class RankedKnowledgeConcept(
    val concept: KnowledgeConcept,
    val degree: Int,
)

data class KnowledgeGroup(
    val size: Int,
    val concepts: List<KnowledgeConcept>,
)

data class KnowledgeCatalog(
    val ranked: List<RankedKnowledgeConcept>,
    val groups: List<KnowledgeGroup>,
)

data class KnowledgeRelationship(
    val id: String,
    val source: KnowledgeConcept,
    val target: KnowledgeConcept,
    val type: String,
    val evidenceCount: Int,
    val hasConflict: Boolean,
) {
    val label: String
        get() = KnowledgeRelation.entries.find { it.name == type }?.label ?: type.lowercase().replace('_', ' ')
}

data class KnowledgeNeighborhood(
    val concepts: List<KnowledgeConcept>,
    val relationships: List<KnowledgeRelationship>,
    val truncated: Boolean,
)

data class KnowledgePath(
    val concepts: List<KnowledgeConcept>,
    val relationships: List<KnowledgeRelationship>,
)

data class KnowledgeEvidence(
    val id: Long,
    val assertionId: String,
    val passage: SourcePassage,
    val quote: String,
    val claim: String,
    val provenance: String,
    val status: String,
)

data class ReaderRelationship(
    val passage: SourcePassage,
    val source: KnowledgeConcept,
    val target: KnowledgeConcept,
    val type: KnowledgeRelation,
    val quote: String,
    val interpretation: String,
)

data class KnowledgeEvidencePage(
    val items: List<KnowledgeEvidence>,
    val nextCursor: Long?,
)

data class TerminologyMapping(
    val id: String,
    val conceptId: String,
    val system: String,
    val code: String,
    val preferredTerm: String,
    val confidence: Double,
    val provenance: String,
    val sourceDetail: String,
)

data class ConceptEquivalence(
    val id: String,
    val sourceConceptId: String,
    val targetConceptId: String,
    val targetLabel: String,
    val relationKind: String,
    val confidence: Double,
    val provenance: String,
    val evidenceNote: String,
)

data class ConceptIdentity(
    val concept: KnowledgeConcept,
    val aliases: List<String>,
    val terminologyMappings: List<TerminologyMapping>,
    val equivalences: List<ConceptEquivalence>,
)

data class ResearchTrailStep(
    val stepOrder: Int,
    val stepKind: String,
    val entityId: String,
    val title: String,
    val subtitle: String = "",
    val note: String = "",
)

data class ResearchTrail(
    val id: String,
    val title: String,
    val createdAt: String,
    val steps: List<ResearchTrailStep>,
)
