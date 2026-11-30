package com.aceinandroid.inkflow.core.ai

import kotlin.test.*

class ReadingOutlineProjectorTest {
    private val projector = ReadingOutlineProjector()

    private fun material(id: String, kind: String = "wiki.concept", href: String = "chapter-1",
                         progress: Double = .3, chapter: Int = 1, endOffset: Int = 100) = BookMaterial(
        id, 1, kind, "Shared title", "Summary", "Body", progress, "textFact",
        listOf(BookMaterialSource(href, "Chapter", "epubcfi(/6/2!/4/2)", "Exact evidence", progress,
            chapter, endOffset)))

    private fun List<ReadingOutlineEntry>.allMaterials() = flatMap { listOf(it.material) + it.children }

    @Test fun bookIsolationAppliesBeforeGroupingAndDeduplication() {
        val chapter = material("root", "wiki.chapter")
        val leaf = material("leaf")
        val otherBook = chapter.copy(bookId = 2)
        val input = listOf(otherBook, leaf, chapter, leaf.copy(bookId = 2))
        assertEquals(listOf(ReadingOutlineEntry(chapter, listOf(leaf))), projector.project(1, .5, input))
        assertEquals(listOf(ReadingOutlineEntry(otherBook, listOf(leaf.copy(bookId = 2)))),
            projector.project(2, .5, input))
        assertTrue(projector.project(3, 1.0, input).isEmpty())
    }

    @Test fun progressUsesExactDoubleBoundary() {
        val atBoundary = material("at", "wiki.chapter", progress = .300001)
        val beyond = material("beyond", progress = .300002)
        assertTrue(projector.project(1, .3, listOf(atBoundary, beyond)).isEmpty())
        assertEquals(listOf(atBoundary), projector.project(1, .300001, listOf(beyond, atBoundary)).allMaterials())
    }

    @Test fun sameChapterBoundaryIncludesExactEndpointAndRejectsUnknownOrLaterEndpoints() {
        val root = material("root", "wiki.chapter", endOffset = 99)
        val at = material("at", endOffset = 100)
        val after = material("after", endOffset = 101)
        val unknownOffset = material("unknown-offset", endOffset = -1)
        val unknownChapter = material("unknown-chapter", chapter = -1)
        val futureChapter = material("future-chapter", chapter = 2, endOffset = 0)
        val input = listOf(after, root, unknownOffset, at, unknownChapter, futureChapter)
        assertEquals(listOf(ReadingOutlineEntry(root, listOf(at))), projector.project(1, .5, input, 1, 100))
        assertTrue(projector.project(1, .5, input, 1, -1).isEmpty())
        assertEquals(listOf(root, at, after, unknownOffset).toSet(),
            projector.project(1, .5, input, 2, -1).allMaterials().toSet())
    }

    @Test fun everyDependencyMustBeReadAndHiddenRootLeavesNoInventedParent() {
        val leaf = material("leaf", progress = .2)
        val root = material("root", "wiki.chapter", progress = .4)
        val late = root.sources.first().copy(chapterIndex = 2, endOffset = 101)
        val unsafeRoot = root.copy(sources = leaf.sources + late)
        val unsafeLeaf = material("unsafe-leaf", progress = .4).copy(sources = leaf.sources + late)
        val input = listOf(unsafeRoot, unsafeLeaf, leaf)
        assertEquals(listOf(ReadingOutlineEntry(leaf)), projector.project(1, .5, input, 2, 100))
        assertEquals(listOf(ReadingOutlineEntry(unsafeRoot, listOf(leaf, unsafeLeaf))),
            projector.project(1, .5, input, 2, 101))
        assertEquals(listOf(ReadingOutlineEntry(leaf)), projector.project(1, .3, input))
    }

    @Test fun unknownKindsStatusesAndInvalidEvidenceStayInvisible() {
        val good = material("good")
        val invalid = listOf(
            good.copy(id = "future", kind = "wiki.future"),
            good.copy(id = "character", kind = "wiki.character"),
            good.copy(id = "atlas", kind = "fiction.event"),
            good.copy(id = "hidden", status = "hidden"),
            good.copy(id = "deleted", status = "deleted"),
            good.copy(id = "status", status = "future"),
            good.copy(id = "epistemic", epistemicStatus = "future"),
            good.copy(id = "missing", sources = emptyList()),
            good.copy(id = "blank", sources = good.sources.map { it.copy(text = " ") }),
            good.copy(id = "unanchored", sources = good.sources.map { it.copy(chapterHref = "", cfi = "") }),
            good.copy(id = "nan", visibleFromProgress = Double.NaN),
            good.copy(id = "nan-source", sources = good.sources.map { it.copy(progress = Double.NaN) }),
            good.copy(id = "late-source", sources = good.sources.map { it.copy(progress = .4) }),
        )
        assertEquals(listOf(ReadingOutlineEntry(good)), projector.project(1, 1.0, invalid + good))
        assertTrue(projector.project(1, 1.0, invalid).isEmpty())
    }

    @Test fun headingsAndAllKnownLeavesRemainAccessibleWithoutChapterRoots() {
        val kinds = listOf("wiki.overview", "wiki.part", "wiki.concept", "wiki.argument", "wiki.method",
            "wiki.theme", "wiki.question")
        val input = kinds.mapIndexed { index, kind -> material("$index", kind) }
        assertEquals(input.map { ReadingOutlineEntry(it) }, projector.project(1, .5, input.reversed()))
    }

    @Test fun chapterGroupingUsesOnlyMatchingFirstSourceHrefAndKeepsUnpairedConcepts() {
        val root = material("root", "wiki.chapter")
        val child = material("child")
        val other = material("other", href = "chapter-2")
        val secondaryMatch = material("secondary", href = "chapter-3").copy(sources = other.sources + child.sources)
        val rootSecondaryMatch = material("root-secondary", "wiki.chapter", href = "chapter-4")
            .copy(sources = material("unused", href = "chapter-4").sources + other.sources)
        val input = listOf(secondaryMatch, other, root, child, rootSecondaryMatch)
        assertEquals(listOf(
            ReadingOutlineEntry(other), ReadingOutlineEntry(root, listOf(child)),
            ReadingOutlineEntry(rootSecondaryMatch), ReadingOutlineEntry(secondaryMatch)),
            projector.project(1, .5, input))
    }

    @Test fun cfiOnlyAndWhitespaceHrefsNeverCreateParentage() {
        val root = material("root", "wiki.chapter", href = "")
        val leaf = material("leaf", href = "")
        val whitespace = material("space", href = " ")
        val cfiAsHref = material("cfi-href", href = root.sources.first().cfi)
        assertEquals(listOf(cfiAsHref, leaf, root, whitespace).map { ReadingOutlineEntry(it) },
            projector.project(1, .5, listOf(root, leaf, whitespace, cfiAsHref)))
    }

    @Test fun duplicateTitlesAndEvidencePreserveDistinctStableIds() {
        val first = material("root-a", "wiki.chapter")
        val second = material("root-b", "wiki.chapter")
        val leafA = material("leaf-a")
        val leafB = material("leaf-b")
        val result = projector.project(1, .5, listOf(second, leafB, first, leafA))
        assertEquals(listOf(ReadingOutlineEntry(first, listOf(leafA, leafB)), ReadingOutlineEntry(second)), result)
        assertEquals(setOf("root-a", "root-b", "leaf-a", "leaf-b"), result.allMaterials().map { it.id }.toSet())
    }

    @Test fun repeatedMaterialIdsAppearOnceAfterSafetyFiltering() {
        val root = material("root", "wiki.chapter")
        val leaf = material("leaf")
        val unsafeDuplicate = leaf.copy(sources = leaf.sources.map { it.copy(endOffset = 101) })
        val result = projector.project(1, .5, listOf(unsafeDuplicate, leaf, root, leaf, root), 1, 100)
        assertEquals(listOf(ReadingOutlineEntry(root, listOf(leaf))), result)
        assertEquals(result.allMaterials().size, result.allMaterials().map { it.id }.toSet().size)
    }

    @Test fun orderFollowsFirstSourceThenChapterOffsetAndIdIndependentlyOfInputOrder() {
        val first = material("z-first", "wiki.chapter", href = "first", progress = .1)
            .copy(visibleFromProgress = .5)
        val early = material("z-early", href = "first", progress = .11, endOffset = 20)
        val laterA = material("a-later", href = "first", progress = .11, endOffset = 30)
        val laterB = material("b-later", href = "first", progress = .11, endOffset = 30)
        val laterChapter = material("a-next-chapter", href = "unpaired", progress = .11, chapter = 2)
        val second = material("a-second", "wiki.chapter", href = "second", progress = .2)
        val input = listOf(laterB, second, early, laterChapter, first, laterA)
        val expected = listOf(ReadingOutlineEntry(first, listOf(early, laterA, laterB)),
            ReadingOutlineEntry(laterChapter), ReadingOutlineEntry(second))
        assertEquals(expected, projector.project(1, .5, input))
        assertEquals(expected, projector.project(1, .5, input.reversed()))
        for (offset in input.indices) {
            assertEquals(expected, projector.project(1, .5, input.drop(offset) + input.take(offset)))
        }
    }

    @Test fun callerMaterialsAndSourceListsAreUnchangedAndReused() {
        val sources = material("source").sources.toMutableList()
        val root = material("root", "wiki.chapter").copy(sources = sources)
        val leaf = material("leaf")
        val unknown = material("future", "wiki.future")
        val input = mutableListOf(leaf, unknown, root)
        val before = input.toList()
        val sourceBefore = sources.toList()
        val result = projector.project(1, .5, input)
        assertEquals(before, input)
        assertEquals(sourceBefore, sources)
        assertSame(root, result.single().material)
        assertSame(sources, result.single().material.sources)
        assertSame(leaf, result.single().children.single())
    }

    @Test fun invalidBoundaryFailsThroughExistingWikiContract() {
        for (boundary in listOf(Double.NaN, Double.POSITIVE_INFINITY, -.01, 1.01)) {
            assertFailsWith<IllegalArgumentException> { projector.project(1, boundary, emptyList()) }
        }
    }
}
