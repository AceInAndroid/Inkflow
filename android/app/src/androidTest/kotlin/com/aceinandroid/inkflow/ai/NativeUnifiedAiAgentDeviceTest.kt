package com.aceinandroid.inkflow.ai

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.StoredBook
import com.aceinandroid.inkflow.core.AiChatMessage
import com.aceinandroid.inkflow.core.AiProviderConfig
import com.aceinandroid.inkflow.core.AiProviderType
import com.aceinandroid.inkflow.core.AiRole
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.ai.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.UUID
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class NativeUnifiedAiAgentDeviceTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = mutableSetOf<String>()

    private fun sandbox(block: (File) -> Unit) {
        val root = File(base.cacheDir, "unified-agent-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            block(root)
        } finally {
            root.deleteRecursively()
            prefs.forEach(base::deleteSharedPreferences)
        }
    }

    private inner class LocalContext(root: File, name: String) : ContextWrapper(base) {
        private val dir = File(root, name).apply { mkdirs() }
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(dir, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(dir, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String): File = File(dir, "databases/$name").apply { parentFile!!.mkdirs() }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(
            name: String,
            mode: Int,
            factory: SQLiteDatabase.CursorFactory?,
            errorHandler: DatabaseErrorHandler?,
        ): SQLiteDatabase = SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val id = "${dir.parentFile?.name}-${dir.name}-$name"
            prefs += id
            return base.getSharedPreferences(id, mode)
        }
    }

    private fun importMultiChapterBook(ctx: Context, store: BookStore): StoredBook {
        val text = buildString {
            appendLine("Chapter 1 Beginning")
            appendLine("ALICE_INTRO: Alice arrived at the coastal observatory on a stormy night carrying an old brass telescope.")
            appendLine()
            appendLine("Chapter 2 Investigation")
            appendLine("BOB_CLUE: Bob found the cipher notebook hidden beneath the floorboards of the library.")
            appendLine()
            appendLine("Chapter 3 Finale")
            appendLine("SECRET_ENDING: The true architect of the lighthouse signal was revealed to be Captain Moreau.")
        }
        val file = File(ctx.cacheDir, "agent_demo_${UUID.randomUUID().toString().take(6)}.txt").apply { writeText(text) }
        return store.import(Uri.fromFile(file))
    }

    @Test
    fun localMemoryStorePersistsFiltersSpoilersAndSupports30DayUndo() = sandbox { root ->
        val ctx = LocalContext(root, "memory")
        val store = BookStore(ctx)
        val book = importMultiChapterBook(ctx, store)
        val memoryStore = NativeLocalMemoryStore(ctx, store)

        val earlySnap = ReadingContextSnapshot(
            bookTitle = book.title,
            bookAuthor = book.author,
            chapterTitle = "Chapter 1 Beginning",
            progressPercent = 25,
            readingProgress = 0.25,
            chapterIndex = 0,
            readOffset = 200,
        )
        val lateSnap = earlySnap.copy(
            chapterTitle = "Chapter 3 Finale",
            progressPercent = 90,
            readingProgress = 0.90,
            chapterIndex = 2,
            readOffset = 200,
        )

        val action1 = memoryStore.saveBookSection(
            bookId = book.id,
            section = BookMemorySection.CHARACTERS,
            title = "Cast Notes",
            markdown = "- Alice: arrived at the coastal observatory.",
            snapshot = earlySnap,
            append = false,
        )
        memoryStore.saveBookSection(
            bookId = book.id,
            section = BookMemorySection.OVERVIEW,
            title = "Finale Summary",
            markdown = "Captain Moreau built the signal.",
            snapshot = lateSnap,
            append = false,
        )

        store.writableDatabase.execSQL("UPDATE tb_books SET reading_percentage = 0.30 WHERE id = ?", arrayOf(book.id))

        val safeDocs = memoryStore.loadBookMemory(book.id, earlySnap, viewAuthorization = null)
        assertEquals(listOf(BookMemorySection.CHARACTERS), safeDocs.map { it.section })

        val fullDocs = memoryStore.loadBookMemory(book.id, earlySnap, viewAuthorization = BookViewAuthorization(book.id, true))
        assertEquals(2, fullDocs.size)

        val undoResult = NativeReadingActions(store).undo(action1)
        assertEquals(NativeReadingUndoResult.UNDONE, undoResult)
        assertTrue(memoryStore.loadBookMemory(book.id, earlySnap, viewAuthorization = null).isEmpty())

        // Global reader memory atomic save + append dedupe
        memoryStore.saveGlobalMemory("# Reader Profile\n- Prefers concise structural notes.", append = false)
        memoryStore.saveGlobalMemory("- Focuses on sci-fi and history.", append = true)
        memoryStore.saveGlobalMemory("- Focuses on sci-fi and history.", append = true)
        val global = memoryStore.loadGlobalMemory()
        assertTrue(global.markdown.contains("concise structural notes"))
        assertEquals(1, Regex("Focuses on sci-fi and history").findAll(global.markdown).count())
    }

    @Test
    fun toolExecutorEnforcesSpoilerBoundaryAndNeverMutatesSilently() = sandbox { root ->
        val ctx = LocalContext(root, "tools")
        val store = BookStore(ctx)
        val book = importMultiChapterBook(ctx, store)
        val doc = BookParser.inspect(book.file, book.title)
        assertTrue("Expected multi-chapter test book, got ${doc.chapters.size}", doc.chapters.size >= 3)
        store.writableDatabase.execSQL("UPDATE tb_books SET reading_percentage = 0.30, last_read_position = '0' WHERE id = ?", arrayOf(book.id))

        val ch0Text = BookParser.readChapter(book.file, doc.chapters[0])
        val snapshot = ReadingContextSnapshot(
            bookTitle = book.title,
            bookAuthor = book.author,
            chapterTitle = doc.chapters[0].title,
            precedingContext = ch0Text,
            progressPercent = 30,
            readingProgress = 0.30,
            chapterIndex = 0,
            readOffset = ch0Text.length,
        )
        val executor = NativeReadingToolExecutor(ctx, store, book.id, snapshot, preferChinese = false)

        runBlocking {
            val ch0 = executor.execute(AgentToolCall("c1", ReadingAgentToolCatalog.TOOL_READ_CHAPTER, """{"chapterIndex":0}"""))
            assertFalse(ch0.isError)
            assertTrue(ch0.content.contains("ALICE_INTRO"))
            assertTrue(ch0.citations.isNotEmpty())

            val ch2 = executor.execute(AgentToolCall("c2", ReadingAgentToolCatalog.TOOL_READ_CHAPTER, """{"chapterIndex":2}"""))
            assertTrue(ch2.isError)
            assertFalse(ch2.content.contains("SECRET_ENDING"))

            val unreadSearch = executor.execute(AgentToolCall("c3", ReadingAgentToolCatalog.TOOL_SEARCH_BOOK, """{"query":"SECRET_ENDING"}"""))
            assertFalse(unreadSearch.isError)
            assertFalse(unreadSearch.content.contains("Captain Moreau"))

            val readSearch = executor.execute(AgentToolCall("c4", ReadingAgentToolCatalog.TOOL_SEARCH_BOOK, """{"query":"ALICE_INTRO"}"""))
            assertFalse(readSearch.isError)
            assertTrue(readSearch.content.contains("ALICE_INTRO"))
            assertTrue(readSearch.citations.isNotEmpty())

            val propose = executor.execute(
                AgentToolCall(
                    "c5",
                    ReadingAgentToolCatalog.TOOL_PROPOSE_MEMORY,
                    """{"scope":"book","section":"characters","title":"Alice","summary":"Protagonist","markdown":"- Alice carries a brass telescope."}""",
                ),
            )
            assertFalse(propose.isError)
            assertTrue(propose.proposal is AgentActionProposal.MemoryUpdate)
            assertEquals(0, NativeLocalMemoryStore(ctx, store).loadBookMemory(book.id, snapshot, includeLegacyAndNotes = false).size)
        }
    }

    @Test
    fun endToEndMultiStepAgentLoopOverRealLoopbackSse() = sandbox { root ->
        val ctx = LocalContext(root, "e2e")
        val store = BookStore(ctx)
        val book = importMultiChapterBook(ctx, store)
        val doc = BookParser.inspect(book.file, book.title)
        val ch0Text = BookParser.readChapter(book.file, doc.chapters[0])
        store.writableDatabase.execSQL("UPDATE tb_books SET reading_percentage = 0.35, last_read_position = '0' WHERE id = ?", arrayOf(book.id))

        val snapshot = ReadingContextSnapshot(
            bookTitle = book.title,
            bookAuthor = book.author,
            chapterTitle = doc.chapters[0].title,
            precedingContext = ch0Text,
            progressPercent = 35,
            readingProgress = 0.35,
            chapterIndex = 0,
            readOffset = ch0Text.length,
        )

        val turn1Sse = """
            data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"search_book","arguments":"{\"query\":\"ALICE_INTRO\"}"}}]},"finish_reason":null}]}

            data: {"choices":[{"delta":{"tool_calls":[{"index":1,"id":"call_2","type":"function","function":{"name":"propose_memory_update","arguments":"{\"scope\":\"book\",\"section\":\"characters\",\"title\":\"Alice\",\"summary\":\"Observatory arrival\",\"markdown\":\"- Alice: arrived at the coastal observatory.\"}"}}]},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":140,"completion_tokens":45}}

            data: [DONE]

        """.trimIndent() + "\n"

        val turn2Sse = """
            data: {"choices":[{"delta":{"content":"Alice first appears in Chapter 1 at the coastal observatory."},"finish_reason":"stop"}],"usage":{"prompt_tokens":260,"completion_tokens":32}}

            data: [DONE]

        """.trimIndent() + "\n"

        ServerSocket(0).use { server ->
            val port = server.localPort
            val serverThread = thread(start = true) {
                listOf(turn1Sse, turn2Sse).forEach { sseBody ->
                    server.accept().use { socket ->
                        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                        var len = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                len = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        if (len > 0) {
                            val buf = CharArray(len)
                            var r = 0
                            while (r < len) {
                                val n = reader.read(buf, r, len - r)
                                if (n < 0) break
                                r += n
                            }
                        }
                        val bytes = sseBody.toByteArray(Charsets.UTF_8)
                        val header = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().apply {
                            write(header.toByteArray(Charsets.UTF_8))
                            write(bytes)
                            flush()
                        }
                    }
                }
            }

            val aiStore = NativeAiStore(ctx)
            val provider = RegisteredAiProvider(
                id = "local-loopback",
                name = "Loopback",
                config = AiProviderConfig(AiProviderType.OPENAI_COMPATIBLE, "http://127.0.0.1:$port/v1", "test-key", "gpt-4o-mini"),
                apiKeys = listOf("test-key"),
            )
            aiStore.saveRegistry(AiProviderRegistry(listOf(provider), provider.id, null))

            val gateway = NativeAiGateway(ctx, store)
            val events = mutableListOf<AiResponseEvent>()
            val streamed = StringBuilder()
            val result = runBlocking {
                gateway.executeAgentTurn(
                    request = AiRequest(
                        id = UUID.randomUUID().toString(),
                        workload = "reading.agent",
                        snapshot = snapshot,
                        prompt = "Where did Alice appear and save her to memory?",
                        preferChinese = false,
                        userAuthorized = true,
                        bookId = book.id,
                    ),
                    onEvent = { events += it },
                    onDelta = { streamed.append(it) },
                )
            }
            serverThread.join(4000)

            assertEquals(2, result.steps)
            assertEquals(2, result.toolTraces.size)
            assertEquals(1, result.proposals.size)
            assertTrue(result.citations.isNotEmpty())
            assertEquals(AiTokenUsage(400, 77, false), result.usage)
            assertTrue(streamed.toString().contains("coastal observatory"))
            assertTrue(events.any { it is AiResponseEvent.ProposalReady })

            // Confirming the proposal writes to SQLite v22 and persists cleanly in AiSessionRepository
            val proposal = result.proposals.single() as AgentActionProposal.MemoryUpdate
            val actionId = NativeLocalMemoryStore(ctx, store).applyProposal(book.id, proposal, snapshot)
            assertNotNull(actionId)
            val savedDocs = NativeLocalMemoryStore(ctx, store).loadBookMemory(book.id, snapshot, includeLegacyAndNotes = false)
            assertEquals(1, savedDocs.size)
            assertTrue(savedDocs[0].markdown.contains("coastal observatory"))
        }
    }

    @Test
    fun legacyWikiAndSessionToolTracesPersistInSqliteV22() = sandbox { root ->
        val ctx = LocalContext(root, "compat")
        val store = BookStore(ctx)
        val book = importMultiChapterBook(ctx, store)
        val snapshot = ReadingContextSnapshot(
            bookTitle = book.title,
            bookAuthor = book.author,
            chapterTitle = "Chapter 1 Beginning",
            progressPercent = 40,
            readingProgress = 0.40,
            chapterIndex = 0,
            readOffset = 100,
        )
        // Seed a legacy Wiki entry directly into v22 table
        val now = System.currentTimeMillis()
        store.writableDatabase.insertOrThrow("tb_book_wiki_entries", null, ContentValues().apply {
            put("id", "wiki-legacy-1")
            put("book_id", book.id)
            put("kind", "wiki.character")
            put("title", "Legacy Character")
            put("summary", "Imported from older Wiki")
            put("content_markdown", "Appeared in early chapter.")
            put("visible_from_progress", 0.20)
            put("epistemic_status", "textFact")
            put("version", 1)
            put("status", "active")
            put("user_corrected", 0)
            put("created_at", now)
            put("updated_at", now)
        })
        store.writableDatabase.insertOrThrow("tb_book_wiki_entry_sources", null, ContentValues().apply {
            put("id", "native:0123456789abcdef:source:0:45")
            put("entry_id", "wiki-legacy-1")
            put("book_id", book.id)
            put("chapter_href", "chapter/0")
            put("chapter_title", "Chapter 1 Beginning")
            put("text_snapshot", "ALICE_INTRO: Alice arrived")
            put("source_progress", 0.20)
            put("created_at", now)
        })
        store.writableDatabase.execSQL("UPDATE tb_books SET reading_percentage = 0.40 WHERE id = ?", arrayOf(book.id))

        val loaded = NativeLocalMemoryStore(ctx, store).loadBookMemory(book.id, snapshot, includeLegacyAndNotes = true)
        assertTrue(loaded.any { it.title == "Legacy Character" && it.origin == MemoryOrigin.LEGACY_MATERIAL && it.section == BookMemorySection.CHARACTERS })

        // Verify session round-trip with tool traces & applied proposal
        val repo = AiSessionRepository(store)
        val session = repo.create(book.id, "Agent session", snapshot)
        val msg = AiChatMessage(
            id = "m1",
            role = AiRole.ASSISTANT,
            content = "Done",
            visibleFromProgress = 40,
            chapterIndex = 0,
            readOffset = 100,
            sourceProgress = 0.40,
            toolTraces = listOf(AgentToolTrace("c1", "read_memory", "Reading memory", "1 item", false, true)),
            proposals = listOf(
                AgentActionProposal.MemoryUpdate(
                    id = "p1",
                    scope = MemoryTargetScope.BOOK,
                    section = BookMemorySection.CHARACTERS,
                    title = "Alice",
                    summary = "Hero",
                    markdown = "- Alice",
                    status = AgentProposalStatus.APPLIED,
                    appliedActionId = "act-1",
                ),
            ),
        )
        repo.save(book.id, session.id, listOf(msg), "reading.general", snapshot, "OPENAI_COMPATIBLE", "gpt-4o-mini")
        val restored = repo.loadMessages(book.id, session.id)
        assertEquals(1, restored.size)
        assertEquals(1, restored[0].toolTraces.size)
        assertEquals(1, restored[0].proposals.size)
        assertEquals(AgentProposalStatus.APPLIED, restored[0].proposals[0].status)
    }
}
