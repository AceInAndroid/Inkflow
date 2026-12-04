package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot

enum class SlashCommandCategory { READING, MEMORY, PRACTICE, SKILL }

data class SlashCommand(
    val command: String,
    val titleZh: String,
    val titleEn: String,
    val summaryZh: String,
    val summaryEn: String,
    val category: SlashCommandCategory,
    val skillId: String? = null,
) {
    fun localizedTitle(preferChinese: Boolean): String = if (preferChinese) titleZh else titleEn
    fun localizedSummary(preferChinese: Boolean): String = if (preferChinese) summaryZh else summaryEn
}

data class ResolvedSlashInput(
    val prompt: String,
    val workload: String = "reading.agent",
    val skillId: String? = null,
    val commandUsed: String? = null,
)

/**
 * Unifies legacy 6 Agents, 10+ Reading Skills, Wiki/Atlas/Outline triggers, Note organization,
 * and Chapter Self-Test into a clean Codex/Claude-style `/` slash command interface.
 */
object SlashCommandRegistry {
    val builtIn: List<SlashCommand> = listOf(
        SlashCommand(
            command = "/summarize",
            titleZh = "总结已读内容",
            titleEn = "Summarize Read Text",
            summaryZh = "提炼当前已读章节的核心观点与脉络（严禁剧透）",
            summaryEn = "Summarize key points of what has been read so far without spoilers",
            category = SlashCommandCategory.READING,
            skillId = "reading.recap",
        ),
        SlashCommand(
            command = "/characters",
            titleZh = "人物与关系脉络",
            titleEn = "Characters & Relationships",
            summaryZh = "检索已读原文与人物记忆，梳理人物关系并可一键更新记忆",
            summaryEn = "Inspect read chapters and memory to map characters and propose memory updates",
            category = SlashCommandCategory.MEMORY,
            skillId = "reading.characters",
        ),
        SlashCommand(
            command = "/outline",
            titleZh = "章节大纲梳理",
            titleEn = "Chapter Outline",
            summaryZh = "梳理已读章节结构大纲，并提议写入「本书记忆 · 大纲」",
            summaryEn = "Build a structured outline of read chapters and propose saving it to overview memory",
            category = SlashCommandCategory.MEMORY,
            skillId = "reading.concepts",
        ),
        SlashCommand(
            command = "/quiz",
            titleZh = "本章三题自测",
            titleEn = "Chapter Self-Test",
            summaryZh = "基于当前已读片段生成 3 道交互式选择题（回忆/结构/反思）",
            summaryEn = "Generate a 3-question interactive quiz strictly from already-read text",
            category = SlashCommandCategory.PRACTICE,
            skillId = "reading.socratic",
        ),
        SlashCommand(
            command = "/remember",
            titleZh = "写入本地记忆",
            titleEn = "Save to Local Memory",
            summaryZh = "将选区、想法或本轮讨论整理为本地 Markdown 记忆提议卡",
            summaryEn = "Distill the selection or discussion into a local Markdown memory proposal",
            category = SlashCommandCategory.MEMORY,
        ),
        SlashCommand(
            command = "/notes",
            titleZh = "整理本书笔记",
            titleEn = "Organize Book Notes",
            summaryZh = "检索本书划线与笔记，提炼主题并生成保存/整理提议",
            summaryEn = "Search highlights and notes for this book and synthesize structured notes",
            category = SlashCommandCategory.MEMORY,
        ),
        SlashCommand(
            command = "/translate",
            titleZh = "精读翻译选区",
            titleEn = "Translate Passage",
            summaryZh = "自然翻译当前选区并解释关键词汇与句法",
            summaryEn = "Translate the selected passage naturally with key vocabulary notes",
            category = SlashCommandCategory.READING,
            skillId = "reading.language",
        ),
        SlashCommand(
            command = "/organize",
            titleZh = "批量整理本书",
            titleEn = "Batch Organize Book",
            summaryZh = "规划已读/选章/全书后台整理任务（需显式范围确认）",
            summaryEn = "Plan a confirmed multi-chapter or whole-book background organization task",
            category = SlashCommandCategory.MEMORY,
        ),
    )

    fun allCommands(skills: ReadingSkillRegistry): List<SlashCommand> {
        val skillCommands = skills.skills
            .filter { it.id != "reading.general" }
            .map { skill ->
                SlashCommand(
                    command = "/skill ${skill.id}",
                    titleZh = skill.title,
                    titleEn = skill.title,
                    summaryZh = skill.summary,
                    summaryEn = skill.summary,
                    category = SlashCommandCategory.SKILL,
                    skillId = skill.id,
                )
            }
        return builtIn + skillCommands
    }

    private fun normalizeLeadingSlash(raw: String): String {
        val trimmed = raw.trimStart()
        return if (trimmed.startsWith('／')) "/" + trimmed.drop(1) else trimmed
    }

    /** Suggest matching slash commands when the composer draft starts with '/' or full-width '／'. */
    fun suggest(draft: String, skills: ReadingSkillRegistry): List<SlashCommand> {
        val normalized = normalizeLeadingSlash(draft)
        if (!normalized.startsWith("/")) return emptyList()
        val query = normalized.lowercase()
        return allCommands(skills).filter { cmd ->
            cmd.command.lowercase().contains(query) ||
                cmd.titleZh.lowercase().contains(query.removePrefix("/")) ||
                cmd.titleEn.lowercase().contains(query.removePrefix("/")) ||
                (cmd.skillId?.lowercase()?.contains(query.removePrefix("/")) == true)
        }.take(10)
    }

    /** Resolve raw composer text (with optional `/` or `／` command) into an executable agent prompt. */
    fun resolve(
        rawInput: String,
        snapshot: ReadingContextSnapshot,
        skills: ReadingSkillRegistry,
        preferChinese: Boolean,
    ): ResolvedSlashInput {
        val trimmed = normalizeLeadingSlash(rawInput).trim()
        if (!trimmed.startsWith("/")) {
            return ResolvedSlashInput(prompt = trimmed)
        }
        val firstSpace = trimmed.indexOfFirst { it.isWhitespace() }
        val head = if (firstSpace < 0) trimmed.lowercase() else trimmed.substring(0, firstSpace).lowercase()
        val arg = if (firstSpace < 0) "" else trimmed.substring(firstSpace + 1).trim()
        val quote = snapshot.selectedText?.trim()?.take(1200).orEmpty()

        if (head == "/skill") {
            val parts = arg.split(Regex("\\s+"), limit = 2)
            val skillToken = parts.firstOrNull().orEmpty()
            val remainder = parts.getOrNull(1)?.trim().orEmpty()
            val skill = skills.find(skillToken)
            if (skill != null) {
                val prompt = remainder.ifBlank {
                    if (preferChinese) "请使用「${skill.title}」阅读方法分析我当前正在阅读的内容。"
                    else "Analyze what I am currently reading using the '${skill.title}' reading method."
                }
                return ResolvedSlashInput(prompt = prompt, skillId = skill.id, commandUsed = "/skill ${skill.id}")
            }
        }

        return when (head) {
            "/summarize" -> ResolvedSlashInput(
                prompt = arg.ifBlank {
                    if (preferChinese) "请结合已读上下文，用 3-5 个清晰要点总结当前章节已读内容，并指出与前文的联系（不要剧透未读部分）。"
                    else "Summarize what I have read so far in this chapter in 3-5 clear points, noting links to earlier chapters without spoilers."
                },
                skillId = "reading.recap",
                commandUsed = head,
            )
            "/characters" -> ResolvedSlashInput(
                prompt = arg.ifBlank {
                    if (preferChinese) "请先读取本地人物记忆并结合已读原文，梳理当前已出场的关键人物与关系变化；如有重要新信息，请调用 propose_memory_update 提议更新人物记忆。"
                    else "Read existing character memory and already-read text to map the key characters and relationships so far; propose a character memory update if new facts emerged."
                },
                skillId = "reading.characters",
                commandUsed = head,
            )
            "/outline" -> ResolvedSlashInput(
                prompt = arg.ifBlank {
                    if (preferChinese) "请读取本书记忆与当前已读章节内容，梳理已读部分的清晰结构大纲，并调用 propose_memory_update 提议更新到「大纲」记忆分区。"
                    else "Read book memory and already-read chapters to build a clean structural outline, and call propose_memory_update for the overview section."
                },
                skillId = "reading.concepts",
                commandUsed = head,
            )
            "/quiz" -> ResolvedSlashInput(
                prompt = arg.ifBlank {
                    if (preferChinese) "请基于我当前已读章节的真实原文，出 3 道高质量自测题（分别考察回忆、结构、反思），并通过 generate_chapter_quiz 工具渲染交互式答题卡。"
                    else "Generate 3 high-quality self-test questions (recall, structure, reflection) strictly from the text I have read so far, and render them via generate_chapter_quiz."
                },
                skillId = "reading.socratic",
                commandUsed = head,
            )
            "/remember" -> ResolvedSlashInput(
                prompt = buildString {
                    if (preferChinese) {
                        append("请将")
                        if (arg.isNotBlank()) append("以下内容：「$arg」")
                        else if (quote.isNotBlank()) append("我选中的原文「$quote」及其核心含义")
                        else append("我们刚才讨论的核心要点")
                        append("提炼为结构化 Markdown，调用 propose_memory_update 供我确认写入本地记忆。")
                    } else {
                        append("Distill ")
                        if (arg.isNotBlank()) append("this note: \"$arg\"")
                        else if (quote.isNotBlank()) append("the selected quote \"$quote\"")
                        else append("the key takeaway from our discussion")
                        append(" into clean Markdown and call propose_memory_update so I can confirm saving it to local memory.")
                    }
                },
                commandUsed = head,
            )
            "/notes" -> ResolvedSlashInput(
                prompt = arg.ifBlank {
                    if (preferChinese) "请先调用 search_notes 查看我在这本书里已有的划线和笔记，按主题梳理要点，必要时通过 propose_note_save 提议一份整理稿。"
                    else "Call search_notes to inspect my highlights and notes in this book, synthesize key themes, and optionally propose a clean summary note via propose_note_save."
                },
                commandUsed = head,
            )
            "/translate" -> ResolvedSlashInput(
                prompt = if (arg.isNotBlank()) {
                    if (preferChinese) "请自然准确地翻译下面文字并解释关键词语：\n\n$arg"
                    else "Translate this text naturally and briefly explain key terms:\n\n$arg"
                } else if (quote.isNotBlank()) {
                    if (preferChinese) "请将下面这段原文自然准确地翻译为中文（若原文为中文则译为地道英文），并补充关键词语解释：\n\n「$quote」"
                    else "Translate this selected passage naturally into English (or Chinese if already English) with brief key-term notes:\n\n\"$quote\""
                } else {
                    if (preferChinese) "请结合当前已读段落，给出自然准确的翻译与关键表达解析。"
                    else "Translate the current passage naturally with notes on key expressions."
                },
                workload = "reading.translate",
                skillId = "reading.language",
                commandUsed = head,
            )
            "/organize" -> ResolvedSlashInput(
                prompt = arg.ifBlank {
                    if (preferChinese) "我想系统整理这本书的资料与记忆，请先查看已读范围和已有记忆，然后通过 propose_batch_organization 给出合理的整理范围建议供我确认。"
                    else "I want to organize materials and memory for this book. Inspect current progress and existing memory, then call propose_batch_organization with a recommended scope."
                },
                commandUsed = head,
            )
            else -> ResolvedSlashInput(prompt = trimmed)
        }
    }
}
