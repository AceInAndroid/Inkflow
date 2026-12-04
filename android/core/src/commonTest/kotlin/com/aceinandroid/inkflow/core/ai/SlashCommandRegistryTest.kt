package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import kotlin.test.*

class SlashCommandRegistryTest {
    private val skills = ReadingSkillRegistry()
    private val snapshot = ReadingContextSnapshot(
        bookTitle = "Book",
        bookAuthor = "Author",
        chapterTitle = "Chapter 1",
        selectedText = "All models are wrong, but some are useful.",
        progressPercent = 25,
        readingProgress = 0.25,
    )

    @Test
    fun suggestFiltersBuiltInAndSkills() {
        assertTrue(SlashCommandRegistry.suggest("normal text", skills).isEmpty())
        val allTop = SlashCommandRegistry.suggest("/", skills)
        assertTrue(allTop.isNotEmpty())
        val quizMatches = SlashCommandRegistry.suggest("/qui", skills)
        assertEquals(listOf("/quiz"), quizMatches.map { it.command })
        val skillMatches = SlashCommandRegistry.suggest("/skill reading.socratic", skills)
        assertEquals(listOf("/skill reading.socratic"), skillMatches.map { it.command })
        // Full-width Chinese IME slash '／' triggers the same suggestions and command resolution.
        assertTrue(SlashCommandRegistry.suggest("／", skills).isNotEmpty())
        assertEquals("/summarize", SlashCommandRegistry.resolve("／summarize", snapshot, skills, true).commandUsed)
    }

    @Test
    fun resolveMapsBuiltInCommandsAndCustomSkills() {
        val summary = SlashCommandRegistry.resolve("/summarize", snapshot, skills, preferChinese = true)
        assertEquals("reading.agent", summary.workload)
        assertEquals("reading.recap", summary.skillId)
        assertEquals("/summarize", summary.commandUsed)

        val translate = SlashCommandRegistry.resolve("/translate", snapshot, skills, preferChinese = true)
        assertEquals("reading.translate", translate.workload)
        assertTrue(translate.prompt.contains("All models are wrong"))

        val socratic = SlashCommandRegistry.resolve("/skill reading.socratic 帮我追问前提", snapshot, skills, preferChinese = true)
        assertEquals("reading.socratic", socratic.skillId)
        assertEquals("帮我追问前提", socratic.prompt)

        val plain = SlashCommandRegistry.resolve("Why did the author say this?", snapshot, skills, preferChinese = false)
        assertNull(plain.commandUsed)
        assertEquals("Why did the author say this?", plain.prompt)
    }
}
