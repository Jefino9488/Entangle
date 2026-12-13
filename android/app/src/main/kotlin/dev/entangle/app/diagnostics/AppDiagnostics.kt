package dev.entangle.app.diagnostics

import android.content.Context
import androidx.compose.runtime.Composable
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ConnectionGroup
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.GroupedReferences
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage
import dev.entangle.app.telemetry.EntangleTelemetry
import dev.entangle.app.telemetry.TelemetryRedactor

internal object AppDiagnostics {
    fun init(context: Context) {
        PlatformDiagnostics.init(context)
        runCatching { EntangleTelemetry.initialize(context) }
    }

    fun onAppResume(context: Context) {
        PlatformDiagnostics.onAppResume(context)
        runCatching { EntangleTelemetry.onAppForegrounded() }
    }

    fun onAppPause(context: Context) {
        PlatformDiagnostics.onAppPause(context)
        runCatching { EntangleTelemetry.onAppBackgrounded() }
    }

    fun recordDocumentOpened(document: LibraryDocument) = PlatformDiagnostics.recordDocumentOpened(document)

    fun recordPageChanged(
        document: LibraryDocument,
        newPageIndex: Int,
    ) = PlatformDiagnostics.recordPageChanged(document, newPageIndex)

    fun recordPassageDoubleTapped(
        passage: SourcePassage,
        domainProfile: String?,
        otherBooksOnly: Boolean,
    ): String? = PlatformDiagnostics.recordPassageDoubleTapped(passage, domainProfile, otherBooksOnly)

    fun recordConnectionsShown(
        interactionId: String?,
        passage: SourcePassage,
        references: List<ContextualReference>,
        grouped: GroupedReferences?,
        retrievalMillis: Long,
    ) = PlatformDiagnostics.recordConnectionsShown(interactionId, passage, references, grouped, retrievalMillis)

    fun recordConnectionSelected(
        interactionId: String?,
        sourcePassage: SourcePassage?,
        reference: ContextualReference,
        group: ConnectionGroup,
        rankIndex: Int,
    ) = PlatformDiagnostics.recordConnectionSelected(interactionId, sourcePassage, reference, group, rankIndex)

    fun recordConnectedPassageOpened(
        interactionId: String?,
        sourcePassage: SourcePassage?,
        reference: ContextualReference?,
        openedPassage: SourcePassage,
        viewer: String,
    ) = PlatformDiagnostics.recordConnectedPassageOpened(
        interactionId,
        sourcePassage,
        reference,
        openedPassage,
        viewer,
    )

    fun recordBottomReaderClosed(
        openedPassage: SourcePassage?,
        dwellMillis: Long,
    ) = PlatformDiagnostics.recordBottomReaderClosed(openedPassage, dwellMillis)

    fun recordConnectionFeedback(
        interactionId: String?,
        sourcePassage: SourcePassage,
        targetReference: ContextualReference,
        feedback: ConnectionFeedback?,
    ) = PlatformDiagnostics.recordConnectionFeedback(interactionId, sourcePassage, targetReference, feedback)

    fun recordWordLookup(
        document: LibraryDocument,
        term: String,
        citationsCount: Int,
    ) = PlatformDiagnostics.recordWordLookup(document, term, citationsCount)

    fun recordAssistantQuery(
        query: String,
        method: String,
        sourcesCount: Int,
        answerPreview: String,
    ) = PlatformDiagnostics.recordAssistantQuery(query, method, sourcesCount, answerPreview)

    fun recordAppError(
        area: String,
        message: String,
    ) {
        PlatformDiagnostics.recordAppError(area, message)
        runCatching {
            EntangleTelemetry.clientOrNull()?.logDiagnostic(
                severity = "error",
                category = area,
                message = TelemetryRedactor.redactString(message),
                attributes = mapOf("area" to area),
            )
        }
    }
}

@Composable
internal fun DebugDiagnosticsSettingsSection(onOpenSheet: () -> Unit = {}) = PlatformDiagnostics.SettingsDiagnosticsSection(onOpenSheet)
