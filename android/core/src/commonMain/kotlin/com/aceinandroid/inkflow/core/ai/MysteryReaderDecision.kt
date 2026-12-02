package com.aceinandroid.inkflow.core.ai

enum class MysteryResolution(val id: String) { OPEN("open"), RESOLVED("resolved") }

/** A reader decision, separate from story stages and model inferences. No local book IDs in portable payloads. */
data class MysteryReaderDecision(val resolution: MysteryResolution, val progress: Double,
    val chapterIndex: Int, val readOffset: Int, val updatedAt: Long) {
    init {
        require(progress.isFinite() && progress in 0.0..1.0)
        require(chapterIndex >= 0 && readOffset >= 0 && updatedAt >= 0)
    }
}

object MysteryDecisionPolicy {
    fun visible(decision: MysteryReaderDecision?, boundary: Double, chapterIndex: Int = -1,
        readOffset: Int = -1): MysteryReaderDecision? {
        require(boundary.isFinite() && boundary in 0.0..1.0)
        return decision?.takeIf { it.progress <= boundary && (chapterIndex < 0 ||
            it.chapterIndex < chapterIndex || it.chapterIndex == chapterIndex && it.readOffset <= readOffset) }
    }
}
