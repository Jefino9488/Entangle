package dev.entangle.app.data

/**
 * Backoff for Drive HTTP retries.
 *
 * `GoogleDriveClient.request` is deliberately synchronous (`HttpURLConnection`) and runs on IO
 * dispatchers, so it sleeps rather than suspends; this policy keeps the timing rules testable.
 */
internal object DriveRetryPolicy {
    const val BASE_DELAY_MS: Long = 250L
    const val JITTER_MS: Long = 250L
    private const val MAX_EXPONENT: Int = 6

    /** Exponential backoff with jitter, never shorter than the server's `Retry-After`. */
    fun delayMs(
        retryIndex: Int,
        retryAfterMs: Long,
        jitterMs: Long,
    ): Long =
        maxOf(
            retryAfterMs,
            (BASE_DELAY_MS shl retryIndex.coerceIn(0, MAX_EXPONENT)) + jitterMs.coerceAtLeast(0L),
        )
}
