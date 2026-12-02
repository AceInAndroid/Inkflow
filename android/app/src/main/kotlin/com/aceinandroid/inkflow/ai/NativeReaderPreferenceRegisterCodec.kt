package com.aceinandroid.inkflow.ai

import android.util.JsonReader
import android.util.JsonToken
import com.aceinandroid.inkflow.core.ai.ReaderPreferenceRegister
import com.aceinandroid.inkflow.core.ai.ReaderProfileCodec
import java.io.StringReader

/** Raw JSON boundary only. Core owns envelope compatibility; parsing grants no authority. */
internal object NativeReaderPreferenceRegisterCodec {
    private val number = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
    private const val delimiters = "{}[]:, \t\r\n"

    fun parse(text: String): ReaderPreferenceRegister.Record = ReaderPreferenceRegister.decode(parseObject(text))

    /** The same strict raw boundary is shared by the containing v22 state envelope. */
    fun parseObject(text: String): Map<String, Any?> {
        checkBytes(text)
        checkLexemes(text)
        return JsonReader(StringReader(text)).use { reader ->
            reader.isLenient = false
            require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected preference object" }
            val fields = Parser(reader).value(0)
            require(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing preference data" }
            @Suppress("UNCHECKED_CAST")
            (fields as Map<String, Any?>)
        }
    }

    fun encode(record: ReaderPreferenceRegister.Record): String = encodeObject(ReaderPreferenceRegister.encode(record))

    fun encodeObject(fields: Map<String, Any?>): String = buildString {
        appendJson(ReaderProfileCodec.snapshot(fields))
    }.also(::checkBytes)

    private fun checkBytes(text: String) {
        // The character precheck also bounds allocation before strict UTF-8 encoding.
        require(text.length <= ReaderProfileCodec.MAX_BYTES &&
            text.encodeToByteArray(throwOnInvalidSequence = true).size <= ReaderProfileCodec.MAX_BYTES) {
            "Preference register exceeds byte limit"
        }
    }

    // Android JsonReader accepts uppercase literals, unknown escapes and raw string controls
    // even in nonlenient mode. Check lexical spelling; JsonReader still owns JSON grammar.
    private fun checkLexemes(text: String) {
        var index = 0
        while (index < text.length) {
            when (text[index]) {
                in delimiters -> index++
                '"' -> {
                    index++
                    var closed = false
                    while (index < text.length) {
                        val char = text[index++]
                        require(char.code >= 32) { "Unescaped JSON control character" }
                        if (char == '"') { closed = true; break }
                        if (char == '\\') {
                            require(index < text.length) { "Incomplete JSON escape" }
                            when (text[index++]) {
                                '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                                'u' -> {
                                    require(index + 4 <= text.length &&
                                        text.substring(index, index + 4).all { it in "0123456789abcdefABCDEF" }) {
                                        "Invalid JSON unicode escape"
                                    }
                                    index += 4
                                }
                                else -> throw IllegalArgumentException("Invalid JSON escape")
                            }
                        }
                    }
                    require(closed) { "Unterminated JSON string" }
                }
                else -> {
                    val start = index
                    while (index < text.length && text[index] !in delimiters && text[index] != '"') index++
                    val token = text.substring(start, index)
                    require(token == "true" || token == "false" || token == "null" || number.matches(token)) {
                        "Invalid JSON literal"
                    }
                }
            }
        }
    }

    private class Parser(private val reader: JsonReader) {
        private var nodes = 0

        private fun string(text: String, key: Boolean = false): String {
            require(text.length <= if (key) 128 else ReaderProfileCodec.MAX_STRING_UNITS) {
                "Preference register string exceeds limit"
            }
            text.encodeToByteArray(throwOnInvalidSequence = true)
            return text
        }

        fun value(depth: Int): Any? {
            require(depth <= ReaderProfileCodec.MAX_DEPTH && ++nodes <= ReaderProfileCodec.MAX_NODES) {
                "Preference register structure exceeds limit"
            }
            return when (reader.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    reader.beginObject()
                    val fields = linkedMapOf<String, Any?>()
                    while (reader.hasNext()) {
                        require(fields.size < ReaderProfileCodec.MAX_MEMBERS) { "Too many JSON members" }
                        val key = string(reader.nextName(), key = true)
                        require(!fields.containsKey(key)) { "Duplicate JSON member" }
                        fields[key] = value(depth + 1)
                    }
                    reader.endObject()
                    fields
                }
                JsonToken.BEGIN_ARRAY -> {
                    reader.beginArray()
                    val items = mutableListOf<Any?>()
                    while (reader.hasNext()) {
                        require(items.size < ReaderProfileCodec.MAX_MEMBERS) { "Too many JSON items" }
                        items += value(depth + 1)
                    }
                    reader.endArray()
                    items
                }
                JsonToken.STRING -> string(reader.nextString())
                JsonToken.NUMBER -> {
                    val token = reader.nextString()
                    require(number.matches(token)) { "Invalid JSON number" }
                    if (token.none { it == '.' || it == 'e' || it == 'E' }) {
                        token.toLongOrNull() ?: throw IllegalArgumentException("JSON integer exceeds int64")
                    } else {
                        token.toDoubleOrNull()?.also { require(it.isFinite()) { "Non-finite JSON number" } }
                            ?: throw IllegalArgumentException("Invalid JSON number")
                    }
                }
                JsonToken.BOOLEAN -> reader.nextBoolean()
                JsonToken.NULL -> { reader.nextNull(); null }
                else -> throw IllegalArgumentException("Expected JSON value")
            }
        }
    }

    private fun StringBuilder.appendJson(value: Any?) {
        when (value) {
            null -> append("null")
            is String -> appendQuoted(value)
            is Boolean, is Long -> append(value.toString())
            is Double -> { require(value.isFinite()); append(value.toString()) }
            is Map<*, *> -> {
                append('{')
                value.keys.map { it as String }.sorted().forEachIndexed { index, key ->
                    if (index != 0) append(',')
                    appendQuoted(key)
                    append(':')
                    appendJson(value[key])
                }
                append('}')
            }
            is List<*> -> {
                append('[')
                value.forEachIndexed { index, item ->
                    if (index != 0) append(',')
                    appendJson(item)
                }
                append(']')
            }
            else -> throw IllegalArgumentException("Non-JSON preference register value")
        }
    }

    // Same escaping as core SkillCodec.quote / ReaderProfileCodec's canonical byte budget.
    private fun StringBuilder.appendQuoted(text: String) {
        append('"')
        text.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char.code < 32) append("\\u" + char.code.toString(16).padStart(4, '0')) else append(char)
            }
        }
        append('"')
    }
}
