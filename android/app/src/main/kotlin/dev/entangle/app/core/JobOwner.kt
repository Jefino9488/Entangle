package dev.entangle.app.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Owns the single job for one domain of ViewModel work.
 *
 * Several domains previously shared loose `var job: Job?` fields that were cancelled from many
 * unrelated flows. Routing every start/cancel through one owner keeps the cancellation semantics
 * explicit and testable, and is the prerequisite for splitting a domain into its own class.
 */
internal class JobOwner(
    private val scope: CoroutineScope,
) {
    private var job: Job? = null

    val isActive: Boolean get() = job?.isActive == true

    /** Cancels the previous job and starts [block]. */
    fun launch(block: suspend CoroutineScope.() -> Unit): Job {
        job?.cancel()
        return scope.launch(block = block).also { job = it }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}
