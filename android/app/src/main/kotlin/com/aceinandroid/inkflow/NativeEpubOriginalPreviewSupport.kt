package com.aceinandroid.inkflow

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Entities
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.SecureRandom
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** Budgets may be reduced by a caller, never enlarged beyond these hard bounds. */
data class NativeEpubOriginalPreviewLimits(
    val maxChapterBytes: Int = 1_048_576,
    val maxResourceBytes: Int = 2_097_152,
    val maxTotalBytes: Int = 16_777_216,
    val maxResources: Int = 128,
    val maxRequests: Int = 256,
    val maxZipEntries: Int = 4096,
    val maxDomNodes: Int = 20_000,
    val maxDomDepth: Int = 96,
    val maxImagePixels: Long = 8_000_000,
    val timeoutMs: Long = 20_000,
) {
    init {
        require(maxChapterBytes in 256..1_048_576 && maxResourceBytes in 256..2_097_152)
        require(maxTotalBytes in maxOf(maxChapterBytes, maxResourceBytes)..16_777_216)
        require(maxResources in 1..128 && maxRequests in 1..256 && maxZipEntries in 1..4096)
        require(maxDomNodes in 8..20_000 && maxDomDepth in 4..96)
        require(maxImagePixels in 1..8_000_000 && timeoutMs in 100..30_000)
    }
}

enum class NativeEpubOriginalPreviewIssue {
    INVALID_INPUT, ZIP, ZIP_ENTRY, MIME, ENCODING, CHAPTER, TARGET, DOM_LIMIT,
    RESOURCE_LIMIT, REQUEST_LIMIT, BLOCKED_URL, BLOCKED_NAVIGATION, UNSAFE_MARKUP,
    CSS_UNSUPPORTED, IMAGE_UNSUPPORTED, CLOSED, HOST_UNAVAILABLE, TIMEOUT,
    WEBVIEW, RENDER_PROCESS,
}

enum class NativeEpubOriginalPreviewLimitation {
    MATHML_SYSTEM_UNVERIFIED, ACTIVE_CONTENT_REMOVED,
    /** The native fragment anchor replaced an existing id; original #id CSS can differ. */
    TARGET_ID_REPLACED,
}

data class NativeEpubOriginalPreviewStatistics(
    val requestCount: Int, val resourceCount: Int, val bytesRead: Long,
    val cacheBytes: Long, val deniedRequests: Int,
    val issues: Set<NativeEpubOriginalPreviewIssue>,
    val limitations: Set<NativeEpubOriginalPreviewLimitation>,
)

internal class OriginalPreviewAbort(val reason: NativeEpubOriginalPreviewIssue) : Exception()

internal enum class OriginalPreviewMime(val value: String, val text: Boolean = false) {
    HTML("text/html", true), CSS("text/css", true), SVG("image/svg+xml", true),
    PNG("image/png"), JPEG("image/jpeg"), WEBP("image/webp"),
    TTF("font/ttf"), OTF("font/otf"), WOFF("font/woff"), WOFF2("font/woff2");
    companion object {
        fun forPath(path: String): OriginalPreviewMime? = when (path.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "xhtml", "html", "htm" -> HTML
            "css" -> CSS
            "svg" -> SVG
            "png" -> PNG
            "jpg", "jpeg" -> JPEG
            "webp" -> WEBP
            "ttf" -> TTF
            "otf" -> OTF
            "woff" -> WOFF
            "woff2" -> WOFF2
            else -> null
        }
    }
}

/** Capability URLs never contain a device file path or any caller-supplied authority. */
internal class OriginalPreviewUrls(val token: String) {
    init { require(token.matches(Regex("[0-9a-f]{64}"))) }
    val origin = "https://epub-preview.inkflow.invalid"
    private val prefix = "/book/$token/"
    fun url(entry: String): String {
        if (!validEntry(entry)) throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.ZIP_ENTRY)
        return origin + prefix + encodePath(entry)
    }
    fun entry(url: String): String? = runCatching {
        val uri = URI(url)
        if (uri.scheme != "https" || uri.rawAuthority != "epub-preview.inkflow.invalid" ||
            uri.port != -1 || uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val path = uri.rawPath ?: return null
        if (!path.startsWith(prefix)) return null
        val encoded = path.removePrefix(prefix)
        val decoded = decode(encoded)
        if (!validEntry(decoded) || encodePath(decoded) != encoded) return null
        decoded
    }.getOrNull()

    fun reference(base: String, reference: String): String? = runCatching {
        val value = reference.trim()
        if (value.isEmpty() || value.length > 4096 || value.any { it.code < 32 || it == '\\' }) return null
        if (value.startsWith('#')) return value.takeIf { it.matches(Regex("#[A-Za-z_][A-Za-z0-9_.:-]{0,255}")) }
        val uri = URI(URI(value.replace(" ", "%20")).toASCIIString())
        if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null || value.startsWith('/')) return null
        val relative = decode(uri.rawPath ?: return null)
        val parts = base.substringBeforeLast('/', "").split('/').filter(String::isNotEmpty).toMutableList()
        for (part in relative.split('/')) when (part) {
            "", "." -> Unit
            ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
            else -> parts += part
        }
        val entry = parts.joinToString("/")
        if (!validEntry(entry) || OriginalPreviewMime.forPath(entry).let { it == null || it == OriginalPreviewMime.HTML }) return null
        val fragment = uri.rawFragment?.let { "#$it" }.orEmpty()
        if (fragment.isNotEmpty() && !fragment.matches(Regex("#[A-Za-z_][A-Za-z0-9_.:-]{0,255}"))) return null
        url(entry) + fragment
    }.getOrNull()

    companion object {
        fun random() = OriginalPreviewUrls(ByteArray(32).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 255) })
        fun validEntry(path: String): Boolean = path.isNotEmpty() && path.length <= 1024 && !path.startsWith('/') &&
            path.none { it.code < 32 || it.code == 127 || it in "\\%?#:" } &&
            path.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
        private fun encodePath(path: String): String = buildString {
            for (byte in path.toByteArray(Charsets.UTF_8)) {
                val code = byte.toInt() and 255
                if (code in 65..90 || code in 97..122 || code in 48..57 || code.toChar() in "-._~/") append(code.toChar())
                else append("%%%02X".format(code))
            }
        }
        private fun decode(value: String): String {
            val out = ByteArrayOutputStream()
            var index = 0
            while (index < value.length) {
                if (value[index] == '%') {
                    if (index + 2 >= value.length) throw IllegalArgumentException()
                    out.write(value.substring(index + 1, index + 3).toInt(16)); index += 3
                } else {
                    if (value[index].code > 127) throw IllegalArgumentException()
                    out.write(value[index++].code)
                }
            }
            return strictUtf8(out.toByteArray())
        }
    }
}

internal fun strictUtf8(bytes: ByteArray): String = try {
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
} catch (_: Exception) { throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.ENCODING) }

/** IO-only session. No ZIP handle or chapter HTML is ever exposed to the Android UI. */
internal class OriginalPreviewSession private constructor(
    private val zip: ZipFile,
    private val entries: Map<String, ZipEntry>,
    val chapterPath: String,
    val urls: OriginalPreviewUrls,
    private val limits: NativeEpubOriginalPreviewLimits,
) : Closeable {
    @Volatile private var closeRequested = false
    private var closed = false
    private var preparationCheck: (() -> Unit)? = null
    private var operationStartedNanos = System.nanoTime()

    private fun checkProcessing() {
        preparationCheck?.invoke()
        if (closeRequested || closed) abort(NativeEpubOriginalPreviewIssue.CLOSED)
        if (Thread.currentThread().isInterrupted ||
            System.nanoTime() - operationStartedNanos >= limits.timeoutMs * 1_000_000L)
            abort(NativeEpubOriginalPreviewIssue.TIMEOUT)
    }
    private var requests = 0
    private var denied = 0
    private var bytesRead = 0L
    private var cacheBytes = 0L
    private val cache = linkedMapOf<String, OriginalPreviewResource>()
    private val attempted = linkedSetOf<String>()
    private val issues = linkedSetOf<NativeEpubOriginalPreviewIssue>()
    private val limitations = linkedSetOf<NativeEpubOriginalPreviewLimitation>()
    val targetId = "inkflow-preview-${urls.token.take(32)}"
    val chapterUrl: String get() = urls.url(chapterPath)
    val targetUrl: String get() = "$chapterUrl#$targetId"
    val csp: String get() = "default-src 'none'; script-src 'none'; connect-src 'none'; " +
        "style-src ${urls.origin} 'unsafe-inline'; img-src ${urls.origin}; font-src ${urls.origin}; " +
        "object-src 'none'; frame-src 'none'; media-src 'none'; worker-src 'none'; " +
        "base-uri 'none'; form-action 'none'; manifest-src 'none'"

    @Synchronized fun statistics() = NativeEpubOriginalPreviewStatistics(requests, attempted.size, bytesRead,
        cacheBytes, denied, issues.toSet(), limitations.toSet())
    @Synchronized fun note(issue: NativeEpubOriginalPreviewIssue) { issues += issue }

    /** null here is an internal denial; WebViewClient MUST convert it to an explicit empty response. */
    @Synchronized fun resource(url: String, method: String, mainFrame: Boolean): OriginalPreviewResource? {
        requests++
        operationStartedNanos = System.nanoTime()
        try {
            checkProcessing()
            if (closed) abort(NativeEpubOriginalPreviewIssue.CLOSED)
            if (requests > limits.maxRequests) abort(NativeEpubOriginalPreviewIssue.REQUEST_LIMIT)
            val requestUrl = if (mainFrame && url == targetUrl) chapterUrl else url
            val path = urls.entry(requestUrl) ?: abort(NativeEpubOriginalPreviewIssue.BLOCKED_URL)
            if (method != "GET" || mainFrame != (path == chapterPath)) abort(NativeEpubOriginalPreviewIssue.BLOCKED_URL)
            cache[path]?.let { return it }
            val mime = OriginalPreviewMime.forPath(path) ?: abort(NativeEpubOriginalPreviewIssue.MIME)
            if (mime == OriginalPreviewMime.HTML) abort(NativeEpubOriginalPreviewIssue.BLOCKED_NAVIGATION)
            val raw = read(path, limits.maxResourceBytes)
            val output = when (mime) {
                OriginalPreviewMime.CSS -> css(strictUtf8(raw), path).toByteArray(Charsets.UTF_8)
                OriginalPreviewMime.SVG -> sanitize(strictUtf8(raw), path, null, null).toByteArray(Charsets.UTF_8)
                else -> raw.also { validateBinary(mime, it, limits) }
            }
            return remember(path, mime, output, limits.maxResourceBytes)
        } catch (abort: OriginalPreviewAbort) {
            denied++; issues += abort.reason
        } catch (_: Exception) {
            denied++; issues += NativeEpubOriginalPreviewIssue.ZIP
        }
        return null
    }

    private fun abort(issue: NativeEpubOriginalPreviewIssue): Nothing = throw OriginalPreviewAbort(issue)
    private fun read(path: String, max: Int): ByteArray {
        if (path !in attempted && attempted.size >= limits.maxResources) abort(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT)
        attempted += path
        val entry = entries[path] ?: abort(NativeEpubOriginalPreviewIssue.ZIP_ENTRY)
        if (entry.size > max || entry.size > limits.maxTotalBytes - bytesRead) abort(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT)
        return zip.getInputStream(entry).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                checkProcessing()
                val count = input.read(buffer)
                if (count < 0) break
                bytesRead += count
                if (out.size().toLong() + count > max || bytesRead > limits.maxTotalBytes) abort(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT)
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
    }
    private fun remember(path: String, mime: OriginalPreviewMime, bytes: ByteArray, max: Int): OriginalPreviewResource {
        if (bytes.size > max || cacheBytes + bytes.size > limits.maxTotalBytes) abort(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT)
        return OriginalPreviewResource(mime, bytes).also { cache[path] = it; cacheBytes += bytes.size }
    }

    /** Conservative CSS subset: unsupported escaping/functions are observable, never handed through. */
    private fun css(source: String, path: String): String {
        checkProcessing()
        fun rejected(): String { issues += NativeEpubOriginalPreviewIssue.CSS_UNSUPPORTED; return "" }
        if (source.length > limits.maxResourceBytes || source.any { it == '\\' || it == '\u0000' } ||
            source.contains("<")) return rejected()
        // Strip comments in one pass too: repeated unterminated /* prefixes
        // otherwise make a lazy-dot regex retry the remaining suffix each time.
        val uncommented = StringBuilder(source.length)
        var commentCursor = 0
        while (commentCursor < source.length) {
            if (commentCursor % 1024 == 0) checkProcessing()
            if (source[commentCursor] == '/' && source.getOrNull(commentCursor + 1) == '*') {
                commentCursor += 2
                while (commentCursor < source.length &&
                    !(source[commentCursor] == '*' && source.getOrNull(commentCursor + 1) == '/')) {
                    if (commentCursor % 1024 == 0) checkProcessing()
                    commentCursor++
                }
                if (commentCursor == source.length) return rejected()
                commentCursor += 2
            } else {
                if (source[commentCursor] == '*' && source.getOrNull(commentCursor + 1) == '/') return rejected()
                uncommented.append(source[commentCursor++])
            }
        }
        var text = uncommented.toString()
        if (Regex("(?i)(expression|behavior|-moz-binding)\\s*[:(]").containsMatchIn(text)) return rejected()
        // Consume each complete identifier once. An unanchored function regex can
        // retry every suffix of a megabyte identifier without any opening parenthesis.
        var cursor = 0
        var copied = 0
        val rewrittenFunctions = StringBuilder(text.length)
        fun identifierStart(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c == '_' || c == '-'
        while (cursor < text.length) {
            if (cursor % 1024 == 0) checkProcessing()
            if (!identifierStart(text[cursor])) { cursor++; continue }
            val start = cursor++
            while (cursor < text.length && (identifierStart(text[cursor]) || text[cursor] in '0'..'9')) {
                if (cursor % 1024 == 0) checkProcessing()
                cursor++
            }
            var next = cursor
            while (next < text.length && text[next].isWhitespace()) {
                if (next % 1024 == 0) checkProcessing()
                next++
            }
            if (next < text.length && text[next] == '(') {
                // No supported function has an unbounded name. Reject before allocating,
                // lowercasing and hashing a potentially megabyte-long identifier.
                if (cursor - start > MAX_CSS_FUNCTION_NAME_LENGTH) return rejected()
                val name = text.substring(start, cursor).lowercase(Locale.ROOT)
                if (name !in CSS_FUNCTIONS) return rejected()
                if (name == "url") {
                    val argumentStart = next + 1
                    var end = argumentStart
                    while (end < text.length && text[end] != ')') {
                        if (end % 1024 == 0) checkProcessing()
                        // Nested or unclosed URL arguments are unsupported, not a new
                        // starting point from which to repeatedly scan the same suffix.
                        if (text[end] == '(') return rejected()
                        end++
                    }
                    if (end == text.length) return rejected()
                    val raw = text.substring(argumentStart, end).trim().removeSurrounding("\"").removeSurrounding("'")
                    val rewritten = urls.reference(path, raw)
                    if (rewritten == null) issues += NativeEpubOriginalPreviewIssue.BLOCKED_URL
                    rewrittenFunctions.append(text, copied, start).append("url(\"").append(rewritten.orEmpty()).append("\")")
                    cursor = end + 1
                    copied = cursor
                }
            }
        }
        text = rewrittenFunctions.append(text, copied, text.length).toString()
        val atRules = Regex("@([A-Za-z_-]+)").findAll(text).map { it.groupValues[1].lowercase(Locale.ROOT) }
        if (atRules.any { it !in CSS_RULES }) return rejected()
        text = Regex("(?i)@import\\s+([\"'])([^\"']*)[\"']").replace(text) { match ->
            val rewritten = urls.reference(path, match.groupValues[2])
            if (rewritten == null || !rewritten.substringBefore('#').endsWith(".css", true)) {
                issues += NativeEpubOriginalPreviewIssue.BLOCKED_URL; "@import url(\"\")"
            } else "@import url(\"$rewritten\")"
        }
        return text
    }

    private fun isWithin(node: Node, root: Node): Boolean {
        var parent = node.parentNode()
        while (parent != null) {
            if (parent === root) return true
            parent = parent.parentNode()
        }
        return false
    }

    private fun sanitize(source: String, path: String, domPath: List<Int>?, kind: EpubRenderFragmentKind?): String {
        checkProcessing()
        val document = Jsoup.parse(source, "", Parser.xmlParser())
        checkProcessing()
        val root = document.children().singleOrNull { it.normalName() == if (domPath == null) "svg" else "html" }
            ?: abort(NativeEpubOriginalPreviewIssue.CHAPTER)
        var target: Element? = null
        if (domPath != null) {
            if (domPath.isEmpty() || domPath.size > limits.maxDomDepth) abort(NativeEpubOriginalPreviewIssue.TARGET)
            var node = root
            for (step in domPath) {
                if (step <= 0 || step % 2 != 0) abort(NativeEpubOriginalPreviewIssue.TARGET)
                node = node.children().getOrNull(step / 2 - 1) ?: abort(NativeEpubOriginalPreviewIssue.TARGET)
            }
            if (node.normalName() != if (kind == EpubRenderFragmentKind.TABLE) "table" else "math") abort(NativeEpubOriginalPreviewIssue.TARGET)
            target = node
        }
        val stack = ArrayDeque<Pair<Node, Int>>()
        val nodes = ArrayList<Node>()
        stack.add(root to 0)
        while (stack.isNotEmpty()) {
            checkProcessing()
            val (node, depth) = stack.removeLast()
            if (depth > limits.maxDomDepth || nodes.size >= limits.maxDomNodes) abort(NativeEpubOriginalPreviewIssue.DOM_LIMIT)
            nodes += node
            node.childNodes().forEach { stack.add(it to depth + 1) }
        }
        for (node in nodes) {
            checkProcessing()
            if (node !== root && !isWithin(node, root)) continue
            if (node !is Element) {
                if (node !is TextNode && node.parentNode()?.nodeName() != "style") node.remove()
                continue
            }
            val name = node.normalName()
            if (name !in SAFE_TAGS) {
                if (name in ACTIVE_TAGS || name.contains(':')) node.remove() else node.unwrap()
                limitations += NativeEpubOriginalPreviewLimitation.ACTIVE_CONTENT_REMOVED
                issues += NativeEpubOriginalPreviewIssue.UNSAFE_MARKUP
                continue
            }
            if (name == "math") limitations += NativeEpubOriginalPreviewLimitation.MATHML_SYSTEM_UNVERIFIED
            if (name == "style") {
                val cleaned = css(node.data().ifBlank { node.text() }, path)
                node.empty().appendChild(org.jsoup.nodes.DataNode(cleaned))
            }
            for (attribute in node.attributes().asList()) {
                val key = attribute.key.lowercase(Locale.ROOT)
                val value = attribute.value
                when {
                    key.startsWith("on") || key !in SAFE_ATTRIBUTES || value.length > 8192 -> {
                        node.removeAttr(attribute.key); issues += NativeEpubOriginalPreviewIssue.UNSAFE_MARKUP
                    }
                    key == "style" -> node.attr(attribute.key, css(value, path))
                    key == "src" || key == "href" || key == "xlink:href" -> {
                        val isCss = name == "link" && node.attr("rel").equals("stylesheet", true)
                        val allowed = isCss || name in setOf("img", "image", "use")
                        val resolved = if (allowed) urls.reference(path, value) else null
                        if (resolved == null || name == "use" && !resolved.startsWith('#') ||
                            isCss && !resolved.endsWith(".css", true) || !isCss && !resolved.startsWith('#') &&
                            OriginalPreviewMime.forPath(resolved.substringBefore('#')) !in IMAGE_MIMES) {
                            node.removeAttr(attribute.key)
                            if (allowed) issues += NativeEpubOriginalPreviewIssue.BLOCKED_URL
                        } else node.attr(attribute.key, resolved)
                    }
                    key == "fill" || key == "stroke" || key == "clip-path" || key == "mask" -> {
                        node.attr(attribute.key, css(value, path))
                    }
                    key in setOf("width", "height", "colspan", "rowspan") && !value.matches(Regex("[0-9]{1,4}(?:\\.[0-9]{1,3})?%?")) -> node.removeAttr(attribute.key)
                    key.startsWith("xmlns") && value !in NAMESPACES -> node.removeAttr(attribute.key)
                }
            }
            if (name == "link" && (!node.attr("rel").equals("stylesheet", true) || !node.hasAttr("href"))) node.remove()
        }
        if (target != null) {
            if (root !in target.parents()) abort(NativeEpubOriginalPreviewIssue.TARGET)
            if (target.hasAttr("id")) limitations += NativeEpubOriginalPreviewLimitation.TARGET_ID_REPLACED
            target.attr("id", targetId)
            val head = root.children().firstOrNull { it.normalName() == "head" } ?: root.prependElement("head")
            head.prependElement("meta").attr("charset", "utf-8")
            head.prependElement("meta").attr("http-equiv", "Content-Security-Policy").attr("content", csp)
            head.appendElement("style").appendChild(org.jsoup.nodes.DataNode("#$targetId { outline: 2px solid #777; scroll-margin-top: 1em; } " +
                "* { animation: none !important; transition: none !important; } html { scroll-behavior: auto !important; }"))
        }
        document.outputSettings().charset(Charsets.UTF_8).escapeMode(Entities.EscapeMode.xhtml)
            .syntax(Document.OutputSettings.Syntax.html).prettyPrint(false)
        return root.outerHtml()
    }

    override fun close() {
        // Publish cancellation before waiting for a resource interceptor's monitor.
        closeRequested = true
        synchronized(this) {
            if (!closed) { closed = true; cache.clear(); cacheBytes = 0; zip.close() }
        }
    }

    companion object {
        fun prepare(file: File, chapter: Chapter, fragment: EpubRenderFragment,
                    limits: NativeEpubOriginalPreviewLimits, urls: OriginalPreviewUrls = OriginalPreviewUrls.random(),
                    checkActive: () -> Unit = {}): OriginalPreviewSession {
            val startedNanos = System.nanoTime()
            fun checkPreparation() {
                checkActive()
                if (System.nanoTime() - startedNanos >= limits.timeoutMs * 1_000_000L)
                    throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.TIMEOUT)
            }
            checkPreparation()
            if (!file.isFile || !OriginalPreviewUrls.validEntry(chapter.path) ||
                OriginalPreviewMime.forPath(chapter.path) != OriginalPreviewMime.HTML) throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.INVALID_INPUT)
            val zip = ZipFile(file)
            try {
                val entries = linkedMapOf<String, ZipEntry>()
                val enumeration = zip.entries()
                var count = 0
                while (enumeration.hasMoreElements()) {
                    checkPreparation()
                    val entry = enumeration.nextElement()
                    if (++count > limits.maxZipEntries) throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT)
                    if (entry.isDirectory) continue
                    if (!OriginalPreviewUrls.validEntry(entry.name) || entries.put(entry.name, entry) != null)
                        throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.ZIP_ENTRY)
                }
                return OriginalPreviewSession(zip, entries, chapter.path, urls, limits).also { session ->
                    session.operationStartedNanos = startedNanos
                    session.preparationCheck = ::checkPreparation
                    try {
                        val chapterBytes = session.read(chapter.path, limits.maxChapterBytes)
                        val html = session.sanitize(strictUtf8(chapterBytes), chapter.path, fragment.domPath, fragment.kind)
                        session.checkProcessing()
                        session.remember(chapter.path, OriginalPreviewMime.HTML, html.toByteArray(Charsets.UTF_8), limits.maxChapterBytes)
                    } finally { session.preparationCheck = null }
                }
            } catch (caught: Throwable) {
                runCatching { zip.close() }
                throw caught
            }
        }

        private val IMAGE_MIMES = setOf(OriginalPreviewMime.PNG, OriginalPreviewMime.JPEG, OriginalPreviewMime.WEBP, OriginalPreviewMime.SVG)
        private val NAMESPACES = setOf("http://www.w3.org/1999/xhtml", "http://www.w3.org/2000/svg", "http://www.w3.org/1998/Math/MathML", "http://www.w3.org/1999/xlink")
        private val CSS_RULES = setOf("charset", "import", "media", "supports", "font-face", "page", "keyframes", "-webkit-keyframes", "layer", "container")
        private val CSS_FUNCTIONS = setOf("url", "rgb", "rgba", "hsl", "hsla", "calc", "var", "min", "max", "clamp", "repeat", "minmax", "fit-content", "local", "format", "linear-gradient", "radial-gradient", "repeating-linear-gradient", "repeating-radial-gradient", "cubic-bezier", "steps", "not", "is", "where", "nth-child", "nth-of-type")
        private val MAX_CSS_FUNCTION_NAME_LENGTH = CSS_FUNCTIONS.maxOf { it.length }
        private val ACTIVE_TAGS = setOf("script", "iframe", "frame", "frameset", "object", "embed", "applet", "portal", "form", "input", "button", "textarea", "select", "option", "video", "audio", "source", "track", "base", "meta", "foreignobject", "annotation-xml", "animate", "animatetransform", "animatemotion", "set")
        private val SAFE_TAGS = ("html head body title style link div span p br hr a section article aside header footer main nav h1 h2 h3 h4 h5 h6 " +
            "blockquote pre code kbd samp var em strong b i u s del ins small sub sup ruby rt rp ol ul li dl dt dd figure figcaption img " +
            "table caption colgroup col thead tbody tfoot tr th td svg g defs path circle ellipse line polyline polygon rect text tspan " +
            "clippath lineargradient radialgradient stop mask pattern desc use image math mi mn mo mrow mfrac msqrt mroot msub msup " +
            "msubsup munder mover munderover mtable mtr mtd mtext mspace mstyle mpadded mphantom menclose semantics annotation").split(' ').toSet()
        private val SAFE_ATTRIBUTES = ("id class title lang xml:lang dir role aria-label aria-hidden xmlns xmlns:xlink style rel type media " +
            "src href xlink:href alt width height align valign scope colspan rowspan border cellpadding cellspacing " +
            "d points viewbox preserveaspectratio x y x1 y1 x2 y2 cx cy r rx ry dx dy transform fill fill-rule fill-opacity stroke " +
            "stroke-width stroke-linecap stroke-linejoin stroke-opacity stroke-dasharray opacity clip-path clip-rule mask offset " +
            "stop-color stop-opacity gradientunits gradienttransform patternunits patterntransform text-anchor font-size font-family " +
            "display mathvariant mathsize mathcolor mathbackground stretchy symmetric accent accentunder linethickness displaystyle " +
            "scriptlevel notation columnalign rowalign columnspacing rowspacing encoding").split(' ').toSet()
    }
}

internal class OriginalPreviewResource(val mime: OriginalPreviewMime, val bytes: ByteArray) {
    override fun toString() = "OriginalPreviewResource(redacted)"
}

/** Signature + decoded dimensions cap for raster images; never decode pixels on a request thread. */
private fun validateBinary(mime: OriginalPreviewMime, bytes: ByteArray, limits: NativeEpubOriginalPreviewLimits) {
    fun bad(): Nothing = throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.IMAGE_UNSUPPORTED)
    fun u(index: Int) = bytes.getOrNull(index)?.toInt()?.and(255) ?: bad()
    fun be(index: Int): Long = (0..3).fold(0L) { result, offset -> (result shl 8) or u(index + offset).toLong() }
    fun le(index: Int, count: Int): Long = (0 until count).fold(0L) { result, offset -> result or (u(index + offset).toLong() shl (8 * offset)) }
    fun text(index: Int, count: Int) = bytes.copyOfRange(index.coerceAtMost(bytes.size), (index + count).coerceAtMost(bytes.size)).toString(Charsets.ISO_8859_1)
    val dimensions = when (mime) {
        OriginalPreviewMime.PNG -> {
            if (bytes.size < 24 || !bytes.take(8).toByteArray().contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) || text(12, 4) != "IHDR") bad()
            be(16) to be(20)
        }
        OriginalPreviewMime.JPEG -> {
            if (u(0) != 255 || u(1) != 216) bad()
            var offset = 2
            var result: Pair<Long, Long>? = null
            while (offset + 8 < bytes.size && result == null) {
                if (u(offset++) != 255) bad()
                while (u(offset) == 255) offset++
                val marker = u(offset++)
                val size = (u(offset) shl 8) or u(offset + 1)
                if (size < 2 || offset.toLong() + size > bytes.size) bad()
                if (marker in setOf(0xc0, 0xc1, 0xc2)) result = ((u(offset + 5) shl 8) or u(offset + 6)).toLong() to
                    ((u(offset + 3) shl 8) or u(offset + 4)).toLong()
                offset += size
            }
            result ?: bad()
        }
        OriginalPreviewMime.WEBP -> {
            if (bytes.size < 30 || text(0, 4) != "RIFF" || text(8, 4) != "WEBP") bad()
            when (text(12, 4)) {
                "VP8X" -> { if (u(20) and 2 != 0) bad(); (le(24, 3) + 1) to (le(27, 3) + 1) }
                "VP8L" -> { if (u(20) != 0x2f) bad(); val bits = le(21, 4); ((bits and 0x3fff) + 1) to (((bits shr 14) and 0x3fff) + 1) }
                "VP8 " -> { if (u(23) != 0x9d || u(24) != 1 || u(25) != 0x2a) bad(); (le(26, 2) and 0x3fff) to (le(28, 2) and 0x3fff) }
                else -> bad()
            }
        }
        OriginalPreviewMime.TTF, OriginalPreviewMime.OTF, OriginalPreviewMime.WOFF, OriginalPreviewMime.WOFF2 -> {
            val valid = when (mime) {
                OriginalPreviewMime.TTF -> bytes.size >= 12 && be(0) == 0x00010000L
                OriginalPreviewMime.OTF -> bytes.size >= 12 && text(0, 4) == "OTTO"
                OriginalPreviewMime.WOFF -> bytes.size >= 44 && text(0, 4) == "wOFF" && be(16) <= limits.maxResourceBytes
                else -> bytes.size >= 48 && text(0, 4) == "wOF2" && be(16) <= limits.maxResourceBytes
            }
            if (!valid) bad()
            return
        }
        else -> bad()
    }
    val (width, height) = dimensions
    if (width !in 1..4096 || height !in 1..4096 || width * height > limits.maxImagePixels) bad()
}
