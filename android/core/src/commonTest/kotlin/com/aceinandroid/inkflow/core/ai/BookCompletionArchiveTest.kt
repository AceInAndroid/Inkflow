package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookCompletionArchiveTest {
    private val snapshot = ReadingContextSnapshot("Book", "Author", "Two", progressPercent = 40,
        readingProgress = .4, chapterIndex = 1, readOffset = 100)
    private val source = BookMaterialSource("two.xhtml", "Two", "epubcfi(/6/4!/4/2:40)",
        "safe", .3, chapterIndex = 1, endOffset = 40)
    private val binding = BookCompletionBinding.capture(7, "a".repeat(32), "b".repeat(64), snapshot, source)
    private val goal = ReadingOutcome("goal", 7, ReadingOutcomeKind.GOAL, "My goal", "active", 1)
    private val checkpoint = ReadingOutcome("checkpoint", 7, ReadingOutcomeKind.CHECKPOINT,
        "My checkpoint", "pending", 2, source)
    private val difficulty = ReadingOutcome("difficulty", 7, ReadingOutcomeKind.DIFFICULTY,
        "My difficulty", "unresolved", 3, source)
    private val card = ReadingOutcome("card", 7, ReadingOutcomeKind.CARD, "My card", "active", 4, source, 50)
    private val mystery = BookMaterial("mystery", 7, "fiction.mystery", "Unanswered", "", "",
        .3, "textFact", listOf(source), version = 7, story = StoryAtlasMetadata(stage = "unresolved"))
    private val input = BookCompletionInput(binding, "knowledge.argument",
        listOf(goal, checkpoint, difficulty, card), listOf(mystery))

    private fun preview(value: BookCompletionInput = input, now: Long = 100) =
        BookCompletionPolicy.preview(value, "My own summary", now)
    private fun creation(value: BookCompletionInput = input, now: Long = 100): BookCompletionChange =
        BookCompletionPolicy.complete(preview(value, now), value, null, null, true, now)
    private fun archive() = requireNotNull(creation().after)

    @Test fun futureMutationClockDoesNotMakeARecallCardDue() {
        val futureCard = card.copy(dueAt = 5_000)
        val local = input.copy(outcomes = listOf(futureCard))
        val displayed = preview(local, now = 100)
        assertNull(displayed.nextPlan.outcome)
        val archive = requireNotNull(BookCompletionPolicy.complete(displayed, local, null, null,
            true, now = 100, mutationAt = 10_000).after)
        assertEquals(100L, archive.completedAt)
        assertEquals(10_000L, archive.updatedAt)
        assertNull(archive.nextPlan.outcome)
        assertNotNull(BookCompletionPolicy.visible(archive, binding))
    }

    @Test fun mutationClockCannotPrecedeTheActualCompletionTime() {
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.complete(preview(), input, null, null, true, now = 100, mutationAt = 99)
        }
    }

    @Test fun previewIsLocalAndDoesNotCompleteAtOneHundredPercent() {
        val full = input.copy(binding = binding.copy(snapshot = snapshot.copy(
            progressPercent = 100, readingProgress = 1.0)))
        val before = full.copy(outcomes = full.outcomes.toList())
        val displayed = preview(full)
        assertEquals(before, full)
        assertEquals(input.outcomes.map { it.status }, full.outcomes.map { it.status })
        assertEquals(1.0, displayed.draft.binding.snapshot.readingProgress)
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.complete(displayed, full, null, null, false, 100)
        }
    }

    @Test fun explicitCompletionBelowOneHundredPercentRetainsExactSnapshotAndAnchor() {
        val completed = archive()
        assertEquals("completed", completed.state)
        assertEquals(binding, completed.draft.binding)
        assertEquals(.4, completed.draft.binding.snapshot.readingProgress)
        assertEquals(source, completed.draft.binding.anchor)
        assertEquals(snapshot, input.binding.snapshot)
    }

    @Test fun allTransitionsRequireSeparateExplicitAuthorization() {
        val completed = archive()
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.reopen(completed, completed, binding, false, 200)
        }
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.undo(creation(), completed, binding, false, 200)
        }
        val reopened = requireNotNull(BookCompletionPolicy.reopen(completed, completed, binding, true, 200).after)
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.complete(preview(), input, reopened, reopened, false, 300)
        }
    }

    @Test fun portableIdentityUsesBookKeyNotLocalIdSnapshotOrSourceRevision() {
        assertEquals(archive().id, BookCompletionPolicy.archiveId(" AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA "))
        val otherLocal = binding.copy(bookId = 99, snapshot = snapshot.copy(readOffset = 120))
        assertEquals(BookCompletionPolicy.archiveId(binding.bookKey), BookCompletionPolicy.archiveId(otherLocal.bookKey))
        assertNotEquals(archive().id, BookCompletionPolicy.archiveId("c".repeat(32)))
        assertFailsWith<IllegalArgumentException> { BookCompletionPolicy.archiveId("7") }
    }

    @Test fun invalidBookHashOrMissingExactCoordinatesFailClosed() {
        listOf(binding.copy(bookId = 0), binding.copy(bookKey = "A".repeat(32)),
            binding.copy(sourceHash = "not-a-hash"), binding.copy(snapshot = snapshot.copy(chapterIndex = -1)),
            binding.copy(snapshot = snapshot.copy(readOffset = -1)),
            binding.copy(snapshot = snapshot.copy(readingProgress = Double.NaN)),
            binding.copy(snapshot = snapshot.copy(selectionWithinBoundary = false))).forEach { bad ->
            assertFailsWith<IllegalArgumentException> { preview(input.copy(binding = bad)) }
        }
    }

    @Test fun unverifiedOrFutureAnchorCannotProduceADraft() {
        listOf(source.copy(cfi = ""), source.copy(text = ""), source.copy(chapterHref = ""),
            source.copy(endOffset = 101), source.copy(chapterIndex = 2),
            source.copy(progress = .5), source.copy(progress = Double.NaN),
            source.copy(endOffset = 1)).forEach { bad ->
            assertFailsWith<IllegalArgumentException> { preview(input.copy(binding = binding.copy(anchor = bad))) }
        }
    }

    @Test fun filtersCrossBookUnanchoredAndFutureOutcomesWithoutMutatingInputs() {
        val candidates = listOf(goal, goal.copy(id = "foreign", bookId = 8),
            checkpoint.copy(id = "no-source", source = null),
            checkpoint.copy(id = "later-progress", source = source.copy(progress = .41)),
            difficulty.copy(id = "later-chapter", source = source.copy(chapterIndex = 2, progress = .1)),
            card.copy(id = "later-offset", source = source.copy(endOffset = 101, progress = .4)))
        val displayed = preview(input.copy(outcomes = candidates))
        assertEquals(listOf(goal), displayed.draft.outcomes)
        assertEquals(6, candidates.size)
        assertEquals("pending", candidates[2].status)
    }

    @Test fun equalProgressDoesNotAuthorizeFutureCharacterOffsetsOrUnknownLocations() {
        val candidates = listOf(checkpoint.copy(source = source.copy(progress = .4, endOffset = 100)),
            difficulty.copy(source = source.copy(progress = .4, endOffset = 101)),
            card.copy(source = source.copy(chapterIndex = -1)))
        assertEquals(listOf("checkpoint"), preview(input.copy(outcomes = candidates)).draft.outcomes.map { it.id })
    }

    @Test fun materialsUseExistingProjectorAndKeepRevisionSeparateFromArchiveSchema() {
        val candidates = listOf(mystery, mystery.copy(id = "foreign", bookId = 8),
            mystery.copy(id = "unknown-kind", kind = "future.kind"),
            mystery.copy(id = "unknown-status", status = "future"),
            mystery.copy(id = "retracted", status = "retracted"),
            mystery.copy(id = "unknown-epistemic", epistemicStatus = "future"),
            mystery.copy(id = "future", sources = listOf(source.copy(endOffset = 101))),
            mystery.copy(id = "invalid", visibleFromProgress = Double.NaN))
        assertEquals(listOf(mystery), preview(input.copy(materials = candidates)).draft.materials)
        assertEquals(7, mystery.version)
        assertEquals("future", candidates[3].status)
    }

    @Test fun allSafeUnresolvedIncludingNotYetDueCardsAreRetained() {
        val futureCard = card.copy(id = "future-due", dueAt = 10_000)
        val displayed = preview(input.copy(outcomes = input.outcomes + futureCard))
        assertEquals(5, displayed.draft.outcomes.size)
        assertTrue(futureCard in displayed.draft.outcomes)
        assertEquals(card, displayed.nextPlan.outcome)
        assertEquals(listOf(mystery), displayed.draft.materials)
    }

    @Test fun resolvedCompletedAndUnknownOutcomeStatusesArePreservedWithoutRecommendation() {
        val rows = listOf(goal.copy(status = "completed"), checkpoint.copy(status = "completed"),
            difficulty.copy(status = "resolved"), card.copy(status = "future-status"))
        val value = input.copy(outcomes = rows)
        val completed = requireNotNull(creation(value).after)
        assertEquals(rows.associate { it.id to it.status }, completed.draft.outcomes.associate { it.id to it.status })
        assertNull(completed.nextPlan.outcome)
        val reopened = requireNotNull(BookCompletionPolicy.reopen(completed, completed, binding, true, 200).after)
        assertEquals(completed.draft, reopened.draft)
    }

    @Test fun recommendationsReuseClosurePolicyDueTimeAndDeterministicTieBreak() {
        val earlierId = card.copy(id = "a-card")
        val value = input.copy(outcomes = input.outcomes + earlierId)
        assertEquals(earlierId, preview(value).nextPlan.outcome)
        assertEquals(checkpoint, preview(input, 10).nextPlan.outcome)
        assertEquals(preview(value), preview(value.copy(outcomes = value.outcomes.reversed())))
    }

    @Test fun fictionDoesNotIntroduceQuizzesAndKeepsMystery() {
        val displayed = preview(input.copy(policyId = "fiction.immersion"))
        assertEquals(goal, displayed.nextPlan.outcome)
        assertEquals(listOf(mystery), displayed.draft.materials)
        assertFailsWith<IllegalArgumentException> { preview(input.copy(policyId = "future.policy")) }
    }

    @Test fun changedSnapshotBookOrSourceRequiresNewPreview() {
        val displayed = preview()
        listOf(binding.copy(bookId = 8), binding.copy(bookKey = "c".repeat(32)),
            binding.copy(sourceHash = "c".repeat(64)), binding.copy(snapshot = snapshot.copy(readOffset = 101)),
            binding.copy(snapshot = snapshot.copy(chapterTitle = "Renamed"))).forEach { changed ->
            assertFailsWith<IllegalArgumentException> {
                BookCompletionPolicy.complete(displayed, input.copy(binding = changed), null, null, true, 100)
            }
        }
    }

    @Test fun changedOutcomeVersionStatusOrNewSafeOutcomeInvalidatesDisplayedDraft() {
        listOf(input.copy(outcomes = input.outcomes.map { if (it.id == goal.id) it.copy(version = 2) else it }),
            input.copy(outcomes = input.outcomes.map { if (it.id == difficulty.id) it.copy(status = "resolved") else it }),
            input.copy(outcomes = input.outcomes + goal.copy(id = "new")),
            input.copy(materials = listOf(mystery.copy(body = "updated")))).forEach { fresh ->
            assertFailsWith<IllegalArgumentException> {
                BookCompletionPolicy.complete(preview(), fresh, null, null, true, 100)
            }
        }
    }

    @Test fun changedDueRecommendationRequiresRefreshingPreview() {
        val displayed = preview(input, 10)
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.complete(displayed, input, null, null, true, 100)
        }
    }

    @Test fun staleExpectedArchiveCannotOverwriteConcurrentChanges() {
        val completed = archive()
        val reopened = requireNotNull(BookCompletionPolicy.reopen(completed, completed, binding, true, 200).after)
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.complete(preview(), input, completed, reopened, true, 300)
        }
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.reopen(completed, reopened, binding, true, 300)
        }
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.complete(preview(), input, null, completed, true, 300)
        }
    }

    @Test fun completeReopenRecompleteAndUndoRetainUnresolvedStatusesAndStableIdentity() {
        val completed = archive()
        val reopen = BookCompletionPolicy.reopen(completed, completed, binding, true, 200)
        val reopened = requireNotNull(reopen.after)
        assertEquals("reopened", reopened.state)
        assertEquals(2L, reopened.revision)
        assertEquals(completed.draft, reopened.draft)
        val again = requireNotNull(BookCompletionPolicy.complete(preview(), input, reopened, reopened, true, 300).after)
        assertEquals(completed.id, again.id)
        assertEquals(3L, again.revision)
        assertEquals(completed.draft, again.draft)
        val undone = requireNotNull(BookCompletionPolicy.undo(reopen, reopened, binding, true, 400).after)
        assertEquals("completed", undone.state)
        assertEquals(3L, undone.revision)
        assertEquals(completed.draft, undone.draft)
        assertEquals("pending", undone.draft.outcomes.single { it.id == checkpoint.id }.status)
        assertEquals("unresolved", undone.draft.outcomes.single { it.id == difficulty.id }.status)
        assertEquals(listOf(mystery), undone.draft.materials)
    }

    @Test fun undoCreationProposesDeletionAndStaleUndoIsRejected() {
        val change = creation()
        val completed = requireNotNull(change.after)
        val deletion = BookCompletionPolicy.undo(change, completed, binding, true, 200)
        assertEquals(completed, deletion.before)
        assertNull(deletion.after)
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.undo(change, completed.copy(revision = 2), binding, true, 300)
        }
    }

    @Test fun unknownArchiveVersionOrStateStaysOpaqueAndCannotBeOverwrittenOrUndone() {
        val completed = archive()
        listOf(completed.copy(schemaVersion = 2), completed.copy(state = "future-state")).forEach { opaque ->
            assertNull(BookCompletionPolicy.visible(opaque, binding))
            assertFailsWith<IllegalArgumentException> {
                BookCompletionPolicy.reopen(opaque, opaque, binding, true, 200)
            }
            assertFailsWith<IllegalArgumentException> {
                BookCompletionPolicy.complete(preview(), input, opaque, opaque, true, 200)
            }
            assertFailsWith<IllegalArgumentException> {
                BookCompletionPolicy.undo(BookCompletionChange(null, opaque), opaque, binding, true, 200)
            }
            assertEquals(completed.draft, opaque.draft)
            assertTrue(opaque.schemaVersion == 2 || opaque.state == "future-state")
        }
    }

    @Test fun archiveIsHiddenOnRegressionIncludingSameProgressEarlierCharacter() {
        val completed = archive()
        listOf(binding.copy(snapshot = snapshot.copy(readOffset = 99)),
            binding.copy(snapshot = snapshot.copy(readingProgress = .39)),
            binding.copy(snapshot = snapshot.copy(chapterIndex = 0), anchor = source.copy(chapterIndex = 0)),
            binding.copy(sourceHash = "c".repeat(64)), binding.copy(bookKey = "c".repeat(32)),
            binding.copy(bookId = 8)).forEach { at ->
            assertNull(BookCompletionPolicy.visible(completed, at))
            assertFailsWith<IllegalArgumentException> {
                BookCompletionPolicy.reopen(completed, completed, at, true, 200)
            }
        }
        assertNotNull(BookCompletionPolicy.visible(completed, binding.copy(
            snapshot = snapshot.copy(readOffset = 101, readingProgress = .41))))
    }

    @Test fun historicalPlanDoesNotReplaceFreshLiveRecommendation() {
        val completed = archive()
        assertEquals(card, requireNotNull(BookCompletionPolicy.visible(completed, binding)).nextPlan.outcome)
        val fresh = preview(input.copy(outcomes = input.outcomes.map {
            if (it.kind == ReadingOutcomeKind.CARD) it.copy(status = "mastered", version = 5) else it
        }), 200)
        assertEquals(checkpoint, fresh.nextPlan.outcome)
        assertEquals("active", completed.draft.outcomes.single { it.id == card.id }.status)
    }

    @Test fun invalidClockRevisionAndUnsupportedTransitionsCannotCreateArchives() {
        val completed = archive()
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.complete(preview(), input, completed, completed, true, 200)
        }
        listOf(-1L, 100L).forEach { now ->
            assertFailsWith<IllegalArgumentException> {
                BookCompletionPolicy.reopen(completed, completed, binding, true, now)
            }
        }
        val overflow = completed.copy(revision = Long.MAX_VALUE)
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.reopen(overflow, overflow, binding, true, 200)
        }
        assertNull(BookCompletionPolicy.visible(completed.copy(revision = 0), binding))
        assertNull(BookCompletionPolicy.visible(completed.copy(updatedAt = 99), binding))
    }

    @Test fun duplicateOrOverBudgetRetainedDataIsRejectedWithoutSilentTruncation() {
        assertFailsWith<IllegalArgumentException> { preview(input.copy(outcomes = listOf(goal, goal))) }
        assertFailsWith<IllegalArgumentException> { preview(input.copy(materials = listOf(mystery, mystery))) }
        assertFailsWith<IllegalArgumentException> {
            preview(input.copy(outcomes = (0..BookCompletionPolicy.MAX_ITEMS).map { goal.copy(id = "g$it") }))
        }
        assertFailsWith<IllegalArgumentException> {
            preview(input.copy(materials = listOf(mystery.copy(body = "x".repeat(BookCompletionPolicy.MAX_TEXT_CHARS)))))
        }
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.preview(input, "x".repeat(10_001), 100)
        }
    }

    @Test fun draftCopiesMutableInputsIncludingNestedSourceAndStoryLists() {
        val outcomes = input.outcomes.toMutableList()
        val sources = mutableListOf(source)
        val participants = mutableListOf("A")
        val mysteryIds = mutableListOf("m")
        val materials = mutableListOf(mystery.copy(sources = sources,
            story = StoryAtlasMetadata(participants = participants, mysteryIds = mysteryIds)))
        val displayed = preview(input.copy(outcomes = outcomes, materials = materials))
        outcomes.clear()
        sources.clear()
        participants.add("B")
        mysteryIds.clear()
        materials.clear()
        assertEquals(4, displayed.draft.outcomes.size)
        val retained = displayed.draft.materials.single()
        assertEquals(listOf(source), retained.sources)
        assertEquals(listOf("A"), retained.story?.participants)
        assertEquals(listOf("m"), retained.story?.mysteryIds)
    }

    @Test fun forgedUnsafeArchiveAndDraftCannotBypassFreshProjection() {
        val shown = preview()
        val unsafe = shown.draft.copy(outcomes = shown.draft.outcomes + difficulty.copy(id = "future",
            source = source.copy(endOffset = 101)))
        assertFailsWith<IllegalArgumentException> {
            BookCompletionPolicy.complete(shown.copy(draft = unsafe), input, null, null, true, 100)
        }
        assertNull(BookCompletionPolicy.visible(archive().copy(draft = unsafe), binding))
    }
}
