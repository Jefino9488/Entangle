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
