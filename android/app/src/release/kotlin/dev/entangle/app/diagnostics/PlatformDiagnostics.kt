package dev.entangle.app.diagnostics

import android.content.Context
import androidx.compose.runtime.Composable
import dev.entangle.app.domain.ConnectionFeedback
import dev.entangle.app.domain.ConnectionGroup
import dev.entangle.app.domain.ContextualReference
import dev.entangle.app.domain.GroupedReferences
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage

@Suppress("UNUSED_PARAMETER")
internal object PlatformDiagnostics {
    fun init(context: Context) = Unit

    fun onAppResume(context: Context) = Unit

    fun onAppPause(context: Context) = Unit

    fun recordDocumentOpened(document: LibraryDocument) = Unit

    fun recordPageChanged(
        document: LibraryDocument,
        newPageIndex: Int,
    ) = Unit

    fun recordPassageDoubleTapped(
        passage: SourcePassage,
        domainProfile: String?,
        otherBooksOnly: Boolean,
    ): String? = null

    fun recordConnectionsShown(
        interactionId: String?,
        passage: SourcePassage,
        references: List<ContextualReference>,
        grouped: GroupedReferences?,
        retrievalMillis: Long,
    ) = Unit

    fun recordConnectionSelected(
        interactionId: String?,
        sourcePassage: SourcePassage?,
        reference: ContextualReference,
        group: ConnectionGroup,
        rankIndex: Int,
    ) = Unit

    fun recordConnectedPassageOpened(
        interactionId: String?,
        sourcePassage: SourcePassage?,
        reference: ContextualReference?,
        openedPassage: SourcePassage,
        viewer: String,
    ) = Unit

    fun recordBottomReaderClosed(
        openedPassage: SourcePassage?,
        dwellMillis: Long,
    ) = Unit

    fun recordConnectionFeedback(
        interactionId: String?,
        sourcePassage: SourcePassage,
        targetReference: ContextualReference,
        feedback: ConnectionFeedback?,
    ) = Unit

    fun recordWordLookup(
        document: LibraryDocument,
        term: String,
        citationsCount: Int,
    ) = Unit

    fun recordAssistantQuery(
        query: String,
        method: String,
        sourcesCount: Int,
        answerPreview: String,
    ) = Unit

    fun recordAppError(
        area: String,
        message: String,
    ) = Unit

    @Composable
    fun SettingsDiagnosticsSection(onOpenSheet: () -> Unit) = Unit
}
