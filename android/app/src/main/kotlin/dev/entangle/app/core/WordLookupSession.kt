package dev.entangle.app.core

import dev.entangle.app.domain.WordLookupState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Identity of a lookup request, used for telemetry and stale-result rejection. */
internal data class WordLookupRequest(
    val lookupId: String,
    val term: String,
    val domain: String,
    val bookSubject: String,
    val documentId: String,
    val pageIndex: Int,
)

/**
 * Owns the single word-lookup job.
 *
 * A result is published only while the reader is still on the document and page that started the
 * lookup, so a slow dictionary query cannot overwrite the state of a page the reader moved to.
 * Failures are converted by [onFailure], which also owns telemetry.
 */
internal class WordLookupSession(
    private val scope: CoroutineScope,
    private val location: () -> Pair<String, Int>?,
    private val now: () -> Long,
    private val onState: (WordLookupState) -> Unit,
    private val onFailure: (WordLookupRequest, Throwable, Long) -> WordLookupState,
) {
    private var job: Job? = null

    fun launch(
        request: WordLookupRequest,
        initial: WordLookupState,
        load: suspend () -> WordLookupState,
    ) {
        cancel()
        onState(initial)
        val startedMs = now()
        job =
            scope.launch {
                val result =
                    try {
                        load()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        onFailure(request, error, now() - startedMs)
                    }
                currentCoroutineContext().ensureActive()
                val current = location()
                if (current?.first == request.documentId && current.second == request.pageIndex) {
                    onState(result)
                }
            }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}
