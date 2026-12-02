package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.core.ai.*

/** Shared validation for provider results and authorized domain mutations. */
internal object GeneratedMysteryReferences {
    private val identifier = Regex("[A-Za-z][A-Za-z0-9_-]{0,63}")
    fun validate(materials: List<GeneratedBookMaterial>, existingMysteries: List<BookMaterial> = emptyList()) {
        val identified = materials.filter { it.localId != null }
        require(identified.all { it.kind.startsWith("fiction.") && identifier.matches(it.localId!!) })
        require(identified.map { it.localId }.distinct().size == identified.size) { "Duplicate response-local IDs" }
        val byId = identified.associateBy { it.localId!! }
        materials.forEach { material ->
            require(material.mysteryRefs.size + material.existingMysteryRefs.size <= 12 && material.mysteryRefs.distinct().size == material.mysteryRefs.size)
            require((material.mysteryRefs.isEmpty() && material.existingMysteryRefs.isEmpty()) ||
                material.kind in setOf("fiction.clue", "fiction.event"))
            if (material.existingMysteryRefs.isNotEmpty()) {
                val bookId = requireNotNull(existingMysteries.firstOrNull()?.bookId) { "No verified mystery catalog" }
                StableMysteryReferences.resolve(bookId, material.existingMysteryRefs, existingMysteries, material.structure)
            }
            material.mysteryRefs.forEach { ref ->
                require(identifier.matches(ref) && byId[ref]?.kind == "fiction.mystery") { "Unknown or invalid mystery reference" }
                require(byId.getValue(ref).structure == material.structure) { "Mystery belongs to a different story scope" }
            }
        }
    }
}
