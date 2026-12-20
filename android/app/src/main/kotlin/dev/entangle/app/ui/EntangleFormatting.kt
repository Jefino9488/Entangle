package dev.entangle.app.ui

import dev.entangle.app.domain.DocumentFormats

/**
 * Rules for turning filename-derived titles into editorial titles.
 *
 * The defaults cover known download-source prefixes and common medical acronyms, but callers can
 * supply their own lists instead of editing the formatter.
 */
internal data class BookTitleRules(
    val noisePrefixes: List<String> =
        listOf("dokumen\\.pub", "pdfcoffee\\.com", "libgen\\.[a-z]+", "z-lib\\.org", "oceanofpdf\\.com"),
    val minorWords: Set<String> = setOf("of", "and", "in", "for", "the", "to", "on", "by", "with", "at", "from", "a", "an"),
    val preserveAcronyms: Set<String> = setOf("bd", "dm", "ent", "ecg", "eeg", "mri", "ct", "dna", "rna", "cns", "icu", "who"),
    val extensionPattern: Regex = DocumentFormats.extensionPattern(),
) {
    internal val noisePrefixRegex: Regex by lazy {
        Regex("^(?:${noisePrefixes.joinToString("|")})[_-]+", RegexOption.IGNORE_CASE)
    }
}

internal object EntangleFormatting {
    private val defaultRules = BookTitleRules()

    /**
     * Converts filename-derived document titles (e.g. `dokumen.pub_essentials-of-medical-pharmacology.pdf`)
     * into readable editorial titles for UI display without modifying underlying library records.
     */
    fun readableBookTitle(
        raw: String,
        rules: BookTitleRules = defaultRules,
    ): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "Untitled book"
        val withoutExt = rules.extensionPattern.replace(trimmed, "")
        val withoutNoise = rules.noisePrefixRegex.replace(withoutExt, "")
        val spaced =
            withoutNoise
                .replace('_', ' ')
                .replace('-', ' ')
                .replace(Regex("\\s+"), " ")
                .trim()
        if (spaced.isEmpty()) return trimmed

        // Already mixed-case prose with spaces -> normalize multiple spaces cleanly
        val hasMixedCaseSpaces = withoutNoise.contains(' ') && spaced.any { it.isUpperCase() } && spaced.any { it.isLowerCase() }
        if (hasMixedCaseSpaces) return spaced

        val tokens = spaced.split(' ')
        return tokens
            .mapIndexed { index, token ->
                val lower = token.lowercase()
                when {
                    lower in rules.preserveAcronyms -> lower.uppercase()
                    index > 0 && lower in rules.minorWords -> lower
                    token.length in 2..4 && token.all { it.isUpperCase() } -> token
                    else -> lower.replaceFirstChar { ch -> ch.titlecase() }
                }
            }.joinToString(" ")
    }
}
