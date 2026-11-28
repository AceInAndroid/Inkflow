package com.aceinandroid.inkflow

import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Pure policy tests; none claims WebView pixels, MathML fidelity, or native fragment scrolling. */
class NativeEpubOriginalPreviewPolicyTest {
    @get:Rule val temp = TemporaryFolder()
    private val urls = OriginalPreviewUrls("ab".repeat(32))
    private val chapter = Chapter("OPS/ch.xhtml", "Synthetic")
    private val html = "<html><head><title>Synthetic</title></head><body><table><tr><td>cell</td></tr></table></body></html>"
    private fun fragment(path: List<Int> = listOf(4, 2), kind: EpubRenderFragmentKind = EpubRenderFragmentKind.TABLE) =
        EpubRenderFragment(kind, 0, 4, path, null, emptySet())
    private fun archive(entries: Map<String, ByteArray>): File = temp.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip -> entries.forEach { (path, bytes) ->
            zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
        } }
    }
    private fun prepare(source: String = html, extras: Map<String, ByteArray> = emptyMap(),
                        limits: NativeEpubOriginalPreviewLimits = NativeEpubOriginalPreviewLimits(),
                        target: EpubRenderFragment = fragment()): OriginalPreviewSession =
        OriginalPreviewSession.prepare(archive(mapOf(chapter.path to source.toByteArray()) + extras), chapter, target, limits, urls)
    private fun document(session: OriginalPreviewSession) = requireNotNull(session.resource(session.targetUrl, "GET", true)).bytes.toString(Charsets.UTF_8)
    private fun rejected(issue: NativeEpubOriginalPreviewIssue, action: () -> Unit) {
        try { action(); fail("expected fixed failure enum") } catch (e: OriginalPreviewAbort) { assertEquals(issue, e.reason); assertNull(e.message) }
    }
    private fun png(width: Int = 1, height: Int = 1): ByteArray = ByteArray(24).also { bytes ->
        byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10).copyInto(bytes)
        "IHDR".toByteArray().copyInto(bytes, 12)
        for (i in 0..3) { bytes[16 + i] = (width ushr (24 - 8 * i)).toByte(); bytes[20 + i] = (height ushr (24 - 8 * i)).toByte() }
    }

    @Test fun capabilityRoundTripsUnicodeSpacesAndBookRelativeResources() {
        val entry = "OPS/图片/表 格.png"
        assertEquals(entry, urls.entry(urls.url(entry)))
        assertEquals(urls.url(entry), urls.reference(chapter.path, "图片/表 格.png"))
        assertEquals(urls.url("images/a.png"), urls.reference(chapter.path, "../images/a.png"))
        assertEquals("#paint", urls.reference(chapter.path, "#paint"))
        assertNotEquals(OriginalPreviewUrls.random().token, OriginalPreviewUrls.random().token)
    }

    @Test fun capabilityRejectsAuthorityPortTokenMethodAliasesAndEscapes() {
        val valid = urls.url(chapter.path)
        val denied = listOf(valid.replace("https:", "http:"), valid.replace(".invalid", ".invalid:443"),
            valid.replace(".invalid", ".invalid:80"), valid.replace("epub-preview", "user@epub-preview"),
            valid.replace("epub-preview", "EPUB-PREVIEW"), valid.replace(urls.token, "cd".repeat(32)),
            "$valid?q=1", "$valid#other", valid.replace("OPS/", "OPS/../"),
            valid.replace("OPS/", "%4FPS/"), valid.replace("OPS/", "%2E%2E/"),
            valid.replace("OPS/", "%252E%252E/"), valid.replace("OPS/", "OPS%2F"),
            valid.replace("OPS/", "%FF/"), "file:///OPS/ch.xhtml", "content://book/ch.xhtml")
        denied.forEach { assertNull(urls.entry(it)) }
    }

    @Test fun referencesDenyRemoteDataAbsoluteTraversalQueriesAndHtml() {
        listOf("https://host/a.css", "//host/a.png", "data:image/png,abc", "javascript:alert(1)",
            "file:///a.png", "/a.png", "../../a.png", "a.png?q=1", "a.xhtml", "a.js",
            "a%252F.png", "a\\b.png", "a.png#bad%20id").forEach { assertNull(urls.reference(chapter.path, it)) }
    }

    @Test fun exactDomPathCountsElementSiblingsBeforeSanitization() {
        val source = "<html><head/><body><!--c--><script>bad()</script><p>before</p><table><tr><td>target</td></tr></table></body></html>"
        prepare(source, target = fragment(listOf(4, 6))).use { session ->
            val result = Jsoup.parse(document(session), "", Parser.xmlParser())
            assertEquals("target", result.getElementById(session.targetId)?.text())
            assertTrue(result.select("script").isEmpty())
            assertTrue(session.statistics().limitations.contains(NativeEpubOriginalPreviewLimitation.ACTIVE_CONTENT_REMOVED))
        }
    }

    @Test fun invalidOrMismatchedTargetFailsWithoutAReplacementPosition() {
        listOf(emptyList(), listOf(3, 2), listOf(4, 0), listOf(4, 4), listOf(2, 2)).forEach { path ->
            rejected(NativeEpubOriginalPreviewIssue.TARGET) { prepare(target = fragment(path)).close() }
        }
        rejected(NativeEpubOriginalPreviewIssue.TARGET) { prepare(target = fragment(kind = EpubRenderFragmentKind.MATH)).close() }
    }

    @Test fun stripsActiveEmbedsAttributesRemoteUrlsAndOriginalBaseCsp() {
        val source = """<html><head><base href="https://remote/"/><meta http-equiv="refresh" content="0;url=https://remote/"/></head><body>
            <table onclick="evil()"><tr><td><iframe src="https://remote/"/><object data="file:///secret"/>
            <form><input/></form><img src="https://remote/a.png" onerror="evil()"/><a href="https://remote/">link</a>
            <script>privateScript()</script></td></tr></table></body></html>"""
        prepare(source).use { session ->
            val output = document(session)
            val doc = Jsoup.parse(output)
            assertTrue(doc.select("script,iframe,object,form,input,base,[onclick],[onerror],a[href],img[src]").isEmpty())
            assertFalse(output.contains("privateScript"))
            assertFalse(output.contains("https://remote"))
            assertTrue(output.contains("script-src 'none'"))
            assertTrue(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.BLOCKED_URL))
        }
    }

    @Test fun localCssImportsImagesFontsAndSvgAreRewrittenToCapabilityPaths() {
        val source = html.replace("<title>Synthetic</title>", "<link rel=\"stylesheet\" href=\"styles/a.css\"/>")
            .replace("cell", "<img src=\"images/a.png\"/><svg><defs><path id=\"p\"/></defs><use href=\"#p\"/></svg>")
        val css = "@import 'b.css'; @font-face{font-family:book;src:url('../fonts/a.ttf')} td{background:url('../images/a.png')}"
        val ttf = byteArrayOf(0, 1, 0, 0) + ByteArray(20)
        prepare(source, mapOf("OPS/styles/a.css" to css.toByteArray(), "OPS/styles/b.css" to "td{color:red}".toByteArray(),
            "OPS/images/a.png" to png(), "OPS/fonts/a.ttf" to ttf)).use { session ->
            val output = document(session)
            assertTrue(output.contains(urls.url("OPS/styles/a.css")))
            assertTrue(output.contains(urls.url("OPS/images/a.png")))
            assertTrue(output.contains("href=\"#p\""))
            val sheet = requireNotNull(session.resource(urls.url("OPS/styles/a.css"), "GET", false)).bytes.toString(Charsets.UTF_8)
            assertTrue(sheet.contains(urls.url("OPS/styles/b.css")))
            assertTrue(sheet.contains(urls.url("OPS/fonts/a.ttf")))
            assertNotNull(session.resource(urls.url("OPS/fonts/a.ttf"), "GET", false))
            assertNotNull(session.resource(urls.url("OPS/images/a.png"), "GET", false))
        }
    }

    @Test fun cssRemoteUrlsAreRemovedAndUnsupportedCssIsObservable() {
        val sheets = mapOf("OPS/a.css" to "p{background:url(https://remote/a.png)}".toByteArray(),
            "OPS/b.css" to "p{background:u\\72l(https://remote/a.png)}".toByteArray(),
            "OPS/c.css" to "@namespace x 'https://remote/';".toByteArray())
        prepare(extras = sheets).use { session ->
            val a = requireNotNull(session.resource(urls.url("OPS/a.css"), "GET", false)).bytes.toString(Charsets.UTF_8)
            assertFalse(a.contains("https://remote"))
            for (path in listOf("OPS/b.css", "OPS/c.css")) assertEquals(0, session.resource(urls.url(path), "GET", false)?.bytes?.size)
            assertTrue(session.statistics().issues.containsAll(setOf(NativeEpubOriginalPreviewIssue.CSS_UNSUPPORTED, NativeEpubOriginalPreviewIssue.BLOCKED_URL)))
        }
    }

    @Test fun inlineStyleAndCommentsCannotLeaveExecutableOrExternalContent() {
        val source = html.replace("<title>Synthetic</title>", "<style>td{color:red} /* old */ td{background:url('https://remote/x')}</style>")
            .replace("<table>", "<table style=\"border:1px solid black; background:url('images/a.png')\">")
        prepare(source).use { session ->
            val output = document(session)
            assertTrue(output.contains("color:red"))
            assertFalse(output.contains("https://remote"))
            assertTrue(output.contains(urls.url("OPS/images/a.png")))
        }
    }

    @Test fun svgActiveNodesAndExternalUseAreRemoved() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg"><script>bad()</script><foreignObject><iframe/></foreignObject>
            <animate attributeName="href"/><use href="https://remote/a.svg#x"/><rect width="1" height="1"/></svg>"""
        prepare(extras = mapOf("OPS/a.svg" to svg.toByteArray())).use { session ->
            val output = requireNotNull(session.resource(urls.url("OPS/a.svg"), "GET", false)).bytes.toString(Charsets.UTF_8)
            assertFalse(output.contains("<script")); assertFalse(output.contains("foreignObject"))
            assertFalse(output.contains("<animate")); assertFalse(output.contains("https://remote")); assertTrue(output.contains("<rect"))
        }
    }

    @Test fun mathAlwaysRetainsCapabilityLimitation() {
        val source = html.replace("<table><tr><td>cell</td></tr></table>", "<math><mfrac><mi>x</mi><mn>2</mn></mfrac></math>")
        prepare(source, target = fragment(kind = EpubRenderFragmentKind.MATH)).use { session ->
            assertTrue(document(session).contains("<mfrac>"))
            assertTrue(session.statistics().limitations.contains(NativeEpubOriginalPreviewLimitation.MATHML_SYSTEM_UNVERIFIED))
        }
    }

    @Test fun chapterOnlyAllowsOwnMainGetAndExactInitialFragment() {
        prepare(extras = mapOf("OPS/other.xhtml" to html.toByteArray())).use { session ->
            assertNotNull(session.resource(session.targetUrl, "GET", true))
            assertNotNull(session.resource(session.chapterUrl, "GET", true))
            assertNull(session.resource(session.chapterUrl, "GET", false))
            assertNull(session.resource(session.chapterUrl, "POST", true))
            assertNull(session.resource(session.chapterUrl + "#other", "GET", true))
            assertNull(session.resource(urls.url("OPS/other.xhtml"), "GET", false))
            assertNull(session.resource(urls.url("OPS/other.xhtml"), "GET", true))
            assertEquals(5, session.statistics().deniedRequests)
        }
    }

    @Test fun missingAndMismatchedResourceTypesAreDeniedWithSafeIssues() {
        prepare(extras = mapOf("OPS/fake.png" to html.toByteArray(), "OPS/a.js" to "bad()".toByteArray())).use { session ->
            assertNull(session.resource(urls.url("OPS/missing.png"), "GET", false))
            assertNull(session.resource(urls.url("OPS/fake.png"), "GET", false))
            assertNull(session.resource(urls.url("OPS/a.js"), "GET", false))
            assertTrue(session.statistics().issues.containsAll(setOf(NativeEpubOriginalPreviewIssue.ZIP_ENTRY,
                NativeEpubOriginalPreviewIssue.IMAGE_UNSUPPORTED, NativeEpubOriginalPreviewIssue.MIME)))
        }
    }

    @Test fun decodedImageDimensionsAreBoundedBeforeServing() {
        prepare(extras = mapOf("OPS/huge.png" to png(4096, 4096))).use { session ->
            assertNull(session.resource(urls.url("OPS/huge.png"), "GET", false))
            assertTrue(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.IMAGE_UNSUPPORTED))
        }
    }

    @Test fun unsupportedEncodingFailsClosed() {
        rejected(NativeEpubOriginalPreviewIssue.ENCODING) { strictUtf8(byteArrayOf(0xc3.toByte(), 0x28)) }
        assertEquals("utf8", strictUtf8("\uFEFFutf8".toByteArray()))
    }

    @Test fun zipPathsAndEntryCountAreBoundedBeforeChapterPreparation() {
        rejected(NativeEpubOriginalPreviewIssue.ZIP_ENTRY) {
            prepare(extras = mapOf("../escape.png" to png())).close()
        }
        rejected(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT) {
            prepare(extras = mapOf("a.css" to byteArrayOf()), limits = NativeEpubOriginalPreviewLimits(maxZipEntries = 1)).close()
        }
    }

    @Test fun chapterAndDomBudgetsFailRatherThanTruncate() {
        rejected(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT) {
            prepare(html.replace("cell", "a".repeat(1000)), limits = NativeEpubOriginalPreviewLimits(maxChapterBytes = 512)).close()
        }
        rejected(NativeEpubOriginalPreviewIssue.DOM_LIMIT) { prepare(limits = NativeEpubOriginalPreviewLimits(maxDomNodes = 8)).close() }
        rejected(NativeEpubOriginalPreviewIssue.DOM_LIMIT) {
            prepare(html.replace("cell", "<div>".repeat(8) + "x" + "</div>".repeat(8)), limits = NativeEpubOriginalPreviewLimits(maxDomDepth = 5)).close()
        }
    }

    @Test fun repeatedCacheHitsStillConsumeRequestBudgetWithoutRereadingZip() {
        prepare(limits = NativeEpubOriginalPreviewLimits(maxRequests = 2)).use { session ->
            val before = session.statistics()
            repeat(2) { assertNotNull(session.resource(session.chapterUrl, "GET", true)) }
            assertNull(session.resource(session.chapterUrl, "GET", true))
            assertEquals(before.bytesRead, session.statistics().bytesRead)
            assertEquals(before.cacheBytes, session.statistics().cacheBytes)
            assertTrue(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.REQUEST_LIMIT))
        }
    }

    @Test fun resourceItemByteAndTotalBudgetsAreEnforced() {
        prepare(extras = mapOf("OPS/a.css" to "td{}".toByteArray()), limits = NativeEpubOriginalPreviewLimits(maxResources = 1)).use { session ->
            assertNull(session.resource(urls.url("OPS/a.css"), "GET", false))
            assertTrue(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT))
        }
        prepare(extras = mapOf("OPS/a.css" to " ".repeat(513).toByteArray()), limits = NativeEpubOriginalPreviewLimits(maxResourceBytes = 512)).use { session ->
            assertNull(session.resource(urls.url("OPS/a.css"), "GET", false))
        }
        val limits = NativeEpubOriginalPreviewLimits(maxChapterBytes = 2048, maxResourceBytes = 2048, maxTotalBytes = 2048)
        prepare(extras = mapOf("OPS/a.css" to " ".repeat(1800).toByteArray()), limits = limits).use { session ->
            assertNull(session.resource(urls.url("OPS/a.css"), "GET", false))
            assertTrue(session.statistics().cacheBytes <= limits.maxTotalBytes)
            assertTrue(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT))
        }
    }

    @Test fun closeClearsOnlyOwnedCacheAndRefusesStaleRequests() {
        val session = prepare()
        assertTrue(session.statistics().cacheBytes > 0)
        session.close(); session.close()
        assertEquals(0L, session.statistics().cacheBytes)
        assertNull(session.resource(session.chapterUrl, "GET", true))
        assertTrue(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.CLOSED))
        assertFalse(session.statistics().toString().contains("cell"))
        assertFalse(OriginalPreviewResource(OriginalPreviewMime.HTML, html.toByteArray()).toString().contains("cell"))
    }

    @Test fun temporaryTargetAndResourceReadsNeverWriteTheSourceArchiveOrInputFragment() {
        val source = html.replace("<table>", "<table id=\"original\">")
        val file = archive(mapOf(chapter.path to source.toByteArray()))
        val original = file.readBytes()
        val target = fragment()
        OriginalPreviewSession.prepare(file, chapter, target, NativeEpubOriginalPreviewLimits(), urls).use { session ->
            assertTrue(document(session).contains(session.targetId))
            assertTrue(session.statistics().limitations.contains(NativeEpubOriginalPreviewLimitation.TARGET_ID_REPLACED))
        }
        assertArrayEquals(original, file.readBytes())
        assertEquals(listOf(4, 2), target.domPath)
        assertNull(target.html)
        assertEquals(0, target.start)
        assertEquals(4, target.end)
    }

    @Test fun duplicateZipNamesAreRejectedRatherThanResolveToAnotherEntry() {
        val file = archive(mapOf(chapter.path to html.toByteArray(), "a.css" to byteArrayOf(1), "b.css" to byteArrayOf(2)))
        val bytes = file.readBytes()
        val needle = "b.css".toByteArray()
        for (i in 0..bytes.size - needle.size) {
            if (needle.indices.all { bytes[i + it] == needle[it] }) bytes[i] = 'a'.code.toByte()
        }
        file.writeBytes(bytes)
        rejected(NativeEpubOriginalPreviewIssue.ZIP_ENTRY) {
            OriginalPreviewSession.prepare(file, chapter, fragment(), NativeEpubOriginalPreviewLimits(), urls).close()
        }
    }

    @Test fun transformedChapterAlsoObeysOutputBudget() {
        // Original XML fits; own CSP and highlight must never cause an unbounded cached output.
        rejected(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT) {
            prepare(limits = NativeEpubOriginalPreviewLimits(maxChapterBytes = 256)).close()
        }
    }

    @Test fun callerCannotIncreaseHardLimits() {
        try { NativeEpubOriginalPreviewLimits(maxRequests = 257); fail() } catch (_: IllegalArgumentException) { }
        try { NativeEpubOriginalPreviewLimits(maxImagePixels = 8_000_001); fail() } catch (_: IllegalArgumentException) { }
        try { NativeEpubOriginalPreviewLimits(timeoutMs = 30_001); fail() } catch (_: IllegalArgumentException) { }
    }
    @Test(timeout = 4000) fun megabyteCssIdentifiersWithoutFunctionsStayBoundedInlineAndLinked() {
        val css = "body{font-family:" + "a".repeat(1_000_000) + ";}"
        val inline = html.replace("</head>", "<style>$css</style></head>")
        prepare(inline).use { session ->
            assertTrue(document(session).contains("font-family:"))
            assertFalse(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.CSS_UNSUPPORTED))
        }
        prepare(extras = mapOf("OPS/a.css" to css.toByteArray())).use { session ->
            assertNotNull(session.resource(urls.url("OPS/a.css"), "GET", false))
            assertFalse(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.CSS_UNSUPPORTED))
        }
        prepare(extras = mapOf("OPS/a.css" to (css.dropLast(2) + "();}").toByteArray())).use { session ->
            assertEquals(0, session.resource(urls.url("OPS/a.css"), "GET", false)!!.bytes.size)
            assertTrue(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.CSS_UNSUPPORTED))
        }
    }

    @Test(timeout = 4000) fun longCssPreparationCooperativelyChecksCallerCancellation() {
        val source = html.replace("</head>", "<style>body{font-family:" + "a".repeat(1_000_000) + ";}</style></head>")
        var checks = 0
        try {
            OriginalPreviewSession.prepare(archive(mapOf(chapter.path to source.toByteArray())), chapter, fragment(),
                NativeEpubOriginalPreviewLimits(), urls, checkActive = {
                    if (++checks == 200) throw java.util.concurrent.CancellationException()
                }).close()
            fail("CSS preparation ignored caller cancellation")
        } catch (_: java.util.concurrent.CancellationException) {
            assertEquals(200, checks)
        }
    }

    @Test fun preparationDeadlineIncludesCooperativeInputWork() {
        rejected(NativeEpubOriginalPreviewIssue.TIMEOUT) {
            OriginalPreviewSession.prepare(archive(mapOf(chapter.path to html.toByteArray())), chapter, fragment(),
                NativeEpubOriginalPreviewLimits(timeoutMs = 100), urls,
                checkActive = { Thread.sleep(150) }).close()
        }
    }

    @Test(timeout = 4000) fun repeatedUnterminatedCommentPrefixesAreRejectedInBoundedWork() {
        val css = "/*a".repeat(333_333)
        prepare(extras = mapOf("OPS/a.css" to css.toByteArray())).use { session ->
            assertEquals(0, session.resource(urls.url("OPS/a.css"), "GET", false)!!.bytes.size)
            assertTrue(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.CSS_UNSUPPORTED))
        }
    }

    @Test(timeout = 4000) fun repeatedUnclosedUrlArgumentsAreRejectedInBoundedWork() {
        val css = "body{background:" + "url(".repeat(200_000) + ";}"
        prepare(extras = mapOf("OPS/a.css" to css.toByteArray())).use { session ->
            assertEquals(0, session.resource(urls.url("OPS/a.css"), "GET", false)!!.bytes.size)
            assertTrue(session.statistics().issues.contains(NativeEpubOriginalPreviewIssue.CSS_UNSUPPORTED))
        }
    }

}
