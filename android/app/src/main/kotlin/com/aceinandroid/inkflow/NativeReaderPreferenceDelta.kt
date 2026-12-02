package com.aceinandroid.inkflow

/** Global data scope; it never grants observation, prompt or mutation authority. */
internal object NativeReaderPreferenceDelta {
    const val TYPE = "inkflow.reader-preferences.v1"
    const val DIRECTORY = "inkflow/data/reader-preferences/v1"
    val TABLES = setOf("tb_reader_profile_items", "tb_reading_sync_tombstones")
}
