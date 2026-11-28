package com.aceinandroid.inkflow

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.*
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.AiProviderType
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.security.SecureRandom
import android.util.Base64
import com.aceinandroid.inkflow.RealBookGenerationAcceptanceSupport as Policy

/**
 * Opt-in real importer/gateway/service acceptance. Inputs ONLY: target private cache/
 * validation-book.epub and local-ai-validation.json (openaiUrl, anthropicUrl, key, model).
 * Never deletes inputs. Only absent exerciseRealBookGeneration=true skips.
 * Args: protocol=openai|anthropic, scope=READ_BOUNDARY|SELECTED_CHAPTERS|WHOLE_BOOK,
 * scopeAuthorized=true for unread scope; optional selectedChapterIndices, timeoutSeconds=7200.
 * WHOLE_BOOK is uncapped. Optional canonical UUID runId, preserveOnFailure=false, resume=false.
 * Resume requires explicit runId and exactly the original input bytes, scope, selection and consent.
 * Private immutable manifest: cache/real-book-generation-<runId>/manifest.json. Do not export it.
 * Safe latest/attempt reports: cache/real-book-generation-acceptance-<runId>[-<attemptId>].json.
 * Reports contain attempt-local usage/counters and safe diagnostics; never payload/text/config.
 */
@RunWith(AndroidJUnit4::class)
class NativeRealBookGenerationAcceptanceTest {
    // Same isolation boundary as NativeBookGenerationTest; persistent ownership survives new runners.
    private class FixtureContext(base: Context, val root: File) : ContextWrapper(base) {
        private val ledger = File(root, "preference-names.txt")
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String) = File(root, "databases/$name").apply { parentFile!!.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?) =
            SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        private fun ownedPreferences(): List<String> = if (!ledger.isFile) emptyList() else ledger.readLines().also { names ->
            require(names.all { it.startsWith("${root.name}-") && it.matches(Regex("[A-Za-z0-9_.-]+")) })
        }
        @Synchronized override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            require(name.matches(Regex("[A-Za-z0-9_.-]+")))
            val scoped = "${root.name}-$name"
            val names = ownedPreferences()
            if (scoped !in names) Policy.writePrivate(ledger, (names + scoped).joinToString("\n"))
            return baseContext.getSharedPreferences(scoped, mode)
        }
        @Synchronized fun flush() {
            ownedPreferences().forEach { check(baseContext.getSharedPreferences(it, MODE_PRIVATE).edit().commit()) }
        }
        @Synchronized fun clean() {
            ownedPreferences().forEach { check(baseContext.deleteSharedPreferences(it)) }
            check(root.deleteRecursively())
        }
    }

    private class Counters {
        var protocol = "unconfigured"
        var scope = "unconfigured"
        var stage = "configuration"
        var failureLine = -1
        var exceptionCategory = "none"
        var causeCategory = "none"
        var httpStatus = "NOT_EXPOSED"
        var retryable = false
        var taskstatus = "not_created"
        var requestCount = 0
        var completedRequestCount = 0
        var completedTransportAttempts = 0
        var inputTokens = 0L
        var outputTokens = 0L
        var estimatedTokenRequests = 0
        var checkpointCount = 0
        var initialCheckpointCount = 0
        var expectedCheckpointCount = 0
        var safeCount = -1
        var allCount = -1
        var resumed = false
        var fixturePreserved = false
        var resumeAvailable = false
        var checkpointIntegrityVerified = false
        fun failed(caught: Throwable) {
            failureLine = caught.stackTrace.firstOrNull {
                it.className.contains("NativeRealBookGenerationAcceptanceTest") && it.methodName != "prove"
            }?.lineNumber ?: -1
            val safe = Policy.failure(caught)
            exceptionCategory = safe.category; causeCategory = safe.causeCategory
            retryable = safe.retryable; httpStatus = safe.httpStatus
        }
        fun json(report: Boolean = true): JSONObject {
            val value = JSONObject().put("protocol", protocol).put("scope", scope).put("taskstatus", taskstatus)
                .put("requestCount", requestCount).put("completedRequestCount", completedRequestCount)
                .put("completedTransportAttempts", completedTransportAttempts)
                .put("inputTokens", inputTokens).put("outputTokens", outputTokens)
                .put("estimatedTokenRequests", estimatedTokenRequests).put("checkpointCount", checkpointCount)
                .put("initialCheckpointCount", initialCheckpointCount).put("expectedCheckpointCount", expectedCheckpointCount)
                .put("safeCount", safeCount).put("allCount", allCount).put("stage", stage)
                .put("failureLine", failureLine).put("exceptionCategory", exceptionCategory).put("causeCategory", causeCategory)
                .put("retryable", retryable).put("httpStatus", httpStatus.toIntOrNull() ?: httpStatus)
            if (report) value.put("resumed", resumed).put("fixturePreserved", fixturePreserved)
                .put("resumeAvailable", resumeAvailable).put("usageScope", "THIS_ATTEMPT")
                .put("checkpointIntegrityVerified", checkpointIntegrityVerified)
            return value
        }
    }

    @Test fun explicitlyAuthorizedRealBookCompletesWithSafeAndGrantedViews() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Requires exerciseRealBookGeneration=true", args.getString("exerciseRealBookGeneration") == "true")
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        var runId = UUID.randomUUID().toString() // Safe report identity even for a malformed supplied UUID.
        val attemptId = UUID.randomUUID().toString()
        val counters = Counters()
        var context: FixtureContext? = null
        var store: BookStore? = null
        var bookId: Long? = null
        var taskId: String? = null
        var snapshot: ReadingContextSnapshot? = null
        var failure: Throwable? = null
        var lockFile: RandomAccessFile? = null
        var lock: FileLock? = null
        var preserve = false
        var resumeVerified = false
        var manifestReady = false
        var root: File? = null
        var expectedForReport: List<ReadingChunk>? = null
        var initialForReport = emptyList<String>()
        try {
            runId = Policy.runId(args.getString("runId"))
            val resume = Policy.flag(args.getString("resume"))
            preserve = Policy.flag(args.getString("preserveOnFailure"))
            counters.resumed = resume
            prove(!resume || args.getString("runId") != null)
            val protocol = args.getString("protocol")
            prove(protocol in setOf("openai", "anthropic"))
            val scope = GenerationScope.valueOf(requireNotNull(args.getString("scope")))
            counters.protocol = requireNotNull(protocol); counters.scope = scope.name
            val consent = Policy.flag(args.getString("scopeAuthorized"))
            prove(scope == GenerationScope.READ_BOUNDARY || consent)
            prove(scope == GenerationScope.SELECTED_CHAPTERS || args.getString("selectedChapterIndices") == null)
            val selection = Policy.selection(args.getString("selectedChapterIndices"))
            val timeout = args.getString("timeoutSeconds")?.let { requireNotNull(it.toLongOrNull()) } ?: 7200L
            prove(timeout in 1..86400)
            val source = File(target.cacheDir, "validation-book.epub")
            val settingsFile = File(target.cacheDir, "local-ai-validation.json")
            prove(source.isFile && settingsFile.isFile)
            val settingsBytes = settingsFile.readBytes()
            val settings = JSONObject(settingsBytes.toString(Charsets.UTF_8))
            val provider = RegisteredAiProvider("real-book-validation", "Private acceptance provider",
                AiProviderConfig(if (protocol == "openai") AiProviderType.OPENAI_COMPATIBLE else AiProviderType.ANTHROPIC,
                    settings.getString(if (protocol == "openai") "openaiUrl" else "anthropicUrl").trim(),
                    settings.getString("key"), settings.getString("model").trim()))
            prove(provider.config.isConfigured)
            val fixtureRoot = File(target.cacheDir, "real-book-generation-$runId")
            root = fixtureRoot
            counters.stage = "fixture_ownership"
            if (resume) prove(fixtureRoot.isDirectory) else prove(fixtureRoot.mkdir()) // Never reuse/collide.
            lockFile = RandomAccessFile(File(fixtureRoot, "run.lock"), "rw")
            lock = requireNotNull(lockFile.channel.tryLock())
            val manifestFile = File(fixtureRoot, "manifest.json")
            val frozen = if (resume) JSONObject(manifestFile.readText()).also {
                prove(it.getInt("version") == 1 && it.getString("runId") == runId)
            } else null
            val salt = frozen?.getString("settingsSalt")?.let { Base64.decode(it, Base64.NO_WRAP) }
                ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
            val inputs = Policy.FrozenInputs(protocol, scope.name, consent, selection,
                Policy.sourceHash(source), Policy.settingsBinding(settingsBytes, salt))
            counters.stage = "resume_inputs"
            frozen?.let { frozenInputs(it.getJSONObject("inputs")).requireSame(inputs) }
            val fixture = FixtureContext(target, fixtureRoot)
            context = fixture
            val db = BookStore(fixture)
            store = db
            counters.stage = if (resume) "resume_identity" else "import"
            // Resume never imports or overwrites provider settings/reading position.
            val imported = if (frozen != null) db.all().single().also {
                prove(it.id == frozen.getLong("bookId"))
            } else db.import(Uri.fromFile(source))
            bookId = imported.id
            prove(imported.file.canonicalPath.startsWith(fixture.filesDir.canonicalPath + File.separator))
            prove(Policy.sourceHash(imported.file) == inputs.sourceHash)
            val document = BookParser.inspect(imported.file, imported.title)
            if (!resume) NativeAiStore(fixture).saveRegistry(AiProviderRegistry(listOf(provider)))
            val registry = NativeAiStore(fixture).loadRegistry()
            prove(registry.conversationId == provider.id && registry.lightweightId == null)
            prove(registry.providers.size == 1 && registry.providers.single().let {
                it.id == provider.id && it.config == provider.config && it.apiKeys == provider.apiKeys
            })
            val gateway = NativeAiGateway(fixture, db)
            val callsByChunk = mutableMapOf<String, Int>()
            var pendingIds = emptySet<String>()
            val service = NativeBookGenerationService(db, NativeBookRequestExecutor { request, onDelta ->
                counters.stage = "gateway"
                val grant = requireNotNull(request.generationAuthorization)
                val chunk = requireNotNull(request.generationSource).chunk
                prove(chunk.id in pendingIds) // Committed chunks must never reach the real gateway again.
                prove(grant.bookId == imported.id && grant.taskId == taskId && grant.scope == scope)
                prove(request.workload == "reading.wiki" && request.userAuthorized && request.bookViewAuthorization == null)
                prove(request.snapshot.readingProgress == snapshot?.readingProgress)
                val call = (callsByChunk[chunk.id] ?: 0) + 1
                callsByChunk[chunk.id] = call
                prove(call in 1..2)
                prove(request.id == "$taskId:${chunk.id}" + if (call == 2) ":repair" else "")
                prove(if (call == 2) request.requiredProviderId == provider.id else request.requiredProviderId == null)
                counters.requestCount++
                val result = gateway.execute(request, onDelta) // Real stream, production schema/Evidence/one repair.
                counters.completedRequestCount++
                counters.completedTransportAttempts += result.attempts
                counters.inputTokens += result.usage.input; counters.outputTokens += result.usage.output
                if (result.usage.estimated) counters.estimatedTokenRequests++
                prove(result.providerId == provider.id && result.model == provider.config.model)
                counters.stage = "generation_validation"
                result
            })
            val eligible = service.selectableChapters(imported).map { it.first }
            prove(eligible.size >= 2)
            counters.stage = if (resume) "resume_anchor" else "reading_anchor"
            val oldTask = frozen?.let {
                requireNotNull(ReadingTaskRepository(db).get(imported.id, it.getString("taskId"))).also { task ->
                    prove(task.payload == it.getString("taskPayload"))
                    prove(ReadingTaskRepository(db).list(imported.id).size == 1)
                    prove(task.state.status in setOf("queued", "running", "paused", "failed", "completed"))
                    prove(anchorHash(imported) == it.getString("anchorHash"))
                }
            }
            val anchored: StoredBook
            val captured: ReadingContextSnapshot
            val substantiveReadHref: String?
            if (oldTask != null) {
                anchored = imported
                captured = snapshotFrom(JSONObject(oldTask.payload).getJSONObject("snapshot"))
                substantiveReadHref = null
                prove(db.textOffset(imported.id, captured.chapterIndex) == frozen.getInt("textOffset"))
                prove(captured.readOffset == frozen.getInt("textOffset"))
            } else {
                val anchor = createAnchor(db, imported, document, eligible)
                anchored = anchor.book; captured = anchor.snapshot; substantiveReadHref = anchor.readHref
            }
            snapshot = captured
            val currentIndex = captured.chapterIndex
            val offset = captured.readOffset
            val boundary = captured.readingProgress
            prove(eligible.any { href -> document.chapters.indexOfFirst { it.path == href } >= currentIndex })
            prove(counters.requestCount == 0)
            counters.stage = "plan"
            val selected = if (scope != GenerationScope.SELECTED_CHAPTERS) emptyList() else if (oldTask != null) {
                strings(JSONObject(oldTask.payload).getJSONArray("chapters"))
            } else if (selection == "default") {
                listOf(requireNotNull(substantiveReadHref), eligible.first { href ->
                    document.chapters.indexOfFirst { it.path == href } > currentIndex &&
                        BookParser.readChapter(imported.file, document.chapters.first { it.path == href })
                            .count { !it.isWhitespace() } >= 800
                })
            } else selection.split(',').map { requireNotNull(document.chapters.getOrNull(it.toInt())).path }
                .also { paths -> prove(paths.all { it in eligible }) }
            val plan = service.plan(anchored, captured, NativeBookGenerationKind.WIKI, scope, selected)
            val expectedHrefs = when (scope) {
                GenerationScope.READ_BOUNDARY -> eligible.filter { href -> document.chapters.indexOfFirst { it.path == href } < currentIndex }
                GenerationScope.SELECTED_CHAPTERS -> eligible.filter { it in selected }
                GenerationScope.WHOLE_BOOK -> eligible // NO chapter/chunk cap.
            }
            prove(plan.chapterHrefs == expectedHrefs && expectedHrefs.isNotEmpty())
            // Authorized input scope and captured reading cursor are different boundaries.
            // Derive the expected scope endpoint from the real manifest, not the service payload.
            val expectedLimit = if (scope == GenerationScope.READ_BOUNDARY) boundary else
                expectedHrefs.maxOf { href -> (document.chapters.indexOfFirst { it.path == href } + 1).toDouble() / document.chapters.size }
            prove(plan.boundary == expectedLimit)
            prove(plan.contentHash == inputs.sourceHash)
            val expectedChunks = document.chapters.filter { it.path in expectedHrefs }.flatMap {
                ReadingChunker().chunk(it.path, BookParser.readChapter(anchored.file, it))
            }
            expectedForReport = expectedChunks
            counters.expectedCheckpointCount = expectedChunks.size
            prove(expectedChunks.isNotEmpty())
            if (oldTask == null && scope != GenerationScope.READ_BOUNDARY) {
                rejects { service.create(plan, userAuthorized = true, scopeAuthorized = false) }
                prove(ReadingTaskRepository(db).list(imported.id).isEmpty())
            }
            val task = oldTask ?: service.create(plan, userAuthorized = true, scopeAuthorized = consent)
            taskId = task.id
            prove(task.bookId == imported.id && task.state.type == NativeBookGenerationKind.WIKI.taskType)
            val payload = JSONObject(task.payload)
            prove(payload.getInt("version") == 2 && payload.getString("scope") == scope.name && payload.getBoolean("scopeConfirmed"))
            prove(payload.getLong("bookId") == imported.id && payload.getString("kind") == "WIKI")
            prove(payload.getString("contentHash") == plan.contentHash && payload.getString("pipeline") == ReadingChunker().pipelineVersion)
            prove(payload.getDouble("boundary") == expectedLimit && snapshotFrom(payload.getJSONObject("snapshot")) == captured)
            prove(strings(payload.getJSONArray("chapters")) == expectedHrefs)
            val initialRows = checkpoints(task)
            val initialRecords = (0 until initialRows.length()).map { initialRows.getJSONObject(it).toString() }
            val remaining = Policy.remaining(expectedChunks.map(::identity), identities(initialRows))
            initialForReport = initialRecords
            pendingIds = remaining.map { it.id }.toSet()
            counters.initialCheckpointCount = initialRows.length(); counters.checkpointCount = initialRows.length()
            if (task.state.status == "completed") prove(remaining.isEmpty())
            counters.stage = "manifest"
            if (frozen == null) {
                fixture.flush() // Persist original provider config/anchor before the first request.
                Policy.writePrivate(manifestFile, JSONObject().put("version", 1).put("runId", runId)
                    .put("settingsSalt", Base64.encodeToString(salt, Base64.NO_WRAP)).put("inputs", inputsJson(inputs))
                    .put("bookId", imported.id).put("taskId", task.id).put("taskPayload", task.payload)
                    .put("anchorHash", anchorHash(anchored)).put("textOffset", offset).toString())
            }
            manifestReady = true
            resumeVerified = resume
            prove(counters.requestCount == 0)
            counters.stage = "generation"
            if (task.state.status != "completed") {
                // Only the existing repository restoration boundary may recover interrupted tasks.
                if (resume && task.state.status in setOf("queued", "running")) ReadingTaskRepository(db).restorePaused(imported.id)
                withTimeout(timeout * 1000) {
                    service.run(imported.id, task.id, userAuthorized = true) { live ->
                        counters.taskstatus = live.state.status; counters.checkpointCount = checkpoints(live).length()
                        validateCheckpointState(live, expectedChunks, initialRecords)
                        log(counters)
                    }
                }
            }
            counters.stage = "checkpoints"
            val completed = requireNotNull(ReadingTaskRepository(db).get(imported.id, task.id))
            prove(completed.state.status == "completed" && completed.state.progress == 1.0)
            validateCheckpoints(completed, expectedChunks)
            val finalRows = checkpoints(completed)
            prove(initialRecords == (0 until initialRows.length()).map { finalRows.getJSONObject(it).toString() })
            prove(callsByChunk.keys == pendingIds)
            prove(counters.requestCount in remaining.size..remaining.size * 2)
            counters.checkpointCount = checkpoints(completed).length()
            counters.taskstatus = completed.state.status
            counters.stage = "visibility"
            val requestsBeforeViews = counters.requestCount
            validateViews(db, imported.id, captured, expectedHrefs, counters)
            rejects { BookWikiRepository(db).materials(imported.id, boundary, captured, BookViewAuthorization(imported.id + 1, true)) }
            rejects { BookWikiRepository(db).materials(imported.id, boundary, captured, BookViewAuthorization(imported.id, false)) }
            prove(counters.requestCount == requestsBeforeViews)
            counters.stage = "reading_progress"
            prove(db.all().single() == anchored && db.textOffset(imported.id, currentIndex) == offset)
            prove(source.isFile && settingsFile.isFile)
            counters.stage = "persistence"
            fixture.flush()
            store = null
            db.close()
            val reopened = BookStore(fixture)
            store = reopened
            val durable = requireNotNull(ReadingTaskRepository(reopened).get(imported.id, task.id))
            prove(durable.state.status == "completed" && durable.checkpoint == completed.checkpoint)
            validateCheckpoints(durable, expectedChunks)
            validateViews(reopened, imported.id, captured, expectedHrefs, counters)
            prove(reopened.all().single() == anchored && reopened.textOffset(imported.id, currentIndex) == offset)
            prove(counters.requestCount == requestsBeforeViews)
            counters.stage = "completed"
        } catch (caught: Throwable) {
            failure = caught
            counters.failed(caught)
        } finally {
            // No original exceptions/causes/suppressed values enter JUnit, logcat or reports.
            val activeStore = store
            val activeBook = bookId
            val activeTask = taskId
            if (activeStore != null && activeBook != null && activeTask != null) {
                try {
                    ReadingTaskRepository(activeStore).get(activeBook, activeTask)?.let {
                        counters.taskstatus = it.state.status; counters.checkpointCount = checkpoints(it).length()
                        expectedForReport?.let { expected ->
                            validateCheckpointState(it, expected, initialForReport)
                            counters.checkpointIntegrityVerified = true
                        }
                    }
                    snapshot?.let {
                        val wiki = BookWikiRepository(activeStore)
                        counters.safeCount = wiki.materials(activeBook, it.readingProgress, it).size
                        counters.allCount = wiki.materials(activeBook, it.readingProgress, it, BookViewAuthorization(activeBook, true)).size
                    }
                } catch (caught: Throwable) {
                    if (failure == null) { failure = caught; counters.stage = "report_statistics"; counters.failed(caught) }
                }
            }
            var closedSafely = true
            try { context?.flush() } catch (caught: Throwable) {
                closedSafely = false
                if (failure == null) { failure = caught; counters.stage = "fixture_flush"; counters.failed(caught) }
            }
            try { store?.close() } catch (caught: Throwable) {
                closedSafely = false
                if (failure == null) { failure = caught; counters.stage = "fixture_close"; counters.failed(caught) }
            }
            // Rejected resumes/collisions never remove someone else's preserved data.
            val keep = !closedSafely || failure != null && (preserve || counters.resumed && !resumeVerified)
            if (!keep) try { context?.clean() } catch (caught: Throwable) {
                if (failure == null) { failure = caught; counters.stage = "fixture_cleanup"; counters.failed(caught) }
            }
            counters.fixturePreserved = root?.isDirectory == true
            counters.resumeAvailable = counters.fixturePreserved && (manifestReady || root?.let { File(it, "manifest.json").isFile } == true)
            try {
                val report = counters.json().toString()
                Policy.writePrivate(File(target.cacheDir, "real-book-generation-acceptance-$runId-$attemptId.json"), report)
                if (lock != null) Policy.writePrivate(File(target.cacheDir, "real-book-generation-acceptance-$runId.json"), report)
            } catch (caught: Throwable) {
                if (failure == null) { failure = caught; counters.stage = "report_write"; counters.failed(caught) }
            }
            try { lock?.release(); lockFile?.close() } catch (caught: Throwable) {
                if (failure == null) { failure = caught; counters.stage = "fixture_unlock"; counters.failed(caught) }
            }
            log(counters)
        }
        if (failure != null) throw AssertionError("stage=${counters.stage} exceptionCategory=${counters.exceptionCategory}")
    }

    private data class Anchor(val book: StoredBook, val snapshot: ReadingContextSnapshot, val readHref: String)
    private fun createAnchor(db: BookStore, imported: StoredBook, document: BookDocument, eligible: List<String>): Anchor {
        val substantiveReadHref = eligible.first { href ->
            BookParser.readChapter(imported.file, document.chapters.first { it.path == href })
                .count { !it.isWhitespace() } >= 800
        }
        val firstReadIndex = document.chapters.indexOfFirst { it.path == substantiveReadHref }
        val currentIndex = (firstReadIndex + 1 until document.chapters.size).first {
            BookParser.readChapter(imported.file, document.chapters[it]).length >= 2
        }
        val chapter = document.chapters[currentIndex]
        val body = BookParser.readEpubText(imported.file, chapter)
        prove(body.text.length >= 2)
        val offset = minOf(32, (body.text.length / 4).coerceAtLeast(1))
        val cfi = requireNotNull(body.cfiAt(requireNotNull(chapter.baseCfi), offset))
        val boundary = (currentIndex + offset.toDouble() / body.text.length) / document.chapters.size
        prove(boundary > 0.0 && boundary < 0.5)
        db.savePosition(imported.id, currentIndex, cfi, boundary)
        db.saveTextPosition(imported.id, currentIndex, offset, boundary)
        val anchored = db.all().single()
        val captured = ReadingContextSnapshot(anchored.title, anchored.author, chapter.title,
            progressPercent = (boundary * 100).toInt(), readingProgress = boundary,
            chapterIndex = currentIndex, readOffset = offset)
        return Anchor(anchored, captured, substantiveReadHref)
    }

    private fun strings(array: JSONArray) = (0 until array.length()).map { array.getString(it) }
    private fun anchorHash(book: StoredBook) = Policy.digest(book.toString().toByteArray(Charsets.UTF_8))
    private fun snapshotFrom(value: JSONObject) = ReadingContextSnapshot(value.getString("bookTitle"),
        value.getString("bookAuthor"), value.getString("chapterTitle"), progressPercent = value.getInt("progressPercent"),
        readingProgress = value.getDouble("readingProgress"), chapterIndex = value.getInt("chapterIndex"),
        readOffset = value.getInt("readOffset"))
    private fun inputsJson(value: Policy.FrozenInputs) = JSONObject().put("protocol", value.protocol)
        .put("scope", value.scope).put("scopeAuthorized", value.scopeAuthorized).put("selection", value.selection)
        .put("sourceHash", value.sourceHash).put("settingsBinding", value.settingsBinding)
    private fun frozenInputs(value: JSONObject) = Policy.FrozenInputs(value.getString("protocol"),
        value.getString("scope"), value.getBoolean("scopeAuthorized"), value.getString("selection"),
        value.getString("sourceHash"), value.getString("settingsBinding"))
    private fun identity(chunk: ReadingChunk) = Policy.Checkpoint(chunk.id, chunk.contentHash, chunk.chapterHref,
        chunk.startOffset, chunk.endOffset, chunk.pipelineVersion)
    private fun identities(array: JSONArray) = (0 until array.length()).map { index ->
        val row = array.getJSONObject(index)
        Policy.Checkpoint(row.getString("id"), row.getString("hash"), row.getString("chapter"),
            row.getInt("startOffset"), row.getInt("endOffset"), row.getString("pipeline"))
    }

    private fun validateViews(store: BookStore, bookId: Long, snapshot: ReadingContextSnapshot,
                              expectedHrefs: List<String>, counters: Counters) {
        val wiki = BookWikiRepository(store)
        val grant = BookViewAuthorization(bookId, true)
        val safe = wiki.materials(bookId, snapshot.readingProgress, snapshot)
        val all = wiki.materials(bookId, snapshot.readingProgress, snapshot, grant)
        counters.safeCount = safe.size
        counters.allCount = all.size
        prove(all.isNotEmpty()) // Only empty arrays is not useful real-book generation acceptance.
        val expectedSafe = all.filter { item -> item.visibleFromProgress <= snapshot.readingProgress && item.sources.all {
            it.progress <= snapshot.readingProgress && (it.chapterIndex < snapshot.chapterIndex ||
                it.chapterIndex == snapshot.chapterIndex && it.endOffset in 0..snapshot.readOffset)
        } }
        prove(safe.map { it.id }.toSet() == expectedSafe.map { it.id }.toSet())
        val book = store.all().single()
        val document = BookParser.inspect(book.file, book.title)
        val textByHref = mutableMapOf<String, String>()
        all.forEach { item ->
            prove(item.bookId == bookId && item.kind in WIKI_KINDS && item.title.isNotBlank())
            prove(item.title.length <= 300 && item.summary.length <= 3000 && item.body.length <= 12000)
            prove(item.summary.isNotBlank() || item.body.isNotBlank())
            prove(item.sources.isNotEmpty())
            item.sources.forEach { source ->
                prove(source.chapterHref in expectedHrefs)
                val chapter = requireNotNull(document.chapters.getOrNull(source.chapterIndex))
                prove(chapter.path == source.chapterHref)
                val text = textByHref.getOrPut(chapter.path) { BookParser.readChapter(book.file, chapter) }
                val start = source.endOffset - source.text.length
                prove(start >= 0 && source.endOffset <= text.length)
                prove(source.text.count { !it.isWhitespace() } >= 4 && text.substring(start, source.endOffset) == source.text)
                prove(source.progress == (source.chapterIndex + 1).toDouble() / document.chapters.size)
            }
        }
        val hasReadSources = expectedHrefs.any { href -> document.chapters.indexOfFirst { it.path == href } < snapshot.chapterIndex }
        if (hasReadSources) prove(safe.isNotEmpty())
        val hasUnreadSources = expectedHrefs.any { href -> document.chapters.indexOfFirst { it.path == href } >= snapshot.chapterIndex }
        if (hasUnreadSources) {
            prove(all.size > safe.size)
            val safeIds = safe.map { it.id }.toSet()
            val hidden = all.first { it.id !in safeIds }
            val source = hidden.sources.first { it.progress > snapshot.readingProgress || it.chapterIndex > snapshot.chapterIndex ||
                it.chapterIndex == snapshot.chapterIndex && it.endOffset > snapshot.readOffset }
            val resolver = NativeBookSourceResolver(store)
            prove(resolver.resolve(bookId, source, snapshot) == null)
            prove(resolver.resolve(bookId, source, snapshot, grant) == source)
            prove(resolver.resolve(bookId, source, snapshot, grant.copy(bookId = bookId + 1)) == null)
            prove(resolver.resolve(bookId, source, snapshot, grant.copy(userConfirmed = false)) == null)
        } else prove(safe == all)
        safe.firstOrNull()?.sources?.firstOrNull()?.let { prove(NativeBookSourceResolver(store).resolve(bookId, it, snapshot) == it) }
        prove(wiki.materials(bookId, snapshot.readingProgress, snapshot) == safe)
    }

    private fun validateCheckpointState(task: StoredReadingTask, expected: List<ReadingChunk>, initial: List<String>) {
        val rows = checkpoints(task)
        Policy.remaining(expected.map(::identity), identities(rows))
        prove(rows.length() >= initial.size)
        prove(initial == initial.indices.map { rows.getJSONObject(it).toString() })
    }
    private fun validateCheckpoints(task: StoredReadingTask, expected: List<ReadingChunk>) {
        prove(Policy.remaining(expected.map(::identity), identities(checkpoints(task))).isEmpty())
    }
    private fun checkpoints(task: StoredReadingTask) = JSONObject(task.checkpoint).optJSONArray("chunks") ?: JSONArray()
    private fun prove(condition: Boolean) { if (!condition) throw AssertionError() }
    private fun rejects(block: () -> Unit) {
        var rejected = false
        try { block() } catch (_: IllegalArgumentException) { rejected = true }
        prove(rejected)
    }
    private fun log(counters: Counters) { Log.i("RealBookGenerationAcceptance", counters.json(report = false).toString()) }
    private companion object {
        val WIKI_KINDS = setOf("wiki.chapter", "wiki.concept", "wiki.argument", "wiki.method", "wiki.theme", "wiki.question")
    }
}
