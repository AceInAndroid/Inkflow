package com.aceinandroid.inkflow.ui.reader

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.zIndex
import kotlin.coroutines.coroutineContext

internal const val READER_PAGE_TURN_DURATION_MS = 200

// Referential identity restarts the clock even when rapid turns revisit the same page pair.
internal class ReaderPageTurnRequest(
    val fromPage: Int,
    val toPage: Int,
    val animation: ReaderPageTurnAnimation,
) {
    val forward: Boolean get() = toPage > fromPage
    var acknowledged: Boolean = false
}

internal data class ReaderPageTurnAcknowledgement(val identity: Any, val token: Int, val page: Int)

internal class ReaderPageTurnHistory {
    var acknowledged: ReaderPageTurnAcknowledgement? = null
}

internal fun readerHardwarePageTurn(
    previous: ReaderPageTurnAcknowledgement?, identity: Any, token: Int, page: Int,
    animation: ReaderPageTurnAnimation,
): ReaderPageTurnRequest? = if (previous != null && previous.identity === identity &&
    previous.token != token && previous.page != page)
    ReaderPageTurnRequest(previous.page, page, animation) else null

internal fun readerPageTurnEligible(
    animation: ReaderPageTurnAnimation, eInk: Boolean, systemMotionEnabled: Boolean,
    hasSelection: Boolean, gesturesEnabled: Boolean,
): Boolean = animation != ReaderPageTurnAnimation.NONE && !eInk && systemMotionEnabled &&
    !hasSelection && gesturesEnabled

/** Accumulate taps received before the parent has recomposed its last acknowledged page. */
internal fun readerPageTurnTarget(currentPage: Int, pending: ReaderPageTurnRequest?, forward: Boolean): Int =
    (pending?.takeIf { currentPage == it.toPage || !it.acknowledged && currentPage == it.fromPage }?.toPage ?: currentPage) +
        if (forward) 1 else -1

/** Once shown, returning even to the original page is external cancellation, not a pending turn. */
internal fun readerPageTurnAfterCommit(
    pending: ReaderPageTurnRequest?, page: Int, animate: Boolean,
): ReaderPageTurnRequest? = pending?.let {
    if (page == it.toPage) {
        it.acknowledged = true
        it.takeIf { animate && it.fromPage != it.toPage }
    } else it.takeIf { !it.acknowledged && page == it.fromPage }
}

/** A pending intent alone cannot animate restoration, reflow, or an unrelated parent jump. */
internal fun readerPageTransitionForPage(pending: ReaderPageTurnRequest?, page: Int): ReaderPageTurnRequest? =
    pending?.takeIf { it.fromPage != it.toPage && it.toPage == page }

internal data class ReaderPageTransitionFrame(
    val outgoingX: Float, val incomingX: Float, val outgoingOnTop: Boolean,
    val outgoingClipRight: Float, val incomingClipRight: Float,
)

internal fun readerPageTransitionFrame(
    animation: ReaderPageTurnAnimation, forward: Boolean, progress: Float, width: Float,
): ReaderPageTransitionFrame {
    val p = progress.coerceIn(0f, 1f)
    return when (animation) {
        ReaderPageTurnAnimation.NONE -> ReaderPageTransitionFrame(0f, 0f, false, width, width)
        ReaderPageTurnAnimation.SLIDE -> {
            val direction = if (forward) 1f else -1f
            ReaderPageTransitionFrame(-direction * p * width, direction * (1f - p) * width, false, width, width)
        }
        ReaderPageTurnAnimation.COVER -> if (forward)
            ReaderPageTransitionFrame(0f, (1f - p) * width, false, (1f - p) * width, width)
        else ReaderPageTransitionFrame(p * width, 0f, true, width, p * width)
    }
}

/** Watches the platform setting as well as honoring Compose's duration scale in the effect. */
@Composable
internal fun rememberReaderPageMotionEnabled(): Boolean {
    val resolver = LocalContext.current.contentResolver
    fun read() = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    var enabled by remember(resolver) { mutableStateOf(read()) }
    DisposableEffect(resolver) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { enabled = read() }
        }
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, observer)
        enabled = read()
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    return enabled
}

/** Both slots use the existing real page renderer. Only the destination owns input/semantics. */
@Composable
internal fun ReaderPageTransition(
    turn: ReaderPageTurnRequest?, onFinished: () -> Unit,
    content: @Composable (outgoing: Boolean) -> Unit,
) {
    val progress = remember(turn) { Animatable(0f) }
    val finish by rememberUpdatedState(onFinished)
    LaunchedEffect(turn) {
        if (turn != null) {
            if (coroutineContext[MotionDurationScale]?.scaleFactor != 0f) {
                progress.animateTo(1f, tween(READER_PAGE_TURN_DURATION_MS, easing = LinearEasing))
            }
            finish()
        }
    }
    val outgoingOnTop = turn?.let { readerPageTransitionFrame(it.animation, it.forward, 0f, 0f).outgoingOnTop } == true
    // Clip the covered page instead of painting a synthetic paper surface. The caller's
    // real background (including wallpaper) stays visible through both page contents.
    Box(Modifier.fillMaxSize().clipToBounds()) {
        if (turn != null) key(turn) {
            Box(Modifier.fillMaxSize()
                .zIndex(if (outgoingOnTop) 1f else 0f)
                .clearAndSetSemantics {}
                .graphicsLayer {
                    translationX = readerPageTransitionFrame(turn.animation, turn.forward, progress.value, size.width).outgoingX
                }.drawWithContent {
                    val frame = readerPageTransitionFrame(turn.animation, turn.forward, progress.value, size.width)
                    clipRect(right = frame.outgoingClipRight) { this@drawWithContent.drawContent() }
                }) { content(true) }
        }
        // A stable call site keeps the destination's loaded images and renderer state alive
        // when the outgoing slot appears/disappears or a newer user turn cancels this one.
        key("current-page") {
            Box(Modifier.fillMaxSize().zIndex(0f).then(if (turn == null) Modifier else Modifier.graphicsLayer {
                translationX = readerPageTransitionFrame(turn.animation, turn.forward, progress.value, size.width).incomingX
            }.drawWithContent {
                val frame = readerPageTransitionFrame(turn.animation, turn.forward, progress.value, size.width)
                clipRect(right = frame.incomingClipRight) { this@drawWithContent.drawContent() }
            })) { content(false) }
        }
    }
}
