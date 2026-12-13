package dev.entangle.app.telemetry

/**
 * Central, versioned Entangle analytics schema and transport contracts.
 * All application code interacts exclusively with [EntangleTelemetry] and types in this package,
 * keeping PostHog SDK dependencies isolated and independently removable.
 */
object TelemetrySchema {
    const val SCHEMA_VERSION: Int = 1

    val TESTER_ALIAS_PRESETS: List<String> = listOf("tester_01", "tester_02", "tester_03")

    val POSITIVE_FEEDBACK_REASONS: List<Pair<String, String>> =
        listOf(
            "relevant" to "Relevant",
            "helpful_explanation" to "Helpful explanation",
            "useful_cross_book_reference" to "Useful cross-book reference",
            "useful_additional_context" to "Useful additional context",
        )

    val NEGATIVE_FEEDBACK_REASONS: List<Pair<String, String>> =
        listOf(
            "unrelated" to "Unrelated",
            "wrong_context" to "Wrong context",
            "wrong_concept" to "Wrong concept",
            "duplicate" to "Duplicate",
            "incorrect_reference" to "Incorrect reference",
            "poor_extraction" to "Poor extraction",
            "other" to "Other",
        )

    private val positiveReasonCodes: Set<String> = POSITIVE_FEEDBACK_REASONS.map { it.first }.toSet()
    private val negativeReasonCodes: Set<String> = NEGATIVE_FEEDBACK_REASONS.map { it.first }.toSet()

    fun isValidReason(
        vote: String,
        reason: String?,
    ): Boolean {
        if (reason == null) return true
        return when (vote) {
            "up" -> reason in positiveReasonCodes
            "down" -> reason in negativeReasonCodes
            else -> false
        }
    }

    fun normalizeVote(vote: String): String? =
        when (vote.trim().lowercase()) {
            "up", "helpful", "positive" -> "up"
            "down", "unhelpful", "negative" -> "down"
            else -> null
        }

    object Events {
        const val INSTALLATION_ACTIVE = "installation_active"

        // Retrieval lifecycle (Section 7)
        const val RETRIEVAL_STARTED = "retrieval_started"
        const val RETRIEVAL_COMPLETED = "retrieval_completed"
        const val RETRIEVAL_FAILED = "retrieval_failed"
        const val RETRIEVAL_CHANNEL_COMPLETED = "retrieval_channel_completed"

        // Connection impressions & interactions (Section 5)
        const val CONNECTION_RESULTS_RENDERED = "connection_results_rendered"
        const val CONNECTION_RESULT_IMPRESSED = "connection_result_impressed"
        const val CONNECTION_RESULT_OPENED = "connection_result_opened"
        const val CONNECTION_STATEMENT_OPENED = "connection_statement_opened"
        const val CONNECTION_RESULT_DISMISSED = "connection_result_dismissed"

        // Explicit connection feedback (Section 6)
        const val CONNECTION_FEEDBACK_SUBMITTED = "connection_feedback_submitted"
        const val CONNECTION_FEEDBACK_CHANGED = "connection_feedback_changed"
        const val CONNECTION_FEEDBACK_CLEARED = "connection_feedback_cleared"

        // Dictionary & contextual meaning analytics (Section 8)
        const val DICTIONARY_LOOKUP_STARTED = "dictionary_lookup_started"
        const val DICTIONARY_SENSES_DISPLAYED = "dictionary_senses_displayed"
        const val DICTIONARY_SENSE_SELECTED = "dictionary_sense_selected"
        const val DICTIONARY_MEANING_FEEDBACK = "dictionary_meaning_feedback"
        const val DICTIONARY_LOOKUP_FAILED = "dictionary_lookup_failed"

        // Reader lifecycle (Section 9)
        const val READER_PRIMARY_OPENED = "reader_primary_opened"
        const val READER_SECONDARY_OPENED = "reader_secondary_opened"
        const val CONNECTED_BOOK_OPENED = "connected_book_opened"
        const val READER_PAGE_LOADED = "reader_page_loaded"
        const val READER_PAGE_FAILED = "reader_page_failed"
        const val READER_SWITCHED = "reader_switched"
        const val READER_POSITION_RESTORED = "reader_position_restored"

        // Google Drive operations (Section 9)
        const val DRIVE_AUTH_ATTEMPTED = "drive_auth_attempted"
        const val DRIVE_AUTH_COMPLETED = "drive_auth_completed"
        const val DRIVE_METADATA_FETCHED = "drive_metadata_fetched"
        const val DRIVE_RANGE_DOWNLOADED = "drive_range_downloaded"
        const val DRIVE_REQUEST_FAILED = "drive_request_failed"
        const val DRIVE_REVISION_DETECTED = "drive_revision_detected"

        // PDF & semantic indexing pipeline (Section 9)
        const val PDF_IMPORT_STARTED = "pdf_import_started"
        const val PDF_IMPORT_COMPLETED = "pdf_import_completed"
        const val PDF_IMPORT_FAILED = "pdf_import_failed"
        const val PDF_SPACED_LETTERS_DETECTED = "pdf_spaced_letters_detected"
        const val SEMANTIC_INDEX_GENERATED = "semantic_index_generated"
        const val SEMANTIC_SIDECAR_VALIDATED = "semantic_sidecar_validated"
    }

    object Props {
        const val SCHEMA_VERSION = "schema_version"
        const val RETRIEVAL_REQUEST_ID = "retrieval_request_id"
        const val CONNECTION_ID = "connection_id"
        const val STATEMENT_ID = "statement_id"
        const val TESTER_ALIAS = "tester_alias"
        const val INSTALL_ID = "install_id"
        const val APP_VERSION = "app_version"
        const val BUILD_TYPE = "build_type"
        const val ANDROID_VERSION = "android_version"
        const val DEVICE_MODEL = "device_model"
        const val RETRIEVAL_MODE = "retrieval_mode"
        const val CHANNEL = "channel"
        const val RANK = "rank"
        const val TIMESTAMP = "timestamp"
        const val DURATION_MS = "duration_ms"
        const val SOURCE_DOCUMENT_REF = "source_document_ref"
        const val TARGET_DOCUMENT_REF = "target_document_ref"
        const val SOURCE_PASSAGE_REF = "source_passage_ref"
        const val TARGET_PASSAGE_REF = "target_passage_ref"
        const val SOURCE_CATEGORY = "source_category"
        const val TARGET_CATEGORY = "target_category"
    }
}

data class TelemetryInstallIdentity(
    val installId: String,
    val testerAlias: String,
    val appVersion: String,
    val buildType: String,
    val androidVersion: String,
    val deviceModel: String,
    val retrievalMode: String,
)

data class QueuedTelemetryEvent(
    val eventId: String,
    val name: String,
    val distinctId: String,
    val timestampEpochMs: Long,
    val dedupeKey: String? = null,
    val properties: Map<String, Any>,
    val attempts: Int = 0,
)

data class TelemetryLogEntry(
    val timestampIso: String,
    val severity: String,
    val category: String,
    val message: String,
    val attributes: Map<String, String> = emptyMap(),
)

data class FeedbackEvaluationRecord(
    val schemaVersion: Int = TelemetrySchema.SCHEMA_VERSION,
    val retrievalRequestId: String,
    val connectionId: String,
    val statementId: String,
    val vote: String,
    val feedbackReason: String? = null,
    val channel: String,
    val rank: Int,
    val retrievalMode: String,
    val appVersion: String,
    val testerAlias: String,
    val installId: String,
    val sourceDocumentRef: String,
    val targetDocumentRef: String,
    val sourceCategory: String = "Uncategorized",
    val targetCategory: String = "Uncategorized",
    val updatedAtIso: String,
)

data class FeedbackEvaluationExport(
    val schemaVersion: Int = TelemetrySchema.SCHEMA_VERSION,
    val exportedAtIso: String,
    val containsSourceText: Boolean = false,
    val recordCount: Int,
    val records: List<FeedbackEvaluationRecord>,
)

data class SingleConnectionDiagnosticExport(
    val schemaVersion: Int = TelemetrySchema.SCHEMA_VERSION,
    val exportedAtIso: String,
    val userConsentedLocalOnly: Boolean,
    val includesSourceExcerpt: Boolean,
    val retrievalRequestId: String,
    val connectionId: String,
    val statementId: String,
    val channel: String,
    val rank: Int,
    val retrievalMode: String,
    val sourceDocumentRef: String,
    val targetDocumentRef: String,
    val sourcePassageRef: String,
    val targetPassageRef: String,
    val relationshipType: String,
    val verificationStatus: String,
    val score: Double,
    val sourceExcerpt: String? = null,
    val targetExcerpt: String? = null,
    val explanation: String? = null,
)

data class TelemetryStatusSnapshot(
    val telemetryEnabled: Boolean,
    val defaultEnabledForBuild: Boolean,
    val hasUserOverride: Boolean,
    val installId: String,
    val testerAlias: String,
    val activeRetrievalMode: String,
    val transportName: String,
    val sdkConfigured: Boolean,
    val queuedEventCount: Int,
    val droppedQueueEvents: Int,
    val recentLogCount: Int,
    val feedbackRecordCount: Int,
    val lastFlushError: String?,
)

interface TelemetryTransport {
    val name: String
    val isConfigured: Boolean

    fun initialize(
        identity: TelemetryInstallIdentity,
        optOut: Boolean,
    )

    fun updateIdentity(identity: TelemetryInstallIdentity)

    fun setOptOut(optOut: Boolean)

    fun sendEvent(
        name: String,
        distinctId: String,
        timestampEpochMs: Long,
        properties: Map<String, Any>,
    ): Boolean

    fun sendLog(
        severity: String,
        message: String,
        attributes: Map<String, Any>,
    ): Boolean

    fun captureError(
        throwable: Throwable,
        properties: Map<String, Any>,
    )

    fun flush()

    fun shutdown()
}
