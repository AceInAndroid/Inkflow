package com.aceinandroid.inkflow.ai

import android.content.Context
import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.StoredBook
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** One explicit first-fragment exercise, never an implicit chapter-completion trigger. */
data class NativeChapterSelfTestPlan(
    val bookId: Long, val snapshot: ReadingContextSnapshot, val boundary: Double,
    val fileHash: String, val chapterIndex: Int, val chapterHref: String, val chapterTitle: String,
    val chapterContentHash: String, val chunkId: String, val sourceProgress: Double, val characters: Int,
)

/** Registered executor on the existing scheduler/queue. No completed-attempt checkpoint reuse. */
class NativeChapterSelfTestService(private val store: BookStore, private val executor: NativeBookRequestExecutor) {
    constructor(context: Context, store: BookStore) : this(store, NativeBookRequestExecutor { request, delta ->
        NativeAiGateway(context, store).execute(request, delta)
    })
    companion object { const val TASK_TYPE = "native.book.self_test.v1" }

    fun plan(book: StoredBook, snapshot: ReadingContextSnapshot): NativeChapterSelfTestPlan {
        require(snapshot.chapterIndex >= 0 && snapshot.readOffset >= 0 && snapshot.selectionWithinBoundary)
        val cleanSnapshot = snapshot.copy(selectedText = null, precedingContext = "")
        val completed = NativeBookGenerationService(store, executor).plan(book, cleanSnapshot, NativeBookGenerationKind.WIKI)
        val href = requireNotNull(completed.chapterHrefs.lastOrNull()) { "No completed narrative chapter at this boundary" }
        val current = store.all().first { it.id == book.id }
        val document = BookParser.inspect(current.file, current.title)
        val index = document.chapters.indexOfFirst { it.path == href }
        val chapter = document.chapters[index]
        val text = BookParser.readChapter(current.file, chapter)
        val chunk = requireNotNull(ReadingChunker().chunk(href, text).firstOrNull()) { "Empty source fragment" }
        return NativeChapterSelfTestPlan(book.id, cleanSnapshot, completed.boundary, completed.contentHash,
            index, href, chapter.title, readingContentHash(text), chunk.id,
            (index + chunk.endOffset.toDouble() / text.length) / document.chapters.size, chunk.content.length)
    }

    fun create(plan: NativeChapterSelfTestPlan, userAuthorized: Boolean): StoredReadingTask {
        require(userAuthorized) { "Explicit self-test confirmation required" }
        val book = store.all().first { it.id == plan.bookId }
        require(plan(book, plan.snapshot) == plan) { "Self-test source changed; confirm a new preview" }
        val payload = JSONObject().put("version", 2).put("selfTestVersion", 1).put("kind", "SELF_TEST")
            .put("sourceSelection", "first_fragment").put("bookId", plan.bookId).put("scope", GenerationScope.READ_BOUNDARY.name)
            .put("scopeConfirmed", true).put("boundary", plan.boundary).put("contentHash", plan.fileHash)
            .put("pipeline", ReadingChunker().pipelineVersion).put("chapters", JSONArray(listOf(plan.chapterHref)))
            .put("chapterContentHash", plan.chapterContentHash).put("chunkId", plan.chunkId).put("sourceProgress", plan.sourceProgress)
            .put("snapshot", JSONObject().put("bookTitle", plan.snapshot.bookTitle).put("bookAuthor", plan.snapshot.bookAuthor)
                .put("chapterTitle", plan.snapshot.chapterTitle).put("progressPercent", plan.snapshot.progressPercent)
                .put("readingProgress", plan.snapshot.readingProgress).put("chapterIndex", plan.snapshot.chapterIndex)
                .put("readOffset", plan.snapshot.readOffset))
        return ReadingTaskRepository(store).create(plan.bookId, TASK_TYPE, payload, true)
    }

    suspend fun run(bookId: Long, taskId: String, userAuthorized: Boolean,
                    onProgress: (StoredReadingTask) -> Unit = {}) = withContext(Dispatchers.IO) {
        require(userAuthorized)
        NativeBookGenerationService.queueMutex.withLock {
            val tasks = ReadingTaskRepository(store)
            var task = tasks.get(bookId, taskId) ?: error("Task removed")
            require(task.state.type == TASK_TYPE)
            task = tasks.transition(task, if (task.state.status == "queued") ReadingTaskEvent.START else ReadingTaskEvent.RESUME, true)
            onProgress(task)
            try {
                val request = NativeChapterSelfTestSourceResolver(store).request(task)
                val source = NativeChapterSelfTestSourceResolver(store).capture(request)
                // The result and checkpoint were committed together. Resume can complete locally.
                val checkpoint = JSONObject(task.checkpoint)
                if (checkpoint.length() > 0) {
                    require(checkpoint.getInt("selfTestVersion") == 1 && checkpoint.getString("attemptId") == task.id &&
                        checkpoint.getString("chunkId") == source.chunk.id) { "Unknown self-test checkpoint" }
                } else {
                    suspend fun output(candidate: AiRequest): Pair<String, AiRequestResult> {
                        // An injected executor has the same local gate as the production gateway.
                        NativeAiRequestValidator(store).validateGeneration(candidate)
                        val buffer = StringBuilder()
                        val result = executor.execute(candidate) { delta ->
                            require(buffer.length + delta.length <= ChapterSelfTestContract.MAX_OUTPUT_BYTES) { "Self-test output limit exceeded" }
                            buffer.append(delta)
                        }
                        return buffer.toString() to result
                    }
                    val (text, route) = output(request)
                    val quiz = try { ChapterSelfTestContract.parse(text, source) }
                    catch (invalid: IllegalArgumentException) {
                        // No repair output/context from outside the original task; exactly one same-provider correction.
                        val repair = request.copy(id = "${request.id}:repair", requiredProviderId = route.providerId,
                            prompt = request.prompt + "\nThe previous output failed strict schema/source validation. Return one complete corrected JSON object matching the schema above. Use exactly three distinct recall/structure/reflection questions and verbatim fragment evidence. No fences, prose or extra fields.")
                        val (corrected, _) = output(repair)
                        ChapterSelfTestContract.parse(corrected, source)
                    }
                    ReadingSql.transaction(store.writableDatabase) {
                        val live = requireNotNull(tasks.get(bookId, taskId))
                        require(live == task && live.state.status == "running") { "Self-test task changed or paused" }
                        NativeReadingActions(store).selfTests.save(quiz, source, request)
                        task = tasks.checkpoint(task, JSONObject().put("selfTestVersion", 1)
                            .put("attemptId", task.id).put("chunkId", source.chunk.id), 1.0)
                    }
                    onProgress(task)
                }
                task = tasks.transition(task, ReadingTaskEvent.COMPLETE)
                onProgress(task)
            } catch (cancel: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) {
                    tasks.get(bookId, taskId)?.takeIf { it.state.status == "running" }?.let { tasks.transition(it, ReadingTaskEvent.PAUSE) }
                }
                throw cancel
            } catch (failure: Exception) {
                tasks.get(bookId, taskId)?.takeIf { it.state.status == "running" }?.let {
                    task = tasks.fail(it, when (failure) {
                        is AiTransportFailure -> "provider_transport"
                        is IllegalArgumentException -> "self_test_source_or_schema_invalid"
                        else -> "self_test_failed"
                    })
                    onProgress(task)
                }
                throw failure
            }
        }
    }
}
