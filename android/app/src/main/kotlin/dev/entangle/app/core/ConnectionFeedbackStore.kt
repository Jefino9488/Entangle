package dev.entangle.app.core

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serializes connection writes and tracks in-flight (source, target) pairs.
 *
 * The same mutex also guards grouped-retrieval reads in the ViewModel, so keeping the lock and the
 * in-flight set here is what lets feedback writes and panel rebuilds agree on one state.
 */
internal class ConnectionFeedbackStore {
    private val mutex = Mutex()
    private val inFlight = mutableSetOf<Set<String>>()

    /** The other id of each in-flight pair that involves [passageId]. */
    fun feedbackSavingFor(passageId: String): Set<String> =
        inFlight.filter { passageId in it }.mapTo(mutableSetOf()) { (it - passageId).single() }

    fun begin(pair: Set<String>): Boolean {
        require(pair.size == 2) { "pair must contain the source and target ids" }
        return inFlight.add(pair)
    }

    fun end(pair: Set<String>) {
        inFlight.remove(pair)
    }

    suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock { block() }
}
