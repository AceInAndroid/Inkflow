package com.aceinandroid.inkflow

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class NativeLibraryMutationGateM6ConcurrencyTest {
    private val testPrefs = ConcurrentHashMap.newKeySet<String>()

    @Test fun reentrantCaptureKeepsWriterOutUntilReplacement() {
        val captured = CountDownLatch(1)
        val attempting = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val replaced = AtomicBoolean(false)
        val writer = Worker {
            await(captured)
            attempting.countDown()
            NativeLibraryMutationGate.withLock {
                entered.countDown()
                assertTrue("Writer entered before replacement", replaced.get())
            }
        }
        try {
            NativeLibraryMutationGate.withLock {
                assertEquals("local capture", NativeLibraryMutationGate.withLock { "local capture" })
                captured.countDown()
                await(attempting)
                assertBlocked(writer)
                assertEquals(1L, entered.count)
                replaced.set(true)
            }
            writer.finish()
            assertEquals(0L, entered.count)
        } finally {
            captured.countDown()
            writer.finish()
        }
    }

    @Test fun failureReleasesGateForAnotherThread() {
        val failure = IOException("capture failed")
        assertEquals(failure, assertThrows(IOException::class.java) {
            NativeLibraryMutationGate.withLock {
                NativeLibraryMutationGate.withLock { throw failure }
            }
        })
        val entered = CountDownLatch(1)
        val writer = Worker { NativeLibraryMutationGate.withLock { entered.countDown() } }
        try {
            await(entered)
        } finally {
            writer.finish()
        }
    }

    @Test fun exportRestoreAndRecoveryUseTheSameGateAcrossManagerInstances() = withSandbox { root ->
        val context = SandboxContext(root, "library")
        val store = BookStore(context)
        try {
            addBook(context, store, "Original")
            val archive = File(root, "library.zip")
            NativeBackupManager(context).export(Uri.fromFile(archive), store)
            val operations = listOf<() -> Unit>(
                { NativeBackupManager(context).export(Uri.fromFile(File(root, "second.zip")), store) },
                { NativeBackupManager(context).restore(Uri.fromFile(archive), store) },
                { NativeBackupManager(context).recoverInterrupted() },
            )
            operations.forEach { operation ->
                val attempting = CountDownLatch(1)
                lateinit var worker: Worker
                try {
                    NativeLibraryMutationGate.withLock {
                        worker = Worker {
                            attempting.countDown()
                            operation()
                        }
                        await(attempting)
                        assertBlocked(worker)
                    }
                } finally {
                    worker.finish()
                }
            }
            assertEquals("Original", store.all().single().title)
        } finally {
            store.close()
        }
    }

    @Test fun restoreBlocksPreferenceWriterAfterLocalCaptureUntilDatabaseReplacement() = withSandbox { root ->
        val source = SandboxContext(root, "source")
        val sourceStore = BookStore(source)
        val destination = SandboxContext(root, "destination")
        val destinationStore = BookStore(destination)
        val captured = CountDownLatch(1)
        val replace = CountDownLatch(1)
        val attempting = CountDownLatch(1)
        val entered = CountDownLatch(1)
        var restore: Worker? = null
        var writer: Worker? = null
        try {
            addBook(source, sourceStore, "Incoming")
            addBook(destination, destinationStore, "Local")
            assertTrue(source.getSharedPreferences("native_reader_appearance", Context.MODE_PRIVATE)
                .edit().putInt("font_size", 18).commit())
            val archive = File(root, "incoming.zip")
            NativeBackupManager(source).export(Uri.fromFile(archive), sourceStore)
            // Restore calls settings capture after prepare() has captured local profile state,
            // and before writing the marker or moving any live target, including the database.
            destination.onSettingsCapture = {
                captured.countDown()
                await(replace)
            }
            restore = Worker { NativeBackupManager(destination).restore(Uri.fromFile(archive), destinationStore) }
            await(captured)
            assertEquals("Local", databaseTitle(destination))
            writer = Worker {
                attempting.countDown()
                NativeLibraryMutationGate.withLock {
                    entered.countDown()
                    assertEquals("Incoming", databaseTitle(destination))
                    assertTrue(destination.getSharedPreferences("native_reader_appearance", Context.MODE_PRIVATE)
                        .edit().putInt("font_size", 27).commit())
                }
            }
            await(attempting)
            assertBlocked(writer)
            assertEquals(1L, entered.count)
            replace.countDown()
            restore.finish()
            writer.finish()
            assertEquals("Incoming", destinationStore.all().single().title)
            assertEquals(27, destination.getSharedPreferences("native_reader_appearance", Context.MODE_PRIVATE)
                .getInt("font_size", 0))
        } finally {
            replace.countDown()
            try {
                restore?.finish()
            } finally {
                try {
                    writer?.finish()
                } finally {
                    sourceStore.close()
                    destinationStore.close()
                }
            }
        }
    }

    private fun await(latch: CountDownLatch) {
        assertTrue("Timed out waiting for test checkpoint", latch.await(10, TimeUnit.SECONDS))
    }

    private fun assertBlocked(worker: Worker) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        // A latch alone only proves the worker was scheduled. Observe actual monitor contention
        // so the exclusion assertion does not rely on a sleep or a short negative timeout.
        while (worker.thread.state != Thread.State.BLOCKED && worker.thread.isAlive &&
            System.nanoTime() < deadline) Thread.yield()
        assertEquals("Worker must contend on the shared monitor", Thread.State.BLOCKED, worker.thread.state)
    }

    private class Worker(action: () -> Unit) {
        private val task = FutureTask<Unit> { action() }
        val thread = Thread(task, "m6-library-gate-test").apply { isDaemon = true; start() }
        fun finish() { task.get(10, TimeUnit.SECONDS) }
    }

    private fun addBook(context: Context, store: BookStore, title: String) {
        File(context.filesDir, "file/book.txt").apply { parentFile!!.mkdirs(); writeText(title) }
        store.writableDatabase.insertOrThrow("tb_books", null, ContentValues().apply {
            put("title", title)
            put("file_path", "file/book.txt")
            put("is_deleted", 0)
        })
    }

    private fun databaseTitle(context: Context): String = SQLiteDatabase.openDatabase(
        context.getDatabasePath("app_database.db").path, null, SQLiteDatabase.OPEN_READONLY,
    ).use { db ->
        db.rawQuery("SELECT title FROM tb_books WHERE is_deleted = 0", null).use { rows ->
            assertTrue(rows.moveToFirst())
            rows.getString(0)
        }
    }

    private fun withSandbox(test: (File) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.cacheDir, "m6-library-gate-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            test(root)
        } finally {
            root.deleteRecursively()
            testPrefs.forEach(context::deleteSharedPreferences)
        }
    }

    private inner class SandboxContext(root: File, name: String) :
        ContextWrapper(InstrumentationRegistry.getInstrumentation().targetContext) {
        private val directory = File(root, name).apply { mkdirs() }
        private val prefsPrefix = "${root.name}-$name-"
        @Volatile var onSettingsCapture: (() -> Unit)? = null

        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(directory, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(directory, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String): File = File(directory, "databases/$name").apply {
            parentFile!!.mkdirs()
        }
        override fun openOrCreateDatabase(name: String, mode: Int,
            factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(name: String, mode: Int,
            factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
            SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory,
                SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val key = prefsPrefix + name
            testPrefs += key
            val preferences = baseContext.getSharedPreferences(key, mode)
            if (name == "native_reader_appearance") {
                val capture = onSettingsCapture
                onSettingsCapture = null
                capture?.invoke()
            }
            return preferences
        }
    }
}
