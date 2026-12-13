package dev.entangle.app.telemetry

import java.io.File
import java.time.Instant

sealed interface FeedbackTransition {
    data object NoChange : FeedbackTransition

    data class Submitted(
        val record: FeedbackEvaluationRecord,
    ) : FeedbackTransition

    data class Changed(
        val oldVote: String,
        val newVote: String,
        val record: FeedbackEvaluationRecord,
    ) : FeedbackTransition

    data class ReasonUpdated(
        val record: FeedbackEvaluationRecord,
    ) : FeedbackTransition

    data class Cleared(
        val previousRecord: FeedbackEvaluationRecord,
    ) : FeedbackTransition
}

/**
 * Idempotent local evaluation feedback store and safe exporter.
 * Tracks votes by stable (connectionId) so repeated presses do not generate duplicate feedback
 * records, supports explicit vote changes, and exports evaluation-ready JSON without source text.
 */
class FeedbackEvaluationStore(
    private val storeDir: File,
    private val nowIso: () -> String = { Instant.now().toString() },
) {
    private val lock = Any()
    private val ledgerFile = File(storeDir, "feedback_ledger.jsonl")
    private val recordsByConnectionId = LinkedHashMap<String, FeedbackEvaluationRecord>()

    @Volatile
    private var loaded = false

    fun applyFeedback(
        retrievalRequestId: String,
        connectionId: String,
        statementId: String,
        vote: String?,
        feedbackReason: String?,
        channel: String,
        rank: Int,
        retrievalMode: String,
        appVersion: String,
        testerAlias: String,
        installId: String,
        sourceDocumentRef: String,
        targetDocumentRef: String,
        sourceCategory: String,
        targetCategory: String,
    ): FeedbackTransition {
        synchronized(lock) {
            ensureLoadedLocked()
            val existing = recordsByConnectionId[connectionId]
            if (vote == null) {
                if (existing == null) return FeedbackTransition.NoChange
                recordsByConnectionId.remove(connectionId)
                persistLocked()
                return FeedbackTransition.Cleared(existing)
            }
            val normalizedVote = TelemetrySchema.normalizeVote(vote) ?: return FeedbackTransition.NoChange
            val safeReason = feedbackReason?.takeIf { TelemetrySchema.isValidReason(normalizedVote, it) }

            if (existing != null && existing.vote == normalizedVote) {
                if (existing.feedbackReason == safeReason) {
                    return FeedbackTransition.NoChange
                }
                val updated =
                    existing.copy(
                        retrievalRequestId = retrievalRequestId,
                        statementId = statementId,
                        feedbackReason = safeReason,
                        retrievalMode = retrievalMode,
                        appVersion = appVersion,
                        testerAlias = testerAlias,
                        updatedAtIso = nowIso(),
                    )
                recordsByConnectionId[connectionId] = updated
                persistLocked()
                return FeedbackTransition.ReasonUpdated(updated)
            }

            val nextRecord =
                FeedbackEvaluationRecord(
                    schemaVersion = TelemetrySchema.SCHEMA_VERSION,
                    retrievalRequestId = retrievalRequestId,
                    connectionId = connectionId,
                    statementId = statementId,
                    vote = normalizedVote,
                    feedbackReason = safeReason,
                    channel = channel,
                    rank = rank,
                    retrievalMode = retrievalMode,
                    appVersion = appVersion,
                    testerAlias = testerAlias,
                    installId = installId,
                    sourceDocumentRef = sourceDocumentRef,
                    targetDocumentRef = targetDocumentRef,
                    sourceCategory = TelemetryRedactor.sanitizeCategoryLabel(sourceCategory),
                    targetCategory = TelemetryRedactor.sanitizeCategoryLabel(targetCategory),
                    updatedAtIso = nowIso(),
                )
            recordsByConnectionId[connectionId] = nextRecord
            persistLocked()
            return if (existing == null) {
                FeedbackTransition.Submitted(nextRecord)
            } else {
                FeedbackTransition.Changed(
                    oldVote = existing.vote,
                    newVote = normalizedVote,
                    record = nextRecord,
                )
            }
        }
    }

    fun getRecord(connectionId: String): FeedbackEvaluationRecord? =
        synchronized(lock) {
            ensureLoadedLocked()
            recordsByConnectionId[connectionId]
        }

    fun snapshotRecords(): List<FeedbackEvaluationRecord> =
        synchronized(lock) {
            ensureLoadedLocked()
            recordsByConnectionId.values.toList()
        }

    fun recordCount(): Int =
        synchronized(lock) {
            ensureLoadedLocked()
            recordsByConnectionId.size
        }

    fun clearAll() {
        synchronized(lock) {
            ensureLoadedLocked()
            recordsByConnectionId.clear()
            runCatching {
                if (ledgerFile.exists()) {
                    ledgerFile.delete()
                }
            }
        }
    }

    /**
     * Safe developer evaluation export containing identifiers, vote, controlled reason,
     * retrieval channel, rank, mode, app version, and pseudonymous document refs.
     * Source text and passage excerpts are strictly omitted by default.
     */
    fun exportEvaluationJson(): String =
        synchronized(lock) {
            ensureLoadedLocked()
            val list = recordsByConnectionId.values.toList()
            val payload =
                linkedMapOf(
                    "schemaVersion" to TelemetrySchema.SCHEMA_VERSION,
                    "exportedAtIso" to nowIso(),
                    "containsSourceText" to false,
                    "recordCount" to list.size,
                    "records" to list.map(::recordToMap),
                )
            TelemetryJson.encodePretty(payload)
        }

    /**
     * Separately controlled, local-only diagnostic export for inspecting one specific problematic
     * connection. Excerpts are included ONLY when explicit user consent is passed as true.
     */
    fun exportSingleConnectionDiagnosticJson(
        retrievalRequestId: String,
        connectionId: String,
        statementId: String,
        channel: String,
        rank: Int,
        retrievalMode: String,
        sourceDocumentRef: String,
        targetDocumentRef: String,
        sourcePassageRef: String,
        targetPassageRef: String,
        relationshipType: String,
        verificationStatus: String,
        score: Double,
        sourceExcerpt: String?,
        targetExcerpt: String?,
        explanation: String?,
        userConsentedLocalOnly: Boolean,
    ): String {
        val includeText = userConsentedLocalOnly
        val payload =
            linkedMapOf(
                "schemaVersion" to TelemetrySchema.SCHEMA_VERSION,
                "exportedAtIso" to nowIso(),
                "userConsentedLocalOnly" to userConsentedLocalOnly,
                "includesSourceExcerpt" to includeText,
                "retrievalRequestId" to retrievalRequestId,
                "connectionId" to connectionId,
                "statementId" to statementId,
                "channel" to channel,
                "rank" to rank,
                "retrievalMode" to retrievalMode,
                "sourceDocumentRef" to sourceDocumentRef,
                "targetDocumentRef" to targetDocumentRef,
                "sourcePassageRef" to sourcePassageRef,
                "targetPassageRef" to targetPassageRef,
                "relationshipType" to relationshipType,
                "verificationStatus" to verificationStatus,
                "score" to score,
                "sourceExcerpt" to if (includeText) sourceExcerpt else null,
                "targetExcerpt" to if (includeText) targetExcerpt else null,
                "explanation" to if (includeText) explanation else null,
            )
        return TelemetryJson.encodePretty(payload)
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        runCatching {
            if (!storeDir.exists()) storeDir.mkdirs()
            if (ledgerFile.exists()) {
                ledgerFile.forEachLine(Charsets.UTF_8) { line ->
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) {
                        decodeRecord(trimmed)?.let { rec ->
                            recordsByConnectionId[rec.connectionId] = rec
                        }
                    }
                }
            }
        }
    }

    private fun persistLocked() {
        runCatching {
            if (!storeDir.exists()) storeDir.mkdirs()
            val tmp = File(storeDir, "feedback_ledger.jsonl.tmp")
            val body = recordsByConnectionId.values.joinToString("\n") { TelemetryJson.encode(recordToMap(it)) }
            tmp.writeText(if (body.isEmpty()) "" else "$body\n", Charsets.UTF_8)
            if (!tmp.renameTo(ledgerFile)) {
                ledgerFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun recordToMap(rec: FeedbackEvaluationRecord): Map<String, Any?> =
        linkedMapOf(
            "schemaVersion" to rec.schemaVersion,
            "retrievalRequestId" to rec.retrievalRequestId,
            "connectionId" to rec.connectionId,
            "statementId" to rec.statementId,
            "vote" to rec.vote,
            "feedbackReason" to rec.feedbackReason,
            "channel" to rec.channel,
            "rank" to rec.rank,
            "retrievalMode" to rec.retrievalMode,
            "appVersion" to rec.appVersion,
            "testerAlias" to rec.testerAlias,
            "installId" to rec.installId,
            "sourceDocumentRef" to rec.sourceDocumentRef,
            "targetDocumentRef" to rec.targetDocumentRef,
            "sourceCategory" to rec.sourceCategory,
            "targetCategory" to rec.targetCategory,
            "updatedAtIso" to rec.updatedAtIso,
        )

    private fun decodeRecord(line: String): FeedbackEvaluationRecord? {
        val obj = TelemetryJson.parseObject(line) ?: return null
        val connectionId = obj["connectionId"] as? String ?: return null
        val vote = obj["vote"] as? String ?: return null
        return FeedbackEvaluationRecord(
            schemaVersion = (obj["schemaVersion"] as? Number)?.toInt() ?: TelemetrySchema.SCHEMA_VERSION,
            retrievalRequestId = (obj["retrievalRequestId"] as? String).orEmpty(),
            connectionId = connectionId,
            statementId = (obj["statementId"] as? String).orEmpty(),
            vote = vote,
            feedbackReason = obj["feedbackReason"] as? String,
            channel = (obj["channel"] as? String).orEmpty(),
            rank = (obj["rank"] as? Number)?.toInt() ?: 0,
            retrievalMode = (obj["retrievalMode"] as? String).orEmpty(),
            appVersion = (obj["appVersion"] as? String).orEmpty(),
            testerAlias = (obj["testerAlias"] as? String).orEmpty(),
            installId = (obj["installId"] as? String).orEmpty(),
            sourceDocumentRef = (obj["sourceDocumentRef"] as? String).orEmpty(),
            targetDocumentRef = (obj["targetDocumentRef"] as? String).orEmpty(),
            sourceCategory = (obj["sourceCategory"] as? String) ?: "Uncategorized",
            targetCategory = (obj["targetCategory"] as? String) ?: "Uncategorized",
            updatedAtIso = (obj["updatedAtIso"] as? String).orEmpty(),
        )
    }
}
