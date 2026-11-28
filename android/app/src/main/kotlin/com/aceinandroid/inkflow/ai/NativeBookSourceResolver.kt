package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.EpubCfi
import com.aceinandroid.inkflow.StoredBook
import java.io.File
import java.security.MessageDigest
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.BookMaterialSource
import com.aceinandroid.inkflow.core.ai.BookViewAuthorization

/** Revalidate persisted Evidence against the actual book, including the current spoiler grant. */
class NativeBookSourceResolver(private val store: BookStore) {
    /** Process-local capability for source display only. Its boundary can only come from BookStore. */
    class NavigationAuthorization private constructor(
        private val bookId: Long,
        private val path: String,
        private val contentHash: String,
        private val snapshot: ReadingContextSnapshot,
        internal val progress: Double,
        internal val chapterIndex: Int,
        internal val readOffset: Int,
    ) {
        internal fun matches(book: StoredBook, candidate: ReadingContextSnapshot): Boolean =
            book.id == bookId && book.file.canonicalPath == path && candidate == snapshot &&
                hash(book.file) == contentHash

        companion object {
            internal fun capture(store: BookStore, bookId: Long, snapshot: ReadingContextSnapshot): NavigationAuthorization {
                val book = store.all().first { it.id == bookId }
                require(book.progress.isFinite() && book.progress in 0.0..1.0)
                require(snapshot.readingProgress.isFinite() && snapshot.readingProgress in 0.0..1.0)
                val document = BookParser.inspect(book.file, book.title)
                require(book.position in document.chapters.indices && snapshot.chapterIndex in document.chapters.indices)
                require(snapshot.readOffset >= 0)
                val savedOffset = if (book.format == "epub") {
                    require(book.cfi.isNotBlank() && EpubCfi.chapterIndex(book.cfi, document.chapters) == book.position)
                    requireNotNull(BookParser.readEpubText(book.file, document.chapters[book.position]).offsetForCfi(book.cfi))
                } else store.textOffset(bookId, book.position)
                require(savedOffset >= 0)
                // A larger caller snapshot cannot widen the actual persisted reading cursor/progress.
                val chapter = minOf(book.position, snapshot.chapterIndex)
                val offset = when {
                    book.position == snapshot.chapterIndex -> minOf(savedOffset, snapshot.readOffset)
                    chapter == book.position -> savedOffset
                    else -> snapshot.readOffset
                }
                return NavigationAuthorization(bookId, book.file.canonicalPath, hash(book.file), snapshot,
                    minOf(book.progress, snapshot.readingProgress), chapter, offset)
            }

            private fun hash(file: File): String {
                val digest = MessageDigest.getInstance("SHA-256")
                file.inputStream().buffered().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        digest.update(buffer, 0, count)
                    }
                }
                return digest.digest().joinToString("") { "%02x".format(it) }
            }
        }
    }

    fun captureNavigationAuthorization(bookId: Long, snapshot: ReadingContextSnapshot): NavigationAuthorization? =
        runCatching { NavigationAuthorization.capture(store, bookId, snapshot) }.getOrNull()

    fun resolve(bookId: Long, source: BookMaterialSource, snapshot: ReadingContextSnapshot,
                viewAuthorization: BookViewAuthorization? = null,
                navigationAuthorization: NavigationAuthorization? = null): BookMaterialSource? = runCatching {
        require(viewAuthorization == null || viewAuthorization.bookId == bookId && viewAuthorization.userConfirmed)
        val book = store.all().first { it.id == bookId }
        require(navigationAuthorization == null || navigationAuthorization.matches(book, snapshot))
        if (viewAuthorization == null) {
            val progress = navigationAuthorization?.progress ?: minOf(book.progress, snapshot.readingProgress)
            val chapterIndex = navigationAuthorization?.chapterIndex ?: snapshot.chapterIndex
            val readOffset = navigationAuthorization?.readOffset ?: snapshot.readOffset
            require(source.progress <= progress)
            if (chapterIndex >= 0) require(source.chapterIndex in 0..chapterIndex &&
                (source.chapterIndex < chapterIndex || source.endOffset in 0..readOffset))
        }
        require(source.progress.isFinite() && source.progress in 0.0..1.0 && source.text.isNotBlank())
        val document = BookParser.inspect(book.file, book.title)
        val chapter = document.chapters.getOrNull(source.chapterIndex) ?: return null
        require(chapter.path == source.chapterHref)
        val text = BookParser.readChapter(book.file, chapter)
        val start = source.endOffset - source.text.length
        require(start >= 0 && source.endOffset <= text.length && text.substring(start, source.endOffset) == source.text)
        source
    }.getOrNull()
}
