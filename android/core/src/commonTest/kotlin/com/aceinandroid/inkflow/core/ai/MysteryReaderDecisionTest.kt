package com.aceinandroid.inkflow.core.ai

import kotlin.test.*

class MysteryReaderDecisionTest {
    private val resolved = MysteryReaderDecision(MysteryResolution.RESOLVED, .8, 4, 80, 100)

    @Test fun progressAndExactCursorBothGateReaderDecision() {
        assertNull(MysteryDecisionPolicy.visible(resolved, .79, 5, 0))
        assertNull(MysteryDecisionPolicy.visible(resolved, .8, 3, 1000))
        assertNull(MysteryDecisionPolicy.visible(resolved, .8, 4, 79))
        assertEquals(resolved, MysteryDecisionPolicy.visible(resolved, .8, 4, 80))
        assertEquals(resolved, MysteryDecisionPolicy.visible(resolved, .9, 5, 0))
        assertEquals(resolved, MysteryDecisionPolicy.visible(resolved, 1.0))
    }

    @Test fun missingOrUnknownCursorDoesNotInventVisibleDecision() {
        assertNull(MysteryDecisionPolicy.visible(null, 1.0))
        assertNull(MysteryDecisionPolicy.visible(resolved, 1.0, 4, -1))
    }

    @Test fun rejectsMalformedBoundariesAndPortableState() {
        for (progress in listOf(Double.NaN, Double.POSITIVE_INFINITY, -.1, 1.1)) {
            assertFailsWith<IllegalArgumentException> { resolved.copy(progress = progress) }
            assertFailsWith<IllegalArgumentException> { MysteryDecisionPolicy.visible(resolved, progress) }
        }
        assertFailsWith<IllegalArgumentException> { resolved.copy(chapterIndex = -1) }
        assertFailsWith<IllegalArgumentException> { resolved.copy(readOffset = -1) }
        assertFailsWith<IllegalArgumentException> { resolved.copy(updatedAt = -1) }
    }

    @Test fun revelationNeverResolvesAMysteryWithoutReaderAction() {
        val mystery = BookMaterial("m", 1, "fiction.mystery", "Question", "", "", .1, "agentInference",
            listOf(BookMaterialSource("one", "One", "", "quote", .1, 0, 5)), story = StoryAtlasMetadata(stage = "stage.resolution"))
        val reveal = mystery.copy(id = "event", kind = "fiction.event", epistemicStatus = "textFact",
            story = StoryAtlasMetadata(stage = "stage.revelation", mysteryIds = listOf("m")))
        val projector = MysteryThreadProjector()
        assertEquals(MysteryResolution.OPEN, projector.project(1, 1.0, listOf(mystery, reveal), -1, -1)["m"]!!.readerResolution)
        val decided = mystery.copy(story = mystery.story!!.copy(readerDecision = resolved))
        assertEquals(MysteryResolution.OPEN, projector.project(1, .8, listOf(decided, reveal), 4, 79)["m"]!!.readerResolution)
        assertEquals(MysteryResolution.RESOLVED, projector.project(1, .8, listOf(decided, reveal), 4, 80)["m"]!!.readerResolution)
        val reopened = decided.copy(story = decided.story!!.copy(readerDecision = resolved.copy(resolution = MysteryResolution.OPEN)))
        assertEquals(MysteryResolution.OPEN, projector.project(1, .8, listOf(reopened, reveal), 4, 80)["m"]!!.readerResolution)
    }
}
