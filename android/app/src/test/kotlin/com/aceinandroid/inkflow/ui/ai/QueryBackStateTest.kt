package com.aceinandroid.inkflow.ui.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

class QueryBackStateTest {
    private val reader = QueryBackReaderAnchor(7, 4, 230, "epubcfi(/6/10!/4/2:230)", "page:230")
    private val ai = QueryBackAiAnchor(7,
        ReadingContextSnapshot("Book", "Author", "Chapter", progressPercent = 45,
            readingProgress = .45, chapterIndex = 4, readOffset = 400),
        "session", "answer", "Unsent question", 3, 27, "answer", false, true)

    @Test fun repeatedSourcesRetainTheFirstReaderAndWorkspaceAnchors() {
        val first = QueryBackState(7).openSource(reader, ai)
        val later = first.openSource(reader.copy(chapterIndex = 1, offset = 10),
            ai.copy(messageId = "another-answer", draft = "Changed", firstVisibleItemIndex = 8))
        assertEquals(first, later)
        assertEquals(reader, later.origin!!.reader)
        assertEquals(ai, later.origin!!.ai)
    }

    @Test fun returnToAiRetainsReaderOriginAndRequestsAnExplicitLocalRestore() {
        val opened = QueryBackState(7).openSource(reader, ai)
        assertNull(opened.restoreRequest)
        val returned = opened.returnToAi()
        assertEquals(opened.origin, returned.origin)
        assertEquals(ai, returned.restoreRequest!!.anchor)
        assertTrue(returned.returnToAi().restoreRequest!!.revision > returned.restoreRequest!!.revision)
    }

    @Test fun clearAllowsANewOriginWithoutReplayingAPreviousRestore() {
        val restored = QueryBackState(7).openSource(reader, ai).returnToAi()
        val cleared = restored.clear()
        assertNull(cleared.origin)
        assertNull(cleared.restoreRequest)
        assertEquals(cleared, cleared.returnToAi())
        val next = cleared.openSource(reader.copy(offset = 500), ai.copy(draft = "New draft")).returnToAi()
        assertEquals(500, next.origin!!.reader.offset)
        assertEquals("New draft", next.restoreRequest!!.anchor.draft)
        assertTrue(next.restoreRequest!!.revision > restored.restoreRequest!!.revision)
    }

    @Test fun anchorsCannotCrossBooksOrCaptureUnknownReaderPositions() {
        val empty = QueryBackState(7)
        listOf(reader.copy(bookId = 8), reader.copy(chapterIndex = -1), reader.copy(offset = -1)).forEach {
            assertEquals(empty, empty.openSource(it, ai))
        }
        assertEquals(empty, empty.openSource(reader, ai.copy(bookId = 8)))
        assertNull(QueryBackState(8).origin)
        assertNull(QueryBackState(8).returnToAi().restoreRequest)
    }

    @Test fun scrollUsesStableMessageIdentityWhenProjectionIndicesChange() {
        assertEquals(1 to 27, ai.scrollPosition(listOf("question", "answer", "other")))
        assertEquals(4 to 27, ai.scrollPosition(listOf("a", "b", "c", "question", "answer")))
        assertEquals("answer", ai.messageId)
    }

    @Test fun sourceMessageKeepsItsViewportPositionWhenEarlierActionRowsChangeHeight() {
        val sourceAnchor = ai.copy(messageId = "source-answer", sourceMessageViewportOffset = 285)
        assertEquals(2 to -285, sourceAnchor.scrollPosition(listOf("first", "answer", "source-answer")))
        assertEquals(1 to -285, sourceAnchor.scrollPosition(listOf("answer", "source-answer")))
        assertEquals(0 to 27, sourceAnchor.scrollPosition(listOf("answer")))
        assertEquals(2 to 31, sourceAnchor.copy(sourceMessageViewportOffset = -31)
            .scrollPosition(listOf("first", "answer", "source-answer")))
    }

    @Test fun missingMessagesUseBoundedScrollAndNeverInventAnItem() {
        assertNull(ai.scrollPosition(emptyList()))
        assertEquals(0 to 27, ai.scrollPosition(listOf("different")))
        assertEquals(0 to 0, ai.copy(firstVisibleItemIndex = -10, firstVisibleItemScrollOffset = -20)
            .scrollPosition(listOf("different")))
    }

    @Test fun phoneCollapseAndWideLayoutUseTheSameFrozenWorkspaceAnchor() {
        val state = QueryBackState(7).openSource(reader, ai)
        val collapsedThenReopened = state.returnToAi()
        val widePanel = state.openSource(reader.copy(offset = 12), ai.copy(expanded = false)).returnToAi()
        assertEquals(collapsedThenReopened.restoreRequest!!.anchor, widePanel.restoreRequest!!.anchor)
        assertEquals("Unsent question", widePanel.restoreRequest!!.anchor.draft)
        assertEquals(27, widePanel.restoreRequest!!.anchor.firstVisibleItemScrollOffset)
    }

    @Test fun navigationAndRestoreHaveNoModelOrMutationEntryPoints() {
        val state = sourceFile("QueryBackState.kt").readText()
        assertFalse(Regex("NativeAi|AiRequest|executeWithEvents|NativeReadingActions|kotlinx.coroutines").containsMatchIn(state))
        val sheet = sourceFile("AiReadingSheet.kt").readText()
        val sourceNavigation = sheet.substring(sheet.indexOf("    fun openSource("), sheet.indexOf("    fun persist("))
        assertTrue(sourceNavigation.contains("resolver.resolve(bookId, source, anchor.snapshot, grant, authorization)"))
        assertFalse(Regex("sendPrompt|executeWithEvents|saveAiNote|onQueryBackInvalidated").containsMatchIn(sourceNavigation))
        val restoring = sheet.substring(sheet.indexOf("    LaunchedEffect(bookId, restoreRequest)"), sheet.indexOf("    val visibleMessages"))
        assertFalse(Regex("sendPrompt|executeWithEvents|AiRequest\\(").containsMatchIn(restoring))
        // A frozen return is a display/navigation context, not authority for a new request.
        val sending = sheet.substring(sheet.indexOf("    fun sendPrompt("), sheet.indexOf("    // Quick actions"))
        assertTrue(sending.contains("val frozen = snapshot.copy()"))
        assertFalse(sending.contains("navigationAuthorization"))
        assertFalse(sending.contains("displaySnapshot"))
    }

    @Test fun allFourLocalesHaveTheSameNonEmptyQueryBackResources() {
        val main = generateSequence(sourceFile("AiReadingSheet.kt").parentFile) { it.parentFile }.first { it.name == "main" }
        val keys = listOf("reading", "ai", "dismiss", "unavailable").map { "inkflow_query_back_$it" }.toSet()
        listOf("values", "values-zh", "values-ja", "values-ko").forEach { locale ->
            val xml = File(main, "res/$locale/inkflow_query_back.xml")
            val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml).getElementsByTagName("string")
            val names = (0 until strings.length).map { index ->
                val node = strings.item(index)
                assertTrue(node.textContent.isNotBlank())
                node.attributes.getNamedItem("name").nodeValue
            }.toSet()
            assertEquals(locale, keys, names)
        }
    }

    private fun sourceFile(name: String): File = listOf("src/main", "app/src/main", "android/app/src/main")
        .map { File(it, "kotlin/com/aceinandroid/inkflow/ui/ai/$name") }.first { it.isFile }
}
