package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.core.*
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Provider transport only; requests enter via NativeAiGateway.
 * Supports both legacy single-turn text streaming (AiStreamTransport) and modern multi-step
 * OpenAI Function Calling / Anthropic Tool Use streaming (AgentTurnTransport).
 */
class NativeAiClient(
    private val client: OkHttpClient = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build(),
) : AiStreamTransport, AgentTurnTransport {

    override suspend fun stream(
        config: AiProviderConfig,
        request: PreparedAiRequest,
        onDelta: suspend (String) -> Unit,
    ): AiTokenUsage? {
        val messages = buildList {
            request.history.filter { it.role != AiRole.SYSTEM }.forEach { msg ->
                when (msg.role) {
                    AiRole.USER -> add(AgentTurnMessage.User(msg.content))
                    AiRole.ASSISTANT -> add(AgentTurnMessage.Assistant(msg.content))
                    AiRole.SYSTEM -> Unit
                }
            }
            add(AgentTurnMessage.User(request.request.prompt.take(16000)))
        }
        val response = streamTurn(
            config = config,
            turn = AgentTurnRequest(request.systemPrompt, messages, emptyList()),
            onTextDelta = onDelta,
        )
        return response.usage
    }

    override suspend fun streamTurn(
        config: AiProviderConfig,
        turn: AgentTurnRequest,
        onTextDelta: suspend (String) -> Unit,
    ): AgentTurnResponse = withContext(Dispatchers.IO) {
        require(config.isConfigured)
        val url = java.net.URI(config.chatCompletionsUrl())
        require(NativeAiUrlPolicy.isAllowed(url)) {
            "Use HTTPS, or a local server address"
        }

        val root = if (config.providerType == AiProviderType.ANTHROPIC) {
            buildAnthropicPayload(config, turn)
        } else {
            buildOpenAiPayload(config, turn)
        }

        val builder = Request.Builder().url(url.toString()).header("Accept", "text/event-stream")
            .post(RequestBody.create("application/json; charset=utf-8".toMediaType(), root.toString()))
        if (config.providerType == AiProviderType.ANTHROPIC) {
            builder.header("x-api-key", config.apiKey).header("anthropic-version", "2023-06-01")
        } else if (config.apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer ${config.apiKey}")
        }

        val call = client.newCall(builder.build())
        // Register cancellation while blocked in execute/readLine, not only between received frames.
        coroutineScope {
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                suspendCancellableCoroutine<Unit> { continuation -> continuation.invokeOnCancellation { call.cancel() } }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val errorSnippet = runCatching {
                            val src = response.body?.source()
                            if (src != null) {
                                src.request(4096)
                                src.buffer.clone().readUtf8(minOf(src.buffer.size, 4096L))
                            } else ""
                        }.getOrDefault("")
                        if (turn.tools.isNotEmpty() && response.code in setOf(400, 422) && looksLikeUnsupportedTools(errorSnippet)) {
                            throw UnsupportedToolsException("Provider rejected tool definitions (HTTP ${response.code})")
                        }
                        throw AiTransportFailure(
                            "AI HTTP ${response.code}",
                            response.code in setOf(401, 403, 429, 502, 503, 504),
                            response.code,
                        )
                    }
                    val body = response.body ?: throw AiTransportFailure("Empty AI response", false)
                    val isJson = response.header("Content-Type").orEmpty().contains("application/json", true)
                    if (isJson) {
                        parseJsonResponse(config.providerType, body, onTextDelta)
                    } else {
                        parseSseResponse(config.providerType, body, onTextDelta)
                    }
                }
            } finally {
                cancellation.cancel()
            }
        }
    }

    private fun buildOpenAiPayload(config: AiProviderConfig, turn: AgentTurnRequest): JSONObject {
        val root = JSONObject()
            .put("model", config.model)
            .put("stream", true)
            .put("temperature", config.temperature.toDouble())
        if (config.providerType != AiProviderType.OLLAMA) {
            root.put("stream_options", JSONObject().put("include_usage", true))
        }
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", turn.systemPrompt))
        turn.messages.forEach { msg ->
            when (msg) {
                is AgentTurnMessage.User -> {
                    messages.put(JSONObject().put("role", "user").put("content", msg.text.take(16000)))
                }
                is AgentTurnMessage.Assistant -> {
                    val obj = JSONObject().put("role", "assistant")
                    if (msg.text.isNotEmpty()) obj.put("content", msg.text) else obj.put("content", JSONObject.NULL)
                    if (msg.toolCalls.isNotEmpty()) {
                        obj.put("tool_calls", JSONArray().apply {
                            msg.toolCalls.forEach { tc ->
                                put(JSONObject()
                                    .put("id", tc.callId)
                                    .put("type", "function")
                                    .put("function", JSONObject()
                                        .put("name", tc.toolName)
                                        .put("arguments", tc.argumentsJson.ifBlank { "{}" })))
                            }
                        })
                    }
                    messages.put(obj)
                }
                is AgentTurnMessage.ToolResult -> {
                    messages.put(JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", msg.callId)
                        .put("content", msg.content.take(8000)))
                }
            }
        }
        root.put("messages", messages)
        if (turn.tools.isNotEmpty()) {
            root.put("tools", JSONArray().apply {
                turn.tools.forEach { tool ->
                    put(JSONObject()
                        .put("type", "function")
                        .put("function", JSONObject()
                            .put("name", tool.name)
                            .put("description", tool.description)
                            .put("parameters", JSONObject(tool.inputSchemaJson()))))
                }
            })
            root.put("tool_choice", "auto")
        }
        return root
    }

    private fun buildAnthropicPayload(config: AiProviderConfig, turn: AgentTurnRequest): JSONObject {
        val root = JSONObject()
            .put("model", config.model)
            .put("stream", true)
            .put("max_tokens", 4096)
            .put("temperature", config.temperature.toDouble())
            .put("system", turn.systemPrompt)

        val messages = JSONArray()
        var i = 0
        while (i < turn.messages.size) {
            when (val msg = turn.messages[i]) {
                is AgentTurnMessage.User -> {
                    messages.put(JSONObject().put("role", "user").put("content", msg.text.take(16000)))
                    i++
                }
                is AgentTurnMessage.Assistant -> {
                    if (msg.toolCalls.isEmpty()) {
                        messages.put(JSONObject().put("role", "assistant").put("content", msg.text))
                    } else {
                        val blocks = JSONArray()
                        if (msg.text.isNotEmpty()) {
                            blocks.put(JSONObject().put("type", "text").put("text", msg.text))
                        }
                        msg.toolCalls.forEach { tc ->
                            val inputObj = runCatching { JSONObject(tc.argumentsJson.ifBlank { "{}" }) }
                                .getOrDefault(JSONObject())
                            blocks.put(JSONObject()
                                .put("type", "tool_use")
                                .put("id", tc.callId)
                                .put("name", tc.toolName)
                                .put("input", inputObj))
                        }
                        messages.put(JSONObject().put("role", "assistant").put("content", blocks))
                    }
                    i++
                }
                is AgentTurnMessage.ToolResult -> {
                    // Anthropic requires consecutive tool_result blocks to be grouped into one user message.
                    val blocks = JSONArray()
                    while (i < turn.messages.size && turn.messages[i] is AgentTurnMessage.ToolResult) {
                        val tr = turn.messages[i] as AgentTurnMessage.ToolResult
                        blocks.put(JSONObject()
                            .put("type", "tool_result")
                            .put("tool_use_id", tr.callId)
                            .put("content", tr.content.take(8000))
                            .apply { if (tr.isError) put("is_error", true) })
                        i++
                    }
                    messages.put(JSONObject().put("role", "user").put("content", blocks))
                }
            }
        }
        root.put("messages", messages)
        if (turn.tools.isNotEmpty()) {
            root.put("tools", JSONArray().apply {
                turn.tools.forEach { tool ->
                    put(JSONObject()
                        .put("name", tool.name)
                        .put("description", tool.description)
                        .put("input_schema", JSONObject(tool.inputSchemaJson())))
                }
            })
        }
        return root
    }

    private suspend fun parseJsonResponse(
        providerType: AiProviderType,
        body: okhttp3.ResponseBody,
        onTextDelta: suspend (String) -> Unit,
    ): AgentTurnResponse {
        val source = body.source()
        source.request(2L * 1024 * 1024 + 1)
        if (source.buffer.size > 2L * 1024 * 1024) throw AiTransportFailure("AI response is too large", false)
        val json = JSONObject(source.readUtf8())
        var input: Long? = null
        var output: Long? = null
        extractUsage(json) { i, o ->
            if (i != null) input = i
            if (o != null) output = o
        }
        val textBuffer = StringBuilder()
        val toolCalls = mutableListOf<AgentToolCall>()
        var finishReason = "stop"

        if (providerType == AiProviderType.ANTHROPIC) {
            finishReason = json.optString("stop_reason", "end_turn")
            val parts = json.optJSONArray("content") ?: JSONArray()
            for (idx in 0 until parts.length()) {
                val part = parts.optJSONObject(idx) ?: continue
                when (part.optString("type")) {
                    "text" -> {
                        val chunk = part.optString("text")
                        if (chunk.isNotEmpty()) {
                            textBuffer.append(chunk)
                            onTextDelta(chunk)
                        }
                    }
                    "tool_use" -> {
                        val id = part.optString("id").ifBlank { "call_${UUID.randomUUID().toString().take(8)}" }
                        val name = part.optString("name")
                        val inputJson = part.optJSONObject("input")?.toString() ?: "{}"
                        if (name.isNotBlank()) toolCalls += AgentToolCall(id, name, inputJson)
                    }
                }
            }
        } else {
            val choice = json.optJSONArray("choices")?.optJSONObject(0)
            finishReason = choice?.optString("finish_reason", "stop").orEmpty().ifBlank { "stop" }
            val message = choice?.optJSONObject("message")
            val content = message?.optString("content").orEmpty()
            if (content.isNotBlank() && content != "null") {
                textBuffer.append(content)
                onTextDelta(content)
            }
            val rawCalls = message?.optJSONArray("tool_calls")
            if (rawCalls != null) {
                for (idx in 0 until rawCalls.length()) {
                    val callObj = rawCalls.optJSONObject(idx) ?: continue
                    val fn = callObj.optJSONObject("function") ?: continue
                    val id = callObj.optString("id").ifBlank { "call_${UUID.randomUUID().toString().take(8)}" }
                    val name = fn.optString("name")
                    val args = fn.optString("arguments", "{}")
                    if (name.isNotBlank()) toolCalls += AgentToolCall(id, name, args)
                }
            }
        }

        if (textBuffer.isEmpty() && toolCalls.isEmpty()) {
            throw AiTransportFailure("AI returned no answer", false)
        }
        val usage = if (input != null && output != null) AiTokenUsage(input!!, output!!) else null
        return AgentTurnResponse(textBuffer.toString(), toolCalls, finishReason, usage)
    }

    private class PendingToolCall(
        var id: String = "",
        var name: String = "",
        val arguments: StringBuilder = StringBuilder(),
    )

    private suspend fun parseSseResponse(
        providerType: AiProviderType,
        body: okhttp3.ResponseBody,
        onTextDelta: suspend (String) -> Unit,
    ): AgentTurnResponse {
        var input: Long? = null
        var output: Long? = null
        var finishReason = "stop"
        val textBuffer = StringBuilder()
        val pendingCalls = LinkedHashMap<Int, PendingToolCall>()
        var responseChars = 0L

        body.source().use { source ->
            fun readLineBounded(): String? {
                if (source.exhausted()) return null
                return try {
                    source.readUtf8LineStrict(128L * 1024)
                } catch (_: java.io.EOFException) {
                    if (source.buffer.size > 128L * 1024) throw AiTransportFailure("AI stream frame is too large", false)
                    source.readUtf8()
                }
            }

            while (true) {
                currentCoroutineContext().ensureActive()
                val line = readLineBounded() ?: break
                responseChars += line.length
                if (responseChars > 4L * 1024 * 1024) throw AiTransportFailure("AI response is too large", false)
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                val json = runCatching { JSONObject(data) }.getOrNull() ?: continue
                if (json.has("error") || json.optString("type") == "error") {
                    throw AiTransportFailure("AI stream failed", false)
                }
                extractUsage(json) { i, o ->
                    if (i != null) input = i
                    if (o != null) output = o
                }

                if (providerType == AiProviderType.ANTHROPIC) {
                    when (json.optString("type")) {
                        "content_block_start" -> {
                            val idx = json.optInt("index", pendingCalls.size)
                            val block = json.optJSONObject("content_block")
                            if (block?.optString("type") == "tool_use") {
                                val pending = pendingCalls.getOrPut(idx) { PendingToolCall() }
                                pending.id = block.optString("id").ifBlank { "call_$idx" }
                                pending.name = block.optString("name")
                            }
                        }
                        "content_block_delta" -> {
                            val idx = json.optInt("index", 0)
                            val delta = json.optJSONObject("delta")
                            when (delta?.optString("type")) {
                                "text_delta", "" -> {
                                    val chunk = delta?.optString("text").orEmpty()
                                    if (chunk.isNotEmpty() && chunk != "null") {
                                        textBuffer.append(chunk)
                                        onTextDelta(chunk)
                                    }
                                }
                                "input_json_delta" -> {
                                    val partial = delta.optString("partial_json")
                                    if (partial.isNotEmpty()) {
                                        pendingCalls.getOrPut(idx) { PendingToolCall() }.arguments.append(partial)
                                    }
                                }
                            }
                        }
                        "message_delta" -> {
                            val reason = json.optJSONObject("delta")?.optString("stop_reason").orEmpty()
                            if (reason.isNotBlank() && reason != "null") finishReason = reason
                        }
                    }
                } else {
                    val choice = json.optJSONArray("choices")?.optJSONObject(0) ?: continue
                    val reason = choice.optString("finish_reason")
                    if (reason.isNotBlank() && reason != "null") finishReason = reason
                    val delta = choice.optJSONObject("delta") ?: continue
                    val chunk = delta.optString("content")
                    if (chunk.isNotEmpty() && chunk != "null") {
                        textBuffer.append(chunk)
                        onTextDelta(chunk)
                    }
                    val toolDeltas = delta.optJSONArray("tool_calls")
                    if (toolDeltas != null) {
                        for (tIdx in 0 until toolDeltas.length()) {
                            val td = toolDeltas.optJSONObject(tIdx) ?: continue
                            val callIndex = td.optInt("index", tIdx)
                            val pending = pendingCalls.getOrPut(callIndex) { PendingToolCall() }
                            val id = td.optString("id")
                            if (id.isNotBlank() && id != "null") pending.id = id
                            val fn = td.optJSONObject("function")
                            if (fn != null) {
                                val name = fn.optString("name")
                                if (name.isNotBlank() && name != "null") pending.name += name
                                val args = fn.optString("arguments")
                                if (args.isNotEmpty() && args != "null") pending.arguments.append(args)
                            }
                        }
                    }
                }
            }
        }

        val resolvedCalls = pendingCalls.entries.sortedBy { it.key }.mapNotNull { (idx, call) ->
            if (call.name.isBlank()) null
            else AgentToolCall(
                callId = call.id.ifBlank { "call_${idx}_${UUID.randomUUID().toString().take(6)}" },
                toolName = call.name.trim(),
                argumentsJson = call.arguments.toString().ifBlank { "{}" },
            )
        }
        if (textBuffer.isEmpty() && resolvedCalls.isEmpty()) {
            throw AiTransportFailure("AI returned no answer", false)
        }
        val usage = if (input != null && output != null) AiTokenUsage(input!!, output!!) else null
        return AgentTurnResponse(textBuffer.toString(), resolvedCalls, finishReason, usage)
    }

    private fun extractUsage(json: JSONObject, onUsage: (Long?, Long?) -> Unit) {
        val u = json.optJSONObject("usage") ?: json.optJSONObject("message")?.optJSONObject("usage") ?: return
        val input = when {
            u.has("prompt_tokens") -> u.optLong("prompt_tokens").coerceAtLeast(0)
            u.has("input_tokens") -> u.optLong("input_tokens").coerceAtLeast(0)
            else -> null
        }
        val output = when {
            u.has("completion_tokens") -> u.optLong("completion_tokens").coerceAtLeast(0)
            u.has("output_tokens") -> u.optLong("output_tokens").coerceAtLeast(0)
            else -> null
        }
        onUsage(input, output)
    }

    private fun looksLikeUnsupportedTools(body: String): Boolean {
        val lower = body.lowercase()
        val mentionsTools = lower.contains("tool") || lower.contains("function")
        val mentionsUnsupported = lower.contains("not support") || lower.contains("unsupported") ||
            lower.contains("unknown field") || lower.contains("unrecognized") || lower.contains("invalid")
        return mentionsTools && mentionsUnsupported
    }
}
