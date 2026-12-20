package dev.entangle.app.ui

import dev.entangle.app.domain.DocumentFormats

internal object EntangleFormatting {
    private val noisePrefixRegex =
        Regex("^(?:dokumen\\.pub|pdfcoffee\\.com|libgen\\.[a-z]+|z-lib\\.org|oceanofpdf\\.com)[_-]+", RegexOption.IGNORE_CASE)
    private val extensionRegex = DocumentFormats.extensionPattern()
    private val minorWords = setOf("of", "and", "in", "for", "the", "to", "on", "by", "with", "at", "from", "a", "an")
    private val preserveAcronyms = setOf("bd", "dm", "ent", "ecg", "eeg", "mri", "ct", "dna", "rna", "cns", "icu", "who")

    /**
     * Converts filename-derived document titles (e.g. `dokumen.pub_essentials-of-medical-pharmacology.pdf`)
     * into readable editorial titles for UI display without modifying underlying library records.
     */
    fun readableBookTitle(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "Untitled book"
        val withoutExt = extensionRegex.replace(trimmed, "")
        val withoutNoise = noisePrefixRegex.replace(withoutExt, "")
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
                    lower in preserveAcronyms -> lower.uppercase()
                    index > 0 && lower in minorWords -> lower
                    token.length in 2..4 && token.all { it.isUpperCase() } -> token
                    else -> lower.replaceFirstChar { ch -> ch.titlecase() }
                }
            }.joinToString(" ")
    }
}
