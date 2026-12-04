package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import kotlin.test.*

class LocalMemoryContractTest {
    @Test
    fun spoilerFilterHidesUnreadBookMemoryAndHonorsFullView() {
        val snapshot = ReadingContextSnapshot(
            bookTitle = "Three-Body",
            bookAuthor = "Liu Cixin",
            chapterTitle = "Chapter 2",
            progressPercent = 30,
            readingProgress = 0.30,
            chapterIndex = 1,
            readOffset = 500,
        )
        val safeDoc = BookMemoryDocument(
            id = "doc-safe",
            bookId = 1L,
            section = BookMemorySection.CHARACTERS,
            title = "Ye Wenjie",
            markdown = "Introduced in Chapter 1",
            visibleFromProgress = 0.10,
            sources = listOf(MemorySourceRef("ch1", "Chapter 1", chapterIndex = 0, endOffset = 200, visibleFromProgress = 0.10)),
        )
        val sameChapterBeyondOffset = BookMemoryDocument(
            id = "doc-late-offset",
            bookId = 1L,
            section = BookMemorySection.QUESTIONS,
            title = "Later clue",
            markdown = "Later in chapter 2",
            visibleFromProgress = 0.29,
            sources = listOf(MemorySourceRef("ch2", "Chapter 2", chapterIndex = 1, endOffset = 900, visibleFromProgress = 0.29)),
        )
        val unreadChapter = BookMemoryDocument(
            id = "doc-unread",
            bookId = 1L,
            section = BookMemorySection.OVERVIEW,
            title = "Ending",
            markdown = "Spoiler",
            visibleFromProgress = 0.90,
            sources = listOf(MemorySourceRef("ch10", "Chapter 10", chapterIndex = 9, endOffset = 100, visibleFromProgress = 0.90)),
        )

        val defaultVisible = BookMemoryProjector.visible(listOf(safeDoc, sameChapterBeyondOffset, unreadChapter), snapshot, fullView = false)
        assertEquals(listOf("doc-safe"), defaultVisible.map { it.id })

        val fullVisible = BookMemoryProjector.visible(listOf(safeDoc, sameChapterBeyondOffset, unreadChapter), snapshot, fullView = true)
        assertEquals(3, fullVisible.size)
    }

    @Test
    fun memoryIndexStaysCompactAndIncludesGlobalAndBookSummaries() {
        val global = GlobalReaderMemory(
            markdown = "# Reader Profile\nPrefer concise analytical explanations with concrete analogies.\nFocus on philosophy and science fiction.",
            confirmedPreferences = listOf("concise explanation"),
        )
        val docs = listOf(
            BookMemoryDocument("1", 1L, BookMemorySection.OVERVIEW, "Part I Summary", "Long body...".repeat(200)),
            BookMemoryDocument("2", 1L, BookMemorySection.CHARACTERS, "Key Cast", "Cast body..."),
        )

        val index = MemoryIndexProjector.buildIndex(global, docs, preferChinese = true)
        assertTrue(index.startsWith("<local_memory_index>"))
        assertTrue(index.endsWith("</local_memory_index>"))
        assertTrue(index.length <= 900)
        assertTrue(index.contains("book.overview (1): Part I Summary"))
        assertTrue(index.contains("book.characters (1): Key Cast"))
        assertTrue(index.contains("read_memory"))
    }

    @Test
    fun mergeAppendDeduplicatesRepeatedSnippets() {
        assertEquals("A\n\nB", BookMemoryProjector.mergeAppend("A", "B"))
        assertEquals("A\n\nB", BookMemoryProjector.mergeAppend("A\n\nB", "B"))
        assertEquals("Only", BookMemoryProjector.mergeAppend("", "Only"))
    }
}
