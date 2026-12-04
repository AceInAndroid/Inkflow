package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.core.ai.AgentToolDefinition
import com.aceinandroid.inkflow.core.ai.AgentTurnTransport
import com.aceinandroid.inkflow.core.ai.ReadingAgentToolCatalog

/**
 * Protocol boundary reserved for connecting external Codex CLI, Claude Code, or local/LAN MCP
 * agent bridges in future increments without altering UI, reading tools, or local memory stores.
 *
 * Disabled by default; exposes zero background network listeners.
 */
data class ExternalAgentBridgeConfig(
    val enabled: Boolean = false,
    val endpointUrl: String = "",
    val protocol: ExternalAgentProtocol = ExternalAgentProtocol.MCP_HTTP_SSE,
)

enum class ExternalAgentProtocol(val id: String) {
    MCP_HTTP_SSE("mcp_http_sse"),
    OPENAI_RESPONSES_BRIDGE("openai_responses_bridge"),
}

interface ExternalAgentBridgeFactory {
    fun createTransport(config: ExternalAgentBridgeConfig): AgentTurnTransport
}

object McpToolSchemaExporter {
    fun exportToolsJson(tools: List<AgentToolDefinition> = ReadingAgentToolCatalog.defaultTools): String =
        ReadingAgentToolCatalog.toMcpToolsListJson(tools)
}
