package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.sync.ReadingAgentDelta

/** The adapter must verify the hash, exact snapshot and anchor against the actual book. */
data class BookCompletionBinding(
    val bookId: Long,
    val bookKey: String,
    val sourceHash: String,
    val snapshot: ReadingContextSnapshot,
    val anchor: BookMaterialSource,
) {
    fun validate(): BookCompletionBinding = apply {
        require(bookId > 0 && ReadingAgentDelta.bookKey(bookKey) == bookKey) { "Invalid book identity" }
        require(sourceHash.matches(Regex("[a-f0-9]{64}"))) { "Invalid source hash" }
        require(snapshot.readingProgress.isFinite() && snapshot.readingProgress in 0.0..1.0 &&
            snapshot.progressPercent in 0..100 && snapshot.chapterIndex >= 0 && snapshot.readOffset >= 0 &&
            snapshot.selectionWithinBoundary) { "Invalid completion snapshot" }
        require(BookCompletionPolicy.safeSource(anchor, snapshot)) { "Unsafe completion anchor" }
    }

    companion object {
        fun capture(bookId: Long, bookMd5: String, sourceHash: String,
                    snapshot: ReadingContextSnapshot, anchor: BookMaterialSource): BookCompletionBinding =
            BookCompletionBinding(bookId,
                requireNotNull(ReadingAgentDelta.bookKey(bookMd5)) { "Invalid book identity" },
                sourceHash.trim().lowercase(), snapshot, anchor).validate()
    }
}

/** Existing domain objects are inputs, not a second outcome store. Supply fresh rows at commit time. */
data class BookCompletionInput(
    val binding: BookCompletionBinding,
    val policyId: String,
    val outcomes: List<ReadingOutcome> = emptyList(),
    val materials: List<BookMaterial> = emptyList(),
)

data class BookCompletionDraft(
    val binding: BookCompletionBinding,
    val policyId: String,
    val userSummary: String,
    val outcomes: List<ReadingOutcome>,
    val materials: List<BookMaterial>,
)

data class BookCompletionPreview(val draft: BookCompletionDraft, val nextPlan: NextReadingAction)

/** Payload for the existing v22 Artifact, NOT a new row model or database.
 * [state] is independent of the Artifact lifecycle (active/resolved/retracted).
 * Unknown versions/states can be represented, but never interpreted or overwritten by this policy.
 */
data class BookCompletionArchive(
    val draft: BookCompletionDraft,
    val nextPlan: NextReadingAction,
    val completedAt: Long,
    val updatedAt: Long,
    val revision: Long = 1,
    val state: String = "completed",
    val schemaVersion: Int = BookCompletionPolicy.SCHEMA_VERSION,
) {
    val id: String get() = BookCompletionPolicy.archiveId(draft.binding.bookKey)
}

/** A proposal only. NativeReadingActions must atomically journal and persist it, with its usual undo TTL. */
data class BookCompletionChange(val before: BookCompletionArchive?, val after: BookCompletionArchive?)

/** Pure, deterministic, local policy. No progress setters, database, clock, task, or gateway access. */
object BookCompletionPolicy {
    const val KIND = "reading.book_completion"
    const val MODULE_ID = "reading.completion"
    const val SCHEMA_VERSION = 1
    const val MAX_ITEMS = 512
    const val MAX_TEXT_CHARS = 256_000
    private val registry = ClosurePolicyRegistry()

    /** One portable slot per book; source hash and snapshot are validated separately, never put in the ID. */
    fun archiveId(bookMd5: String): String = "native.book.completion.v1:" +
        requireNotNull(ReadingAgentDelta.bookKey(bookMd5)) { "Invalid book identity" }

    fun preview(input: BookCompletionInput, userSummary: String = "", now: Long): BookCompletionPreview {
        val binding = input.binding.validate()
        require(now >= 0 && userSummary.length <= 10_000) { "Invalid completion draft" }
        val policy = requireNotNull(registry.find(input.policyId)) { "Unknown closure policy" }
        val snapshot = binding.snapshot
        val projector = BookWikiProjector()
        val outcomes = input.outcomes.filter { outcome ->
            outcome.bookId == binding.bookId && (outcome.source?.let { source ->
                safeSource(source, snapshot) && projector.visible(binding.bookId, snapshot.readingProgress,
                    listOf(BookMaterial(outcome.id, outcome.bookId, "wiki.memory", outcome.title, "", "",
                        source.progress, "userReflection", listOf(source))),
                    snapshot.chapterIndex, snapshot.readOffset).isNotEmpty()
            } ?: (outcome.kind == ReadingOutcomeKind.GOAL))
        }.sortedWith(compareBy<ReadingOutcome> { it.kind.ordinal }.thenBy { it.id }).toList()
        val materials = projector.visible(binding.bookId, snapshot.readingProgress, input.materials,
            snapshot.chapterIndex, snapshot.readOffset).filter { item ->
            item.sources.all { safeSource(it, snapshot) }
        }.map { item -> item.copy(sources = item.sources.toList(), story = item.story?.let {
            it.copy(participants = it.participants.toList(), mysteryIds = it.mysteryIds.toList())
        }) }
        require(outcomes.size + materials.size <= MAX_ITEMS) { "Completion item budget exceeded" }
        require(outcomes.map { it.id }.distinct().size == outcomes.size &&
            materials.map { it.id }.distinct().size == materials.size) { "Duplicate completion identity" }
        require(outcomes.all { it.id.isNotBlank() && it.status.isNotBlank() && it.version >= 0 } &&
            materials.all { it.id.isNotBlank() && it.version >= 1 }) { "Invalid completion item" }
        // Count all retained strings, including metadata. Never truncate retained unresolved items.
        val draft = BookCompletionDraft(binding, policy.id, userSummary, outcomes, materials)
        require(textSize(draft) <= MAX_TEXT_CHARS) { "Completion text budget exceeded" }
        return BookCompletionPreview(draft, NextReadingActionResolver().resolve(binding.bookId, policy,
            outcomes, now, snapshot.readingProgress, snapshot.chapterIndex, snapshot.readOffset))
    }

    /** Fresh input and expected/current rows must be captured inside the future action transaction. */
    fun complete(displayed: BookCompletionPreview, fresh: BookCompletionInput,
                 expected: BookCompletionArchive?, current: BookCompletionArchive?,
                 authorized: Boolean, now: Long, mutationAt: Long = now): BookCompletionChange {
        require(authorized) { "Completion authorization required" }
        require(mutationAt >= now) { "Invalid completion mutation clock" }
        val checked = preview(fresh, displayed.draft.userSummary, now)
        require(displayed == checked) { "Completion preview changed" }
        require(expected == current) { "Completion archive conflict" }
        if (current != null) {
            requireVisible(current, fresh.binding)
            require(current.state == "reopened") { "Book already completed" }
        }
        val revision = nextRevision(current, mutationAt)
        return BookCompletionChange(current, BookCompletionArchive(checked.draft, checked.nextPlan,
            completedAt = now, updatedAt = mutationAt, revision = revision))
    }

    fun reopen(expected: BookCompletionArchive, current: BookCompletionArchive,
               binding: BookCompletionBinding, authorized: Boolean, now: Long): BookCompletionChange {
        require(authorized) { "Reopen authorization required" }
        require(expected == current) { "Completion archive conflict" }
        requireVisible(current, binding)
        require(current.state == "completed") { "Book is not completed" }
        return BookCompletionChange(current, current.copy(state = "reopened",
            revision = nextRevision(current, now), updatedAt = now))
    }

    /** Use only a trusted, unexpired action-journal change, never UI-supplied before/after images.
     * Undo of creation proposes deletion; the adapter MUST emit the existing artifact sync tombstone.
     * Updates get a fresh monotonic revision to avoid an ABA conflict after undo.
     */
    fun undo(change: BookCompletionChange, current: BookCompletionArchive,
             binding: BookCompletionBinding, authorized: Boolean, now: Long): BookCompletionChange {
        require(authorized) { "Undo authorization required" }
        require(change.after == current) { "Completion undo conflict" }
        requireVisible(current, binding)
        val revision = nextRevision(current, now)
        val restored = change.before?.let { previous ->
            requireVisible(previous, binding)
            require(previous.id == current.id && previous.revision < current.revision) { "Invalid undo history" }
            previous.copy(revision = revision, updatedAt = now)
        }
        return BookCompletionChange(current, restored)
    }

    /** Historical archive preview only. For a live next action call preview with fresh outcomes instead. */
    fun visible(archive: BookCompletionArchive, binding: BookCompletionBinding): BookCompletionPreview? =
        runCatching {
            requireVisible(archive, binding)
            BookCompletionPreview(archive.draft, archive.nextPlan)
        }.getOrNull()

    private fun requireVisible(archive: BookCompletionArchive, binding: BookCompletionBinding) {
        binding.validate()
        require(archive.schemaVersion == SCHEMA_VERSION && archive.state in setOf("completed", "reopened")) {
            "Unsupported completion archive"
        }
        require(archive.revision > 0 && archive.completedAt >= 0 && archive.updatedAt >= archive.completedAt) {
            "Invalid completion revision"
        }
        val captured = archive.draft.binding.validate()
        require(captured.bookId == binding.bookId && captured.bookKey == binding.bookKey &&
            captured.sourceHash == binding.sourceHash) { "Completion source changed" }
        val before = captured.snapshot
        val at = binding.snapshot
        require(at.readingProgress >= before.readingProgress && at.chapterIndex >= before.chapterIndex &&
            (at.chapterIndex > before.chapterIndex || at.readOffset >= before.readOffset)) { "Archive beyond boundary" }
        val rechecked = preview(BookCompletionInput(captured, archive.draft.policyId,
            archive.draft.outcomes, archive.draft.materials), archive.draft.userSummary, archive.completedAt)
        require(rechecked == BookCompletionPreview(archive.draft, archive.nextPlan)) { "Unsafe completion archive" }
    }

    private fun nextRevision(current: BookCompletionArchive?, now: Long): Long {
        require(now >= 0 && (current == null || (now > current.updatedAt && current.revision < Long.MAX_VALUE))) {
            "Invalid completion clock or revision"
        }
        return (current?.revision ?: 0) + 1
    }

    internal fun safeSource(source: BookMaterialSource, snapshot: ReadingContextSnapshot): Boolean =
        source.text.isNotBlank() && source.chapterHref.isNotBlank() && source.cfi.isNotBlank() &&
            source.progress.isFinite() && source.progress in 0.0..snapshot.readingProgress &&
            source.chapterIndex in 0..snapshot.chapterIndex && source.endOffset >= source.text.length &&
            (source.chapterIndex < snapshot.chapterIndex || source.endOffset <= snapshot.readOffset)

    private fun textSize(draft: BookCompletionDraft): Long {
        fun sourceSize(source: BookMaterialSource): Long = listOf(source.chapterHref, source.chapterTitle,
            source.cfi, source.text).sumOf { it.length.toLong() }
        val snapshot = draft.binding.snapshot
        return listOf(draft.userSummary, draft.policyId, draft.binding.bookKey, draft.binding.sourceHash,
            snapshot.bookTitle, snapshot.bookAuthor, snapshot.chapterTitle, snapshot.selectedText.orEmpty(),
            snapshot.precedingContext).sumOf { it.length.toLong() } + sourceSize(draft.binding.anchor) +
            draft.outcomes.sumOf { item ->
                item.id.length.toLong() + item.title.length + item.status.length + (item.source?.let(::sourceSize) ?: 0)
            } + draft.materials.sumOf { item ->
                listOf(item.id, item.kind, item.title, item.summary, item.body, item.epistemicStatus, item.status)
                    .sumOf { it.length.toLong() } + item.sources.sumOf(::sourceSize) +
                    (item.relationship?.let { it.from.length.toLong() + it.to.length + it.relation.length } ?: 0) +
                    (item.story?.let { story -> (story.participants + story.mysteryIds + listOf(story.importance,
                        story.stage, story.track, story.workId.orEmpty(), story.arcId.orEmpty()))
                        .sumOf { it.length.toLong() } } ?: 0)
            }
    }
}
