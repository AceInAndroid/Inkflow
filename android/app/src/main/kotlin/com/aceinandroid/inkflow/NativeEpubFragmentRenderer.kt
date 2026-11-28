package com.aceinandroid.inkflow

import androidx.core.graphics.createBitmap
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.http.SslError
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.ceil

sealed interface NativeEpubFragmentResult {
    /** Caller owns this bitmap and must release it when its presentation is no longer used. */
    class Success(val bitmap: Bitmap, val key: String, val cacheHit: Boolean) : NativeEpubFragmentResult
    class Unsupported(val reason: NativeEpubFragmentUnsupported) : NativeEpubFragmentResult
    class Failed(val reason: NativeEpubFragmentFailure) : NativeEpubFragmentResult
}

enum class NativeEpubFragmentFailure {
    TIMEOUT, HOST_UNAVAILABLE, BLOCKED_RESOURCE, NAVIGATION, WEBVIEW, RENDER_PROCESS,
    UNSTABLE_LAYOUT, EMPTY_BITMAP, RESOURCE_LIMIT,
}

/**
 * R6's renderer only, deliberately not wired into pagination. No source range, CFI, BookStore or AI
 * is read or written here. Callers must retain original text until Success, validate the complete
 * book/content/fragment/style/width identity on delivery, and discard stale bitmaps themselves.
 *
 * render() may be called from any dispatcher with a live Activity. External cancellation propagates
 * after Main-thread WebView teardown; a renderer-owned deadline becomes Failed(TIMEOUT). Only a
 * temporary offscreen child is attached to the Activity, never another reader or Activity.
 *
 * All WebView operations (including configuration, load, measurement, draw and destruction) run on
 * Dispatchers.Main. Policy/hash and PNG validation/codecs run on Default, filesystem work on IO.
 * Encoded caches have a global serial gate; returned bitmaps are never shared with the cache.
 */
class NativeEpubFragmentRenderer(private val limits: NativeEpubFragmentLimits = NativeEpubFragmentLimits()) {
    suspend fun render(activity: Activity, request: NativeEpubFragmentRequest): NativeEpubFragmentResult {
        var ownedBitmap: Bitmap? = null
        var delivered = false
        try {
            val result = withTimeout(limits.timeoutMs) {
                // Do not allocate a WebView or touch any disk for unsupported input (including Math).
                val density = withContext(Dispatchers.Main.immediate) { activity.resources.displayMetrics.density }
                val prepared = withContext(Dispatchers.Default) {
                    NativeEpubFragmentPolicy.prepare(request, density, limits)
                }
                if (prepared is NativeFragmentPreparation.Rejected) {
                    return@withTimeout NativeEpubFragmentResult.Unsupported(prepared.reason)
                }
                prepared as NativeFragmentPreparation.Ready
                serial.withLock {
                    val directory = withContext(Dispatchers.IO) {
                        File(activity.applicationContext.cacheDir, "native-epub-fragments")
                    }
                    val cache = NativeEpubFragmentDiskCache(directory, limits)
                    val encoded = withContext(Dispatchers.IO) { try { cache.read(prepared.key) } catch (_: IOException) { null } }
                    if (encoded != null) {
                        val cached = withContext(Dispatchers.Default) {
                            decode(encoded, request.widthPx)?.also { ownedBitmap = it }?.let { bitmap ->
                                if (hasInk(bitmap, request.style.backgroundArgb)) bitmap else { bitmap.recycle(); null }
                            }
                        }
                        if (cached != null) return@withLock NativeEpubFragmentResult.Success(cached, prepared.key, true)
                        withContext(Dispatchers.IO) { try { cache.remove(prepared.key) } catch (_: IOException) { /* Cache is optional. */ } }
                    }
                    val bitmap = draw(activity, prepared) { ownedBitmap = it }
                    withContext(Dispatchers.Default) {
                        if (!hasInk(bitmap, request.style.backgroundArgb)) throw RenderAbort(NativeEpubFragmentFailure.EMPTY_BITMAP)
                    }
                    val png = withContext(Dispatchers.Default) {
                        try {
                            NativeFragmentBoundedOutput(limits.maxCacheEntryBytes).use { output ->
                                if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) output.toByteArray() else null
                            }
                        } catch (_: NativeFragmentCacheBudgetExceeded) { null }
                    }
                    if (png != null) withContext(Dispatchers.IO) {
                        try { cache.write(prepared.key, png) } catch (_: IOException) { /* A cache write cannot hide readable content. */ }
                    }
                    NativeEpubFragmentResult.Success(bitmap, prepared.key, false)
                }
            }
            currentCoroutineContext().ensureActive()
            delivered = result is NativeEpubFragmentResult.Success
            return result
        } catch (_: TimeoutCancellationException) {
            // Do not turn an enclosing caller deadline into a renderer success/failure result.
            currentCoroutineContext().ensureActive()
            return NativeEpubFragmentResult.Failed(NativeEpubFragmentFailure.TIMEOUT)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (abort: RenderAbort) {
            return NativeEpubFragmentResult.Failed(abort.reason)
        } catch (_: OutOfMemoryError) {
            return NativeEpubFragmentResult.Failed(NativeEpubFragmentFailure.RESOURCE_LIMIT)
        } catch (_: Exception) {
            // No source, platform exception text, URL, headers or book identity leaves this boundary.
            return NativeEpubFragmentResult.Failed(NativeEpubFragmentFailure.WEBVIEW)
        } finally {
            if (!delivered) ownedBitmap?.recycle()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun draw(activity: Activity, prepared: NativeFragmentPreparation.Ready,
                             own: (Bitmap) -> Unit): Bitmap = withContext(Dispatchers.Main.immediate) {
        assertMain()
        if (activity.isFinishing || activity.isDestroyed) throw RenderAbort(NativeEpubFragmentFailure.HOST_UNAVAILABLE)
        val root = activity.window.decorView as? ViewGroup ?: throw RenderAbort(NativeEpubFragmentFailure.HOST_UNAVAILABLE)
        if (!root.isAttachedToWindow) throw RenderAbort(NativeEpubFragmentFailure.HOST_UNAVAILABLE)
        var web: FragmentWebView? = null
        var host: FrameLayout? = null
        val error = AtomicReference<NativeEpubFragmentFailure?>()
        val loaded = CompletableDeferred<Unit>()
        fun reject(reason: NativeEpubFragmentFailure) {
            error.compareAndSet(null, reason)
            loaded.completeExceptionally(RenderAbort(reason))
        }
        fun checkState() {
            error.get()?.let { throw RenderAbort(it) }
            if (activity.isFinishing || activity.isDestroyed || !root.isAttachedToWindow) {
                throw RenderAbort(NativeEpubFragmentFailure.HOST_UNAVAILABLE)
            }
        }
        try {
            val view = FragmentWebView(activity)
            web = view // Own it before configuration can throw.
            view.visibility = View.VISIBLE
            view.setBackgroundColor(prepared.request.style.backgroundArgb)
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            view.isFocusable = false
            view.isFocusableInTouchMode = false
            view.isClickable = false
            view.isLongClickable = false
            view.isVerticalScrollBarEnabled = false
            view.isHorizontalScrollBarEnabled = false
            view.overScrollMode = View.OVER_SCROLL_NEVER
            view.settings.apply {
                javaScriptEnabled = false
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                allowFileAccess = false
                allowContentAccess = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
                domStorageEnabled = false
                databaseEnabled = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                blockNetworkLoads = true
                blockNetworkImage = true
                loadsImagesAutomatically = false
                cacheMode = WebSettings.LOAD_NO_CACHE
                saveFormData = false
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                textZoom = 100
                useWideViewPort = true
                loadWithOverviewMode = false
                offscreenPreRaster = true
            }
            // No bridge is ever installed; also remove historical platform-provided interfaces.
            listOf("searchBoxJavaBridge_", "accessibility", "accessibilityTraversal").forEach(view::removeJavascriptInterface)
            view.webViewClient = object : WebViewClient() {
                // Some WebView versions surface loadDataWithBaseURL's own data: carrier
                // through interception. Serve only an exact copy of our generated document;
                // never return null and let an arbitrary resource use the default loader.
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse {
                    if (request?.isForMainFrame == true && nativeFragmentOwnDocument(request.url.toString(), prepared.document)) {
                        return ownDocumentResponse(prepared.document)
                    }
                    reject(NativeEpubFragmentFailure.BLOCKED_RESOURCE)
                    return emptyResponse()
                }
                override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse {
                    if (nativeFragmentOwnDocument(url, prepared.document)) return ownDocumentResponse(prepared.document)
                    reject(NativeEpubFragmentFailure.BLOCKED_RESOURCE)
                    return emptyResponse()
                }
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    reject(NativeEpubFragmentFailure.NAVIGATION)
                    return true
                }
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    reject(NativeEpubFragmentFailure.NAVIGATION)
                    return true
                }
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (url != ORIGIN) reject(NativeEpubFragmentFailure.NAVIGATION)
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url != ORIGIN) reject(NativeEpubFragmentFailure.NAVIGATION) else loaded.complete(Unit)
                }
                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    reject(NativeEpubFragmentFailure.WEBVIEW)
                }
                override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                    reject(NativeEpubFragmentFailure.WEBVIEW)
                }
                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    handler?.cancel()
                    reject(NativeEpubFragmentFailure.BLOCKED_RESOURCE)
                }
                override fun onReceivedHttpAuthRequest(view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?) {
                    handler?.cancel()
                    reject(NativeEpubFragmentFailure.BLOCKED_RESOURCE)
                }
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    reject(NativeEpubFragmentFailure.RENDER_PROCESS)
                    return true
                }
            }
            view.setDownloadListener { _, _, _, _, _ -> reject(NativeEpubFragmentFailure.BLOCKED_RESOURCE) }
            val width = prepared.request.widthPx
            val holder = FrameLayout(activity).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                isFocusable = false
                // Attached and VISIBLE for WebView visual-state readiness, entirely outside reader UI.
                visibility = View.VISIBLE
                translationX = (maxOf(root.width, 1) + width + 1).toFloat()
                addView(view, FrameLayout.LayoutParams(width, 1))
            }
            host = holder
            root.addView(holder, ViewGroup.LayoutParams(width, 1))
            fun layout(height: Int) {
                assertMain()
                holder.layoutParams = holder.layoutParams.apply { this.width = width; this.height = height }
                view.layoutParams = view.layoutParams.apply { this.width = width; this.height = height }
                holder.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                holder.layout(0, 0, width, height)
            }
            layout(1)
            currentCoroutineContext().ensureActive()
            // All bytes are locally generated; this URL is only a non-file origin, never a fetch.
            view.loadDataWithBaseURL(ORIGIN, prepared.document, "text/html", "UTF-8", ORIGIN)
            loaded.await()
            checkState()
            view.visualFence(1)
            checkState()
            var height = view.documentHeight()
            var stablePasses = 0
            var attempts = 0
            // contentHeight notifications can lag the first visual-state callback,
            // especially while platform fallback fonts settle. Require two equal
            // measurements after actual layouts, with a hard iteration/deadline bound.
            while (stablePasses < 2 && attempts < 6) {
                if (!validSize(width, height) || view.horizontalRange() > width + 1) {
                    throw RenderAbort(NativeEpubFragmentFailure.RESOURCE_LIMIT)
                }
                layout(height)
                view.invalidate()
                view.visualFence(2L + attempts)
                checkState()
                val measuredHeight = view.documentHeight()
                stablePasses = if (kotlin.math.abs(measuredHeight - height) <= 1) stablePasses + 1 else 0
                height = measuredHeight
                attempts++
            }
            if (stablePasses < 2 || !validSize(width, height) || view.horizontalRange() > width + 1) {
                throw RenderAbort(NativeEpubFragmentFailure.UNSTABLE_LAYOUT)
            }
            currentCoroutineContext().ensureActive()
            val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
            own(bitmap) // Teardown/cancellation owns it even if a later dispatch cannot deliver it.
            bitmap.eraseColor(prepared.request.style.backgroundArgb)
            view.draw(Canvas(bitmap))
            checkState()
            bitmap
        } finally {
            // Never pause global WebView timers or clear cookies/caches belonging to other readers.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                assertMain()
                try { web?.stopLoading() } finally {
                    try { (web?.parent as? ViewGroup)?.removeView(web) } finally {
                        try { (host?.parent as? ViewGroup)?.removeView(host) } finally {
                            try { web?.removeAllViews() } finally { web?.destroy() }
                        }
                    }
                }
            }
        }
    }

    private fun validSize(width: Int, height: Int) = width in 32..limits.maxWidthPx &&
        height in 2..limits.maxHeightPx && width.toLong() * height <= limits.maxPixels

    private suspend fun decode(bytes: ByteArray, width: Int): Bitmap? {
        // Never hand another image codec untrusted disk bytes or allocate before checking bounds.
        if (bytes.size < 8 || !bytes.copyOfRange(0, 8).contentEquals(PNG)) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth != width || !validSize(bounds.outWidth, bounds.outHeight) || bounds.outMimeType != "image/png") return null
        currentCoroutineContext().ensureActive()
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    }

    private suspend fun hasInk(bitmap: Bitmap, background: Int): Boolean {
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            currentCoroutineContext().ensureActive()
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            if (row.any { it != background }) return true
        }
        return false
    }

    private class RenderAbort(val reason: NativeEpubFragmentFailure) : Exception()
    private class FragmentWebView(activity: Activity) : WebView(activity) {
        fun horizontalRange(): Int { assertMain(); return computeHorizontalScrollRange() }
        fun documentHeight(): Int { assertMain(); return ceil(contentHeight.toDouble() * scale).toInt() }
        suspend fun visualFence(id: Long) = suspendCancellableCoroutine { continuation ->
            assertMain()
            // WebView reference: a VISIBLE view must remain attached for the first frame guarantee.
            // offscreenPreRaster is enabled; neither GONE, INVISIBLE nor alpha=0 is used as a shortcut.
            if (!isAttachedToWindow || !isShown || windowVisibility != View.VISIBLE) {
                throw RenderAbort(NativeEpubFragmentFailure.HOST_UNAVAILABLE)
            }
            postVisualStateCallback(id, object : VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    assertMain()
                    if (continuation.isActive) continuation.resume(Unit)
                }
            })
        }
    }
    private companion object {
        val serial = Mutex()
        const val ORIGIN = "https://epub-fragment.invalid/"
        val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        fun assertMain() { check(Looper.myLooper() == Looper.getMainLooper()) }
        fun ownDocumentResponse(document: String) = WebResourceResponse("text/html", "UTF-8",
            java.io.ByteArrayInputStream(document.toByteArray(Charsets.UTF_8)))
        fun emptyResponse() = WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }
}
