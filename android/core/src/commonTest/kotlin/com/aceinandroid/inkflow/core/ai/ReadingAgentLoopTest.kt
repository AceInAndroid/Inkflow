package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.AiProviderConfig
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.*

class ReadingAgentLoopTest {
    private val config = AiProviderConfig(apiKey = "test-key")

    private fun <T> runSuspend(block: suspend () -> T): T {
        var outcome: Result<T>? = null
        block.startCoroutine(object : Continuation<T> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<T>) { outcome = result }
        })
        return checkNotNull(outcome).getOrThrow()
    }

    @Test
    fun multiStepToolLoopCollectsTracesCitationsAndProposals() {
        var turnIndex = 0
        val events = mutableListOf<AiResponseEvent>()
        val streamed = StringBuilder()
        val sampleCitation = AiCitation(
            id = "src.ch1.10",
            bookId = 7L,
            source = BookMaterialSource("ch1.xhtml", "Chapter 1", "", "Key quote", 0.2, 0, 120),
        )
        val sampleProposal = AgentActionProposal.MemoryUpdate(
            id = "prop-1",
            scope = MemoryTargetScope.BOOK,
            section = BookMemorySection.CHARACTERS,
            title = "Character Note",
            summary = "Add character introduction",
            markdown = "- Alice: Protagonist",
        )
        val transport = object : AgentTurnTransport {
            override suspend fun streamTurn(
                config: AiProviderConfig,
                turn: AgentTurnRequest,
                onTextDelta: suspend (String) -> Unit,
            ): AgentTurnResponse {
                turnIndex++
                return when (turnIndex) {
                    1 -> AgentTurnResponse(
                        text = "",
                        toolCalls = listOf(AgentToolCall("c1", ReadingAgentToolCatalog.TOOL_SEARCH_BOOK, """{"query":"Alice"}""")),
                        finishReason = "tool_calls",
                        usage = AiTokenUsage(100, 25),
                    )
                    2 -> AgentTurnResponse(
                        text = "",
                        toolCalls = listOf(AgentToolCall("c2", ReadingAgentToolCatalog.TOOL_PROPOSE_MEMORY, """{"scope":"book","section":"characters"}""")),
                        finishReason = "tool_calls",
                        usage = AiTokenUsage(150, 30),
                    )
                    else -> {
                        onTextDelta("Alice appears in Chapter 1 [[source:src.ch1.10]].")
                        AgentTurnResponse(
                            text = "Alice appears in Chapter 1 [[source:src.ch1.10]].",
                            finishReason = "stop",
                            usage = AiTokenUsage(180, 40),
                        )
                    }
                }
            }
        }
        val executor = object : AgentToolExecutor {
            override suspend fun execute(call: AgentToolCall): AgentToolResult = when (call.toolName) {
                ReadingAgentToolCatalog.TOOL_SEARCH_BOOK -> AgentToolResult(
                    callId = call.callId,
                    toolName = call.toolName,
                    content = "Matched Chapter 1: Key quote [[source:src.ch1.10]]",
                    displaySummary = "Matched 1 passage",
                    citations = listOf(sampleCitation),
                )
                ReadingAgentToolCatalog.TOOL_PROPOSE_MEMORY -> AgentToolResult(
                    callId = call.callId,
                    toolName = call.toolName,
                    content = "Memory update proposal prepared for confirmation.",
                    displaySummary = "Drafted character memory",
                    proposal = sampleProposal,
                )
                else -> error("Unexpected tool: ${call.toolName}")
            }
        }

        val result = runSuspend {
            ReadingAgentLoop(transport, executor).run(
                config = config,
                systemPrompt = "System",
                history = emptyList(),
                userPrompt = "Who is Alice?",
                tools = ReadingAgentToolCatalog.defaultTools,
                preferChinese = false,
                onEvent = { events += it },
                onTextDelta = { streamed.append(it) },
            )
        }

        assertEquals(3, result.steps)
        assertEquals(2, result.toolTraces.size)
        assertEquals(listOf(sampleCitation), result.citations)
        assertEquals(listOf(sampleProposal), result.proposals)
        assertEquals(AiTokenUsage(430, 95, false), result.usage)
        assertTrue(streamed.toString().contains("Alice appears in Chapter 1"))
        assertTrue(events.any { it is AiResponseEvent.ToolCallStarted && it.callId == "c1" })
        assertTrue(events.any { it is AiResponseEvent.ToolCallCompleted && it.callId == "c2" })
        assertTrue(events.any { it is AiResponseEvent.ProposalReady })
        assertFalse(result.fellBackWithoutTools)
    }

    @Test
    fun duplicateToolCallIsDeduplicatedAndErrorsRecoverGracefully() {
        var turnIndex = 0
        var executions = 0
        val transport = object : AgentTurnTransport {
            override suspend fun streamTurn(
                config: AiProviderConfig,
                turn: AgentTurnRequest,
                onTextDelta: suspend (String) -> Unit,
            ): AgentTurnResponse {
                turnIndex++
                return when (turnIndex) {
                    1 -> AgentTurnResponse(
                        text = "",
                        toolCalls = listOf(AgentToolCall("c1", ReadingAgentToolCatalog.TOOL_SEARCH_BOOK, """{"query":"X"}""")),
                    )
                    2 -> AgentTurnResponse(
                        text = "",
                        toolCalls = listOf(
                            AgentToolCall("c2", ReadingAgentToolCatalog.TOOL_SEARCH_BOOK, """{"query":"X"}"""),
                            AgentToolCall("c3", "unknown_tool", "{}"),
                        ),
                    )
                    else -> {
                        onTextDelta("Final synthesis")
                        AgentTurnResponse(text = "Final synthesis")
                    }
                }
            }
        }
        val executor = object : AgentToolExecutor {
            override suspend fun execute(call: AgentToolCall): AgentToolResult {
                executions++
                return AgentToolResult(call.callId, call.toolName, "x".repeat(8000))
            }
        }

        val result = runSuspend {
            ReadingAgentLoop(transport, executor, maxToolOutputChars = 600).run(
                config = config,
                systemPrompt = "System",
                history = emptyList(),
                userPrompt = "Find X",
                tools = ReadingAgentToolCatalog.defaultTools,
            )
        }

        assertEquals(1, executions)
        assertEquals(3, result.toolTraces.size)
        assertTrue(result.toolTraces.last().isError)
        assertEquals("Final synthesis", result.finalText)
    }

    @Test
    fun unsupportedToolsFallsBackOnceWithoutDuplicateOutput() {
        var attempts = 0
        val transport = object : AgentTurnTransport {
            override suspend fun streamTurn(
                config: AiProviderConfig,
                turn: AgentTurnRequest,
                onTextDelta: suspend (String) -> Unit,
            ): AgentTurnResponse {
                attempts++
                if (turn.tools.isNotEmpty()) throw UnsupportedToolsException("Model does not support tools")
                onTextDelta("Plain fallback answer")
                return AgentTurnResponse(text = "Plain fallback answer")
            }
        }
        val executor = object : AgentToolExecutor {
            override suspend fun execute(call: AgentToolCall): AgentToolResult = error("Should not run tools")
        }

        val result = runSuspend {
            ReadingAgentLoop(transport, executor).run(
                config = config,
                systemPrompt = "System",
                history = emptyList(),
                userPrompt = "Explain",
                tools = ReadingAgentToolCatalog.defaultTools,
            )
        }

        assertEquals(2, attempts)
        assertTrue(result.fellBackWithoutTools)
        assertEquals("Plain fallback answer", result.finalText)
    }

    @Test
    fun mcpToolSchemaExportContainsAllRegisteredTools() {
        val json = ReadingAgentToolCatalog.toMcpToolsListJson()
        assertTrue(json.contains("\"tools\":["))
        assertTrue(json.contains(ReadingAgentToolCatalog.TOOL_SEARCH_BOOK))
        assertTrue(json.contains(ReadingAgentToolCatalog.TOOL_PROPOSE_MEMORY))
        assertTrue(json.contains(ReadingAgentToolCatalog.TOOL_GENERATE_QUIZ))
    }
}
