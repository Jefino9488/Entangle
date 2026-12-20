package dev.entangle.app.tts

import com.google.mediapipe.tasks.audio.texttospeech.WordTimestamp
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextAlignmentMapperAndProsodyPlannerTest {
    private fun passage(
        text: String,
        id: String = "p1",
        section: String? = "Chapter 1",
    ) = SourcePassage(
        id = id,
        documentId = "doc1",
        documentTitle = "Book",
        editionId = "ed1",
        section = section,
        pageNumber = 1,
        ordinal = 0,
        text = text,
        startOffset = null,
        endOffset = null,
        extractionMethod = "epub",
        processingVersion = "1",
    )

    @Test
    fun oneToManyExpansionAndSlicedChunkOffsetMapBackToExactSourceSpan() {
        val raw = "First sentence. Administer 5 mg (H₂O) cleanly."
        val chunks =
            ProsodyPlanner().planPassage(
                passage = passage(raw),
                previousPassageSection = "Chapter 1",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertEquals(1, chunks.size)
        val chunk = chunks.first()
        val mgStart = chunk.spokenText.indexOf("milligrams")
        val timing =
            chunk.mapper.mapWordTimestamp(
                word = "milligrams",
                passageId = "p1",
                spokenStartChar = mgStart,
                spokenEndChar = mgStart + "milligrams".length,
                startSec = 1.0f,
                endSec = 1.4f,
            )
        assertEquals("5 mg", raw.substring(timing.originalStartChar, timing.originalEndChar))
    }

    @Test
    fun kokoroPreChunksLongSentencesUnderPhonemeCeilingWhilePhononKeepsFlow() {
        val longSentence =
            "Although nineteenth-century naturalists cataloged thousands of coastal specimens with remarkable patience, " +
                "recording tidal heights, barometric anomalies, and subtle shifts across neighboring coves, " +
                "they still lacked a unified statistical framework capable of separating inherited variation " +
                "from transient environmental stress until modern genetics arrived."
        val planner = ProsodyPlanner()
        val phononChunks =
            planner.planPassage(
                passage(longSentence),
                "Chapter 1",
                SpeechEngineKind.PHONON_31M,
                NarrationProfile.NATURAL_READING,
                1.0f,
            )
        val kokoroChunks =
            planner.planPassage(
                passage(longSentence),
                "Chapter 1",
                SpeechEngineKind.KOKORO_82M,
                NarrationProfile.NATURAL_READING,
                1.0f,
            )

        assertEquals(1, phononChunks.size)
        assertTrue("Expected Kokoro to pre-split long clause cleanly", kokoroChunks.size >= 2)
        assertTrue(kokoroChunks.all { it.spokenText.length <= 280 })
    }

    @Test
    fun audiobookProfileAppliesSlightlySlowerRateAndLongerStructuralPauses() {
        val planner = ProsodyPlanner()
        val p = passage("Chapter 2: Thermodynamics\n\nEnergy flows downhill.", section = "Chapter 2")
        val natural = planner.planPassage(p, "Chapter 1", SpeechEngineKind.PHONON_31M, NarrationProfile.NATURAL_READING, 1.0f)
        val audiobook = planner.planPassage(p, "Chapter 1", SpeechEngineKind.PHONON_31M, NarrationProfile.AUDIOBOOK_READING, 1.0f)

        assertTrue(audiobook.first().effectiveRate < natural.first().effectiveRate)
        assertTrue(audiobook.first().leadSilenceMs > natural.first().leadSilenceMs)
        assertEquals(BlockKind.HEADING, audiobook.first().blockKind)
    }

    @Test
    fun startCharOffsetSkipsAlreadySpokenPrefixCleanly() {
        val raw = "Sentence one ends here. Sentence two begins right here."
        val startTwo = raw.indexOf("Sentence two")
        val chunks =
            ProsodyPlanner().planPassage(
                passage = passage(raw),
                previousPassageSection = "Chapter 1",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
                startCharOffset = startTwo,
            )
        // Only the chunk containing Sentence two remains, without re-reading Sentence one separately.
        assertEquals(1, chunks.size)
        assertTrue(chunks.first().spokenText.contains("Sentence two"))
    }

    @Test
    fun allCapsMultiWordHeadingIsTitleCasedAndMidSentenceTailSkipsParagraphPause() {
        val planner = ProsodyPlanner()
        val headingChunks =
            planner.planPassage(
                passage = passage("MY RECOVERY", section = "My Recovery"),
                previousPassageSection = "Prev",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertEquals("My Recovery", headingChunks.single().spokenText)
        assertEquals(BlockKind.HEADING, headingChunks.single().blockKind)

        val usaHeading =
            planner.planPassage(
                passage = passage("CHAPTER IV IN THE USA", section = "Ch4"),
                previousPassageSection = "Prev",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertEquals("Chapter IV In The USA", usaHeading.single().spokenText)

        val midSentence =
            planner.planPassage(
                passage = passage("When I finally regained consciousness, I discovered that I had"),
                previousPassageSection = "Chapter 1",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertEquals(BlockKind.PARAGRAPH, midSentence.single().blockKind)
        assertEquals(0L, midSentence.single().trailSilenceMs)

        val shortLowerContinuation =
            planner.planPassage(
                passage = passage("lost my ability to"),
                previousPassageSection = "Chapter 1",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertEquals(BlockKind.PARAGRAPH, shortLowerContinuation.single().blockKind)
        assertEquals(0L, shortLowerContinuation.single().trailSilenceMs)
    }

    @Test
    fun kokoroChunkTrimmerRemovesBakedMidPhraseSilenceAndRebasesCumulativeTimings() {
        val sr = 24_000
        // Simulate chunk 1 (prior=4.0s): 320 ms silence lead + 1.0s audio + 580 ms silence tail = 1.90s raw
        val raw = FloatArray((sr * 1.9f).toInt())
        val speechStartSample = (sr * 0.32f).toInt()
        val speechEndSample = (sr * 1.32f).toInt()
        for (i in speechStartSample until speechEndSample) {
            raw[i] = 0.15f
        }
        val req =
            SynthesisRequest(
                passageId = "p1",
                rawText = "rebounded to the point",
                spokenText = "the point",
                alignmentMapper = TextAlignmentMapper.identity("the point"),
                voiceId = "af_heart",
                leadSilenceMs = 0L,
                trailSilenceMs = 0L,
            )
        val trimmedMidPhrase =
            NeuralSpeechEngine.processSynthesizedChunk(
                rawSamples = raw,
                sampleRateHz = sr,
                chunkIndex = 1,
                isFinal = false,
                rawWordTimestamps =
                    listOf(
                        WordTimestamp("the", 0, 3, 4.32f, 4.55f),
                        WordTimestamp("point", 4, 9, 4.56f, 5.32f),
                    ),
                untrimmedElapsedSec = 4.0f,
                engineKind = SpeechEngineKind.KOKORO_82M,
                request = req,
            )
        // Trimmed to ~16ms lead (chunk 1) + 1000ms speech + 14ms trail = ~1.030s (instead of 1.90s!)
        assertTrue(trimmedMidPhrase.samples.size in 24_200..25_800)
        assertTrue(trimmedMidPhrase.wordTimings.first().startSec in 0.005f..0.035f)
        assertTrue(trimmedMidPhrase.wordTimings.last().endSec in 1.00f..1.04f)

        // Sentence terminator even when isFinal=true (mid-passage sentence) preserves ~310ms natural breath pause!
        val trimmedSentence =
            NeuralSpeechEngine.processSynthesizedChunk(
                rawSamples = raw,
                sampleRateHz = sr,
                chunkIndex = 0,
                isFinal = true,
                rawWordTimestamps =
                    listOf(
                        WordTimestamp("the", 0, 3, 0.32f, 0.55f),
                        WordTimestamp("coma.", 4, 9, 0.56f, 1.32f),
                    ),
                untrimmedElapsedSec = 0.0f,
                engineKind = SpeechEngineKind.KOKORO_82M,
                request = req,
            )
        assertTrue(trimmedSentence.samples.size > trimmedMidPhrase.samples.size + 6_500)

        // Dr. abbreviation should NOT trigger a 310ms full-stop pause.
        val trimmedDr =
            NeuralSpeechEngine.processSynthesizedChunk(
                rawSamples = raw,
                sampleRateHz = sr,
                chunkIndex = 0,
                isFinal = true,
                rawWordTimestamps =
                    listOf(
                        WordTimestamp("ask", 0, 3, 0.32f, 0.55f),
                        WordTimestamp("Dr.", 4, 7, 0.56f, 1.32f),
                    ),
                untrimmedElapsedSec = 0.0f,
                engineKind = SpeechEngineKind.KOKORO_82M,
                request = req,
            )
        assertTrue(trimmedSentence.samples.size > trimmedDr.samples.size + 6_500)
    }

    @Test
    fun kokoroPlannerBreaksAtClauseWordsAndBridgesMidSentencePassages() {
        val sentence =
            "Mercifully, by the very next morning my breathing and oxygen saturation had rebounded remarkably well after days of intensive hospital monitoring to the exact point where the attending doctors felt comfortable releasing me from the intensive care unit."
        val chunks =
            ProsodyPlanner().planPassage(
                passage = passage(sentence),
                previousPassageSection = "Chapter 1",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertTrue(chunks.size >= 3)
        assertTrue(chunks.all { it.spokenText.length <= 220 })
        // Breaks cleanly at syntactic clause boundary before subordinator "where" instead of mid-noun-phrase.
        assertTrue(chunks.any { it.spokenText.endsWith("point") })
        assertTrue(chunks.any { it.spokenText.startsWith("where the attending doctors") })

        val p1 =
            passage(
                "When I finally regained consciousness, I discovered that I had",
                id = "p6",
                section = "Recovery",
            )
        val p2 =
            passage(
                "lost my ability to smell. As a test, a nurse asked me to blow my nose.",
                id = "p7",
                section = "Recovery",
            )
        val planner = ProsodyPlanner()
        val batch =
            planner.planPassageWithBridge(
                passage = p1,
                nextPassage = p2,
                previousPassageSection = "Recovery",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        val bridged = batch.chunks.single()
        assertEquals(
            "When I finally regained consciousness, I discovered that I had lost my ability to smell.",
            bridged.spokenText,
        )
        assertTrue(batch.nextPassageConsumedRawEnd == "lost my ability to smell.".length)
        val split = bridged.bridgeSplit!!
        assertEquals("p7", split.nextPassageId)

        // Word before split maps to p6; word after split maps to p7 ("lost" at index 0..4).
        val hadStart = bridged.spokenText.indexOf("had")
        val lostStart = bridged.spokenText.indexOf("lost")
        val mapped =
            NeuralSpeechEngine
                .processSynthesizedChunk(
                    rawSamples = FloatArray(24_000) { 0.1f },
                    sampleRateHz = 24_000,
                    chunkIndex = 0,
                    isFinal = true,
                    rawWordTimestamps =
                        listOf(
                            WordTimestamp("had", hadStart, hadStart + 3, 0.2f, 0.4f),
                            WordTimestamp("lost", lostStart, lostStart + 4, 0.42f, 0.65f),
                        ),
                    untrimmedElapsedSec = 0f,
                    engineKind = SpeechEngineKind.KOKORO_82M,
                    request =
                        SynthesisRequest(
                            passageId = p1.id,
                            rawText = p1.text,
                            spokenText = bridged.spokenText,
                            alignmentMapper = bridged.mapper,
                            voiceId = "af_heart",
                            bridgeSplit = split,
                        ),
                ).wordTimings
        assertEquals("p6", mapped[0].passageId)
        assertEquals("had", p1.text.substring(mapped[0].originalStartChar, mapped[0].originalEndChar))
        assertEquals("p7", mapped[1].passageId)
        assertEquals("lost", p2.text.substring(mapped[1].originalStartChar, mapped[1].originalEndChar))

        // Remaining portion of p7 starts cleanly at "As a test..." without repeating "lost my ability".
        val p2Remainder =
            planner.planPassageWithBridge(
                passage = p2,
                nextPassage = null,
                previousPassageSection = "Recovery",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
                startCharOffset = batch.nextPassageConsumedRawEnd,
            )
        assertTrue(
            p2Remainder.chunks
                .single()
                .spokenText
                .startsWith("As a test"),
        )
    }

    @Test
    fun pitchPreservingSpeedScalerRetains1xIdentityAndScalesDurationAndTimings() {
        val sr = 24_000
        // 1.0s synthetic 150 Hz harmonic tone cleanly sized beyond Sonic minimum period.
        val tone = FloatArray(sr) { i -> kotlin.math.sin(2.0 * Math.PI * 150.0 * i / sr).toFloat() * 0.4f }

        val passThrough = PitchPreservingSpeedScaler(sr, 1.0f)
        assertTrue(passThrough.bypass)
        assertTrue(passThrough.process(tone, flush = true) === tone)

        val faster = PitchPreservingSpeedScaler(sr, 1.25f)
        val outFast = faster.process(tone, flush = true)
        faster.reset()
        // 1.0s at 1.25x -> ~0.80s (~19,200 samples, within Sonic period quantization).
        assertTrue("Expected scaled float samples ~19200, got ${outFast.size}", outFast.size in 17_500..21_000)

        val timings = listOf(SpokenWordTiming("hello", "p1", 0, 5, 0.25f, 0.75f))
        val scaledTimings = faster.scaleTimings(timings)
        assertEquals(0.20f, scaledTimings.single().startSec, 0.001f)
        assertEquals(0.60f, scaledTimings.single().endSec, 0.001f)

        assertEquals("1.0x", formatSpeedLabel(1.0f))
        assertEquals("1.25x", formatSpeedLabel(1.25f))
        assertEquals("0.8x", formatSpeedLabel(0.8f))
    }

    @Test
    fun cleanerSanitizesQuotesStackedPunctAndHeadingsWhilePreservingAlignment() {
        val planner = ProsodyPlanner()
        val dialogueRaw = "“Uh. Um.” I stalled. “Really?!” she whispered—and waited..."
        val dialogueChunks =
            planner.planPassage(
                passage = passage(dialogueRaw),
                previousPassageSection = "Chapter 1",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        val spoken = dialogueChunks.joinToString(" ") { it.spokenText }
        assertTrue("got: $spoken", spoken.contains("Uh, Um."))
        assertTrue("got: $spoken", spoken.contains("Really?"))
        assertTrue("got: $spoken", !spoken.contains("?!"))
        assertTrue("got: $spoken", !spoken.contains("“") && !spoken.contains("”") && !spoken.contains("\""))

        val reallyPos = dialogueChunks.first().spokenText.indexOf("Really")
        val mapped =
            dialogueChunks.first().mapper.mapWordTimestamp(
                word = "Really",
                passageId = "p1",
                spokenStartChar = reallyPos,
                spokenEndChar = reallyPos + "Really".length,
                startSec = 0.5f,
                endSec = 0.9f,
            )
        assertEquals("Really", dialogueRaw.substring(mapped.originalStartChar, mapped.originalEndChar))

        val ch1 =
            planner.planPassage(
                passage = passage("CHAPTER 1\n\nWhen I opened my eyes, I saw light.", section = "Ch 1"),
                previousPassageSection = "Prev",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertTrue(
            "got: ${ch1.first().spokenText}",
            ch1.first().spokenText in setOf("Chapter 1", "Chapter one"),
        )
        assertEquals(BlockKind.HEADING, ch1.first().blockKind)

        val intro =
            planner.planPassage(
                passage = passage("INTRODUCTION\n\nLet us begin.", section = "Intro"),
                previousPassageSection = "Prev",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertEquals("Introduction", intro.first().spokenText)
    }

    @Test
    fun kokoroKeepsMediumAndLongSentencesSeparateWhileMergingShortOnes() {
        val planner = ProsodyPlanner()
        val atomicHabits =
            "Meanwhile, improving by 1 percent isn’t particularly notable—sometimes it isn’t even noticeable—" +
                "but it can be far more meaningful, especially in the long run. " +
                "The difference a tiny improvement can make over time is astounding. " +
                "Here’s how the math works out: if you can get 1 percent better each day for one year, " +
                "you’ll end up thirty-seven times better by the time you’re done. " +
                "Conversely, if you get 1 percent worse each day for one year, you’ll decline nearly down to zero."
        val chunks =
            planner.planPassage(
                passage = passage(atomicHabits),
                previousPassageSection = "Chapter 1",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertEquals(4, chunks.size)
        assertTrue(chunks[1].spokenText.endsWith("astounding."))
        assertTrue(chunks[2].spokenText.startsWith("Here's how the math works out"))
        assertTrue(chunks[2].spokenText.endsWith("you're done."))
        assertTrue(chunks[3].spokenText.startsWith("Conversely"))

        // Short adjacent dialogue sentences merge naturally without unnecessary tiny single-word chunks.
        val shortDialogue = "Yes. He paused. Wait a moment. Then look closely."
        val shortChunks =
            planner.planPassage(
                passage = passage(shortDialogue),
                previousPassageSection = "Chapter 1",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertEquals(1, shortChunks.size)
    }

    @Test
    fun pitchPreservingSpeedScalerPreservesPitchContinuityAndFinalFlushAcrossSpeeds() {
        val sr = 24_000
        val totalSamples = 36_000 // 1.5 s at 24 kHz
        val f0Target = 160.0
        val fullWave = FloatArray(totalSamples) { i -> (0.4 * kotlin.math.sin(2.0 * Math.PI * f0Target * i / sr)).toFloat() }
        val chunkSlices =
            listOf(
                fullWave.copyOfRange(0, 12_000),
                fullWave.copyOfRange(12_000, 24_000),
                fullWave.copyOfRange(24_000, 36_000),
            )

        fun estimateHz(samples: FloatArray): Double {
            var upCrossings = 0
            val start = (samples.size * 0.15).toInt()
            val end = (samples.size * 0.85).toInt()
            for (i in (start + 1) until end) {
                if (samples[i - 1] <= 0f && samples[i] > 0f) upCrossings++
            }
            val durSec = (end - start).toDouble() / sr
            return upCrossings.toDouble() / durSec
        }

        for (speed in listOf(0.8f, 1.0f, 1.25f, 1.5f)) {
            val scaler = PitchPreservingSpeedScaler(sr, speed)
            val stitched = mutableListOf<Float>()
            for ((idx, slice) in chunkSlices.withIndex()) {
                val out = scaler.process(slice, flush = idx == chunkSlices.lastIndex)
                for (s in out) stitched += s
            }
            scaler.reset()

            val arr = stitched.toFloatArray()
            val expectedLen = (totalSamples / speed).toInt()
            assertTrue(
                "speed=$speed expected ~$expectedLen samples, got ${arr.size}",
                kotlin.math.abs(arr.size - expectedLen) <= (sr * 0.08f).toInt(),
            )

            // Final trailing window must remain active (no clipped end phonemes on final flush).
            val tailPeak = arr.copyOfRange((arr.size - 1_200).coerceAtLeast(0), arr.size).maxOf { kotlin.math.abs(it) }
            assertTrue("speed=$speed tail clipped: peak=$tailPeak", tailPeak > 0.15f)

            val measuredHz = estimateHz(arr)
            assertTrue(
                "speed=$speed pitch shifted: expected ~${f0Target}Hz, got ${"%.1f".format(measuredHz)}Hz",
                kotlin.math.abs(measuredHz - f0Target) <= 10.0,
            )

            val timings = listOf(SpokenWordTiming("done", "p1", 0, 4, 1.0f, 1.5f))
            val scaled = scaler.scaleTimings(timings).single()
            assertEquals(1.0f / speed, scaled.startSec, 0.002f)
            assertEquals(1.5f / speed, scaled.endSec, 0.002f)
        }
    }

    @Test
    fun kokoroPlannerPrioritizesSyntacticHierarchyAndPreservesSingleClauseConjunctions() {
        val planner = ProsodyPlanner()

        // Short/single-window sentences must NOT split at coordinating "and".
        val shortAndSentence = "The system identifies the relevant concepts and connects them to the evidence."
        val shortChunks =
            planner.planPassage(
                passage = passage(shortAndSentence, id = "c1"),
                previousPassageSection = "Ch",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertEquals(1, shortChunks.size)
        assertEquals(shortAndSentence, shortChunks.single().spokenText)

        // Semicolon precedes comma in syntactic priority, keeping "; specifically, when..." attached properly.
        val longTech =
            "The architectural bottleneck stems from the interplay between memory bandwidth limitations and " +
                "sparse attention masks across multi-layer transformer blocks; specifically, when sequence lengths " +
                "exceed cache line boundaries on embedded accelerators, latency increases disproportionately " +
                "unless intermediate activations remain quantized within fast on-chip SRAM."
        val techChunks =
            planner.planPassage(
                passage = passage(longTech, id = "c2"),
                previousPassageSection = "Ch",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertFalse(
            "Should not strand 'specifically,' at the end of an earlier chunk: ${techChunks.map { it.spokenText }}",
            techChunks.any { it.spokenText.trimEnd().endsWith("specifically,") },
        )
        assertFalse(
            "Should not split noun-complement 'interplay between': ${techChunks.map { it.spokenText }}",
            techChunks.any { it.spokenText.trimEnd().endsWith("interplay") },
        )
        assertFalse(
            "Should not split inside compound 'memory bandwidth limitations': ${techChunks.map { it.spokenText }}",
            techChunks.any { it.spokenText.trimEnd().endsWith("bandwidth") },
        )
        assertTrue(techChunks.any { it.spokenText.startsWith("specifically,") })
        assertTrue(techChunks.any { it.spokenText.startsWith("unless intermediate activations") })

        // Do not split after ", for example," — keep connector attached to its following phrase.
        val sciAbbrev =
            "Dr. Chen administered 5 mg of H₂O at 3.5 m/s; see Eq. 4 and Fig. 2 in the U.S. clinical report, for example, at 10⁻⁶ M concentration."
        val sciChunks =
            planner.planPassage(
                passage = passage(sciAbbrev, id = "c3"),
                previousPassageSection = "Ch",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertFalse(
            "Should not leave 'for example,' dangling: ${sciChunks.map { it.spokenText }}",
            sciChunks.any { it.spokenText.trimEnd().endsWith("for example,") },
        )

        // Overlong unpunctuated prose splits cleanly before clause boundaries rather than "defining | moment" or "earth-shattering | improvement".
        val atomicClause =
            "It is so easy to overestimate the importance of one defining moment and underestimate " +
                "the value of making small improvements on a daily basis. Whether it is losing weight, " +
                "building a business, writing a book, winning a championship, or achieving any other goal, " +
                "we put pressure on ourselves to make some earth-shattering improvement that everyone will talk about."
        val atomicChunks =
            planner.planPassage(
                passage = passage(atomicClause, id = "c4"),
                previousPassageSection = "Ch",
                engineKind = SpeechEngineKind.KOKORO_82M,
                profile = NarrationProfile.NATURAL_READING,
                userSpeed = 1.0f,
            )
        assertTrue(atomicChunks.any { it.spokenText.endsWith("defining moment") })
        assertTrue(atomicChunks.any { it.spokenText.startsWith("and underestimate") })
        assertTrue(atomicChunks.any { it.spokenText.endsWith("earth-shattering improvement") })
        assertTrue(atomicChunks.any { it.spokenText.startsWith("that everyone will talk about.") })
    }

    @Test
    fun kokoroSustainedBoundsTrimmerIgnoresPreSpeechRoomToneNoiseWithoutClippingSoftConsonants() {
        val sr = 24_000
        // 300ms room-tone lead with an isolated 0.0045f noise tick at 150ms, then 400ms speech with soft 0.015f onset/offset consonants, then 450ms tail.
        val raw = FloatArray((sr * 1.15f).toInt())
        raw[(sr * 0.15f).toInt()] = 0.0045f
        raw[(sr * 0.15f).toInt() + 1] = -0.0040f
        val speechStart = (sr * 0.30f).toInt()
        val speechEnd = (sr * 0.70f).toInt()
        // Soft consonant onset (10ms) and soft consonant release (10ms) around active vowel core.
        for (i in speechStart until speechStart + 240) raw[i] = 0.015f
        for (i in speechStart + 240 until speechEnd - 240) raw[i] = 0.18f
        for (i in speechEnd - 240 until speechEnd) raw[i] = 0.015f
        raw[(sr * 0.90f).toInt()] = 0.0038f

        val req =
            SynthesisRequest(
                passageId = "p1",
                rawText = "one defining moment",
                spokenText = "moment",
                alignmentMapper = TextAlignmentMapper.identity("moment"),
                voiceId = "am_adam",
                isMidSentenceContinuation = true,
            )
        val processed =
            NeuralSpeechEngine.processSynthesizedChunk(
                rawSamples = raw,
                sampleRateHz = sr,
                chunkIndex = 0,
                isFinal = true,
                rawWordTimestamps = listOf(WordTimestamp("moment", 0, 6, 0.30f, 0.70f)),
                untrimmedElapsedSec = 0f,
                engineKind = SpeechEngineKind.KOKORO_82M,
                request = req,
            )
        // Trimmed to ~10ms lead + 400ms speech + ~8ms trail = ~418ms (~10,032 samples); noise ticks at 150ms & 900ms are ignored!
        assertTrue(
            "Expected trimmed size near 10032 samples, got ${processed.samples.size}",
            processed.samples.size in 9_600..10_600,
        )
        // Soft 0.015f onset & release consonants must remain intact (not clipped).
        assertTrue(processed.samples.take(360).maxOf { kotlin.math.abs(it) } >= 0.012f)
        assertTrue(processed.wordTimings.single().startSec <= 0.020f)
    }
}
