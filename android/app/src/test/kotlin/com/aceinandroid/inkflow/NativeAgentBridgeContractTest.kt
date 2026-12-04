package com.aceinandroid.inkflow

import com.aceinandroid.inkflow.ai.ExternalAgentBridgeConfig
import com.aceinandroid.inkflow.ai.McpToolSchemaExporter
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import org.junit.Assert.*
import org.junit.Test

class NativeAgentBridgeContractTest {
    @Test
    fun externalBridgeDefaultsDisabledAndExportsStandardMcpTools() {
        val bridge = ExternalAgentBridgeConfig()
        assertFalse(bridge.enabled)
        assertEquals("", bridge.endpointUrl)

        val mcpJson = McpToolSchemaExporter.exportToolsJson()
        assertTrue(mcpJson.contains("\"tools\":["))
        assertTrue(mcpJson.contains("\"inputSchema\":"))
        assertTrue(mcpJson.contains(ReadingAgentToolCatalog.TOOL_SEARCH_BOOK))
        assertTrue(mcpJson.contains(ReadingAgentToolCatalog.TOOL_READ_MEMORY))
        assertTrue(mcpJson.contains(ReadingAgentToolCatalog.TOOL_PROPOSE_MEMORY))
        assertTrue(mcpJson.contains(ReadingAgentToolCatalog.TOOL_GENERATE_QUIZ))
    }

    @Test
    fun slashCommandsAndMemoryProjectorStayConsistentAcrossAndroidJvm() {
        val snapshot = ReadingContextSnapshot(
            bookTitle = "Demo",
            bookAuthor = "Author",
            chapterTitle = "Ch 2",
            progressPercent = 40,
            readingProgress = 0.4,
            chapterIndex = 1,
            readOffset = 120,
        )
        val resolved = SlashCommandRegistry.resolve("/characters", snapshot, ReadingSkillRegistry(), preferChinese = true)
        assertEquals("reading.agent", resolved.workload)
        assertEquals("reading.characters", resolved.skillId)

        val visibleDoc = BookMemoryDocument(
            id = BookMemoryProjector.stableDocumentId("abcdef", BookMemorySection.CHARACTERS),
            bookId = 1L,
            section = BookMemorySection.CHARACTERS,
            title = "Cast",
            markdown = "- Alice",
            visibleFromProgress = 0.2,
        )
        val hiddenDoc = BookMemoryDocument(
            id = BookMemoryProjector.stableDocumentId("abcdef", BookMemorySection.OVERVIEW),
            bookId = 1L,
            section = BookMemorySection.OVERVIEW,
            title = "Ending",
            markdown = "Spoiler",
            visibleFromProgress = 0.85,
        )
        val projected = BookMemoryProjector.visible(listOf(visibleDoc, hiddenDoc), snapshot, fullView = false)
        assertEquals(listOf(visibleDoc.id), projected.map { it.id })
    }
}
