package com.aceinandroid.inkflow

import com.aceinandroid.inkflow.core.ai.AiTransportFailure
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import java.nio.file.Files
import com.aceinandroid.inkflow.RealBookGenerationAcceptanceSupport as Policy

/** Host-runnable JUnit tests: no Android runtime, source book, provider or fabricated model answer. */
class RealBookGenerationResumePolicyTest {
    private val chunks = (0..2).map { Policy.Checkpoint("chunk$it", "hash$it", "chapter$it", 0, 10, "pipeline") }
    private val inputs = Policy.FrozenInputs("openai", "READ_BOUNDARY", false, "default", "source", "binding")

    @Test fun structuredHttpStatusDoesNotExportMessagesOrInventMissingStatus() {
        val safe = Policy.failure(AiTransportFailure("private response body", true, 503))
        assertEquals("503", safe.httpStatus)
        assertTrue(safe.retryable)
        assertEquals("NOT_EXPOSED", Policy.failure(AiTransportFailure("private response body", true)).httpStatus)
        assertEquals("NOT_EXPOSED", Policy.failure(AiTransportFailure("private response body", true, 999)).httpStatus)
    }

    @Test fun canonicalRunIdsPreventPathTraversalAndUuidAliases() {
        val id = "35c068ca-22ab-44d6-9d2a-ab4572a05127"
        assertEquals(id, Policy.runId(id))
        assertNotEquals(Policy.runId(null), Policy.runId(null))
        listOf("../fixture", "1-1-1-1-1", id.uppercase(), "", "$id/extra").forEach { value ->
            rejects { Policy.runId(value) }
        }
    }

    @Test fun consentAndResumeFlagsMustBeLiteral() {
        assertFalse(Policy.flag(null)); assertTrue(Policy.flag("true")); assertFalse(Policy.flag("false"))
        listOf("TRUE", "1", " true", "").forEach { rejects { Policy.flag(it) } }
    }

    @Test fun selectionNormalizationKeepsTheExactAuthorizedIndices() {
        assertEquals("default", Policy.selection(null))
        assertEquals("1,3", Policy.selection(" 1, 03 "))
        assertNotEquals(Policy.selection("1,3"), Policy.selection("3,1"))
        listOf("", "1,1", "1,-1", "1,x", "1,").forEach { rejects { Policy.selection(it) } }
    }

    @Test fun frozenInputsRejectEveryAuthorizationOrSourceOrProviderChange() {
        inputs.requireSame(inputs.copy())
        listOf(inputs.copy(protocol = "anthropic"), inputs.copy(scope = "WHOLE_BOOK"),
            inputs.copy(scopeAuthorized = true), inputs.copy(selection = "1,3"),
            inputs.copy(sourceHash = "changed"), inputs.copy(settingsBinding = "changed"))
            .forEach { changed -> rejects { inputs.requireSame(changed) } }
    }

    @Test fun privateConfigBindingRejectsAnyByteChangeWithoutStoringConfig() {
        val salt = ByteArray(32) { it.toByte() }
        val binding = Policy.settingsBinding("synthetic-private-config".toByteArray(), salt)
        assertTrue(binding.matches(Regex("[0-9a-f]{64}")))
        assertEquals(binding, Policy.settingsBinding("synthetic-private-config".toByteArray(), salt))
        assertNotEquals(binding, Policy.settingsBinding("synthetic-private-config ".toByteArray(), salt))
        assertNotEquals(binding, Policy.settingsBinding("synthetic-private-config".toByteArray(), ByteArray(32)))
        rejects { Policy.settingsBinding(byteArrayOf(), ByteArray(31)) }
    }

    @Test fun checkpointResumeOnlyRequestsTheUncommittedSuffix() {
        assertEquals(chunks, Policy.remaining(chunks, emptyList()))
        assertEquals(chunks.drop(2), Policy.remaining(chunks, chunks.take(2)))
        assertTrue(Policy.remaining(chunks, chunks).isEmpty()) // Completed validation requires zero requests.
    }

    @Test fun checkpointGapsDuplicatesReorderingAndUnknownUnitsFailClosed() {
        listOf(listOf(chunks[1]), listOf(chunks[0], chunks[0]), chunks.reversed(), chunks + chunks[0],
            listOf(chunks[0].copy(id = "unknown"))).forEach { rejects { Policy.remaining(chunks, it) } }
    }

    @Test fun checkpointSourceHashOffsetsAndPipelineAreAllFrozen() {
        val first = chunks.first()
        listOf(first.copy(hash = "changed"), first.copy(chapter = "other"), first.copy(start = 1),
            first.copy(end = 11), first.copy(pipeline = "other")).forEach {
            rejects { Policy.remaining(chunks, listOf(it)) }
        }
    }

    @Test fun transportClassificationRetainsRetryabilityAndOnlyNumericHttpStatus() {
        val safe = Policy.failure(AiTransportFailure("AI HTTP 503", true))
        assertEquals("AiTransportFailure", safe.category)
        assertTrue(safe.retryable); assertEquals("503", safe.httpStatus)
        assertFalse(Policy.failure(AiTransportFailure("AI HTTP 400", false)).retryable)
    }

    @Test fun arbitraryTransportMessagesNeverAppearInDiagnostics() {
        listOf("key=synthetic-private-value", "AI HTTP 503 body=synthetic-private-value", "AI HTTP 999", "AI HTTP 503\n")
            .forEach { message ->
                val safe = Policy.failure(AiTransportFailure(message, false))
                assertEquals("NOT_EXPOSED", safe.httpStatus)
                assertFalse(safe.toString().contains("synthetic-private-value"))
                assertFalse(safe.toString().contains(message))
            }
    }

    @Test fun wrappedFailuresExposeOnlySimpleCauseTypeAndRespectTransportPolicy() {
        val safe = Policy.failure(IllegalStateException("private body", AiTransportFailure("AI HTTP 429", true)))
        assertEquals("IllegalStateException", safe.category); assertEquals("AiTransportFailure", safe.causeCategory)
        assertTrue(safe.retryable); assertEquals("429", safe.httpStatus)
        assertFalse(safe.toString().contains("private body"))
    }

    @Test fun networkTimeoutIsRetryableButParserAndAssertionFailuresAreNot() {
        assertTrue(Policy.failure(SocketTimeoutException("synthetic private address")).retryable)
        assertFalse(Policy.failure(IllegalArgumentException("synthetic malformed JSON")).retryable)
        assertFalse(Policy.failure(AssertionError("synthetic source text")).retryable)
    }

    @Test fun coroutineDeadlineRemainsAFailureWithSafeRetryability() {
        val caught = try {
            runBlocking { withTimeout(1) { awaitCancellation() } }
        } catch (failure: Throwable) { failure }
        val safe = Policy.failure(caught)
        assertEquals("TimeoutCancellationException", safe.category)
        assertTrue(safe.retryable)
        assertEquals("NOT_EXPOSED", safe.httpStatus)
    }

    @Test fun cyclicCausesCannotHangFailureReporting() {
        val cyclic = object : RuntimeException("private") {
            override val cause: Throwable get() = this
        }
        val safe = Policy.failure(cyclic)
        assertEquals("Throwable", safe.category); assertEquals("none", safe.causeCategory)
        assertFalse(safe.retryable)
    }

    @Test fun sourceFingerprintAndAtomicManifestSurviveReopenAndDetectChanges() {
        val root = Files.createTempDirectory("generation-policy-").toFile()
        try {
            val manifest = File(root, "manifest.json")
            Policy.writePrivate(manifest, "synthetic frozen manifest")
            val original = Policy.sourceHash(manifest)
            assertEquals(original, Policy.digest("synthetic frozen manifest".toByteArray()))
            Policy.writePrivate(manifest, "changed synthetic manifest")
            assertNotEquals(original, Policy.sourceHash(manifest))
            assertFalse(File(root, "manifest.json.tmp").exists())
        } finally { root.deleteRecursively() }
    }

    private fun rejects(block: () -> Unit) {
        try { block() } catch (_: IllegalArgumentException) { return }
        fail("Expected rejection")
    }
}
