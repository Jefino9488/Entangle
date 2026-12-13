package dev.entangle.app.diagnostics

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.core.content.FileProvider
import dev.entangle.app.BuildConfig
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ConnectionGroup
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.GroupedReferences
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.telemetry.EntangleTelemetry
import dev.entangle.app.telemetry.TelemetryRedactor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal data class DiagnosticsSummary(
    val totalActiveMinutes: Double = 0.0,
    val sessionsCount: Int = 0,
    val documentsOpened: Int = 0,
    val pageTurns: Int = 0,
    val passagesDoubleTapped: Int = 0,
    val totalConnectionsShown: Int = 0,
    val connectionsClicked: Int = 0,
    val connectedPassagesOpened: Int = 0,
    val thumbsUpCount: Int = 0,
    val thumbsDownCount: Int = 0,
    val totalEvents: Int = 0,
    val logBytes: Long = 0L,
    val recentLines: List<String> = emptyList(),
)

internal object PlatformDiagnostics {
    private const val PREFS_NAME = "entangle_debug_audit_prefs"
    private const val MAX_LOG_BYTES = 16L * 1024L * 1024L
    private val io = Executors.newSingleThreadExecutor()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var sessionStartElapsedMs: Long = 0L

    @Volatile
    private var lastDocumentEnterMs: Long = 0L

    @Volatile
    private var lastDocumentTitle: String? = null

    private val mutableSummary = MutableStateFlow(DiagnosticsSummary())
    val summaryFlow = mutableSummary.asStateFlow()

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            refreshSummaryAsync()
        }
    }

    fun onAppResume(context: Context) {
        init(context)
        if (sessionStartElapsedMs == 0L) {
            sessionStartElapsedMs = SystemClock.elapsedRealtime()
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val sessions = prefs.getInt("sessions", 0) + 1
            prefs.edit().putInt("sessions", sessions).apply()
            appendEvent(
                "app_session_start",
                JSONObject().put("sessionNumber", sessions),
            )
        }
    }

    fun onAppPause(context: Context) {
        init(context)
        val started = sessionStartElapsedMs
        if (started > 0L) {
            val delta = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
            sessionStartElapsedMs = 0L
            val ctx = appContext ?: return
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val totalMs = prefs.getLong("totalForegroundMs", 0L) + delta
            prefs.edit().putLong("totalForegroundMs", totalMs).apply()
            appendEvent(
                "app_session_pause",
                JSONObject()
                    .put("sessionDurationMs", delta)
                    .put("totalActiveMinutes", "%.2f".format(totalMs / 60_000.0).toDouble()),
            )
        }
    }

    fun recordDocumentOpened(document: LibraryDocument) {
        val now = SystemClock.elapsedRealtime()
        val prevDocRef = lastDocumentTitle
        val prevDwellMs = if (lastDocumentEnterMs > 0L) now - lastDocumentEnterMs else 0L
        lastDocumentEnterMs = now
        val docRef = TelemetryRedactor.documentRef(document.id)
        lastDocumentTitle = docRef
        incrementCounter("documentsOpened")
        appendEvent(
            "document_opened",
            JSONObject()
                .put("documentRef", docRef)
                .put("mediaType", document.mediaType)
                .put("pageIndex", document.pageIndex)
                .put("indexedPassages", document.indexedPassages)
                .put("previousDocumentRef", prevDocRef)
                .put("previousDwellMs", prevDwellMs),
        )
    }

    fun recordPageChanged(
        document: LibraryDocument,
        newPageIndex: Int,
    ) {
        incrementCounter("pageTurns")
        appendEvent(
            "page_changed",
            JSONObject()
                .put("documentRef", TelemetryRedactor.documentRef(document.id))
                .put("fromPageIndex", document.pageIndex)
                .put("toPageIndex", newPageIndex),
        )
    }

    fun recordPassageDoubleTapped(
        passage: SourcePassage,
        domainProfile: String?,
        otherBooksOnly: Boolean,
    ): String {
        val interactionId = EntangleTelemetry.newRetrievalRequestId()
        incrementCounter("passagesDoubleTapped")
        appendEvent(
            "passage_double_tapped",
            JSONObject()
                .put("interactionId", interactionId)
                .put("sourcePassageRef", TelemetryRedactor.passageRef(passage.id))
                .put("sourceDocumentRef", TelemetryRedactor.documentRef(passage.documentId))
                .put("pageNumber", passage.pageNumber)
                .put("ordinal", passage.ordinal)
                .put("domainProfile", TelemetryRedactor.sanitizeCategoryLabel(domainProfile))
                .put("otherBooksOnly", otherBooksOnly),
        )
        return interactionId
    }

    fun recordConnectionsShown(
        interactionId: String?,
        passage: SourcePassage,
        references: List<ContextualReference>,
        grouped: GroupedReferences?,
        retrievalMillis: Long,
    ) {
        incrementCounter("totalConnectionsShown", references.size)
        val candidatesJson = JSONArray()
        references.take(25).forEachIndexed { idx, ref ->
            val connId = ref.resolvedConnectionId(passage.id)
            val stmtId = ref.resolvedStatementId(connId, idx + 1)
            val obj =
                JSONObject()
                    .put("rank", idx + 1)
                    .put("connectionId", connId)
                    .put("statementId", stmtId)
                    .put("targetDocumentRef", TelemetryRedactor.documentRef(ref.location.documentId))
                    .put("targetPageNumber", ref.location.pageNumber)
                    .put("targetOrdinal", ref.location.passageOrdinal)
                    .put("channel", ref.discoveryChannel)
                    .put("relationshipType", ref.relationshipType)
                    .put("verificationStatus", ref.verificationStatus)
                    .put("epistemicStatus", ref.epistemicStatus)
                    .put("score", ref.score)
                    .put("feedback", ref.feedback?.name)
                    .put("feedbackReason", ref.feedbackReason)
            ref.scoreBreakdown?.let { sb ->
                obj.put(
                    "scoreBreakdown",
                    JSONObject()
                        .put("lexical", sb.lexical)
                        .put("concept", sb.concept)
                        .put("relation", sb.relation)
                        .put("vector", sb.vector)
                        .put("bibliographic", sb.bibliographic),
                )
            }
            candidatesJson.put(obj)
        }
        appendEvent(
            "connections_shown",
            JSONObject()
                .put("interactionId", interactionId)
                .put("sourcePassageRef", TelemetryRedactor.passageRef(passage.id))
                .put("sourceDocumentRef", TelemetryRedactor.documentRef(passage.documentId))
                .put("sourcePageNumber", passage.pageNumber)
                .put("retrievalMillis", retrievalMillis)
                .put("shownCount", references.size)
                .put("sourceConceptCount", grouped?.sourceConcepts?.size ?: 0)
                .put("candidates", candidatesJson),
        )
    }

    fun recordConnectionSelected(
        interactionId: String?,
        sourcePassage: SourcePassage?,
        reference: ContextualReference,
        group: ConnectionGroup,
        rankIndex: Int,
    ) {
        incrementCounter("connectionsClicked")
        val connId = sourcePassage?.let { reference.resolvedConnectionId(it.id) } ?: reference.connectionId
        appendEvent(
            "connection_clicked",
            JSONObject()
                .put("interactionId", interactionId)
                .put("connectionId", connId)
                .put("sourcePassageRef", TelemetryRedactor.passageRef(sourcePassage?.id))
                .put("groupTab", group.name)
                .put("rank", if (rankIndex >= 0) rankIndex + 1 else null)
                .put("targetDocumentRef", TelemetryRedactor.documentRef(reference.location.documentId))
                .put("targetPageNumber", reference.location.pageNumber)
                .put("relationshipType", reference.relationshipType)
                .put("channel", reference.discoveryChannel)
                .put("score", reference.score),
        )
    }

    fun recordConnectedPassageOpened(
        interactionId: String?,
        sourcePassage: SourcePassage?,
        reference: ContextualReference?,
        openedPassage: SourcePassage,
        viewer: String,
    ) {
        incrementCounter("connectedPassagesOpened")
        val connId =
            if (sourcePassage != null && reference != null) {
                reference.resolvedConnectionId(sourcePassage.id)
            } else {
                reference?.connectionId
            }
        appendEvent(
            "connected_passage_opened",
            JSONObject()
                .put("interactionId", interactionId)
                .put("viewer", viewer)
                .put("connectionId", connId)
                .put("sourcePassageRef", TelemetryRedactor.passageRef(sourcePassage?.id))
                .put("sourceDocumentRef", TelemetryRedactor.documentRef(sourcePassage?.documentId))
                .put("sourcePageNumber", sourcePassage?.pageNumber)
                .put("relationshipType", reference?.relationshipType)
                .put("score", reference?.score)
                .put("openedPassageRef", TelemetryRedactor.passageRef(openedPassage.id))
                .put("openedDocumentRef", TelemetryRedactor.documentRef(openedPassage.documentId))
                .put("openedPageNumber", openedPassage.pageNumber),
        )
    }

    fun recordBottomReaderClosed(
        openedPassage: SourcePassage?,
        dwellMillis: Long,
    ) {
        appendEvent(
            "connected_passage_closed",
            JSONObject()
                .put("openedPassageRef", TelemetryRedactor.passageRef(openedPassage?.id))
                .put("openedDocumentRef", TelemetryRedactor.documentRef(openedPassage?.documentId))
                .put("openedPageNumber", openedPassage?.pageNumber)
                .put("dwellMillis", dwellMillis)
                .put("dwellSeconds", "%.1f".format(dwellMillis / 1000.0).toDouble()),
        )
    }

    fun recordConnectionFeedback(
        interactionId: String?,
        sourcePassage: SourcePassage,
        targetReference: ContextualReference,
        feedback: ConnectionFeedback?,
    ) {
        when (feedback) {
            ConnectionFeedback.HELPFUL -> incrementCounter("thumbsUpCount")
            ConnectionFeedback.UNHELPFUL -> incrementCounter("thumbsDownCount")
            null -> Unit
        }
        val connId = targetReference.resolvedConnectionId(sourcePassage.id)
        appendEvent(
            "connection_feedback",
            JSONObject()
                .put("interactionId", interactionId)
                .put("connectionId", connId)
                .put("vote", feedback?.name ?: "CLEARED")
                .put("feedbackReason", targetReference.feedbackReason)
                .put("sourcePassageRef", TelemetryRedactor.passageRef(sourcePassage.id))
                .put("sourceDocumentRef", TelemetryRedactor.documentRef(sourcePassage.documentId))
                .put("sourcePageNumber", sourcePassage.pageNumber)
                .put("targetDocumentRef", TelemetryRedactor.documentRef(targetReference.location.documentId))
                .put("targetPageNumber", targetReference.location.pageNumber)
                .put("relationshipType", targetReference.relationshipType)
                .put("channel", targetReference.discoveryChannel)
                .put("score", targetReference.score),
        )
    }

    fun recordWordLookup(
        document: LibraryDocument,
        term: String,
        citationsCount: Int,
    ) {
        appendEvent(
            "word_lookup",
            JSONObject()
                .put("documentRef", TelemetryRedactor.documentRef(document.id))
                .put("pageIndex", document.pageIndex)
                .put("termRef", TelemetryRedactor.dictionaryTermRef(term))
                .put("termCategory", TelemetryRedactor.normalizeTermCategory(term))
                .put("crossBookMatches", citationsCount),
        )
    }

    fun recordAssistantQuery(
        query: String,
        method: String,
        sourcesCount: Int,
        answerPreview: String,
    ) {
        appendEvent(
            "assistant_query",
            JSONObject()
                .put("queryLength", query.length)
                .put("method", method)
                .put("sourcesCount", sourcesCount)
                .put("answerLength", answerPreview.length),
        )
    }

    fun recordAppError(
        area: String,
        message: String,
    ) {
        appendEvent(
            "app_error",
            JSONObject()
                .put("area", area)
                .put("message", TelemetryRedactor.redactString(message).take(240)),
        )
    }

    fun refreshSummaryAsync() {
        val ctx = appContext ?: return
        io.execute { updateSummarySnapshot(ctx) }
    }

    fun exportAuditBundleJson(context: Context): String {
        val future: Future<String> =
            io.submit<String> {
                val ctx = context.applicationContext
                val logFile = logFile(ctx)
                val rawEvents = JSONArray()
                val casesMap = linkedMapOf<String, JSONObject>()

                if (logFile.isFile) {
                    logFile.bufferedReader().useLines { lines ->
                        lines.forEach { raw ->
                            val trimmed = raw.trim()
                            if (trimmed.isEmpty()) return@forEach
                            val event = runCatching { JSONObject(trimmed) }.getOrNull() ?: return@forEach
                            rawEvents.put(event)
                            val type = event.optString("type")
                            val iid = event.optString("interactionId")
                            if (iid.isNotBlank()) {
                                val caseObj =
                                    casesMap.getOrPut(iid) {
                                        JSONObject()
                                            .put("interactionId", iid)
                                            .put("shownConnections", JSONArray())
                                            .put("clickedConnections", JSONArray())
                                            .put("openedTargets", JSONArray())
                                            .put("feedbackGiven", JSONArray())
                                    }
                                when (type) {
                                    "passage_double_tapped" -> {
                                        caseObj
                                            .put("timestamp", event.optString("timestamp"))
                                            .put("domainProfile", event.opt("domainProfile"))
                                            .put("otherBooksOnly", event.optBoolean("otherBooksOnly"))
                                            .put(
                                                "sourcePassage",
                                                JSONObject()
                                                    .put("passageRef", event.optString("sourcePassageRef"))
                                                    .put("documentRef", event.optString("sourceDocumentRef"))
                                                    .put("pageNumber", event.opt("pageNumber")),
                                            )
                                    }
                                    "connections_shown" -> {
                                        caseObj
                                            .put("retrievalMillis", event.optLong("retrievalMillis"))
                                            .put("sourceConceptCount", event.optInt("sourceConceptCount"))
                                            .put("shownConnections", event.optJSONArray("candidates") ?: JSONArray())
                                    }
                                    "connection_clicked" -> {
                                        caseObj.getJSONArray("clickedConnections").put(
                                            JSONObject()
                                                .put("rank", event.opt("rank"))
                                                .put("groupTab", event.optString("groupTab"))
                                                .put("connectionId", event.optString("connectionId"))
                                                .put("targetDocumentRef", event.optString("targetDocumentRef"))
                                                .put("targetPageNumber", event.opt("targetPageNumber"))
                                                .put("relationshipType", event.opt("relationshipType"))
                                                .put("score", event.optDouble("score")),
                                        )
                                    }
                                    "connected_passage_opened" -> {
                                        caseObj.getJSONArray("openedTargets").put(
                                            JSONObject()
                                                .put("viewer", event.optString("viewer"))
                                                .put("connectionId", event.optString("connectionId"))
                                                .put("openedPassageRef", event.optString("openedPassageRef"))
                                                .put("openedDocumentRef", event.optString("openedDocumentRef"))
                                                .put("openedPageNumber", event.opt("openedPageNumber"))
                                                .put("relationshipType", event.opt("relationshipType"))
                                                .put("score", event.opt("score")),
                                        )
                                    }
                                    "connection_feedback" -> {
                                        caseObj.getJSONArray("feedbackGiven").put(
                                            JSONObject()
                                                .put("vote", event.optString("vote"))
                                                .put("feedbackReason", event.opt("feedbackReason"))
                                                .put("connectionId", event.optString("connectionId"))
                                                .put("targetDocumentRef", event.optString("targetDocumentRef"))
                                                .put("targetPageNumber", event.opt("targetPageNumber"))
                                                .put("relationshipType", event.opt("relationshipType"))
                                                .put("channel", event.optString("channel"))
                                                .put("score", event.optDouble("score")),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                val summary = currentSummary(ctx)
                val thumbsTotal = summary.thumbsUpCount + summary.thumbsDownCount
                val helpfulRate = if (thumbsTotal > 0) summary.thumbsUpCount.toDouble() / thumbsTotal else JSONObject.NULL

                val auditCases = JSONArray()
                casesMap.values.forEach { auditCases.put(it) }

                JSONObject()
                    .put("schema", "entangle-debug-audit-v1")
                    .put("exportedAt", Instant.now().toString())
                    .put("appVersion", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    .put("device", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
                    .put(
                        "summary",
                        JSONObject()
                            .put("totalActiveMinutes", summary.totalActiveMinutes)
                            .put("sessionsCount", summary.sessionsCount)
                            .put("documentsOpened", summary.documentsOpened)
                            .put("pageTurns", summary.pageTurns)
                            .put("passagesDoubleTapped", summary.passagesDoubleTapped)
                            .put("totalConnectionsShown", summary.totalConnectionsShown)
                            .put("connectionsClicked", summary.connectionsClicked)
                            .put("connectedPassagesOpened", summary.connectedPassagesOpened)
                            .put("thumbsUpCount", summary.thumbsUpCount)
                            .put("thumbsDownCount", summary.thumbsDownCount)
                            .put("helpfulRate", helpfulRate)
                            .put("totalEvents", rawEvents.length()),
                    ).put("auditCases", auditCases)
                    .put("rawEvents", rawEvents)
                    .toString(2)
            }
        return future.get()
    }

    fun shareAuditBundle(context: Context) {
        val json = exportAuditBundleJson(context)
        val exportDir = File(context.cacheDir, "diagnostics_export").apply { mkdirs() }
        val file = File(exportDir, "entangle-audit-${BuildConfig.VERSION_NAME}-${System.currentTimeMillis()}.json")
        file.writeText(json, Charsets.UTF_8)
        val uri =
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.diagnostics.provider",
                file,
            )
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Entangle Audit & Diagnostics Report")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        context.startActivity(Intent.createChooser(shareIntent, "Export Entangle Audit Logs"))
    }

    fun clearLogs(context: Context) {
        val ctx = context.applicationContext
        EntangleTelemetry.clearLocalData()
        io.execute {
            logFile(ctx).delete()
            ctx
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
            if (sessionStartElapsedMs > 0L) {
                sessionStartElapsedMs = SystemClock.elapsedRealtime()
            }
            updateSummarySnapshot(ctx)
        }
    }

    @Composable
    fun SettingsDiagnosticsSection(onOpenSheet: () -> Unit) {
        DebugDiagnosticsSettingsSectionUi(onOpenSheet)
    }

    private fun incrementCounter(
        key: String,
        delta: Int = 1,
    ) {
        val ctx = appContext ?: return
        io.execute {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putInt(key, prefs.getInt(key, 0) + delta).apply()
        }
    }

    private fun appendEvent(
        type: String,
        payload: JSONObject,
    ) {
        if (EntangleTelemetry.isInitialized() && !EntangleTelemetry.isTelemetryEnabled()) return
        val ctx = appContext ?: return
        val record =
            payload
                .put("schema_version", dev.entangle.app.telemetry.TelemetrySchema.SCHEMA_VERSION)
                .put("timestamp", Instant.now().toString())
                .put("type", type)
                .toString()
        io.execute {
            val file = logFile(ctx)
            file.parentFile?.mkdirs()
            if (file.isFile && file.length() > MAX_LOG_BYTES) {
                val backup = File(file.parentFile, "audit_events_prev.jsonl")
                backup.delete()
                file.renameTo(backup)
            }
            file.appendText(record + "\n", Charsets.UTF_8)
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putInt("totalEvents", prefs.getInt("totalEvents", 0) + 1).apply()
            updateSummarySnapshot(ctx)
        }
    }

    private fun currentSummary(ctx: Context): DiagnosticsSummary {
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val storedMs = prefs.getLong("totalForegroundMs", 0L)
        val liveMs =
            if (sessionStartElapsedMs > 0L) {
                (SystemClock.elapsedRealtime() - sessionStartElapsedMs).coerceAtLeast(0L)
            } else {
                0L
            }
        val activeMinutes = (storedMs + liveMs) / 60_000.0
        val file = logFile(ctx)
        val recent =
            if (file.isFile) {
                runCatching {
                    val all = file.readLines()
                    all.takeLast(12).reversed().mapNotNull { line ->
                        runCatching {
                            val obj = JSONObject(line)
                            val ts = obj.optString("timestamp").substringAfter('T').substringBefore('.')
                            val t = obj.optString("type")
                            val detail =
                                obj.optString("sourceDocumentRef").ifBlank {
                                    obj.optString("documentRef").ifBlank {
                                        obj.optString("targetDocumentRef").ifBlank {
                                            obj.optString("termRef").ifBlank {
                                                obj.optString("area")
                                            }
                                        }
                                    }
                                }
                            if (detail.isNotBlank()) "[$ts] $t · $detail" else "[$ts] $t"
                        }.getOrNull()
                    }
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }

        return DiagnosticsSummary(
            totalActiveMinutes = activeMinutes,
            sessionsCount = prefs.getInt("sessions", 0),
            documentsOpened = prefs.getInt("documentsOpened", 0),
            pageTurns = prefs.getInt("pageTurns", 0),
            passagesDoubleTapped = prefs.getInt("passagesDoubleTapped", 0),
            totalConnectionsShown = prefs.getInt("totalConnectionsShown", 0),
            connectionsClicked = prefs.getInt("connectionsClicked", 0),
            connectedPassagesOpened = prefs.getInt("connectedPassagesOpened", 0),
            thumbsUpCount = prefs.getInt("thumbsUpCount", 0),
            thumbsDownCount = prefs.getInt("thumbsDownCount", 0),
            totalEvents = prefs.getInt("totalEvents", 0),
            logBytes = if (file.isFile) file.length() else 0L,
            recentLines = recent,
        )
    }

    private fun updateSummarySnapshot(ctx: Context) {
        mutableSummary.value = currentSummary(ctx)
    }

    private fun logFile(ctx: Context): File = File(ctx.filesDir, "diagnostics/audit_events.jsonl")
}
