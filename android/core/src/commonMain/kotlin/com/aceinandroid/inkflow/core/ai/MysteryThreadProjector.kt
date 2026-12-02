package com.aceinandroid.inkflow.core.ai

enum class MysteryLinkKind { CLUE, EVENT, REVELATION }
data class MysteryLink(val kind: MysteryLinkKind, val material: BookMaterial)
data class MysteryThread(val mystery: BookMaterial, val links: List<MysteryLink>,
    val readerResolution: MysteryResolution = MysteryResolution.OPEN)

/** Read-only Atlas view. A narrative revelation is evidence, never a reader's resolution decision. */
class MysteryThreadProjector {
    fun project(bookId: Long, boundary: Double, materials: List<BookMaterial>, chapterIndex: Int,
                readOffset: Int): Map<String, MysteryThread> {
        val visible = BookWikiProjector().visible(bookId, boundary, materials, chapterIndex, readOffset)
        val mysteries = visible.filter { it.kind == "fiction.mystery" && it.id.isNotBlank() }.associateBy { it.id }
        val links = mutableMapOf<String, MutableList<MysteryLink>>()
        for (material in visible) {
            val story = material.story ?: continue
            val kind = when (material.kind) {
                "fiction.clue" -> MysteryLinkKind.CLUE
                "fiction.event" -> if (story.stage == "stage.revelation" && material.epistemicStatus == "textFact")
                    MysteryLinkKind.REVELATION else MysteryLinkKind.EVENT
                else -> continue
            }
            for (id in story.mysteryIds.distinct()) {
                val mystery = mysteries[id] ?: continue
                if (mystery.story?.workId == story.workId && mystery.story?.arcId == story.arcId) {
                    links.getOrPut(id) { mutableListOf() }.add(MysteryLink(kind, material))
                }
            }
        }
        val sourceOrder = compareBy<MysteryLink> { it.material.sources.first().progress }
            .thenBy { it.material.sources.first().chapterIndex }.thenBy { it.material.sources.first().endOffset }
            .thenBy { it.material.id }
        return mysteries.mapValues { (id, mystery) -> MysteryThread(mystery, links[id].orEmpty().sortedWith(sourceOrder),
            MysteryDecisionPolicy.visible(mystery.story?.readerDecision, boundary, chapterIndex, readOffset)?.resolution ?: MysteryResolution.OPEN) }
    }
}
