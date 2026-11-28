package com.aceinandroid.inkflow.ui.reader

import com.aceinandroid.inkflow.Chapter
import com.aceinandroid.inkflow.EpubText
import org.junit.Assert.*
import org.junit.Test

class NativeFragmentLayoutTest {
    private fun parse(body: String) = EpubText.fromHtml("<html><body>$body</body></html>")
    private val table = "<table><tr><td>A</td><td>B</td></tr></table>"

    @Test fun simpleStandaloneTablePreservesCanonicalTextAndEveryCfi() {
        val source = parse("<p>before</p>$table<p>after</p>")
        val original = source.text
        val cfis = (0..original.length).map { source.cfiAt("epubcfi(/6/2)", it) }
        val candidate = nativeFragmentInlineCandidates(source).single()
        assertEquals("AB", original.substring(candidate.start, candidate.end))
        assertEquals(original, source.text)
        assertEquals(cfis, (0..original.length).map { source.cfiAt("epubcfi(/6/2)", it) })
    }
    @Test fun separatorsAndInteriorParagraphBoundariesCannotBeCollapsed() {
        assertTrue(nativeFragmentInlineCandidates(parse("<table><tr><td><p>A</p><p>B</p></td></tr></table>")).isEmpty())
        val source = parse(table)
        assertTrue(nativeFragmentInlineCandidates(source, setOf(1)).isEmpty())
        assertEquals(1, nativeFragmentInlineCandidates(source, setOf(0, 2)).size)
    }
    @Test fun inlineTablesAndMathRetainTheirTextFallback() {
        assertTrue(nativeFragmentInlineCandidates(parse("<span>before</span>$table<span>after</span>")).isEmpty())
        assertTrue(nativeFragmentInlineCandidates(parse("<math><mi>x</mi></math>")).isEmpty())
    }
    @Test fun nestedEmptyAndImageBearingTablesNeverHideSource() {
        listOf("<table><tr><td>$table</td></tr></table>",
            "<table><tr><td></td></tr></table>",
            "<table><tr><td><img src='local.png'/></td></tr></table>")
            .forEach { assertTrue(nativeFragmentInlineCandidates(parse(it)).isEmpty()) }
    }
    @Test fun repeatedTablesUseStableDistinctDomAndCharacterIdentity() {
        val source = parse("<p>x</p>$table<p>y</p>$table<p>z</p>")
        val candidates = nativeFragmentInlineCandidates(source)
        assertEquals(2, candidates.size)
        assertNotEquals(nativeFragmentIdentity(candidates[0]), nativeFragmentIdentity(candidates[1]))
        assertEquals(listOf("AB", "AB"), candidates.map { source.text.substring(it.start, it.end) })
    }
    @Test fun chapterWorkIsBoundedWithoutDeletingExtraMetadata() {
        val source = parse((0..19).joinToString("") { "<p>$it</p>$table" })
        assertEquals(20, source.renderFragments.size)
        assertEquals(8, nativeFragmentInlineCandidates(source).size)
    }
    @Test fun previewRejectsStaleMetadataUntilTheRequestedChapterHasLoaded() {
        val chapters = listOf(Chapter("OPS/a.xhtml", "A"), Chapter("OPS/b.xhtml", "B"))
        val oldSource = parse(table)
        assertNull(nativeOriginalPreviewSource(chapters, position = 1, loadedChapter = 0, oldSource))
        assertNull(nativeOriginalPreviewSource(chapters, position = 1, loadedChapter = -1, oldSource))
        val freshSource = parse("<p>B source</p>$table")
        val preview = nativeOriginalPreviewSource(chapters, position = 1, loadedChapter = 1, freshSource)!!
        assertEquals(chapters[1], preview.chapter)
        assertEquals(freshSource.renderFragments, preview.fragments)
        assertNotEquals(oldSource.renderFragments, preview.fragments)
        assertNull(nativeOriginalPreviewSource(chapters, position = 2, loadedChapter = 2, freshSource))
        assertNull(nativeOriginalPreviewSource(chapters, position = 1, loadedChapter = 1, parse("<p>No fragments</p>")))
    }

}
