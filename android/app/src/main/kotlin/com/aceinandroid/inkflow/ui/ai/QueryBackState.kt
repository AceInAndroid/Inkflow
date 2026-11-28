package com.aceinandroid.inkflow.ui.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.ai.NativeBookSourceResolver

/** Local navigation only; never persisted, synced or treated as reading authorization. */
data class QueryBackReaderAnchor(
    val bookId: Long,
    val chapterIndex: Int,
    val offset: Int,
    val cfi: String = "",
    val layoutAnchor: String? = null,
)

data class QueryBackAiAnchor(
    val bookId: Long,
    val snapshot: ReadingContextSnapshot,
    val sessionId: String?,
    val messageId: String?,
    val draft: String,
    val firstVisibleItemIndex: Int,
    val firstVisibleItemScrollOffset: Int,
    val firstVisibleMessageId: String?,
    val bookTab: Boolean,
    val expanded: Boolean,
    val navigationAuthorization: NativeBookSourceResolver.NavigationAuthorization? = null,
    val sourceMessageViewportOffset: Int? = null,
) {
    /** Prefer the stable message key after a projection changes; keep its captured pixel offset. */
    fun scrollPosition(messageIds: List<String>): Pair<Int, Int>? {
        if (messageIds.isEmpty()) return null
        // Current-boundary actions may disappear while away, changing preceding row heights.
        // Keep the clicked source message at its original viewport position in that case.
        val sourceIndex = messageId?.let(messageIds::indexOf)?.takeIf { it >= 0 }
        if (sourceIndex != null && sourceMessageViewportOffset != null)
            return sourceIndex to -sourceMessageViewportOffset
        val keyedIndex = firstVisibleMessageId?.let(messageIds::indexOf)?.takeIf { it >= 0 }
        val index = keyedIndex ?: firstVisibleItemIndex.coerceIn(messageIds.indices)
        return index to firstVisibleItemScrollOffset.coerceAtLeast(0)
    }
}

data class QueryBackOrigin(val reader: QueryBackReaderAnchor, val ai: QueryBackAiAnchor)
data class QueryBackAiRestore(val revision: Long, val anchor: QueryBackAiAnchor)

/** Hoist with remember(book.id). Multiple sources share one original reading/workspace anchor. */
data class QueryBackState(
    val bookId: Long,
    val origin: QueryBackOrigin? = null,
    val restoreRequest: QueryBackAiRestore? = null,
    private val revision: Long = 0,
) {
    fun openSource(reader: QueryBackReaderAnchor, ai: QueryBackAiAnchor): QueryBackState {
        if (reader.bookId != bookId || ai.bookId != bookId || reader.chapterIndex < 0 || reader.offset < 0) return this
        return if (origin == null) copy(origin = QueryBackOrigin(reader, ai)) else this
    }

    /** Opening the workspace leaves the original reading return available until explicitly dismissed. */
    fun returnToAi(): QueryBackState = origin?.let {
        copy(restoreRequest = QueryBackAiRestore(revision + 1, it.ai), revision = revision + 1)
    } ?: this

    /** Explicit dismissal/new request or an invalid book/session; a bad quotation keeps the origin. */
    fun clear(): QueryBackState = copy(origin = null, restoreRequest = null)
}
