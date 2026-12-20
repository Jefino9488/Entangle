package dev.entangle.app.tts

/**
 * Maps an interval `[spokenStart, spokenEnd)` inside normalized speech text back to
 * `[originalStart, originalEnd)` inside the immutable source passage text.
 * Supports one-to-many expansions (for example, `"5 mg"` -> `"five milligrams"`).
 */
data class SpanMapping(
    val spokenStart: Int,
    val spokenEnd: Int,
    val originalStart: Int,
    val originalEnd: Int,
)

data class AlignedSpeechText(
    val rawText: String,
    val spokenText: String,
    val mappings: List<SpanMapping>,
)

data class AlignedSpeechSegment(
    val passageId: String,
    val segmentIndex: Int,
    val rawStartChar: Int,
    val rawEndChar: Int,
    val rawText: String,
    val spokenText: String,
    val mapper: TextAlignmentMapper,
    val leadSilenceMs: Long = 0L,
    val trailSilenceMs: Long = 0L,
)

internal class AlignedEditBuilder(
    private val rawText: String,
) {
    private data class Edit(
        val originalStart: Int,
        val originalEnd: Int,
        val replacement: String,
    )

    private val edits = mutableListOf<Edit>()

    fun replace(
        originalStart: Int,
        originalEnd: Int,
        replacement: String,
    ) {
        val start = originalStart.coerceIn(0, rawText.length)
        val end = originalEnd.coerceIn(start, rawText.length)
        edits += Edit(start, end, replacement)
    }

    fun build(): AlignedSpeechText {
        if (edits.isEmpty()) {
            val mappings =
                if (rawText.isEmpty()) {
                    emptyList()
                } else {
                    listOf(SpanMapping(0, rawText.length, 0, rawText.length))
                }
            return AlignedSpeechText(rawText = rawText, spokenText = rawText, mappings = mappings)
        }
        val sorted = edits.sortedWith(compareBy<Edit> { it.originalStart }.thenBy { it.originalEnd })
        val spoken = StringBuilder(rawText.length + 32)
        val mappings = ArrayList<SpanMapping>(sorted.size * 2 + 1)
        var rawCursor = 0
        for (edit in sorted) {
            if (edit.originalStart < rawCursor) continue
            if (edit.originalStart > rawCursor) {
                val unchanged = rawText.substring(rawCursor, edit.originalStart)
                val sStart = spoken.length
                spoken.append(unchanged)
                val sEnd = spoken.length
                if (sEnd > sStart) {
                    mappings += SpanMapping(sStart, sEnd, rawCursor, edit.originalStart)
                }
            }
            val sStart = spoken.length
            spoken.append(edit.replacement)
            val sEnd = spoken.length
            if (sEnd > sStart) {
                mappings += SpanMapping(sStart, sEnd, edit.originalStart, edit.originalEnd)
            }
            rawCursor = edit.originalEnd
        }
        if (rawCursor < rawText.length) {
            val tail = rawText.substring(rawCursor)
            val sStart = spoken.length
            spoken.append(tail)
            val sEnd = spoken.length
            if (sEnd > sStart) {
                mappings += SpanMapping(sStart, sEnd, rawCursor, rawText.length)
            }
        }
        return AlignedSpeechText(
            rawText = rawText,
            spokenText = spoken.toString(),
            mappings = mappings,
        )
    }
}

class TextAlignmentMapper(
    private val aligned: AlignedSpeechText,
    private val spokenOffsetBias: Int = 0,
    private val baseOriginalOffset: Int = 0,
) {
    val rawText: String get() = aligned.rawText
    val spokenText: String get() = aligned.spokenText

    fun withSpokenSliceBias(sliceStartInSpoken: Int): TextAlignmentMapper =
        TextAlignmentMapper(
            aligned = aligned,
            spokenOffsetBias = spokenOffsetBias + sliceStartInSpoken.coerceAtLeast(0),
            baseOriginalOffset = baseOriginalOffset,
        )

    fun mapSpokenRange(
        spokenStart: Int,
        spokenEnd: Int,
    ): IntRange {
        if (aligned.rawText.isEmpty() || aligned.spokenText.isEmpty()) {
            return baseOriginalOffset until baseOriginalOffset
        }
        val clampedStart = (spokenStart + spokenOffsetBias).coerceIn(0, aligned.spokenText.length)
        val clampedEnd = (spokenEnd + spokenOffsetBias).coerceIn(clampedStart, aligned.spokenText.length)
        val mappings = aligned.mappings
        if (mappings.isEmpty()) {
            return baseOriginalOffset until baseOriginalOffset
        }

        var mappedStart = Int.MAX_VALUE
        var mappedEnd = -1
        for (span in mappings) {
            if (span.spokenEnd <= clampedStart || span.spokenStart >= clampedEnd) continue
            if (span.originalStart == span.originalEnd) {
                mappedStart = minOf(mappedStart, span.originalStart)
                mappedEnd = maxOf(mappedEnd, span.originalEnd)
                continue
            }
            val spanSpokenLen = span.spokenEnd - span.spokenStart
            val spanRawLen = span.originalEnd - span.originalStart
            if (spanSpokenLen == spanRawLen) {
                val localStart = (clampedStart - span.spokenStart).coerceIn(0, spanRawLen)
                val localEnd = (clampedEnd - span.spokenStart).coerceIn(localStart, spanRawLen)
                mappedStart = minOf(mappedStart, span.originalStart + localStart)
                mappedEnd = maxOf(mappedEnd, span.originalStart + localEnd)
            } else {
                // One-to-many or many-to-one expansion: highlight the entire original source token.
                mappedStart = minOf(mappedStart, span.originalStart)
                mappedEnd = maxOf(mappedEnd, span.originalEnd)
            }
        }
        if (mappedStart == Int.MAX_VALUE || mappedEnd < mappedStart) {
            val fallback = nearestMapping(clampedStart, mappings)
            mappedStart = fallback.originalStart
            mappedEnd = fallback.originalEnd
        }
        val absStart = (baseOriginalOffset + mappedStart).coerceAtLeast(baseOriginalOffset)
        val absEnd = (baseOriginalOffset + mappedEnd).coerceAtLeast(absStart)
        return absStart until absEnd
    }

    fun mapRawOffsetToSpoken(rawOffset: Int): Int {
        if (aligned.rawText.isEmpty() || aligned.spokenText.isEmpty() || rawOffset <= 0) {
            return 0
        }
        val mappings = aligned.mappings
        for (span in mappings) {
            if (span.originalEnd <= rawOffset) continue
            val rawPos =
                if (rawOffset <= span.originalStart) {
                    span.spokenStart
                } else {
                    val spanSpokenLen = span.spokenEnd - span.spokenStart
                    val spanRawLen = span.originalEnd - span.originalStart
                    if (spanSpokenLen == spanRawLen) {
                        span.spokenStart + (rawOffset - span.originalStart)
                    } else {
                        span.spokenStart
                    }
                }
            return (rawPos - spokenOffsetBias).coerceIn(0, aligned.spokenText.length)
        }
        return (aligned.spokenText.length - spokenOffsetBias).coerceAtLeast(0)
    }

    fun mapWordTimestamp(
        word: String,
        passageId: String,
        spokenStartChar: Int,
        spokenEndChar: Int,
        startSec: Float,
        endSec: Float,
    ): SpokenWordTiming {
        val range = mapSpokenRange(spokenStartChar, spokenEndChar)
        return SpokenWordTiming(
            word = word,
            passageId = passageId,
            originalStartChar = range.first,
            originalEndChar = range.last + 1,
            startSec = startSec,
            endSec = endSec,
        )
    }

    private fun nearestMapping(
        spokenOffset: Int,
        mappings: List<SpanMapping>,
    ): SpanMapping {
        var idx =
            mappings.binarySearch { span ->
                when {
                    spokenOffset < span.spokenStart -> 1
                    spokenOffset >= span.spokenEnd -> -1
                    else -> 0
                }
            }
        if (idx >= 0) return mappings[idx]
        idx = (-idx - 1).coerceIn(0, mappings.lastIndex)
        return mappings[idx]
    }

    companion object {
        fun identity(
            rawText: String,
            baseOriginalOffset: Int = 0,
        ): TextAlignmentMapper =
            TextAlignmentMapper(
                aligned = AlignedEditBuilder(rawText).build(),
                spokenOffsetBias = 0,
                baseOriginalOffset = baseOriginalOffset,
            )

        fun findSegmentForOriginalOffset(
            segments: List<AlignedSpeechSegment>,
            originalOffset: Int,
        ): Int {
            if (segments.isEmpty()) return 0
            val idx =
                segments.indexOfFirst { originalOffset in it.rawStartChar until it.rawEndChar }
            if (idx >= 0) return idx
            return segments
                .indexOfLast { it.rawStartChar <= originalOffset }
                .coerceAtLeast(0)
        }

        fun composeAlignments(
            first: AlignedSpeechText,
            second: AlignedSpeechText,
        ): AlignedSpeechText {
            val firstMapper = TextAlignmentMapper(first)
            val composed = ArrayList<SpanMapping>(second.mappings.size + first.mappings.size)
            for (seg in second.mappings) {
                val secondLen = seg.spokenEnd - seg.spokenStart
                val secondOrigLen = seg.originalEnd - seg.originalStart
                if (secondLen == secondOrigLen && secondLen > 0 && first.mappings.isNotEmpty()) {
                    var matchedSubSpan = false
                    for (fSpan in first.mappings) {
                        if (fSpan.spokenEnd <= seg.originalStart || fSpan.spokenStart >= seg.originalEnd) continue
                        val ovStart = maxOf(seg.originalStart, fSpan.spokenStart)
                        val ovEnd = minOf(seg.originalEnd, fSpan.spokenEnd)
                        if (ovEnd <= ovStart) continue
                        matchedSubSpan = true
                        val outSpokenStart = seg.spokenStart + (ovStart - seg.originalStart)
                        val outSpokenEnd = seg.spokenStart + (ovEnd - seg.originalStart)
                        val fSpokenLen = fSpan.spokenEnd - fSpan.spokenStart
                        val fOrigLen = fSpan.originalEnd - fSpan.originalStart
                        val (rawStart, rawEnd) =
                            if (fSpokenLen == fOrigLen) {
                                (fSpan.originalStart + (ovStart - fSpan.spokenStart)) to
                                    (fSpan.originalStart + (ovEnd - fSpan.spokenStart))
                            } else {
                                fSpan.originalStart to fSpan.originalEnd
                            }
                        composed +=
                            SpanMapping(
                                spokenStart = outSpokenStart,
                                spokenEnd = outSpokenEnd,
                                originalStart = rawStart,
                                originalEnd = rawEnd,
                            )
                    }
                    if (matchedSubSpan) continue
                }
                val rawRange = firstMapper.mapSpokenRange(seg.originalStart, seg.originalEnd)
                val rawEnd = if (rawRange.isEmpty()) rawRange.first else rawRange.last + 1
                composed +=
                    SpanMapping(
                        spokenStart = seg.spokenStart,
                        spokenEnd = seg.spokenEnd,
                        originalStart = rawRange.first,
                        originalEnd = rawEnd,
                    )
            }
            return AlignedSpeechText(
                rawText = first.rawText,
                spokenText = second.spokenText,
                mappings = composed,
            )
        }
    }
}
