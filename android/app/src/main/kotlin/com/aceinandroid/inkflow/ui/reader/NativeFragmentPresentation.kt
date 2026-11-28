package com.aceinandroid.inkflow.ui.reader

import android.graphics.Bitmap
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import com.aceinandroid.inkflow.EpubImage
import com.aceinandroid.inkflow.EpubRenderFragment
import com.aceinandroid.inkflow.EpubText
import com.aceinandroid.inkflow.NativeEpubFragmentFont
import com.aceinandroid.inkflow.NativeEpubFragmentRenderer
import com.aceinandroid.inkflow.NativeEpubFragmentRequest
import com.aceinandroid.inkflow.NativeEpubFragmentResult
import com.aceinandroid.inkflow.NativeEpubFragmentStyle
import com.aceinandroid.inkflow.ReaderAppearance
import com.aceinandroid.inkflow.ReaderFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest

internal data class NativeInlineFragment(
    val source: EpubRenderFragment,
    val bitmap: Bitmap,
    val key: String,
) {
    val image = EpubImage(source.start, "inkflow-fragment:$key", "", bitmap.width, bitmap.height)
}

private data class FragmentPresentationRequest(
    val source: EpubText?, val paragraphs: List<Pair<Int, Int>>, val identity: String,
    val width: Int, val density: Float, val fontScale: Float, val appearance: ReaderAppearance,
)
private data class FragmentPresentationDelivery(
    val request: FragmentPresentationRequest, val fragments: List<NativeInlineFragment>,
)

/** A failed/late render never hides source text. Deliver a bounded chapter batch atomically. */
@Composable
internal fun rememberNativeInlineFragments(
    source: EpubText?, annotated: AnnotatedString, sourceIdentity: String,
    widthPx: Int, appearance: ReaderAppearance,
): List<NativeInlineFragment> {
    val activity = LocalActivity.current
    val density = LocalDensity.current
    val request = remember(source, annotated.paragraphStyles, sourceIdentity, widthPx, density, appearance) {
        FragmentPresentationRequest(source, annotated.paragraphStyles.map { it.start to it.end }, sourceIdentity,
            widthPx, density.density, density.fontScale, appearance)
    }
    var delivery by remember { mutableStateOf<FragmentPresentationDelivery?>(null) }
    LaunchedEffect(request, activity) {
        val input = request.source
        // The outgoing layout owns its own immutable visual delivery. Clearing the producer's
        // reference here cannot blank that layout and releases stale pixels after it is replaced.
        delivery = null
        // The local renderer uses platform fonts. Imported or independently selected script
        // fonts keep canonical text until that exact font can be supplied safely to WebView.
        if (input == null || activity == null || appearance.customFontId != null ||
            appearance.cjkFont != null || appearance.latinFont != null) return@LaunchedEffect
        val candidates = withContext(Dispatchers.Default) {
            nativeFragmentInlineCandidates(input, request.paragraphs.flatMap { listOf(it.first, it.second) }.toSet())
        }
        if (candidates.isEmpty()) return@LaunchedEffect
        val contentHash = withContext(Dispatchers.Default) {
            MessageDigest.getInstance("SHA-256").digest(input.text.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
        val style = NativeEpubFragmentStyle(
            backgroundArgb = appearance.background.toArgb(), foregroundArgb = appearance.foreground.toArgb(),
            borderArgb = appearance.foreground.toArgb(), fontSizePx = appearance.fontSize * request.density,
            fontScale = request.fontScale, lineHeight = appearance.lineSpacing,
            font = when (appearance.font) {
                ReaderFont.SYSTEM -> NativeEpubFragmentFont.SANS_SERIF
                ReaderFont.SERIF -> NativeEpubFragmentFont.SERIF
                ReaderFont.MONOSPACE -> NativeEpubFragmentFont.MONOSPACE
            },
        )
        val renderer = NativeEpubFragmentRenderer()
        val rendered = mutableListOf<NativeInlineFragment>()
        var pixels = 0L
        var published = false
        try {
            for (fragment in candidates) {
                currentCoroutineContext().ensureActive()
                val result = renderer.render(activity, NativeEpubFragmentRequest(contentHash,
                    "${request.identity}:${nativeFragmentIdentity(fragment)}", fragment.html!!, request.width, style))
                if (result is NativeEpubFragmentResult.Success) {
                    val count = result.bitmap.width.toLong() * result.bitmap.height
                    if (pixels + count <= 8_000_000) {
                        rendered += NativeInlineFragment(fragment, result.bitmap, result.key)
                        pixels += count
                    } else result.bitmap.recycle()
                }
            }
            currentCoroutineContext().ensureActive()
            delivery = FragmentPresentationDelivery(request, rendered.toList())
            published = true
        } finally {
            if (!published) rendered.forEach { it.bitmap.recycle() }
            // Published bitmaps follow Compose references and GC rather than eager recycle:
            // an outgoing page may still be finishing its draw after geometry changes.
        }
    }
    return delivery?.takeIf { it.request == request }?.fragments.orEmpty()
}
