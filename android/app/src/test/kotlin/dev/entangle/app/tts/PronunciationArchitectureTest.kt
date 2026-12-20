package dev.entangle.app.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class PronunciationArchitectureTest {
    private val sampleTsv =
        """
        # Verified compact overrides
        preprocessing	pre-processing	phonon
        cardiomyocytes	cardio-myocytes	kokoro
        claude	Clawd	kokoro
        sqlite	S Q Lite	all
        """.trimIndent()

    @Test
    fun exceptionStoreRespectsEngineScopeAndLeavesGeneralWordsUntouched() {
        val store = ExceptionStore.fromStream(ByteArrayInputStream(sampleTsv.toByteArray(Charsets.UTF_8)))
        assertEquals("pre-processing", store.lookup("preprocessing", SpeechEngineKind.PHONON_31M)?.spokenText)
        assertNull(store.lookup("preprocessing", SpeechEngineKind.KOKORO_82M))
        assertEquals("cardio-myocytes", store.lookup("cardiomyocytes", SpeechEngineKind.KOKORO_82M)?.spokenText)
        assertNull(store.lookup("cardiomyocytes", SpeechEngineKind.PHONON_31M))
        assertEquals("S Q Lite", store.lookup("SQLite", SpeechEngineKind.PHONON_31M)?.spokenText)
        assertEquals("S Q Lite", store.lookup("SQLite", SpeechEngineKind.KOKORO_82M)?.spokenText)
        assertNull(store.lookup("mitochondria", SpeechEngineKind.PHONON_31M))
    }

    @Test
    fun plainTextEnginesNeverReceiveSsmlOrIpaMarkupAndKeepScientificSpellingIntact() {
        val store = ExceptionStore.fromStream(ByteArrayInputStream(sampleTsv.toByteArray(Charsets.UTF_8)))
        val adapter = EnginePronunciationAdapter(ContextualPronunciationResolver(store, RuleBasedEnglishG2PProvider()))
        val normalizer = NaturalTextNormalizer()
        val raw = "Preprocessing of ischemia and mitochondria in SQLite by Claude."

        val phononAligned = adapter.adapt(normalizer.normalize(raw), SpeechEngineCapabilities.forKind(SpeechEngineKind.PHONON_31M))
        assertEquals("Pre-processing of ischemia and mitochondria in S Q Lite by Claude.", phononAligned.spokenText)
        assertFalse(phononAligned.spokenText.contains("<phoneme"))

        val kokoroAligned = adapter.adapt(normalizer.normalize(raw), SpeechEngineCapabilities.forKind(SpeechEngineKind.KOKORO_82M))
        assertEquals("Preprocessing of ischemia and mitochondria in S Q Lite by Clawd.", kokoroAligned.spokenText)
        assertFalse(kokoroAligned.spokenText.contains("<phoneme"))
    }

    @Test
    fun contextualHeteronymsDisambiguateReadAndLeadSafelyForPlainTextEngines() {
        val resolver = ContextualPronunciationResolver(ExceptionStore(), RuleBasedEnglishG2PProvider())
        val adapter = EnginePronunciationAdapter(resolver)
        val raw = "The report was already read before they read it; heavy lead pipes lead outside."
        val aligned =
            adapter.adapt(
                NaturalTextNormalizer().normalize(raw),
                SpeechEngineCapabilities.forKind(SpeechEngineKind.PHONON_31M),
            )
        assertEquals("The report was already red before they read it; heavy led pipes lead outside.", aligned.spokenText)
    }

    @Test
    fun phonemeCapableEngineUsesG2pProviderAndPreservesSourceAlignment() {
        val fakePhonemeCap =
            SpeechEngineCapabilities(
                engineKind = SpeechEngineKind.PHONON_31M,
                acceptsExternalPhonemes = true,
                phonemeFormat = PhonemeFormat.SSML_IPA,
                hasInternalG2p = false,
            )
        val adapter = EnginePronunciationAdapter(ContextualPronunciationResolver(ExceptionStore(), RuleBasedEnglishG2PProvider()))
        val raw = "Heavy lead pipes affect homeostasis."
        val adapted = adapter.adapt(NaturalTextNormalizer().normalize(raw), fakePhonemeCap)

        assertTrue(adapted.spokenText.contains("<phoneme alphabet=\"ipa\" ph=\"lɛd\">lead</phoneme>"))
        assertTrue(adapted.spokenText.contains("<phoneme alphabet=\"ipa\" ph=\""))

        val mapper = TextAlignmentMapper(adapted)
        val leadTagStart = adapted.spokenText.indexOf("<phoneme")
        val leadTagEnd = adapted.spokenText.indexOf("</phoneme>") + "</phoneme>".length
        val mappedLead = mapper.mapSpokenRange(leadTagStart, leadTagEnd)
        assertEquals("lead", raw.substring(mappedLead.first, mappedLead.last + 1))
    }

    @Test
    fun posAssistedHeteronymResolutionDisambiguatesReadWithoutBreakingTakeTheLead() {
        val resolver = ContextualPronunciationResolver(ExceptionStore(), RuleBasedEnglishG2PProvider())
        val adapter = EnginePronunciationAdapter(resolver)
        val raw = "She read it yesterday, yet did not read today; did she read? Traces of lead never take the lead."
        val read1 = raw.indexOf("read")
        val read2 = raw.indexOf("read", read1 + 4)
        val read3 = raw.indexOf("read", read2 + 4)
        val lead1 = raw.indexOf("lead")
        val lead2 = raw.indexOf("lead", lead1 + 4)
        val posTokens =
            listOf(
                NativeSpeechPosToken("read", "VBP", read1, read1 + 4),
                NativeSpeechPosToken("read", "VB", read2, read2 + 4),
                NativeSpeechPosToken("read", "VBP", read3, read3 + 4),
                NativeSpeechPosToken("lead", "NN", lead1, lead1 + 4),
                NativeSpeechPosToken("lead", "NN", lead2, lead2 + 4),
            )
        val adapted =
            adapter.adapt(
                AlignedEditBuilder(raw).build(),
                SpeechEngineCapabilities.forKind(SpeechEngineKind.KOKORO_82M),
                posTokens = posTokens,
            )
        assertEquals(
            "She red it yesterday, yet did not read today; did she read? Traces of led never take the lead.",
            adapted.spokenText,
        )
    }
}
