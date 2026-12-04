package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.ai.AiSessionRepository
import com.aceinandroid.inkflow.ai.McpToolSchemaExporter
import com.aceinandroid.inkflow.ai.NativeAiClient
import com.aceinandroid.inkflow.core.AiChatMessage
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.AiProviderType
import com.aceinandroid.inkflow.core.AiRole
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class NativeAiClientToolStreamingTest {

    private fun withLocalHttpServer(
        statusLine: String = "HTTP/1.1 200 OK",
        contentType: String = "text/event-stream",
        body: String,
        block: (url: String, capturedBody: AtomicReference<String>) -> Unit,
    ) {
        val captured = AtomicReference("")
        ServerSocket(0).use { server ->
            val worker = thread(start = true) {
                server.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                    var contentLength = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", ignoreCase = true)) {
                            contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                        }
                    }
                    if (contentLength > 0) {
                        val chars = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = reader.read(chars, read, contentLength - read)
                            if (n < 0) break
                            read += n
                        }
                        captured.set(String(chars, 0, read))
                    }
                    val payloadBytes = body.toByteArray(Charsets.UTF_8)
                    val response = "$statusLine\r\nContent-Type: $contentType\r\nContent-Length: ${payloadBytes.size}\r\nConnection: close\r\n\r\n"
                    val out = socket.getOutputStream()
                    out.write(response.toByteArray(Charsets.UTF_8))
                    out.write(payloadBytes)
                    out.flush()
                }
            }
            block("http://127.0.0.1:${server.localPort}", captured)
            worker.join(3000)
        }
    }

    @Test
    fun openAiSseAssemblesFragmentedToolCallsAndStreamsText() {
        val sse = """
            data: {"choices":[{"delta":{"content":"Checking "},"finish_reason":null}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_abc","type":"function","function":{"name":"search_book","arguments":"{\"query\":"}}]},"finish_reason":null}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"Alice\"}"}}]},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":120,"completion_tokens":35}}

            data: [DONE]

        """.trimIndent() + "\n"

        withLocalHttpServer(body = sse) { baseUrl, captured ->
            val client = NativeAiClient()
            val config = AiProviderConfig(AiProviderType.OPENAI_COMPATIBLE, "$baseUrl/v1", "test-key", "gpt-4o-mini")
            val streamed = StringBuilder()
            val result = runBlocking {
                client.streamTurn(
                    config = config,
                    turn = AgentTurnRequest(
                        systemPrompt = "System",
                        messages = listOf(AgentTurnMessage.User("Find Alice")),
                        tools = ReadingAgentToolCatalog.defaultTools,
                    ),
                    onTextDelta = { streamed.append(it) },
                )
            }
            assertEquals("Checking ", streamed.toString())
            assertEquals(1, result.toolCalls.size)
            assertEquals("call_abc", result.toolCalls[0].callId)
            assertEquals("search_book", result.toolCalls[0].toolName)
            assertEquals("""{"query":"Alice"}""", result.toolCalls[0].argumentsJson)
            assertEquals(AiTokenUsage(120, 35, false), result.usage)
            assertTrue(captured.get().contains("\"tools\""))
        }
    }

    @Test
    fun anthropicSseAssemblesToolUseAndGroupsConsecutiveToolResults() {
        val sse = """
            data: {"type":"message_start","message":{"usage":{"input_tokens":88,"output_tokens":1}}}

            data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"toolu_01","name":"read_memory"}}

            data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"scope\":\"book\","}}

            data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"\"section\":\"characters\"}"}}

            data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":24}}

        """.trimIndent() + "\n"

        withLocalHttpServer(body = sse) { baseUrl, captured ->
            val client = NativeAiClient()
            val config = AiProviderConfig(AiProviderType.ANTHROPIC, "$baseUrl/v1", "sk-ant-test", "claude-3-5-sonnet-latest")
            val result = runBlocking {
                client.streamTurn(
                    config = config,
                    turn = AgentTurnRequest(
                        systemPrompt = "System",
                        messages = listOf(
                            AgentTurnMessage.User("Check characters"),
                            AgentTurnMessage.Assistant("", listOf(AgentToolCall("t1", "search_book", "{}"))),
                            AgentTurnMessage.ToolResult("t1", "search_book", "hit 1"),
                            AgentTurnMessage.ToolResult("t2", "read_memory", "mem 1"),
                        ),
                        tools = ReadingAgentToolCatalog.defaultTools,
                    ),
                    onTextDelta = {},
                )
            }
            assertEquals(1, result.toolCalls.size)
            assertEquals("toolu_01", result.toolCalls[0].callId)
            assertEquals("read_memory", result.toolCalls[0].toolName)
            assertEquals("""{"scope":"book","section":"characters"}""", result.toolCalls[0].argumentsJson)
            assertEquals(AiTokenUsage(88, 24, false), result.usage)
            // Consecutive tool_results must be grouped inside one Anthropic user message.
            assertTrue(captured.get().contains("\"tool_result\""))
            assertTrue(captured.get().contains("\"input_schema\""))
        }
    }

    @Test
    fun unsupportedToolsHttp400ThrowsTypedException() {
        val errorBody = """{"error":{"message":"This model does not support tools"}}"""
        withLocalHttpServer(statusLine = "HTTP/1.1 400 Bad Request", contentType = "application/json", body = errorBody) { baseUrl, _ ->
            val client = NativeAiClient()
            val config = AiProviderConfig(AiProviderType.OLLAMA, "$baseUrl/v1", "", "tiny-local")
            try {
                runBlocking {
                    client.streamTurn(
                        config = config,
                        turn = AgentTurnRequest("System", listOf(AgentTurnMessage.User("Hi")), ReadingAgentToolCatalog.defaultTools),
                        onTextDelta = {},
                    )
                }
                fail("Expected UnsupportedToolsException")
            } catch (_: UnsupportedToolsException) {
                // expected
            }
        }
    }

    @Test
    fun sessionCodecRoundTripsToolTracesAndProposalsWithLegacyCompatibility() {
        val original = listOf(
            AiChatMessage(
                id = "m1",
                role = AiRole.ASSISTANT,
                content = "Summary text",
                visibleFromProgress = 40,
                chapterIndex = 2,
                readOffset = 100,
                sourceProgress = 0.4,
                toolTraces = listOf(AgentToolTrace("c1", "search_book", "Searching", "2 hits", false, true)),
                proposals = listOf(
                    AgentActionProposal.MemoryUpdate(
                        id = "p1",
                        scope = MemoryTargetScope.BOOK,
                        section = BookMemorySection.CHARACTERS,
                        title = "Alice",
                        summary = "Main character",
                        markdown = "- Alice: Protagonist",
                        status = AgentProposalStatus.APPLIED,
                        appliedActionId = "act-123",
                    ),
                ),
            ),
        )
        val encoded = AiSessionRepository.encodeMessages(original).toString()
        val decoded = AiSessionRepository.decodeMessages(encoded)
        assertEquals(1, decoded.size)
        assertEquals(1, decoded[0].toolTraces.size)
        assertEquals("search_book", decoded[0].toolTraces[0].toolName)
        assertEquals(1, decoded[0].proposals.size)
        val prop = decoded[0].proposals[0] as AgentActionProposal.MemoryUpdate
        assertEquals(AgentProposalStatus.APPLIED, prop.status)
        assertEquals("act-123", prop.appliedActionId)
        assertTrue(McpToolSchemaExporter.exportToolsJson().contains("propose_memory_update"))
    }
}
