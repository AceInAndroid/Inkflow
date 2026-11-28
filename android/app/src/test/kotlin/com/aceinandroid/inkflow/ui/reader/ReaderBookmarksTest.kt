package com.aceinandroid.inkflow.ui.reader

import org.junit.Assert.*
import org.junit.Test

class ReaderBookmarksTest {
    @Test fun nativeTextRetainsExactChapterAndCharacter() {
        listOf("txt", "md", "fb2", "mobi").forEach { format ->
            val anchor = readerBookmarkAnchor(format, 2, 1437, "")!!
            assertEquals(NativeBookmarkTarget(2, 1437), nativeBookmarkTarget(anchor, format, 5))
        }
    }
    @Test fun pdfUsesActualPageWithoutInventingACharacterOffset() {
        val anchor = readerBookmarkAnchor("pdf", 17, 200, "")!!
        assertEquals("native:page:17:0", anchor)
        assertEquals(NativeBookmarkTarget(17, 0), nativeBookmarkTarget(anchor, "pdf", 18))
        assertNull(nativeBookmarkTarget(anchor, "txt", 18))
        assertNull(nativeBookmarkTarget("native:chapter:17:0", "pdf", 18))
    }
    @Test fun epubKeepsTheCanonicalCfi() {
        val cfi = "epubcfi(/6/4!/4/2:412)"
        assertEquals(cfi, readerBookmarkAnchor("epub", 1, 412, cfi))
        assertNull(readerBookmarkAnchor("epub", 1, 412, ""))
        assertNull(nativeBookmarkTarget(cfi, "epub", 2))
    }
    @Test fun malformedOverflowingOrOutOfBookAnchorsDoNotJump() {
        listOf("native:chapter:-1:0", "native:chapter:0:-1", "native:chapter:0:1:2",
            "native:chapter:99999999999999:0", "native:chapter:0:99999999999999",
            "native:chapter:4:1", "native:page:0:0", "future:chapter:0:0")
            .forEach { assertNull(it, nativeBookmarkTarget(it, "txt", 4)) }
        assertNull(readerBookmarkAnchor("txt", -1, 10, ""))
        assertNull(readerBookmarkAnchor("txt", 1, -10, ""))
    }
}
