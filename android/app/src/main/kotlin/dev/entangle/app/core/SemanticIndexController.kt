package dev.entangle.app.core

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Runs one semantic-index action at a time: busy guard, error clearing, progress refresh and
 * busy/error reset. Errors are kept as text because they can come from the native layer.
 */
internal class SemanticIndexController(
    private val scope: CoroutineScope,
    private val importModelAction: suspend (Uri) -> Unit,
    private val removeModelAction: suspend () -> Unit,
    private val startIndexAction: suspend () -> Unit,
    private val pauseIndexAction: suspend () -> Unit,
    private val isBusy: () -> Boolean,
    private val setBusy: (Boolean) -> Unit,
    private val setError: (String?) -> Unit,
    private val refreshProgress: suspend () -> Unit,
    private val failureFallback: () -> String,
) {
    fun importModel(uri: Uri) = run { importModelAction(uri) }

    fun removeModel() = run { removeModelAction() }

    fun startIndex() = run { startIndexAction() }

    fun pauseIndex() = run { pauseIndexAction() }

    private fun run(action: suspend () -> Unit) {
        if (isBusy()) return
        setBusy(true)
        setError(null)
        scope.launch {
            try {
                action()
                refreshProgress()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                setError(error.message ?: failureFallback())
            } finally {
                setBusy(false)
            }
        }
    }
}
