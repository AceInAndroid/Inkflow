package com.aceinandroid.inkflow.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StableMysteryReferenceTest {
    private val structure = ReadingStructureUnit(ReadingStructureChapter("later", "Chapter 2"),
        ReadingChapterSemanticKind.NARRATIVE, "work", null, "case", "later-scene")
    private val root = BookMaterial("imported:original-mystery-id", 7, "fiction.mystery", "Same title", "", "", .25,
        "textFact", listOf(BookMaterialSource("earlier", "Chapter 1", "", "An unanswered question.", .25, 0, 24)),
        story = StoryAtlasMetadata(workId = "work", arcId = "case"))
    private fun resolve(ref: StableMysteryReference = StableMysteryReference(root.id), target: BookMaterial = root,
                        candidates: List<BookMaterial> = listOf(target)) =
        StableMysteryReferences.resolve(7, listOf(ref), candidates, structure)

    @Test fun preservesOriginalIdsAcrossChaptersAndProjectsOnlyAtBothEvidenceBoundaries() {
        val id = resolve().single()
        assertEquals(root.id, id)
        val clue = root.copy(id = "new-clue", kind = "fiction.clue", visibleFromProgress = .5,
            sources = listOf(BookMaterialSource("later", "Chapter 2", "", "An explicit clue.", .5, 1, 17)),
            story = root.story!!.copy(mysteryIds = listOf(id)))
        val projector = MysteryThreadProjector()
        assertTrue(projector.project(7, .5, listOf(root, clue), 1, 16).getValue(id).links.isEmpty())
        assertEquals(listOf(clue), projector.project(7, .5, listOf(root, clue), 1, 17).getValue(id).links.map { it.material })
        assertTrue(projector.project(7, .5, listOf(root.copy(status = "deleted"), clue), 1, 17).isEmpty())
    }

    @Test fun rejectsUnknownIdsVersionsDuplicatesAndNeverMatchesByTitle() {
        for (ref in listOf(StableMysteryReference(root.title), StableMysteryReference("missing"),
            StableMysteryReference(" ${root.id}"), StableMysteryReference(root.id, 2))) {
            assertFailsWith<IllegalArgumentException> { resolve(ref) }
        }
        assertFailsWith<IllegalArgumentException> { resolve(candidates = listOf(root, root)) }
        assertFailsWith<IllegalArgumentException> {
            StableMysteryReferences.resolve(7, List(2) { StableMysteryReference(root.id) }, listOf(root), structure)
        }
        assertEquals(emptyList(), StableMysteryReferences.resolve(7, emptyList(), listOf(root), structure))
    }

    @Test fun rejectsCrossBookWrongKindInactiveAndMismatchedWorkOrCase() {
        for (target in listOf(root.copy(bookId = 8), root.copy(kind = "fiction.event"), root.copy(status = "hidden"),
            root.copy(sources = emptyList()), root.copy(story = null),
            root.copy(story = root.story!!.copy(workId = "other")), root.copy(story = root.story.copy(arcId = "other")))) {
            assertFailsWith<IllegalArgumentException> { resolve(target = target) }
        }
        assertFailsWith<IllegalArgumentException> {
            StableMysteryReferences.resolve(7, listOf(StableMysteryReference(root.id)), listOf(root), null)
        }
    }
}
