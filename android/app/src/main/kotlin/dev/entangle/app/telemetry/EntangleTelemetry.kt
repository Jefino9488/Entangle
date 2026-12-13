package dev.entangle.app.telemetry

import android.content.Context
import java.io.File
import java.time.Instant
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Instantiable telemetry coordinator that manages privacy consent, install identity,
 * offline event queue, feedback evaluation ledger, redaction, and safe SDK delegation.
 */
class EntangleTelemetryClient(
    val preferences: TelemetryPreferences,
    val queue: TelemetryQueue,
    val feedbackStore: FeedbackEvaluationStore,
    private val transport: TelemetryTransport,
    private val networkStatusProvider: () -> String = { "unknown" },
    private val isOnlineProvider: () -> Boolean = { true },
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val impressedRequestConnections: MutableSet<String> =
        Collections.synchronizedSet(
            object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 512
            }.let { Collections.newSetFromMap(it) },
        )

    @Volatile
    private var started = false

    fun start() {
        if (started) return
        started = true
        val identity = preferences.snapshotIdentity()
        val enabled = preferences.isTelemetryEnabled()
        runCatching {
            transport.initialize(identity, optOut = !enabled)
        }
        if (enabled) {
            track(
                TelemetrySchema.Events.INSTALLATION_ACTIVE,
                props =
                    mapOf(
                        "network_status" to networkStatusProvider(),
                        "sdk_configured" to transport.isConfigured,
                    ),
                dedupeKey = "session:${identity.installId}:${identity.appVersion}",
            )
        }
    }

    fun shutdown() {
        runCatching {
            flushNow()
            transport.shutdown()
            queue.shutdown()
        }
    }

    fun isTelemetryEnabled(): Boolean = preferences.isTelemetryEnabled()

    fun setTelemetryEnabled(enabled: Boolean) {
        preferences.setTelemetryEnabled(enabled)
        runCatching {
            transport.setOptOut(!enabled)
        }
        if (enabled) {
            track(
                TelemetrySchema.Events.INSTALLATION_ACTIVE,
                props =
                    mapOf(
                        "opted_in" to true,
                        "network_status" to networkStatusProvider(),
                    ),
            )
            flushIfOnline()
        }
    }

    fun installId(): String = preferences.installId()

    fun testerAlias(): String = preferences.testerAlias()

    fun setTesterAlias(alias: String): String {
        val updated = preferences.setTesterAlias(alias)
        runCatching {
            transport.updateIdentity(preferences.snapshotIdentity())
        }
        return updated
    }

    fun activeRetrievalMode(): String = preferences.activeRetrievalMode()

    fun setActiveRetrievalMode(mode: String) {
        preferences.setActiveRetrievalMode(mode)
        runCatching {
            transport.updateIdentity(preferences.snapshotIdentity())
        }
    }

    fun identity(): TelemetryInstallIdentity = preferences.snapshotIdentity()

    fun currentNetworkStatus(): String = runCatching { networkStatusProvider() }.getOrDefault("unknown")

    fun newRetrievalRequestId(): String = "req_${UUID.randomUUID().toString().replace("-", "").take(16)}"

    fun onAppForegrounded() {
        if (!isTelemetryEnabled()) return
        flushIfOnline()
    }

    fun onAppBackgrounded() {
        flushIfOnline()
    }

    fun onNetworkRecovered() {
        if (!isTelemetryEnabled()) return
        queue.flushAsync(transport)
    }

    fun flushIfOnline() {
        if (!isTelemetryEnabled()) return
        if (!runCatching { isOnlineProvider() }.getOrDefault(false)) return
        queue.flushAsync(transport)
    }

    fun flushNow(): Int {
        if (!isTelemetryEnabled()) return 0
        return queue.flushBlocking(transport)
    }

    fun clearLocalData() {
        queue.clearAll()
        feedbackStore.clearAll()
        impressedRequestConnections.clear()
    }

    fun statusSnapshot(): TelemetryStatusSnapshot {
        val identity = preferences.snapshotIdentity()
        return TelemetryStatusSnapshot(
            telemetryEnabled = preferences.isTelemetryEnabled(),
            defaultEnabledForBuild =
                preferences.let {
                    val temp = TelemetryRuntimeMetadata()
                    temp.defaultTelemetryEnabled
                },
            hasUserOverride = preferences.hasUserTelemetryPreference(),
            installId = identity.installId,
            testerAlias = identity.testerAlias,
            activeRetrievalMode = identity.retrievalMode,
            transportName = transport.name,
            sdkConfigured = transport.isConfigured,
            queuedEventCount = queue.pendingCount(),
            droppedQueueEvents = queue.droppedCount(),
            recentLogCount = queue.recentLogCount(),
            feedbackRecordCount = feedbackStore.recordCount(),
            lastFlushError = queue.lastFlushError(),
        )
    }

    // ---- Product & Correlation Events ----

    fun onRetrievalStarted(
        retrievalRequestId: String,
        sourceDocumentId: String,
        sourcePassageId: String,
        sourceCategory: String,
        retrievalMode: String,
        candidatePoolSize: Int,
        otherBooksOnly: Boolean,
    ) {
        track(
            TelemetrySchema.Events.RETRIEVAL_STARTED,
            props =
                mapOf(
                    TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to retrievalRequestId,
                    TelemetrySchema.Props.RETRIEVAL_MODE to retrievalMode,
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(sourceDocumentId),
                    TelemetrySchema.Props.SOURCE_PASSAGE_REF to TelemetryRedactor.passageRef(sourcePassageId),
                    TelemetrySchema.Props.SOURCE_CATEGORY to TelemetryRedactor.sanitizeCategoryLabel(sourceCategory),
                    "candidate_pool_size" to candidatePoolSize,
                    "other_books_only" to otherBooksOnly,
                ),
            dedupeKey = "ret_start:$retrievalRequestId",
        )
    }

    fun onRetrievalChannelCompleted(
        retrievalRequestId: String,
        channel: String,
        resultCount: Int,
        durationMs: Double,
        retrievalMode: String,
        candidateCount: Int = resultCount,
    ) {
        track(
            TelemetrySchema.Events.RETRIEVAL_CHANNEL_COMPLETED,
            props =
                mapOf(
                    TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to retrievalRequestId,
                    TelemetrySchema.Props.CHANNEL to channel,
                    TelemetrySchema.Props.RETRIEVAL_MODE to retrievalMode,
                    "result_count" to resultCount,
                    "candidate_count" to candidateCount,
                    TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
                ),
            dedupeKey = "ret_ch:$retrievalRequestId:$channel",
        )
    }

    fun onRetrievalCompleted(
        retrievalRequestId: String,
        sourceDocumentId: String,
        sourcePassageId: String,
        sourceCategory: String,
        retrievalMode: String,
        candidatePoolSize: Int,
        binaryCandidateCount: Int,
        semanticCandidateCount: Int,
        totalResults: Int,
        uniqueTargetBooks: Int,
        channelCounts: Map<String, Int>,
        binaryScanMs: Double,
        int8RerankMs: Double,
        groupedRetrievalMs: Double,
        totalDurationMs: Double,
        usedHybridIndex: Boolean,
        cacheHit: Boolean,
    ) {
        track(
            TelemetrySchema.Events.RETRIEVAL_COMPLETED,
            props =
                mapOf(
                    TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to retrievalRequestId,
                    TelemetrySchema.Props.RETRIEVAL_MODE to retrievalMode,
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(sourceDocumentId),
                    TelemetrySchema.Props.SOURCE_PASSAGE_REF to TelemetryRedactor.passageRef(sourcePassageId),
                    TelemetrySchema.Props.SOURCE_CATEGORY to TelemetryRedactor.sanitizeCategoryLabel(sourceCategory),
                    "candidate_pool_size" to candidatePoolSize,
                    "binary_candidate_count" to binaryCandidateCount,
                    "semantic_candidate_count" to semanticCandidateCount,
                    "total_results" to totalResults,
                    "unique_target_books" to uniqueTargetBooks,
                    "results_per_channel" to channelCounts,
                    "binary_scan_ms" to roundMs(binaryScanMs),
                    "reranking_duration_ms" to roundMs(int8RerankMs),
                    "int8_rerank_ms" to roundMs(int8RerankMs),
                    "grouped_retrieval_duration_ms" to roundMs(groupedRetrievalMs),
                    TelemetrySchema.Props.DURATION_MS to roundMs(totalDurationMs),
                    "used_hybrid_index" to usedHybridIndex,
                    "cache_hit" to cacheHit,
                ),
            dedupeKey = "ret_done:$retrievalRequestId",
        )
    }

    fun onRetrievalFailed(
        retrievalRequestId: String,
        sourceDocumentId: String,
        retrievalMode: String,
        failureCategory: String,
        durationMs: Double,
        throwable: Throwable? = null,
    ) {
        val props =
            mapOf(
                TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to retrievalRequestId,
                TelemetrySchema.Props.RETRIEVAL_MODE to retrievalMode,
                TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(sourceDocumentId),
                "failure_category" to failureCategory,
                TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
            )
        track(TelemetrySchema.Events.RETRIEVAL_FAILED, props = props, dedupeKey = "ret_fail:$retrievalRequestId")
        logDiagnostic("error", "retrieval", "Retrieval failed: $failureCategory", props)
        if (throwable != null && isTelemetryEnabled()) {
            runCatching { transport.captureError(throwable, commonProperties(props)) }
        }
    }

    fun onConnectionResultsRendered(
        retrievalRequestId: String,
        totalReturnedResults: Int,
        resultsPerChannel: Map<String, Int>,
        retrievalDurationMs: Double,
        retrievalMode: String,
        sourceCategory: String,
    ) {
        track(
            TelemetrySchema.Events.CONNECTION_RESULTS_RENDERED,
            props =
                mapOf(
                    TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to retrievalRequestId,
                    TelemetrySchema.Props.RETRIEVAL_MODE to retrievalMode,
                    TelemetrySchema.Props.SOURCE_CATEGORY to TelemetryRedactor.sanitizeCategoryLabel(sourceCategory),
                    "total_returned_results" to totalReturnedResults,
                    "results_per_channel" to resultsPerChannel,
                    TelemetrySchema.Props.DURATION_MS to roundMs(retrievalDurationMs),
                ),
            dedupeKey = "rendered:$retrievalRequestId:$totalReturnedResults",
        )
    }

    fun onConnectionResultImpressed(
        retrievalRequestId: String,
        connectionId: String,
        statementId: String,
        channel: String,
        rank: Int,
        sourceDocumentId: String,
        targetDocumentId: String,
        sourceCategory: String,
        targetCategory: String,
        retrievalMode: String,
        visibilityRatio: Float,
        dwellDurationMs: Long,
    ): Boolean {
        val requestKey = "$retrievalRequestId:$connectionId"
        if (!impressedRequestConnections.add(requestKey)) {
            return false
        }
        track(
            TelemetrySchema.Events.CONNECTION_RESULT_IMPRESSED,
            props =
                mapOf(
                    TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to retrievalRequestId,
                    TelemetrySchema.Props.CONNECTION_ID to connectionId,
                    TelemetrySchema.Props.STATEMENT_ID to statementId,
                    TelemetrySchema.Props.CHANNEL to channel,
                    TelemetrySchema.Props.RANK to rank,
                    TelemetrySchema.Props.RETRIEVAL_MODE to retrievalMode,
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(sourceDocumentId),
                    TelemetrySchema.Props.TARGET_DOCUMENT_REF to TelemetryRedactor.documentRef(targetDocumentId),
                    TelemetrySchema.Props.SOURCE_CATEGORY to TelemetryRedactor.sanitizeCategoryLabel(sourceCategory),
                    TelemetrySchema.Props.TARGET_CATEGORY to TelemetryRedactor.sanitizeCategoryLabel(targetCategory),
                    "visibility_ratio" to ((visibilityRatio * 100f).toInt() / 100.0),
                    TelemetrySchema.Props.DURATION_MS to dwellDurationMs,
                ),
            dedupeKey = "impressed:$requestKey",
        )
        return true
    }

    fun onConnectionResultOpened(
        retrievalRequestId: String,
        connectionId: String,
        statementId: String,
        channel: String,
        rank: Int,
        sourceDocumentId: String,
        targetDocumentId: String,
        retrievalMode: String,
        openTarget: String,
        readerOpenedSuccess: Boolean,
        durationMs: Double = 0.0,
    ) {
        track(
            TelemetrySchema.Events.CONNECTION_RESULT_OPENED,
            props =
                mapOf(
                    TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to retrievalRequestId,
                    TelemetrySchema.Props.CONNECTION_ID to connectionId,
                    TelemetrySchema.Props.STATEMENT_ID to statementId,
                    TelemetrySchema.Props.CHANNEL to channel,
                    TelemetrySchema.Props.RANK to rank,
                    TelemetrySchema.Props.RETRIEVAL_MODE to retrievalMode,
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(sourceDocumentId),
                    TelemetrySchema.Props.TARGET_DOCUMENT_REF to TelemetryRedactor.documentRef(targetDocumentId),
                    "open_target" to openTarget,
                    "destination_reader_opened" to readerOpenedSuccess,
                    TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
                ),
        )
    }

    fun onConnectionStatementOpened(
        retrievalRequestId: String,
        connectionId: String,
        statementId: String,
        channel: String,
        rank: Int,
        sourceDocumentId: String,
        targetDocumentId: String,
        retrievalMode: String,
        statementIndex: Int,
    ) {
        track(
            TelemetrySchema.Events.CONNECTION_STATEMENT_OPENED,
            props =
                mapOf(
                    TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to retrievalRequestId,
                    TelemetrySchema.Props.CONNECTION_ID to connectionId,
                    TelemetrySchema.Props.STATEMENT_ID to statementId,
                    TelemetrySchema.Props.CHANNEL to channel,
                    TelemetrySchema.Props.RANK to rank,
                    TelemetrySchema.Props.RETRIEVAL_MODE to retrievalMode,
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(sourceDocumentId),
                    TelemetrySchema.Props.TARGET_DOCUMENT_REF to TelemetryRedactor.documentRef(targetDocumentId),
                    "statement_index" to statementIndex,
                ),
        )
    }

    fun onConnectionResultDismissed(
        retrievalRequestId: String,
        connectionId: String,
        statementId: String,
        channel: String,
        rank: Int,
        sourceDocumentId: String,
        targetDocumentId: String,
        retrievalMode: String,
    ) {
        track(
            TelemetrySchema.Events.CONNECTION_RESULT_DISMISSED,
            props =
                mapOf(
                    TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to retrievalRequestId,
                    TelemetrySchema.Props.CONNECTION_ID to connectionId,
                    TelemetrySchema.Props.STATEMENT_ID to statementId,
                    TelemetrySchema.Props.CHANNEL to channel,
                    TelemetrySchema.Props.RANK to rank,
                    TelemetrySchema.Props.RETRIEVAL_MODE to retrievalMode,
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(sourceDocumentId),
                    TelemetrySchema.Props.TARGET_DOCUMENT_REF to TelemetryRedactor.documentRef(targetDocumentId),
                ),
            dedupeKey = "dismissed:$retrievalRequestId:$connectionId",
        )
    }

    /**
     * Records explicit connection feedback with idempotent local storage and transitions.
     * Repeated identical clicks are suppressed; switching `up` <-> `down` emits
     * `connection_feedback_changed`.
     */
    fun onConnectionFeedbackAction(
        retrievalRequestId: String,
        connectionId: String,
        statementId: String,
        vote: String?,
        feedbackReason: String?,
        channel: String,
        rank: Int,
        retrievalMode: String,
        sourceDocumentId: String,
        targetDocumentId: String,
        sourceCategory: String,
        targetCategory: String,
    ): FeedbackTransition {
        val identity = preferences.snapshotIdentity()
        val transition =
            feedbackStore.applyFeedback(
                retrievalRequestId = retrievalRequestId,
                connectionId = connectionId,
                statementId = statementId,
                vote = vote,
                feedbackReason = feedbackReason,
                channel = channel,
                rank = rank,
                retrievalMode = retrievalMode,
                appVersion = identity.appVersion,
                testerAlias = identity.testerAlias,
                installId = identity.installId,
                sourceDocumentRef = TelemetryRedactor.documentRef(sourceDocumentId),
                targetDocumentRef = TelemetryRedactor.documentRef(targetDocumentId),
                sourceCategory = sourceCategory,
                targetCategory = targetCategory,
            )

        when (transition) {
            FeedbackTransition.NoChange -> Unit
            is FeedbackTransition.Submitted -> {
                val rec = transition.record
                track(
                    TelemetrySchema.Events.CONNECTION_FEEDBACK_SUBMITTED,
                    props = feedbackEventProps(rec),
                    dedupeKey = "fb_sub:${rec.connectionId}:${rec.vote}:${rec.feedbackReason.orEmpty()}",
                )
            }
            is FeedbackTransition.Changed -> {
                val rec = transition.record
                val props = LinkedHashMap<String, Any>(feedbackEventProps(rec))
                props["old_vote"] = transition.oldVote
                props["new_vote"] = transition.newVote
                track(
                    TelemetrySchema.Events.CONNECTION_FEEDBACK_CHANGED,
                    props = props,
                    dedupeKey = "fb_chg:${rec.connectionId}:${transition.oldVote}->${transition.newVote}",
                )
            }
            is FeedbackTransition.ReasonUpdated -> {
                val rec = transition.record
                track(
                    TelemetrySchema.Events.CONNECTION_FEEDBACK_SUBMITTED,
                    props =
                        feedbackEventProps(rec) +
                            mapOf("reason_updated" to true),
                    dedupeKey = "fb_reason:${rec.connectionId}:${rec.vote}:${rec.feedbackReason.orEmpty()}",
                )
            }
            is FeedbackTransition.Cleared -> {
                val prev = transition.previousRecord
                track(
                    TelemetrySchema.Events.CONNECTION_FEEDBACK_CLEARED,
                    props =
                        mapOf(
                            TelemetrySchema.Props.RETRIEVAL_REQUEST_ID to prev.retrievalRequestId,
                            TelemetrySchema.Props.CONNECTION_ID to prev.connectionId,
                            TelemetrySchema.Props.STATEMENT_ID to prev.statementId,
                            "previous_vote" to prev.vote,
                            TelemetrySchema.Props.CHANNEL to prev.channel,
                            TelemetrySchema.Props.RANK to prev.rank,
                            TelemetrySchema.Props.RETRIEVAL_MODE to prev.retrievalMode,
                            TelemetrySchema.Props.SOURCE_DOCUMENT_REF to prev.sourceDocumentRef,
                            TelemetrySchema.Props.TARGET_DOCUMENT_REF to prev.targetDocumentRef,
                        ),
                )
            }
        }
        return transition
    }

    // ---- Dictionary Analytics (Section 8) ----

    fun onDictionaryLookupStarted(
        lookupId: String,
        term: String,
        detectedDomain: String,
        bookSubject: String,
        onlineSource: Boolean,
    ) {
        track(
            TelemetrySchema.Events.DICTIONARY_LOOKUP_STARTED,
            props =
                mapOf(
                    "dictionary_lookup_id" to lookupId,
                    "term_ref" to TelemetryRedactor.dictionaryTermRef(term),
                    "term_category" to TelemetryRedactor.normalizeTermCategory(term),
                    "detected_domain" to TelemetryRedactor.sanitizeCategoryLabel(detectedDomain),
                    "book_subject" to TelemetryRedactor.sanitizeCategoryLabel(bookSubject),
                    "is_online" to onlineSource,
                ),
            dedupeKey = "dict_start:$lookupId",
        )
    }

    fun onDictionarySensesDisplayed(
        lookupId: String,
        term: String,
        detectedDomain: String,
        bookSubject: String,
        candidateMeaningCount: Int,
        provider: String,
        durationMs: Double,
        onlineSource: Boolean,
        fromCache: Boolean,
    ) {
        track(
            TelemetrySchema.Events.DICTIONARY_SENSES_DISPLAYED,
            props =
                mapOf(
                    "dictionary_lookup_id" to lookupId,
                    "term_ref" to TelemetryRedactor.dictionaryTermRef(term),
                    "term_category" to TelemetryRedactor.normalizeTermCategory(term),
                    "detected_domain" to TelemetryRedactor.sanitizeCategoryLabel(detectedDomain),
                    "book_subject" to TelemetryRedactor.sanitizeCategoryLabel(bookSubject),
                    "candidate_meaning_count" to candidateMeaningCount,
                    "dictionary_provider" to provider,
                    TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
                    "is_online" to onlineSource,
                    "from_cache" to fromCache,
                ),
            dedupeKey = "dict_disp:$lookupId:$provider",
        )
    }

    fun onDictionarySenseSelected(
        lookupId: String,
        term: String,
        detectedDomain: String,
        bookSubject: String,
        candidateMeaningCount: Int,
        selectedRank: Int,
        provider: String,
        onlineSource: Boolean,
        partOfSpeech: String,
    ) {
        track(
            TelemetrySchema.Events.DICTIONARY_SENSE_SELECTED,
            props =
                mapOf(
                    "dictionary_lookup_id" to lookupId,
                    "term_ref" to TelemetryRedactor.dictionaryTermRef(term),
                    "term_category" to TelemetryRedactor.normalizeTermCategory(term),
                    "detected_domain" to TelemetryRedactor.sanitizeCategoryLabel(detectedDomain),
                    "book_subject" to TelemetryRedactor.sanitizeCategoryLabel(bookSubject),
                    "candidate_meaning_count" to candidateMeaningCount,
                    TelemetrySchema.Props.RANK to selectedRank,
                    "selected_first_recommended" to (selectedRank == 1),
                    "selected_alternative_meaning" to (selectedRank > 1),
                    "dictionary_provider" to provider,
                    "is_online" to onlineSource,
                    "part_of_speech" to partOfSpeech.trim().lowercase().ifBlank { "unknown" },
                ),
            dedupeKey = "dict_sel:$lookupId:$selectedRank",
        )
    }

    fun onDictionaryMeaningFeedback(
        lookupId: String,
        term: String,
        detectedDomain: String,
        bookSubject: String,
        rank: Int,
        vote: String,
        provider: String,
        onlineSource: Boolean,
    ) {
        val normalizedVote = TelemetrySchema.normalizeVote(vote) ?: return
        track(
            TelemetrySchema.Events.DICTIONARY_MEANING_FEEDBACK,
            props =
                mapOf(
                    "dictionary_lookup_id" to lookupId,
                    "term_ref" to TelemetryRedactor.dictionaryTermRef(term),
                    "term_category" to TelemetryRedactor.normalizeTermCategory(term),
                    "detected_domain" to TelemetryRedactor.sanitizeCategoryLabel(detectedDomain),
                    "book_subject" to TelemetryRedactor.sanitizeCategoryLabel(bookSubject),
                    TelemetrySchema.Props.RANK to rank,
                    "vote" to normalizedVote,
                    "dictionary_provider" to provider,
                    "is_online" to onlineSource,
                ),
            dedupeKey = "dict_fb:$lookupId:$rank:$normalizedVote",
        )
    }

    fun onDictionaryLookupFailed(
        lookupId: String,
        term: String,
        detectedDomain: String,
        bookSubject: String,
        provider: String,
        failureCategory: String,
        durationMs: Double,
        onlineSource: Boolean,
    ) {
        val props =
            mapOf(
                "dictionary_lookup_id" to lookupId,
                "term_ref" to TelemetryRedactor.dictionaryTermRef(term),
                "term_category" to TelemetryRedactor.normalizeTermCategory(term),
                "detected_domain" to TelemetryRedactor.sanitizeCategoryLabel(detectedDomain),
                "book_subject" to TelemetryRedactor.sanitizeCategoryLabel(bookSubject),
                "dictionary_provider" to provider,
                "failure_category" to failureCategory,
                TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
                "is_online" to onlineSource,
            )
        track(TelemetrySchema.Events.DICTIONARY_LOOKUP_FAILED, props = props, dedupeKey = "dict_fail:$lookupId")
        logDiagnostic("warn", "dictionary", "Dictionary lookup failed: $failureCategory", props)
    }

    // ---- Reader Diagnostics (Section 9) ----

    fun onPrimaryReaderOpened(
        documentId: String,
        sourceType: String,
        mediaType: String,
        category: String,
        pageCount: Int,
        durationMs: Double,
    ) {
        track(
            TelemetrySchema.Events.READER_PRIMARY_OPENED,
            props =
                mapOf(
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                    "source_type" to sourceType,
                    "media_type" to mediaType,
                    TelemetrySchema.Props.SOURCE_CATEGORY to TelemetryRedactor.sanitizeCategoryLabel(category),
                    "page_count" to pageCount,
                    TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
                ),
        )
    }

    fun onSecondaryReaderOpened(
        documentId: String,
        sourceType: String,
        mediaType: String,
        connectionId: String?,
        retrievalRequestId: String?,
        pageNumber: Int?,
        durationMs: Double,
    ) {
        track(
            TelemetrySchema.Events.READER_SECONDARY_OPENED,
            props =
                buildMap {
                    put(TelemetrySchema.Props.TARGET_DOCUMENT_REF, TelemetryRedactor.documentRef(documentId))
                    put("source_type", sourceType)
                    put("media_type", mediaType)
                    connectionId?.let { put(TelemetrySchema.Props.CONNECTION_ID, it) }
                    retrievalRequestId?.let { put(TelemetrySchema.Props.RETRIEVAL_REQUEST_ID, it) }
                    pageNumber?.let { put("page_number", it) }
                    put(TelemetrySchema.Props.DURATION_MS, roundMs(durationMs))
                },
        )
    }

    fun onConnectedBookOpened(
        sourceDocumentId: String,
        targetDocumentId: String,
        connectionId: String,
        retrievalRequestId: String,
        sourceType: String,
        pageNumber: Int?,
        success: Boolean,
        durationMs: Double,
    ) {
        track(
            TelemetrySchema.Events.CONNECTED_BOOK_OPENED,
            props =
                buildMap {
                    put(TelemetrySchema.Props.SOURCE_DOCUMENT_REF, TelemetryRedactor.documentRef(sourceDocumentId))
                    put(TelemetrySchema.Props.TARGET_DOCUMENT_REF, TelemetryRedactor.documentRef(targetDocumentId))
                    put(TelemetrySchema.Props.CONNECTION_ID, connectionId)
                    put(TelemetrySchema.Props.RETRIEVAL_REQUEST_ID, retrievalRequestId)
                    put("source_type", sourceType)
                    pageNumber?.let { put("page_number", it) }
                    put("success", success)
                    put(TelemetrySchema.Props.DURATION_MS, roundMs(durationMs))
                },
        )
    }

    fun onReaderPageLoaded(
        readerRole: String,
        documentId: String,
        sourceType: String,
        pageIndex: Int,
        durationMs: Double,
        renderedPdf: Boolean,
    ) {
        track(
            TelemetrySchema.Events.READER_PAGE_LOADED,
            props =
                mapOf(
                    "reader_role" to readerRole,
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                    "source_type" to sourceType,
                    "page_index" to pageIndex,
                    "rendered_pdf" to renderedPdf,
                    TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
                ),
            dedupeKey = "page_ok:$readerRole:$documentId:$pageIndex",
        )
    }

    fun onReaderPageFailed(
        readerRole: String,
        documentId: String,
        sourceType: String,
        pageIndex: Int,
        failureCategory: String,
        durationMs: Double,
        throwable: Throwable? = null,
    ) {
        val props =
            mapOf(
                "reader_role" to readerRole,
                TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                "source_type" to sourceType,
                "page_index" to pageIndex,
                "failure_category" to failureCategory,
                TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
            )
        track(TelemetrySchema.Events.READER_PAGE_FAILED, props = props)
        logDiagnostic("error", "reader", "Reader page failure ($readerRole): $failureCategory", props)
        if (throwable != null && isTelemetryEnabled()) {
            runCatching { transport.captureError(throwable, commonProperties(props)) }
        }
    }

    fun onReaderSwitched(
        fromRole: String,
        toRole: String,
        documentId: String,
        sourceType: String,
    ) {
        track(
            TelemetrySchema.Events.READER_SWITCHED,
            props =
                mapOf(
                    "from_reader" to fromRole,
                    "to_reader" to toRole,
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                    "source_type" to sourceType,
                ),
            dedupeKey = "switch:$fromRole->$toRole:$documentId",
        )
    }

    fun onReaderPositionRestored(
        readerRole: String,
        documentId: String,
        sourceType: String,
        pageIndex: Int,
        scrollOffset: Int,
    ) {
        track(
            TelemetrySchema.Events.READER_POSITION_RESTORED,
            props =
                mapOf(
                    "reader_role" to readerRole,
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                    "source_type" to sourceType,
                    "restored_page_index" to pageIndex,
                    "restored_scroll_offset" to scrollOffset,
                ),
            dedupeKey = "pos_restored:$readerRole:$documentId:$pageIndex:$scrollOffset",
        )
    }

    // ---- Google Drive Diagnostics (Section 9) ----

    fun onDriveAuthAttempted(source: String) {
        track(
            TelemetrySchema.Events.DRIVE_AUTH_ATTEMPTED,
            props =
                mapOf(
                    "trigger_source" to source,
                    "network_status" to currentNetworkStatus(),
                ),
        )
    }

    fun onDriveAuthCompleted(
        outcome: String,
        durationMs: Double,
        failureCategory: String? = null,
    ) {
        track(
            TelemetrySchema.Events.DRIVE_AUTH_COMPLETED,
            props =
                buildMap {
                    put("outcome", outcome)
                    put(TelemetrySchema.Props.DURATION_MS, roundMs(durationMs))
                    put("network_status", currentNetworkStatus())
                    failureCategory?.let { put("failure_category", it) }
                },
        )
    }

    fun onDriveMetadataFetched(
        operation: String,
        driveFileId: String?,
        httpStatusCategory: String,
        itemCount: Int,
        durationMs: Double,
    ) {
        track(
            TelemetrySchema.Events.DRIVE_METADATA_FETCHED,
            props =
                mapOf(
                    "operation" to operation,
                    "drive_file_ref" to TelemetryRedactor.driveFileRef(driveFileId),
                    "http_status_category" to httpStatusCategory,
                    "item_count" to itemCount,
                    "network_status" to currentNetworkStatus(),
                    TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
                ),
        )
    }

    fun onDriveRangeDownloaded(
        driveFileId: String,
        bytesRequested: Long,
        bytesTransferred: Long,
        httpStatusCategory: String,
        durationMs: Double,
        cacheHit: Boolean,
    ) {
        track(
            TelemetrySchema.Events.DRIVE_RANGE_DOWNLOADED,
            props =
                mapOf(
                    "drive_file_ref" to TelemetryRedactor.driveFileRef(driveFileId),
                    "bytes_requested" to bytesRequested,
                    "bytes_transferred" to bytesTransferred,
                    "http_status_category" to httpStatusCategory,
                    "cache_hit" to cacheHit,
                    "network_status" to currentNetworkStatus(),
                    TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
                ),
        )
    }

    fun onDriveRequestFailed(
        operation: String,
        driveFileId: String?,
        httpStatusCode: Int?,
        httpStatusCategory: String,
        failureCategory: String,
        durationMs: Double,
    ) {
        val props =
            buildMap<String, Any> {
                put("operation", operation)
                put("drive_file_ref", TelemetryRedactor.driveFileRef(driveFileId))
                httpStatusCode?.let { put("http_status_code", it) }
                put("http_status_category", httpStatusCategory)
                put("failure_category", failureCategory)
                put("network_status", currentNetworkStatus())
                put(TelemetrySchema.Props.DURATION_MS, roundMs(durationMs))
            }
        track(TelemetrySchema.Events.DRIVE_REQUEST_FAILED, props = props)
        logDiagnostic("error", "drive", "Drive request failed ($operation): $httpStatusCategory/$failureCategory", props)
    }

    fun onDriveRevisionDetected(
        driveFileId: String,
        documentId: String?,
        changeType: String,
        previousRevisionHash: String?,
        newRevisionHash: String?,
    ) {
        track(
            TelemetrySchema.Events.DRIVE_REVISION_DETECTED,
            props =
                mapOf(
                    "drive_file_ref" to TelemetryRedactor.driveFileRef(driveFileId),
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                    "change_type" to changeType,
                    "had_previous_revision" to !previousRevisionHash.isNullOrBlank(),
                    "has_new_revision" to !newRevisionHash.isNullOrBlank(),
                ),
        )
    }

    // ---- PDF & Semantic Index Diagnostics (Section 9) ----

    fun onPdfImportStarted(
        documentId: String,
        sourceType: String,
        mediaType: String,
        sizeBytes: Long,
    ) {
        track(
            TelemetrySchema.Events.PDF_IMPORT_STARTED,
            props =
                mapOf(
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                    "source_type" to sourceType,
                    "media_type" to mediaType,
                    "size_bytes" to sizeBytes,
                ),
            dedupeKey = "pdf_start:$documentId",
        )
    }

    fun onPdfImportCompleted(
        documentId: String,
        sourceType: String,
        extractionDurationMs: Double,
        indexDurationMs: Double,
        passageCount: Int,
        pageCount: Int,
        extractionMethod: String,
    ) {
        track(
            TelemetrySchema.Events.PDF_IMPORT_COMPLETED,
            props =
                mapOf(
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                    "source_type" to sourceType,
                    "extraction_duration_ms" to roundMs(extractionDurationMs),
                    "index_generation_duration_ms" to roundMs(indexDurationMs),
                    TelemetrySchema.Props.DURATION_MS to roundMs(extractionDurationMs + indexDurationMs),
                    "passage_count" to passageCount,
                    "page_count" to pageCount,
                    "extraction_method" to extractionMethod,
                ),
            dedupeKey = "pdf_done:$documentId",
        )
    }

    fun onPdfImportFailed(
        documentId: String,
        sourceType: String,
        failureCategory: String,
        durationMs: Double,
        throwable: Throwable? = null,
    ) {
        val props =
            mapOf(
                TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                "source_type" to sourceType,
                "failure_category" to failureCategory,
                TelemetrySchema.Props.DURATION_MS to roundMs(durationMs),
            )
        track(TelemetrySchema.Events.PDF_IMPORT_FAILED, props = props)
        logDiagnostic("error", "pdf_import", "PDF/document import failed: $failureCategory", props)
        if (throwable != null && isTelemetryEnabled()) {
            runCatching { transport.captureError(throwable, commonProperties(props)) }
        }
    }

    fun onSpacedLetterStatistics(
        documentId: String,
        pagesInspected: Int,
        affectedPages: Int,
        spacedRunCount: Int,
        repairedTokenCount: Int,
        spacedCharacterRatio: Double,
    ) {
        if (pagesInspected <= 0 && spacedRunCount <= 0) return
        track(
            TelemetrySchema.Events.PDF_SPACED_LETTERS_DETECTED,
            props =
                mapOf(
                    TelemetrySchema.Props.SOURCE_DOCUMENT_REF to TelemetryRedactor.documentRef(documentId),
                    "pages_inspected" to pagesInspected,
                    "affected_pages" to affectedPages,
                    "spaced_run_count" to spacedRunCount,
                    "repaired_token_count" to repairedTokenCount,
                    "spaced_char_ratio" to roundMs(spacedCharacterRatio * 10_000.0) / 10_000.0,
                ),
            dedupeKey = "spaced:$documentId:$pagesInspected:$spacedRunCount",
        )
    }

    fun onSemanticIndexGenerated(
        retrievalMode: String,
        embeddedPassages: Int,
        totalPassages: Int,
        durationMs: Double,
        vectorCount: Long,
        documentCount: Int,
        success: Boolean,
        failureCategory: String? = null,
    ) {
        val props =
            buildMap<String, Any> {
                put(TelemetrySchema.Props.RETRIEVAL_MODE, retrievalMode)
                put("embedded_passages", embeddedPassages)
                put("total_passages", totalPassages)
                put(TelemetrySchema.Props.DURATION_MS, roundMs(durationMs))
                put("vector_count", vectorCount)
                put("document_count", documentCount)
                put("success", success)
                failureCategory?.let { put("failure_category", it) }
            }
        track(TelemetrySchema.Events.SEMANTIC_INDEX_GENERATED, props = props)
    }

    fun onSemanticSidecarValidated(
        valid: Boolean,
        retrievalMode: String,
        vectorCount: Long,
        documentCount: Int,
        dimensions: Int,
        durationMs: Double,
        failureCategory: String? = null,
    ) {
        val props =
            buildMap<String, Any> {
                put("valid", valid)
                put(TelemetrySchema.Props.RETRIEVAL_MODE, retrievalMode)
                put("vector_count", vectorCount)
                put("document_count", documentCount)
                put("dimensions", dimensions)
                put(TelemetrySchema.Props.DURATION_MS, roundMs(durationMs))
                failureCategory?.let { put("failure_category", it) }
            }
        track(TelemetrySchema.Events.SEMANTIC_SIDECAR_VALIDATED, props = props)
        if (!valid) {
            logDiagnostic("warn", "semantic_index", "Semantic sidecar validation failed", props)
        }
    }

    // ---- Diagnostics & Errors ----

    fun logDiagnostic(
        severity: String,
        category: String,
        message: String,
        attributes: Map<String, Any?> = emptyMap(),
    ) {
        val identity = preferences.snapshotIdentity()
        val combinedAttrs =
            LinkedHashMap<String, String>(attributes.size + 5).apply {
                put(TelemetrySchema.Props.TESTER_ALIAS, identity.testerAlias)
                put(TelemetrySchema.Props.INSTALL_ID, identity.installId)
                put(TelemetrySchema.Props.APP_VERSION, identity.appVersion)
                put(TelemetrySchema.Props.RETRIEVAL_MODE, identity.retrievalMode)
                put("category", category)
                putAll(TelemetryRedactor.redactLogAttributes(attributes))
            }
        queue.recordLog(severity, category, message, combinedAttrs)
        if (!isTelemetryEnabled()) return
        runCatching {
            transport.sendLog(severity, TelemetryRedactor.redactString(message), combinedAttrs)
        }
    }

    fun recordError(
        category: String,
        throwable: Throwable,
        attributes: Map<String, Any?> = emptyMap(),
    ) {
        val safeProps =
            commonProperties(
                TelemetryRedactor.redactProperties(attributes) + mapOf("error_category" to category),
            )
        logDiagnostic("error", category, "${throwable.javaClass.simpleName}: ${throwable.message ?: "error"}", safeProps)
        if (!isTelemetryEnabled()) return
        runCatching {
            transport.captureError(throwable, safeProps)
        }
    }

    // ---- Exports (Section 13) ----

    fun exportFeedbackEvaluationJson(): String = feedbackStore.exportEvaluationJson()

    fun exportSingleConnectionDiagnosticJson(
        retrievalRequestId: String,
        connectionId: String,
        statementId: String,
        channel: String,
        rank: Int,
        retrievalMode: String,
        sourceDocumentId: String,
        targetDocumentId: String,
        sourcePassageId: String,
        targetPassageId: String,
        relationshipType: String,
        verificationStatus: String,
        score: Double,
        sourceExcerpt: String?,
        targetExcerpt: String?,
        explanation: String?,
        userConsentedLocalOnly: Boolean,
    ): String =
        feedbackStore.exportSingleConnectionDiagnosticJson(
            retrievalRequestId = retrievalRequestId,
            connectionId = connectionId,
            statementId = statementId,
            channel = channel,
            rank = rank,
            retrievalMode = retrievalMode,
            sourceDocumentRef = TelemetryRedactor.documentRef(sourceDocumentId),
            targetDocumentRef = TelemetryRedactor.documentRef(targetDocumentId),
            sourcePassageRef = TelemetryRedactor.passageRef(sourcePassageId),
            targetPassageRef = TelemetryRedactor.passageRef(targetPassageId),
            relationshipType = relationshipType,
            verificationStatus = verificationStatus,
            score = score,
            sourceExcerpt = sourceExcerpt,
            targetExcerpt = targetExcerpt,
            explanation = explanation,
            userConsentedLocalOnly = userConsentedLocalOnly,
        )

    private fun feedbackEventProps(record: FeedbackEvaluationRecord): Map<String, Any> =
        buildMap {
            put(TelemetrySchema.Props.RETRIEVAL_REQUEST_ID, record.retrievalRequestId)
            put(TelemetrySchema.Props.CONNECTION_ID, record.connectionId)
            put(TelemetrySchema.Props.STATEMENT_ID, record.statementId)
            put("vote", record.vote)
            record.feedbackReason?.let { put("feedback_reason", it) }
            put(TelemetrySchema.Props.CHANNEL, record.channel)
            put(TelemetrySchema.Props.RANK, record.rank)
            put(TelemetrySchema.Props.RETRIEVAL_MODE, record.retrievalMode)
            put(TelemetrySchema.Props.SOURCE_DOCUMENT_REF, record.sourceDocumentRef)
            put(TelemetrySchema.Props.TARGET_DOCUMENT_REF, record.targetDocumentRef)
            put(TelemetrySchema.Props.SOURCE_CATEGORY, record.sourceCategory)
            put(TelemetrySchema.Props.TARGET_CATEGORY, record.targetCategory)
        }

    private fun track(
        eventName: String,
        props: Map<String, Any?>,
        dedupeKey: String? = null,
    ) {
        if (!isTelemetryEnabled()) return
        val identity = preferences.snapshotIdentity()
        val timestampMs = nowMs()
        val sanitizedProps = commonProperties(TelemetryRedactor.redactProperties(props), timestampMs, identity)
        queue.enqueueEvent(
            name = eventName,
            distinctId = identity.installId,
            properties = sanitizedProps,
            dedupeKey = dedupeKey,
            timestampMs = timestampMs,
            onQueued = {
                if (runCatching { isOnlineProvider() }.getOrDefault(false) && transport.isConfigured) {
                    queue.flushBlocking(transport)
                }
            },
        )
    }

    private fun commonProperties(
        extra: Map<String, Any>,
        timestampMs: Long = nowMs(),
        identity: TelemetryInstallIdentity = preferences.snapshotIdentity(),
    ): Map<String, Any> {
        val merged = LinkedHashMap<String, Any>(extra.size + 9)
        merged[TelemetrySchema.Props.SCHEMA_VERSION] = TelemetrySchema.SCHEMA_VERSION
        merged[TelemetrySchema.Props.INSTALL_ID] = identity.installId
        merged[TelemetrySchema.Props.TESTER_ALIAS] = identity.testerAlias
        merged[TelemetrySchema.Props.APP_VERSION] = identity.appVersion
        merged[TelemetrySchema.Props.BUILD_TYPE] = identity.buildType
        merged[TelemetrySchema.Props.ANDROID_VERSION] = identity.androidVersion
        merged[TelemetrySchema.Props.DEVICE_MODEL] = identity.deviceModel
        merged.putIfAbsent(TelemetrySchema.Props.RETRIEVAL_MODE, identity.retrievalMode)
        merged[TelemetrySchema.Props.TIMESTAMP] = Instant.ofEpochMilli(timestampMs).toString()
        for ((k, v) in extra) {
            merged[k] = v
        }
        return TelemetryRedactor.redactProperties(merged)
    }

    private fun roundMs(value: Double): Double = if (!value.isFinite() || value < 0.0) 0.0 else kotlin.math.round(value * 100.0) / 100.0
}

/**
 * Application-wide telemetry gateway. Safely degrades to no-ops if uninitialized or disabled.
 */
object EntangleTelemetry {
    private val clientRef = AtomicReference<EntangleTelemetryClient?>(null)
    private val networkMonitorRef = AtomicReference<NetworkStatusMonitor?>(null)

    fun initialize(
        context: Context,
        metadata: TelemetryRuntimeMetadata = TelemetryRuntimeMetadata(),
    ): EntangleTelemetryClient {
        clientRef.get()?.let { return it }
        synchronized(this) {
            clientRef.get()?.let { return it }
            val appContext = context.applicationContext
            val telemetryDir = File(appContext.filesDir, "telemetry")
            val prefs = TelemetryPreferences.create(appContext, metadata)
            val queue = TelemetryQueue(telemetryDir)
            val feedbackStore = FeedbackEvaluationStore(telemetryDir)
            val transport = PostHogTelemetryClient(appContext)
            var monitor: NetworkStatusMonitor? = null
            monitor =
                NetworkStatusMonitor(appContext) {
                    clientRef.get()?.onNetworkRecovered()
                }
            val client =
                EntangleTelemetryClient(
                    preferences = prefs,
                    queue = queue,
                    feedbackStore = feedbackStore,
                    transport = transport,
                    networkStatusProvider = { monitor?.currentStatus() ?: "unknown" },
                    isOnlineProvider = { monitor?.isOnline() ?: false },
                )
            clientRef.set(client)
            networkMonitorRef.set(monitor)
            monitor.start()
            client.start()
            return client
        }
    }

    internal fun installForTesting(client: EntangleTelemetryClient?) {
        clientRef.getAndSet(client)?.shutdown()
    }

    fun clientOrNull(): EntangleTelemetryClient? = clientRef.get()

    fun isInitialized(): Boolean = clientRef.get() != null

    fun isTelemetryEnabled(): Boolean = clientRef.get()?.isTelemetryEnabled() ?: false

    fun setTelemetryEnabled(enabled: Boolean) {
        clientRef.get()?.setTelemetryEnabled(enabled)
    }

    fun testerAlias(): String = clientRef.get()?.testerAlias() ?: "tester_01"

    fun setTesterAlias(alias: String): String = clientRef.get()?.setTesterAlias(alias) ?: alias

    fun installId(): String = clientRef.get()?.installId().orEmpty()

    fun activeRetrievalMode(): String = clientRef.get()?.activeRetrievalMode() ?: TelemetryPreferences.DEFAULT_RETRIEVAL_MODE

    fun setActiveRetrievalMode(mode: String) {
        clientRef.get()?.setActiveRetrievalMode(mode)
    }

    fun currentNetworkStatus(): String = clientRef.get()?.currentNetworkStatus() ?: "unknown"

    fun newRetrievalRequestId(): String =
        clientRef.get()?.newRetrievalRequestId()
            ?: "req_${UUID.randomUUID().toString().replace("-", "").take(16)}"

    fun statusSnapshot(): TelemetryStatusSnapshot? = clientRef.get()?.statusSnapshot()

    fun onAppForegrounded() {
        clientRef.get()?.onAppForegrounded()
    }

    fun onAppBackgrounded() {
        clientRef.get()?.onAppBackgrounded()
    }

    fun flushAsync() {
        clientRef.get()?.flushIfOnline()
    }

    fun clearLocalData() {
        clientRef.get()?.clearLocalData()
    }

    fun exportFeedbackEvaluationJson(): String =
        clientRef.get()?.exportFeedbackEvaluationJson()
            ?: """{"schemaVersion":${TelemetrySchema.SCHEMA_VERSION},"containsSourceText":false,"recordCount":0,"records":[]}"""

    fun shutdown() {
        networkMonitorRef.getAndSet(null)?.stop()
        clientRef.getAndSet(null)?.shutdown()
    }
}
