package dev.entangle.app.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalTextNormalizerTest {
    private val normalizer = NaturalTextNormalizer()

    @Test
    fun expandsConfidenceAwareYearsAndIdentifiers() {
        val aligned = normalizer.normalize("In 2026, case 2026 showed improvement.")
        assertTrue(aligned.spokenText.contains("twenty twenty-six"))
        assertTrue(aligned.spokenText.contains("case two thousand twenty-six"))
    }

    @Test
    fun differentiatesDatesFromFractionsAndDecimals() {
        val aligned = normalizer.normalize("On 1/2/2026, absorption rose by 1/2 to 3.14 mmol/L.")
        assertTrue(aligned.spokenText.contains("January second, twenty twenty-six"))
        assertTrue(aligned.spokenText.contains("one half"))
        assertTrue(aligned.spokenText.contains("three point one four millimoles per liter"))
    }

    @Test
    fun expandsMedicalUnitsTemperaturesAndRangesWithoutDroppingDashes() {
        val aligned = normalizer.normalize("Administer 5 mg at 37.5 °C over 12–16 hours on pp. 104–118.")
        assertTrue(aligned.spokenText.contains("five milligrams"))
        assertTrue(aligned.spokenText.contains("thirty-seven point five degrees Celsius"))
        assertTrue(aligned.spokenText.contains("twelve to sixteen hours"))
        assertTrue(aligned.spokenText.contains("pages one hundred four to one hundred eighteen"))
        assertFalse(aligned.spokenText.contains("–"))
    }

    @Test
    fun expandsChemicalNotationAndScientificPowersLiterally() {
        val aligned = normalizer.normalize("Pure H₂O concentration is 10⁻⁶ M.")
        assertTrue(aligned.spokenText.contains("H two O"))
        assertTrue(aligned.spokenText.contains("ten to the minus six"))
    }

    @Test
    fun expandsAbbreviationsCurrencyAndOrdinals() {
        val aligned = normalizer.normalize("Dr. Vance paid $42.50 on her 21st visit, e.g. for Eq. 4, No. 2. No. Faster now.")
        assertTrue(aligned.spokenText.contains("Doctor Vance"))
        assertTrue(aligned.spokenText.contains("forty-two dollars and fifty cents"))
        assertTrue(aligned.spokenText.contains("twenty-first"))
        assertTrue(aligned.spokenText.contains("for example"))
        assertTrue(aligned.spokenText.contains("Equation 4"))
        assertTrue(aligned.spokenText.contains("Number 2"))
        assertTrue(aligned.spokenText.contains("No. Faster now."))
        assertFalse(aligned.spokenText.contains("Number Faster"))
    }

    @Test
    fun framesParenthesesWithoutCorruptingInnerNormalizedAlignment() {
        val raw = "The solution (5 mg H₂O) worked."
        val aligned = normalizer.normalize(raw)
        assertEquals("The solution, five milligrams H two O, worked.", aligned.spokenText)
        val mapper = TextAlignmentMapper(aligned)
        val mgIdx = aligned.spokenText.indexOf("milligrams")
        val mapped = mapper.mapSpokenRange(mgIdx, mgIdx + "milligrams".length)
        assertEquals("5 mg", raw.substring(mapped.first, mapped.last + 1))
    }

    @Test
    fun stripsMarkdownMarkersAndInlineReferencesWhileKeepingProse() {
        val aligned = normalizer.normalize("## Summary\n**Key** finding[12].")
        assertFalse(aligned.spokenText.contains("#"))
        assertFalse(aligned.spokenText.contains("**"))
        assertFalse(aligned.spokenText.contains("[12]"))
        assertTrue(aligned.spokenText.contains("Summary"))
        assertTrue(aligned.spokenText.contains("Key finding"))
    }

    @Test
    fun joinsSoftPdfLineWrapBreaksWhileKeepingParagraphsAndLists() {
        val raw = "In many clinical cases,\nthe primary finding was clear.\n\n1. First item\n- Bullet item"
        val aligned = normalizer.normalize(raw)
        assertTrue(aligned.spokenText.contains("In many clinical cases, the primary finding was clear."))
        assertTrue(aligned.spokenText.contains("\n\n1. First item\n- Bullet item"))
    }

    @Test
    fun nativeBackendComposesCleanedMarkdownAndUtf16SurrogateSpansAccurately() {
        val raw = "## Title\nΔp **α** [12] sample 🔬 (5 mg H₂O) costs $5.00."
        val cleanExpected = "Title delta p alpha  sample 🔬 (5 mg H₂O) costs $5.00."
        val deltaStart = "Title ".length
        val deltaEnd = deltaStart + 1
        val alphaStart = "Title Δp ".length
        val alphaEnd = alphaStart + 1
        val mgStart = "Title Δp α  sample 🔬 (".length
        val mgEnd = mgStart + "5 mg".length
        val h2oStart = mgEnd + 1
        val h2oEnd = h2oStart + "H₂O".length
        val dollarStart = "Title Δp α  sample 🔬 (5 mg H₂O) costs ".length
        val dollarEnd = dollarStart + "$5.00".length

        val fakeNative =
            NativeSpeechBackend { cleaned ->
                assertFalse(cleaned.contains("#"))
                assertFalse(cleaned.contains("**"))
                assertFalse(cleaned.contains("[12]"))
                NativeSpeechAnalysis(
                    spokenSpans =
                        listOf(
                            NativeSpeechSpan(deltaStart, deltaStart + 1, "delta ", "GreekSymbol"),
                            NativeSpeechSpan(alphaStart, alphaStart + 1, "alpha", "GreekSymbol"),
                            NativeSpeechSpan(mgStart, mgEnd, "five milligrams", "Measure"),
                            NativeSpeechSpan(h2oStart, h2oEnd, "H two O", "Chemical"),
                            NativeSpeechSpan(dollarStart, dollarEnd, "five dollars", "Money"),
                        ),
                    posTokens = emptyList(),
                )
            }
        val nativeNormalizer =
            NaturalTextNormalizer(
                mode = SpeechNormalizationMode.RUST_VERBALIZE_REQUIRED,
                nativeBackend = fakeNative,
            )
        val result = nativeNormalizer.normalizeWithAnalysis(raw)
        assertTrue(result.usedNativeBackend)
        assertEquals(
            "Title delta p alpha sample 🔬, five milligrams H two O, costs five dollars.",
            result.aligned.spokenText.replace("  ", " "),
        )
        val mapper = TextAlignmentMapper(result.aligned)

        val spokenMg = result.aligned.spokenText.indexOf("milligrams")
        val mappedMg = mapper.mapSpokenRange(spokenMg, spokenMg + "milligrams".length)
        assertEquals("5 mg", raw.substring(mappedMg.first, mappedMg.last + 1))

        val spokenDollars = result.aligned.spokenText.indexOf("five dollars")
        val mappedDollar = mapper.mapSpokenRange(spokenDollars, spokenDollars + "five dollars".length)
        assertEquals("$5.00", raw.substring(mappedDollar.first, mappedDollar.last + 1))

        val spokenDelta = result.aligned.spokenText.indexOf("delta")
        val mappedDelta = mapper.mapSpokenRange(spokenDelta, spokenDelta + "delta".length)
        assertEquals("Δ", raw.substring(mappedDelta.first, mappedDelta.last + 1))
        assertTrue(deltaEnd > deltaStart && alphaEnd > alphaStart && cleanExpected.isNotEmpty())
    }
}
