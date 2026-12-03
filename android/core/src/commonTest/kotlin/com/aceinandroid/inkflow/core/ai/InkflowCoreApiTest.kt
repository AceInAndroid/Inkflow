package com.aceinandroid.inkflow.core.ai

import com.aceinandroid.inkflow.core.AiProviderConfig
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InkflowCoreApiTest {
    private val api = InkflowCoreApi()
    private fun prepare(authorized: Boolean = true, skill: String = "reading.general", workload: String = "reading.chat",
                        source: String = "Read. SECRET", offset: Int = 6, end: Int = 5) = api.prepareReadingRequest(
        "request", "Book", "Author", "Chapter", source, 1, 3, offset, 0, end,
        "Explain", skill, workload, false, authorized)

    @Test fun exposesExistingSkillsAndPreciseBoundedContext() {
        assertEquals(ReadingSkillRegistry().skills.map { it.id }, api.readingSkills().map { it.id })
        val request = prepare()
        assertTrue(request.isValid)
        assertEquals(0.5, request.readingProgress)
        assertEquals(1, request.chapterIndex)
        assertEquals(6, request.readOffset)
        assertTrue(request.systemPrompt.contains("Read."))
        assertFalse(request.systemPrompt.contains("SECRET"))
    }
    @Test fun rejectsUnknownIdentifiersAndImplicitRequests() {
        assertFalse(prepare(authorized = false).isValid)
        assertFalse(prepare(skill = "future.skill").isValid)
        assertFalse(prepare(workload = "future.workload").isValid)
    }
    @Test fun rejectsUnseenSelectionAndSplitSurrogates() {
        assertFalse(prepare(end = 12).isValid)
        assertFalse(prepare(source = "A😀B", offset = 2, end = 1).isValid)
        assertFalse(prepare(source = "A😀B", offset = 4, end = 2).isValid)
        assertTrue(prepare(source = "A😀B", offset = 4, end = 3).isValid)
    }
    @Test fun onlyExplicitExecutionReachesExistingGateway() {
        var calls = 0
        val gateway = AiRequestGateway(AiProviderRegistry(listOf(RegisteredAiProvider("main", "Main",
            AiProviderConfig(apiKey = "local-test")))), AiStreamTransport { _, prepared, delta ->
            calls++
            assertEquals("reading.chat", prepared.request.workload)
            assertFalse(prepared.systemPrompt.contains("SECRET"))
            delta("Answer")
            AiTokenUsage(10, 2)
        })
        val request = prepare()
        assertEquals(0, calls)
        var output = ""
        var completed: Result<AiRequestResult>? = null
        suspend { api.execute(request, gateway) { output += it } }.startCoroutine(object : Continuation<AiRequestResult> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<AiRequestResult>) { completed = result }
        })
        assertEquals("main", completed!!.getOrThrow().providerId)
        assertEquals("Answer", output)
        assertEquals(1, calls)
    }
    private val customSkill = ReadingSkill("custom.study", "Study locally", "A bounded reading method", "FACADE_CUSTOM_METHOD")
    private fun prepareWith(facade: InkflowCoreApi, skill: String = customSkill.id,
                            authorized: Boolean = true, offset: Int = 6, end: Int = 5,
                            source: String = "Read. SECRET") = facade.prepareReadingRequest(
        "custom-request", "Book", "Author", "Chapter", source, 1, 3, offset, 0, end,
        "Explain", skill, "reading.chat", false, authorized)

    @Test fun customSkillsRoundTripThroughSharedPreviewStorageAndExports() {
        val preview = api.previewReadingSkills(SkillCodec.encodeJson(customSkill))
        assertEquals(listOf(customSkill), preview.skills)
        assertTrue(preview.conflictingIds.isEmpty())
        assertFalse(api.readingSkills().any { it.id == customSkill.id }) // Preview/cancel has no mutation.
        val stored = api.mergeReadingSkills(preview, overwrite = false)
        assertEquals(listOf(customSkill.copy(schemaVersion = SkillCodec.SCHEMA_VERSION)), SkillCodec.decodeStored(stored))
        val configured = api.withStoredReadingSkills(stored)
        assertTrue(configured.readingSkills().any { it.id == customSkill.id })
        assertFalse(api.readingSkills().any { it.id == customSkill.id })
        for (markdown in listOf(false, true)) {
            val exported = configured.exportReadingSkill(customSkill.id, markdown)
            val next = api.previewReadingSkills(exported)
            assertEquals(preview.skills.map { it.instructions }, next.skills.map { it.instructions })
            assertEquals(preview.skills.map { it.id }, next.skills.map { it.id })
        }
        val request = prepareWith(configured)
        assertTrue(request.isValid, request.error)
        assertTrue(request.systemPrompt.contains(customSkill.instructions))
        assertFalse(request.systemPrompt.contains("SECRET"))
    }

    @Test fun customSkillConflictsCopyByDefaultAndOnlyExplicitOverwriteReplaces() {
        val existing = api.withStoredReadingSkills(SkillCodec.encodeStored(listOf(customSkill)))
        val changed = customSkill.copy(instructions = "CHANGED_METHOD")
        val preview = existing.previewReadingSkills(SkillCodec.encodeJson(changed))
        assertEquals(setOf(customSkill.id), preview.conflictingIds)
        val copies = SkillCodec.decodeStored(existing.mergeReadingSkills(preview, overwrite = false))
        assertEquals(listOf(customSkill.id, "custom.study.copy1"), copies.map { it.id })
        assertEquals(customSkill.instructions, copies.first().instructions)
        val replaced = SkillCodec.decodeStored(existing.mergeReadingSkills(preview, overwrite = true))
        assertEquals(listOf("CHANGED_METHOD"), replaced.map { it.instructions })
        assertTrue(prepareWith(existing).systemPrompt.contains(customSkill.instructions))
    }

    @Test fun invalidCustomStorageAndImportsPreserveOriginalFacadeAndRejectUnknowns() {
        val original = api.readingSkills().map { it.id }
        for (text in listOf("{", "{\"schemaVersion\":99,\"skills\":[]}", "x".repeat(SkillCodec.MAX_STORED_BYTES + 1))) {
            assertFailsWith<IllegalArgumentException> { api.withStoredReadingSkills(text) }
            assertEquals(original, api.readingSkills().map { it.id })
        }
        assertFailsWith<IllegalArgumentException> { api.previewReadingSkills("x".repeat(SkillCodec.MAX_FILE_BYTES + 1)) }
        assertFailsWith<IllegalArgumentException> { api.previewReadingSkills("---\nid: custom.bad\ntitle: !execute bad\n---\nText") }
        assertFailsWith<IllegalArgumentException> { api.exportReadingSkill("future.skill", false) }
        assertFalse(prepareWith(api).isValid)
    }

    @Test fun configuredFacadePreservesAuthorizationAndExactUtf16Boundaries() {
        val configured = api.withStoredReadingSkills(SkillCodec.encodeStored(listOf(customSkill)))
        assertFalse(prepareWith(configured, authorized = false).isValid)
        assertFalse(prepareWith(configured, end = 12).isValid)
        assertFalse(prepareWith(configured, source = "A😀B", offset = 2, end = 1).isValid)
        assertFalse(prepareWith(configured, source = "A😀B", offset = 4, end = 2).isValid)
        assertTrue(prepareWith(configured, source = "A😀B", offset = 4, end = 3).isValid)
    }

    @Test fun configuredGatewayReassemblyRetainsCustomInstructionsWithoutPassiveTransport() {
        val configured = api.withStoredReadingSkills(SkillCodec.encodeStored(listOf(customSkill)))
        var calls = 0
        val gateway = AiRequestGateway(AiProviderRegistry(listOf(RegisteredAiProvider("main", "Main",
            AiProviderConfig(apiKey = "local-test")))), AiStreamTransport { _, prepared, delta ->
            calls++
            assertEquals(customSkill.id, prepared.request.skillId)
            assertTrue(prepared.systemPrompt.contains(customSkill.instructions))
            assertFalse(prepared.systemPrompt.contains("SECRET"))
            delta("Answer")
            AiTokenUsage(10, 2)
        }, assembler = configured.requestAssembler())
        configured.previewReadingSkills(SkillCodec.encodeMarkdown(customSkill))
        configured.exportReadingSkill(customSkill.id, false)
        val request = prepareWith(configured)
        assertEquals(0, calls)
        var completed: Result<AiRequestResult>? = null
        suspend { configured.execute(request, gateway) {} }.startCoroutine(object : Continuation<AiRequestResult> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<AiRequestResult>) { completed = result }
        })
        assertEquals("main", completed!!.getOrThrow().providerId)
        assertEquals(1, calls)
    }

    @Test fun explicitExecutionRejectsMissingOrChangedGatewayMethodBeforeTransport() {
        val configured = api.withStoredReadingSkills(SkillCodec.encodeStored(listOf(customSkill)))
        val prepared = prepareWith(configured)
        var calls = 0
        for (wrong in listOf(api, api.withStoredReadingSkills(SkillCodec.encodeStored(
                listOf(customSkill.copy(instructions = "DIFFERENT_METHOD")))))) {
            val gateway = AiRequestGateway(AiProviderRegistry(listOf(RegisteredAiProvider("main", "Main",
                AiProviderConfig(apiKey = "local-test")))), AiStreamTransport { _, _, _ -> calls++; null },
                assembler = wrong.requestAssembler())
            var completion: Result<AiRequestResult>? = null
            suspend { configured.execute(prepared, gateway) {} }.startCoroutine(object : Continuation<AiRequestResult> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<AiRequestResult>) { completion = result }
            })
            assertTrue(completion!!.exceptionOrNull() is IllegalArgumentException)
            assertEquals(0, calls)
        }
    }

}
