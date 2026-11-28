package com.aceinandroid.inkflow

import android.app.Activity
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.ClientCertRequest
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream
import java.io.File

sealed interface NativeEpubOriginalPreviewResult {
    /** Prepared only. Attach controller.view in a Dialog; observe state for actual loading/errors. */
    class Created(val controller: NativeEpubOriginalPreviewController) : NativeEpubOriginalPreviewResult
    class Failed(val reason: NativeEpubOriginalPreviewIssue) : NativeEpubOriginalPreviewResult
}

/** VISUAL_READY is a visible-view fence, not pixel/target/fidelity or MathML verification.
 * Subresource denials remain observable in statistics even after the document reaches this phase. */
enum class NativeEpubOriginalPreviewPhase { PREPARED, LOADING, DOCUMENT_LOADED, VISUAL_READY, FAILED, CLOSED }

data class NativeEpubOriginalPreviewState(
    val phase: NativeEpubOriginalPreviewPhase,
    val statistics: NativeEpubOriginalPreviewStatistics,
    val failure: NativeEpubOriginalPreviewIssue? = null,
)

/**
 * Independent temporary preview, never a reader engine or a persisted navigation action.
 * May be called from any dispatcher. ZIP/parse/rewriting/cache happen on IO; every WebView operation
 * happens on Main. No BookStore, preferences, canonical text, CFI, model, permission or network API.
 * The caller owns the returned controller: attach its view once and call close() or dispose() on
 * Dialog disposal, including when a Created result becomes stale before attachment.
 * Cancellation propagates after owned resources close. A module deadline returns Failed(TIMEOUT).
 */
suspend fun createNativeEpubOriginalPreview(
    activity: Activity,
    file: File,
    chapter: Chapter,
    fragment: EpubRenderFragment,
    limits: NativeEpubOriginalPreviewLimits = NativeEpubOriginalPreviewLimits(),
): NativeEpubOriginalPreviewResult {
    var session: OriginalPreviewSession? = null
    var controller: NativeEpubOriginalPreviewController? = null
    var delivered = false
    try {
        val result = withTimeout(limits.timeoutMs) {
            val prepared = withContext(Dispatchers.IO) {
                val preparationContext = currentCoroutineContext()
                OriginalPreviewSession.prepare(file, chapter, fragment, limits,
                    checkActive = { preparationContext.ensureActive() }).also {
                    session = it
                    currentCoroutineContext().ensureActive()
                }
            }
            val statistics = withContext(Dispatchers.IO) { prepared.statistics() }
            withContext(Dispatchers.Main.immediate) {
                requireMain()
                if (activity.isFinishing || activity.isDestroyed) throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.HOST_UNAVAILABLE)
                NativeEpubOriginalPreviewController(activity, prepared, statistics, limits).also { controller = it }
            }
        }
        delivered = true
        return NativeEpubOriginalPreviewResult.Created(result)
    } catch (_: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive() // An external deadline remains caller cancellation.
        return NativeEpubOriginalPreviewResult.Failed(NativeEpubOriginalPreviewIssue.TIMEOUT)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (abort: OriginalPreviewAbort) {
        return NativeEpubOriginalPreviewResult.Failed(abort.reason)
    } catch (_: OutOfMemoryError) {
        return NativeEpubOriginalPreviewResult.Failed(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT)
    } catch (_: Exception) {
        return NativeEpubOriginalPreviewResult.Failed(NativeEpubOriginalPreviewIssue.ZIP)
    } finally {
        if (!delivered) {
            controller?.close()
            withContext(NonCancellable + Dispatchers.IO) { runCatching { session?.close() } }
        }
    }
}

/** View API for AndroidView/Dialog integration. States never contain book text, URLs or exceptions. */
@Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
class NativeEpubOriginalPreviewController internal constructor(
    activity: Activity,
    private val session: OriginalPreviewSession,
    initialStatistics: NativeEpubOriginalPreviewStatistics,
    private val limits: NativeEpubOriginalPreviewLimits,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(NativeEpubOriginalPreviewState(NativeEpubOriginalPreviewPhase.PREPARED, initialStatistics))
    val state: StateFlow<NativeEpubOriginalPreviewState> = mutableState.asStateFlow()
    private var closed = false
    private var started = false
    private var documentLoaded = false
    private var visualPending = false
    private var deadline: kotlinx.coroutines.Job? = null
    private var web: WebView? = null
    /** Access/mount the View on Main, as required by the Android View hierarchy. */
    val view: View get() { requireMain(); return requireNotNull(web) }

    private val preDraw = ViewTreeObserver.OnPreDrawListener { visualFence(); true }
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { start() }
        override fun onViewDetachedFromWindow(v: View) { dispose() }
    }

    init {
        requireMain()
        val created = try { WebView(activity) }
            catch (_: Exception) { throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.WEBVIEW) }
        web = created
        try {
            created.settings.apply {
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
                // Images are supplied only by our intercept response, with bounded ZIP bytes.
                blockNetworkImage = false
                loadsImagesAutomatically = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                mediaPlaybackRequiresUserGesture = true
                builtInZoomControls = true
                displayZoomControls = false
                textZoom = 100
                if (Build.VERSION.SDK_INT >= 26) safeBrowsingEnabled = false
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(created, false) // Per-view only.
            created.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) { request?.deny() }
                override fun onShowFileChooser(view: WebView?, callback: ValueCallback<Array<android.net.Uri>>?, parameters: FileChooserParams?): Boolean {
                    callback?.onReceiveValue(null); return true
                }
            }
            created.setDownloadListener { _, _, _, _, _ -> recordIssue(NativeEpubOriginalPreviewIssue.BLOCKED_NAVIGATION) }
            created.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    recordIssue(NativeEpubOriginalPreviewIssue.BLOCKED_NAVIGATION); return true
                }
                override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                    recordIssue(NativeEpubOriginalPreviewIssue.BLOCKED_NAVIGATION); return true
                }
                override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse =
                    intercept(request?.url?.toString(), request?.method, request?.isForMainFrame == true)
                override fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse =
                    intercept(url, "GET", url == session.chapterUrl || url == session.targetUrl)
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    requireMain()
                    if (url != session.chapterUrl && url != session.targetUrl) fail(NativeEpubOriginalPreviewIssue.BLOCKED_NAVIGATION)
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    requireMain()
                    if (closed || state.value.phase == NativeEpubOriginalPreviewPhase.FAILED) return
                    if (url != session.chapterUrl && url != session.targetUrl) { fail(NativeEpubOriginalPreviewIssue.BLOCKED_URL); return }
                    documentLoaded = true
                    mutableState.update { it.copy(phase = NativeEpubOriginalPreviewPhase.DOCUMENT_LOADED) }
                    visualFence() // This is not a MathML correctness test.
                }
                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) fail(NativeEpubOriginalPreviewIssue.WEBVIEW)
                    else recordIssue(NativeEpubOriginalPreviewIssue.WEBVIEW)
                }
                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
                    handler?.cancel(); fail(NativeEpubOriginalPreviewIssue.WEBVIEW)
                }
                override fun onReceivedHttpAuthRequest(view: WebView?, handler: HttpAuthHandler?, host: String?, realm: String?) {
                    handler?.cancel(); fail(NativeEpubOriginalPreviewIssue.BLOCKED_URL)
                }
                override fun onReceivedClientCertRequest(view: WebView?, request: ClientCertRequest?) {
                    request?.cancel(); fail(NativeEpubOriginalPreviewIssue.BLOCKED_URL)
                }
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    fail(NativeEpubOriginalPreviewIssue.RENDER_PROCESS)
                    dispose()
                    return true
                }
            }
            created.addOnAttachStateChangeListener(attachListener)
            created.viewTreeObserver.addOnPreDrawListener(preDraw)
        } catch (caught: Throwable) {
            web = null
            runCatching { created.destroy() }
            scope.cancel()
            if (caught is OutOfMemoryError) throw caught
            throw OriginalPreviewAbort(NativeEpubOriginalPreviewIssue.WEBVIEW)
        }
    }

    private fun start() {
        requireMain()
        if (closed || started) return
        started = true
        mutableState.update { it.copy(phase = NativeEpubOriginalPreviewPhase.LOADING) }
        deadline = scope.launch { delay(limits.timeoutMs); fail(NativeEpubOriginalPreviewIssue.TIMEOUT) }
        try { web?.loadUrl(session.targetUrl) } // Native #id scrolling, no JavaScript or reader position write.
        catch (_: Exception) { fail(NativeEpubOriginalPreviewIssue.WEBVIEW) }
    }

    private fun visualFence() {
        requireMain()
        val view = web ?: return
        if (closed || !documentLoaded || visualPending || state.value.phase != NativeEpubOriginalPreviewPhase.DOCUMENT_LOADED ||
            !view.isAttachedToWindow || view.visibility != View.VISIBLE || view.windowVisibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return
        visualPending = true
        try { view.postVisualStateCallback(1, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) {
                requireMain()
                visualPending = false
                if (closed || state.value.phase != NativeEpubOriginalPreviewPhase.DOCUMENT_LOADED) return
                if (!view.isAttachedToWindow || view.visibility != View.VISIBLE || view.windowVisibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return
                deadline?.cancel()
                mutableState.update { it.copy(phase = NativeEpubOriginalPreviewPhase.VISUAL_READY) }
            }
        }) } catch (_: Exception) {
            visualPending = false
            fail(NativeEpubOriginalPreviewIssue.WEBVIEW)
        }
    }

    private fun recordIssue(reason: NativeEpubOriginalPreviewIssue) {
        mutableState.update { current ->
            if (current.phase == NativeEpubOriginalPreviewPhase.CLOSED) current else
                current.copy(statistics = current.statistics.copy(issues = current.statistics.issues + reason))
        }
    }
    private fun fail(reason: NativeEpubOriginalPreviewIssue) {
        requireMain()
        if (closed || state.value.phase == NativeEpubOriginalPreviewPhase.FAILED) return
        deadline?.cancel()
        runCatching { web?.stopLoading() }
        mutableState.update { it.copy(phase = NativeEpubOriginalPreviewPhase.FAILED, failure = reason,
            statistics = it.statistics.copy(issues = it.statistics.issues + reason)) }
        // Stop and destroy on failure, not merely on eventual Dialog dismissal.
        dispose()
    }

    private fun intercept(url: String?, method: String?, mainFrame: Boolean): WebResourceResponse {
        // The platform callback normally runs on its IO thread. Fail closed if that contract changes.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            recordIssue(NativeEpubOriginalPreviewIssue.WEBVIEW)
            return emptyResponse()
        }
        var resource: OriginalPreviewResource? = null
        try {
            resource = if (url == null || method == null) {
                session.note(NativeEpubOriginalPreviewIssue.BLOCKED_URL); null
            } else session.resource(url, method, mainFrame)
            val statistics = session.statistics()
            mutableState.update { current ->
                if (current.phase == NativeEpubOriginalPreviewPhase.CLOSED) current else current.copy(
                    statistics = statistics.copy(issues = statistics.issues + current.statistics.issues))
            }
        } catch (_: OutOfMemoryError) {
            recordIssue(NativeEpubOriginalPreviewIssue.RESOURCE_LIMIT)
        } catch (_: Exception) {
            recordIssue(NativeEpubOriginalPreviewIssue.ZIP)
        }
        if (resource == null) {
            if (mainFrame) scope.launch { fail(NativeEpubOriginalPreviewIssue.BLOCKED_URL) }
            return emptyResponse()
        }
        return WebResourceResponse(resource.mime.value, if (resource.mime.text) "utf-8" else null, 200, "OK",
            mapOf("Content-Security-Policy" to session.csp, "X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store",
                "Referrer-Policy" to "no-referrer"), ByteArrayInputStream(resource.bytes))
    }

    /** Safe from a non-suspending Compose onDispose. Cleanup is owned by this controller. */
    fun dispose() { scope.launch { close() } }

    /** Idempotent; cancellation cannot interrupt Main teardown or IO ZIP closure. */
    suspend fun close() = withContext(NonCancellable + Dispatchers.Main.immediate) {
        requireMain()
        if (closed) return@withContext
        closed = true
        deadline?.cancel()
        val owned = web
        web = null
        try {
            if (owned != null) {
                runCatching { owned.removeOnAttachStateChangeListener(attachListener) }
                    .onFailure { recordIssue(NativeEpubOriginalPreviewIssue.WEBVIEW) }
                runCatching { if (owned.viewTreeObserver.isAlive) owned.viewTreeObserver.removeOnPreDrawListener(preDraw) }
                    .onFailure { recordIssue(NativeEpubOriginalPreviewIssue.WEBVIEW) }
                runCatching { owned.stopLoading() }.onFailure { recordIssue(NativeEpubOriginalPreviewIssue.WEBVIEW) }
                runCatching { (owned.parent as? ViewGroup)?.removeView(owned) }.onFailure { recordIssue(NativeEpubOriginalPreviewIssue.WEBVIEW) }
                runCatching { owned.destroy() }.onFailure { recordIssue(NativeEpubOriginalPreviewIssue.WEBVIEW) }
            }
        } finally {
            scope.cancel()
            val finalStatistics = withContext(Dispatchers.IO) {
                runCatching { session.close() }.onFailure { session.note(NativeEpubOriginalPreviewIssue.ZIP) }
                session.statistics()
            }
            mutableState.update { it.copy(
                statistics = finalStatistics.copy(issues = finalStatistics.issues + it.statistics.issues),
                phase = if (it.failure == null) NativeEpubOriginalPreviewPhase.CLOSED else NativeEpubOriginalPreviewPhase.FAILED) }
        }
    }
}

private fun emptyResponse() = WebResourceResponse("text/plain", "utf-8", 403, "Blocked",
    mapOf("Content-Security-Policy" to "default-src 'none'", "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
    ByteArrayInputStream(ByteArray(0)))

private fun requireMain() { check(Looper.myLooper() == Looper.getMainLooper()) }
