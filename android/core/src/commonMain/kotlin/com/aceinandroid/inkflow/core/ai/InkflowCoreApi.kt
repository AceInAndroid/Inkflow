package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.ReadingContextSnapshot

/** Small Objective-C/Swift surface; platform code supplies transport, never another prompt pipeline. */
class InkflowCoreApi private constructor(private val registry: ReadingSkillRegistry) {
    constructor() : this(ReadingSkillRegistry())
    private val assembler = AiContextAssembler(registry)

    fun readingSkills(): List<InkflowSkill> = registry.skills.map { InkflowSkill(it.id, it.title, it.summary) }

    fun slashCommands(): List<SlashCommand> = SlashCommandRegistry.allCommands(registry)

    fun agentToolDefinitionsJson(): String = ReadingAgentToolCatalog.toMcpToolsListJson()

    /** Immutable configured facade. Malformed/future storage never replaces a working registry. */
    @Throws(Exception::class)
    fun withStoredReadingSkills(storedDefinitions: String): InkflowCoreApi =
        InkflowCoreApi(ReadingSkillRegistry(SkillCodec.decodeStored(storedDefinitions)))

    /** These local operations reuse the same bounded codec and conflict policy as Android. */
    @Throws(Exception::class)
    fun previewReadingSkills(text: String): SkillImportPreview =
        SkillImportPreview.create(SkillCodec.decode(text), registry)

    /** Returns portable definitions only. The platform confirms and atomically persists them. */
    @Throws(Exception::class)
    fun mergeReadingSkills(preview: SkillImportPreview, overwrite: Boolean): String =
        SkillCodec.encodeStored(preview.merge(registry, overwrite))

    @Throws(Exception::class)
    fun exportReadingSkill(skillId: String, markdown: Boolean): String {
        val skill = requireNotNull(registry.find(skillId)) { "Unknown reading skill" }
        return if (markdown) SkillCodec.encodeMarkdown(skill) else SkillCodec.encodeJson(skill)
    }

    /** Platform gateways must use this registry too; provider, preflight and observers stay explicit. */
    fun requestAssembler(): AiContextAssembler = assembler

    /** Local preparation only. sourceText is the current chapter/page, in UTF-16 coordinates. */
    fun prepareReadingRequest(
        requestId: String,
        bookTitle: String,
        bookAuthor: String,
        chapterTitle: String,
        sourceText: String,
        chapterIndex: Int,
        chapterCount: Int,
        readOffset: Int,
        selectedStart: Int,
        selectedEnd: Int,
        prompt: String,
        skillId: String,
        workload: String,
        preferChinese: Boolean,
        userAuthorized: Boolean,
    ): InkflowPreparedRequest {
        fun rejected(reason: String) = InkflowPreparedRequest(null, "", reason)
        if (!userAuthorized) return rejected("Explicit user action required")
        if (requestId.isBlank() || prompt.isBlank()) return rejected("Request and prompt must not be empty")
        if (registry.find(skillId) == null) return rejected("Unknown reading skill")
        if (workload !in AiWorkloads.registered) return rejected("Unknown AI workload")
        if (chapterCount <= 0 || chapterIndex !in 0 until chapterCount || readOffset !in 0..sourceText.length)
            return rejected("Invalid reading boundary")
        val hasSelection = selectedStart != selectedEnd
        if (hasSelection && (selectedStart < 0 || selectedEnd <= selectedStart || selectedEnd > readOffset))
            return rejected("Show the selection end before preparing a request")
        // Reject positions inside a surrogate pair rather than silently changing the captured source.
        fun splitsSurrogate(offset: Int) = offset > 0 && offset < sourceText.length &&
            sourceText[offset - 1].isHighSurrogate() && sourceText[offset].isLowSurrogate()
        if (splitsSurrogate(readOffset) || (hasSelection &&
                (splitsSurrogate(selectedStart) || splitsSurrogate(selectedEnd))))
            return rejected("Invalid UTF-16 boundary")
        val progress = (chapterIndex + if (sourceText.isEmpty()) 1.0 else readOffset.toDouble() / sourceText.length) / chapterCount
        val snapshot = ReadingContextSnapshot(
            bookTitle, bookAuthor, chapterTitle,
            selectedText = if (hasSelection) sourceText.substring(selectedStart, selectedEnd) else null,
            precedingContext = sourceText.substring(0, readOffset).takeLast(1600),
            progressPercent = (progress * 100).toInt(), readingProgress = progress,
            chapterIndex = chapterIndex, readOffset = readOffset,
        )
        val request = AiRequest(requestId, workload, snapshot, prompt, skillId = skillId,
            preferChinese = preferChinese, userAuthorized = true)
        return InkflowPreparedRequest(request, assembler.assemble(request).systemPrompt, "", registry.find(skillId))
    }

    /** Any future platform send still traverses the existing authorization/routing/fallback gateway. */
    @Throws(Exception::class)
    suspend fun execute(request: InkflowPreparedRequest, gateway: AiRequestGateway,
                        onDelta: (String) -> Unit): AiRequestResult {
        val captured = requireNotNull(request.request) { request.error }
        val skill = requireNotNull(request.skillDefinition) { "Missing prepared reading method" }
        require(gateway.matchesReadingSkill(skill)) { "Gateway reading method does not match the prepared definition" }
        return gateway.execute(captured, onDelta = { onDelta(it) })
    }
}

class InkflowSkill(val id: String, val title: String, val summary: String)
class InkflowPreparedRequest internal constructor(
    internal val request: AiRequest?,
    val systemPrompt: String,
    val error: String,
    internal val skillDefinition: ReadingSkill? = null,
) {
    val isValid: Boolean get() = request != null
    val workload: String get() = request?.workload.orEmpty()
    val skillId: String get() = request?.skillId.orEmpty()
    val prompt: String get() = request?.prompt.orEmpty()
    val readingProgress: Double get() = request?.snapshot?.readingProgress ?: 0.0
    val chapterIndex: Int get() = request?.snapshot?.chapterIndex ?: -1
    val readOffset: Int get() = request?.snapshot?.readOffset ?: -1
}
