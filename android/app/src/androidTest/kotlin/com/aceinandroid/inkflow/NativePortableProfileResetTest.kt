package com.aceinandroid.inkflow

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativePortableProfileResetTest {
    @Test fun localResetSurvivesOldBackupAndRepeatedImportWithoutChangingSource() = sandbox { root ->
        val local = fixture(root, "local")
        val remote = fixture(root, "remote")
        edit(local) { marker(it, "explanationDepth", "left", 200) }
        edit(remote) { decision(it, "explanationDepth", 100) }
        val bytes = local.readBytes()
        repeat(2) {
            NativePortableProfileImport.prepare(remote, local)
            assertNull(row(remote, "explanationDepth"))
            assertEquals(listOf(NativePortableProfileResets.Marker("explanationDepth", "left", 200)), markers(remote))
        }
        assertArrayEquals(bytes, local.readBytes())
    }

    @Test fun remoteResetSuppressesNewerThanBackupButOlderOrEqualLocalDecision() = sandbox { root ->
        for (at in listOf(100L, 200L)) {
            val local = fixture(root, "local$at")
            val remote = fixture(root, "remote$at")
            edit(local) { decision(it, "teachingStyle", at) }
            edit(remote) { marker(it, "teachingStyle", "right", 200) }
            NativePortableProfileImport.prepare(remote, local)
            assertNull(row(remote, "teachingStyle"))
        }
    }

    @Test fun legacyFutureClockCannotClearStickyResetBarrier() = sandbox { root ->
        val local = fixture(root, "local")
        val remote = fixture(root, "remote")
        edit(local) { marker(it, "explanationOrder", "left", 200) }
        edit(remote) { decision(it, "explanationOrder", Long.MAX_VALUE) }
        NativePortableProfileImport.prepare(remote, local)
        assertNull(row(remote, "explanationOrder"))
        assertEquals(200L, markers(remote).single().at)
    }

    @Test fun allDeviceBarriersMergeMonotonicallyAndDoNotTouchOtherKeysOrEntities() = sandbox { root ->
        val local = fixture(root, "local")
        val remote = fixture(root, "remote")
        edit(local) {
            marker(it, "outputStructure", "left", 300)
            marker(it, "outputStructure", "right", 100)
            marker(it, "future.preference", "future", 400)
        }
        edit(remote) {
            marker(it, "outputStructure", "right", 200)
            marker(it, "outputStructure", "third", 250)
            marker(it, "artifact-id", "right", 999, entity = "artifact", book = 41)
            decision(it, "outputStructure", 299)
            decision(it, "unrelated", 10)
        }
        NativePortableProfileImport.prepare(remote, local)
        assertNull(row(remote, "outputStructure"))
        assertEquals(10L, row(remote, "unrelated"))
        val actual = markers(remote).associate { (it.key to it.device) to it.at }
        assertEquals(mapOf(("outputStructure" to "left") to 300L, ("outputStructure" to "right") to 200L,
            ("outputStructure" to "third") to 250L, ("future.preference" to "future") to 400L), actual)
        edit(remote) { db -> db.rawQuery("SELECT book_id FROM tb_reading_sync_tombstones WHERE entity_type='artifact'", null).use {
            assertTrue(it.moveToFirst()); assertEquals(41L, it.getLong(0)); assertFalse(it.moveToNext())
        } }
    }

    @Test fun exportRemovesStaleValueCandidateWitnessAndWholeProfileActionBytes() = sandbox { root ->
        val source = fixture(root, "source")
        edit(source) {
            decision(it, "explanationDepth", 100, value = "PRIVATE_RESET_VALUE")
            marker(it, "explanationDepth", "device", 200)
            it.execSQL("INSERT INTO tb_agent_actions (id, action_type, target_id, before_snapshot, after_hash, status, session_id, created_at, expires_at) VALUES ('action', 'profile', 'explanationDepth', 'PRIVATE_ACTION', 'h', 'applied', 'PRIVATE_SESSION', 1, 2)")
        }
        val before = source.readBytes()
        NativePortableDatabaseSnapshot.withSnapshot(source, root) { portable ->
            assertNull(row(portable, "explanationDepth"))
            assertEquals(200L, markers(portable).single().at)
            val bytes = portable.readBytes().toString(Charsets.ISO_8859_1)
            listOf("PRIVATE_RESET_VALUE", "PRIVATE_WITNESS", "PRIVATE_ACTION", "PRIVATE_SESSION").forEach {
                assertFalse("Private data survived portable reset projection", bytes.contains(it))
            }
        }
        assertArrayEquals(before, source.readBytes())
    }

    @Test fun missingInboundResetTableFailsBeforeAnyLocalMutationWithoutInventingSchema() = sandbox { root ->
        val local = fixture(root, "local")
        val remote = fixture(root, "remote", resets = false)
        edit(local) { marker(it, "teachingStyle", "device", 200) }
        val before = local.readBytes()
        assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(remote, local) }
        assertArrayEquals(before, local.readBytes())
        edit(remote) { assertFalse(NativePortableDatabaseSnapshot.validateProfileResetTable(it)) }
    }

    @Test fun malformedLocalOrInboundMarkersFailClosedEvenWhenTheyWouldLose() = sandbox { root ->
        val changes = listOf(
            "book_id = 1", "deleted_at = 0", "deleted_at = -1", "deleted_at = 1.5",
            "entity_id = ''", "device_id = 'bad device'", "entity_id = char(10)",
        )
        for ((index, change) in changes.withIndex()) for (side in listOf("local", "remote")) {
            val local = fixture(root, "local$index$side")
            val remote = fixture(root, "remote$index$side")
            edit(if (side == "local") local else remote) {
                marker(it, "explanationDepth", "device", 100)
                it.execSQL("UPDATE tb_reading_sync_tombstones SET $change WHERE entity_type='readerProfileReset.v1'")
            }
            val before = local.readBytes()
            assertThrows("$side $change", IOException::class.java) { NativePortableProfileImport.prepare(remote, local) }
            assertArrayEquals(before, local.readBytes())
        }
    }

    @Test fun rejectedExpiryIsNeverExtendedAndResetCanRemoveExpiredRejection() = sandbox { root ->
        val local = fixture(root, "local")
        val remote = fixture(root, "remote")
        edit(local) {
            decision(it, "teachingStyle", 100, status = "rejected", until = 101)
            decision(it, "outputStructure", 100, status = "rejected", until = 101)
        }
        edit(remote) { marker(it, "teachingStyle", "right", 101) }
        NativePortableProfileImport.prepare(remote, local)
        assertNull(row(remote, "teachingStyle"))
        edit(remote) { db -> db.rawQuery("SELECT updated_at, rejected_until FROM tb_reader_profile_items WHERE profile_key='outputStructure'", null).use {
            assertTrue(it.moveToFirst()); assertEquals(100L, it.getLong(0)); assertEquals(101L, it.getLong(1))
        } }
    }

    @Test fun unknownResetVersionsStayOpaqueAndNeverDeleteKnownDecisions() = sandbox { root ->
        val local = fixture(root, "local")
        val remote = fixture(root, "remote")
        edit(remote) {
            decision(it, "explanationDepth", 10)
            marker(it, "explanationDepth", "future", 200, entity = "readerProfileReset.v2")
        }
        NativePortableProfileImport.prepare(remote, local)
        assertEquals(10L, row(remote, "explanationDepth"))
        assertTrue(markers(remote).isEmpty())
        edit(remote) { db -> db.rawQuery("SELECT deleted_at FROM tb_reading_sync_tombstones WHERE entity_type='readerProfileReset.v2'", null).use {
            assertTrue(it.moveToFirst()); assertEquals(200L, it.getLong(0))
        } }
    }

    @Test fun importedCaseInsensitiveCollationNeverExecutesUnknownMarkerOrDeletesAnotherKey() = sandbox { root ->
        val local = fixture(root, "local")
        val remote = fixture(root, "remote")
        edit(remote) { db ->
            db.execSQL("ALTER TABLE tb_reading_sync_tombstones RENAME TO previous_resets")
            db.execSQL("CREATE TABLE tb_reading_sync_tombstones (entity_type TEXT COLLATE NOCASE NOT NULL, entity_id TEXT COLLATE NOCASE NOT NULL, book_id INTEGER NOT NULL, device_id TEXT COLLATE NOCASE NOT NULL, deleted_at INTEGER NOT NULL, PRIMARY KEY(entity_type, entity_id, device_id))")
            db.execSQL("DROP TABLE previous_resets")
            db.execSQL("ALTER TABLE tb_reader_profile_items RENAME TO previous_profiles")
            db.execSQL("CREATE TABLE tb_reader_profile_items (profile_key TEXT COLLATE NOCASE PRIMARY KEY, value_json TEXT NOT NULL DEFAULT '{}', status TEXT NOT NULL DEFAULT 'candidate', confidence REAL NOT NULL DEFAULT 0, evidence_count INTEGER NOT NULL DEFAULT 0, evidence_sessions_json TEXT NOT NULL DEFAULT '[]', rejected_until INTEGER, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)")
            db.execSQL("DROP TABLE previous_profiles")
            decision(db, "explanationDepth", 10)
            decision(db, "OutputStructure", 10)
            marker(db, "explanationDepth", "future", 200, entity = "READERPROFILERESET.V1")
            marker(db, "outputStructure", "device", 200)
        }
        NativePortableProfileImport.prepare(remote, local)
        assertEquals(10L, row(remote, "explanationDepth"))
        assertEquals(10L, row(remote, "OutputStructure"))
        assertEquals(listOf(NativePortableProfileResets.Marker("outputStructure", "device", 200)), markers(remote))
    }

    @Test fun importedReplaceAndIgnoreConstraintsAbortRatherThanDiscardMergedOrOpaqueMarkers() = sandbox { root ->
        for (policy in listOf("REPLACE", "IGNORE")) for (opaque in listOf(false, true)) {
            val local = fixture(root, "local$policy$opaque")
            val remote = fixture(root, "remote$policy$opaque")
            edit(local) {
                marker(it, "depth", "device", 100)
                if (!opaque) marker(it, "order", "device", 200)
            }
            edit(remote) { db ->
                db.execSQL("DROP TABLE tb_reading_sync_tombstones")
                val constraint = if (opaque) "UNIQUE(entity_id, device_id)" else "UNIQUE(entity_type)"
                db.execSQL("CREATE TABLE tb_reading_sync_tombstones (entity_type TEXT NOT NULL, entity_id TEXT NOT NULL, book_id INTEGER NOT NULL, device_id TEXT NOT NULL, deleted_at INTEGER NOT NULL, PRIMARY KEY(entity_type, entity_id, device_id), $constraint ON CONFLICT $policy)")
                if (opaque) marker(db, "depth", "device", 300, entity = "readerProfileReset.v2")
            }
            val beforeLocal = local.readBytes()
            val beforeStage = resetRows(remote)
            assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(remote, local) }
            assertArrayEquals(beforeLocal, local.readBytes())
            assertEquals(beforeStage, resetRows(remote))
        }
    }

    @Test fun importedNonbinaryUniquenessCannotCollapseCaseDistinctKeysOrDevices() = sandbox { root ->
        for (field in listOf("entity_id", "device_id")) {
            val local = fixture(root, "local$field")
            val remote = fixture(root, "remote$field")
            edit(local) { marker(it, if (field == "entity_id") "Key" else "key", if (field == "device_id") "Device" else "device", 100) }
            edit(remote) { db ->
                db.execSQL("DROP TABLE tb_reading_sync_tombstones")
                val keyCollation = if (field == "entity_id") "COLLATE NOCASE" else ""
                val deviceCollation = if (field == "device_id") "COLLATE NOCASE" else ""
                db.execSQL("CREATE TABLE tb_reading_sync_tombstones (entity_type TEXT NOT NULL, entity_id TEXT $keyCollation NOT NULL, book_id INTEGER NOT NULL, device_id TEXT $deviceCollation NOT NULL, deleted_at INTEGER NOT NULL, PRIMARY KEY(entity_type, entity_id, device_id))")
                marker(db, "key", "device", 200)
            }
            val beforeLocal = local.readBytes()
            val beforeStage = resetRows(remote)
            assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(remote, local) }
            assertArrayEquals(beforeLocal, local.readBytes())
            assertEquals(beforeStage, resetRows(remote))
        }
    }

    @Test fun databaseMarkerLimitAcceptsExactBoundAndExcludesUnknownVersions() = sandbox { root ->
        val local = fixture(root, "local")
        val remote = fixture(root, "remote")
        edit(remote) { db -> db.beginTransaction(); try {
            repeat(10_000) { marker(db, "key$it", "device", 100) }
            repeat(11) { marker(db, "future$it", "device", 100, entity = "readerProfileReset.v2") }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() } }
        NativePortableProfileImport.prepare(remote, local)
        assertEquals(10_000, markers(remote).size)
        assertEquals(10_011, resetRows(remote).size)
    }

    @Test fun databaseAndMergedUnionOverflowFailBeforeStageMutation() = sandbox { root ->
        for (union in listOf(false, true)) {
            val local = fixture(root, "local$union")
            val remote = fixture(root, "remote$union")
            edit(remote) { db -> db.beginTransaction(); try {
                repeat(if (union) 5_001 else 10_001) { marker(db, "remote$it", "device", 100) }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() } }
            if (union) edit(local) { db -> db.beginTransaction(); try {
                repeat(5_000) { marker(db, "local$it", "device", 100) }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() } }
            val beforeLocal = local.readBytes()
            val beforeStage = remote.readBytes()
            assertThrows(IOException::class.java) { NativePortableProfileImport.prepare(remote, local) }
            assertArrayEquals(beforeLocal, local.readBytes())
            assertArrayEquals(beforeStage, remote.readBytes())
        }
    }

    @Test fun overlappingDatabasesDeduplicateBeforeMergedLimit() = sandbox { root ->
        val local = fixture(root, "local")
        val remote = fixture(root, "remote")
        for ((file, at) in listOf(local to 100L, remote to 200L)) edit(file) { db -> db.beginTransaction(); try {
            repeat(6_000) { marker(db, "shared$it", "device", at) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() } }
        NativePortableProfileImport.prepare(remote, local)
        val actual = markers(remote)
        assertEquals(6_000, actual.size)
        assertTrue(actual.all { it.at == 200L })
    }

    @Test fun resetMarkersContainOnlyGlobalKeyDeviceAndClockAndRespectCardinalityBound() {
        val left = listOf(NativePortableProfileResets.Marker("depth", "device", 10))
        assertEquals(listOf(NativePortableProfileResets.Marker("depth", "device", 11)),
            NativePortableProfileResets.merge(left, listOf(NativePortableProfileResets.Marker("depth", "device", 11))))
        assertThrows(IOException::class.java) { NativePortableProfileResets.merge(
            (0..10_000).map { NativePortableProfileResets.Marker("key$it", "device", 1) }, emptyList()) }
    }

    private fun fixture(root: File, name: String, resets: Boolean = true): File {
        val file = File(root, "$name.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val tables = setOf("tb_books", "tb_notes", "tb_reading_time", "tb_reader_profile_items", "tb_agent_actions") +
                if (resets) setOf("tb_reading_sync_tombstones") else emptySet()
            val schema = InstrumentationRegistry.getInstrumentation().targetContext.assets.open("schema_v22.json")
                .bufferedReader().use { JSONArray(it.readText()) }
            repeat(schema.length()) { i -> schema.getString(i).let { sql ->
                if (tables.any { sql.startsWith("CREATE TABLE $it (") }) db.execSQL(sql)
            } }
            db.version = 22
        }
        return file
    }

    private fun decision(db: SQLiteDatabase, key: String, at: Long, status: String = "confirmed",
                         until: Long? = null, value: String = "opaque") {
        db.insertOrThrow("tb_reader_profile_items", null, ContentValues().apply {
            put("profile_key", key); put("value_json", value); put("status", status)
            put("confidence", 1.0); put("evidence_count", 1); put("evidence_sessions_json", "[\"PRIVATE_WITNESS\"]")
            put("created_at", 1L); put("updated_at", at)
            until?.let { put("rejected_until", it) }
        })
    }

    private fun marker(db: SQLiteDatabase, key: String, device: String, at: Long,
                       entity: String = NativePortableProfileResets.ENTITY, book: Long = 0) {
        db.insertOrThrow("tb_reading_sync_tombstones", null, ContentValues().apply {
            put("entity_type", entity); put("entity_id", key); put("device_id", device)
            put("book_id", book); put("deleted_at", at)
        })
    }

    private fun resetRows(file: File): List<String> = edit(file) { db ->
        db.rawQuery("SELECT entity_type, entity_id, device_id, book_id, deleted_at FROM tb_reading_sync_tombstones ORDER BY entity_type COLLATE BINARY, entity_id COLLATE BINARY, device_id COLLATE BINARY", null).use { rows ->
            buildList { while (rows.moveToNext()) add((0..4).joinToString("|") { rows.getString(it) }) }
        }
    }
    private fun markers(file: File) = edit(file) { NativePortableProfileResets.read(it) }
    private fun row(file: File, key: String): Long? = edit(file) { db ->
        db.rawQuery("SELECT updated_at FROM tb_reader_profile_items WHERE profile_key=?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }
    }
    private fun <T> edit(file: File, use: (SQLiteDatabase) -> T): T =
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(use)
    private fun sandbox(test: (File) -> Unit) {
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "portable-reset-${UUID.randomUUID()}").apply { mkdirs() }
        try { test(root) } finally { root.deleteRecursively() }
    }
}
