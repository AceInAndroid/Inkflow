package com.aceinandroid.inkflow.ai

import com.aceinandroid.inkflow.core.ai.MysteryReaderDecision
import com.aceinandroid.inkflow.core.ai.MysteryResolution
import org.json.JSONObject

/** Unknown portable metadata is not interpreted or removed. No numeric local book identity. */
internal object NativeMysteryDecisionCodec {
    fun encode(value: MysteryReaderDecision): JSONObject = JSONObject().put("version", 1)
        .put("resolution", value.resolution.id).put("progress", value.progress)
        .put("chapterIndex", value.chapterIndex).put("readOffset", value.readOffset).put("updatedAt", value.updatedAt)

    fun decode(raw: Any?): MysteryReaderDecision? = runCatching {
        val json = raw as? JSONObject ?: error("Not an object")
        require(json.keys().asSequence().toSet() == setOf("version", "resolution", "progress", "chapterIndex", "readOffset", "updatedAt"))
        fun integer(key: String): Long {
            val number = json.get(key)
            require(number is Int || number is Long)
            return (number as Number).toLong()
        }
        require(integer("version") == 1L)
        require(json.get("progress") is Number && json.get("resolution") is String)
        val resolution = MysteryResolution.entries.single { it.id == json.getString("resolution") }
        val chapter = integer("chapterIndex"); val offset = integer("readOffset")
        require(chapter in 0..Int.MAX_VALUE.toLong() && offset in 0..Int.MAX_VALUE.toLong())
        MysteryReaderDecision(resolution, json.getDouble("progress"), chapter.toInt(), offset.toInt(), integer("updatedAt"))
    }.getOrNull()
}
