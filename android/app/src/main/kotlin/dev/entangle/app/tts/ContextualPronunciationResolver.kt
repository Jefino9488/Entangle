package dev.entangle.app.tts

import java.util.Locale

internal data class ResolvedPronunciationEdit(
    val startChar: Int,
    val endChar: Int,
    val originalToken: String,
    val textOverride: String? = null,
    val ipaPhonemes: String? = null,
)

/**
 * Deterministic linguistic resolver separating sentence context & heteronym disambiguation
 * from specific engine formatting constraints.
 */
internal class ContextualPronunciationResolver(
    private val exceptionStore: ExceptionStore = ExceptionStore(),
    private val g2pProvider: G2PProvider = RuleBasedEnglishG2PProvider(),
) {
    fun resolve(
        spokenText: String,
        capabilities: SpeechEngineCapabilities,
        posTokens: List<NativeSpeechPosToken> = emptyList(),
    ): List<ResolvedPronunciationEdit> {
        if (spokenText.isEmpty()) return emptyList()

        val tokens = TOKEN_REGEX.findAll(spokenText).toList()
        if (tokens.isEmpty()) return emptyList()
        val posByStartOffset =
            if (posTokens.isEmpty()) {
                emptyMap()
            } else {
                posTokens.associateBy { it.startUtf16 }
            }

        val edits = mutableListOf<ResolvedPronunciationEdit>()
        for ((idx, match) in tokens.withIndex()) {
            val rawToken = match.value
            val key = rawToken.lowercase(Locale.US)
            val prevWord = tokens.getOrNull(idx - 1)?.value?.lowercase(Locale.US)
            val nextWord = tokens.getOrNull(idx + 1)?.value?.lowercase(Locale.US)
            val prevPrevWord = tokens.getOrNull(idx - 2)?.value?.lowercase(Locale.US)
            val posTag = posByStartOffset[match.range.first]?.pos

            // 1. Compact verified exceptions (scoped by engine).
            val override = exceptionStore.lookup(key, capabilities.engineKind)
            if (override != null) {
                edits +=
                    ResolvedPronunciationEdit(
                        startChar = match.range.first,
                        endChar = match.range.last + 1,
                        originalToken = rawToken,
                        textOverride = preserveInitialCaseIfAppropriate(override.spokenText, rawToken),
                        ipaPhonemes = override.ipaOverride,
                    )
                continue
            }

            // 2. Sentence-context + POS-assisted heteronym resolution.
            val heteronymEdit =
                resolveHeteronym(
                    start = match.range.first,
                    end = match.range.last + 1,
                    rawToken = rawToken,
                    key = key,
                    posTag = posTag,
                    prevWord = prevWord,
                    prevPrevWord = prevPrevWord,
                    nextWord = nextWord,
                    acceptsExternalPhonemes = capabilities.acceptsExternalPhonemes,
                )
            if (heteronymEdit != null) {
                edits += heteronymEdit
                continue
            }

            // 3. Automatic G2P for unfamiliar multi-syllabic terms ONLY if the target engine
            // accepts external phonemes (plain-text neural frontends pronounce standard English
            // spelling better directly without synthetic phonetic spelling perturbations).
            if (capabilities.acceptsExternalPhonemes && isCandidateForExternalG2p(rawToken)) {
                val ipa =
                    g2pProvider.phonemize(
                        rawToken,
                        PronunciationContext(
                            previousToken = prevWord,
                            nextToken = nextWord,
                            sentenceRole = GrammaticalRole.UNKNOWN,
                        ),
                    )
                if (ipa != null) {
                    edits +=
                        ResolvedPronunciationEdit(
                            startChar = match.range.first,
                            endChar = match.range.last + 1,
                            originalToken = rawToken,
                            textOverride = null,
                            ipaPhonemes = ipa,
                        )
                }
            }
        }
        return edits
    }

    private fun resolveHeteronym(
        start: Int,
        end: Int,
        rawToken: String,
        key: String,
        posTag: String?,
        prevWord: String?,
        prevPrevWord: String?,
        nextWord: String?,
        acceptsExternalPhonemes: Boolean,
    ): ResolvedPronunciationEdit? =
        when (key) {
            "read" -> {
                val isInfinitiveAfterDoOrModal =
                    prevWord in INFINITIVE_AUXILIARIES ||
                        (prevWord in SUBJECT_PRONOUNS && prevPrevWord in INFINITIVE_AUXILIARIES)
                val isPosPast = !isInfinitiveAfterDoOrModal && posTag in setOf("VBD", "VBN")
                val isThirdPersonSingularPast =
                    !isInfinitiveAfterDoOrModal &&
                        prevWord in THIRD_PERSON_SINGULAR_PRONOUNS &&
                        posTag in setOf(null, "VBP", "VB", "VBD")
                val isPastAuxiliary =
                    prevWord in READ_PAST_AUXILIARIES ||
                        (prevWord in ADVERB_BRIDGE && prevPrevWord in READ_PAST_AUXILIARIES)
                val isPastTimeAdverbAfter = nextWord in PAST_TIME_WORDS
                if (isPosPast || isThirdPersonSingularPast || isPastAuxiliary || isPastTimeAdverbAfter) {
                    ResolvedPronunciationEdit(
                        startChar = start,
                        endChar = end,
                        originalToken = rawToken,
                        textOverride = preserveInitialCaseIfAppropriate("red", rawToken),
                        ipaPhonemes = if (acceptsExternalPhonemes) "ɹɛd" else null,
                    )
                } else {
                    null
                }
            }
            "lead" -> {
                val isChemicalNoun = posTag == "NN" && prevWord in LEAD_SCIENCE_PREPS && nextWord !in LEAD_VERBAL_OBJECTS
                val isMetalNoun = prevWord in LEAD_METAL_MODIFIERS || nextWord in LEAD_METAL_HEAD_NOUNS
                if (isMetalNoun || isChemicalNoun) {
                    ResolvedPronunciationEdit(
                        startChar = start,
                        endChar = end,
                        originalToken = rawToken,
                        textOverride = preserveInitialCaseIfAppropriate("led", rawToken),
                        ipaPhonemes = if (acceptsExternalPhonemes) "lɛd" else null,
                    )
                } else {
                    null
                }
            }
            "live" -> {
                if (acceptsExternalPhonemes &&
                    (nextWord in LIVE_ADJECTIVE_HEAD_NOUNS || (posTag == "JJ" && prevWord in setOf("a", "the", "an")))
                ) {
                    ResolvedPronunciationEdit(
                        startChar = start,
                        endChar = end,
                        originalToken = rawToken,
                        ipaPhonemes =
                            g2pProvider.phonemize(
                                rawToken,
                                PronunciationContext(prevWord, nextWord, GrammaticalRole.NOUN_MODIFIER),
                            ),
                    )
                } else {
                    null
                }
            }
            "wound" -> {
                val isPosPastVerb =
                    posTag == "VBD" || (posTag == "VBN" && prevWord !in setOf("a", "the", "this", "that", "deep", "open", "fresh"))
                if (acceptsExternalPhonemes && (isPosPastVerb || prevWord in WOUND_PAST_SUBJECTS || nextWord in WOUND_PAST_ADVERBS)) {
                    ResolvedPronunciationEdit(
                        startChar = start,
                        endChar = end,
                        originalToken = rawToken,
                        ipaPhonemes =
                            g2pProvider.phonemize(
                                rawToken,
                                PronunciationContext(prevWord, nextWord, GrammaticalRole.PAST_PARTICIPLE),
                            ),
                    )
                } else {
                    null
                }
            }
            else -> null
        }

    private fun isCandidateForExternalG2p(token: String): Boolean {
        if (token.length < 7) return false
        return token.all { it.isLetter() }
    }

    private fun preserveInitialCaseIfAppropriate(
        hint: String,
        originalToken: String,
    ): String {
        if (hint.isEmpty() || originalToken.isEmpty()) return hint
        val firstChar = originalToken[0]
        return if (firstChar.isUpperCase() && hint[0].isLowerCase() && !hint.contains(' ')) {
            hint.replaceFirstChar { it.titlecase(Locale.US) }
        } else {
            hint
        }
    }

    companion object {
        private val TOKEN_REGEX = Regex("""[A-Za-z0-9][A-Za-z0-9\-/]*[A-Za-z0-9]|[A-Za-z]""")
        private val INFINITIVE_AUXILIARIES =
            setOf("do", "does", "did", "to", "will", "would", "can", "could", "should", "must", "may", "might")
        private val SUBJECT_PRONOUNS = setOf("i", "you", "he", "she", "it", "we", "they")
        private val THIRD_PERSON_SINGULAR_PRONOUNS = setOf("he", "she", "it", "someone", "everyone", "anyone", "nobody")
        private val PAST_TIME_WORDS = setOf("yesterday")
        private val READ_PAST_AUXILIARIES = setOf("have", "has", "had", "was", "were", "be", "been", "being", "already")
        private val ADVERB_BRIDGE = setOf("already", "just", "often", "rarely", "never", "recently", "widely", "carefully")
        private val LEAD_SCIENCE_PREPS = setOf("of", "in", "with", "from", "contains", "containing")
        private val LEAD_VERBAL_OBJECTS = setOf("to", "into", "through", "from", "toward", "towards", "out", "outside")
        private val LEAD_METAL_MODIFIERS = setOf("heavy", "molten", "toxic", "pure", "solid", "blood", "serum", "tetraethyl")
        private val LEAD_METAL_HEAD_NOUNS =
            setOf("pipe", "pipes", "paint", "poisoning", "acid", "battery", "batteries", "shield", "shielding", "solder", "oxide", "shot")
        private val LIVE_ADJECTIVE_HEAD_NOUNS =
            setOf("concert", "broadcast", "stream", "audience", "performance", "session", "wire", "ammo", "ammunition")
        private val WOUND_PAST_SUBJECTS = setOf("wire", "wires", "rope", "spring", "clock", "vine", "snake", "cable", "thread", "tape")
        private val WOUND_PAST_ADVERBS = setOf("tightly", "tight", "up", "around", "down", "through", "back")
    }
}
