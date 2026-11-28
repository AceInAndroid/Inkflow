package com.aceinandroid.inkflow.ui.reader

/** Native anchors are kept in the existing bookmark CFI field; EPUB keeps its canonical CFI. */
internal fun readerBookmarkAnchor(format: String, chapter: Int, offset: Int, epubCfi: String): String? {
    if (chapter < 0 || offset < 0) return null
    return when (format) {
        "epub" -> epubCfi.takeIf { it.startsWith("epubcfi(") && it.endsWith(")") }
        "pdf" -> "native:page:$chapter:0"
        else -> "native:chapter:$chapter:$offset"
    }
}

internal data class NativeBookmarkTarget(val chapter: Int, val offset: Int)

internal fun nativeBookmarkTarget(anchor: String, format: String, total: Int): NativeBookmarkTarget? {
    val match = Regex("native:(chapter|page):([0-9]+):([0-9]+)").matchEntire(anchor) ?: return null
    if ((match.groupValues[1] == "page") != (format == "pdf")) return null
    val chapter = match.groupValues[2].toIntOrNull()?.takeIf { it in 0 until total } ?: return null
    val offset = match.groupValues[3].toIntOrNull() ?: return null
    return NativeBookmarkTarget(chapter, offset)
}
