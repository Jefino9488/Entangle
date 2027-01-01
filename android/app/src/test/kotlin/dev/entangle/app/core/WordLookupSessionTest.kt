package dev.entangle.app.core

import dev.entangle.app.domain.WordLookupState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WordLookupSessionTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private var location: Pair<String, Int>? = "d1" to 0
    private var now = 1_000L
    private val states = mutableListOf<WordLookupState>()
    private val failures = mutableListOf<Triple<WordLookupRequest, Throwable, Long>>()
    private lateinit var session: WordLookupSession
    private val request =
        WordLookupRequest(
            lookupId = "lookup-1",
            term = "nerve",
            domain = "medical",
            bookSubject = "Anatomy",
            documentId = "d1",
            pageIndex = 0,
        )

    @Before
    fun setUp() {
        session =
            WordLookupSession(
                scope = scope,
                location = { location },
                now = { now },
                onState = { states += it },
                onFailure = { failed, error, elapsed ->
                    failures += Triple(failed, error, elapsed)
                    WordLookupState(term = failed.term, noticeRes = 1)
                },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun publishesInitialStateThenTheResult() {
        session.launch(request, WordLookupState(term = "nerve")) {
            WordLookupState(term = "nerve", headword = "nerve")
        }

        assertEquals(2, states.size)
        assertEquals("nerve", states.last().headword)
    }

    @Test
    fun resultForAnotherPageIsDropped() {
        session.launch(request, WordLookupState()) {
            location = "d1" to 1
            WordLookupState(headword = "stale")
        }

        assertEquals(1, states.size)
    }

    @Test
    fun resultForAnotherDocumentIsDropped() {
        session.launch(request, WordLookupState()) {
            location = "d2" to 0
            WordLookupState(headword = "stale")
        }

        assertEquals(1, states.size)
    }

    @Test
    fun failureIsConvertedAndTimed() {
        now = 1_000
        session.launch(request, WordLookupState()) {
            now = 1_500
            throw IllegalStateException("boom")
        }

        assertEquals(1, failures.size)
        assertEquals(500L, failures.single().third)
        assertEquals(1, states.count { it.noticeRes != null })
    }

    @Test
    fun newLaunchCancelsThePreviousLookup() {
        val gate = CompletableDeferred<Unit>()
        session.launch(request.copy(lookupId = "first"), WordLookupState()) {
            gate.await()
            WordLookupState(headword = "first")
        }
        session.launch(request.copy(lookupId = "second"), WordLookupState()) {
            WordLookupState(headword = "second")
        }
        gate.complete(Unit)

        assertEquals("second", states.last().headword)
        assertTrue(states.none { it.headword == "first" })
    }
}
