package dev.entangle.app.data

/**
 * Decides whether a failed ingestion attempt is worth retrying.
 *
 * Native indexing can fail transiently when another worker holds the SQLite writer or when a
 * batch is interrupted. Permanent failures (unsupported format, encrypted PDF, empty text) must
 * not loop, so retries are capped and only recognised transient markers qualify.
 */
internal object IngestionOutcomePolicy {
    const val MAX_RETRIES: Int = 3

    private val TRANSIENT_MARKERS =
        listOf(
            "busy",
            "locked",
            "timeout",
            "timed out",
            "temporarily",
            "try again",
            "i/o error",
            "io error",
            "connection reset",
            "interrupted",
            "out of memory",
        )

    fun isTransient(error: String?): Boolean {
        val message = error?.lowercase().orEmpty()
        return message.isNotBlank() && TRANSIENT_MARKERS.any(message::contains)
    }

    fun shouldRetry(
        runAttemptCount: Int,
        error: String?,
    ): Boolean = runAttemptCount < MAX_RETRIES && isTransient(error)
}
