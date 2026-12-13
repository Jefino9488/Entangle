package dev.entangle.app.telemetry

data class SpacedLetterStats(
    val pagesInspected: Int,
    val affectedPages: Int,
    val spacedRunCount: Int,
    val repairedTokenCount: Int,
    val spacedCharacterRatio: Double,
)

/**
 * Pure observational analyzer counting spaced-letter PDF extraction artifacts
 * (e.g. "c a r p a l  t u n n e l") without altering the extracted text.
 */
object SpacedLetterDetector {
    private val spacedRunRegex = Regex("(?:(?<=^)|(?<=\\s))(?:[A-Za-z] ){2,}[A-Za-z](?=$|\\s)")

    fun analyzePages(pages: List<String>): SpacedLetterStats {
        if (pages.isEmpty()) {
            return SpacedLetterStats(0, 0, 0, 0, 0.0)
        }
        var affectedPages = 0
        var runCount = 0
        var collapsedLetters = 0
        var totalLetters = 0

        for (page in pages) {
            totalLetters += page.count { it.isLetter() }
            val matches = spacedRunRegex.findAll(page).toList()
            if (matches.isNotEmpty()) {
                affectedPages += 1
                runCount += matches.size
                collapsedLetters += matches.sumOf { match -> match.value.count { it.isLetter() } }
            }
        }
        val ratio =
            if (totalLetters > 0) {
                (collapsedLetters.toDouble() / totalLetters.toDouble()).coerceIn(0.0, 1.0)
            } else {
                0.0
            }
        return SpacedLetterStats(
            pagesInspected = pages.size,
            affectedPages = affectedPages,
            spacedRunCount = runCount,
            repairedTokenCount = runCount,
            spacedCharacterRatio = ratio,
        )
    }
}
