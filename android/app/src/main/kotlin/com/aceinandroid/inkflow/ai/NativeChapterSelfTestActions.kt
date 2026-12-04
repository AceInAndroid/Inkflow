package com.aceinandroid.inkflow.ai

import android.content.ContentValues
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.core.ai.AiRequest
import com.aceinandroid.inkflow.core.ai.ChapterSelfTest
import com.aceinandroid.inkflow.core.ai.ChapterSelfTestSource
import com.aceinandroid.inkflow.core.ai.GenerationScope
import org.json.JSONObject

internal data class NativeChapterSelfTestWrite(val quizId: String, val actionId: String)

/** Generation persistence only. Answers, grading and UI registration require their own reviewed actions. */
internal class NativeChapterSelfTestActions(
    private val store: BookStore,
    private val clock: () -> Long,
    private val capture: (String) -> JSONObject,
    private val record: (String, Long, JSONObject, JSONObject, Long) -> String,
) {
    private val db get() = store.writableDatabase

    /** The original scheduler request is authority; a parsed candidate or a Boolean alone is not. */
    fun save(quiz: ChapterSelfTest, source: ChapterSelfTestSource, request: AiRequest): NativeChapterSelfTestWrite =
        ReadingSql.transaction(db) {
            require(request.userAuthorized && request.workload == "reading.self_test")
            val grant = requireNotNull(request.generationAuthorization)
            require(grant.userConfirmed && grant.scope == GenerationScope.READ_BOUNDARY &&
                grant.bookId == source.bookId && request.bookId == source.bookId &&
                grant.chapterHrefs == listOf(source.chunk.chapterHref))
            require(request.id == "${grant.taskId}:${source.chunk.id}") { "Use the original generation request" }
            val fresh = NativeChapterSelfTestSourceResolver(store).capture(request)
            require(fresh == source) { "Frozen self-test source changed" }
            require(ReadingSql.rows(db, "tb_books", "id = ? AND is_deleted = 0",
                arrayOf(source.bookId.toString())).size == 1) { "Book no longer exists" }
            val now = clock()
            require(now in 0..Long.MAX_VALUE - TTL)
            // Recomputes the candidate against the transaction's freshly recaptured source.
            val row = NativeChapterSelfTestCodec.encode(quiz, fresh, updatedAt = now)
            require(ReadingSql.rows(db, TABLE, "id = ?", arrayOf(row.id)).isEmpty()) {
                "Self-test attempt already exists; preserve its questions and answers"
            }
            val before = capture(row.id)
            db.insertOrThrow(TABLE, null, ContentValues().apply {
                put("id", row.id); put("book_id", row.bookId); put("chapter_href", row.chapterHref)
                put("chapter_title", row.chapterTitle); put("questions", row.questions); put("answers", row.answers)
                putNull("mastery"); put("completed", 0); put("updated_at", row.updatedAt)
            })
            val metadata = JSONObject().put("version", 1).put("kind", "generate")
                .put("bookId", row.bookId).put("quizId", row.id)
            before.put(METADATA, metadata)
            val after = capture(row.id).put(METADATA, metadata)
            NativeChapterSelfTestWrite(row.id, record(row.id, row.bookId, before, after, now))
        }

    /** Called only within NativeReadingActions.undo's transaction and real-time expiry gate. */
    internal fun undo(action: JSONObject, before: JSONObject, after: JSONObject): NativeReadingUndoResult {
        val valid = runCatching {
            val metadata = after.getJSONObject(METADATA)
            val id = action.getString("target_id")
            val bookId = action.getLong("book_id")
            require(action.getString("session_id") == SESSION && action.getString("action_type") == "memory")
            require(metadata.getInt("version") == 1 && metadata.getString("kind") == "generate" &&
                metadata.getString("quizId") == id && metadata.getLong("bookId") == bookId)
            require(ReadingSql.canonical(before.getJSONObject(METADATA)) == ReadingSql.canonical(metadata))
            for ((snapshot, count) in listOf(before to 0, after to 1)) {
                require(snapshot.getInt("nativeReadingVersion") == 1)
                val scopes = snapshot.getJSONArray("scopes")
                require(scopes.length() == 1)
                val scope = scopes.getJSONObject(0)
                require(scope.getString("table") == TABLE && scope.getString("key") == "id" &&
                    scope.getString("value") == id && scope.optBoolean("restore", true))
                val rows = scope.getJSONArray("rows")
                require(rows.length() == count)
                if (count == 1) require(rows.getJSONObject(0).getString("id") == id &&
                    rows.getJSONObject(0).getLong("book_id") == bookId)
            }
            Triple(id, bookId, metadata)
        }.getOrNull() ?: return NativeReadingUndoResult.UNSUPPORTED
        val (id, bookId, metadata) = valid
        val current = capture(id).put(METADATA, metadata)
        if (action.getString("status") != "applied" ||
            ReadingSql.rows(db, "tb_books", "id = ? AND is_deleted = 0", arrayOf(bookId.toString())).size != 1 ||
            ReadingSql.hash(current) != action.getString("after_hash")) {
            db.update("tb_agent_actions", ContentValues().apply { put("status", "conflict") },
                "id = ?", arrayOf(action.getString("id")))
            return NativeReadingUndoResult.CONFLICT
        }
        check(db.delete(TABLE, "id = ? AND book_id = ?", arrayOf(id, bookId.toString())) == 1)
        check(db.update("tb_agent_actions", ContentValues().apply {
            put("status", "undone"); put("undone_at", clock())
        }, "id = ?", arrayOf(action.getString("id"))) == 1)
        return NativeReadingUndoResult.UNDONE
    }

    companion object {
        private const val TABLE = "tb_reading_quizzes"
        private const val SESSION = "native.reading:self_test.generate"
        private const val METADATA = "chapterSelfTestAction"
        private const val TTL = 30L * 24 * 60 * 60 * 1000

        /** A generic or unknown journal may never restore/delete newly supported quiz scopes. */
        internal fun owns(action: JSONObject, before: JSONObject, after: JSONObject): Boolean =
            action.optString("session_id").startsWith("native.reading:self_test.") ||
                listOf(before, after).any { snapshot ->
                    snapshot.has(METADATA) || snapshot.optJSONArray("scopes")?.let { scopes ->
                        (0 until scopes.length()).any { scopes.optJSONObject(it)?.optString("table") == TABLE }
                    } == true
                }
    }
}
