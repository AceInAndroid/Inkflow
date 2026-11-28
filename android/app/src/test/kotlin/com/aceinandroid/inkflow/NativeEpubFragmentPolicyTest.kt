package com.aceinandroid.inkflow

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NativeEpubFragmentPolicyTest {
    @org.junit.Test fun onlyTheExactGeneratedHtmlCarrierCanBeServed() {
        val document = "<html><body>中+文 &amp; safe</body></html>"
        org.junit.Assert.assertTrue(nativeFragmentOwnDocument("data:text/html;charset=utf-8;base64,", document))
        val encoded = java.util.Base64.getEncoder().encodeToString(document.toByteArray(Charsets.UTF_8))
        org.junit.Assert.assertTrue(nativeFragmentOwnDocument("data:text/html;charset=utf-8;base64,$encoded", document))
        org.junit.Assert.assertTrue(nativeFragmentOwnDocument("data:text/html; charset=UTF-8; base64," + encoded.chunked(12).joinToString("\n"), document))
        val percent = java.net.URLEncoder.encode(document, "UTF-8").replace("+", "%20")
        org.junit.Assert.assertTrue(nativeFragmentOwnDocument("data:text/html;charset=utf-8,$percent", document))
        listOf(null, "https://epub-fragment.invalid/", "data:text/plain,$percent", "data:text/html;base64,broken!",
            "data:text/html;base64,$encoded?changed", "data:text/html,<script>bad</script>")
            .forEach { org.junit.Assert.assertFalse(nativeFragmentOwnDocument(it, document)) }
        org.junit.Assert.assertFalse(nativeFragmentOwnDocument("data:text/html;charset=utf-8;base64,$encoded", document + "extra"))
    }

    @get:Rule val temporary = TemporaryFolder()
    private val content = "a".repeat(64)
    private val simple = "<table><tr><th>甲 &amp; A</th><th>B</th></tr><tr><td>42</td><td><em>乙</em></td></tr></table>"
    private fun request(html: String = simple, width: Int = 480, style: NativeEpubFragmentStyle = NativeEpubFragmentStyle(),
                        hash: String = content, id: String = "chapter:3:100:160", kind: NativeEpubFragmentKind = NativeEpubFragmentKind.TABLE) =
        NativeEpubFragmentRequest(hash, id, html, width, style, kind)
    private fun prepare(request: NativeEpubFragmentRequest = request(), density: Float = 2f,
                        limits: NativeEpubFragmentLimits = NativeEpubFragmentLimits()) = NativeEpubFragmentPolicy.prepare(request, density, limits)
    private fun ready(request: NativeEpubFragmentRequest = request(), density: Float = 2f) =
        prepare(request, density) as NativeFragmentPreparation.Ready
    private fun rejected(html: String, limits: NativeEpubFragmentLimits = NativeEpubFragmentLimits()) {
        assertTrue(prepare(request(html), limits = limits) is NativeFragmentPreparation.Rejected)
    }

    @Test fun acceptsOnlyTextTableAndBuildsItsOwnStyleAndCsp() {
        val result = ready()
        assertTrue(result.document.contains("甲 &amp; A"))
        assertTrue(result.document.contains("<em>乙</em>"))
        assertTrue(result.document.contains("Content-Security-Policy"))
        assertTrue(result.document.contains("default-src 'none'"))
        assertTrue(result.document.contains("width:240.000000px"))
        assertTrue(result.document.contains("font-size:10.000000px"))
        assertFalse(result.document.contains("<script"))
        assertTrue(result.key.matches(Regex("[0-9a-f]{64}")))
        assertEquals("NativeEpubFragmentRequest(redacted)", request().toString())
    }

    @Test fun mathIsExplicitlyUnsupportedWithoutTryingToRenderIt() {
        val result = prepare(request("<math><mi>x</mi></math>", kind = NativeEpubFragmentKind.MATH)) as NativeFragmentPreparation.Rejected
        assertEquals(NativeEpubFragmentUnsupported.MATH, result.reason)
        rejected("<table><tr><td><math><mi>x</mi></math></td></tr></table>")
    }

    @Test fun scriptsResourcesAndAllUrlFormsAreRejectedNotSilentlyStripped() {
        val contents = listOf("<script>alert(1)</script>", "<img src='https://example.invalid/x'>", "<iframe src='about:blank'/>",
            "<svg><text>x</text></svg>", "<object data='file:///x'/>", "<video src='content://x'/>",
            "<a href='javascript:alert(1)'>x</a>", "<a href='data:text/html,x'>x</a>",
            "<link rel='stylesheet' href='//example.invalid/a.css'/>", "<style>@import url(https://example.invalid/x);</style>",
            "<input value='x'/>", "<!-- x -->", "<![CDATA[<script>x</script>]]>")
        contents.forEach { rejected("<table><tr><td>$it</td></tr></table>") }
    }

    @Test fun attributeWhitelistRejectsEventsCssAndUnknownAttributesEverywhere() {
        for (attribute in listOf("onclick='x'", "style='color:red'", "style='background:url(file:///x)'", "class='x'", "id='x'",
            "background='https://example.invalid/x'", "src='x'", "href='x'", "xmlns='x'", "data-url='x'", "dir='rtl'")) {
            rejected("<table><tr><td $attribute>x</td></tr></table>")
        }
        rejected("<table align='left'><tr><td>x</td></tr></table>")
        rejected("<table><tr><td><span rowspan='2'>x</span></td></tr></table>")
    }

    @Test fun safelyEscapesEntityDecodedMarkupAndKeepsLiteralUrlTextInert() {
        val result = ready(request("<table><tr><td>&lt;img src=&quot;file:///secret&quot;&gt; https://example.invalid</td></tr></table>"))
        assertTrue(result.document.contains("&lt;img src=&quot;file:///secret&quot;&gt;"))
        assertFalse(result.document.contains("<img"))
    }

    @Test fun rejectsExtraRootsDtdNamespacesNestedTablesAndNonCellContent() {
        listOf("$simple<script>x</script>", "$simple text", "$simple$simple", "<!DOCTYPE table SYSTEM 'https://example.invalid/x'>$simple",
            "<x:table><tr><td>x</td></tr></x:table>", "<table><tr><td>$simple</td></tr></table>",
            "<table><tr><td><p>block</p></td></tr></table>", "<table><tr>lost<td>x</td></tr></table>",
            "<table>lost<tr><td>x</td></tr></table>").forEach { rejected(it) }
    }

    @Test fun allowsBoundedRectangularSpansAndControlledAlignment() {
        val result = ready(request("<table><caption>Title</caption><tbody><tr><th scope='col' align='right' colspan='2'>AB</th></tr>" +
            "<tr><td rowspan='2'>A</td><td>B</td></tr><tr><td>C</td></tr></tbody></table>"))
        assertTrue(result.document.contains("class=\"a-right\""))
        assertTrue(result.document.contains("rowspan=\"2\""))
        assertTrue(result.document.contains("scope=\"col\""))
    }

    @Test fun rejectsRaggedGridsCollisionsDanglingAndCrossGroupRowspans() {
        listOf("<table><tr><td>A</td><td>B</td></tr><tr><td>C</td></tr></table>",
            "<table><tr><td rowspan='2'>A</td></tr></table>",
            "<table><tr><td>A</td><td rowspan='2'>B</td></tr><tr><td colspan='2'>C</td></tr></table>",
            "<table><thead><tr><td rowspan='2'>A</td></tr></thead><tbody><tr><td>B</td></tr></tbody></table>",
            "<table><thead><tr><td>A</td></tr></thead><tr><td>B</td></tr></table>",
            "<table><tr><td colspan='999999'>A</td></tr></table>", "<table><tr><td rowspan='0'>A</td></tr></table>").forEach { rejected(it) }
    }

    @Test fun rejectsImplicitlyClosedOrMismatchedMarkup() {
        listOf("<table><tr><td>x", "<table><tr><td>x</tr></table>",
            "<table><tr><td><b>x</td></b></tr></table>", "<table><tr><td>x</td></tr>").forEach { rejected(it) }
    }

    @Test fun enforcesIndependentRowsColumnsAndCellCountBudgets() {
        rejected("<table>" + "<tr><td>x</td></tr>".repeat(3) + "</table>", NativeEpubFragmentLimits(maxRows = 2))
        rejected("<table><tr>" + "<td>x</td>".repeat(3) + "</tr></table>", NativeEpubFragmentLimits(maxColumns = 2))
        rejected("<table><tr><td>A</td><td>B</td></tr><tr><td>C</td><td>D</td></tr></table>", NativeEpubFragmentLimits(maxCells = 3))
        // Expanded colspan, rather than the number of cell elements, sets the column budget.
        rejected("<table><tr><td colspan='3'>A</td></tr></table>", NativeEpubFragmentLimits(maxColumns = 2))
    }

    @Test fun enforcesHtmlNodeDepthAndCellTextBudgets() {
        rejected(simple, NativeEpubFragmentLimits(maxHtmlChars = 30))
        rejected("<table><tr><td>" + "<span>".repeat(18) + "x" + "</span>".repeat(18) + "</td></tr></table>")
        rejected("<table><tr><td>" + "<b>x</b>".repeat(520) + "</td></tr></table>")
        rejected("<table><tr><td>" + "x".repeat(4_097) + "</td></tr></table>")
        rejected("<table><tr><td> </td></tr></table>")
        rejected("<table></table>")
    }

    @Test fun invalidDimensionsStyleAndIdentityFailBeforeWebView() {
        val styles = listOf(NativeEpubFragmentStyle(fontSizePx = Float.NaN), NativeEpubFragmentStyle(fontScale = Float.POSITIVE_INFINITY),
            NativeEpubFragmentStyle(lineHeight = 0f), NativeEpubFragmentStyle(backgroundArgb = 0),
            NativeEpubFragmentStyle(foregroundArgb = NativeEpubFragmentStyle().backgroundArgb))
        styles.forEach { assertTrue(prepare(request(style = it)) is NativeFragmentPreparation.Rejected) }
        listOf(0, 31, 2_049, Int.MAX_VALUE).forEach { assertTrue(prepare(request(width = it)) is NativeFragmentPreparation.Rejected) }
        assertTrue(prepare(request(hash = "not-a-content-hash")) is NativeFragmentPreparation.Rejected)
        assertTrue(prepare(request(id = "")) is NativeFragmentPreparation.Rejected)
        assertTrue(prepare(density = Float.NaN) is NativeFragmentPreparation.Rejected)
    }

    @Test fun keyInvalidatesForEveryDeliveryAndLayoutIdentity() {
        val base = ready().key
        val changes = listOf(request(hash = "b".repeat(64)), request(id = "other-fragment"), request(html = simple.replace("42", "43")),
            request(width = 481), request(style = NativeEpubFragmentStyle(backgroundArgb = 0xffeeeeee.toInt())),
            request(style = NativeEpubFragmentStyle(foregroundArgb = 0xff111111.toInt())),
            request(style = NativeEpubFragmentStyle(borderArgb = 0xff777777.toInt())),
            request(style = NativeEpubFragmentStyle(font = NativeEpubFragmentFont.MONOSPACE)),
            request(style = NativeEpubFragmentStyle(fontSizePx = 21f)), request(style = NativeEpubFragmentStyle(fontScale = 1.1f)),
            request(style = NativeEpubFragmentStyle(lineHeight = 1.6f)))
        changes.forEach { assertNotEquals(base, ready(it).key) }
        assertNotEquals(base, ready(density = 3f).key)
        assertEquals(base, ready().key)
        assertEquals(base, ready(request(hash = content.uppercase())).key)
        assertFalse(base.contains("chapter"))
    }

    @Test fun policyDoesNotAlterExistingCanonicalTextOrCfiMappings() {
        val chapter = EpubText.fromHtml("<html><body><p>Before</p>$simple<p>After</p></body></html>")
        val before = chapter.text
        val offset = before.indexOf("42")
        assertTrue(offset >= 0)
        val cfi = chapter.cfiAt("epubcfi(/6/2)", offset)
        ready()
        assertEquals(before, chapter.text)
        assertEquals(offset, chapter.offsetForCfi(cfi!!))
        assertEquals(cfi, chapter.cfiAt("epubcfi(/6/2)", offset))
    }

    @Test fun boundedCacheRoundTripsRejectsCorruptionAndDoesNotTouchUnownedFiles() {
        val directory = temporary.newFolder()
        val cache = NativeEpubFragmentDiskCache(directory, NativeEpubFragmentLimits())
        val key = ready().key
        val bytes = byteArrayOf(1, 2, 3, 4)
        cache.write(key, bytes)
        assertArrayEquals(bytes, cache.read(key))
        val file = File(directory, "$key.pngc")
        val record = file.readBytes()
        record[record.lastIndex] = 5
        file.writeBytes(record)
        assertNull(cache.read(key))
        assertFalse(file.exists())
        val foreign = File(directory, "other-library.png").apply { writeText("keep") }
        cache.write(key, bytes)
        cache.remove(key)
        assertEquals("keep", foreign.readText())
    }

    @Test fun cacheCapsBytesEntriesAndOversizedIndividualRecords() {
        val directory = temporary.newFolder()
        val limits = NativeEpubFragmentLimits(maxCacheBytes = 100, maxCacheEntryBytes = 60, maxCacheEntries = 2)
        val cache = NativeEpubFragmentDiskCache(directory, limits)
        for (n in 1..5) cache.write(sha256(byteArrayOf(n.toByte())), ByteArray(10) { n.toByte() })
        assertTrue(directory.listFiles()!!.sumOf { it.length() } <= 100)
        assertEquals(2, directory.listFiles()!!.size)
        val oversized = sha256(byteArrayOf(99))
        cache.write(oversized, ByteArray(61))
        assertNull(cache.read(oversized))
        File(directory, "$oversized.pngc").writeBytes(ByteArray(94))
        assertNull(cache.read(oversized))
    }

    @Test fun cacheRejectsTraversalAndEncoderCannotGrowBeyondBudget() {
        val cache = NativeEpubFragmentDiskCache(temporary.newFolder(), NativeEpubFragmentLimits())
        try { cache.read("../private"); fail("Expected invalid key") } catch (_: IllegalArgumentException) { }
        val output = NativeFragmentBoundedOutput(4)
        output.write(byteArrayOf(1, 2, 3, 4))
        try { output.write(5); fail("Expected bounded encoder") } catch (_: NativeFragmentCacheBudgetExceeded) { }
        assertEquals(4, output.size())
    }
}
