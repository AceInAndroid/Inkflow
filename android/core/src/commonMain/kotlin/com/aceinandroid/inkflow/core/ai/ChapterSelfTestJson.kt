package com.aceinandroid.inkflow.core.ai

/** Narrow JSON reader following SkillCodec's strict parser conventions. That parser is file-private;
 * keeping this output-only reader separate avoids changing the Skill/storage codec contract.
 * Integers only: the self-test schema has no floating-point fields or model-owned progress.
 */
internal object ChapterSelfTestJson {
    fun parse(text: String): Any? {
        require(text.length <= ChapterSelfTestContract.MAX_OUTPUT_BYTES &&
            utf8Size(text) <= ChapterSelfTestContract.MAX_OUTPUT_BYTES) {
            "Chapter self-test output exceeds 32 KiB"
        }
        return Reader(text).parse()
    }

    private fun utf8Size(text: String): Int = try {
        text.encodeToByteArray(throwOnInvalidSequence = true).size
    } catch (_: Exception) {
        throw IllegalArgumentException("Invalid chapter self-test Unicode")
    }

    private class Reader(private val source: String) {
        private var at = 0
        private var nodes = 0
        fun parse(): Any? = value(0).also {
            whitespace()
            require(at == source.length) { "Trailing JSON content" }
        }
        private fun whitespace() { while (at < source.length && source[at] in " \t\r\n") at++ }
        private fun take(char: Char): Boolean {
            whitespace()
            return if (at < source.length && source[at] == char) { at++; true } else false
        }
        private fun expect(char: Char) { require(take(char)) { "Invalid JSON delimiter" } }
        private fun value(depth: Int): Any? {
            require(depth <= 8 && ++nodes <= 256) { "Chapter self-test JSON complexity exceeds limit" }
            whitespace()
            require(at < source.length) { "Unexpected JSON end" }
            return when (source[at]) {
                '"' -> string()
                '{' -> {
                    at++
                    val result = linkedMapOf<String, Any?>()
                    if (!take('}')) {
                        do {
                            whitespace()
                            require(at < source.length && source[at] == '"') { "Expected JSON key" }
                            val key = string()
                            require(key !in result) { "Duplicate JSON key" }
                            expect(':')
                            result[key] = value(depth + 1)
                        } while (take(','))
                        expect('}')
                    }
                    result
                }
                '[' -> {
                    at++
                    val result = mutableListOf<Any?>()
                    if (!take(']')) {
                        do { result += value(depth + 1) } while (take(','))
                        expect(']')
                    }
                    result
                }
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                in '0'..'9' -> {
                    val start = at
                    while (at < source.length && source[at] in '0'..'9') at++
                    val raw = source.substring(start, at)
                    require(raw.length == 1 || raw.first() != '0') { "Invalid JSON number" }
                    raw.toLongOrNull() ?: throw IllegalArgumentException("Invalid JSON integer")
                }
                else -> throw IllegalArgumentException("Invalid JSON value")
            }
        }
        private fun literal(token: String, result: Any?): Any? {
            require(source.startsWith(token, at)) { "Invalid JSON literal" }
            at += token.length
            return result
        }
        private fun string(): String {
            expect('"')
            val out = StringBuilder()
            while (at < source.length) {
                val char = source[at++]
                if (char == '"') return out.toString().also { utf8Size(it) }
                require(char.code >= 32) { "Unescaped JSON control character" }
                if (char != '\\') out.append(char) else {
                    require(at < source.length) { "Incomplete JSON escape" }
                    out.append(when (val escape = source[at++]) {
                        '"', '\\', '/' -> escape
                        'b' -> '\b'; 'f' -> '\u000c'; 'n' -> '\n'; 'r' -> '\r'; 't' -> '\t'
                        'u' -> {
                            require(at + 4 <= source.length) { "Incomplete Unicode escape" }
                            val hex = source.substring(at, at + 4)
                            require(hex.all { it.digitToIntOrNull(16) != null }) { "Invalid Unicode escape" }
                            at += 4
                            hex.toInt(16).toChar()
                        }
                        else -> throw IllegalArgumentException("Invalid JSON escape")
                    })
                }
            }
            throw IllegalArgumentException("Unclosed JSON string")
        }
    }
}
