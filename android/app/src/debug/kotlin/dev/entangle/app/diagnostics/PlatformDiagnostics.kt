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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID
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
        val prevTitle = lastDocumentTitle
        val prevDwellMs = if (lastDocumentEnterMs > 0L) now - lastDocumentEnterMs else 0L
        lastDocumentEnterMs = now
        lastDocumentTitle = document.title
        incrementCounter("documentsOpened")
        appendEvent(
            "document_opened",
            JSONObject()
                .put("documentId", document.id)
                .put("documentTitle", document.title)
                .put("mediaType", document.mediaType)
                .put("pageIndex", document.pageIndex)
                .put("indexedPassages", document.indexedPassages)
                .put("previousDocumentTitle", prevTitle)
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
                .put("documentId", document.id)
                .put("documentTitle", document.title)
                .put("fromPageIndex", document.pageIndex)
                .put("toPageIndex", newPageIndex),
        )
    }

    fun recordPassageDoubleTapped(
        passage: SourcePassage,
        domainProfile: String?,
        otherBooksOnly: Boolean,
    ): String {
        val interactionId = "tap-${UUID.randomUUID().toString().take(12)}"
        incrementCounter("passagesDoubleTapped")
        appendEvent(
            "passage_double_tapped",
            JSONObject()
                .put("interactionId", interactionId)
                .put("sourcePassageId", passage.id)
                .put("sourceDocumentId", passage.documentId)
                .put("sourceDocumentTitle", passage.documentTitle)
                .put("pageNumber", passage.pageNumber)
                .put("ordinal", passage.ordinal)
                .put("section", passage.section)
                .put("domainProfile", domainProfile)
                .put("otherBooksOnly", otherBooksOnly)
                .put("sourceExcerpt", passage.text.trim().take(1200)),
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
            val obj =
                JSONObject()
                    .put("rank", idx + 1)
                    .put("referenceId", ref.id)
                    .put("targetDocumentId", ref.location.documentId)
                    .put("targetDocumentTitle", ref.documentTitle)
                    .put("targetPageNumber", ref.location.pageNumber)
                    .put("targetOrdinal", ref.location.passageOrdinal)
                    .put("targetSection", ref.location.section)
                    .put("channel", ref.discoveryChannel)
                    .put("relationshipType", ref.relationshipType)
                    .put("verificationStatus", ref.verificationStatus)
                    .put("epistemicStatus", ref.epistemicStatus)
                    .put("score", ref.score)
                    .put("feedback", ref.feedback?.name)
                    .put("explanation", ref.explanation)
                    .put("excerpt", ref.excerpt.trim().take(800))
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
        val conceptsJson = JSONArray()
        grouped?.sourceConcepts?.forEach { c ->
            conceptsJson.put(JSONObject().put("id", c.id).put("label", c.label))
        }
        appendEvent(
            "connections_shown",
            JSONObject()
                .put("interactionId", interactionId)
                .put("sourcePassageId", passage.id)
                .put("sourceDocumentTitle", passage.documentTitle)
                .put("sourcePageNumber", passage.pageNumber)
                .put("retrievalMillis", retrievalMillis)
                .put("shownCount", references.size)
                .put("sourceConcepts", conceptsJson)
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
        appendEvent(
            "connection_clicked",
            JSONObject()
                .put("interactionId", interactionId)
                .put("sourcePassageId", sourcePassage?.id)
                .put("groupTab", group.name)
                .put("rank", if (rankIndex >= 0) rankIndex + 1 else null)
                .put("selectedReferenceId", reference.id)
                .put("targetDocumentId", reference.location.documentId)
                .put("targetDocumentTitle", reference.documentTitle)
                .put("targetPageNumber", reference.location.pageNumber)
                .put("relationshipType", reference.relationshipType)
                .put("channel", reference.discoveryChannel)
                .put("score", reference.score)
                .put("excerpt", reference.excerpt.trim().take(600)),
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
        appendEvent(
            "connected_passage_opened",
            JSONObject()
                .put("interactionId", interactionId)
                .put("viewer", viewer)
                .put("sourcePassageId", sourcePassage?.id)
                .put("sourceDocumentTitle", sourcePassage?.documentTitle)
                .put("sourcePageNumber", sourcePassage?.pageNumber)
                .put("referenceId", reference?.id)
                .put("relationshipType", reference?.relationshipType)
                .put("score", reference?.score)
                .put("openedPassageId", openedPassage.id)
                .put("openedDocumentId", openedPassage.documentId)
                .put("openedDocumentTitle", openedPassage.documentTitle)
                .put("openedPageNumber", openedPassage.pageNumber)
                .put("openedSection", openedPassage.section)
                .put("openedExcerpt", openedPassage.text.trim().take(800)),
        )
    }

    fun recordBottomReaderClosed(
        openedPassage: SourcePassage?,
        dwellMillis: Long,
    ) {
        appendEvent(
            "connected_passage_closed",
            JSONObject()
                .put("openedPassageId", openedPassage?.id)
                .put("openedDocumentTitle", openedPassage?.documentTitle)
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
        appendEvent(
            "connection_feedback",
            JSONObject()
                .put("interactionId", interactionId)
                .put("vote", feedback?.name ?: "CLEARED")
                .put("sourcePassageId", sourcePassage.id)
                .put("sourceDocumentTitle", sourcePassage.documentTitle)
                .put("sourcePageNumber", sourcePassage.pageNumber)
                .put("sourceExcerpt", sourcePassage.text.trim().take(800))
                .put("targetReferenceId", targetReference.id)
                .put("targetDocumentTitle", targetReference.documentTitle)
                .put("targetPageNumber", targetReference.location.pageNumber)
                .put("relationshipType", targetReference.relationshipType)
                .put("channel", targetReference.discoveryChannel)
                .put("score", targetReference.score)
                .put("explanation", targetReference.explanation)
                .put("targetExcerpt", targetReference.excerpt.trim().take(800)),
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
                .put("documentId", document.id)
                .put("documentTitle", document.title)
                .put("pageIndex", document.pageIndex)
                .put("term", term)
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
                .put("query", query.take(400))
                .put("method", method)
                .put("sourcesCount", sourcesCount)
                .put("answerPreview", answerPreview.take(400)),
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
                .put("message", message.take(600)),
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
                                                    .put("passageId", event.optString("sourcePassageId"))
                                                    .put("documentTitle", event.optString("sourceDocumentTitle"))
                                                    .put("pageNumber", event.opt("pageNumber"))
                                                    .put("section", event.opt("section"))
                                                    .put("excerpt", event.optString("sourceExcerpt")),
                                            )
                                    }
                                    "connections_shown" -> {
                                        caseObj
                                            .put("retrievalMillis", event.optLong("retrievalMillis"))
                                            .put("sourceConcepts", event.optJSONArray("sourceConcepts"))
                                            .put("shownConnections", event.optJSONArray("candidates") ?: JSONArray())
                                    }
                                    "connection_clicked" -> {
                                        caseObj.getJSONArray("clickedConnections").put(
                                            JSONObject()
                                                .put("rank", event.opt("rank"))
                                                .put("groupTab", event.optString("groupTab"))
                                                .put("referenceId", event.optString("selectedReferenceId"))
                                                .put("targetDocumentTitle", event.optString("targetDocumentTitle"))
                                                .put("targetPageNumber", event.opt("targetPageNumber"))
                                                .put("relationshipType", event.opt("relationshipType"))
                                                .put("score", event.optDouble("score")),
                                        )
                                    }
                                    "connected_passage_opened" -> {
                                        caseObj.getJSONArray("openedTargets").put(
                                            JSONObject()
                                                .put("viewer", event.optString("viewer"))
                                                .put("openedPassageId", event.optString("openedPassageId"))
                                                .put("openedDocumentTitle", event.optString("openedDocumentTitle"))
                                                .put("openedPageNumber", event.opt("openedPageNumber"))
                                                .put("relationshipType", event.opt("relationshipType"))
                                                .put("score", event.opt("score"))
                                                .put("excerpt", event.optString("openedExcerpt")),
                                        )
                                    }
                                    "connection_feedback" -> {
                                        caseObj.getJSONArray("feedbackGiven").put(
                                            JSONObject()
                                                .put("vote", event.optString("vote"))
                                                .put("targetReferenceId", event.optString("targetReferenceId"))
                                                .put("targetDocumentTitle", event.optString("targetDocumentTitle"))
                                                .put("targetPageNumber", event.opt("targetPageNumber"))
                                                .put("relationshipType", event.opt("relationshipType"))
                                                .put("channel", event.optString("channel"))
                                                .put("score", event.optDouble("score"))
                                                .put("explanation", event.optString("explanation"))
                                                .put("targetExcerpt", event.optString("targetExcerpt")),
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
        val ctx = appContext ?: return
        val record =
            payload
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
                                obj.optString("sourceDocumentTitle").ifBlank {
                                    obj.optString("documentTitle").ifBlank {
                                        obj.optString("targetDocumentTitle").ifBlank {
                                            obj.optString("term").ifBlank {
                                                obj.optString("query")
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
