package dev.entangle.app.tts

import dev.entangle.app.domain.SourcePassage

internal enum class BlockKind {
    HEADING,
    LIST_ITEM,
    PARAGRAPH,
}

internal data class PlannedSpeechChunk(
    val passageId: String,
    val chunkIndex: Int,
    val blockKind: BlockKind,
    val spokenText: String,
    val mapper: TextAlignmentMapper,
    val rawStartChar: Int,
    val rawEndChar: Int,
    val leadSilenceMs: Long,
    val trailSilenceMs: Long,
    val effectiveRate: Float,
    val bridgeSplit: BridgeSplitAlignment? = null,
)

internal data class PlannedPassageBatch(
    val chunks: List<PlannedSpeechChunk>,
    val nextPassageConsumedRawEnd: Int = 0,
)

internal class ProsodyPlanner(
    private val normalizer: NaturalTextNormalizer = NaturalTextNormalizer(),
    private val pronunciationAdapter: EnginePronunciationAdapter = EnginePronunciationAdapter(),
) {
    fun planPassageWithBridge(
        passage: SourcePassage,
        nextPassage: SourcePassage?,
        previousPassageSection: String?,
        engineKind: SpeechEngineKind,
        profile: NarrationProfile,
        userSpeed: Float,
        startCharOffset: Int = 0,
        capabilities: SpeechEngineCapabilities = SpeechEngineCapabilities.forKind(engineKind),
    ): PlannedPassageBatch {
        val base =
            planPassage(
                passage = passage,
                previousPassageSection = previousPassageSection,
                engineKind = engineKind,
                profile = profile,
                userSpeed = userSpeed,
                startCharOffset = startCharOffset,
                capabilities = capabilities,
            )
        if (base.isEmpty() || nextPassage == null || nextPassage.id == passage.id) {
            return PlannedPassageBatch(base, 0)
        }
        if (nextPassage.section != passage.section) {
            return PlannedPassageBatch(base, 0)
        }
        if (passage.text.trimEnd(' ', '\t').endsWith('\n')) {
            return PlannedPassageBatch(base, 0)
        }
        val last = base.last()
        if (last.blockKind != BlockKind.PARAGRAPH || !endsWithoutTerminalOrClausePause(last.spokenText)) {
            return PlannedPassageBatch(base, 0)
        }
        if (nextPassage.text.isBlank()) {
            return PlannedPassageBatch(base, 0)
        }
        val nextPrepared = normalizer.normalizeWithAnalysis(nextPassage.text)
        val nextResolved = pronunciationAdapter.adapt(nextPrepared.aligned, capabilities, nextPrepared.posTokens)
        val nextMapper = TextAlignmentMapper(nextResolved)
        val nextSpoken = nextResolved.spokenText
        val nextBlocks = splitBlocks(nextSpoken)
        val firstBlockRange =
            nextBlocks.firstOrNull { nextSpoken.substring(it.first, it.last + 1).isNotBlank() }
                ?: return PlannedPassageBatch(base, 0)
        val firstBlockText = nextSpoken.substring(firstBlockRange.first, firstBlockRange.last + 1).trim()
        val firstBlockKind = classifyBlock(firstBlockText, sectionTransition = false, hasFollowingBlock = nextBlocks.size > 1)
        if (firstBlockKind != BlockKind.PARAGRAPH) {
            return PlannedPassageBatch(base, 0)
        }

        val bridgeCap = if (engineKind == SpeechEngineKind.KOKORO_82M) 220 else 240
        val remainingRoom = (bridgeCap - last.spokenText.length - 1).coerceAtLeast(0)
        if (remainingRoom < 12) {
            return PlannedPassageBatch(base, 0)
        }

        val sentences = splitSentenceBoundaries(nextSpoken, firstBlockRange.first, firstBlockRange.last + 1)
        val firstSentence = sentences.firstOrNull() ?: return PlannedPassageBatch(base, 0)
        val pullRange =
            if ((firstSentence.last - firstSentence.first + 1) <= remainingRoom) {
                firstSentence
            } else {
                splitLongSentenceAtClauses(nextSpoken, firstSentence.first, firstSentence.last + 1, remainingRoom)
                    .firstOrNull() ?: return PlannedPassageBatch(base, 0)
            }
        var leadWs = pullRange.first
        while (leadWs <= pullRange.last && nextSpoken[leadWs].isWhitespace()) leadWs++
        var trailWs = pullRange.last + 1
        while (trailWs > leadWs && nextSpoken[trailWs - 1].isWhitespace()) trailWs--
        if (trailWs <= leadWs || (trailWs < nextSpoken.length && !nextSpoken[trailWs].isWhitespace())) {
            return PlannedPassageBatch(base, 0)
        }
        val pulledText = nextSpoken.substring(leadWs, trailWs)
        val pulledOriginalSpan = nextMapper.mapSpokenRange(leadWs, trailWs)
        val consumedRawEnd = if (pulledOriginalSpan.isEmpty()) pulledOriginalSpan.first else pulledOriginalSpan.last + 1
        if (consumedRawEnd <= 0) {
            return PlannedPassageBatch(base, 0)
        }

        val blockRemainderBlank =
            nextSpoken.substring(trailWs, firstBlockRange.last + 1).isBlank()
        val (_, nextBlockTrailMs) = pauseEnvelope(BlockKind.PARAGRAPH, profile)
        val combinedTrailMs =
            if (blockRemainderBlank && !endsWithoutTerminalOrClausePause(pulledText)) {
                nextBlockTrailMs
            } else {
                0L
            }

        val updatedLast =
            last.copy(
                spokenText = "${last.spokenText} $pulledText",
                trailSilenceMs = combinedTrailMs,
                bridgeSplit =
                    BridgeSplitAlignment(
                        firstSpokenLength = last.spokenText.length,
                        nextPassageId = nextPassage.id,
                        nextMapper = nextMapper.withSpokenSliceBias(leadWs),
                    ),
            )
        val combinedChunks = base.dropLast(1) + updatedLast
        return PlannedPassageBatch(combinedChunks, consumedRawEnd)
    }

    fun planPassage(
        passage: SourcePassage,
        previousPassageSection: String?,
        engineKind: SpeechEngineKind,
        profile: NarrationProfile,
        userSpeed: Float,
        startCharOffset: Int = 0,
        capabilities: SpeechEngineCapabilities = SpeechEngineCapabilities.forKind(engineKind),
    ): List<PlannedSpeechChunk> {
        val raw = passage.text
        if (raw.isBlank()) return emptyList()

        val effectiveRate = (userSpeed * profile.rateMultiplier).coerceIn(0.65f, 2.2f)
        val prepared = normalizer.normalizeWithAnalysis(raw)
        val resolved = pronunciationAdapter.adapt(prepared.aligned, capabilities, prepared.posTokens)
        val fullMapper = TextAlignmentMapper(resolved)

        val sectionChanged =
            !passage.section.isNullOrBlank() &&
                passage.section != previousPassageSection

        val maxChunkChars =
            when (engineKind) {
                // Send complete sentences/clauses up to 220 chars so StyleTTS2 keeps sentence-level prosody;
                // MediaPipe sub-chunks inside synthesizeStream are smoothed cleanly with mid-clause crossfades.
                SpeechEngineKind.KOKORO_82M -> 220
                SpeechEngineKind.PHONON_31M -> 520
                SpeechEngineKind.SYSTEM -> 600
            }

        val spoken = resolved.spokenText
        val blocks = splitBlocks(spoken)
        val chunks = mutableListOf<PlannedSpeechChunk>()
        var chunkIndex = 0

        for ((blockIdx, blockRange) in blocks.withIndex()) {
            val blockText = spoken.substring(blockRange.first, blockRange.last + 1).trim()
            if (blockText.isEmpty()) continue
            val blockKind =
                classifyBlock(
                    text = blockText,
                    sectionTransition = blockIdx == 0 && sectionChanged,
                    hasFollowingBlock = blockIdx < blocks.lastIndex,
                )
            val (blockLeadMs, blockTrailMs) = pauseEnvelope(blockKind, profile)

            val subRanges = chunkBlockPreservingContext(spoken, blockRange.first, blockRange.last + 1, maxChunkChars)
            for ((subIdx, subRange) in subRanges.withIndex()) {
                // Skip leading trimmed whitespace when aligning local offsets back to passage spokenText.
                var leadingWs = subRange.first
                while (leadingWs <= subRange.last && spoken[leadingWs].isWhitespace()) leadingWs++
                var trailingWs = subRange.last + 1
                while (trailingWs > leadingWs && spoken[trailingWs - 1].isWhitespace()) trailingWs--
                if (trailingWs <= leadingWs) continue

                val originalSpan = fullMapper.mapSpokenRange(leadingWs, trailingWs)
                var rawStart = originalSpan.first
                val rawEnd = if (originalSpan.isEmpty()) originalSpan.first else originalSpan.last + 1
                if (startCharOffset > 0 && rawEnd <= startCharOffset) {
                    continue
                }
                if (startCharOffset > rawStart && startCharOffset < rawEnd) {
                    val slicedStart = fullMapper.mapRawOffsetToSpoken(startCharOffset)
                    while (leadingWs < trailingWs && leadingWs < slicedStart) leadingWs++
                    while (leadingWs < trailingWs && spoken[leadingWs].isWhitespace()) leadingWs++
                    if (leadingWs >= trailingWs) continue
                    val trimmedSpan = fullMapper.mapSpokenRange(leadingWs, trailingWs)
                    rawStart = trimmedSpan.first
                }
                val subText = spoken.substring(leadingWs, trailingWs).trim()
                if (subText.isEmpty()) continue
                val isFirstInBlock = subIdx == 0
                val isLastInBlock = subIdx == subRanges.lastIndex
                val isLastPassageBlock = blockIdx == blocks.lastIndex
                val midSentencePassageTail =
                    isLastInBlock &&
                        isLastPassageBlock &&
                        blockKind == BlockKind.PARAGRAPH &&
                        endsMidSentence(subText)
                val normalizedText =
                    if (blockKind == BlockKind.HEADING) {
                        normalizeAllCapsHeading(subText)
                    } else {
                        subText
                    }
                chunks +=
                    PlannedSpeechChunk(
                        passageId = passage.id,
                        chunkIndex = chunkIndex++,
                        blockKind = blockKind,
                        spokenText = normalizedText,
                        mapper = fullMapper.withSpokenSliceBias(leadingWs),
                        rawStartChar = rawStart,
                        rawEndChar = rawEnd,
                        leadSilenceMs = if (isFirstInBlock) blockLeadMs else 0L,
                        trailSilenceMs =
                            if (isLastInBlock && !midSentencePassageTail) {
                                blockTrailMs
                            } else {
                                0L
                            },
                        effectiveRate = effectiveRate,
                    )
            }
        }
        return chunks
    }

    private fun splitBlocks(spoken: String): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var cursor = 0
        for (m in PARAGRAPH_BREAK_REGEX.findAll(spoken)) {
            if (m.range.first > cursor) {
                ranges += cursor until m.range.first
            }
            cursor = m.range.last + 1
        }
        if (cursor < spoken.length) {
            ranges += cursor until spoken.length
        }
        return ranges
    }

    private fun classifyBlock(
        text: String,
        sectionTransition: Boolean,
        hasFollowingBlock: Boolean,
    ): BlockKind {
        if (LIST_PREFIX_REGEX.containsMatchIn(text)) return BlockKind.LIST_ITEM
        val hasLetters = text.any { it.isLetter() }
        if (hasLetters && text.none { it.isLowerCase() } && text.length <= 120) {
            return BlockKind.HEADING
        }
        val words = WORD_TOKEN_REGEX.findAll(text).map { it.value }.toList()
        val firstWordLower = words.firstOrNull()?.lowercase().orEmpty()
        if (firstWordLower in HEADING_LEAD_KEYWORDS && text.length <= 120 && !text.endsWith('.')) {
            return BlockKind.HEADING
        }
        if (sectionTransition && hasFollowingBlock && text.length <= 120) {
            return BlockKind.HEADING
        }
        val firstVisible = text.firstOrNull { !it.isWhitespace() }
        val startsTitled = firstVisible != null && (firstVisible.isUpperCase() || firstVisible.isDigit())
        if (startsTitled &&
            text.length <= 80 &&
            !text.endsWith('.') &&
            !text.endsWith('?') &&
            !text.endsWith('!') &&
            !text.contains(',') &&
            isTitleCaseHeading(words)
        ) {
            return BlockKind.HEADING
        }
        return BlockKind.PARAGRAPH
    }

    private fun isTitleCaseHeading(words: List<String>): Boolean {
        if (words.isEmpty()) return false
        if (words.size == 1) return words[0][0].isUpperCase()
        val significant = words.filterIndexed { idx, w -> idx == 0 || idx == words.lastIndex || w.length >= 4 }
        if (significant.isEmpty()) return false
        val capCount = significant.count { it[0].isUpperCase() }
        return capCount * 3 >= significant.size * 2
    }

    private fun endsMidSentence(text: String): Boolean {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return false
        var idx = trimmed.lastIndex
        while (idx >= 0 && trimmed[idx] in CLOSING_PUNCT_SET) idx--
        if (idx < 0) return false
        return trimmed[idx].isLetterOrDigit()
    }

    private fun normalizeAllCapsHeading(text: String): String {
        val alphaWords = WORD_TOKEN_REGEX.findAll(text).toList()
        if (alphaWords.isEmpty()) return text
        val hasMixedCaseNonNumeric =
            alphaWords.any { m ->
                val w = m.value
                w.any { it.isLowerCase() } && w.lowercase() !in DIGIT_EXPANSION_WORDS
            }
        if (hasMixedCaseNonNumeric) return text
        val chars = text.toCharArray()
        for (match in alphaWords) {
            val word = match.value
            val upper = word.uppercase()
            if (word.any { it.isLowerCase() } || upper in PRESERVED_HEADING_UPPER_TOKENS) continue
            if (word.length < 2 && upper != "I") continue
            for (pos in 1 until word.length) {
                chars[match.range.first + pos] = word[pos].lowercaseChar()
            }
        }
        return String(chars)
    }

    private fun pauseEnvelope(
        kind: BlockKind,
        profile: NarrationProfile,
    ): Pair<Long, Long> =
        when (profile) {
            NarrationProfile.NATURAL_READING ->
                when (kind) {
                    BlockKind.HEADING -> 320L to 340L
                    BlockKind.LIST_ITEM -> 140L to 200L
                    BlockKind.PARAGRAPH -> 0L to 380L
                }
            NarrationProfile.AUDIOBOOK_READING ->
                when (kind) {
                    BlockKind.HEADING -> 500L to 460L
                    BlockKind.LIST_ITEM -> 200L to 280L
                    BlockKind.PARAGRAPH -> 50L to 520L
                }
        }

    private fun chunkBlockPreservingContext(
        text: String,
        start: Int,
        end: Int,
        maxChars: Int,
    ): List<IntRange> {
        val sentences = splitSentenceBoundaries(text, start, end)
        if (sentences.size <= 1 && end - start <= maxChars) return listOf(start until end)
        val mergeOnlyShortSentences = maxChars < 400
        val shortSentenceMaxChars = if (mergeOnlyShortSentences) 55 else maxChars
        val groupCap = if (mergeOnlyShortSentences) 120 else maxChars
        val grouped = mutableListOf<IntRange>()
        var curStart = -1
        var curEnd = -1

        for (sent in sentences) {
            val sentLen = sent.last - sent.first + 1
            if (sentLen > maxChars) {
                if (curStart >= 0) {
                    grouped += curStart..curEnd
                    curStart = -1
                    curEnd = -1
                }
                grouped.addAll(splitLongSentenceAtClauses(text, sent.first, sent.last + 1, maxChars))
                continue
            }
            if (curStart < 0) {
                curStart = sent.first
                curEnd = sent.last
            } else {
                val curLen = curEnd - curStart + 1
                val canMergeShort = curLen <= shortSentenceMaxChars && sentLen <= shortSentenceMaxChars
                if (canMergeShort && (sent.last - curStart + 1) <= groupCap) {
                    curEnd = sent.last
                } else {
                    grouped += curStart..curEnd
                    curStart = sent.first
                    curEnd = sent.last
                }
            }
        }
        if (curStart >= 0) {
            grouped += curStart..curEnd
        }
        return grouped
    }

    private fun splitSentenceBoundaries(
        text: String,
        start: Int,
        end: Int,
    ): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var segStart = start
        var i = start
        while (i < end) {
            val ch = text[i]
            if (ch == '.' || ch == '?' || ch == '!') {
                val nextIsSpaceOrEnd = (i + 1 >= end) || text[i + 1].isWhitespace() || text[i + 1] == '"' || text[i + 1] == '”'
                val isDecimal = ch == '.' && i > start && i + 1 < end && text[i - 1].isDigit() && text[i + 1].isDigit()
                val isAbbrev = ch == '.' && isKnownAbbreviationEndingAt(text, segStart, i)
                if (nextIsSpaceOrEnd && !isDecimal && !isAbbrev) {
                    var segEnd = i
                    if (segEnd + 1 < end && (text[segEnd + 1] == '"' || text[segEnd + 1] == '”')) {
                        segEnd++
                    }
                    out += segStart..segEnd
                    segStart = segEnd + 1
                    while (segStart < end && text[segStart].isWhitespace()) segStart++
                    i = segStart
                    continue
                }
            }
            i++
        }
        if (segStart < end) {
            out += segStart until end
        }
        return out
    }

    private fun isKnownAbbreviationEndingAt(
        text: String,
        segStart: Int,
        dotIndex: Int,
    ): Boolean {
        var tokenStart = dotIndex - 1
        while (tokenStart >= segStart && (text[tokenStart].isLetter() || text[tokenStart] == '.')) {
            tokenStart--
        }
        val token = text.substring(tokenStart + 1, dotIndex + 1).lowercase()
        return token in BOUNDARY_SAFE_ABBREVS || (token.length == 2 && token[0].isLetter() && token[1] == '.')
    }

    private fun splitLongSentenceAtClauses(
        text: String,
        start: Int,
        end: Int,
        maxChars: Int,
    ): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var cursor = start
        while (cursor < end) {
            if (end - cursor <= maxChars) {
                out += cursor until end
                break
            }
            val windowEnd = minOf(end, cursor + maxChars)
            val minSplit = cursor + maxChars / 3
            var splitAt = -1
            for (i in windowEnd - 1 downTo minSplit) {
                val ch = text[i]
                if (ch == ',' || ch == ';' || ch == ':' || ch == '\u2014') {
                    splitAt = i + 1
                    break
                }
            }
            if (splitAt < 0) {
                splitAt = findClauseWordSplit(text, cursor, minSplit, windowEnd)
            }
            if (splitAt < 0) {
                var fallbackSpace = -1
                for (i in windowEnd - 1 downTo minSplit) {
                    if (text[i].isWhitespace()) {
                        if (fallbackSpace < 0) fallbackSpace = i
                        if (!endsWithWeakTrailingWord(text, cursor, i)) {
                            splitAt = i
                            break
                        }
                    }
                }
                if (splitAt < 0) splitAt = fallbackSpace
            }
            if (splitAt <= cursor) splitAt = windowEnd
            out += cursor until splitAt
            cursor = splitAt
            while (cursor < end && text[cursor].isWhitespace()) cursor++
        }
        return out
    }

    private fun endsWithWeakTrailingWord(
        text: String,
        start: Int,
        spaceIndex: Int,
    ): Boolean {
        var j = spaceIndex - 1
        while (j >= start && text[j].isWhitespace()) j--
        if (j < start) return false
        var wStart = j
        while (wStart >= start && text[wStart].isLetter()) wStart--
        val word = text.substring(wStart + 1, j + 1).lowercase()
        return word in WEAK_TRAILING_WORDS
    }

    private fun findClauseWordSplit(
        text: String,
        cursor: Int,
        minSplit: Int,
        windowEnd: Int,
    ): Int {
        for (i in windowEnd - 1 downTo minSplit) {
            if (!text[i].isWhitespace()) continue
            var wStart = i + 1
            while (wStart < windowEnd && text[wStart].isWhitespace()) wStart++
            if (wStart >= windowEnd) continue
            var wEnd = wStart
            while (wEnd < text.length && text[wEnd].isLetter()) wEnd++
            if (wEnd <= wStart) continue
            val word = text.substring(wStart, wEnd).lowercase()
            if (word in CLAUSE_BREAK_WORDS && i > cursor) {
                return i
            }
        }
        return -1
    }

    companion object {
        internal fun endsWithoutTerminalOrClausePause(text: String): Boolean {
            val trimmed = text.trimEnd()
            if (trimmed.isEmpty()) return false
            var idx = trimmed.lastIndex
            while (idx >= 0 && trimmed[idx] in CLOSING_PUNCT_SET) idx--
            if (idx < 0) return false
            return trimmed[idx].isLetterOrDigit()
        }

        private val PARAGRAPH_BREAK_REGEX = Regex("""\r?\n\s*\r?\n|\r?\n(?=\s*(?:\d+[\.\)]|[•\-*])\s+)""")
        private val LIST_PREFIX_REGEX = Regex("""^\s*(?:\d+[\.\)]|[•\-*])\s+""")
        private val WORD_TOKEN_REGEX = Regex("""[A-Za-z]+""")
        private val DIGIT_EXPANSION_WORDS =
            setOf(
                "zero",
                "one",
                "two",
                "three",
                "four",
                "five",
                "six",
                "seven",
                "eight",
                "nine",
                "ten",
                "eleven",
                "twelve",
                "thirteen",
                "fourteen",
                "fifteen",
                "sixteen",
                "seventeen",
                "eighteen",
                "nineteen",
                "twenty",
                "thirty",
                "forty",
                "fifty",
                "sixty",
                "seventy",
                "eighty",
                "ninety",
                "hundred",
                "thousand",
                "first",
                "second",
                "third",
                "fourth",
                "fifth",
                "sixth",
                "seventh",
                "eighth",
                "ninth",
                "tenth",
            )
        private val WEAK_TRAILING_WORDS =
            setOf(
                "of",
                "with",
                "from",
                "to",
                "in",
                "on",
                "at",
                "by",
                "for",
                "the",
                "a",
                "an",
                "and",
                "or",
                "as",
                "into",
                "that",
                "than",
                "nor",
            )
        private val HEADING_LEAD_KEYWORDS =
            setOf(
                "chapter",
                "section",
                "part",
                "book",
                "prologue",
                "epilogue",
                "introduction",
                "conclusion",
                "preface",
                "appendix",
                "abstract",
                "summary",
                "contents",
            )
        private val CLOSING_PUNCT_SET = charArrayOf('"', '\'', '\u201D', '\u2019', ')', ']')
        private val CLAUSE_BREAK_WORDS =
            setOf(
                "where",
                "when",
                "while",
                "because",
                "although",
                "though",
                "unless",
                "until",
                "since",
                "before",
                "after",
                "which",
                "that",
                "and",
                "but",
                "or",
                "so",
                "yet",
            )
        private val PRESERVED_HEADING_UPPER_TOKENS =
            setOf(
                "US",
                "UK",
                "UN",
                "EU",
                "AI",
                "TV",
                "AM",
                "PM",
                "ID",
                "OK",
                "DJ",
                "IQ",
                "DC",
                "PC",
                "OS",
                "API",
                "CPU",
                "GPU",
                "DNA",
                "RNA",
                "MRI",
                "ICU",
                "CEO",
                "PHD",
                "USA",
                "I",
                "II",
                "III",
                "IV",
                "V",
                "VI",
                "VII",
                "VIII",
                "IX",
                "X",
                "XI",
                "XII",
            )
        private val BOUNDARY_SAFE_ABBREVS =
            setOf(
                "dr.",
                "prof.",
                "mr.",
                "mrs.",
                "ms.",
                "jr.",
                "sr.",
                "st.",
                "fig.",
                "eq.",
                "ch.",
                "sec.",
                "vol.",
                "no.",
                "vs.",
                "etc.",
                "pp.",
                "p.",
                "e.g.",
                "i.e.",
                "al.",
                "u.s.",
                "d.c.",
            )
    }
}
