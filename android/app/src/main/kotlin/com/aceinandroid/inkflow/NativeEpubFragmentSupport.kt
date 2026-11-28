package com.aceinandroid.inkflow

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

/** Presentation inputs only. The caller still owns canonical range/paragraph/CFI eligibility. */
enum class NativeEpubFragmentKind { TABLE, MATH }
enum class NativeEpubFragmentFont(val css: String) {
    SERIF("serif"), SANS_SERIF("sans-serif"), MONOSPACE("monospace"),
}

data class NativeEpubFragmentStyle(
    val backgroundArgb: Int = 0xfffaf8f0.toInt(),
    val foregroundArgb: Int = 0xff202020.toInt(),
    val borderArgb: Int = 0xff606060.toInt(),
    val font: NativeEpubFragmentFont = NativeEpubFragmentFont.SERIF,
    /** Physical pixels, before fontScale; independent of WebView's CSS pixel density. */
    val fontSizePx: Float = 20f,
    val fontScale: Float = 1f,
    val lineHeight: Float = 1.5f,
)

class NativeEpubFragmentRequest(
    val contentHash: String,
    val fragmentId: String,
    val html: String,
    val widthPx: Int,
    val style: NativeEpubFragmentStyle = NativeEpubFragmentStyle(),
    val kind: NativeEpubFragmentKind = NativeEpubFragmentKind.TABLE,
) {
    // Do not accidentally expose book HTML or caller identities through diagnostic interpolation.
    override fun toString() = "NativeEpubFragmentRequest(redacted)"
}

/** Callers may reduce these budgets, never enlarge the hard limits. */
data class NativeEpubFragmentLimits(
    val maxHtmlChars: Int = 65_536,
    val maxRows: Int = 64,
    val maxColumns: Int = 16,
    val maxCells: Int = 256,
    val maxWidthPx: Int = 2_048,
    val maxHeightPx: Int = 4_096,
    val maxPixels: Int = 4_000_000,
    val maxCacheBytes: Int = 16 * 1_024 * 1_024,
    val maxCacheEntryBytes: Int = 4 * 1_024 * 1_024,
    val maxCacheEntries: Int = 32,
    val timeoutMs: Long = 8_000,
) {
    init {
        require(maxHtmlChars in 1..65_536 && maxRows in 1..64 && maxColumns in 1..16 && maxCells in 1..256)
        require(maxWidthPx in 32..2_048 && maxHeightPx in 2..4_096 && maxPixels in 64..4_000_000)
        require(maxCacheBytes in 1..16 * 1_024 * 1_024 && maxCacheEntryBytes in 1..maxCacheBytes)
        require(maxCacheEntries in 1..32 && timeoutMs in 100..15_000)
    }
}

enum class NativeEpubFragmentUnsupported {
    MATH, INVALID_INPUT, HTML_BUDGET, UNSAFE_MARKUP, STRUCTURE, TABLE_BUDGET,
    EMPTY_TABLE, DIMENSIONS,
}

internal sealed interface NativeFragmentPreparation {
    class Ready(val key: String, val document: String, val request: NativeEpubFragmentRequest,
                val density: Float) : NativeFragmentPreparation
    class Rejected(val reason: NativeEpubFragmentUnsupported) : NativeFragmentPreparation
}

/** Android-free policy: no URL fetching, CSS parsing, ZIP access, book mutation or AI dependency. */
internal object NativeEpubFragmentPolicy {
    const val VERSION = "simple-text-table-1"
    private const val MAX_NODES = 1_024
    private const val MAX_DEPTH = 16
    private val inline = setOf("span", "b", "strong", "i", "em", "u", "s", "sub", "sup")
    private val tags = inline + setOf("table", "caption", "thead", "tbody", "tfoot", "tr", "th", "td")
    private val hashPattern = Regex("[a-fA-F0-9]{64}")

    fun prepare(request: NativeEpubFragmentRequest, density: Float,
                limits: NativeEpubFragmentLimits): NativeFragmentPreparation {
        fun reject(reason: NativeEpubFragmentUnsupported) = NativeFragmentPreparation.Rejected(reason)
        if (request.kind == NativeEpubFragmentKind.MATH) return reject(NativeEpubFragmentUnsupported.MATH)
        val style = request.style
        if (!request.contentHash.matches(hashPattern) || request.fragmentId.isBlank() || request.fragmentId.length > 512 ||
            !density.isFinite() || density !in 0.5f..8f ||
            !style.fontSizePx.isFinite() || style.fontSizePx !in 8f..96f ||
            !style.fontScale.isFinite() || style.fontScale !in 0.5f..3f ||
            !style.lineHeight.isFinite() || style.lineHeight !in 1f..2.5f ||
            listOf(style.backgroundArgb, style.foregroundArgb, style.borderArgb).any { it ushr 24 != 255 } ||
            style.backgroundArgb == style.foregroundArgb || style.backgroundArgb == style.borderArgb) {
            return reject(NativeEpubFragmentUnsupported.INVALID_INPUT)
        }
        if (request.widthPx !in 32..limits.maxWidthPx || request.widthPx > limits.maxPixels) {
            return reject(NativeEpubFragmentUnsupported.DIMENSIONS)
        }
        if (request.html.length > limits.maxHtmlChars) return reject(NativeEpubFragmentUnsupported.HTML_BUDGET)
        // XML mode preserves table hierarchy instead of silently foster-parenting discarded content.
        // We rebuild the entire accepted tree; unsupported nodes/attrs fail, never silently disappear.
        val parser = Parser.xmlParser().setTrackErrors(16).setTrackPosition(true)
        val doc = parser.parseInput(request.html, "")
        if (parser.errors.isNotEmpty()) return reject(NativeEpubFragmentUnsupported.UNSAFE_MARKUP)
        val roots = doc.childNodes().filterNot { it is TextNode && it.isBlank }
        val table = roots.singleOrNull() as? Element ?: return reject(NativeEpubFragmentUnsupported.STRUCTURE)
        if (table.normalName() != "table") return reject(NativeEpubFragmentUnsupported.STRUCTURE)
        var nodeCount = 0
        var textChars = 0
        fun inspect(node: Node, depth: Int): Boolean {
            if (++nodeCount > MAX_NODES || depth > MAX_DEPTH || node is org.jsoup.nodes.CDataNode) return false
            if (node is TextNode) {
                textChars += node.wholeText.length
                return !node.wholeText.any { it == '\u0000' || (it < ' ' && it !in "\t\r\n") }
            }
            if (node !is Element || node.normalName() !in tags || (node !== table && node.normalName() == "table")) return false
            if (!node.sourceRange().isTracked || node.sourceRange().isImplicit ||
                !node.endSourceRange().isTracked || node.endSourceRange().isImplicit) return false
            val name = node.normalName()
            val allowed = if (name in setOf("td", "th")) setOf("colspan", "rowspan", "align") +
                (if (name == "th") setOf("scope") else emptySet()) else emptySet()
            if (node.attributes().any { it.key !in allowed }) return false
            for (attribute in node.attributes()) {
                val valid = when (attribute.key) {
                    "colspan", "rowspan" -> attribute.value.matches(Regex("[1-8]"))
                    "align" -> attribute.value in setOf("left", "center", "right")
                    "scope" -> attribute.value in setOf("row", "col", "rowgroup", "colgroup")
                    else -> false
                }
                if (!valid) return false
            }
            val children = node.childNodes()
            for (child in children) {
                val childName = (child as? Element)?.normalName()
                val valid = when (name) {
                    "table" -> childName in setOf("caption", "thead", "tbody", "tfoot", "tr") || child is TextNode && child.isBlank
                    "thead", "tbody", "tfoot" -> childName == "tr" || child is TextNode && child.isBlank
                    "tr" -> childName in setOf("td", "th") || child is TextNode && child.isBlank
                    else -> child is TextNode || childName in inline
                }
                if (!valid || !inspect(child, depth + 1)) return false
            }
            return true
        }
        if (!inspect(table, 0)) return reject(NativeEpubFragmentUnsupported.UNSAFE_MARKUP)
        if (textChars > 32_768) return reject(NativeEpubFragmentUnsupported.TABLE_BUDGET)
        if (table.select("caption").size > 1 || table.select("thead").size > 1 || table.select("tfoot").size > 1 ||
            table.children().any { it.normalName() == "tr" } && table.children().any { it.normalName() in setOf("thead", "tbody", "tfoot") }) {
            return reject(NativeEpubFragmentUnsupported.STRUCTURE)
        }
        val rows = table.select("tr")
        val cells = table.select("th,td")
        if (rows.isEmpty() || cells.isEmpty() || cells.all { it.text().isBlank() }) return reject(NativeEpubFragmentUnsupported.EMPTY_TABLE)
        if (rows.size > limits.maxRows || cells.size > limits.maxCells || cells.any { it.wholeText().length > 4_096 }) {
            return reject(NativeEpubFragmentUnsupported.TABLE_BUDGET)
        }
        // Three independent dimensions: rows, expanded columns, actual cell count. A bounded grid
        // also rejects span collisions, dangling rowspans, holes and ragged rows before WebView.
        val grid = Array(rows.size) { BooleanArray(limits.maxColumns) }
        for ((rowIndex, row) in rows.withIndex()) {
            if (row.children().isEmpty()) return reject(NativeEpubFragmentUnsupported.STRUCTURE)
            var column = 0
            for (cell in row.children()) {
                while (column < limits.maxColumns && grid[rowIndex][column]) column++
                val width = cell.attr("colspan").toIntOrNull() ?: 1
                val height = cell.attr("rowspan").toIntOrNull() ?: 1
                if (column + width > limits.maxColumns || rowIndex + height > rows.size) return reject(NativeEpubFragmentUnsupported.TABLE_BUDGET)
                // Rowspans crossing a row group have different browser semantics; keep this slice simple.
                if (rows[rowIndex + height - 1].parent() !== row.parent()) return reject(NativeEpubFragmentUnsupported.STRUCTURE)
                for (r in rowIndex until rowIndex + height) for (c in column until column + width) {
                    if (grid[r][c]) return reject(NativeEpubFragmentUnsupported.STRUCTURE)
                    grid[r][c] = true
                }
                column += width
            }
        }
        val columns = grid.maxOf { row -> row.indexOfLast { it } + 1 }
        if (grid.any { row -> (0 until columns).any { !row[it] } }) return reject(NativeEpubFragmentUnsupported.STRUCTURE)
        fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        fun clean(node: Node): String {
            if (node is TextNode) return escape(node.wholeText)
            node as Element
            return buildString {
                append('<').append(node.normalName())
                for (attr in node.attributes()) {
                    if (attr.key == "align") append(" class=\"a-").append(attr.value).append('"')
                    else append(' ').append(attr.key).append("=\"").append(attr.value).append('"')
                }
                append('>')
                node.childNodes().forEach { append(clean(it)) }
                append("</").append(node.normalName()).append('>')
            }
        }
        val cleaned = clean(table)
        if (cleaned.length > limits.maxHtmlChars * 2) return reject(NativeEpubFragmentUnsupported.HTML_BUDGET)
        val key = key(request, density)
        val document = """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'none'; img-src 'none'; font-src 'none'; connect-src 'none'; frame-src 'none'; object-src 'none'; base-uri 'none'; form-action 'none'"><style>
html,body{margin:0;padding:0;width:${number(request.widthPx / density)}px;background:${color(style.backgroundArgb)};color:${color(style.foregroundArgb)};font-family:${style.font.css};font-size:${number(style.fontSizePx * style.fontScale / density)}px;line-height:${number(style.lineHeight)};-webkit-text-size-adjust:none;}
*{box-sizing:border-box;}table{width:100%;table-layout:fixed;border-collapse:collapse;}th,td{border:1px solid ${color(style.borderArgb)};padding:4px;overflow-wrap:anywhere;word-break:break-word;vertical-align:top;}caption{padding:4px;overflow-wrap:anywhere;}th{font-weight:bold;}.a-left{text-align:left;}.a-center{text-align:center;}.a-right{text-align:right;}
</style></head><body>$cleaned</body></html>"""
        return NativeFragmentPreparation.Ready(key, document, request, density)
    }

    private fun color(argb: Int) = String.format(Locale.ROOT, "#%06x", argb and 0xffffff)
    private fun number(value: Float) = String.format(Locale.ROOT, "%.6f", value)

    private fun key(request: NativeEpubFragmentRequest, density: Float): String {
        // Length prefixes prevent ambiguous field concatenation; never expose caller identities in paths.
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            listOf(VERSION, request.contentHash.lowercase(Locale.ROOT), request.fragmentId, sha256(request.html.toByteArray(Charsets.UTF_8)),
                request.kind.name, request.style.font.name).forEach { value ->
                val encoded = value.toByteArray(Charsets.UTF_8)
                out.writeInt(encoded.size)
                out.write(encoded)
            }
            out.writeInt(request.widthPx)
            out.writeInt(request.style.backgroundArgb)
            out.writeInt(request.style.foregroundArgb)
            out.writeInt(request.style.borderArgb)
            out.writeFloat(request.style.fontSizePx)
            out.writeFloat(request.style.fontScale)
            out.writeFloat(request.style.lineHeight)
            out.writeFloat(density)
        }
        return sha256(bytes.toByteArray())
    }
}

internal fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }

/** Encoded bytes only, confined to a dedicated app-private directory. Call on IO, serially. */
internal class NativeEpubFragmentDiskCache(private val directory: File, private val limits: NativeEpubFragmentLimits) {
    private val ownedName = Regex("[0-9a-f]{64}\\.pngc")
    private fun entry(key: String): File {
        require(key.matches(Regex("[0-9a-f]{64}")))
        return File(directory, "$key.pngc")
    }
    fun remove(key: String) { entry(key).delete() }
    fun read(key: String): ByteArray? {
        trim()
        val file = entry(key)
        if (!file.isFile) return null
        if (file.length() !in 33..(limits.maxCacheEntryBytes + 32L)) { file.delete(); return null }
        val record = file.inputStream().use { it.readNBytesCompat(limits.maxCacheEntryBytes + 33) }
        if (record.size < 33 || record.size > limits.maxCacheEntryBytes + 32) { file.delete(); return null }
        val payload = record.copyOfRange(32, record.size)
        if (!MessageDigest.isEqual(record.copyOfRange(0, 32), MessageDigest.getInstance("SHA-256").digest(payload))) {
            file.delete(); return null
        }
        file.setLastModified(System.currentTimeMillis())
        trim()
        return payload
    }
    fun write(key: String, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size > limits.maxCacheEntryBytes || bytes.size + 32 > limits.maxCacheBytes) return
        check(directory.isDirectory || directory.mkdirs())
        val file = entry(key)
        val temporary = File(directory, "$key.tmp")
        // Reserve before the atomic temporary write, so even peak disk use stays in budget.
        trim(bytes.size + 32L, 1)
        try {
            temporary.outputStream().use { out ->
                out.write(MessageDigest.getInstance("SHA-256").digest(bytes))
                out.write(bytes)
            }
            if (!temporary.renameTo(file)) throw IOException()
        } finally { temporary.delete() }
        trim()
    }
    private fun trim(reservedBytes: Long = 0, reservedEntries: Int = 0) {
        directory.listFiles()?.filter { it.isFile && it.name.matches(Regex("[0-9a-f]{64}\\.tmp")) }?.forEach {
            if (!it.delete()) throw IOException()
        }
        val files = directory.listFiles()?.filter { it.isFile && it.name.matches(ownedName) }
            ?.sortedBy { it.lastModified() } ?: return
        var size = files.sumOf { it.length() }
        var count = files.size
        for (file in files) {
            if (size + reservedBytes <= limits.maxCacheBytes && count + reservedEntries <= limits.maxCacheEntries) break
            val length = file.length()
            if (!file.delete()) throw IOException()
            size -= length
            count--
        }
    }
}

private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8_192)
    while (output.size() < limit) {
        val n = read(buffer, 0, minOf(buffer.size, limit - output.size()))
        if (n < 0) break
        output.write(buffer, 0, n)
    }
    return output.toByteArray()
}

internal class NativeFragmentCacheBudgetExceeded : IOException()
internal class NativeFragmentBoundedOutput(private val limit: Int) : ByteArrayOutputStream() {
    override fun write(value: Int) {
        if (count >= limit) throw NativeFragmentCacheBudgetExceeded()
        super.write(value)
    }
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (length > limit - count) throw NativeFragmentCacheBudgetExceeded()
        super.write(bytes, offset, length)
    }
}

/** Only WebView's known empty carrier or an exact generated document can be served locally. */
internal fun nativeFragmentOwnDocument(url: String?, document: String): Boolean {
    // Chromium may expose an empty carrier URL while delivering loadDataWithBaseURL's
    // document through a separate channel. The caller supplies its own validated bytes
    // as the explicit response; this grants no default-loader or external-resource access.
    if (url == "data:text/html;charset=utf-8;base64,") return true
    if (url == null || !url.startsWith("data:") || url.length > document.length * 8L + 1_024) return false
    val comma = url.indexOf(',')
    if (comma !in 5..80) return false
    val header = url.substring(5, comma).lowercase(Locale.ROOT).replace(" ", "")
    val base64 = header.endsWith(";base64")
    val media = header.removeSuffix(";base64")
    if (media !in setOf("text/html", "text/html;charset=utf-8")) return false
    return try {
        val payload = url.substring(comma + 1)
        // URI percent decoding must not turn literal plus signs into spaces.
        val decoded = java.net.URLDecoder.decode(payload.replace("+", "%2B"), "UTF-8")
        val bytes = if (base64) {
            // Android's own Base64.DEFAULT carrier may wrap at 76 columns.
            if (decoded.any { !(it.isLetterOrDigit() && it.code < 128) && it !in "+/=\r\n" }) return false
            kotlin.io.encoding.Base64.Default.decode(decoded.replace("\r", "").replace("\n", ""))
        } else decoded.toByteArray(Charsets.UTF_8)
        bytes.contentEquals(document.toByteArray(Charsets.UTF_8))
    } catch (_: IllegalArgumentException) { false }
}
