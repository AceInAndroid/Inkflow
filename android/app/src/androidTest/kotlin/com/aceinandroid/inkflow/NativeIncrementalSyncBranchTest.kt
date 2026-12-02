package com.aceinandroid.inkflow

import com.aceinandroid.inkflow.core.sync.VocabularyDelta
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Pure protocol fixtures: no device, database or credentials are required. */
class NativeIncrementalSyncBranchTest {
    private class Server(val entries: Map<String, String> = emptyMap()) : WebDavClient {
        var downloadFailure: String? = null
        var uploadFailure: String? = null
        var writes = 0
        var ownEtag: String? = "etag"
        var expectedDirectory = "inkflow/data/vocabulary/v1"
        var captured: NativeIncrementalSyncPackage? = null
        override fun resources(path: String, depth: Int) = entries.map { (name, text) ->
            WebDavResource(name, false, text.toByteArray().size.toLong(), null,
                if (name == "local.json") ownEtag else "etag")
        }
        override fun ensureDirectory(path: String) = Unit
        override fun download(path: String, target: File, maxBytes: Long) {
            target.writeText(entries.getValue(path.substringAfterLast('/')))
            downloadFailure?.let { throw IOException(it) }
            require(target.length() <= maxBytes)
        }
        override fun upload(path: String, file: File, condition: WebDavWriteCondition?) {
            uploadFailure?.let { throw IOException(it) }
            assertEquals("$expectedDirectory/local.json", path)
            if ("local.json" in entries) assertEquals(WebDavWriteCondition.Match("etag"), condition)
            else assertTrue(condition is WebDavWriteCondition.Absent)
            captured = NativeIncrementalSyncPackage.decode(file.readText())
            assertEquals("local", captured!!.deviceId)
            writes++
        }
    }
    private fun packageData(device: String) = NativeIncrementalSyncPackage(VocabularyDelta.TYPE, device,
        100, mapOf("tb_vocabulary" to emptyList()))
    private fun fixture(test: (File) -> Unit) {
        val work = Files.createTempDirectory("incremental-branch-test").toFile()
        try { test(work) } finally { work.deleteRecursively() }
    }
    private fun run(server: Server, work: File, merge: (NativeIncrementalSyncPackage) -> Int = { 0 }) =
        NativeIncrementalSyncBranch(server, "local", work).synchronize("inkflow/data/vocabulary/v1", null, VocabularyDelta.TYPE,
            merge, { packageData("local") })

    @Test fun malformedPeerDoesNotPreventValidPeerOrOwnCapture() = fixture { work ->
        val server = Server(linkedMapOf("malformed.json" to "{", "peer.json" to packageData("peer").encode()))
        val merged = mutableListOf<String>()
        val report = run(server, work) { merged += it.deviceId; 0 }
        assertEquals(listOf("peer"), merged)
        assertEquals(IncrementalSyncReport(merged = 1, uploaded = 1, ignored = 1), report)
        assertEquals(1, server.writes)
        assertTrue(work.listFiles()!!.isEmpty())
    }

    @Test fun transportDownloadFailureEscapesAndCleansPartialFile() = fixture { work ->
        val server = Server(mapOf("peer.json" to packageData("peer").encode())).apply {
            downloadFailure = "connection reset"
        }
        try { run(server, work); fail("Network failure was swallowed") }
        catch (failure: IOException) { assertEquals("connection reset", failure.message) }
        assertEquals(0, server.writes)
        assertTrue(work.listFiles()!!.isEmpty())
    }

    @Test fun uploadFailureOnlyRecognizesExplicitPreconditionStatus() = fixture { work ->
        for (message in listOf("Remote library changed during sync (HTTP 412)", "WebDAV PUT failed: 412")) {
            val server = Server().apply { uploadFailure = message }
            assertEquals(1, run(server, work).conflicts)
        }
        for (message in listOf("HTTP 500", "connection to host 10.0.4.12 failed", "request 1412 failed")) {
            val server = Server().apply { uploadFailure = message }
            try { run(server, work); fail("Unrelated transport failure was treated as a conflict") }
            catch (failure: IOException) { assertEquals(message, failure.message) }
        }
        assertTrue(work.listFiles()!!.isEmpty())
    }
    private fun profile(device: String) = NativeIncrementalSyncPackage(NativeReaderPreferenceDelta.TYPE,
        device, 100, mapOf("tb_reader_profile_items" to emptyList()))
    private fun runProfile(server: Server, work: File,
        merge: (NativeIncrementalSyncPackage) -> Int = { 0 },
        capture: () -> NativeIncrementalSyncPackage = { profile("local") }) =
        NativeIncrementalSyncBranch(server, "local", work).synchronize(NativeReaderPreferenceDelta.DIRECTORY,
            null, NativeReaderPreferenceDelta.TYPE, merge, capture)

    @Test fun explicitGlobalScopeRejectsVocabularyPeerAndUsesConditionalOwnWrite() = fixture { work ->
        val server = Server(linkedMapOf("local.json" to profile("local").encode(),
            "peer.json" to profile("peer").encode(), "wrong.json" to packageData("wrong").encode()))
            .apply { expectedDirectory = NativeReaderPreferenceDelta.DIRECTORY }
        val merged = mutableListOf<String>()
        val report = runProfile(server, work, merge = { merged += it.deviceId; 0 })
        assertEquals(listOf("local", "peer"), merged)
        assertEquals(IncrementalSyncReport(merged = 2, uploaded = 1, ignored = 1), report)
        assertEquals(NativeReaderPreferenceDelta.TYPE, server.captured!!.type)
        assertNull(server.captured!!.bookKey)
        assertTrue(work.listFiles()!!.isEmpty())
    }

    @Test fun unknownOwnGlobalPackageRemainsUntouchedWhileValidPeerMerges() = fixture { work ->
        val own = org.json.JSONObject(profile("local").encode()).put("schemaVersion", 99).toString()
        val server = Server(linkedMapOf("local.json" to own, "peer.json" to profile("peer").encode()))
        var captures = 0
        val merged = mutableListOf<String>()
        val report = runProfile(server, work, merge = { merged += it.deviceId; 0 },
            capture = { captures++; profile("local") })
        assertEquals(listOf("peer"), merged)
        assertEquals(IncrementalSyncReport(merged = 1, conflicts = 1, ignored = 1), report)
        assertEquals(0, captures)
        assertEquals(0, server.writes)
        assertEquals(own, server.entries.getValue("local.json"))
        assertTrue(work.listFiles()!!.isEmpty())
    }

    @Test fun invalidCaptureIdentityTypeAndScopeNeverReachUpload() = fixture { work ->
        for (capture in listOf(profile("another"), packageData("local"),
            profile("local").copy(bookKey = "0123456789abcdef0123456789abcdef"),
            profile("local").copy(rows = mapOf("tb_agent_actions" to emptyList())))) {
            val server = Server().apply { expectedDirectory = NativeReaderPreferenceDelta.DIRECTORY }
            try { runProfile(server, work, capture = { capture }); fail("Wrong capture was published") }
            catch (_: IllegalArgumentException) { }
            catch (_: IOException) { }
            assertEquals(0, server.writes)
            assertTrue(work.listFiles()!!.isEmpty())
        }
    }

    @Test fun globalScopeRejectsBookBindingBeforeTransport() = fixture { work ->
        val server = Server()
        try {
            NativeIncrementalSyncBranch(server, "local", work).synchronize("unused",
                "0123456789abcdef0123456789abcdef", NativeReaderPreferenceDelta.TYPE,
                merge = { fail("Unexpected merge"); 0 }, capture = { error("Unexpected capture") })
            fail("Global branch accepted a book")
        } catch (_: IllegalArgumentException) { }
        assertEquals(0, server.writes)
    }

    @Test fun missingOrBlankOwnEtagProtectsGlobalFileAfterMergingPeers() = fixture { work ->
        for (etag in listOf(null, "", "   ")) {
            val server = Server(linkedMapOf("local.json" to profile("local").encode(),
                "peer.json" to profile("peer").encode())).apply { ownEtag = etag }
            val merged = mutableListOf<String>()
            var captures = 0
            val report = runProfile(server, work, merge = { merged += it.deviceId; 0 },
                capture = { captures++; profile("local") })
            assertEquals(listOf("local", "peer"), merged)
            assertEquals(IncrementalSyncReport(merged = 2, conflicts = 1), report)
            assertEquals(0, captures); assertEquals(0, server.writes)
            assertTrue(work.listFiles()!!.isEmpty())
        }
    }

}
