package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.AiChatMessage
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.AiRole
import kotlin.coroutines.cancellation.CancellationException

/** Raised when a provider endpoint rejects the `tools` parameter so the loop can gracefully fall back once. */
class UnsupportedToolsException(message: String) : Exception(message)

sealed interface AgentTurnMessage {
    data class User(val text: String) : AgentTurnMessage
    data class Assistant(
        val text: String = "",
        val toolCalls: List<AgentToolCall> = emptyList(),
    ) : AgentTurnMessage

    data class ToolResult(
        val callId: String,
        val toolName: String,
        val content: String,
        val isError: Boolean = false,
    ) : AgentTurnMessage
}

data class AgentTurnRequest(
    val systemPrompt: String,
    val messages: List<AgentTurnMessage>,
    val tools: List<AgentToolDefinition>,
)

data class AgentTurnResponse(
    val text: String,
    val toolCalls: List<AgentToolCall> = emptyList(),
    val finishReason: String = "stop",
    val usage: AiTokenUsage? = null,
)

/**
 * Pluggable agent turn transport.
 * Implemented natively by Android/iOS HTTP SSE clients, and extensible for future
 * external Codex/Claude CLI or MCP bridge adapters.
 */
interface AgentTurnTransport {
    val supportsNativeTools: Boolean get() = true
    suspend fun streamTurn(
        config: AiProviderConfig,
        turn: AgentTurnRequest,
        onTextDelta: suspend (String) -> Unit,
    ): AgentTurnResponse
}

/** Platform sandbox executor for registered reading tools. */
interface AgentToolExecutor {
    suspend fun execute(call: AgentToolCall): AgentToolResult
}

data class AgentLoopResult(
    val finalText: String,
    val usage: AiTokenUsage,
    val steps: Int,
    val toolTraces: List<AgentToolTrace>,
    val proposals: List<AgentActionProposal>,
    val citations: List<AiCitation>,
    val fellBackWithoutTools: Boolean = false,
)

/**
 * Claude Code / Codex style multi-step tool-calling agent loop (pure KMP).
 *
 * Guarantees:
 * - Bounded step count (default 5) and bounded tool output size (6000 chars)
 * - Duplicate tool-call loop prevention
 * - Graceful single fallback to plain chat when a model rejects native tool schemas
 * - Zero silent persistent mutations (all write-capable tools only return explicit proposals)
 */
class ReadingAgentLoop(
    private val transport: AgentTurnTransport,
    private val toolExecutor: AgentToolExecutor,
    private val maxSteps: Int = DEFAULT_MAX_STEPS,
    private val maxToolOutputChars: Int = DEFAULT_MAX_TOOL_OUTPUT_CHARS,
) {
    init {
        require(maxSteps in 1..10) { "Agent loop maxSteps must be in 1..10" }
        require(maxToolOutputChars in 500..20_000) { "Invalid maxToolOutputChars" }
    }

    suspend fun run(
        config: AiProviderConfig,
        systemPrompt: String,
        history: List<AiChatMessage>,
        userPrompt: String,
        tools: List<AgentToolDefinition>,
        preferChinese: Boolean = true,
        onEvent: suspend (AiResponseEvent) -> Unit = {},
        onTextDelta: suspend (String) -> Unit = {},
    ): AgentLoopResult {
        val conversation = mutableListOf<AgentTurnMessage>()
        history.filter { !it.isError && it.content.isNotBlank() }.forEach { msg ->
            when (msg.role) {
                AiRole.USER -> conversation += AgentTurnMessage.User(msg.content)
                AiRole.ASSISTANT -> conversation += AgentTurnMessage.Assistant(msg.textForHistory())
                AiRole.SYSTEM -> Unit
            }
        }
        conversation += AgentTurnMessage.User(userPrompt)

        val traces = mutableListOf<AgentToolTrace>()
        val proposals = mutableListOf<AgentActionProposal>()
        val citations = mutableListOf<AiCitation>()
        val seenCalls = mutableSetOf<String>()
        val finalAnswer = StringBuilder()

        var totalInput = 0L
        var totalOutput = 0L
        var anyEstimated = false
        var steps = 0
        var activeTools = if (transport.supportsNativeTools) tools else emptyList()
        var fellBack = false

        while (steps < maxSteps) {
            steps++
            onEvent(AiResponseEvent.Status(AiExecutionStage.GENERATING))
            val turnBuffer = StringBuilder()
            val response = try {
                transport.streamTurn(
                    config = config,
                    turn = AgentTurnRequest(systemPrompt, conversation.toList(), activeTools),
                ) { delta ->
                    turnBuffer.append(delta)
                    onTextDelta(delta)
                    onEvent(AiResponseEvent.TextDelta(delta))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: UnsupportedToolsException) {
                if (activeTools.isEmpty() || turnBuffer.isNotEmpty()) throw UnsupportedToolsException("Tools unsupported after partial output")
                // Smooth fallback: retry this step once without tool declarations.
                activeTools = emptyList()
                fellBack = true
                transport.streamTurn(
                    config = config,
                    turn = AgentTurnRequest(systemPrompt, conversation.toList(), emptyList()),
                ) { delta ->
                    turnBuffer.append(delta)
                    onTextDelta(delta)
                    onEvent(AiResponseEvent.TextDelta(delta))
                }
            }

            val stepUsage = response.usage ?: AiTokenTracker.estimate(
                systemPrompt + conversation.joinToString("\n") { it.estimateText() },
                response.text + response.toolCalls.joinToString { "${it.toolName}:${it.argumentsJson}" },
            )
            totalInput += stepUsage.input
            totalOutput += stepUsage.output
            if (stepUsage.estimated) anyEstimated = true

            val stepText = response.text.ifEmpty { turnBuffer.toString() }
            if (stepText.isNotEmpty()) {
                if (finalAnswer.isNotEmpty() && !finalAnswer.endsWith("\n")) finalAnswer.append("\n\n")
                finalAnswer.append(stepText)
            }

            val calls = response.toolCalls
            if (calls.isEmpty() || activeTools.isEmpty()) {
                return AgentLoopResult(
                    finalText = finalAnswer.toString(),
                    usage = AiTokenUsage(totalInput, totalOutput, anyEstimated),
                    steps = steps,
                    toolTraces = traces.toList(),
                    proposals = proposals.toList(),
                    citations = citations.distinctBy { it.id },
                    fellBackWithoutTools = fellBack,
                )
            }

            conversation += AgentTurnMessage.Assistant(stepText, calls)

            // If we hit the final step, stop executing more tools and ask for a concise answer next or return.
            val allowedNames = activeTools.map { it.name }.toSet()
            for (call in calls) {
                val label = toolDisplayLabel(call.toolName, preferChinese)
                onEvent(AiResponseEvent.ToolCallStarted(call.callId, call.toolName, label))
                val signature = "${call.toolName}::${call.argumentsJson.trim()}"
                val result = when {
                    call.toolName !in allowedNames -> AgentToolResult(
                        callId = call.callId,
                        toolName = call.toolName,
                        content = "Tool '${call.toolName}' is not available in this session.",
                        isError = true,
                        displaySummary = if (preferChinese) "工具不可用" else "Tool unavailable",
                    )
                    !seenCalls.add(signature) -> AgentToolResult(
                        callId = call.callId,
                        toolName = call.toolName,
                        content = "Duplicate tool call skipped; the same result is already in context. Please synthesize your answer now.",
                        isError = false,
                        displaySummary = if (preferChinese) "已复用前序结果" else "Reused previous result",
                    )
                    else -> try {
                        toolExecutor.execute(call)
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: Exception) {
                        AgentToolResult(
                            callId = call.callId,
                            toolName = call.toolName,
                            content = "Tool execution failed: ${failure.message ?: "unknown error"}",
                            isError = true,
                            displaySummary = if (preferChinese) "执行失败" else "Execution failed",
                        )
                    }
                }

                val boundedContent = result.content.take(maxToolOutputChars)
                val summary = result.displaySummary.ifBlank {
                    if (result.isError) (if (preferChinese) "执行出错" else "Failed")
                    else (if (preferChinese) "已完成" else "Done")
                }
                traces += AgentToolTrace(
                    callId = call.callId,
                    toolName = call.toolName,
                    label = label,
                    summary = summary,
                    isError = result.isError,
                    completed = true,
                )
                onEvent(AiResponseEvent.ToolCallCompleted(call.callId, call.toolName, summary, result.isError))

                result.citations.forEach { citation ->
                    if (citations.none { it.id == citation.id }) {
                        citations += citation
                        onEvent(AiResponseEvent.Citation(citation))
                    }
                }
                result.proposal?.let { proposal ->
                    proposals += proposal
                    onEvent(AiResponseEvent.ProposalReady(proposal))
                }

                conversation += AgentTurnMessage.ToolResult(
                    callId = call.callId,
                    toolName = call.toolName,
                    content = boundedContent,
                    isError = result.isError,
                )
            }

            if (stepText.isNotEmpty() && calls.isNotEmpty()) {
                // Separate intermediate narration from the next streamed turn cleanly.
                onTextDelta("\n\n")
                onEvent(AiResponseEvent.TextDelta("\n\n"))
            }
        }

        // Max steps reached: force one final no-tool synthesis turn so the user always gets a coherent answer.
        onEvent(AiResponseEvent.Status(AiExecutionStage.GENERATING))
        val closingBuffer = StringBuilder()
        val closing = transport.streamTurn(
            config = config,
            turn = AgentTurnRequest(
                systemPrompt = systemPrompt,
                messages = conversation + AgentTurnMessage.User(
                    if (preferChinese) "请基于以上已获取的工具结果，直接给出清晰简洁的最终回答。"
                    else "Based on the tool results above, provide a clear and concise final answer now.",
                ),
                tools = emptyList(),
            ),
        ) { delta ->
            closingBuffer.append(delta)
            onTextDelta(delta)
            onEvent(AiResponseEvent.TextDelta(delta))
        }
        val closingUsage = closing.usage ?: AiTokenTracker.estimate(systemPrompt, closing.text)
        totalInput += closingUsage.input
        totalOutput += closingUsage.output
        if (closingUsage.estimated) anyEstimated = true
        val closingText = closing.text.ifEmpty { closingBuffer.toString() }
        if (closingText.isNotEmpty()) {
            if (finalAnswer.isNotEmpty() && !finalAnswer.endsWith("\n")) finalAnswer.append("\n\n")
            finalAnswer.append(closingText)
        }
        return AgentLoopResult(
            finalText = finalAnswer.toString(),
            usage = AiTokenUsage(totalInput, totalOutput, anyEstimated),
            steps = steps + 1,
            toolTraces = traces.toList(),
            proposals = proposals.toList(),
            citations = citations.distinctBy { it.id },
            fellBackWithoutTools = fellBack,
        )
    }

    companion object {
        const val DEFAULT_MAX_STEPS = 5
        const val DEFAULT_MAX_TOOL_OUTPUT_CHARS = 6_000

        fun toolDisplayLabel(toolName: String, preferChinese: Boolean): String = when (toolName) {
            ReadingAgentToolCatalog.TOOL_GET_CONTEXT -> if (preferChinese) "读取阅读现场" else "Reading context"
            ReadingAgentToolCatalog.TOOL_READ_CHAPTER -> if (preferChinese) "读取已读章节" else "Reading chapter slice"
            ReadingAgentToolCatalog.TOOL_SEARCH_BOOK -> if (preferChinese) "检索本书原文" else "Searching book"
            ReadingAgentToolCatalog.TOOL_READ_MEMORY -> if (preferChinese) "查询本地记忆" else "Reading local memory"
            ReadingAgentToolCatalog.TOOL_SEARCH_NOTES -> if (preferChinese) "检索我的笔记" else "Searching notes"
            ReadingAgentToolCatalog.TOOL_PROPOSE_MEMORY -> if (preferChinese) "生成记忆更新提议" else "Drafting memory update"
            ReadingAgentToolCatalog.TOOL_PROPOSE_NOTE -> if (preferChinese) "生成笔记保存提议" else "Drafting note save"
            ReadingAgentToolCatalog.TOOL_GENERATE_QUIZ -> if (preferChinese) "生成章节自测" else "Building chapter quiz"
            ReadingAgentToolCatalog.TOOL_PROPOSE_ORGANIZE -> if (preferChinese) "规划整理范围" else "Planning organization"
            else -> toolName
        }

        private fun AiChatMessage.textForHistory(): String = content.take(4000)

        private fun AgentTurnMessage.estimateText(): String = when (this) {
            is AgentTurnMessage.User -> text
            is AgentTurnMessage.Assistant -> text + toolCalls.joinToString { it.argumentsJson }
            is AgentTurnMessage.ToolResult -> content
        }
    }
}
