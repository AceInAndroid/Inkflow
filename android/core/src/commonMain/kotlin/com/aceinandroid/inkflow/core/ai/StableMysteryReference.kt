package com.aceinandroid.inkflow.core.ai

/** Explicit reference to an existing artifact, distinct from a response-local extraction ID. */
data class StableMysteryReference(val id: String, val version: Int = 1)

object StableMysteryReferences {
    /** The caller supplies only task-scoped, Evidence-verified candidates. IDs are never normalized. */
    fun resolve(bookId: Long, references: List<StableMysteryReference>, candidates: List<BookMaterial>,
                structure: ReadingStructureUnit?): List<String> {
        require(references.size <= 12 && references.map { it.id }.distinct().size == references.size)
        return references.map { ref ->
            require(ref.version == 1 && ref.id.isNotBlank()) { "Unknown stable mystery reference version or ID" }
            val target = candidates.singleOrNull { it.id == ref.id }
                ?: throw IllegalArgumentException("Mystery is not in the verified task catalog")
            require(target.bookId == bookId && target.kind == "fiction.mystery" && target.status == "active" &&
                target.sources.isNotEmpty() && target.story != null && structure != null &&
                target.story.workId == structure.workId && target.story.arcId == structure.arcId) {
                "Mystery belongs to a different book or story scope"
            }
            target.id
        }
    }
}
