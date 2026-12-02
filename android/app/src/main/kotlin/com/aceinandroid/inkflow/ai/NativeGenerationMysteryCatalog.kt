package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.core.ai.*
import org.json.JSONObject
import kotlin.math.floor

/** A bounded, read-only catalog. A generation grant never widens ordinary reader visibility. */
internal class NativeGenerationMysteryCatalog(private val store: BookStore) {
    fun capture(request: AiRequest): List<BookMaterial> {
        if (request.workload != "reading.atlas" || request.generationAuthorization == null) return emptyList()
        NativeAiRequestValidator(store).validateGeneration(request)
        val grant = requireNotNull(request.generationAuthorization)
        val book = store.all().first { it.id == grant.bookId }
        val snapshot = request.snapshot
        val boundary = minOf(grant.boundary, book.progress, snapshot.readingProgress)
        val document = BookParser.inspect(book.file, book.title)
        val structure = generationStructure(document)
        val currentScope = structure[requireNotNull(request.generationSource).chapterIndex]
        val cursor = minOf(book.position, snapshot.chapterIndex.takeIf { it >= 0 }
            ?: floor(boundary * document.chapters.size + 1e-8).toInt())
        val resolver = NativeBookSourceResolver(store)
        val candidates = grant.chapterHrefs.flatMap { href ->
            ReadingSql.rows(store.readableDatabase, "tb_reading_artifacts",
                "book_id = ? AND chapter_href = ? AND artifact_kind = 'fiction.mystery' AND module_id = 'fiction' AND schema_version = 1 AND status = 'active'",
                arrayOf(grant.bookId.toString(), href))
        }.sortedBy { it.getString("id") }
        var remaining = 3200
        return buildList {
            for (raw in candidates) {
                if (size >= 12) break
                val material = runCatching {
                    val id = raw.getString("id")
                    require(id.isNotBlank() && id.length <= 300)
                    require(ReadingSql.rows(store.readableDatabase, "tb_reading_sync_tombstones", "entity_id = ?", arrayOf(id)).isEmpty())
                    val payload = JSONObject(raw.getString("payload_json"))
                    val nativeSource = payload.getJSONObject("nativeSource")
                    val index = nativeSource.get("chapterIndex")
                    val end = nativeSource.get("endOffset")
                    require(index is Int && end is Int && index in document.chapters.indices)
                    val source = BookMaterialSource(raw.getString("chapter_href"), raw.safeString("chapter_title"),
                        raw.safeString("source_start_cfi"), raw.getString("source_text_snapshot"), raw.getDouble("source_progress"), index, end)
                    require(source.chapterHref in grant.chapterHrefs && source.chapterHref == document.chapters[index].path)
                    require(index < cursor || index == cursor && cursor == snapshot.chapterIndex &&
                        snapshot.readOffset >= 0 && document.chapters[index].title == snapshot.chapterTitle && end in 0..snapshot.readOffset)
                    // Reject unknown/coerced scope metadata instead of treating it as the default scope.
                    for (key in listOf("workId", "arcId")) require(!payload.has(key) || payload.isNull(key) || payload.get(key) is String)
                    val story = StoryAtlasMetadata(workId = payload.safeString("workId").ifBlank { null },
                        arcId = payload.safeString("arcId").ifBlank { null })
                    require(story.workId == structure[index].workId && story.arcId == structure[index].arcId &&
                        story.workId == currentScope.workId && story.arcId == currentScope.arcId)
                    val item = BookMaterial(id, grant.bookId, "fiction.mystery", payload.getString("title"),
                        payload.safeString("summary"), payload.safeString("contentMarkdown"), raw.getDouble("visible_from_progress"),
                        raw.getString("epistemic_status"), listOf(source), story = story)
                    require(BookWikiProjector().visible(grant.bookId, boundary, listOf(item), snapshot.chapterIndex, snapshot.readOffset).size == 1)
                    // No chapter text is opened until both the task chapter list and exact cursor allow it.
                    require(resolver.resolve(grant.bookId, source, snapshot) != null)
                    item
                }.getOrNull() ?: continue
                val cost = node(material).text.length
                if (cost > remaining) continue
                remaining -= cost
                add(material)
            }
        }
    }

    fun context(materials: List<BookMaterial>): List<BookContextNode> = materials.map(::node)

    private fun node(item: BookMaterial): BookContextNode {
        val source = item.sources.single()
        val data = JSONObject().put("version", 1).put("id", item.id).put("title", item.title.take(120))
            .put("summary", item.summary.take(160)).put("evidence", source.text.take(240))
            .put("chapterHref", source.chapterHref).put("workId", item.story?.workId).put("arcId", item.story?.arcId)
        return BookContextNode("Existing mystery (verified reference data): $data", (item.visibleFromProgress * 100).toInt(),
            "atlas", item.visibleFromProgress)
    }
}
