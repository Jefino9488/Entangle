package dev.entangle.app.telemetry

import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.SourceLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TelemetryAcceptanceUnitTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RecordingTransport(
        override val isConfigured: Boolean = true,
        var failDelivery: Boolean = false,
        var throwOnAllCalls: Boolean = false,
    ) : TelemetryTransport {
        data class RecordedEvent(
            val name: String,
            val distinctId: String,
            val timestampEpochMs: Long,
            val properties: Map<String, Any>,
        )

        data class RecordedLog(
            val severity: String,
            val message: String,
            val attributes: Map<String, Any>,
        )

        val events = mutableListOf<RecordedEvent>()
        val logs = mutableListOf<RecordedLog>()
        val errors = mutableListOf<Pair<Throwable, Map<String, Any>>>()
        var currentOptOut: Boolean = false
        var flushCount: Int = 0

        override val name: String = "recording-test-transport"

        override fun initialize(
            identity: TelemetryInstallIdentity,
            optOut: Boolean,
        ) {
            if (throwOnAllCalls) error("Transport init exploded")
            currentOptOut = optOut
        }

        override fun updateIdentity(identity: TelemetryInstallIdentity) {
            if (throwOnAllCalls) error("Transport update exploded")
        }

        override fun setOptOut(optOut: Boolean) {
            if (throwOnAllCalls) error("Transport optOut exploded")
            currentOptOut = optOut
        }

        override fun sendEvent(
            name: String,
            distinctId: String,
            timestampEpochMs: Long,
            properties: Map<String, Any>,
        ): Boolean {
            if (throwOnAllCalls) error("PostHog network unreachable")
            if (currentOptOut || failDelivery) return false
            events.add(RecordedEvent(name, distinctId, timestampEpochMs, TelemetryRedactor.redactProperties(properties)))
            return true
        }

        override fun sendLog(
            severity: String,
            message: String,
            attributes: Map<String, Any>,
        ): Boolean {
            if (throwOnAllCalls) error("Log endpoint down")
            if (currentOptOut || failDelivery) return false
            logs.add(RecordedLog(severity, message, TelemetryRedactor.redactProperties(attributes)))
            return true
        }

        override fun captureError(
            throwable: Throwable,
            properties: Map<String, Any>,
        ) {
            if (throwOnAllCalls) error("Error endpoint down")
            if (currentOptOut) return
            errors.add(throwable to TelemetryRedactor.redactProperties(properties))
        }

        override fun flush() {
            if (throwOnAllCalls) error("Flush exploded")
            flushCount += 1
        }

        override fun shutdown() {
            if (throwOnAllCalls) error("Shutdown exploded")
        }
    }

    private fun newClient(
        dirName: String,
        storage: TelemetryPrefsStorage = InMemoryTelemetryStorage(),
        defaultEnabled: Boolean = true,
        testerAlias: String = "tester_01",
        transport: RecordingTransport = RecordingTransport(),
        online: () -> Boolean = { true },
    ): Triple<EntangleTelemetryClient, RecordingTransport, File> {
        val dir = tempFolder.newFolder(dirName)
        val metadata =
            TelemetryRuntimeMetadata(
                appVersion = "0.1.0-test",
                buildType = if (defaultEnabled) "debug" else "release",
                androidVersion = "15",
                deviceModel = "Pixel Test",
                defaultTelemetryEnabled = defaultEnabled,
                defaultTesterAlias = testerAlias,
            )
        val prefs = TelemetryPreferences(storage, metadata)
        val queue = TelemetryQueue(dir)
        val feedback = FeedbackEvaluationStore(dir)
        val client =
            EntangleTelemetryClient(
                preferences = prefs,
                queue = queue,
                feedbackStore = feedback,
                transport = transport,
                networkStatusProvider = { if (online()) "wifi" else "offline" },
                isOnlineProvider = online,
            )
        return Triple(client, transport, dir)
    }

    @Test
    fun threeInstallationsProduceDistinguishablePersistentIdsAndEvents() {
        val sharedTransport = RecordingTransport()
        val storage1 = InMemoryTelemetryStorage()
        val (client1, _, dir1) = newClient("install1", storage1, testerAlias = "tester_01", transport = sharedTransport)
        val (client2, _, _) = newClient("install2", testerAlias = "tester_02", transport = sharedTransport)
        val (client3, _, _) = newClient("install3", testerAlias = "tester_03", transport = sharedTransport)

        client1.start()
        client2.start()
        client3.start()
        client1.onRetrievalStarted("req-1", "doc-a", "psg-a", "Anatomy", "HYBRID_BINARY_INT8", 500, true)
        client2.onRetrievalStarted("req-2", "doc-b", "psg-b", "Law", "FP32_EXACT", 500, true)
        client3.onRetrievalStarted("req-3", "doc-c", "psg-c", "Physics", "HYBRID_BINARY_INT8", 500, true)

        client1.queue.awaitIdle()
        client2.queue.awaitIdle()
        client3.queue.awaitIdle()

        val id1 = client1.installId()
        val id2 = client2.installId()
        val id3 = client3.installId()
        assertNotEquals(id1, id2)
        assertNotEquals(id2, id3)
        assertNotEquals(id1, id3)

        val retrievalEvents = sharedTransport.events.filter { it.name == TelemetrySchema.Events.RETRIEVAL_STARTED }
        assertEquals(3, retrievalEvents.size)
        assertEquals(setOf(id1, id2, id3), retrievalEvents.map { it.distinctId }.toSet())
        assertEquals(setOf("tester_01", "tester_02", "tester_03"), retrievalEvents.map { it.properties["tester_alias"] }.toSet())

        // Simulated restart with same persistent storage retains exact install_id
        val restartedPrefs = TelemetryPreferences(storage1)
        assertEquals(id1, restartedPrefs.installId())
        assertEquals("tester_01", restartedPrefs.testerAlias())
        assertTrue(dir1.exists())
    }

    @Test
    fun displayedOpenedAndFeedbackPreserveCorrelationSchema() {
        val (client, transport, _) = newClient("corr")
        client.start()
        val reqId = client.newRetrievalRequestId()
        val ref =
            ContextualReference(
                id = "target-passage-1",
                documentTitle = "Gray's Anatomy.pdf",
                location = SourceLocation("doc-gray", "ed-1", "Ch 3", 42, 0, 120, "pdf", "v4", 5),
                excerpt = "Secret copyrighted text inside Gray's Anatomy",
                explanation = "Shared concept match",
                relationshipType = "ASSOCIATED_WITH",
                verificationStatus = "observed-assertion",
                discoveryChannel = "TYPED_ASSERTION",
            )
        val connId = ref.resolvedConnectionId("src-passage-9")
        val stmtId = ref.resolvedStatementId(connId, 1)
        assertTrue(connId.startsWith("conn_"))
        assertTrue(stmtId.startsWith("stmt_"))

        client.onConnectionResultImpressed(
            retrievalRequestId = reqId,
            connectionId = connId,
            statementId = stmtId,
            channel = ref.discoveryChannel,
            rank = 1,
            sourceDocumentId = "doc-moore",
            targetDocumentId = ref.location.documentId,
            sourceCategory = "Anatomy",
            targetCategory = "Anatomy",
            retrievalMode = "HYBRID_BINARY_INT8",
            visibilityRatio = 0.85f,
            dwellDurationMs = 1000L,
        )
        client.onConnectionResultOpened(
            retrievalRequestId = reqId,
            connectionId = connId,
            statementId = stmtId,
            channel = ref.discoveryChannel,
            rank = 1,
            sourceDocumentId = "doc-moore",
            targetDocumentId = ref.location.documentId,
            retrievalMode = "HYBRID_BINARY_INT8",
            openTarget = "bottom_reader",
            readerOpenedSuccess = true,
            durationMs = 18.4,
        )
        client.onConnectionStatementOpened(
            retrievalRequestId = reqId,
            connectionId = connId,
            statementId = stmtId,
            channel = ref.discoveryChannel,
            rank = 1,
            sourceDocumentId = "doc-moore",
            targetDocumentId = ref.location.documentId,
            retrievalMode = "HYBRID_BINARY_INT8",
            statementIndex = 0,
        )
        client.queue.awaitIdle()

        val opened = transport.events.single { it.name == TelemetrySchema.Events.CONNECTION_RESULT_OPENED }
        assertEquals(reqId, opened.properties["retrieval_request_id"])
        assertEquals(connId, opened.properties["connection_id"])
        assertEquals(stmtId, opened.properties["statement_id"])
        assertEquals(1, opened.properties["rank"])
        assertEquals(true, opened.properties["destination_reader_opened"])

        val stmt = transport.events.single { it.name == TelemetrySchema.Events.CONNECTION_STATEMENT_OPENED }
        assertEquals(stmtId, stmt.properties["statement_id"])
        assertEquals(connId, stmt.properties["connection_id"])
    }

    @Test
    fun feedbackTransitionsHandleIdempotencyReasonVocabularyAndVoteChanges() {
        val (client, transport, _) = newClient("fb")
        client.start()
        val reqId = "req_feedback_test"
        val connId = "conn_abc123"
        val stmtId = "stmt_def456"

        val t1 =
            client.onConnectionFeedbackAction(
                reqId,
                connId,
                stmtId,
                "up",
                "relevant",
                "SEMANTIC_SIMILARITY",
                2,
                "HYBRID_BINARY_INT8",
                "doc-1",
                "doc-2",
                "Medicine",
                "Anatomy",
            )
        assertTrue(t1 is FeedbackTransition.Submitted)

        // Repeated identical press is idempotent (no duplicate record/event)
        val tDup =
            client.onConnectionFeedbackAction(
                reqId,
                connId,
                stmtId,
                "up",
                "relevant",
                "SEMANTIC_SIMILARITY",
                2,
                "HYBRID_BINARY_INT8",
                "doc-1",
                "doc-2",
                "Medicine",
                "Anatomy",
            )
        assertEquals(FeedbackTransition.NoChange, tDup)

        // Switching vote up -> down emits connection_feedback_changed
        val tChange =
            client.onConnectionFeedbackAction(
                reqId,
                connId,
                stmtId,
                "down",
                "wrong_context",
                "SEMANTIC_SIMILARITY",
                2,
                "HYBRID_BINARY_INT8",
                "doc-1",
                "doc-2",
                "Medicine",
                "Anatomy",
            )
        assertTrue(tChange is FeedbackTransition.Changed)
        val changed = tChange as FeedbackTransition.Changed
        assertEquals("up", changed.oldVote)
        assertEquals("down", changed.newVote)

        client.queue.awaitIdle()
        assertEquals(1, transport.events.count { it.name == TelemetrySchema.Events.CONNECTION_FEEDBACK_SUBMITTED })
        val changeEvent = transport.events.single { it.name == TelemetrySchema.Events.CONNECTION_FEEDBACK_CHANGED }
        assertEquals("up", changeEvent.properties["old_vote"])
        assertEquals("down", changeEvent.properties["new_vote"])
        assertEquals("wrong_context", changeEvent.properties["feedback_reason"])
        assertEquals(1, client.feedbackStore.recordCount())

        // Invalid reason outside controlled vocabulary is stripped safely
        assertFalse(TelemetrySchema.isValidReason("down", "relevant"))
        assertTrue(TelemetrySchema.isValidReason("down", "poor_extraction"))
        assertTrue(TelemetrySchema.isValidReason("up", "useful_cross_book_reference"))
    }

    @Test
    fun offlineQueuePersistsBoundsDeduplicatesAndFlushesOnNetworkRecovery() {
        var online = false
        val transport = RecordingTransport()
        val (client, _, dir) =
            newClient(
                "offline_q",
                transport = transport,
                online = { online },
            )
        client.start()
        client.queue.awaitIdle()

        // Duplicate within dedupe window is suppressed; distinct events are persisted offline
        client.onConnectionResultDismissed("req-9", "conn-9", "stmt-9", "LEXICAL_BM25", 4, "d1", "d2", "FP32_EXACT")
        client.onConnectionResultDismissed("req-9", "conn-9", "stmt-9", "LEXICAL_BM25", 4, "d1", "d2", "FP32_EXACT")
        client.onDictionaryLookupStarted("dict-1", "carpal", "medical", "Anatomy", false)
        client.queue.awaitIdle()

        // Should have session_active + 1 dismiss + 1 dict = 3 events queued while offline, 0 sent yet
        assertEquals(0, transport.events.size)
        assertEquals(3, client.queue.pendingCount())

        // Re-create queue from same directory simulating app restart before network recovery
        val restartedQueue = TelemetryQueue(dir)
        assertEquals(3, restartedQueue.pendingCount())

        // Bounded eviction test on small queue
        val boundedDir = tempFolder.newFolder("bounded")
        val smallQueue = TelemetryQueue(boundedDir, maxQueueEvents = 2)
        smallQueue.enqueueBlocking("ev1", "id", emptyMap(), timestampMs = 1000L)
        smallQueue.enqueueBlocking("ev2", "id", emptyMap(), timestampMs = 2000L)
        smallQueue.enqueueBlocking("ev3", "id", emptyMap(), timestampMs = 3000L)
        assertEquals(2, smallQueue.pendingCount())
        assertEquals(1, smallQueue.droppedCount())
        assertEquals(listOf("ev2", "ev3"), smallQueue.pendingSnapshot().map { it.name })

        // Network returns -> flush delivers queued offline events cleanly
        online = true
        val flushed = restartedQueue.flushBlocking(transport)
        assertEquals(3, flushed)
        assertEquals(0, restartedQueue.pendingCount())
        assertEquals(3, transport.events.size)
    }

    @Test
    fun redactorScrubsEmailsTokensPathsAndSourceTextEverywhere() {
        val dirty =
            mapOf(
                "email" to "reader@gmail.com",
                "access_token" to "ya29.supersecret",
                "refresh_token" to "1//0refreshsecret",
                "text" to "Private copyrighted sentence from book",
                "excerpt_quote" to "Quoted sentence",
                "local_path" to "/storage/emulated/0/Books/private.pdf",
                "document_title" to "My Secret Diary.pdf",
                "safe_field" to "Sent by john.doe@example.com with Bearer tok_999 from /data/user/0/dev.entangle.app/files/secret.pdf",
                "channel" to "HYBRID_BINARY_INT8",
                "nested" to
                    mapOf(
                        "password" to "hunter2",
                        "file_name" to "diary.epub",
                        "rank" to 1,
                    ),
            )

        val cleaned = TelemetryRedactor.redactProperties(dirty)
        assertFalse(cleaned.containsKey("email"))
        assertFalse(cleaned.containsKey("access_token"))
        assertFalse(cleaned.containsKey("refresh_token"))
        assertFalse(cleaned.containsKey("text"))
        assertFalse(cleaned.containsKey("excerpt_quote"))
        assertFalse(cleaned.containsKey("local_path"))
        assertFalse(cleaned.containsKey("document_title"))
        assertEquals("HYBRID_BINARY_INT8", cleaned["channel"])

        val safeField = cleaned["safe_field"] as String
        assertFalse(safeField.contains("john.doe@example.com"))
        assertFalse(safeField.contains("tok_999"))
        assertFalse(safeField.contains("/data/user/0"))
        assertTrue(safeField.contains("[REDACTED]"))

        @Suppress("UNCHECKED_CAST")
        val nested = cleaned["nested"] as Map<String, Any>
        assertFalse(nested.containsKey("password"))
        assertFalse(nested.containsKey("file_name"))
        assertEquals(1, nested["rank"])

        // Pseudonymous identifiers never echo original readable names
        val docRef = TelemetryRedactor.documentRef("Confidential Book Title")
        assertTrue(docRef.startsWith("doc_"))
        assertFalse(docRef.contains("Confidential"))
    }

    @Test
    fun safeFeedbackExportOmitsSourceTextWhileSingleConnectionDiagnosticRequiresConsent() {
        val (client, _, _) = newClient("export_test")
        client.start()
        client.onConnectionFeedbackAction(
            "req_exp_1",
            "conn_exp_1",
            "stmt_exp_1",
            "down",
            "unrelated",
            "LEXICAL_BM25",
            3,
            "HYBRID_BINARY_INT8",
            "doc-src",
            "doc-tgt",
            "History",
            "Law",
        )

        val safeJson = client.exportFeedbackEvaluationJson()
        val parsedSafe = TelemetryJson.parseObject(safeJson)!!
        assertEquals(false, parsedSafe["containsSourceText"])
        assertEquals(1L, parsedSafe["recordCount"])
        assertFalse(safeJson.contains("sourceExcerpt"))
        assertFalse(safeJson.contains("doc-src"))
        assertTrue(safeJson.contains(TelemetryRedactor.documentRef("doc-src")))

        val withoutConsentJson =
            client.exportSingleConnectionDiagnosticJson(
                "req_exp_1",
                "conn_exp_1",
                "stmt_exp_1",
                "LEXICAL_BM25",
                3,
                "HYBRID_BINARY_INT8",
                "doc-src",
                "doc-tgt",
                "psg-src",
                "psg-tgt",
                "SHARED_WORDING",
                "observed-lexical",
                0.71,
                "Private passage text",
                "Private target text",
                "Explanation",
                userConsentedLocalOnly = false,
            )
        val parsedNoConsent = TelemetryJson.parseObject(withoutConsentJson)!!
        assertEquals(false, parsedNoConsent["includesSourceExcerpt"])
        assertNull(parsedNoConsent["sourceExcerpt"])

        val withConsentJson =
            client.exportSingleConnectionDiagnosticJson(
                "req_exp_1",
                "conn_exp_1",
                "stmt_exp_1",
                "LEXICAL_BM25",
                3,
                "HYBRID_BINARY_INT8",
                "doc-src",
                "doc-tgt",
                "psg-src",
                "psg-tgt",
                "SHARED_WORDING",
                "observed-lexical",
                0.71,
                "Private passage text",
                "Private target text",
                "Explanation",
                userConsentedLocalOnly = true,
            )
        val parsedConsent = TelemetryJson.parseObject(withConsentJson)!!
        assertEquals(true, parsedConsent["includesSourceExcerpt"])
        assertEquals("Private passage text", parsedConsent["sourceExcerpt"])
    }

    @Test
    fun hostileTransportFailuresNeverCrashOrInterruptOperations() {
        val hostile = RecordingTransport(isConfigured = true, throwOnAllCalls = true)
        val (client, _, _) = newClient("hostile", transport = hostile)

        // Must never throw on start, events, logs, errors, flush, opt-in toggle, or shutdown
        client.start()
        client.onRetrievalStarted("req-safe", "doc-1", "psg-1", "General", "FP32_EXACT", 500, true)
        client.recordError("pdf_import", IllegalStateException("Corrupt stream"))
        val fb =
            client.onConnectionFeedbackAction(
                "req-safe",
                "conn-safe",
                "stmt-safe",
                "up",
                "relevant",
                "TYPED_ASSERTION",
                1,
                "FP32_EXACT",
                "doc-1",
                "doc-2",
                "General",
                "General",
            )
        assertTrue(fb is FeedbackTransition.Submitted)
        client.queue.awaitIdle()
        client.setTesterAlias("tester_02")
        client.flushNow()
        assertNotNull(client.queue.lastFlushError())
        client.shutdown()
    }

    @Test
    fun releaseBuildDisablesTelemetryByDefaultUntilUserOptsIn() {
        val (client, transport, _) = newClient("release_default", defaultEnabled = false)
        client.start()
        assertFalse(client.isTelemetryEnabled())
        assertTrue(transport.currentOptOut)

        client.onRetrievalStarted("req-r1", "d1", "p1", "Physics", "FP32_EXACT", 500, true)
        client.onDictionaryLookupStarted("dl-1", "entropy", "stem", "Physics", false)
        client.queue.awaitIdle()
        assertEquals(0, transport.events.size)
        assertEquals(0, client.queue.pendingCount())

        // Explicit user opt-in enables event collection
        client.setTelemetryEnabled(true)
        assertTrue(client.isTelemetryEnabled())
        assertFalse(transport.currentOptOut)
        client.onDictionaryLookupStarted("dl-2", "enthalpy", "stem", "Physics", false)
        client.queue.awaitIdle()
        assertTrue(transport.events.any { it.name == TelemetrySchema.Events.DICTIONARY_LOOKUP_STARTED })
    }

    @Test
    fun dictionaryAndSpacedLetterTelemetryCaptureRequiredFieldsWithoutRawQueries() {
        val (client, transport, _) = newClient("dict_pdf")
        client.start()
        client.onDictionaryLookupStarted("dl-100", "brachial", "medical", "Anatomy", false)
        client.onDictionarySensesDisplayed("dl-100", "brachial", "medical", "Anatomy", 4, "wordnet31_offline", 12.5, false, false)
        client.onDictionarySenseSelected("dl-100", "brachial", "medical", "Anatomy", 4, 2, "wordnet31_offline", false, "adjective")
        client.onDictionaryMeaningFeedback("dl-100", "brachial", "medical", "Anatomy", 2, "up", "wordnet31_offline", false)

        val stats = SpacedLetterDetector.analyzePages(listOf("M e d i a n   n e r v e passes normally", "Normal prose page"))
        assertEquals(2, stats.pagesInspected)
        assertEquals(1, stats.affectedPages)
        assertEquals(2, stats.spacedRunCount)
        assertTrue(stats.spacedCharacterRatio > 0.0)

        client.onSpacedLetterStatistics(
            documentId = "doc-scanned-1",
            pagesInspected = stats.pagesInspected,
            affectedPages = stats.affectedPages,
            spacedRunCount = stats.spacedRunCount,
            repairedTokenCount = stats.repairedTokenCount,
            spacedCharacterRatio = stats.spacedCharacterRatio,
        )
        client.queue.awaitIdle()

        val selected = transport.events.single { it.name == TelemetrySchema.Events.DICTIONARY_SENSE_SELECTED }
        assertEquals(2, selected.properties["rank"])
        assertEquals(false, selected.properties["selected_first_recommended"])
        assertEquals(true, selected.properties["selected_alternative_meaning"])
        assertFalse(selected.properties.toString().contains("brachial"))

        val spacedEvent = transport.events.single { it.name == TelemetrySchema.Events.PDF_SPACED_LETTERS_DETECTED }
        assertEquals(2, spacedEvent.properties["spaced_run_count"])
        assertEquals(1, spacedEvent.properties["affected_pages"])
    }
}
