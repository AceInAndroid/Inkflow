package com.aceinandroid.inkflow.ui.reader

import com.aceinandroid.inkflow.Chapter
import com.aceinandroid.inkflow.EpubRenderFragment
import com.aceinandroid.inkflow.EpubRenderFragmentKind
import com.aceinandroid.inkflow.EpubText

/** Presentation eligibility only; the immutable canonical text remains the selection/CFI source. */
internal fun nativeFragmentInlineCandidates(
    source: EpubText,
    paragraphBoundaries: Set<Int> = emptySet(),
): List<EpubRenderFragment> {
    val text = source.text
    return source.renderFragments.filter { fragment ->
        val start = fragment.start
        val end = fragment.end
        fragment.kind == EpubRenderFragmentKind.TABLE && fragment.html != null &&
            fragment.limitations.isEmpty() && start >= 0 && end in (start + 1)..text.length &&
            // A Compose placeholder must occupy one original paragraph, with no interior
            // paragraph-style boundary. Never collapse separators to force it to fit.
            text.substring(start, end).none { it == '\n' || it == '\r' || it == '\u2028' || it == '\u2029' } &&
            paragraphBoundaries.none { it > start && it < end } &&
            (start == 0 || text[start - 1] == '\n') &&
            (end == text.length || text[end] == '\n') &&
            source.images.none { it.offset in start until end } &&
            source.renderFragments.none { other -> other !== fragment &&
                other.start < end && other.end > start }
    }.take(8) // Bound per-chapter WebView work even for many tiny tables.
}

/** Original UTF-16 endpoints survive successful rendering and later layout/cache reflow. */
internal fun nativeFragmentIdentity(fragment: EpubRenderFragment): String =
    "${fragment.domPath.joinToString("/")}:${fragment.start}:${fragment.end}"

/** A preview must use chapter identity and fragment metadata from the same loaded source. */
internal data class NativeOriginalPreviewSource(val chapter: Chapter, val fragments: List<EpubRenderFragment>)

internal fun nativeOriginalPreviewSource(
    chapters: List<Chapter>, position: Int, loadedChapter: Int, readable: EpubText?,
): NativeOriginalPreviewSource? {
    if (position != loadedChapter || readable == null || readable.renderFragments.isEmpty()) return null
    val chapter = chapters.getOrNull(position) ?: return null
    return NativeOriginalPreviewSource(chapter, readable.renderFragments.toList())
}
