package com.aceinandroid.inkflow.ai

import android.content.ContentValues
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.aceinandroid.inkflow.core.ai.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeReaderPreferenceStateTest {
    private val key = "explanationDepth"
    private fun decision(status: ReaderProfileStatus = ReaderProfileStatus.CONFIRMED) =
        ReaderPreferenceRegister.decide(key, ReaderPreferenceRegister.Decision(status,
            mapOf("depth" to "brief"), 1, 2, if (status == ReaderProfileStatus.REJECTED) 10 else null), "device")
    private fun candidate(now: Long = 3) = ReaderProfileRules.recordEvidence(null, key,
        mapOf("depth" to "detailed"), "authentic-local-session", now)
    private fun state() = NativeReaderPreferenceState.create(key, decision(), 500)
    private fun raw(state: NativeReaderPreferenceState.State) = state.copyFields().toMutableMap()
    private fun parse(fields: Map<String, Any?>) = NativeReaderPreferenceState.parse(key,
        NativeReaderPreferenceRegisterCodec.encodeObject(fields))

    @Test fun completeDecisionAndProjectionRoundTripThroughRealV22SQLite() {
        withDatabase { db ->
            val original = state()
            db.beginTransaction()
            try {
                db.insertOrThrow("tb_reader_profile_items", null, NativeReaderPreferenceState.values(original))
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            db.rawQuery("SELECT * FROM tb_reader_profile_items", null).use { rows ->
                assertTrue(rows.moveToFirst())
                val decoded = requireNotNull(NativeReaderPreferenceState.parse(key,
                    rows.getString(rows.getColumnIndexOrThrow("value_json"))))
                NativeReaderPreferenceState.validateProjection(rows, decoded)
                assertEquals(500L, decoded.observedCounter)
                assertEquals(2L, decoded.register!!.effective!!.decidedAt)
                assertEquals(listOf(key), ReaderPreferenceContext.project(listOf(decoded.register!!)).adoptedKeys)
                assertFalse(rows.moveToNext())
            }
        }
    }

    @Test fun resetIsAnInertCandidateProjectionAndSurvivesPortableProjection() {
        val reset = ReaderPreferenceRegister.reset(key, "device")
        val state = NativeReaderPreferenceState.create(key, reset, 500)
        val row = NativeReaderPreferenceState.values(state)
        assertEquals("candidate", row.getAsString("status"))
        assertEquals(0.0, row.getAsDouble("confidence"), 0.0)
        assertEquals(0L, row.getAsLong("created_at").toLong())
        assertEquals(0L, row.getAsLong("updated_at").toLong())
        assertNull(row.get("rejected_until"))
        assertEquals("[]", row.getAsString("evidence_sessions_json"))
        val portable = requireNotNull(NativeReaderPreferenceState.portable(state))
        assertEquals(ReaderPreferenceRegister.Operation.RESET, portable.register!!.operation)
        assertEquals(500L, portable.observedCounter)
        assertNull(portable.candidate)
        assertTrue(ReaderPreferenceContext.project(listOf(portable.register!!)).instructions.isEmpty())
    }

    @Test fun candidateOnlyStateHasNoPortableRowOrConfirmedInstruction() {
        val local = NativeReaderPreferenceState.create(key, null, 0, candidate())
        assertNull(NativeReaderPreferenceState.portable(local))
        assertEquals("candidate", NativeReaderPreferenceState.values(local).getAsString("status"))
        assertNull(local.register)
    }

    @Test fun candidateAfterExpiredRejectionIsStrippedWithoutRenewingItsExpiry() {
        val original = NativeReaderPreferenceState.create(key, decision(ReaderProfileStatus.REJECTED), 999, candidate(10))
        assertEquals("candidate", NativeReaderPreferenceState.values(original).getAsString("status"))
        val portable = requireNotNull(NativeReaderPreferenceState.portable(original))
        val row = NativeReaderPreferenceState.values(portable)
        assertEquals("rejected", row.getAsString("status"))
        assertEquals(2L, row.getAsLong("updated_at").toLong())
        assertEquals(10L, row.getAsLong("rejected_until").toLong())
        assertEquals(999L, portable.observedCounter)
        assertFalse(NativeReaderPreferenceState.encode(portable).contains("authentic-local-session"))
        assertFalse(NativeReaderPreferenceState.encode(portable).contains("detailed"))
        assertEquals("[]", row.getAsString("evidence_sessions_json"))
    }

    @Test fun resetCanRetainNewLocalObservationsButPortableResetCannotLeakThem() {
        val state = NativeReaderPreferenceState.create(key, ReaderPreferenceRegister.reset(key, "device"), 9, candidate())
        assertEquals(1, NativeReaderPreferenceState.values(state).getAsInteger("evidence_count").toInt())
        assertNull(NativeReaderPreferenceState.portable(state)!!.candidate)
    }

    @Test fun candidateCannotOverrideConfirmedOrUnexpiredRejectedDecision() {
        assertThrows(IllegalArgumentException::class.java) {
            NativeReaderPreferenceState.create(key, decision(), 1, candidate())
        }
        assertThrows(IllegalArgumentException::class.java) {
            NativeReaderPreferenceState.create(key, decision(ReaderProfileStatus.REJECTED), 1, candidate(9))
        }
    }

    @Test fun localObservationMustActuallyBeCandidate() {
        val confirmed = ReaderProfileRules.decide(ReaderProfileRules.recordEvidence(null, key,
            mapOf("depth" to "brief"), "local", 1, explicit = true), ReaderProfileDecision.CONFIRM, 2)
        assertThrows(IllegalArgumentException::class.java) {
            NativeReaderPreferenceState.create(key, null, 0, confirmed)
        }
    }

    @Test fun legacyValuesAreNotImplicitlyUpgradedOrGivenWitnesses() {
        assertNull(NativeReaderPreferenceState.parse(key, "{\"depth\":\"brief\"}"))
        assertNull(NativeReaderPreferenceState.parse(key, "{\"kind\":\"some-other-record\"}"))
    }

    @Test fun keyMismatchFailsAtContainerRegisterAndCandidateBoundaries() {
        val state = state()
        assertThrows(IllegalArgumentException::class.java) {
            NativeReaderPreferenceState.parse("teachingStyle", NativeReaderPreferenceState.encode(state))
        }
        val wrong = ReaderPreferenceRegister.reset("teachingStyle", "device")
        assertThrows(IllegalArgumentException::class.java) { parse(raw(state) + ("register" to ReaderPreferenceRegister.encode(wrong))) }
        val wrongCandidate = ReaderProfileRules.recordEvidence(null, "teachingStyle", mapOf("style" to "direct"), "local", 1)
        assertThrows(IllegalArgumentException::class.java) { parse(raw(state) + ("candidate" to ReaderProfileCodec.encode(wrongCandidate))) }
    }

    @Test fun observedCounterCannotRegressOrUseNonIntegralEncoding() {
        val advanced = ReaderPreferenceRegister.reset(key, "device", observedCounter = 50)
        for (value in listOf(-1L, 1.5, "51", null)) {
            assertThrows(IllegalArgumentException::class.java) { parse(raw(state()) + ("observedCounter" to value)) }
        }
        assertThrows(IllegalArgumentException::class.java) { NativeReaderPreferenceState.create(key, advanced, 50) }
        assertThrows(IllegalArgumentException::class.java) { parse(raw(state()) + ("register" to null)) }
    }

    @Test fun unknownStateVersionAndExtraFieldsRoundTripOpaqueWithoutAuthority() {
        for (fields in listOf(raw(state()) + ("schemaVersion" to 2L), raw(state()) + ("future" to listOf("preserve")))) {
            val state = requireNotNull(parse(fields))
            assertFalse(state.isSupported)
            assertNull(state.register)
            assertNull(state.candidate)
            assertEquals(fields, parse(NativeReaderPreferenceRegisterCodec.parseObject(NativeReaderPreferenceState.encode(state)))!!.copyFields())
            assertThrows(IllegalArgumentException::class.java) { NativeReaderPreferenceState.values(state) }
            assertThrows(IllegalArgumentException::class.java) { NativeReaderPreferenceState.portable(state) }
        }
    }

    @Test fun unknownRegisterOperationRemainsOpaqueAndNonExecutable() {
        val fields = raw(state()) + ("register" to (ReaderPreferenceRegister.encode(decision()) + ("operation" to "future")))
        val state = requireNotNull(parse(fields))
        assertFalse(state.isSupported)
        assertEquals(fields, state.copyFields())
        assertThrows(IllegalArgumentException::class.java) { NativeReaderPreferenceState.portable(state) }
    }

    @Test fun historicalOpaqueValuesAreNotReinterpretedOrNormalized() {
        for (text in listOf("opaque", " local opaque value ", "{\"unknown\":1,\"unknown\":2}",
            "{\"nested\":{\"kind\":\"${NativeReaderPreferenceState.KIND}\"}}")) {
            assertNull(NativeReaderPreferenceState.parse(key, text))
        }
        val valid = NativeReaderPreferenceState.encode(state())
        for (claimed in listOf(valid.dropLast(1) + ",\"kind\":\"other\"}",
            valid.replace("\"kind\":", "\"k\\u0069nd\":"))) {
            if (claimed.contains("other")) assertThrows(IllegalArgumentException::class.java) {
                NativeReaderPreferenceState.parse(key, claimed)
            } else assertNotNull(NativeReaderPreferenceState.parse(key, claimed))
        }
    }

    @Test fun rawEnvelopeUsesTheSameStrictJsonBoundary() {
        val valid = NativeReaderPreferenceState.encode(state())
        for (bad in listOf(valid.dropLast(1) + ",\"observedCounter\":2}", valid + "{}",
            valid.replace("\"observedCounter\":500", "\"observedCounter\":9223372036854775808"))) {
            rejectJson { NativeReaderPreferenceState.parse(key, bad) }
        }
    }

    @Test fun stateAndProjectionAreDetachedFromReturnedMapsAndContentValues() {
        val state = state()
        val before = NativeReaderPreferenceState.encode(state)
        val copy = state.copyFields().toMutableMap()
        copy["register"] = null
        val values = NativeReaderPreferenceState.values(state)
        values.put("status", "candidate")
        assertEquals(before, NativeReaderPreferenceState.encode(state))
        assertEquals("confirmed", NativeReaderPreferenceState.values(state).getAsString("status"))
    }

    @Test fun everyDerivedProjectionColumnIsValidatedWithItsScalarType() {
        val state = state()
        val expected = NativeReaderPreferenceState.values(state)
        val mutations: Map<String, Any?> = mapOf("profile_key" to "teachingStyle", "status" to "candidate",
            "confidence" to 0.0, "evidence_count" to 1L, "evidence_sessions_json" to "[\"fabricated\"]",
            "created_at" to 0L, "updated_at" to 3L, "rejected_until" to 99L,
            "value_json" to NativeReaderPreferenceState.encode(NativeReaderPreferenceState.create(key,
                ReaderPreferenceRegister.reset(key, "device"), 500)))
        for ((name, bad) in mutations) {
            withRow(expected, mapOf(name to bad)) { row ->
                assertThrows("Unchecked field $name", IllegalArgumentException::class.java) {
                    NativeReaderPreferenceState.validateProjection(row, state)
                }
            }
        }
        for ((name, bad) in listOf("updated_at" to 2.0, "confidence" to "1.0", "evidence_count" to "0")) {
            withRow(expected, mapOf(name to bad)) { row ->
                assertThrows(IllegalArgumentException::class.java) { NativeReaderPreferenceState.validateProjection(row, state) }
            }
        }
        withRow(expected) { NativeReaderPreferenceState.validateProjection(it, state) }
    }

    @Test fun projectionWitnessJsonAlsoRejectsAndroidPermissiveSyntax() {
        val state = NativeReaderPreferenceState.create(key, null, 0, candidate())
        val row = NativeReaderPreferenceState.values(state)
        for (bad in listOf("['authentic-local-session']", "[\"authentic-local-session\"] true",
            "[\"authentic-local-session\"],\"extra\":true", "[],\"extra\":true")) {
            withRow(row, mapOf("evidence_sessions_json" to bad)) {
                rejectJson { NativeReaderPreferenceState.validateProjection(it, state) }
            }
        }
    }

    private fun rejectJson(block: () -> Unit) {
        val error = assertThrows(Exception::class.java) { block() }
        assertTrue(error is IllegalArgumentException || error is android.util.MalformedJsonException)
    }

    private fun withRow(values: ContentValues, changes: Map<String, Any?> = emptyMap(), test: (MatrixCursor) -> Unit) {
        val names = values.keySet().sorted()
        MatrixCursor(names.toTypedArray()).use { row ->
            row.addRow(names.map { if (changes.containsKey(it)) changes[it] else values.get(it) }.toTypedArray())
            assertTrue(row.moveToFirst())
            test(row)
        }
    }

    private fun withDatabase(test: (SQLiteDatabase) -> Unit) {
        SQLiteDatabase.create(null).use { db ->
            val statements = JSONArray(InstrumentationRegistry.getInstrumentation().targetContext.assets
                .open("schema_v22.json").bufferedReader().use { it.readText() })
            val schema = (0 until statements.length()).map(statements::getString)
                .single { it.startsWith("CREATE TABLE tb_reader_profile_items ") }
            db.execSQL(schema)
            test(db)
        }
    }
}
