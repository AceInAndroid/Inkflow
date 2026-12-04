package com.aceinandroid.inkflow.ai

import android.content.ContentValues
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class StoredAiSession(val id: String, val title: String, val bookId: Long, val skillId: String, val updatedAt: Long)

/** Existing v22 table, also included by the existing whole-database ZIP backup. */
class AiSessionRepository(private val store: BookStore) {
    fun list(bookId: Long): List<StoredAiSession> = store.readableDatabase.query(
        "tb_ai_sessions", arrayOf("id", "title", "bookId", "readingMode", "updatedAt"),
        "bookId = ?", arrayOf(bookId.toString()), null, null, "updatedAt DESC, id",
    ).use { c -> buildList { while (c.moveToNext()) add(StoredAiSession(c.getString(0), c.getString(1).orEmpty(), c.getLong(2), c.getString(3) ?: "reading.general", c.getLong(4))) } }

    fun create(bookId: Long, title: String, snapshot: ReadingContextSnapshot): StoredAiSession {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        store.writableDatabase.insertOrThrow("tb_ai_sessions", null, ContentValues().apply {
            put("id", id); put("title", title.trim().take(200)); put("bookId", bookId)
            put("bookTitle", snapshot.bookTitle); put("chapterTitle", snapshot.chapterTitle)
            put("readingMode", "reading.general"); put("createdAt", now); put("updatedAt", now)
            put("contextSnapshot", JSONObject().put("progressPercent", snapshot.progressPercent).toString())
        })
        return StoredAiSession(id, title, bookId, "reading.general", now)
    }

    fun loadMessages(bookId: Long, id: String): List<AiChatMessage> = store.readableDatabase.query(
        "tb_ai_sessions", arrayOf("messages", "contextSnapshot"), "id = ? AND bookId = ?", arrayOf(id, bookId.toString()), null, null, null,
    ).use { c ->
        if (!c.moveToFirst()) return@use emptyList()
        // Older/foreign conversations without a provable boundary remain visible only at 100%.
        val boundary = runCatching { JSONObject(c.getString(1)).optInt("progressPercent", 100) }.getOrDefault(100)
        decodeMessages(c.getString(0), boundary)
    }

    fun save(bookId: Long, id: String, messages: List<AiChatMessage>, skillId: String, snapshot: ReadingContextSnapshot,
             service: String, model: String) {
        var previousSnapshot = JSONObject()
        val previous = store.readableDatabase.query("tb_ai_sessions", arrayOf("messages", "contextSnapshot"),
            "id = ? AND bookId = ?", arrayOf(id, bookId.toString()), null, null, null).use {
            if (it.moveToFirst()) {
                previousSnapshot = runCatching { JSONObject(it.getString(1)) }.getOrDefault(JSONObject())
                runCatching { JSONArray(it.getString(0)) }.getOrDefault(JSONArray())
            } else JSONArray()
        }
        val encoded = encodeMessages(messages)
        val byId = (0 until previous.length()).mapNotNull { i -> previous.optJSONObject(i)?.let { it.optString("id", "restored-$i") to it } }.toMap()
        val merged = JSONArray()
        for (i in 0 until encoded.length()) {
            val update = encoded.getJSONObject(i)
            val old = byId[update.getString("id")]?.let { JSONObject(it.toString()) } ?: JSONObject()
            for (key in update.keys()) old.put(key, update.get(key))
            merged.put(old)
        }
        // Preserve opaque future message kinds/roles instead of erasing them on a native append.
        for (i in 0 until previous.length()) {
            val raw = previous.optJSONObject(i)
            if (raw == null || AiRole.entries.none { it.name.equals(raw.optString("role"), true) }) merged.put(previous.get(i))
        }
        check(store.writableDatabase.update("tb_ai_sessions", ContentValues().apply {
            put("messages", merged.toString()); put("readingMode", skillId)
            put("service", service); put("model", model); put("chapterTitle", snapshot.chapterTitle)
            put("contextSnapshot", previousSnapshot.put("progressPercent", snapshot.progressPercent)
                .put("readingProgress", snapshot.readingProgress).put("chapterIndex", snapshot.chapterIndex)
                .put("readOffset", snapshot.readOffset).toString())
            put("updatedAt", System.currentTimeMillis())
        }, "id = ? AND bookId = ?", arrayOf(id, bookId.toString())) == 1) { "Session is no longer available" }
    }

    fun rename(bookId: Long, id: String, title: String) {
        require(title.isNotBlank())
        check(store.writableDatabase.update("tb_ai_sessions", ContentValues().apply {
            put("title", title.trim().take(200)); put("updatedAt", System.currentTimeMillis())
        }, "id = ? AND bookId = ?", arrayOf(id, bookId.toString())) == 1)
    }
    fun delete(bookId: Long, id: String) = store.writableDatabase.delete("tb_ai_sessions", "id = ? AND bookId = ?", arrayOf(id, bookId.toString()))

    companion object {
        fun encodeMessages(messages: List<AiChatMessage>) = JSONArray().apply {
            messages.forEach { m -> put(JSONObject().apply {
                put("id", m.id); put("role", m.role.name.lowercase()); put("content", m.content)
                put("quote", m.quote); put("timestampMs", m.timestampMs); put("isError", m.isError)
                put("citations", JSONArray().apply { m.citations.forEach { citation ->
                    put(JSONObject().put("id", citation.id).put("bookId", citation.bookId).put("source", JSONObject().apply {
                        val source = citation.source
                        put("href", source.chapterHref); put("title", source.chapterTitle); put("cfi", source.cfi)
                        put("text", source.text); put("progress", source.progress)
                        put("chapterIndex", source.chapterIndex); put("endOffset", source.endOffset)
                    }))
                } })
                if (m.toolTraces.isNotEmpty()) {
                    put("toolTraces", JSONArray().apply {
                        m.toolTraces.forEach { trace ->
                            put(JSONObject().apply {
                                put("callId", trace.callId); put("toolName", trace.toolName)
                                put("label", trace.label); put("summary", trace.summary)
                                put("isError", trace.isError); put("completed", trace.completed)
                            })
                        }
                    })
                }
                if (m.proposals.isNotEmpty()) {
                    put("proposals", encodeProposals(m.proposals))
                }
                put("visibleFromProgress", m.visibleFromProgress); put("chapterIndex", m.chapterIndex); put("readOffset", m.readOffset); put("sourceChapterTitle", m.sourceChapterTitle); put("sourceProgress", m.sourceProgress)
            }) }
        }
        fun decodeMessages(raw: String, fallbackBoundary: Int = 100): List<AiChatMessage> = runCatching {
            val array = JSONArray(raw)
            buildList { for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val role = AiRole.entries.firstOrNull { it.name.equals(obj.optString("role"), true) } ?: continue
                add(AiChatMessage(obj.optString("id", "restored-$i"), role, obj.optString("content"),
                    obj.optString("quote").takeIf { it.isNotBlank() && it != "null" }, obj.optLong("timestampMs"), obj.optBoolean("isError"),
                    obj.optInt("visibleFromProgress", fallbackBoundary).coerceIn(0, 100), obj.optInt("chapterIndex", -1), obj.optInt("readOffset", -1), obj.optString("sourceChapterTitle"), obj.optDouble("sourceProgress", fallbackBoundary / 100.0),
                    obj.optJSONArray("citations")?.let { rows -> (0 until minOf(rows.length(), 32)).mapNotNull { index ->
                        runCatching {
                            val row = rows.getJSONObject(index); val source = row.getJSONObject("source")
                            com.aceinandroid.inkflow.core.ai.AiCitation(row.getString("id"), row.getLong("bookId"),
                                com.aceinandroid.inkflow.core.ai.BookMaterialSource(source.getString("href"), source.getString("title"), source.optString("cfi"),
                                    source.getString("text"), source.getDouble("progress"), source.getInt("chapterIndex"), source.getInt("endOffset")))
                        }.getOrNull()
                    } } ?: emptyList(),
                    toolTraces = obj.optJSONArray("toolTraces")?.let { rows -> (0 until minOf(rows.length(), 24)).mapNotNull { index ->
                        runCatching {
                            val row = rows.getJSONObject(index)
                            com.aceinandroid.inkflow.core.ai.AgentToolTrace(
                                row.getString("callId"), row.getString("toolName"), row.optString("label"),
                                row.optString("summary"), row.optBoolean("isError"), row.optBoolean("completed", true),
                            )
                        }.getOrNull()
                    } } ?: emptyList(),
                    proposals = decodeProposals(obj.optJSONArray("proposals"))))
            } }
        }.getOrDefault(emptyList())

        private fun encodeProposals(proposals: List<com.aceinandroid.inkflow.core.ai.AgentActionProposal>): JSONArray = JSONArray().apply {
            proposals.forEach { proposal ->
                val obj = JSONObject().put("id", proposal.id).put("status", proposal.status.name)
                when (proposal) {
                    is com.aceinandroid.inkflow.core.ai.AgentActionProposal.MemoryUpdate -> {
                        obj.put("type", "memory_update").put("scope", proposal.scope.id)
                            .put("section", proposal.section?.id).put("title", proposal.title)
                            .put("summary", proposal.summary).put("markdown", proposal.markdown)
                            .put("append", proposal.append).put("appliedActionId", proposal.appliedActionId)
                    }
                    is com.aceinandroid.inkflow.core.ai.AgentActionProposal.NoteSave -> {
                        obj.put("type", "note_save").put("title", proposal.title)
                            .put("content", proposal.content).put("quote", proposal.quote)
                            .put("chapterTitle", proposal.chapterTitle).put("appliedActionId", proposal.appliedActionId)
                    }
                    is com.aceinandroid.inkflow.core.ai.AgentActionProposal.ChapterQuiz -> {
                        obj.put("type", "chapter_quiz").put("chapterTitle", proposal.chapterTitle)
                            .put("chapterHref", proposal.chapterHref).put("questions", JSONArray().apply {
                                proposal.questions.forEach { q ->
                                    put(JSONObject().put("id", q.id).put("purpose", q.purpose).put("prompt", q.prompt)
                                        .put("options", JSONArray(q.options)).put("correctIndex", q.correctIndex)
                                        .put("explanation", q.explanation).put("evidenceQuote", q.evidenceQuote)
                                        .put("chapterTitle", q.chapterTitle).put("chapterHref", q.chapterHref)
                                        .put("chapterIndex", q.chapterIndex).put("endOffset", q.endOffset)
                                        .put("sourceProgress", q.sourceProgress))
                                }
                            })
                    }
                    is com.aceinandroid.inkflow.core.ai.AgentActionProposal.BatchOrganize -> {
                        obj.put("type", "batch_organize").put("targetKind", proposal.targetKind)
                            .put("suggestedScope", proposal.suggestedScope.name).put("reason", proposal.reason)
                    }
                }
                put(obj)
            }
        }

        private fun decodeProposals(array: JSONArray?): List<com.aceinandroid.inkflow.core.ai.AgentActionProposal> {
            if (array == null) return emptyList()
            return (0 until minOf(array.length(), 12)).mapNotNull { index ->
                runCatching {
                    val obj = array.getJSONObject(index)
                    val id = obj.getString("id")
                    val status = com.aceinandroid.inkflow.core.ai.AgentProposalStatus.entries
                        .firstOrNull { it.name == obj.optString("status") }
                        ?: com.aceinandroid.inkflow.core.ai.AgentProposalStatus.PENDING
                    when (obj.optString("type")) {
                        "memory_update" -> com.aceinandroid.inkflow.core.ai.AgentActionProposal.MemoryUpdate(
                            id = id,
                            scope = com.aceinandroid.inkflow.core.ai.MemoryTargetScope.fromId(obj.optString("scope"))
                                ?: com.aceinandroid.inkflow.core.ai.MemoryTargetScope.BOOK,
                            section = com.aceinandroid.inkflow.core.ai.BookMemorySection.fromId(obj.optString("section")),
                            title = obj.optString("title"),
                            summary = obj.optString("summary"),
                            markdown = obj.optString("markdown"),
                            append = obj.optBoolean("append", true),
                            status = status,
                            appliedActionId = obj.optString("appliedActionId").takeIf { it.isNotBlank() && it != "null" },
                        )
                        "note_save" -> com.aceinandroid.inkflow.core.ai.AgentActionProposal.NoteSave(
                            id = id,
                            title = obj.optString("title"),
                            content = obj.optString("content"),
                            quote = obj.optString("quote").takeIf { it.isNotBlank() && it != "null" },
                            chapterTitle = obj.optString("chapterTitle"),
                            status = status,
                            appliedActionId = obj.optString("appliedActionId").takeIf { it.isNotBlank() && it != "null" },
                        )
                        "chapter_quiz" -> {
                            val rows = obj.optJSONArray("questions") ?: JSONArray()
                            val questions = (0 until minOf(rows.length(), 6)).mapNotNull { qi ->
                                runCatching {
                                    val q = rows.getJSONObject(qi)
                                    val opts = q.getJSONArray("options")
                                    com.aceinandroid.inkflow.core.ai.ChapterQuizItem(
                                        id = q.optString("id", "q-$qi"),
                                        purpose = q.optString("purpose"),
                                        prompt = q.getString("prompt"),
                                        options = (0 until opts.length()).map { opts.getString(it) },
                                        correctIndex = q.optInt("correctIndex", 0),
                                        explanation = q.optString("explanation"),
                                        evidenceQuote = q.optString("evidenceQuote"),
                                        chapterTitle = q.optString("chapterTitle"),
                                        chapterHref = q.optString("chapterHref"),
                                        chapterIndex = q.optInt("chapterIndex", -1),
                                        endOffset = q.optInt("endOffset", -1),
                                        sourceProgress = q.optDouble("sourceProgress", 0.0),
                                    )
                                }.getOrNull()
                            }
                            com.aceinandroid.inkflow.core.ai.AgentActionProposal.ChapterQuiz(
                                id = id,
                                chapterTitle = obj.optString("chapterTitle"),
                                chapterHref = obj.optString("chapterHref"),
                                questions = questions,
                                status = status,
                            )
                        }
                        "batch_organize" -> com.aceinandroid.inkflow.core.ai.AgentActionProposal.BatchOrganize(
                            id = id,
                            targetKind = obj.optString("targetKind", "wiki"),
                            suggestedScope = runCatching {
                                com.aceinandroid.inkflow.core.ai.GenerationScope.valueOf(obj.optString("suggestedScope"))
                            }.getOrDefault(com.aceinandroid.inkflow.core.ai.GenerationScope.READ_BOUNDARY),
                            reason = obj.optString("reason"),
                            status = status,
                        )
                        else -> null
                    }
                }.getOrNull()
            }
        }
    }
}
