package dev.entangle.app.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionFeedbackStoreTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val store = ConnectionFeedbackStore()

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun aPairIsInFlightOnlyOnce() {
        val pair = setOf("s", "t")

        assertTrue(store.begin(pair))
        assertFalse(store.begin(pair))
        store.end(pair)
        assertTrue(store.begin(pair))
    }

    @Test
    fun savingIdsAreDerivedPerPassage() {
        store.begin(setOf("s1", "t1"))
        store.begin(setOf("s2", "t2"))

        assertEquals(setOf("t1"), store.feedbackSavingFor("s1"))
        assertEquals(setOf("s2"), store.feedbackSavingFor("t2"))
        assertTrue(store.feedbackSavingFor("other").isEmpty())
    }

    @Test
    fun lockSerializesConcurrentSections() {
        val gate = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        scope.launch {
            store.withLock {
                order += "first-start"
                gate.await()
                order += "first-end"
            }
        }
        scope.launch {
            store.withLock { order += "second" }
        }
        gate.complete(Unit)

        assertEquals(listOf("first-start", "first-end", "second"), order)
    }
}
