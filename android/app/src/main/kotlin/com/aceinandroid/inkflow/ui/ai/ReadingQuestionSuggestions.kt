package com.aceinandroid.inkflow.ui.ai

import com.aceinandroid.inkflow.core.AiChatMessage
import com.aceinandroid.inkflow.core.AiRole
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.ReadingAgentRegistry
import com.aceinandroid.inkflow.core.ai.ReadingSkill

/** Ephemeral identity: a location, selection, context or method change invalidates the whole set. */
internal data class ReadingQuestionScope(
    val bookId: Long,
    val snapshot: ReadingContextSnapshot,
    val agentId: String,
    val skill: ReadingSkill?,
)

internal enum class ReadingQuestionKind {
    GENERAL, PASSAGE, CHAPTER, CHARACTERS, BACKGROUND, ARGUMENT, LANGUAGE, METHOD,
    ANSWER_EXPLANATION, ANSWER_EVIDENCE,
}

internal data class ReadingQuestionSuggestion(val kind: ReadingQuestionKind, val subject: String = "")

/** Created only after the current explicit send completes, never from restored/unverified history. */
internal data class ReadingQuestionAnswer(
    val scope: ReadingQuestionScope,
    val sessionId: String?,
    val message: AiChatMessage,
)

/** Local display projection only: no storage, source loading, request construction or send callback. */
internal object ReadingQuestionSuggestions {
    fun generate(
        scope: ReadingQuestionScope,
        sessionId: String? = null,
        answer: ReadingQuestionAnswer? = null,
    ): List<ReadingQuestionSuggestion> {
        val agent = ReadingAgentRegistry().find(scope.agentId)?.takeIf { it.enabled } ?: return emptyList()
        val skill = scope.skill ?: return emptyList()
        val snapshot = scope.snapshot
        val verifiedBoundary = snapshot.chapterIndex >= 0 && snapshot.readOffset >= 0 &&
            snapshot.progressPercent in 0..100 && snapshot.readingProgress.isFinite() &&
            snapshot.readingProgress in 0.0..1.0 && snapshot.selectionWithinBoundary
        // Quick prompts are configured method text, not retrieved book facts or tool authority.
        // Built-in method summaries are localized by the view; custom quick prompts stay verbatim.
        val method = ReadingQuestionSuggestion(ReadingQuestionKind.METHOD,
            if (skill.id.startsWith("custom.")) skill.quickPrompts.firstOrNull {
                it.isNotBlank() && it.length <= 240
            }.orEmpty() else "")
        val message = answer?.message
        if (verifiedBoundary && answer?.scope == scope && answer.sessionId == sessionId &&
            message != null && message.role == AiRole.ASSISTANT && !message.isError && message.content.isNotBlank() &&
            message.chapterIndex == snapshot.chapterIndex && message.readOffset == snapshot.readOffset &&
            message.visibleFromProgress == snapshot.progressPercent && message.sourceProgress == snapshot.readingProgress) {
            return listOf(
                ReadingQuestionSuggestion(ReadingQuestionKind.ANSWER_EXPLANATION, excerpt(message.content)),
                ReadingQuestionSuggestion(ReadingQuestionKind.ANSWER_EVIDENCE),
                method,
            )
        }
        val passage = if (verifiedBoundary) snapshot.selectedText?.takeIf { it.isNotBlank() }
            ?: snapshot.precedingContext.takeLast(96) else ""
        val context = when {
            !passage.isNullOrBlank() -> ReadingQuestionSuggestion(ReadingQuestionKind.PASSAGE, excerpt(passage))
            verifiedBoundary && snapshot.chapterTitle.isNotBlank() ->
                ReadingQuestionSuggestion(ReadingQuestionKind.CHAPTER, excerpt(snapshot.chapterTitle))
            else -> ReadingQuestionSuggestion(ReadingQuestionKind.GENERAL)
        }
        val perspective = when (agent.id) {
            "agent.story" -> ReadingQuestionKind.CHARACTERS
            "agent.background" -> ReadingQuestionKind.BACKGROUND
            "agent.argument" -> ReadingQuestionKind.ARGUMENT
            "agent.language" -> ReadingQuestionKind.LANGUAGE
            else -> ReadingQuestionKind.ANSWER_EVIDENCE
        }
        return listOf(context, ReadingQuestionSuggestion(perspective), method)
    }

    private fun excerpt(text: String): String = text.trim().replace(Regex("\\s+"), " ").take(96)
}
