package com.aceinandroid.inkflow.core.ai

/**
 * Closed local preference choices and fixed, model-neutral presentation hints.
 * Prompt callers must separately require confirmation; recognition grants no authority.
 * Unknown stored values remain opaque to this catalog and to prompt projection.
 */
object ReaderPreferenceVocabulary {
    private enum class Preference(
        val key: String,
        val field: String,
        val instructions: Map<String, String?>,
    ) {
        DEPTH("explanationDepth", "depth", mapOf(
            "brief" to "Keep explanations concise.",
            "balanced" to "Give explanations with moderate detail.",
            "detailed" to "Give detailed explanations.",
        )),
        ORDER("explanationOrder", "order", mapOf(
            "conclusion_first" to "Present the conclusion before supporting steps.",
            "step_by_step" to "Present explanations step by step.",
        )),
        TEACHING("teachingStyle", "style", mapOf(
            "direct" to "Explain ideas directly.",
            "examples" to "Use examples to illustrate explanations.",
            "socratic" to "Use guiding questions to support understanding.",
        )),
        STRUCTURE("outputStructure", "structure", mapOf(
            "prose" to "Use connected prose.",
            "bullets" to "Use bullet points to organize the response.",
            "outline" to "Use a structured outline.",
        )),
        // Local preference only: even high tolerance grants no AI, interruption or permission.
        INTERRUPTION("interruptionTolerance", "tolerance", mapOf(
            "low" to null, "normal" to null, "high" to null,
        )),
    }

    private val catalog = Preference.entries.associateBy { it.key }

    /** Detached catalog for local observation and selection UI. */
    val choices: Map<String, List<String>>
        get() = catalog.mapValues { (_, preference) -> preference.instructions.keys.toList() }

    fun value(key: String, choice: String): Map<String, Any?>? {
        val preference = catalog[key] ?: return null
        if (choice !in preference.instructions) return null
        return mapOf(preference.field to choice)
    }

    fun choice(key: String, value: Map<String, Any?>): String? {
        val preference = catalog[key] ?: return null
        if (value.size != 1) return null
        val selected = value[preference.field] as? String ?: return null
        return selected.takeIf { it in preference.instructions }
    }

    /** Fixed hint only; callers own confirmed-only adoption and its audit. */
    fun instruction(key: String, value: Map<String, Any?>): String? {
        val selected = choice(key, value) ?: return null
        return catalog[key]?.instructions?.get(selected)
    }
}
