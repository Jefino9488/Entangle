package dev.entangle.app.tts

import java.util.Locale

internal enum class GrammaticalRole {
    UNKNOWN,
    VERB,
    NOUN_MODIFIER,
    PAST_PARTICIPLE,
}

internal data class PronunciationContext(
    val previousToken: String? = null,
    val nextToken: String? = null,
    val sentenceRole: GrammaticalRole = GrammaticalRole.UNKNOWN,
)

/**
 * Generates IPA phoneme sequences for out-of-vocabulary or context-sensitive words when the
 * target TTS engine accepts external phoneme input.
 */
internal interface G2PProvider {
    fun phonemize(
        token: String,
        context: PronunciationContext = PronunciationContext(),
    ): String?
}

/**
 * Lightweight, zero-dependency, Apache-safe rule-based English grapheme-to-phoneme provider.
 * Intended for phoneme-capable TTS backends; plain-text neural backends (Phonon / Kokoro)
 * use their native acoustic/G2P models unless overridden by [ExceptionStore].
 */
internal class RuleBasedEnglishG2PProvider : G2PProvider {
    override fun phonemize(
        token: String,
        context: PronunciationContext,
    ): String? {
        val clean = token.trim().lowercase(Locale.US)
        if (clean.length < 2 || !clean.all { it.isLetter() || it == '-' }) return null

        HETERONYM_IPA[clean]?.let { variants ->
            return when (context.sentenceRole) {
                GrammaticalRole.PAST_PARTICIPLE,
                GrammaticalRole.NOUN_MODIFIER,
                -> variants.secondary
                else -> variants.primary
            }
        }

        val sb = StringBuilder(clean.length + 4)
        var i = 0
        while (i < clean.length) {
            val rest = clean.substring(i)
            val matchedDigraph =
                DIGRAPH_RULES.firstOrNull { (pattern, _) -> rest.startsWith(pattern) }
            if (matchedDigraph != null) {
                sb.append(matchedDigraph.second)
                i += matchedDigraph.first.length
                continue
            }
            val ch = clean[i]
            val next = clean.getOrNull(i + 1)
            when (ch) {
                'c' -> sb.append(if (next != null && next in charArrayOf('e', 'i', 'y')) "s" else "k")
                'g' -> sb.append(if (next != null && next in charArrayOf('e', 'i', 'y')) "dʒ" else "ɡ")
                'x' -> sb.append(if (i == 0) "z" else "ks")
                'y' ->
                    sb.append(
                        if (i == 0) {
                            "j"
                        } else if (i == clean.lastIndex) {
                            "i"
                        } else {
                            "ɪ"
                        },
                    )
                'e' -> if (!(i == clean.lastIndex && clean.length > 2)) sb.append("ɛ")
                else -> sb.append(SINGLE_CHAR_IPA[ch] ?: "")
            }
            i++
        }
        return sb.toString().ifBlank { null }
    }

    private data class HeteronymPair(
        val primary: String,
        val secondary: String,
    )

    companion object {
        private val HETERONYM_IPA =
            mapOf(
                "read" to HeteronymPair("ɹiːd", "ɹɛd"),
                "lead" to HeteronymPair("liːd", "lɛd"),
                "live" to HeteronymPair("lɪv", "laɪv"),
                "wound" to HeteronymPair("wuːnd", "waʊnd"),
                "tear" to HeteronymPair("tɪəɹ", "tɛəɹ"),
                "row" to HeteronymPair("ɹoʊ", "ɹaʊ"),
            )

        private val DIGRAPH_RULES =
            listOf(
                "tion" to "ʃən",
                "sion" to "ʒən",
                "ph" to "f",
                "sh" to "ʃ",
                "ch" to "tʃ",
                "th" to "θ",
                "wh" to "w",
                "qu" to "kw",
                "ng" to "ŋ",
                "ck" to "k",
                "oo" to "uː",
                "ee" to "iː",
                "ea" to "iː",
                "ai" to "eɪ",
                "ay" to "eɪ",
                "oa" to "oʊ",
                "ou" to "aʊ",
                "ow" to "aʊ",
                "igh" to "aɪ",
            )

        private val SINGLE_CHAR_IPA =
            mapOf(
                'a' to "æ",
                'b' to "b",
                'd' to "d",
                'f' to "f",
                'h' to "h",
                'i' to "ɪ",
                'j' to "dʒ",
                'k' to "k",
                'l' to "l",
                'm' to "m",
                'n' to "n",
                'o' to "ɑ",
                'p' to "p",
                'r' to "ɹ",
                's' to "s",
                't' to "t",
                'u' to "ʌ",
                'v' to "v",
                'w' to "w",
                'z' to "z",
                '-' to "",
            )
    }
}
