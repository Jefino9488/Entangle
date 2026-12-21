package dev.entangle.app.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JobOwnerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val owner = JobOwner(scope)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun startingAJobCancelsThePreviousOne() {
        val gate = CompletableDeferred<Unit>()
        val finished = mutableListOf<String>()
        owner.launch {
            gate.await()
            finished += "first"
        }
        owner.launch { finished += "second" }
        gate.complete(Unit)

        assertEquals(listOf("second"), finished)
    }

    @Test
    fun cancelStopsTheCurrentJob() {
        val gate = CompletableDeferred<Unit>()
        var completed = false
        owner.launch {
            gate.await()
            completed = true
        }

        owner.cancel()
        gate.complete(Unit)

        assertFalse(completed)
        assertFalse(owner.isActive)
    }

    @Test
    fun activityTracksTheCurrentJob() {
        assertFalse(owner.isActive)
        owner.launch { }
        assertFalse(owner.isActive)

        val gate = CompletableDeferred<Unit>()
        owner.launch { gate.await() }
        assertTrue(owner.isActive)
        gate.complete(Unit)
        assertFalse(owner.isActive)
    }
}
