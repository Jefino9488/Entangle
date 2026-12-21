package dev.entangle.app.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingPositionWriterTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val writes = mutableListOf<Triple<String, Int, Int>>()
    private var gate: CompletableDeferred<Unit>? = null

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun writer() =
        ReadingPositionWriter(scope) { documentId, pageIndex, scrollOffset ->
            gate?.await()
            writes += Triple(documentId, pageIndex, scrollOffset)
        }

    @Test
    fun writesAreSerializedInSubmissionOrder() {
        gate = CompletableDeferred()
        val writer = writer()
        writer.save("d1", 1, 0)
        writer.save("d1", 2, 10)
        gate?.complete(Unit)

        assertEquals(listOf(Triple("d1", 1, 0), Triple("d1", 2, 10)), writes)
    }

    @Test
    fun aWriteStillRunsWithoutContention() {
        writer().save("d1", 3, 30)

        assertEquals(listOf(Triple("d1", 3, 30)), writes)
    }
}
