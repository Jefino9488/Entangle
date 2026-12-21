package dev.entangle.app.core

/** A tool the model may call, described with a JSON-schema parameter object. */
internal data class ToolSpec(
    val name: String,
    val description: String,
    val parametersJson: String,
)

internal data class ToolCall(
    val id: String,
    val name: String,
    val arguments: String,
)

/** A passage returned by a tool, usable as a citation. */
internal data class EvidenceSnippet(
    val passageId: String,
    val book: String,
    val text: String,
)

internal data class ToolResult(
    val content: String,
    val snippets: List<EvidenceSnippet> = emptyList(),
) {
    val passageIds: List<String> get() = snippets.map { it.passageId }

    companion object {
        fun error(message: String): ToolResult = ToolResult("""{"error":"${message.replace("\"", "'")}"}""")
    }
}

internal data class ChatMessage(
    val role: String,
    val content: String = "",
    val toolCallId: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),
)

internal sealed interface ToolStep {
    data class Calls(
        val calls: List<ToolCall>,
    ) : ToolStep

    data class Final(
        val text: String,
    ) : ToolStep
}

/** One model turn; [allowTools] is false when the loop wants a prose answer. */
internal fun interface ToolModel {
    suspend fun next(
        messages: List<ChatMessage>,
        tools: List<ToolSpec>,
        allowTools: Boolean,
    ): ToolStep
}

/** Book scope for tool calls; empty means the whole library. */
internal data class ToolScope(
    val documentIds: List<String> = emptyList(),
    val currentDocumentId: String? = null,
)

internal interface LibraryToolbox {
    val tools: List<ToolSpec>

    suspend fun execute(
        name: String,
        arguments: Map<String, String>,
        scope: ToolScope,
    ): ToolResult

    /** Deterministic retrieval used when no model is available. */
    suspend fun evidence(
        question: String,
        scope: ToolScope,
    ): List<ToolResult>
}

internal data class ToolLoopOutcome(
    val answer: String,
    val citedPassageIds: List<String>,
    val toolCalls: Int,
    /** True when the answer was synthesized from evidence instead of written by the model. */
    val degraded: Boolean,
)

/**
 * Runs a bounded tool-calling loop.
 *
 * Validated against free OpenRouter models: small models often repeat a tool call forever or can
 * only emit tool calls. The loop therefore de-duplicates calls, caps tool rounds, and falls back
 * to a citation list built from the evidence when the model cannot finish.
 */
internal class AssistantToolLoop(
    private val model: ToolModel,
    private val toolbox: LibraryToolbox,
    private val maxToolRounds: Int = 2,
    private val parseArguments: (String) -> Map<String, String> = { emptyMap() },
) {
    suspend fun run(
        question: String,
        scope: ToolScope = ToolScope(),
    ): ToolLoopOutcome {
        val messages =
            mutableListOf(
                ChatMessage("system", SYSTEM_PROMPT),
                ChatMessage("user", question),
            )
        val seen = mutableSetOf<Pair<String, String>>()
        val evidence = mutableListOf<ToolResult>()
        var rounds = 0
        var calls = 0
        while (true) {
            val allowTools = rounds < maxToolRounds
            when (val step = model.next(messages, toolbox.tools, allowTools)) {
                is ToolStep.Final -> {
                    if (step.text.isNotBlank()) {
                        return ToolLoopOutcome(step.text.trim(), evidence.flatMap { it.passageIds }.distinct(), calls, degraded = false)
                    }
                    if (!allowTools) {
                        return ToolLoopOutcome(synthesize(evidence), evidence.flatMap { it.passageIds }.distinct(), calls, degraded = true)
                    }
                }
                is ToolStep.Calls -> {
                    if (!allowTools || step.calls.isEmpty()) {
                        return ToolLoopOutcome(synthesize(evidence), evidence.flatMap { it.passageIds }.distinct(), calls, degraded = true)
                    }
                    rounds++
                    messages += ChatMessage(role = "assistant", toolCalls = step.calls)
                    for (call in step.calls) {
                        calls++
                        val key = call.name to call.arguments
                        val result =
                            if (!seen.add(key)) {
                                ToolResult("""{"note":"already called with these arguments; use the previous result"}""")
                            } else {
                                toolbox.execute(call.name, parseArguments(call.arguments), scope)
                            }
                        evidence += result
                        messages += ChatMessage(role = "tool", content = result.content, toolCallId = call.id)
                    }
                }
            }
        }
    }

    /** Evidence-only mode: no model, just retrieval and a citation list. */
    suspend fun evidenceOnly(
        question: String,
        scope: ToolScope = ToolScope(),
    ): ToolLoopOutcome {
        val evidence = toolbox.evidence(question, scope)
        return ToolLoopOutcome(synthesize(evidence), evidence.flatMap { it.passageIds }.distinct(), 1, degraded = true)
    }

    private fun synthesize(evidence: List<ToolResult>): String =
        evidence
            .flatMap { it.snippets }
            .distinctBy { it.passageId }
            .take(MAX_SYNTHESIZED)
            .joinToString("\n") { "• ${it.book} — ${it.text} [${it.passageId}]" }

    private companion object {
        const val MAX_SYNTHESIZED = 6
        const val SYSTEM_PROMPT =
            "Answer using only tool results. Cite passage ids like [book1:p:42]. " +
                "Call a tool when you need more evidence. Never invent a passage id."
    }
}
