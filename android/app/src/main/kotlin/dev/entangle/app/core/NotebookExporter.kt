package dev.entangle.app.core

import dev.entangle.app.domain.LibraryAnnotation
import dev.entangle.app.domain.ResearchTrail
import dev.entangle.app.ui.EntangleFormatting

internal object NotebookExporter {
    fun toMarkdown(
        annotations: List<LibraryAnnotation>,
        trails: List<ResearchTrail> = emptyList(),
        bookFilterId: String? = null,
    ): String {
        val filtered =
            if (bookFilterId == null) {
                annotations
            } else {
                annotations.filter { it.annotation.documentId == bookFilterId }
            }
        return buildString {
            appendLine("# Entangle Notebook")
            appendLine()
            if (filtered.isEmpty() && (bookFilterId != null || trails.isEmpty())) {
                appendLine("_No saved highlights, notes, or bookmarks._")
                return@buildString
            }
            val byBook = filtered.groupBy { it.annotation.documentId }
            byBook.values.forEach { items ->
                val first = items.first()
                val title = escapeMarkdown(EntangleFormatting.readableBookTitle(first.documentTitle))
                val authorSuffix =
                    first.author
                        ?.takeIf { it.isNotBlank() }
                        ?.let { " — ${escapeMarkdown(it.trim())}" }
                        .orEmpty()
                appendLine("## $title$authorSuffix")
                appendLine()
                items.sortedBy { it.annotation.pageIndex }.forEach { entry ->
                    val a = entry.annotation
                    val pageLabel =
                        if (entry.mediaType == "application/pdf" || entry.mediaType.isBlank()) {
                            "Page ${a.pageIndex + 1}"
                        } else {
                            "Position ${a.pageIndex + 1}"
                        }
                    when (a.kind) {
                        "bookmark" -> appendLine("- **Bookmark** ($pageLabel)")
                        else -> {
                            if (a.quote.isNotBlank()) {
                                val quoted = escapeMarkdown(a.quote.trim()).replace("\n", "\n> ")
                                appendLine("> $quoted")
                                appendLine()
                            }
                            val notePart =
                                a.note
                                    .trim()
                                    .takeIf { it.isNotBlank() }
                                    ?.let { " — ${escapeMarkdown(it)}" }
                                    .orEmpty()
                            appendLine("- **${a.kind.replaceFirstChar { it.uppercase() }}** ($pageLabel)$notePart")
                        }
                    }
                    appendLine()
                }
            }
            if (bookFilterId == null && trails.isNotEmpty()) {
                appendLine("## Saved Idea Trails")
                appendLine()
                trails.forEach { trail ->
                    appendLine("### ${escapeMarkdown(trail.title)}")
                    trail.steps.forEach { step ->
                        val subtitle =
                            step.subtitle
                                .trim()
                                .takeIf { it.isNotBlank() }
                                ?.let { " — ${escapeMarkdown(it)}" }
                                .orEmpty()
                        appendLine("${step.stepOrder + 1}. ${escapeMarkdown(step.title)}$subtitle")
                        step.note.trim().takeIf { it.isNotBlank() }?.let { note ->
                            appendLine("   > ${escapeMarkdown(note)}")
                        }
                    }
                    appendLine()
                }
            }
        }.trimEnd() + "\n"
    }

    private fun escapeMarkdown(value: String): String =
        buildString(value.length) {
            var previous = '\u0000'
            value.forEach { char ->
                if (char in "\\`*_{}[]<>#|-+" || (char == '.' && previous.isDigit())) {
                    append('\\')
                }
                append(char)
                previous = char
            }
        }
}
