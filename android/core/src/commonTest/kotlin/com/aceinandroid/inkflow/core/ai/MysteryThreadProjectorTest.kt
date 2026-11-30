package com.aceinandroid.inkflow.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MysteryThreadProjectorTest {
    private fun row(id: String, kind: String, offset: Int, vararg refs: String, stage: String = "") =
        BookMaterial(id, 1, "fiction.$kind", "Shared title", "", "", .5, "textFact",
            listOf(BookMaterialSource("chapter", "Chapter", "", "quote", .4, 2, offset)),
            story = StoryAtlasMetadata(workId = "work", arcId = "arc", mysteryIds = refs.toList(), stage = stage))

    private val root = row("question", "mystery", 10)
    private val second = root.copy(id = "other")
    private val clue = row("z", "clue", 20, "question", "other", "other")
    private val reveal = row("a", "event", 50, "question", stage = "stage.revelation")
    private fun project(vararg rows: BookMaterial, offset: Int = 50) =
        MysteryThreadProjector().project(1, .5, rows.toList(), 2, offset)

    @Test fun ordersSharedEvidenceBySourceAndNeverResolvesByInference() {
        val ordinary = row("event", "event", 21, "question", stage = "stage.resolution")
        val interpretation = reveal.copy(id = "guess", epistemicStatus = "agentInference")
        val threads = project(reveal, ordinary, second, clue, interpretation, root)
        assertEquals(listOf(clue, ordinary, reveal, interpretation), threads.getValue(root.id).links.map { it.material })
        assertEquals(listOf(MysteryLinkKind.CLUE, MysteryLinkKind.EVENT, MysteryLinkKind.REVELATION, MysteryLinkKind.EVENT),
            threads.getValue(root.id).links.map { it.kind })
        assertEquals(listOf(clue), threads.getValue(second.id).links.map { it.material })
    }

    @Test fun reprojectsAtExactOffsetAndDropsLinksWhenEitherEndpointDisappears() {
        assertTrue(project(root, clue, reveal, offset = 9).isEmpty())
        assertEquals(listOf(clue), project(root, clue, reveal, offset = 49).getValue(root.id).links.map { it.material })
        assertTrue(project(root, clue.copy(status = "deleted"), reveal.copy(visibleFromProgress = .6)).getValue(root.id).links.isEmpty())
        assertEquals(setOf(second.id), project(root.copy(status = "deleted"), second, clue, reveal).keys)
    }

    @Test fun ignoresInvalidEvidenceUnregisteredKindsAndUnrelatedScopes() {
        val threads = project(root, clue.copy(bookId = 2), clue.copy(sources = emptyList()),
            clue.copy(sources = clue.sources + clue.sources.first().copy(endOffset = 51)),
            clue.copy(story = clue.story!!.copy(workId = "other")), clue.copy(story = clue.story.copy(arcId = null)),
            row("text-only", "clue", 30, "Shared title"), row("orphan", "event", 33, "missing"),
            row("future-kind", "reveal", 35, "question"))
        assertTrue(threads.getValue(root.id).links.isEmpty())
    }
}
