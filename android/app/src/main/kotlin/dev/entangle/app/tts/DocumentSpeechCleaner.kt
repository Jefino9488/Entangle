package dev.entangle.app.tts

internal data class TextRewriteEdit(
    val start: Int,
    val end: Int,
    val replacement: String,
)

/**
 * Stage 1 deterministic document and prosody cleanup that operates strictly on
 * extraction artifacts (ligatures, soft line wraps, markdown/reference tags)
 * and punctuation pauses while preserving UTF-16 character alignment.
 */
internal class DocumentSpeechCleaner {
    fun clean(rawText: String): AlignedSpeechText {
        if (rawText.isEmpty()) return AlignedEditBuilder(rawText).build()
        val edits = mutableListOf<TextRewriteEdit>()

        fun addEdit(
            start: Int,
            end: Int,
            replacement: String,
        ) {
            if (start >= end) return
            if (edits.any { start < it.end && end > it.start }) return
            edits += TextRewriteEdit(start, end, replacement)
        }

        // 1. Ligatures & non-breaking space cleanup (preserve subscripts/superscripts for verbalize).
        LIGATURE_REGEX.findAll(rawText).forEach { m ->
            val repl =
                when (m.value) {
                    "\uFB00" -> "ff"
                    "\uFB01" -> "fi"
                    "\uFB02" -> "fl"
                    "\uFB03" -> "ffi"
                    "\uFB04" -> "ffl"
                    "\u00A0" -> " "
                    else -> m.value
                }
            if (repl != m.value) addEdit(m.range.first, m.range.last + 1, repl)
        }

        // 2. Join soft PDF line-wrap breaks inside paragraphs without breaking paragraph or list markers.
        SOFT_LINE_WRAP_REGEX.findAll(rawText).forEach { m ->
            addEdit(m.range.first, m.range.last + 1, " ")
        }

        // 3. Strip inline citation brackets and markdown emphasis/heading markers cleanly.
        MARKDOWN_OR_REF_REGEX.findAll(rawText).forEach { m ->
            addEdit(m.range.first, m.range.last + 1, "")
        }

        // 4. Sanitize quotation marks, stacked punctuation (?!), ellipses, and filler pauses
        // so MediaPipe Kokoro/Phonon never stutter on curly quotes ("1998,") or "?!".
        QUOTE_OR_PUNCT_REGEX.findAll(rawText).forEach { m ->
            val v = m.value
            val start = m.range.first
            val end = m.range.last + 1
            when {
                v == "\u2019" || v == "\u2018" || v == "\u02BC" || v == "'" -> {
                    val prev = rawText.getOrNull(start - 1)
                    val next = rawText.getOrNull(end)
                    val isApostrophe =
                        (prev?.isLetterOrDigit() == true && next?.isLetterOrDigit() == true) ||
                            (prev?.lowercaseChar() == 's' && next?.isLetterOrDigit() != true) ||
                            (prev?.isLetterOrDigit() != true && next?.isDigit() == true)
                    if (isApostrophe) {
                        if (v != "'") addEdit(start, end, "'")
                    } else {
                        addEdit(start, end, "")
                    }
                }
                v == "\"" || v == "\u201C" || v == "\u201D" || v == "\u00AB" || v == "\u00BB" -> {
                    addEdit(start, end, "")
                }
                v.length >= 2 && (v.all { it == '?' || it == '!' }) -> {
                    val replacement = if ('?' in v) "?" else "!"
                    addEdit(start, end, replacement)
                }
                v == "\u2026" || v == "..." -> {
                    val rest = rawText.substring(end).trimStart(' ', '\t', '"', '\u201D', '\'', '\u2019')
                    val endsSentence =
                        rest.isEmpty() ||
                            rest.startsWith('\n') ||
                            rest.startsWith('\r') ||
                            rest.firstOrNull()?.isUpperCase() == true
                    addEdit(start, end, if (endsSentence) "." else ", ")
                }
            }
        }

        // 5. Coalesce isolated 1-word hesitant filler beats ("Uh. Um." -> "Uh, um.") so neural TTS
        // does not stretch an isolated "Uh." chunk into a multi-second groan.
        HESITATION_FILLER_REGEX.findAll(rawText).forEach { m ->
            val dotStart = m.groups[1]?.range?.first ?: return@forEach
            val dotEnd = (m.groups[1]?.range?.last ?: return@forEach) + 1
            addEdit(dotStart, dotEnd, ",")
        }

        val builder = AlignedEditBuilder(rawText)
        for (edit in edits.sortedBy { it.start }) {
            builder.replace(edit.start, edit.end, edit.replacement)
        }
        return builder.build()
    }

    /**
     * Collects natural pause rewrites for standalone em/en-dashes and parenthetical clauses,
     * skipping any range already claimed by linguistic normalization spans.
     */
    fun collectProsodyPauseEdits(
        text: String,
        protectedRanges: List<IntRange>,
    ): List<TextRewriteEdit> {
        if (text.isEmpty()) return emptyList()
        val edits = mutableListOf<TextRewriteEdit>()

        fun overlapsProtectedOrSelf(
            start: Int,
            end: Int,
        ): Boolean =
            protectedRanges.any { !it.isEmpty() && start <= it.last && end > it.first } ||
                edits.any { start < it.end && end > it.start }

        // Em/en-dashes and "--" not consumed by numeric ranges -> soft clause pause.
        DASH_REGEX.findAll(text).forEach { m ->
            val dashStart = m.range.first
            val dashEnd = m.range.last + 1
            var start = dashStart
            while (start > 0 && text[start - 1] == ' ' && !overlapsProtectedOrSelf(start - 1, start)) {
                start--
            }
            var end = dashEnd
            while (end < text.length && text[end] == ' ' && !overlapsProtectedOrSelf(end, end + 1)) {
                end++
            }
            if (overlapsProtectedOrSelf(start, end)) return@forEach
            val next = text.getOrNull(end)
            val repl = if (next == null || next in charArrayOf('\n', '\r', '.', ',', ';', ':', '?', '!')) "" else ", "
            edits += TextRewriteEdit(start, end, repl)
        }

        // Parenthetical framing preserved without touching spans (such as phone numbers) containing parens.
        PARENS_REGEX.findAll(text).forEach { m ->
            val openParen = m.range.first
            val closeParen = m.range.last
            if (protectedRanges.any { r -> openParen in r || closeParen in r }) {
                return@forEach
            }
            var innerStart = openParen + 1
            while (innerStart < closeParen && text[innerStart].isWhitespace()) innerStart++
            var innerEnd = closeParen
            while (innerEnd > innerStart && text[innerEnd - 1].isWhitespace()) innerEnd--
            if (innerStart >= innerEnd) {
                if (!overlapsProtectedOrSelf(openParen, closeParen + 1)) {
                    edits += TextRewriteEdit(openParen, closeParen + 1, "")
                }
                return@forEach
            }
            var openStart = openParen
            if (openStart > 0 && text[openStart - 1] == ' ' && !overlapsProtectedOrSelf(openStart - 1, innerStart)) {
                openStart--
            }
            if (overlapsProtectedOrSelf(openStart, innerStart) || overlapsProtectedOrSelf(innerEnd, closeParen + 1)) {
                return@forEach
            }
            var prevIdx = openStart - 1
            while (prevIdx >= 0 && text[prevIdx] == ' ') prevIdx--
            val prevChar = text.getOrNull(prevIdx)
            val openRepl =
                if (prevChar == null || prevChar in charArrayOf('\n', '\r', ',', ';', ':', '\u2014', '\u2013', '(')) {
                    ""
                } else {
                    ", "
                }
            edits += TextRewriteEdit(openStart, innerStart, openRepl)

            val nextChar = text.getOrNull(closeParen + 1)
            val closeRepl =
                when {
                    nextChar == null || nextChar in charArrayOf('\n', '\r', '.', ',', ';', ':', '?', '!') -> ""
                    nextChar.isWhitespace() -> ","
                    else -> ", "
                }
            edits += TextRewriteEdit(innerEnd, closeParen + 1, closeRepl)
        }

        return edits
    }

    companion object {
        private val LIGATURE_REGEX = Regex("[\uFB00\uFB01\uFB02\uFB03\uFB04\u00A0]")
        private val SOFT_LINE_WRAP_REGEX = Regex("""(?<!\n)\r?\n(?!\s*(?:\n|\d+[\.\)]|[•\-*]\s))""")
        private val MARKDOWN_OR_REF_REGEX = Regex("""\[\d{1,3}\]|\*\*|__|~~|^#{1,6}\s+""", RegexOption.MULTILINE)
        private val QUOTE_OR_PUNCT_REGEX = Regex("""["\u201C\u201D\u00AB\u00BB'\u2018\u2019\u02BC]|[?!]{2,}|\.\.\.|\u2026""")
        private val HESITATION_FILLER_REGEX =
            Regex("""\b(?:Uh|Um|Er|Ah|Hmm)(\.)(?=\s+["\u201C\u2018']?[A-Za-z])""", RegexOption.IGNORE_CASE)
        private val DASH_REGEX = Regex("[\u2014\u2013]|--")
        private val PARENS_REGEX = Regex("""\(\s*([^()]{1,120})\s*\)""")
    }
}
