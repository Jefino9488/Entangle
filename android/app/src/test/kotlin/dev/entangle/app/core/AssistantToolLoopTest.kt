package dev.entangle.app.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantToolLoopTest {
    private val toolbox = FakeToolbox()

    @Test
    fun aToolRoundFeedsItsResultBack() =
        runBlocking {
            val model =
                ScriptedModel(
                    ToolStep.Calls(listOf(ToolCall("1", "search_library", """{"query":"nerve"}"""))),
                    ToolStep.Final("Nerve evidence [p1]."),
                )

            val outcome = AssistantToolLoop(model, toolbox).run("question")

            assertEquals("Nerve evidence [p1].", outcome.answer)
            assertEquals(listOf("p1"), outcome.citedPassageIds)
            assertEquals(1, outcome.toolCalls)
            assertFalse(outcome.degraded)
            assertTrue(model.seenMessages.any { message -> message.role == "tool" && message.toolCallId == "1" })
        }

    @Test
    fun aRepeatedCallIsNotExecutedTwice() =
        runBlocking {
            val call = ToolCall("1", "search_library", """{"query":"nerve"}""")
            val model = ScriptedModel(ToolStep.Calls(listOf(call)), ToolStep.Calls(listOf(call)), ToolStep.Final("done"))

            AssistantToolLoop(model, toolbox).run("question")

            assertEquals(1, toolbox.executions)
        }

    @Test
    fun theRoundCapForcesASynthesizedAnswer() =
        runBlocking {
            val call = ToolCall("1", "search_library", """{"query":"nerve"}""")
            val model = ScriptedModel(ToolStep.Calls(listOf(call)), ToolStep.Calls(listOf(call)), ToolStep.Calls(listOf(call)))

            val outcome = AssistantToolLoop(model, toolbox, maxToolRounds = 2).run("question")

            assertTrue(outcome.degraded)
            assertTrue(outcome.answer.contains("[p1]"))
            assertEquals(listOf(true, true, false), model.allowTools.take(3))
        }

    @Test
    fun aBlankFinalWithoutToolsFallsBackToEvidence() =
        runBlocking {
            val call = ToolCall("1", "search_library", """{"query":"nerve"}""")
            val model = ScriptedModel(ToolStep.Calls(listOf(call)), ToolStep.Final(""), ToolStep.Final(""))

            val outcome = AssistantToolLoop(model, toolbox, maxToolRounds = 1).run("question")

            assertTrue(outcome.degraded)
            assertTrue(outcome.answer.contains("[p1]"))
        }

    @Test
    fun evidenceOnlyModeNeedsNoModel() =
        runBlocking {
            val outcome = AssistantToolLoop(ScriptedModel(), toolbox).evidenceOnly("radial nerve")

            assertTrue(outcome.degraded)
            assertTrue(outcome.answer.contains("[p1]"))
            assertEquals(listOf("p1"), outcome.citedPassageIds)
            assertEquals(1, outcome.toolCalls)
        }

    private class ScriptedModel(
        vararg steps: ToolStep,
    ) : ToolModel {
        private val queue = ArrayDeque(steps.toList())
        val seenMessages = mutableListOf<ChatMessage>()
        val allowTools = mutableListOf<Boolean>()

        override suspend fun next(
            messages: List<ChatMessage>,
            tools: List<ToolSpec>,
            allowTools: Boolean,
        ): ToolStep {
            seenMessages.clear()
            seenMessages += messages
            this.allowTools += allowTools
            return queue.removeFirstOrNull() ?: ToolStep.Final("")
        }
    }

    private class FakeToolbox : LibraryToolbox {
        override val tools = listOf(ToolSpec("search_library", "Search books", """{"type":"object"}"""))
        var executions = 0

        override suspend fun execute(
            name: String,
            arguments: Map<String, String>,
            scope: ToolScope,
        ): ToolResult {
            executions++
            return ToolResult(
                content = """{"passage_ids":["p1"]}""",
                snippets = listOf(EvidenceSnippet("p1", "Anatomy", "The radial nerve arises here.")),
            )
        }

        override suspend fun evidence(
            question: String,
            scope: ToolScope,
        ): List<ToolResult> =
            listOf(ToolResult("""{"passage_ids":["p1"]}""", listOf(EvidenceSnippet("p1", "Anatomy", "The radial nerve arises here."))))
    }
}
