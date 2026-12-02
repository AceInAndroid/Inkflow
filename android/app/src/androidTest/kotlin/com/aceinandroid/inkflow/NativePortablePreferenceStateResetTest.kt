package com.aceinandroid.inkflow

import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceRegisterCodec
import com.aceinandroid.inkflow.ai.NativeReaderPreferenceState
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister
import com.aceinandroid.inkflow.core.ai.ReaderProfileRules
import com.aceinandroid.inkflow.core.ai.ReaderProfileStatus
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativePortablePreferenceStateResetTest {
    private val key = "explanationDepth"
    private val marker = NativePortableProfileResets.Marker(key, "OldDevice-原样", 500)
    private fun decision(observed: List<ReaderPreferenceRegister.Record> = emptyList(),
        ack: ReaderPreferenceRegister.Revision? = null, counter: Long = 0) =
        ReaderPreferenceRegister.decide(key, ReaderPreferenceRegister.Decision(
            ReaderProfileStatus.CONFIRMED, mapOf("depth" to "brief"), 1, 2), "native-device",
            observed, ack, counter)

    @Test fun markerMappingIsStableExactAndHasNoValueOrEvidence() {
        val first = NativePortableProfileResets.register(marker)
        val second = NativePortableProfileResets.register(marker)
        assertEquals(500L, first.revision!!.counter)
        assertEquals("legacy." + java.security.MessageDigest.getInstance("SHA-256")
            .digest(marker.device.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) },
            first.revision!!.deviceId)
        assertEquals(ReaderPreferenceRegister.encode(first), ReaderPreferenceRegister.encode(second))
        assertNotEquals(first.revision, NativePortableProfileResets.register(marker.copy(device = "oldDevice-原样")).revision)
        assertNull(first.effective)
        assertNull(first.acknowledgedReset)
        assertEquals(ReaderPreferenceRegister.Operation.RESET, first.operation)
    }

    @Test fun highCounterWithoutAcknowledgementCannotRestoreAResetPreference() = withDatabase { db ->
        put(db, NativeReaderPreferenceState.create(key, decision(counter = 999), 5000))
        db.transaction { NativePortableProfileResets.install(db, listOf(marker)) }
        val result = read(db)
        assertEquals(NativePortableProfileResets.register(marker).revision, result.register!!.revision)
        assertEquals(5000L, result.observedCounter)
        assertNull(result.register!!.effective)
        assertEquals(listOf(marker), NativePortableProfileResets.read(db))
    }

    @Test fun acknowledgedExplicitDecisionSurvivesRepeatedLegacyFenceApplication() = withDatabase { db ->
        val barrier = NativePortableProfileResets.register(marker)
        val choice = decision(listOf(barrier), barrier.revision)
        put(db, NativeReaderPreferenceState.create(key, choice, 999))
        db.transaction { NativePortableProfileResets.install(db, listOf(marker)) }
        repeat(2) { db.transaction { NativePortableProfileResets.apply(db) } }
        val result = read(db)
        assertEquals(choice.revision, result.register!!.revision)
        assertEquals(2L, result.register!!.effective!!.decidedAt)
        assertEquals(999L, result.observedCounter)
        assertEquals(listOf(marker), NativePortableProfileResets.read(db))
    }

    @Test fun aNewerUnacknowledgedFenceWinsWithoutRenewingDecisionTimes() = withDatabase { db ->
        val first = NativePortableProfileResets.register(marker)
        put(db, NativeReaderPreferenceState.create(key, decision(listOf(first), first.revision), 1000))
        val newer = marker.copy(device = "remote", at = 700)
        db.transaction { NativePortableProfileResets.install(db, listOf(marker, newer)) }
        val result = read(db)
        assertEquals(NativePortableProfileResets.register(newer).revision, result.register!!.revision)
        assertEquals(1000L, result.observedCounter)
        assertNull(result.register!!.effective)
    }

    @Test fun resetWithLocalCandidateBecomesEvidenceFreeAndRetainsMaximumFence() = withDatabase { db ->
        val candidate = ReaderProfileRules.recordEvidence(null, key, mapOf("depth" to "detailed"), "real-session", 5)
        put(db, NativeReaderPreferenceState.create(key, ReaderPreferenceRegister.reset(key, "native-device"), 1, candidate))
        db.transaction { NativePortableProfileResets.install(db, listOf(marker)) }
        val result = read(db)
        assertEquals(500L, result.observedCounter)
        assertNull(result.candidate)
        assertFalse(NativeReaderPreferenceState.encode(result).contains("real-session"))
    }

    @Test fun futureLegacyDecisionIsStillDeletedAndAbsenceDoesNotCreateState() = withDatabase { db ->
        db.execSQL("""INSERT INTO tb_reader_profile_items (profile_key,value_json,status,confidence,
            evidence_count,evidence_sessions_json,created_at,updated_at)
            VALUES (?, '{}', 'confirmed', 1, 0, '[]', 0, ?)""", arrayOf(key, Long.MAX_VALUE))
        db.transaction { NativePortableProfileResets.install(db, listOf(marker)) }
        assertEquals(0L, android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM tb_reader_profile_items", null))
        db.transaction { NativePortableProfileResets.apply(db) }
        assertEquals(0L, android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM tb_reader_profile_items", null))
    }

    @Test fun malformedProjectionAndUnknownPrivacyStateFailBeforeFenceCanDiscardThem() = withDatabase { db ->
        val state = NativeReaderPreferenceState.create(key, decision(), 1)
        put(db, state)
        db.execSQL("UPDATE tb_reader_profile_items SET confidence = 0")
        assertThrows(IllegalArgumentException::class.java) {
            db.transaction { NativePortableProfileResets.install(db, listOf(marker)) }
        }
        assertTrue(NativePortableProfileResets.read(db).isEmpty())
        db.execSQL("DELETE FROM tb_reader_profile_items")
        val raw = NativeReaderPreferenceRegisterCodec.parseObject(NativeReaderPreferenceState.encode(state)) + ("schemaVersion" to 2L)
        val values = NativeReaderPreferenceState.values(state).apply {
            put("value_json", NativeReaderPreferenceRegisterCodec.encodeObject(raw))
        }
        db.insertOrThrow("tb_reader_profile_items", null, values)
        assertThrows(IllegalArgumentException::class.java) {
            db.transaction { NativePortableProfileResets.install(db, listOf(marker)) }
        }
        assertTrue(NativePortableProfileResets.read(db).isEmpty())
        assertEquals(1L, android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM tb_reader_profile_items", null))
    }

    private fun put(db: SQLiteDatabase, state: NativeReaderPreferenceState.State) {
        db.insertOrThrow("tb_reader_profile_items", null, NativeReaderPreferenceState.values(state))
    }
    private fun read(db: SQLiteDatabase): NativeReaderPreferenceState.State =
        db.rawQuery("SELECT * FROM tb_reader_profile_items", null).use { rows ->
            assertTrue(rows.moveToFirst())
            val state = requireNotNull(NativeReaderPreferenceState.parse(key,
                rows.getString(rows.getColumnIndexOrThrow("value_json"))))
            NativeReaderPreferenceState.validateProjection(rows, state)
            assertFalse(rows.moveToNext())
            state
        }
    private fun withDatabase(test: (SQLiteDatabase) -> Unit) {
        SQLiteDatabase.create(null).use { db ->
            val schema = JSONArray(InstrumentationRegistry.getInstrumentation().targetContext.assets
                .open("schema_v22.json").bufferedReader().use { it.readText() })
            for (i in 0 until schema.length()) {
                val sql = schema.getString(i)
                if (sql.startsWith("CREATE TABLE tb_reader_profile_items ") ||
                    sql.startsWith("CREATE TABLE tb_reading_sync_tombstones ")) db.execSQL(sql)
            }
            test(db)
        }
    }
}
