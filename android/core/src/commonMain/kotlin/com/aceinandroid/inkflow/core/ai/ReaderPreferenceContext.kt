package com.aceinandroid.inkflow.core.ai

/**
 * Pure confirmed-only presentation hints. Repositories own register winner resolution.
 * Projection grants no request, collection or write authority and reads no caller UI state.
 */
object ReaderPreferenceContext {
    /** Detached fixed hints and the exact keys that contributed them, ordered by key. */
    class Projection internal constructor(hints: List<Pair<String, String>>) {
        private val storedHints = hints.toList()
        val adoptedKeys: List<String> get() = storedHints.map { it.first }
        val instructions: List<String> get() = storedHints.map { it.second }
        internal fun excluding(key: String) = Projection(storedHints.filterNot { it.first == key })
    }

    fun project(records: Iterable<ReaderPreferenceRegister.Record>): Projection {
        val hints = records.groupBy { it.key }.entries.sortedBy { it.key }.mapNotNull { (_, matches) ->
            // Even identical or opaque duplicates are ambiguous; never merge on the prompt path.
            val record = matches.singleOrNull() ?: return@mapNotNull null
            if (!record.isSupported || record.operation != ReaderPreferenceRegister.Operation.DECISION) {
                return@mapNotNull null
            }
            val effective = record.effective ?: return@mapNotNull null
            if (effective.status != ReaderProfileStatus.CONFIRMED) return@mapNotNull null
            val instruction = ReaderPreferenceVocabulary.instruction(record.key, effective.value)
                ?: return@mapNotNull null
            record.key to instruction
        }
        return Projection(hints)
    }
}
