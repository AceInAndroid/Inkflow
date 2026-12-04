package com.aceinandroid.inkflow.core.ai

/**
 * Pure KMP tool-calling contract shared by native API agents (OpenAI / Anthropic / Gemini / Ollama)
 * and future external Agent / MCP bridges.
 */
enum class AgentToolPermission {
    /** Pure local read within the validated reading boundary; auto-executed inside the agent loop. */
    READ_ONLY,
    /** Produces an interactive proposal card (never mutates persistent storage on its own). */
    PROPOSE_MUTATION,
    /** Persistent write that may only execute after explicit user confirmation. */
    CONFIRMED_MUTATION,
}

data class AgentToolParameter(
    val name: String,
    val type: String,
    val description: String,
    val required: Boolean = true,
    val enumValues: List<String> = emptyList(),
)

data class AgentToolDefinition(
    val name: String,
    val description: String,
    val permission: AgentToolPermission,
    val parameters: List<AgentToolParameter> = emptyList(),
) {
    /** Standard JSON Schema object compatible with OpenAI function calling, Anthropic input_schema and MCP. */
    fun inputSchemaJson(): String = buildString {
        append("{\"type\":\"object\",\"properties\":{")
        parameters.forEachIndexed { index, param ->
            if (index > 0) append(',')
            append('"').append(escapeJson(param.name)).append("\":{")
            append("\"type\":\"").append(escapeJson(param.type)).append("\",")
            append("\"description\":\"").append(escapeJson(param.description)).append('"')
            if (param.enumValues.isNotEmpty()) {
                append(",\"enum\":[")
                param.enumValues.forEachIndexed { enumIndex, value ->
                    if (enumIndex > 0) append(',')
                    append('"').append(escapeJson(value)).append('"')
                }
                append(']')
            }
            append('}')
        }
        append('}')
        val requiredParams = parameters.filter { it.required }
        if (requiredParams.isNotEmpty()) {
            append(",\"required\":[")
            requiredParams.forEachIndexed { index, param ->
                if (index > 0) append(',')
                append('"').append(escapeJson(param.name)).append('"')
            }
            append(']')
        }
        append('}')
    }
}

data class AgentToolCall(
    val callId: String,
    val toolName: String,
    val argumentsJson: String,
)

enum class AgentProposalStatus { PENDING, APPLIED, DISMISSED }

/** Interactive in-stream proposal card surfaced to the reader for explicit one-tap confirmation. */
sealed interface AgentActionProposal {
    val id: String
    val status: AgentProposalStatus

    data class MemoryUpdate(
        override val id: String,
        val scope: MemoryTargetScope,
        val section: BookMemorySection?,
        val title: String,
        val summary: String,
        val markdown: String,
        val append: Boolean = true,
        val sources: List<MemorySourceRef> = emptyList(),
        override val status: AgentProposalStatus = AgentProposalStatus.PENDING,
        val appliedActionId: String? = null,
    ) : AgentActionProposal

    data class NoteSave(
        override val id: String,
        val title: String,
        val content: String,
        val quote: String? = null,
        val chapterTitle: String = "",
        override val status: AgentProposalStatus = AgentProposalStatus.PENDING,
        val appliedActionId: String? = null,
    ) : AgentActionProposal

    data class ChapterQuiz(
        override val id: String,
        val chapterTitle: String,
        val chapterHref: String,
        val questions: List<ChapterQuizItem>,
        override val status: AgentProposalStatus = AgentProposalStatus.PENDING,
    ) : AgentActionProposal

    data class BatchOrganize(
        override val id: String,
        val targetKind: String,
        val suggestedScope: GenerationScope,
        val reason: String,
        override val status: AgentProposalStatus = AgentProposalStatus.PENDING,
    ) : AgentActionProposal
}

data class ChapterQuizItem(
    val id: String,
    val purpose: String,
    val prompt: String,
    val options: List<String>,
    val correctIndex: Int,
    val explanation: String,
    val evidenceQuote: String,
    val chapterTitle: String = "",
    val chapterHref: String = "",
    val chapterIndex: Int = -1,
    val endOffset: Int = -1,
    val sourceProgress: Double = 0.0,
)

data class AgentToolResult(
    val callId: String,
    val toolName: String,
    val content: String,
    val isError: Boolean = false,
    val displaySummary: String = "",
    val citations: List<AiCitation> = emptyList(),
    val proposal: AgentActionProposal? = null,
)

data class AgentToolTrace(
    val callId: String,
    val toolName: String,
    val label: String,
    val summary: String = "",
    val isError: Boolean = false,
    val completed: Boolean = false,
)

/**
 * Canonical 9-tool reading capability catalog. Every tool enforces reading-boundary spoiler safety
 * and exact Evidence checks at the platform executor boundary.
 */
object ReadingAgentToolCatalog {
    const val TOOL_GET_CONTEXT = "get_reading_context"
    const val TOOL_READ_CHAPTER = "read_chapter_slice"
    const val TOOL_SEARCH_BOOK = "search_book"
    const val TOOL_READ_MEMORY = "read_memory"
    const val TOOL_SEARCH_NOTES = "search_notes"
    const val TOOL_PROPOSE_MEMORY = "propose_memory_update"
    const val TOOL_PROPOSE_NOTE = "propose_note_save"
    const val TOOL_GENERATE_QUIZ = "generate_chapter_quiz"
    const val TOOL_PROPOSE_ORGANIZE = "propose_batch_organization"

    val defaultTools: List<AgentToolDefinition> = listOf(
        AgentToolDefinition(
            name = TOOL_GET_CONTEXT,
            description = "Inspect the reader's current book metadata, chapter title, reading progress, and selected text.",
            permission = AgentToolPermission.READ_ONLY,
        ),
        AgentToolDefinition(
            name = TOOL_READ_CHAPTER,
            description = "Read a slice of text from an already-read chapter of the current book. Cannot access unread chapters.",
            permission = AgentToolPermission.READ_ONLY,
            parameters = listOf(
                AgentToolParameter("chapterIndex", "integer", "0-based index of an already-read chapter (omit for current chapter).", required = false),
                AgentToolParameter("startOffset", "integer", "Character start offset inside the chapter (default 0).", required = false),
                AgentToolParameter("maxChars", "integer", "Maximum characters to return, bounded to 4000.", required = false),
            ),
        ),
        AgentToolDefinition(
            name = TOOL_SEARCH_BOOK,
            description = "Search the current book for exact keywords or character/concept names within the already-read boundary. Returns verified source IDs for citations.",
            permission = AgentToolPermission.READ_ONLY,
            parameters = listOf(
                AgentToolParameter("query", "string", "Keyword, phrase, character name, or term to search for."),
                AgentToolParameter("limit", "integer", "Maximum matches to return (1-8, default 5).", required = false),
            ),
        ),
        AgentToolDefinition(
            name = TOOL_READ_MEMORY,
            description = "Read local Markdown reading memory for the current book (overview, characters, concepts, questions, reflections) or the global reader memory.",
            permission = AgentToolPermission.READ_ONLY,
            parameters = listOf(
                AgentToolParameter("scope", "string", "Target memory layer.", required = true, enumValues = listOf("book", "global")),
                AgentToolParameter(
                    "section",
                    "string",
                    "Book memory section to inspect when scope is 'book' (omit to read all visible sections).",
                    required = false,
                    enumValues = listOf("overview", "characters", "concepts", "questions", "reflections"),
                ),
                AgentToolParameter("query", "string", "Optional keyword filter within memory entries.", required = false),
            ),
        ),
        AgentToolDefinition(
            name = TOOL_SEARCH_NOTES,
            description = "Search the reader's existing highlights, annotations, and saved notes for the current book.",
            permission = AgentToolPermission.READ_ONLY,
            parameters = listOf(
                AgentToolParameter("query", "string", "Optional search keyword (omit to list recent notes).", required = false),
                AgentToolParameter("limit", "integer", "Maximum notes to return (1-10, default 6).", required = false),
            ),
        ),
        AgentToolDefinition(
            name = TOOL_PROPOSE_MEMORY,
            description = "Propose a structured Markdown update to local book memory or global reader memory. Displays a one-tap confirmation card to the reader; never writes silently.",
            permission = AgentToolPermission.PROPOSE_MUTATION,
            parameters = listOf(
                AgentToolParameter("scope", "string", "Memory layer to update.", required = true, enumValues = listOf("book", "global")),
                AgentToolParameter(
                    "section",
                    "string",
                    "Book memory section (required when scope is 'book').",
                    required = false,
                    enumValues = listOf("overview", "characters", "concepts", "questions", "reflections"),
                ),
                AgentToolParameter("title", "string", "Short descriptive title of the memory entry or update."),
                AgentToolParameter("summary", "string", "One-sentence summary explaining why this is worth remembering."),
                AgentToolParameter("markdown", "string", "Clean Markdown content to append or save."),
                AgentToolParameter("append", "boolean", "True to append to existing section Markdown, false to replace section.", required = false),
                AgentToolParameter("quote", "string", "Optional verbatim quote from the already-read text supporting this memory.", required = false),
            ),
        ),
        AgentToolDefinition(
            name = TOOL_PROPOSE_NOTE,
            description = "Propose saving an explanation, synthesis, or organized reading note for one-tap reader confirmation.",
            permission = AgentToolPermission.PROPOSE_MUTATION,
            parameters = listOf(
                AgentToolParameter("title", "string", "Concise note title."),
                AgentToolParameter("content", "string", "Markdown body of the note."),
                AgentToolParameter("quote", "string", "Optional verbatim excerpt from the current book.", required = false),
            ),
        ),
        AgentToolDefinition(
            name = TOOL_GENERATE_QUIZ,
            description = "Render a validated 3-question interactive chapter self-test card (recall, structure, reflection) strictly from already-read text.",
            permission = AgentToolPermission.PROPOSE_MUTATION,
            parameters = listOf(
                AgentToolParameter("chapterIndex", "integer", "Optional 0-based already-read chapter index (default current chapter).", required = false),
                AgentToolParameter("questionsJson", "string", "JSON array of 3 quiz questions: [{purpose, prompt, options, correctIndex, explanation, evidenceQuote}]."),
            ),
        ),
        AgentToolDefinition(
            name = TOOL_PROPOSE_ORGANIZE,
            description = "Propose a background multi-chapter or whole-book organization task (outline/wiki/characters/notes) with explicit scope confirmation.",
            permission = AgentToolPermission.PROPOSE_MUTATION,
            parameters = listOf(
                AgentToolParameter("targetKind", "string", "Kind of organization.", required = true, enumValues = listOf("wiki", "atlas", "notes")),
                AgentToolParameter("scope", "string", "Suggested scope.", required = true, enumValues = listOf("READ_BOUNDARY", "SELECTED_CHAPTERS", "WHOLE_BOOK")),
                AgentToolParameter("reason", "string", "Short explanation of what will be organized."),
            ),
        ),
    )

    fun find(name: String): AgentToolDefinition? = defaultTools.firstOrNull { it.name == name }

    /** Export standard MCP tools/list JSON payload for external Agent / MCP bridge interoperability. */
    fun toMcpToolsListJson(tools: List<AgentToolDefinition> = defaultTools): String = buildString {
        append("{\"tools\":[")
        tools.forEachIndexed { index, tool ->
            if (index > 0) append(',')
            append("{\"name\":\"").append(escapeJson(tool.name)).append("\",")
            append("\"description\":\"").append(escapeJson(tool.description)).append("\",")
            append("\"inputSchema\":").append(tool.inputSchemaJson()).append('}')
        }
        append("]}")
    }
}

internal fun escapeJson(value: String): String = buildString(value.length + 8) {
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) {
                val hex = ch.code.toString(16).padStart(4, '0')
                append("\\u").append(hex)
            } else append(ch)
        }
    }
}
