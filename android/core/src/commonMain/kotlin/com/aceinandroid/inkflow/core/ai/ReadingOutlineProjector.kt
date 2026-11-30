package com.aceinandroid.inkflow.core.ai

data class ReadingOutlineEntry(val material: BookMaterial, val children: List<BookMaterial> = emptyList())

/**
 * Read-only outline of persisted Wiki materials, validated by [BookWikiProjector.visible] first.
 * Entries and children follow first-source progress, chapter index and end offset, then stable ID.
 * Only chapter roots claim leaves with the same nonblank first-source chapterHref. If several
 * chapter roots share that source (href, falling back to CFI), the first claims the leaves;
 * all roots remain accessible. Overview/part roots and unpaired leaves are standalone entries.
 * CFI-only sources never imply parentage. Repeated material IDs keep the first in source order;
 * distinct IDs with the same title or evidence remain distinct. No sources are copied or clipped.
 */
class ReadingOutlineProjector(private val projector: BookWikiProjector = BookWikiProjector()) {
    fun project(bookId: Long, boundary: Double, materials: List<BookMaterial>, chapterIndex: Int = -1,
                readOffset: Int = -1): List<ReadingOutlineEntry> {
        val visible = projector.visible(bookId, boundary, materials, chapterIndex, readOffset)
            .filter { it.kind in rootKinds || it.kind in leafKinds }
            .sortedWith(compareBy<BookMaterial> { it.sources.first().progress }
                .thenBy { it.sources.first().chapterIndex }
                .thenBy { it.sources.first().endOffset }
                .thenBy { it.id })
            .distinctBy { it.id }
        val chapterRoots = visible.filter { it.kind == "wiki.chapter" }
            .groupBy { it.sources.first().chapterHref.ifBlank { it.sources.first().cfi } }
        val leaves = visible.filter { it.kind in leafKinds }
        val parentByChild = leaves.associate { leaf ->
            val href = leaf.sources.first().chapterHref
            val parent = if (href.isBlank()) null else chapterRoots[href]
                ?.firstOrNull { it.sources.first().chapterHref == href }
            leaf.id to parent?.id
        }
        val childrenByParent = leaves.groupBy { parentByChild[it.id] }
        return visible.filter { parentByChild[it.id] == null }.map {
            ReadingOutlineEntry(it, childrenByParent[it.id].orEmpty())
        }
    }

    private companion object {
        val rootKinds = setOf("wiki.overview", "wiki.part", "wiki.chapter")
        val leafKinds = setOf("wiki.concept", "wiki.argument", "wiki.method", "wiki.theme", "wiki.question")
    }
}
