package dev.entangle.app.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticIndexControllerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val store = FakeStore()
    private var busy = false
    private var error: String? = null
    private var refreshes = 0
    private val controller =
        SemanticIndexController(
            scope = scope,
            importModelAction = { record("import") },
            removeModelAction = { record("remove") },
            startIndexAction = { record("start") },
            pauseIndexAction = { record("pause") },
            isBusy = { busy },
            setBusy = { busy = it },
            setError = { error = it },
            refreshProgress = { refreshes++ },
            failureFallback = { "fallback" },
        )

    private fun record(action: String) {
        store.actions += action
        store.failure?.let { throw it }
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun successRefreshesAndClearsBusy() {
        controller.startIndex()

        assertEquals(listOf("start"), store.actions)
        assertEquals(1, refreshes)
        assertFalse(busy)
        assertNull(error)
    }

    @Test
    fun busyStateShortCircuits() {
        busy = true

        controller.pauseIndex()

        assertTrue(store.actions.isEmpty())
        assertTrue(busy)
    }

    @Test
    fun failureKeepsTheMessage() {
        store.failure = IllegalStateException("index corrupt")

        controller.removeModel()

        assertEquals("index corrupt", error)
        assertFalse(busy)
    }

    @Test
    fun failureWithoutAMessageUsesTheFallback() {
        store.failure = IllegalStateException()

        controller.removeModel()

        assertEquals("fallback", error)
    }

    private class FakeStore {
        val actions = mutableListOf<String>()
        var failure: Exception? = null
    }
}
