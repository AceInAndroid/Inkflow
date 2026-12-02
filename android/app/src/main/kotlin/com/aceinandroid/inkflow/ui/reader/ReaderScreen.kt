package com.aceinandroid.inkflow.ui.reader

import androidx.activity.compose.LocalActivity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aceinandroid.inkflow.AnnotationUndoResult
import com.aceinandroid.inkflow.BookDocument
import com.aceinandroid.inkflow.BookParser
import com.aceinandroid.inkflow.BookSearchHit
import com.aceinandroid.inkflow.BookSearcher
import com.aceinandroid.inkflow.BookStore
import com.aceinandroid.inkflow.DeviceReadingPosition
import com.aceinandroid.inkflow.EpubCfi
import com.aceinandroid.inkflow.EpubText
import com.aceinandroid.inkflow.Fb2Book
import com.aceinandroid.inkflow.MainActivity
import com.aceinandroid.inkflow.MarkdownBook
import com.aceinandroid.inkflow.MobiBook
import com.aceinandroid.inkflow.NarrationPlayback
import com.aceinandroid.inkflow.NarrationPlaybackService
import com.aceinandroid.inkflow.NarrationState
import com.aceinandroid.inkflow.NativeVocabularyStore
import com.aceinandroid.inkflow.ProgressSyncWorker
import com.aceinandroid.inkflow.R
import com.aceinandroid.inkflow.ReaderAppearance
import com.aceinandroid.inkflow.ReaderAppearanceDialog
import com.aceinandroid.inkflow.ReaderAppearanceStore
import com.aceinandroid.inkflow.ReaderControlsStore
import com.aceinandroid.inkflow.ReaderNarrationDialog
import com.aceinandroid.inkflow.ReaderSearchDialog
import com.aceinandroid.inkflow.ReaderTocDialog
import com.aceinandroid.inkflow.ReadingNoteWorkspaceStore
import com.aceinandroid.inkflow.NativeReadingSessions
import com.aceinandroid.inkflow.ReadingSessionTracker
import com.aceinandroid.inkflow.StoredAnnotation
import com.aceinandroid.inkflow.StoredBook
import com.aceinandroid.inkflow.StoredBookmark
import com.aceinandroid.inkflow.TxtChapterRuleStore
import com.aceinandroid.inkflow.VocabularyEnrichmentWorker
import com.aceinandroid.inkflow.pdfPageCount
import com.aceinandroid.inkflow.renderPdfPage
import com.aceinandroid.inkflow.ui.ai.QueryBackState
import com.aceinandroid.inkflow.ui.ai.QueryBackReaderAnchor
import com.aceinandroid.inkflow.ui.ai.QueryBackBar
import com.aceinandroid.inkflow.ui.ai.AiReadingSheet
import com.aceinandroid.inkflow.ui.ai.ReadingWorkspaceHost
import com.aceinandroid.inkflow.ai.NativeReadingActions
import com.aceinandroid.inkflow.NativeSyncIntegration
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import com.aceinandroid.inkflow.ui.ai.LookupSheet
import com.aceinandroid.inkflow.ui.theme.InkflowPalette
import com.aceinandroid.inkflow.ui.theme.LocalEInkConfig
import com.aceinandroid.inkflow.core.AutomaticReading
import com.aceinandroid.inkflow.core.AutomaticReadingState
import com.aceinandroid.inkflow.core.AutomaticReadingPause
import com.aceinandroid.inkflow.core.AiQuickAction
import com.aceinandroid.inkflow.core.PaginationSummary
import com.aceinandroid.inkflow.core.ReaderEngineMode
import com.aceinandroid.inkflow.core.ReadingContextSnapshot
import com.aceinandroid.inkflow.core.SentenceBoundaryResolver
import com.aceinandroid.inkflow.core.SelectionRangeController
import com.aceinandroid.inkflow.core.ReaderHighlightKind
import com.aceinandroid.inkflow.core.ReaderTransientHighlight
import com.aceinandroid.inkflow.core.ReaderTransientHighlights
import com.aceinandroid.inkflow.core.TextSelectionRange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val AnnotationColors = listOf("66CCFF", "FF0000", "00FF00", "EB3BFF", "FFD700")
private val forwardPageKeys = setOf(
    KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT,
    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE,
)
private val backwardPageKeys = setOf(
    KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_PAGE_UP,
)

private data class VocabularyDraft(
    val word: String,
    val sentence: String,
    val cfi: String,
    val chapterTitle: String,
    val initialDefinition: String = "",
)

internal data class QueryBackReaderLoadState(val current: Boolean, val loaded: Boolean)

/** Wait through parsing AND its queued position write before restoring the exact source anchor. */
internal suspend fun restoreQueryBackAfterLoad(
    states: Flow<QueryBackReaderLoadState>,
    restore: () -> Unit,
) {
    val ready = states.first { !it.current || it.loaded }
    if (ready.current) restore()
}

@Composable
fun ReaderScreen(
    book: StoredBook,
    store: BookStore,
    snackbar: SnackbarHostState,
    initialOffset: Int?,
    onBack: () -> Unit,
    openNarrationInitially: Boolean = false,
) {
    val context = LocalContext.current
    // One explicit book opening is one reading session. SavedState retains it through
    // language/rotation/process restoration; leaving the reader drops this saveable scope.
    val readingSessionId = rememberSaveable(book.id) { NativeReadingSessions.newId() }
    val appearanceStore = remember(context) { ReaderAppearanceStore(context) }
    var appearance by remember { mutableStateOf(appearanceStore.load()) }
    ReaderSystemBars(appearance)
    ReaderWindowBrightness()
    val appColorScheme = MaterialTheme.colorScheme
    MaterialTheme(colorScheme = appearance.colors) {
        ReaderContent(
            book = book,
            store = store,
            snackbar = snackbar,
            onBack = onBack,
            appearance = appearance,
            appColorScheme = appColorScheme,
            initialOffset = initialOffset,
            openNarrationInitially = openNarrationInitially,
            readingSessionId = readingSessionId,
            onAppearanceChange = { updated ->
                appearance = updated
                appearanceStore.save(updated)
            },
        )
    }
}

@Suppress("DEPRECATION")
@Composable
private fun ReaderSystemBars(appearance: ReaderAppearance) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val previousStatus = window.statusBarColor
        val previousNavigation = window.navigationBarColor
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        val previousLightStatus = controller.isAppearanceLightStatusBars
        val previousLightNavigation = controller.isAppearanceLightNavigationBars
        onDispose {
            window.statusBarColor = previousStatus
            window.navigationBarColor = previousNavigation
            controller.isAppearanceLightStatusBars = previousLightStatus
            controller.isAppearanceLightNavigationBars = previousLightNavigation
        }
    }
    SideEffect {
        window.statusBarColor = appearance.background.toArgb()
        window.navigationBarColor = appearance.background.toArgb()
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !appearance.isDark
        controller.isAppearanceLightNavigationBars = !appearance.isDark
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ReaderContent(
    book: StoredBook,
    store: BookStore,
    snackbar: SnackbarHostState,
    onBack: () -> Unit,
    appearance: ReaderAppearance,
    appColorScheme: androidx.compose.material3.ColorScheme,
    initialOffset: Int?,
    openNarrationInitially: Boolean,
    readingSessionId: String,
    onAppearanceChange: (ReaderAppearance) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val eInk = LocalEInkConfig.current
    val controlsStore = remember(context) { ReaderControlsStore(context) }
    var actualSpread by remember(book.id) { mutableStateOf(false) }
    var followsNarration by remember(book.id) { mutableStateOf(true) }
    var narrationNavigationTarget by remember(book.id) { mutableStateOf<Int?>(null) }
    var pageTurnAnimation by remember { mutableStateOf(controlsStore.pageTurnAnimation()) }
    var manualPageTurnToken by remember(book.id) { mutableIntStateOf(0) }
    var readerMenu by rememberSaveable(book.id) { mutableStateOf<ReaderMenuSection?>(null) }
    var openMaterialsRequest by rememberSaveable(book.id) { mutableIntStateOf(0) }
    var openMaterialsAsOutline by rememberSaveable(book.id) { mutableStateOf(false) }
    var spreadEnabled by remember { mutableStateOf(controlsStore.twoPageLayout()) }
    var swipeToTurnPage by remember { mutableStateOf(controlsStore.swipeToTurnPage()) }
    var edgeSelectionEnabled by remember { mutableStateOf(controlsStore.edgeSelectionEnabled()) }
    var fullScreenImage by remember(book.id) { mutableStateOf<Bitmap?>(null) }
    var readerImageDialogOpen by remember(book.id) { mutableStateOf(false) }
    val readerFontFamily = remember(context, appearance.font, appearance.customFontId) {
        ReaderAppearanceStore(context).fontFamily(appearance)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    var readingGeneration by remember(book.id) { mutableStateOf<Long?>(null) }
    var pendingPositionWrite by remember(book.id) { mutableStateOf<Job?>(null) }
    val readingSession = remember(book.id, readingSessionId) {
        ReadingSessionTracker(book.id, store, readingSessionId = readingSessionId)
    }
    val narrator = remember(book.id) { NarrationPlayback.obtain(context, book.id) }
    val narrationPrefix = "book:${book.id}:chapter:"
    fun narrationSourceChapter(id: String?): Int? = id?.takeIf { it.startsWith(narrationPrefix) }
        ?.removePrefix(narrationPrefix)?.toIntOrNull()
    var narrationChapter by remember(book.id) { mutableIntStateOf(narrationSourceChapter(narrator.sourceId) ?: book.position) }
    val noReadableText = stringResource(R.string.no_readable_text)

    DisposableEffect(narrator) { onDispose { NarrationPlayback.releaseIfIdle(book.id) } }
    DisposableEffect(lifecycleOwner, readingSession) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { readingGeneration = NativeSyncIntegration.readingStarted(); readingSession.resume() }
                Lifecycle.Event.ON_PAUSE -> readingSession.pause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { readingGeneration = NativeSyncIntegration.readingStarted(); readingSession.resume() }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            readingSession.close()
            val pending = pendingPositionWrite
            val generation = readingGeneration
            if (pending == null) NativeSyncIntegration.readingSaved(generation = generation)
            else pending.invokeOnCompletion { NativeSyncIntegration.readingSaved(generation = generation); ProgressSyncWorker.enqueue(context) }
        }
    }

    var engineMode by remember(book.id) {
        mutableStateOf(
            if (book.format == "epub" && isFixedLayoutEpub(book.file)) ReaderEngineMode.WEBVIEW_FALLBACK
            else controlsStore.readerEngineMode(),
        )
    }
    var chromeVisible by remember(book.id) { mutableStateOf(true) }
    // A process restart never starts a timer; only the explicit Start action enables it.
    var automaticReadingEnabled by remember(book.id) { mutableStateOf(false) }
    var automaticReadingSpeed by remember { mutableFloatStateOf(controlsStore.automaticReadingSpeed()) }
    var readerResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            readerResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var document by remember(book.id) { mutableStateOf<BookDocument?>(null) }
    var text by remember(book.id) { mutableStateOf("") }
    var readable by remember(book.id) { mutableStateOf<EpubText?>(null) }
    var pdfPage by remember(book.id) { mutableStateOf<Bitmap?>(null) }
    var pdfTextMode by remember(book.id) { mutableStateOf(book.format == "pdf" && initialOffset != null) }
    var pdfTextLoading by remember(book.id) { mutableStateOf(false) }
    var position by remember(book.id) { mutableIntStateOf(book.position) }
    var originalPreviewOpen by remember(book.id, position) { mutableStateOf(false) }
    var pageCount by remember(book.id) { mutableIntStateOf(0) }
    var error by remember(book.id) { mutableStateOf<String?>(null) }
    var initialChapterLoaded by remember(book.id) { mutableStateOf(false) }
    var loadedChapter by remember(book.id) { mutableIntStateOf(-1) }

    // Pagination & offset state
    var pagination by remember(book.id) { mutableStateOf<PaginationSummary?>(null) }
    var currentPage by remember(book.id) { mutableIntStateOf(0) }
    var openPreviousAtEnd by remember(book.id) { mutableStateOf(false) }
    var resumeOffset by remember(book.id) { mutableStateOf<Int?>(null) }
    var pendingCfi by remember(book.id) { mutableStateOf<String?>(null) }
    var pendingOffset by remember(book.id) { mutableStateOf(initialOffset) }
    var pendingFragment by remember(book.id) { mutableStateOf<String?>(null) }
    var currentCfi by remember(book.id) { mutableStateOf(book.cfi) }
    var currentOffset by remember(book.id) { mutableIntStateOf(0) }
    var directlySelectedEnd by remember(book.id, position) { mutableIntStateOf(0) }

    // Selection, AI, Lookup, Annotations, Bookmarks, Dialogs
    val transientHighlights = remember(book.id) { ReaderTransientHighlights(book.id) }
    var transientHighlight by remember(book.id) { mutableStateOf<ReaderTransientHighlight?>(null) }
    var pendingHighlight by remember(book.id) { mutableStateOf<ReaderTransientHighlight?>(null) }
    var selection by remember(book.id) { mutableStateOf<TextSelectionRange?>(null) }
    var webViewSelectedText by remember(book.id) { mutableStateOf<String?>(null) }
    var selectionMenu by remember(book.id) { mutableStateOf(false) }
    var aiPanelWidth by rememberSaveable(book.id) { mutableFloatStateOf(400f) }
    var aiSheetOpen by remember(book.id) { mutableStateOf(false) }
    var aiQuickAction by remember(book.id) { mutableStateOf<AiQuickAction?>(null) }
    var aiTranslation by remember(book.id) { mutableStateOf<com.aceinandroid.inkflow.core.translate.TranslationRequest?>(null) }
    var queryBack by remember(book.id) { mutableStateOf(QueryBackState(book.id)) }
    var queryBackReturnJob by remember(book.id) { mutableStateOf<Job?>(null) }
    var lookupQuery by remember(book.id) { mutableStateOf<String?>(null) }

    var bookmarks by remember(book.id) { mutableStateOf<List<StoredBookmark>>(emptyList()) }
    var annotations by remember(book.id) { mutableStateOf<List<StoredAnnotation>>(emptyList()) }
    var vocabularyDraft by remember(book.id) { mutableStateOf<VocabularyDraft?>(null) }
    var vocabularySaving by remember(book.id) { mutableStateOf(false) }
    var selectionStyleOpen by remember(book.id) { mutableStateOf(false) }
    var previewAnnotation by remember(book.id) { mutableStateOf<StoredAnnotation?>(null) }
    val renderedAnnotations = previewAnnotation?.let { preview -> annotations.filterNot { it.cfi == preview.cfi } + preview } ?: annotations
    var annotationDialog by remember(book.id) { mutableStateOf(false) }
    var annotationsDialog by remember(book.id) { mutableStateOf(false) }
    var editingAnnotation by remember(book.id) { mutableStateOf<StoredAnnotation?>(null) }
    var draftType by remember(book.id) { mutableStateOf("highlight") }
    var draftColor by remember(book.id) { mutableStateOf("66CCFF") }
    var draftNote by remember(book.id) { mutableStateOf("") }
    var draftCfi by remember(book.id) { mutableStateOf("") }
    var draftContent by remember(book.id) { mutableStateOf("") }
    var draftChapter by remember(book.id) { mutableStateOf("") }
    var annotationSaving by remember(book.id) { mutableStateOf(false) }
    var bookmarkDialog by remember(book.id) { mutableStateOf(false) }
    var bookmarkSaving by remember(book.id) { mutableStateOf(false) }
    var tocDialog by remember(book.id) { mutableStateOf(false) }
    var searchDialog by remember(book.id) { mutableStateOf(false) }
    var searchQuery by remember(book.id) { mutableStateOf("") }
    var searchResults by remember(book.id) { mutableStateOf<List<BookSearchHit>>(emptyList()) }
    var searching by remember(book.id) { mutableStateOf(false) }
    var appearanceDialog by remember(book.id) { mutableStateOf(false) }
    var brightnessDialog by rememberSaveable(book.id) { mutableStateOf(false) }
    var narrationDialog by rememberSaveable(book.id) { mutableStateOf(openNarrationInitially) }
    var preparingSpeech by remember(book.id) { mutableStateOf(false) }
    var speechRequest by remember(book.id) { mutableIntStateOf(0) }
    var autoNarrateTarget by remember(book.id) { mutableStateOf<Int?>(null) }
    var remoteOffer by remember(book.id) { mutableStateOf<DeviceReadingPosition?>(null) }
    var remoteOfferChecked by remember(book.id) { mutableStateOf(false) }
    var moreMenu by remember(book.id) { mutableStateOf(false) }

    val total = if (book.format == "pdf") pageCount else document?.chapters?.size ?: 0

    val activeSourceText: String = readable?.text ?: text
    LaunchedEffect(position, loadedChapter, activeSourceText, pendingHighlight) {
        val pending = pendingHighlight
        if (loadedChapter == position && pending?.chapterIndex == position) {
            if (pending.range.start >= 0 && pending.range.end <= activeSourceText.length && !pending.range.isEmpty) {
                transientHighlights.put(pending.copy(expiresAtMillis = if (eInk.enabled) null else android.os.SystemClock.elapsedRealtime() + 3000), activeSourceText.length)
            }
            pendingHighlight = null
        }
        transientHighlight = transientHighlights.visible(position, android.os.SystemClock.elapsedRealtime())
    }
    LaunchedEffect(transientHighlight) {
        transientHighlight?.expiresAtMillis?.let { expiry ->
            delay((expiry - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
            transientHighlight = transientHighlights.visible(position, android.os.SystemClock.elapsedRealtime())
        }
    }
    val selectionController = remember(book.id, position, activeSourceText) { SelectionRangeController(activeSourceText) }
    LaunchedEffect(selection, selectionController) {
        if (selection == null) selectionController.clear()
        else if (selectionController.snapshot?.range != selection) selectionController.begin(selection!!, currentPage)
    }
    val activeSelectedString: String? = remember(selection, webViewSelectedText, activeSourceText) {
        if (!webViewSelectedText.isNullOrBlank()) webViewSelectedText
        else selection?.let { sel ->
            val norm = sel.normalized()
            val s = norm.start.coerceIn(0, activeSourceText.length)
            val e = norm.end.coerceIn(s, activeSourceText.length)
            if (e > s) activeSourceText.substring(s, e) else null
        }
    }

    // All progress producers share one queue, including chapter loads and lifecycle flushes.
    fun enqueuePositionWrite(write: suspend () -> Unit): Job {
        val previousWrite = pendingPositionWrite
        return lifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            previousWrite?.join()
            runCatching { write() }
        }.also { pendingPositionWrite = it }
    }

    fun persistCurrentOffset(offset: Int): Job? {
        currentOffset = offset
        val chapters = document?.chapters ?: return null
        if (chapters.isEmpty() || (book.format != "pdf" && loadedChapter != position)) return null
        val chapterIndex = position
        val body = readable
        // Read the state cells at invocation, including callbacks retained by Compose effects.
        val textLength = (body?.text ?: text).length.coerceAtLeast(1)
        val cfi = if (book.format == "epub") {
            val base = chapters.getOrNull(chapterIndex)?.baseCfi ?: return null
            body?.cfiAt(base, offset) ?: return null
        } else null
        if (cfi != null) currentCfi = cfi
        return enqueuePositionWrite {
            if (cfi != null) {
                val progress = (chapterIndex + offset.toDouble() / body!!.text.length.coerceAtLeast(1)) / chapters.size
                store.savePosition(book.id, chapterIndex, cfi, progress)
            } else if (book.format != "pdf") {
                val progress = (chapterIndex + offset.toDouble() / textLength) / chapters.size
                store.saveTextPosition(book.id, chapterIndex, offset, progress)
            }
        }
    }

    val onChapterFinished: () -> Unit = {
        val next = narrationChapter + 1
        if (narrator.continuous && book.format != "pdf" && next < (document?.chapters?.size ?: 0)) {
            autoNarrateTarget = next
        }
    }

    // Reading and playback have independent positions. Browsing pauses following, never audio.
    LaunchedEffect(book.id, position) {
        if (narrationNavigationTarget != position && narrator.state in setOf(NarrationState.PLAYING, NarrationState.PAUSED, NarrationState.PREPARING)) {
            followsNarration = false
            speechRequest++
            preparingSpeech = false
        }
        narrationNavigationTarget = null
        loadedChapter = -1
    }

    // Inspect book metadata & chapters
    LaunchedEffect(book.id) {
        try {
            val inspected = withContext(Dispatchers.IO) {
                BookParser.inspect(
                    book.file,
                    book.title,
                    if (book.format == "txt") TxtChapterRuleStore(context).ruleForBook(book.id) else null,
                )
            }
            if (book.format == "epub") {
                position = EpubCfi.chapterIndex(book.cfi, inspected.chapters) ?: position
            }
            document = inspected
            bookmarks = withContext(Dispatchers.IO) { store.bookmarks(book.id) }
            annotations = withContext(Dispatchers.IO) { store.annotations(book.id) }
            if (book.format == "pdf") {
                pageCount = withContext(Dispatchers.IO) { pdfPageCount(book.file) }
                document = inspected.copy(toc = withContext(Dispatchers.IO) {
                    runCatching { readPdfOutline(book.file) }.getOrDefault(emptyList())
                })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "Cannot open book"
        }
    }

    // Freeze each keyed input at composition time. A null-document effect must not
    // observe a later inspect result, consume the resume anchor and load this chapter twice.
    val loadingDocument = document
    val loadingPosition = position
    val loadingPageCount = pageCount
    val loadingPdfTextMode = pdfTextMode
    // Load chapter content
    LaunchedEffect(book.id, loadingPosition, loadingDocument, loadingPageCount, loadingPdfTextMode) {
        val chapters = loadingDocument?.chapters ?: return@LaunchedEffect
        if (book.format != "pdf" && chapters.isEmpty()) return@LaunchedEffect
        // Navigation can update state before recomposition cancels this coroutine.
        // Check after suspension and before publishing or consuming the next target's anchor.
        fun isCurrentLoad() = document == loadingDocument && position == loadingPosition &&
            pageCount == loadingPageCount && pdfTextMode == loadingPdfTextMode
        if (!isCurrentLoad()) return@LaunchedEffect
        try {
            selection = null
            webViewSelectedText = null
            currentPage = 0
            pagination = null
            if (book.format == "pdf") {
                if (loadingPageCount > 0) {
                    val target = loadingPosition
                    val progress = (target + 1).toDouble() / loadingPageCount
                    enqueuePositionWrite { store.savePosition(book.id, target, progress = progress) }.join()
                    if (!isCurrentLoad()) return@LaunchedEffect
                }
                if (loadingPageCount > 0 && loadingPdfTextMode) {
                    pdfPage = null
                    pdfTextLoading = true
                    val loaded = withContext(Dispatchers.IO) { BookSearcher.readPdfPageText(book.file, loadingPosition.coerceIn(0, loadingPageCount - 1)) }
                    if (!isCurrentLoad()) return@LaunchedEffect
                    text = loaded
                    pdfTextLoading = false
                    resumeOffset = pendingOffset
                    pendingOffset = null
                } else if (loadingPageCount > 0) {
                    pdfPage = null
                    val loaded = withContext(Dispatchers.IO) { renderPdfPage(book.file, loadingPosition.coerceIn(0, loadingPageCount - 1)) }
                    if (!isCurrentLoad()) return@LaunchedEffect
                    pdfPage = loaded
                }
            } else {
                val chapter = chapters[loadingPosition.coerceIn(chapters.indices)]
                val chapterBaseCfi = chapter.baseCfi
                if (book.format == "epub") {
                    val loaded = withContext(Dispatchers.IO) { BookParser.readEpubText(book.file, chapter) }
                    if (!isCurrentLoad()) return@LaunchedEffect
                    readable = loaded
                    text = loaded.text
                    resumeOffset = resolveEpubResumeOffset(
                        loaded, pendingCfi, pendingFragment, pendingOffset,
                        book.cfi.takeIf { !initialChapterLoaded },
                    )
                    pendingCfi = null
                    pendingFragment = null
                    pendingOffset = null
                    currentOffset = resumeOffset ?: 0
                    currentCfi = chapterBaseCfi?.let { loaded.cfiAt(it, currentOffset) }.orEmpty()
                    if (chapterBaseCfi != null) {
                        val cfi = loaded.cfiAt(chapterBaseCfi, currentOffset)
                        if (cfi != null && (initialChapterLoaded || book.cfi.isBlank())) {
                            val target = loadingPosition
                            val progress = (target + currentOffset.toDouble() / loaded.text.length.coerceAtLeast(1)) / chapters.size
                            enqueuePositionWrite { store.savePosition(book.id, target, cfi, progress) }.join()
                        }
                    }
                } else {
                    if (book.format in setOf("mobi", "azw3", "md", "markdown", "fb2")) {
                        val loaded = withContext(Dispatchers.IO) {
                            when (book.format) {
                                "md", "markdown" -> MarkdownBook.readChapterText(book.file, chapter)
                                "fb2" -> Fb2Book.readChapterText(book.file, chapter)
                                else -> MobiBook.readChapterText(book.file, chapter)
                            }
                        }
                        if (!isCurrentLoad()) return@LaunchedEffect
                        val restored = pendingFragment?.let(loaded::anchorOffset) ?: pendingOffset
                            ?: if (!initialChapterLoaded) withContext(Dispatchers.IO) { store.textOffset(book.id, loadingPosition) } else null
                        if (!isCurrentLoad()) return@LaunchedEffect
                        readable = loaded
                        text = loaded.text
                        resumeOffset = restored
                        currentOffset = restored ?: 0
                    } else {
                        val loaded = withContext(Dispatchers.IO) { BookParser.readChapter(book.file, chapter) }
                        if (!isCurrentLoad()) return@LaunchedEffect
                        val restored = pendingOffset ?: if (book.format == "txt" && !initialChapterLoaded) {
                            withContext(Dispatchers.IO) { store.textOffset(book.id, loadingPosition) }
                        } else null
                        if (!isCurrentLoad()) return@LaunchedEffect
                        readable = null
                        text = loaded
                        resumeOffset = restored
                        currentOffset = restored ?: 0
                    }
                    pendingOffset = null
                    pendingFragment = null
                    val target = loadingPosition
                    val offset = currentOffset
                    val progress = (target + offset.toDouble() / text.length.coerceAtLeast(1)) / chapters.size
                    enqueuePositionWrite { store.saveTextPosition(book.id, target, offset, progress) }.join()
                }
                if (!isCurrentLoad()) return@LaunchedEffect
                initialChapterLoaded = true
                loadedChapter = loadingPosition
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (isCurrentLoad()) {
                pdfTextLoading = false
                error = failure.message ?: "Cannot read chapter"
            }
        }
    }

    // Apply resume offset or open-at-end once pagination is measured
    LaunchedEffect(pagination, resumeOffset, openPreviousAtEnd, loadedChapter, position) {
        if (book.format != "pdf" && loadedChapter != position) return@LaunchedEffect
        val summary = pagination ?: return@LaunchedEffect
        if (openPreviousAtEnd) {
            val lastIdx = (summary.pageCount - 1).coerceAtLeast(0)
            currentPage = lastIdx
            // The EPUB load also supplies an opening offset. Consume it here so a
            // second effect cannot override the explicit previous-chapter end.
            resumeOffset = null
            openPreviousAtEnd = false
            val sliceOffset = summary.pages.getOrNull(lastIdx)?.startOffset ?: 0
            persistCurrentOffset(sliceOffset)
        } else if (resumeOffset != null) {
            val targetPage = summary.pageIndexForOffset(resumeOffset!!)
            currentPage = targetPage
            resumeOffset = null
        }
    }

    // Remote progress sync offer
    LaunchedEffect(book.id, loadedChapter, document) {
        val chapters = document?.chapters ?: return@LaunchedEffect
        if (book.format != "epub" || loadedChapter < 0 || remoteOfferChecked) return@LaunchedEffect
        val candidate = withContext(Dispatchers.IO) { store.farthestOtherPosition(book.id) }
        remoteOfferChecked = true
        if (candidate != null && EpubCfi.chapterIndex(candidate.cfi, chapters) != null) {
            remoteOffer = candidate
        }
    }

    // Playback loads its own next chapter; reader navigation does not interrupt it.
    LaunchedEffect(autoNarrateTarget) {
        val target = autoNarrateTarget ?: return@LaunchedEffect
        val chapter = document?.chapters?.getOrNull(target) ?: return@LaunchedEffect
        preparingSpeech = true
        try {
            val body = withContext(Dispatchers.IO) { BookParser.readChapter(book.file, chapter) }
            narrationChapter = target
            if (followsNarration) {
                narrationNavigationTarget = target
                if (position == target) resumeOffset = 0 else { pendingOffset = 0; position = target }
            }
            if (body.replace('\uFFFC', ' ').isBlank()) onChapterFinished()
            else {
                narrator.updateMediaMetadata(book.title, chapter.title)
                narrator.playSource(body, narrationPrefix + target, onFinished = onChapterFinished)
                if (narrator.state in setOf(NarrationState.PLAYING, NarrationState.PREPARING))
                    NarrationPlaybackService.start(context, book.title)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { snackbar.showSnackbar(noReadableText) }
        finally { preparingSpeech = false; if (autoNarrateTarget == target) autoNarrateTarget = null }
    }

    LaunchedEffect(narrator.position, narrator.state, loadedChapter, followsNarration) {
        val spoken = narrator.position
        val speakingChapter = narrationSourceChapter(spoken?.sourceId)
        val range = spoken?.sentence ?: spoken?.paragraph
        if (spoken == null || speakingChapter == null || range == null || range.start >= range.end ||
            narrator.state !in setOf(NarrationState.PLAYING, NarrationState.PAUSED)) {
            transientHighlights.clear(ReaderHighlightKind.NARRATION)
        } else {
            transientHighlights.put(ReaderTransientHighlight(book.id, speakingChapter,
                TextSelectionRange(range.start, range.end), ReaderHighlightKind.NARRATION), spoken.sourceLength)
            if (followsNarration && narrator.state == NarrationState.PLAYING && selection == null && !aiSheetOpen) {
                if (speakingChapter != position) {
                    narrationNavigationTarget = speakingChapter
                    pendingOffset = spoken.offset
                    position = speakingChapter
                } else if (loadedChapter == position && pagination?.pageIndexForOffset(spoken.offset) != currentPage) {
                    resumeOffset = spoken.offset
                }
            }
        }
        transientHighlight = transientHighlights.visible(position, android.os.SystemClock.elapsedRealtime())
    }

    // Book search
    LaunchedEffect(book.id, document, searchDialog, searchQuery) {
        val inspected = document
        if (!searchDialog || searchQuery.isBlank() || inspected == null) {
            searchResults = emptyList()
            searching = false
            return@LaunchedEffect
        }
        searchResults = emptyList()
        searching = true
        try {
            delay(250)
            searchResults = withContext(Dispatchers.IO) {
                val searchContext = currentCoroutineContext()
                BookSearcher.search(book.file, inspected, searchQuery) { searchContext.ensureActive() }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            snackbar.showSnackbar(context.getString(R.string.language_error_search))
        } finally {
            searching = false
        }
    }

    fun currentAutomaticReadingState() = AutomaticReadingState(automaticReadingEnabled)
        .pause(AutomaticReadingPause.TOOLBAR, chromeVisible)
        .pause(AutomaticReadingPause.LIFECYCLE, !readerResumed)
        .pause(AutomaticReadingPause.SELECTION, selection != null || !webViewSelectedText.isNullOrBlank())
        .pause(AutomaticReadingPause.AI_SHEET, aiSheetOpen)
        .pause(AutomaticReadingPause.LOOKUP, lookupQuery != null)
        .pause(AutomaticReadingPause.NARRATION, narrator.state in setOf(NarrationState.PLAYING, NarrationState.PREPARING))
        .pause(AutomaticReadingPause.DIALOG, readerMenu != null || annotationDialog || annotationsDialog ||
            bookmarkDialog || tocDialog || searchDialog || appearanceDialog || brightnessDialog ||
            narrationDialog || moreMenu || remoteOffer != null || fullScreenImage != null || readerImageDialogOpen || originalPreviewOpen)
        .pause(AutomaticReadingPause.CONTENT_LOADING, loadedChapter != position || pagination == null ||
            book.format == "pdf" || engineMode != ReaderEngineMode.NATIVE_PAGED || error != null)
    val automaticReadingState = currentAutomaticReadingState()
    LaunchedEffect(automaticReadingState, automaticReadingSpeed, position, loadedChapter, activeSourceText, currentOffset) {
        transientHighlights.clear(ReaderHighlightKind.AUTO_READING)
        transientHighlight = transientHighlights.visible(position, android.os.SystemClock.elapsedRealtime())
        if (!currentAutomaticReadingState().advancing) return@LaunchedEffect
        val expectedChapter = position
        val expectedOffset = currentOffset
        val sentence = AutomaticReading.sentenceAtOrAfter(activeSourceText, expectedOffset)
        if (sentence != null) {
            transientHighlights.put(ReaderTransientHighlight(book.id, position, sentence,
                ReaderHighlightKind.AUTO_READING), activeSourceText.length)
            transientHighlight = transientHighlights.visible(position, android.os.SystemClock.elapsedRealtime())
            delay(AutomaticReading.dwellMillis(activeSourceText.substring(sentence.start, sentence.end), automaticReadingSpeed))
            // Recheck live state before writing: a pause can arrive before Compose cancels this effect.
            if (!currentAutomaticReadingState().advancing || position != expectedChapter ||
                currentOffset != expectedOffset || (readable?.text ?: text) != activeSourceText) return@LaunchedEffect
            val next = AutomaticReading.sentenceAtOrAfter(activeSourceText, sentence.end)
            if (next != null) {
                resumeOffset = next.start
                persistCurrentOffset(next.start)
                return@LaunchedEffect
            }
            persistCurrentOffset(activeSourceText.length)
        }
        if (position + 1 < total) {
            pendingOffset = 0
            position++
        } else automaticReadingEnabled = false
    }

    // Hardware & volume key turning
    val activity = LocalActivity.current as? MainActivity
    val turnPage: (Int) -> Boolean = { keyCode ->
        if (total == 0 || (book.format != "pdf" && loadedChapter != position) ||
            error != null || remoteOffer != null || annotationDialog || annotationsDialog ||
            bookmarkDialog || tocDialog || searchDialog || appearanceDialog || brightnessDialog ||
            narrationDialog || moreMenu || readerMenu != null || aiSheetOpen || lookupQuery != null
        ) false
        else if (selection != null || webViewSelectedText != null) {
            selection = null
            webViewSelectedText = null
            true
        } else {
            automaticReadingEnabled = false
            followsNarration = false
            val forward = keyCode in forwardPageKeys
            val summary = pagination
            // Pagination counts viewports; a spread already contains two leaves.
            val pageStep = 1
            val visiblePage = currentPage
            if (book.format != "pdf" && engineMode == ReaderEngineMode.NATIVE_PAGED && summary != null) {
                when {
                    forward && visiblePage + pageStep < summary.pageCount -> {
                        val nextPage = visiblePage + pageStep
                        manualPageTurnToken++
                        currentPage = nextPage
                        summary.pages.getOrNull(nextPage)?.startOffset?.let(::persistCurrentOffset)
                    }
                    !forward && visiblePage > 0 -> {
                        val prevPage = (visiblePage - pageStep).coerceAtLeast(0)
                        manualPageTurnToken++
                        currentPage = prevPage
                        summary.pages.getOrNull(prevPage)?.startOffset?.let(::persistCurrentOffset)
                    }
                    forward && position + 1 < total -> position++
                    !forward && position > 0 -> {
                        openPreviousAtEnd = true
                        position--
                    }
                }
            } else {
                when {
                    forward && position + 1 < total -> position++
                    !forward && position > 0 -> {
                        openPreviousAtEnd = book.format != "pdf"
                        position--
                    }
                }
            }
            true
        }
    }
    val latestTurnPage by rememberUpdatedState(turnPage)
    DisposableEffect(activity, book.id) {
        activity?.readerKeyHandler = { keyCode -> latestTurnPage(keyCode) }
        onDispose { activity?.readerKeyHandler = null }
    }

    // Lifecycle observers outlive recompositions; always capture the loaded chapter's current body.
    val latestPersistCurrentOffset by rememberUpdatedState<(Int) -> Job?>(::persistCurrentOffset)
    // Flush progress when going background
    DisposableEffect(lifecycleOwner, book.id) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                readingSession.pause()
                val save = latestPersistCurrentOffset(currentOffset)
                val generation = readingGeneration
                val afterSave = { NativeSyncIntegration.readingSaved(background = true, generation = generation); ProgressSyncWorker.enqueue(context) }
                if (save == null) afterSave() else save.invokeOnCompletion { afterSave() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val speakCurrent: () -> Unit = {
        val requestedPosition = position
        val request = ++speechRequest
        scope.launch {
            preparingSpeech = true
            try {
                val body = if (book.format == "pdf") withContext(Dispatchers.IO) {
                    BookSearcher.readPdfPageText(book.file, requestedPosition)
                } else activeSourceText
                if (request != speechRequest || requestedPosition != position) return@launch
                if (body.replace('\uFFFC', ' ').isBlank()) {
                    snackbar.showSnackbar(noReadableText)
                    return@launch
                }
                narrationChapter = requestedPosition
                followsNarration = true
                narrator.updateMediaMetadata(book.title, document?.chapters?.getOrNull(requestedPosition)?.title.orEmpty())
                narrator.playSource(body, narrationPrefix + requestedPosition,
                    if (book.format == "pdf") 0 else currentOffset, onChapterFinished)
                if (narrator.state in setOf(NarrationState.PLAYING, NarrationState.PREPARING)) {
                    NarrationPlaybackService.start(context, book.title)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                snackbar.showSnackbar(failure.message ?: noReadableText)
            } finally {
                if (request == speechRequest) preparingSpeech = false
            }
        }
    }

    val exitReader: () -> Unit = {
        readingSession.pause()
        val save = persistCurrentOffset(currentOffset)
        val generation = readingGeneration
        val afterSave = { NativeSyncIntegration.readingSaved(generation = generation); ProgressSyncWorker.enqueue(context) }
        if (save == null) afterSave() else save.invokeOnCompletion { afterSave() }
        narrator.stop()
        NarrationPlaybackService.stop(context)
        onBack()
    }

    BackHandler {
        when {
            selection != null || webViewSelectedText != null -> {
                selection = null
                webViewSelectedText = null
            }
            else -> exitReader()
        }
    }

    fun buildContextSnapshot(): ReadingContextSnapshot {
        val chapterTitle = document?.chapters?.getOrNull(position)?.title.orEmpty()
        val visibleEnd = if (book.format != "pdf" && engineMode == ReaderEngineMode.NATIVE_PAGED)
            pagination?.pages?.getOrNull(currentPage)?.endOffset ?: currentOffset else max(currentOffset, directlySelectedEnd)
        val readOffset = visibleEnd.coerceIn(0, activeSourceText.length)
        val readingProgress = if (total > 0)
            ((position + readOffset.toDouble() / activeSourceText.length.coerceAtLeast(1)) / total).coerceIn(0.0, 1.0)
            else 0.0
        val progressPct = (readingProgress * 100).toInt()
        val precedingEnd = (selection?.normalized()?.start ?: readOffset).coerceIn(0, readOffset)
        val preceding = activeSourceText.substring((precedingEnd - 1500).coerceAtLeast(0), precedingEnd)
        val selectedEnd = selection?.normalized()?.end ?: webViewSelectedText?.let { selected ->
            activeSourceText.substring(0, readOffset).indexOf(selected).takeIf { it >= 0 }?.plus(selected.length)
        }
        val selectionSafe = activeSelectedString.isNullOrBlank() || selectedEnd != null && selectedEnd <= readOffset
        return ReadingContextSnapshot(
            bookTitle = book.title,
            bookAuthor = book.author,
            chapterTitle = chapterTitle,
            selectedText = activeSelectedString.takeIf { selectionSafe },
            selectionWithinBoundary = selectionSafe,
            precedingContext = preceding,
            progressPercent = progressPct,
            readingProgress = readingProgress,
            chapterIndex = position,
            readOffset = readOffset,
        )
    }

    fun openVocabularyDraft(initialDef: String = "") {
        val selectedStr = activeSelectedString ?: return
        val chapterTitle = if (book.format == "pdf") context.getString(R.string.page_number, position + 1)
        else document?.chapters?.getOrNull(position)?.title ?: book.title
        val sel = selection?.normalized()
        val location = if (book.format == "epub" && sel != null) {
            val body = readable
            val base = document?.chapters?.getOrNull(position)?.baseCfi
            if (body != null && base != null) body.rangeCfiAt(base, sel.start, sel.end).orEmpty() else currentCfi
        } else if (book.format == "pdf" && sel != null) {
            "native:page:$position:${sel.start}"
        } else if (sel != null) {
            "native:chapter:$position:${sel.start}"
        } else currentCfi
        val sentence = if (sel != null) vocabularySentence(activeSourceText, sel.start, sel.end) else selectedStr
        vocabularyDraft = VocabularyDraft(selectedStr, sentence, location, chapterTitle, initialDef)
    }

    fun saveSelectionMark(type: String = draftType, color: String = draftColor) {
        if (annotationSaving) return
        val range = selection?.normalized() ?: return
        val body = readable ?: return
        val chapter = document?.chapters?.getOrNull(position) ?: return
        val base = chapter.baseCfi ?: return
        val location = body.rangeCfiAt(base, range.start, range.end) ?: return
        val content = body.text.substring(range.start.coerceIn(0, body.text.length), range.end.coerceIn(0, body.text.length))
        val previous = annotations.firstOrNull { it.cfi == location }
        val oldType = draftType; val oldColor = draftColor
        draftType = type; draftColor = color
        previewAnnotation = StoredAnnotation(previous?.id ?: -1, content, location, chapter.title, type, color, previous?.readerNote.orEmpty())
        annotationSaving = true
        scope.launch {
            try {
                val mutation = withContext(Dispatchers.IO) {
                    store.saveAnnotation(book.id, content, location, chapter.title, type, color, previous?.readerNote.orEmpty(), previous)
                }
                annotations = withContext(Dispatchers.IO) { store.annotations(book.id) }
                previewAnnotation = null; annotationSaving = false
                if (snackbar.showSnackbar(context.getString(R.string.annotation_saved), context.getString(R.string.undo)) == SnackbarResult.ActionPerformed) {
                    val result = withContext(Dispatchers.IO) { store.undoAnnotation(mutation.actionId) }
                    annotations = withContext(Dispatchers.IO) { store.annotations(book.id) }
                    if (result != AnnotationUndoResult.UNDONE) snackbar.showSnackbar(context.getString(R.string.annotation_undo_failed))
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                previewAnnotation = null; draftType = oldType; draftColor = oldColor
                snackbar.showSnackbar(context.getString(R.string.note_operation_failed))
            } finally { annotationSaving = false }
        }
    }

    fun editAnnotation(annotation: StoredAnnotation) {
        if (annotationSaving || annotation.id <= 0) return
        editingAnnotation = annotation
        draftCfi = annotation.cfi; draftContent = annotation.content; draftChapter = annotation.chapter
        draftType = annotation.type; draftColor = annotation.color; draftNote = annotation.readerNote
        annotationsDialog = false; annotationDialog = true
    }

    fun openAnnotationDraft() {
        val sel = selection?.normalized() ?: return
        val body = readable ?: return
        val chapter = document?.chapters?.getOrNull(position) ?: return
        val base = chapter.baseCfi ?: return
        draftCfi = body.rangeCfiAt(base, sel.start, sel.end) ?: return
        draftContent = body.text.substring(sel.start.coerceIn(0, body.text.length), sel.end.coerceIn(0, body.text.length))
        draftChapter = chapter.title
        editingAnnotation = annotations.firstOrNull { it.cfi == draftCfi }
        draftType = editingAnnotation?.type ?: draftType
        draftColor = editingAnnotation?.color ?: draftColor
        draftNote = editingAnnotation?.readerNote.orEmpty()
        annotationDialog = true
    }

    val bookmarkAnchor = readerBookmarkAnchor(book.format, position, currentOffset, currentCfi)
    val currentBookmark = bookmarks.firstOrNull { it.cfi == bookmarkAnchor }
    fun toggleBookmark(addOnly: Boolean = false) {
        if (bookmarkSaving || document == null || total <= 0) return
        val anchor = bookmarkAnchor ?: return
        val existing = currentBookmark
        if (addOnly && existing != null) return
        val chapterTitle = document?.chapters?.getOrNull(position)?.title.orEmpty()
        val source = activeSourceText
        val offset = currentOffset.coerceIn(0, source.length)
        val excerpt = source.substring(offset).replace("\uFFFC", "").trim().take(120)
            .ifBlank { chapterTitle.ifBlank { book.title } }
        val progress = if (book.format == "pdf") (position + 1).toDouble() / total
            else (position + offset.toDouble() / source.length.coerceAtLeast(1)) / total
        bookmarkSaving = true
        scope.launch {
            try {
                bookmarks = withContext(Dispatchers.IO) {
                    if (existing == null) store.addBookmark(book.id, anchor, chapterTitle, excerpt, progress)
                    else store.deleteBookmark(book.id, existing.id)
                    store.bookmarks(book.id)
                }
                snackbar.showSnackbar(context.getString(if (existing == null)
                    R.string.inkflow_bookmark_added else R.string.inkflow_bookmark_removed))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { snackbar.showSnackbar(context.getString(R.string.inkflow_bookmark_failed)) }
            finally { bookmarkSaving = false }
        }
    }

    ReadingWorkspaceHost(aiSheetOpen, aiPanelWidth) { workspaceDocked, readerModifier, workspaceWidth ->
        val showSpread = spreadEnabled && workspaceWidth >= 840.dp && !aiSheetOpen && engineMode == ReaderEngineMode.NATIVE_PAGED
        SideEffect {
            if (actualSpread != showSpread) { resumeOffset = currentOffset; actualSpread = showSpread }
        }
    Scaffold(
        modifier = readerModifier,
        containerColor = appearance.background,
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (activeSelectedString.isNullOrBlank() && !aiSheetOpen && readerMenu == null &&
                !annotationDialog && !annotationsDialog && !bookmarkDialog && !tocDialog && !searchDialog &&
                !appearanceDialog && !brightnessDialog && !narrationDialog && !moreMenu && lookupQuery == null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (automaticReadingEnabled) FilledTonalButton(onClick = { automaticReadingEnabled = false },
                        modifier = Modifier.heightIn(min = if (eInk.enabled) 56.dp else 48.dp)) {
                        Icon(Icons.Default.Stop, null)
                        Text(stringResource(R.string.inkflow_auto_stop))
                    }
                    FilledTonalButton(onClick = { aiQuickAction = null; aiSheetOpen = true },
                        modifier = Modifier.heightIn(min = if (eInk.enabled) 56.dp else 48.dp)) {
                        Icon(Icons.Default.AutoAwesome, stringResource(R.string.ai_assistant))
                        Text(stringResource(R.string.inkflow_quick_ai))
                    }
                    FilledTonalButton(onClick = { narrationDialog = true },
                        modifier = Modifier.heightIn(min = if (eInk.enabled) 56.dp else 48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.read_aloud))
                        Text(stringResource(R.string.inkflow_quick_listen))
                    }
                }
            }
        },
        topBar = {
            Column {
            if (chromeVisible) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = appearance.background.copy(alpha = 0.96f),
                        titleContentColor = appearance.foreground,
                        navigationIconContentColor = appearance.foreground,
                        actionIconContentColor = appearance.foreground,
                    ),
                    title = { Text(book.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        IconButton(onClick = exitReader) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                        }
                    },
                    actions = {
                        IconToggleButton(checked = currentBookmark != null,
                            enabled = !bookmarkSaving && bookmarkAnchor != null && total > 0,
                            onCheckedChange = { toggleBookmark() }) {
                            Icon(if (currentBookmark != null) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                stringResource(if (currentBookmark != null) R.string.delete_bookmark else R.string.add_bookmark))
                        }
                        if (document != null) {
                            IconButton(onClick = { searchDialog = true }) {
                                Icon(Icons.Default.Search, stringResource(R.string.search_in_book))
                            }
                        }
                        if (book.format == "pdf") {
                            IconToggleButton(
                                checked = pdfTextMode,
                                onCheckedChange = {
                                    if (it) pdfTextLoading = true
                                    pdfTextMode = it
                                },
                                enabled = pageCount > 0,
                            ) {
                                Icon(
                                    if (pdfTextMode) Icons.Default.Image else Icons.Default.TextFields,
                                    stringResource(if (pdfTextMode) R.string.pdf_page_mode else R.string.pdf_text_mode),
                                )
                            }
                        }
                        Box {
                            IconButton(onClick = { moreMenu = true }) {
                                Icon(Icons.Default.MoreVert, stringResource(R.string.more_reader_options))
                            }
                            DropdownMenu(expanded = moreMenu, onDismissRequest = { moreMenu = false }) {
                                if (document?.toc?.isNotEmpty() == true || book.format == "epub" && document != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.contents)) },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.List, null) },
                                        onClick = { moreMenu = false; tocDialog = true },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.inkflow_reader_brightness_title)) },
                                    leadingIcon = { Icon(Icons.Default.Tune, null) },
                                    onClick = { moreMenu = false; brightnessDialog = true },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.read_aloud)) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, null) },
                                    onClick = { moreMenu = false; narrationDialog = true },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.bookmarks)) },
                                    leadingIcon = { Icon(Icons.Default.Bookmarks, null) },
                                    onClick = { moreMenu = false; bookmarkDialog = true },
                                )
                                if (book.format == "epub") {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.annotations)) },
                                        leadingIcon = { Icon(Icons.Default.FormatUnderlined, null) },
                                        onClick = { moreMenu = false; annotationsDialog = true },
                                    )
                                }
                                if (book.format != "pdf") {
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(R.string.engine_native_paged) +
                                                    if (engineMode == ReaderEngineMode.NATIVE_PAGED) " ✓" else "",
                                            )
                                        },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.MenuBook, null) },
                                        onClick = {
                                            moreMenu = false
                                            engineMode = ReaderEngineMode.NATIVE_PAGED
                                            controlsStore.setReaderEngineMode(engineMode)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(R.string.engine_native_scroll) +
                                                    if (engineMode == ReaderEngineMode.NATIVE_SCROLL) " ✓" else "",
                                            )
                                        },
                                        leadingIcon = { Icon(Icons.Default.TextFields, null) },
                                        onClick = {
                                            moreMenu = false
                                            engineMode = ReaderEngineMode.NATIVE_SCROLL
                                            controlsStore.setReaderEngineMode(engineMode)
                                        },
                                    )
                                    if (book.format == "epub") {
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    stringResource(R.string.engine_webview_fallback) +
                                                        if (engineMode == ReaderEngineMode.WEBVIEW_FALLBACK) " ✓" else "",
                                                )
                                            },
                                            leadingIcon = { Icon(Icons.Default.Tune, null) },
                                            onClick = {
                                                moreMenu = false
                                                engineMode = ReaderEngineMode.WEBVIEW_FALLBACK
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    },
                )
            }
            if (queryBack.origin != null) MaterialTheme(colorScheme = appColorScheme) {
                QueryBackBar(onReturnToReading = {
                    automaticReadingEnabled = false
                    queryBackReturnJob?.cancel()
                    queryBack.origin?.takeIf { it.reader.bookId == book.id }?.let { origin ->
                        val anchor = origin.reader
                        if (anchor.chapterIndex != position) {
                            // Do not mistake an earlier visit to the target for this load completing.
                            loadedChapter = -1
                            pendingCfi = anchor.cfi.takeIf { book.format == "epub" && it.isNotBlank() }
                            pendingOffset = anchor.offset
                            position = anchor.chapterIndex
                        }
                        queryBackReturnJob = scope.launch {
                            restoreQueryBackAfterLoad(snapshotFlow {
                                QueryBackReaderLoadState(
                                    current = queryBack.origin === origin && position == anchor.chapterIndex,
                                    loaded = book.format == "pdf" || loadedChapter == anchor.chapterIndex,
                                )
                            }) {
                                // The loader may already have consumed the source's pending offset.
                                pendingCfi = null
                                pendingFragment = null
                                pendingOffset = null
                                resumeOffset = anchor.offset
                                persistCurrentOffset(anchor.offset)
                                transientHighlights.clear(ReaderHighlightKind.AI_SOURCE)
                                pendingHighlight = null
                                transientHighlight = transientHighlights.visible(position, android.os.SystemClock.elapsedRealtime())
                                queryBack = queryBack.clear()
                            }
                        }
                    }
                }, onReturnToAi = {
                    queryBackReturnJob?.cancel()
                    automaticReadingEnabled = false
                    queryBack = queryBack.returnToAi()
                    aiQuickAction = null
                    aiTranslation = null
                    aiSheetOpen = true
                }, onDismiss = {
                    queryBackReturnJob?.cancel()
                    queryBack = queryBack.clear()
                    transientHighlights.clear(ReaderHighlightKind.AI_SOURCE)
                    pendingHighlight = null
                    transientHighlight = transientHighlights.visible(position, android.os.SystemClock.elapsedRealtime())
                })
            }
            }
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(appearance.background.copy(alpha = 0.96f))) {
                // Edge selection action bar (low-distraction, E-INK friendly)
                if (!activeSelectedString.isNullOrBlank()) {
                    if (selectionStyleOpen && book.format == "epub" && selection != null) SelectionStyleCapsule(
                        draftType, draftColor, !annotationSaving, eInk.enabled,
                        onStyle = { saveSelectionMark(type = it) }, onColor = { saveSelectionMark(color = it) })
                    val capsuleColors = AssistChipDefaults.assistChipColors(
                        labelColor = if (eInk.enabled) appearance.foreground else Color.White,
                        leadingIconContentColor = if (eInk.enabled) appearance.foreground else Color.White)
                    Surface(
                        shape = RoundedCornerShape(if (eInk.enabled) 0.dp else 24.dp),
                        contentColor = if (eInk.enabled) appearance.foreground else Color.White,
                        color = if (eInk.enabled) appearance.background else Color(0xFF172033),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (book.format == "epub" && selection != null) {
                                    AssistChip(
                                        colors = capsuleColors,
                                        onClick = { selectionStyleOpen = !selectionStyleOpen; if (selectionStyleOpen) saveSelectionMark() },
                                        label = { Text(stringResource(R.string.highlight)) },
                                        leadingIcon = { Icon(Icons.Default.Edit, null, Modifier.size(16.dp)) },
                                    )
                                }
                                AssistChip(
                                        colors = capsuleColors,
                                    onClick = { lookupQuery = activeSelectedString },
                                    label = { Text(stringResource(R.string.lookup_word)) },
                                    leadingIcon = { Icon(Icons.Default.Search, null, Modifier.size(16.dp)) },
                                )
                                AssistChip(
                                        colors = capsuleColors,
                                    onClick = {
                                        aiQuickAction = AiQuickAction.EXPLAIN_SELECTION
                                        aiSheetOpen = true
                                    },
                                    label = { Text(stringResource(R.string.ai_explain)) },
                                    leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp)) },
                                )
                                AssistChip(
                                        colors = capsuleColors,
                                    onClick = { openVocabularyDraft() },
                                    label = { Text(stringResource(R.string.vocabulary_add)) },
                                    leadingIcon = { Icon(Icons.Default.School, null, Modifier.size(16.dp)) },
                                )
                                AssistChip(
                                        colors = capsuleColors,
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("Inkflow", activeSelectedString))
                                        scope.launch { snackbar.showSnackbar(context.getString(R.string.copied_to_clipboard)) }
                                    },
                                    label = { Text(stringResource(R.string.copy_text)) },
                                    leadingIcon = { Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp)) },
                                )
                                if (book.format == "epub" && selection != null) {
                                    AssistChip(onClick = { openAnnotationDraft() }, label = { Text(stringResource(R.string.annotation_note)) })
                                }
                                if (selection != null) {
                                    AssistChip(
                                        colors = capsuleColors,
                                        onClick = {
                                            SentenceBoundaryResolver.paragraphRangeAt(activeSourceText, selection!!.start)
                                                ?.let { selection = it }
                                        },
                                        label = { Text(stringResource(R.string.select_paragraph)) },
                                    )
                                }
                                IconButton(onClick = { selectionStyleOpen = false; selection = null; webViewSelectedText = null }) {
                                    Icon(Icons.Default.Close, stringResource(R.string.close))
                                }
                            }
                            selection?.let { selectedRange ->
                                SelectionRangeControls(selectionController, selectedRange, currentPage,
                                    pagination.takeIf { engineMode == ReaderEngineMode.NATIVE_PAGED && book.format != "pdf" },
                                    onChange = { selection = it },
                                    onShowPage = { target ->
                                        currentPage = target
                                        pagination?.pages?.getOrNull(target)?.startOffset?.let(::persistCurrentOffset)
                                    })
                            }
                        }
                    }
                }

                if (chromeVisible) {
                    HorizontalDivider(color = appearance.foreground.copy(alpha = 0.1f))
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = {
                                if (book.format == "pdf" && pdfTextMode) pdfTextLoading = true
                                position--
                            },
                            enabled = position > 0,
                        ) {
                            Icon(Icons.Default.ChevronLeft, stringResource(R.string.previous), tint = appearance.foreground)
                        }
                        Text(
                            text = if (total > 0) "${position + 1} / $total" else "",
                            modifier = Modifier.weight(1f),
                            color = appearance.foreground,
                        )
                        if (narrator.state == NarrationState.PLAYING || narrator.state == NarrationState.PAUSED) {
                            IconButton(onClick = {
                                if (narrator.state == NarrationState.PLAYING) narrator.pause() else narrator.resume()
                            }) {
                                Icon(
                                    if (narrator.state == NarrationState.PLAYING) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    stringResource(if (narrator.state == NarrationState.PLAYING) R.string.pause else R.string.play),
                                    tint = appearance.foreground,
                                )
                            }
                            IconButton(onClick = {
                                autoNarrateTarget = null; speechRequest++; preparingSpeech = false
                                narrator.stop(); NarrationPlaybackService.stop(context)
                            }) {
                                Icon(Icons.Default.Stop, stringResource(R.string.stop), tint = appearance.foreground)
                            }
                        }
                        if (selection != null) {
                            Box {
                                IconButton(onClick = { selectionMenu = true }) {
                                    Icon(Icons.Default.MoreVert, stringResource(R.string.selection_actions), tint = appearance.foreground)
                                }
                                DropdownMenu(expanded = selectionMenu, onDismissRequest = { selectionMenu = false }) {
                                    if (book.format == "epub") {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.add_annotation)) },
                                            leadingIcon = { Icon(Icons.Default.Edit, null) },
                                            onClick = { selectionMenu = false; openAnnotationDraft() },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vocabulary_add)) },
                                        leadingIcon = { Icon(Icons.Default.School, null) },
                                        onClick = { selectionMenu = false; openVocabularyDraft() },
                                    )
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                if (book.format == "pdf" && pdfTextMode) pdfTextLoading = true
                                position++
                            },
                            enabled = position + 1 < total,
                        ) {
                            Icon(Icons.Default.ChevronRight, stringResource(R.string.next), tint = appearance.foreground)
                        }
                    }
                    ReaderMenuBar(eInk.enabled) { readerMenu = it }
                }
            }
        },
    ) { insets ->
        when {
            error != null -> Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) { Text(error!!) }
            document == null || total == 0 || (book.format != "pdf" && loadedChapter != position) -> Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            book.format == "pdf" && pdfTextMode -> {
                if (pdfTextLoading) {
                    Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else if (text.isBlank()) {
                    Box(Modifier.fillMaxSize().padding(insets), contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.no_selectable_text), color = appearance.foreground)
                    }
                } else {
                    ReaderTextBackground(appearance, Modifier.fillMaxSize().padding(insets)) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp)) {
                            var fieldValue by remember(text) { mutableStateOf(TextFieldValue(text)) }
                            BasicTextField(
                                value = fieldValue,
                                onValueChange = { changed ->
                                    fieldValue = TextFieldValue(text, changed.selection)
                                    val s = min(changed.selection.start, changed.selection.end)
                                    val e = max(changed.selection.start, changed.selection.end)
                                    selection = if (s < e) TextSelectionRange(s, e) else null
                                    directlySelectedEnd = e
                                },
                                readOnly = true,
                                textStyle = TextStyle(
                                    fontSize = appearance.fontSize.sp,
                                    lineHeight = (appearance.fontSize * appearance.lineSpacing).sp,
                                    fontFamily = readerFontFamily,
                                    color = appearance.foreground,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
            book.format == "pdf" -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(insets)
                        .background(Color(0xFFE7E7E7))
                        .clickable { chromeVisible = !chromeVisible },
                    contentAlignment = Alignment.Center,
                ) {
                    if (pdfPage == null) CircularProgressIndicator()
                    else NativePdfPage(pdfPage!!,
                        onPrevious = { if (position > 0) position-- },
                        onNext = { if (position + 1 < total) position++ },
                        onToggleChrome = { chromeVisible = !chromeVisible },
                        onExpand = { fullScreenImage = pdfPage },
                        modifier = Modifier.fillMaxSize())
                }
            }
            book.format == "epub" && engineMode == ReaderEngineMode.WEBVIEW_FALLBACK -> {
                val chapter = document!!.chapters[position.coerceIn(document!!.chapters.indices)]
                DirectZipWebViewReader(
                    epubFile = book.file,
                    chapter = chapter,
                    appearance = appearance,
                    eInkMode = eInk.enabled,
                    onTextSelected = { selectedStr ->
                        webViewSelectedText = selectedStr.ifBlank { null }
                        val start = activeSourceText.indexOf(selectedStr)
                        // DOM selection is explicitly made in the displayed chapter; require a unique local match.
                        directlySelectedEnd = if (selectedStr.isNotBlank() && start >= 0 &&
                            activeSourceText.indexOf(selectedStr, start + 1) < 0) start + selectedStr.length else 0
                    },
                    onToggleChrome = { chromeVisible = !chromeVisible },
                    modifier = Modifier.fillMaxSize().padding(insets),
                )
            }
            engineMode == ReaderEngineMode.NATIVE_PAGED -> {
                val chapter = document!!.chapters[position.coerceIn(document!!.chapters.indices)]
                val chapterAnnotations = if (book.format == "epub") {
                    renderedAnnotations.filter { EpubCfi.chapterIndex(it.cfi, document!!.chapters) == position }
                } else emptyList()
                ReaderTextBackground(appearance, Modifier.fillMaxSize().padding(insets)) {
                    NativePagedReaderCanvas(
                        file = book.file,
                        chapter = chapter,
                        swipeToTurnPage = swipeToTurnPage,
                        pageTurnAnimation = pageTurnAnimation,
                        onImageDialogVisibilityChanged = { readerImageDialogOpen = it },
                        manualPageTurnToken = manualPageTurnToken,
                        chapterTitle = chapter.title,
                        chapterIndex = position,
                        totalChapters = total,
                        rawText = text,
                        epubText = readable,
                        annotations = chapterAnnotations,
                        onAnnotationClick = ::editAnnotation,
                        appearance = appearance,
                        fontFamily = readerFontFamily,
                        currentPage = currentPage,
                        anchorOffset = currentOffset,
                        spreadEnabled = showSpread,
                        selectionController = selectionController,
                        edgeSelectionEnabled = edgeSelectionEnabled && !eInk.enabled,
                        transientHighlight = transientHighlight,
                        onManualNavigation = { automaticReadingEnabled = false; followsNarration = false },
                        onLayoutReflow = { page, offset ->
                            // Reflow/restoration changes geometry, not reading progress.
                            currentPage = page
                            currentOffset = offset
                        },
                        selection = selection,
                        onPaginationReady = { pagination = it },
                        onPageChange = { newPage ->
                            currentPage = newPage
                            pagination?.pages?.getOrNull(newPage)?.startOffset?.let(::persistCurrentOffset)
                        },
                        onNextChapter = { if (position + 1 < total) position++ },
                        onPreviousChapter = {
                            if (position > 0) {
                                openPreviousAtEnd = true
                                position--
                            }
                        },
                        onToggleChrome = { chromeVisible = !chromeVisible },
                        onSelectionChange = { selection = it },
                    )
                }
            }
            else -> {
                val chapter = document!!.chapters[position.coerceIn(document!!.chapters.indices)]
                val chapterAnnotations = if (book.format == "epub") {
                    renderedAnnotations.filter { EpubCfi.chapterIndex(it.cfi, document!!.chapters) == position }
                } else emptyList()
                ReaderTextBackground(appearance, Modifier.fillMaxSize().padding(insets)) {
                    VirtualizedScrollReader(
                        chapterTitle = chapter.title,
                        showChapterHeading = book.format !in setOf("md", "markdown") || !chapter.hasHeading,
                        file = book.file,
                        chapter = chapter,
                        rawText = text,
                        epubText = readable,
                        annotations = chapterAnnotations,
                        onAnnotationClick = ::editAnnotation,
                        appearance = appearance,
                        fontFamily = readerFontFamily,
                        initialOffset = resumeOffset,
                        transientHighlight = transientHighlight,
                        onManualNavigation = { automaticReadingEnabled = false; followsNarration = false },
                        onOffsetSettled = { offset -> persistCurrentOffset(offset) },
                        onSelectionChange = { selection = it; directlySelectedEnd = it?.normalized()?.end ?: 0 },
                    )
                }
            }
        }
    }

    // --- Sheets & Dialogs ---

    // AI/settings chrome follows the App theme independently of the book's paper skin.
    MaterialTheme(colorScheme = appColorScheme) {
        AiReadingSheet(
            readingSessionId = readingSessionId,
            visible = aiSheetOpen,
            openMaterialsRequest = openMaterialsRequest,
            openMaterialsAsOutline = openMaterialsAsOutline,
            bookId = book.id,
            book = book,
            store = store,
            docked = workspaceDocked,
            panelWidth = aiPanelWidth,
            onPanelWidthChange = { aiPanelWidth = it.coerceIn(380f, 440f) },
            snapshot = buildContextSnapshot(),
            initialQuickAction = aiQuickAction,
            initialTranslation = aiTranslation,
            queryBackState = queryBack,
            onQueryBackInvalidated = { queryBackReturnJob?.cancel(); queryBack = queryBack.clear() },
            onOpenQueryBackSource = { source, aiAnchor ->
                queryBackReturnJob?.cancel()
                val chapters = document?.chapters.orEmpty()
                val target = source.chapterIndex.takeIf { it in chapters.indices }
                    ?: chapters.indexOfFirst { it.path == source.chapterHref }.takeIf { it >= 0 }
                if (target != null) {
                    if (!workspaceDocked) aiSheetOpen = false
                    automaticReadingEnabled = false
                    queryBack = queryBack.openSource(QueryBackReaderAnchor(book.id, position, currentOffset, currentCfi), aiAnchor)
                    val offset = (source.endOffset - source.text.length).coerceAtLeast(0)
                    followsNarration = false
                    pendingHighlight = ReaderTransientHighlight(book.id, target,
                        TextSelectionRange(offset, source.endOffset), ReaderHighlightKind.AI_SOURCE)
                    if (target == position) {
                        resumeOffset = offset
                        persistCurrentOffset(offset)
                    } else { pendingOffset = offset; position = target }
                    selection = null
                } else queryBack = queryBack.clear()
            },
            onSaveToNotes = { title, content, quote, source ->
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            NativeReadingActions(store).saveAiNote(book.id, title, content, quote, source, userAuthorized = true)
                        }
                        snackbar.showSnackbar(context.getString(R.string.ai_saved_to_notes))
                    } catch (failure: Exception) {
                        snackbar.showSnackbar(failure.message ?: context.getString(R.string.note_operation_failed))
                    }
                }
            },
            onDismiss = {
                aiSheetOpen = false
                aiQuickAction = null
                aiTranslation = null
            },
        )
    }

    } // ReadingWorkspaceHost

    lookupQuery?.let { queryText ->
        LookupSheet(
            query = queryText,
            store = store,
            onTranslationRequest = { request ->
                lookupQuery = null
                aiTranslation = request
                aiQuickAction = AiQuickAction.TRANSLATE_SELECTION
                aiSheetOpen = true
            },
            onAskAi = {
                lookupQuery = null
                aiTranslation = null
                aiQuickAction = AiQuickAction.EXPLAIN_SELECTION
                aiSheetOpen = true
            },
            onAddVocabulary = { def ->
                lookupQuery = null
                openVocabularyDraft(def)
            },
            onDismiss = { lookupQuery = null },
        )
    }

    remoteOffer?.let { offer ->
        AlertDialog(
            onDismissRequest = { remoteOffer = null },
            title = { Text(stringResource(R.string.remote_progress_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.remote_progress_message, (offer.progress * 100).roundToInt()))
                    offer.chapterTitle?.takeIf(String::isNotBlank)?.let {
                        Text(stringResource(R.string.remote_progress_chapter, it))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val chapters = document?.chapters.orEmpty()
                    val target = EpubCfi.chapterIndex(offer.cfi, chapters)
                    remoteOffer = null
                    if (target != null) {
                        if (target == position) {
                            val off = readable?.offsetForCfi(offer.cfi) ?: 0
                            resumeOffset = off
                            persistCurrentOffset(off)
                        } else {
                            pendingCfi = offer.cfi
                            position = target
                        }
                    }
                }) { Text(stringResource(R.string.jump_to_remote)) }
            },
            dismissButton = {
                TextButton(onClick = { remoteOffer = null }) { Text(stringResource(R.string.continue_here)) }
            },
        )
    }

    if (narrationDialog) {
        ReaderNarrationDialog(
            state = narrator.state,
            preparingText = preparingSpeech,
            rate = narrator.rate,
            pitch = narrator.pitch,
            voices = narrator.voices,
            selectedVoiceName = narrator.selectedVoiceName,
            continuous = narrator.continuous,
            onPlayPause = {
                when (narrator.state) {
                    NarrationState.PLAYING -> narrator.pause()
                    NarrationState.PAUSED -> narrator.resume()
                    else -> speakCurrent()
                }
            },
            onStop = {
                autoNarrateTarget = null; speechRequest++; preparingSpeech = false
                narrator.stop(); NarrationPlaybackService.stop(context)
            },
            onRateChange = narrator::updateRate,
            onPitchChange = narrator::updatePitch,
            onVoiceChange = { narrator.updateVoice(it) },
            onContinuousChange = narrator::updateContinuous,
            onDismiss = { narrationDialog = false },
            title = book.title,
            chapterTitle = document?.chapters?.getOrNull(narrationChapter)?.title.orEmpty(),
            cover = book.cover,
            position = narrator.position,
            sourceText = narrator.narrationText,
            onlineVoice = narrator.onlineEnabled,
            sleepTimerRemainingMillis = narrator.sleepTimerRemainingMillis,
            onSleepTimerChange = narrator::setSleepTimer,
            onListenFromReader = { speakCurrent() },
            onPreviousChapter = if (narrationChapter > 0 && book.format != "pdf") ({ autoNarrateTarget = narrationChapter - 1 }) else null,
            onNextChapter = if (narrationChapter + 1 < total && book.format != "pdf") ({ autoNarrateTarget = narrationChapter + 1 }) else null,
            onShowOriginal = narrator.originalSource?.let { original -> ({
                narrationSourceChapter(original.sourceId)?.let { chapter ->
                    followsNarration = false
                    if (chapter == position) resumeOffset = original.startOffset
                    else { pendingOffset = original.startOffset; position = chapter }
                    narrationDialog = false
                }
            }) },
            onShowCurrent = { offset ->
                followsNarration = true
                narrationNavigationTarget = narrationChapter
                if (narrationChapter == position) resumeOffset = offset
                else { pendingOffset = offset; position = narrationChapter }
                narrationDialog = false
            },
        )
    }

    fullScreenImage?.let { image -> ImageViewerDialog(image, onDismiss = { fullScreenImage = null }) }

    val originalPreviewSource = if (book.format == "epub")
        nativeOriginalPreviewSource(document?.chapters.orEmpty(), position, loadedChapter, readable) else null
    if (originalPreviewOpen) originalPreviewSource?.let { source ->
        NativeOriginalPreviewDialog(book.file, source.chapter, source.fragments,
            onDismiss = { originalPreviewOpen = false })
    }

    readerMenu?.let { section ->
        ReaderMenuSheet(section, position, total, currentOffset, activeSourceText.length,
            hasToc = document?.toc?.isNotEmpty() == true || book.format == "epub" && document != null,
            canSearch = document != null, canAnnotate = book.format == "epub",
            reflowable = book.format != "pdf" && engineMode != ReaderEngineMode.WEBVIEW_FALLBACK,
            paged = engineMode == ReaderEngineMode.NATIVE_PAGED,
            appearance = appearance, pageTurnAnimation = pageTurnAnimation, eInk = eInk.enabled,
            automaticReadingEnabled = automaticReadingEnabled, automaticReadingSpeed = automaticReadingSpeed,
            onAutomaticReading = {
                automaticReadingEnabled = !automaticReadingEnabled
                readerMenu = null
                if (automaticReadingEnabled) chromeVisible = false
            },
            onAutomaticReadingSpeed = { automaticReadingSpeed = it; controlsStore.setAutomaticReadingSpeed(it) },
            onDismiss = { readerMenu = null },
            onContents = { readerMenu = null; tocDialog = true },
            onSearch = { readerMenu = null; searchDialog = true },
            onOutline = if (book.format == "epub" && document != null) ({
                readerMenu = null
                openMaterialsAsOutline = true
                openMaterialsRequest++
                aiQuickAction = null
                aiSheetOpen = true
            }) else null,
            onAnnotations = { readerMenu = null; annotationsDialog = true },
            onBookmarks = { readerMenu = null; bookmarkDialog = true },
            onMaterials = { readerMenu = null; openMaterialsAsOutline = false; openMaterialsRequest++; aiQuickAction = null; aiSheetOpen = true },
            onChapter = { target -> if (target != position) { followsNarration = false; position = target } },
            onOffset = { offset -> followsNarration = false; resumeOffset = offset; persistCurrentOffset(offset) },
            onBrightness = { readerMenu = null; brightnessDialog = true },
            onAppearance = onAppearanceChange,
            onTypesetting = { readerMenu = null; appearanceDialog = true },
            onPageTurnAnimation = { pageTurnAnimation = it; controlsStore.setPageTurnAnimation(it) },
            onOriginalContent = if (originalPreviewSource != null) ({
                // Recheck the state at activation as a chapter load may have started.
                if (nativeOriginalPreviewSource(document?.chapters.orEmpty(), position, loadedChapter, readable) != null) {
                    readerMenu = null; originalPreviewOpen = true
                }
            }) else null)
    }

    if (brightnessDialog) ReaderBrightnessDialog(onDismiss = { brightnessDialog = false })

    if (appearanceDialog) {
        ReaderAppearanceDialog(
            appearance = appearance,
            swipeToTurnPage = swipeToTurnPage,
            spreadEnabled = spreadEnabled,
            edgeSelectionEnabled = edgeSelectionEnabled,
            onEdgeSelectionChange = { edgeSelectionEnabled = it; controlsStore.setEdgeSelectionEnabled(it) },
            onSpreadChange = { resumeOffset = currentOffset; spreadEnabled = it; controlsStore.setTwoPageLayout(it) },
            onSwipeToTurnPageChange = { swipeToTurnPage = it; controlsStore.setSwipeToTurnPage(it) },
            onChange = { updated ->
                if (updated.fontSize != appearance.fontSize || updated.lineSpacing != appearance.lineSpacing ||
                    updated.font != appearance.font || updated.customFontId != appearance.customFontId ||
                    updated.cjkFont != appearance.cjkFont || updated.latinFont != appearance.latinFont ||
                    updated.pageMargin != appearance.pageMargin || updated.paragraphSpacing != appearance.paragraphSpacing ||
                    updated.firstLineIndent != appearance.firstLineIndent || updated.alignment != appearance.alignment ||
                    updated.showHeader != appearance.showHeader || updated.showFooter != appearance.showFooter
                ) {
                    resumeOffset = currentOffset
                }
                onAppearanceChange(updated)
            },
            onDismiss = { appearanceDialog = false },
        )
    }

    if (tocDialog) document?.let { inspected ->
        ReaderTocDialog(inspected, position, onDismiss = { tocDialog = false },
            onOutline = if (book.format == "epub") ({
                tocDialog = false
                openMaterialsAsOutline = true
                openMaterialsRequest++
                aiQuickAction = null
                aiSheetOpen = true
            }) else null, onNavigate = { entry ->
            tocDialog = false
            if (book.format == "pdf") {
                position = entry.chapterIndex.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            } else if (entry.chapterIndex == position) {
                val offset = entry.fragment?.let { readable?.anchorOffset(it) } ?: 0
                resumeOffset = offset
                persistCurrentOffset(offset)
            } else {
                pendingFragment = entry.fragment
                position = entry.chapterIndex
            }
        })
    }

    if (searchDialog) {
        ReaderSearchDialog(searchQuery, { searchQuery = it }, searching, searchResults, onDismiss = { searchDialog = false }) { hit ->
            searchDialog = false
            followsNarration = false
            if (searchQuery.isNotBlank()) pendingHighlight = ReaderTransientHighlight(book.id, hit.chapterIndex,
                TextSelectionRange(hit.offset, hit.offset + searchQuery.length), ReaderHighlightKind.SEARCH)
            if (book.format == "pdf") {
                resumeOffset = hit.offset
                if (!pdfTextMode || hit.chapterIndex != position) pdfTextLoading = true
                pdfTextMode = true
                position = hit.chapterIndex
            } else if (book.format != "epub") {
                if (hit.chapterIndex == position) resumeOffset = hit.offset
                else {
                    pendingOffset = hit.offset
                    position = hit.chapterIndex
                }
            } else {
                if (hit.chapterIndex == position) resumeOffset = hit.offset
                else {
                    pendingCfi = hit.cfi
                    position = hit.chapterIndex
                }
            }
        }
    }

    if (annotationsDialog) {
        AlertDialog(
            onDismissRequest = { annotationsDialog = false },
            title = { Text(stringResource(R.string.annotations)) },
            text = {
                if (annotations.isEmpty()) Text(stringResource(R.string.no_annotations))
                else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(annotations, key = { it.id }) { annotation ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = {
                                    val chapters = document?.chapters.orEmpty()
                                    val target = EpubCfi.chapterIndex(annotation.cfi, chapters) ?: return@TextButton
                                    annotationsDialog = false
                                    if (target == position) {
                                        resumeOffset = readable?.offsetForCfi(annotation.cfi) ?: 0
                                    } else {
                                        pendingCfi = annotation.cfi
                                        position = target
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(annotation.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        annotation.readerNote.ifBlank { annotation.chapter },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = InkflowPalette.Accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            IconButton(onClick = {
                                editingAnnotation = annotation
                                draftCfi = annotation.cfi
                                draftContent = annotation.content
                                draftChapter = annotation.chapter
                                draftType = annotation.type
                                draftColor = annotation.color
                                draftNote = annotation.readerNote
                                annotationsDialog = false
                                annotationDialog = true
                            }) { Icon(Icons.Default.Edit, stringResource(R.string.edit_annotation)) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { annotationsDialog = false }) { Text(stringResource(R.string.close)) } },
        )
    }

    vocabularyDraft?.let { draft ->
        var word by remember(draft) { mutableStateOf(draft.word.trim()) }
        var definition by remember(draft) { mutableStateOf(draft.initialDefinition) }
        AlertDialog(
            onDismissRequest = { if (!vocabularySaving) vocabularyDraft = null },
            title = { Text(stringResource(R.string.vocabulary_add)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(word, { word = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.vocabulary_word)) })
                    OutlinedTextField(definition, { definition = it }, Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.vocabulary_definition)) })
                    Text(draft.sentence, maxLines = 5, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !vocabularySaving && word.isNotBlank() && word.length <= 80,
                    onClick = {
                        vocabularySaving = true
                        scope.launch {
                            try {
                                val added = withContext(Dispatchers.IO) {
                                    NativeVocabularyStore(store).add(book, draft.chapterTitle, word, draft.sentence, draft.cfi, definition)
                                }
                                if (added) runCatching { VocabularyEnrichmentWorker.enqueue(context, word) }
                                vocabularyDraft = null
                                selection = null
                                webViewSelectedText = null
                                snackbar.showSnackbar(context.getString(if (added) R.string.vocabulary_added else R.string.vocabulary_exists))
                            } catch (failure: Exception) {
                                snackbar.showSnackbar(failure.message ?: context.getString(R.string.vocabulary_add_failed))
                            } finally {
                                vocabularySaving = false
                            }
                        }
                    },
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(enabled = !vocabularySaving, onClick = { vocabularyDraft = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }

    if (annotationDialog) {
        AlertDialog(
            onDismissRequest = { if (!annotationSaving) annotationDialog = false },
            title = { Text(stringResource(if (editingAnnotation == null) R.string.add_annotation else R.string.edit_annotation)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(draftContent, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = draftType == "highlight", onClick = { draftType = "highlight" },
                            label = { Text(stringResource(R.string.highlight)) })
                        FilterChip(selected = draftType == "underline", onClick = { draftType = "underline" },
                            label = { Text(stringResource(R.string.underline)) })
                        FilterChip(selected = draftType == "wavy", onClick = { draftType = "wavy" },
                            label = { Text(stringResource(R.string.inkflow_mark_wavy)) })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AnnotationColors.forEach { hex ->
                            val color = Color(0xFF000000 or hex.toLong(16))
                            Box(
                                Modifier
                                    .size(32.dp)
                                    .border(if (draftColor == hex) 3.dp else 1.dp, InkflowPalette.Ink)
                                    .background(color)
                                    .clickable { draftColor = hex }
                                    .semantics { contentDescription = "#$hex" },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = draftNote,
                        onValueChange = { draftNote = it },
                        label = { Text(stringResource(R.string.annotation_note)) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !annotationSaving,
                    onClick = {
                        annotationSaving = true
                        scope.launch {
                            try {
                                val mutation = withContext(Dispatchers.IO) {
                                    store.saveAnnotation(book.id, draftContent, draftCfi, draftChapter, draftType, draftColor, draftNote, editingAnnotation)
                                }
                                annotations = withContext(Dispatchers.IO) { store.annotations(book.id) }
                                annotationDialog = false
                                selection = null
                                if (snackbar.showSnackbar(context.getString(R.string.annotation_saved), context.getString(R.string.undo)) == SnackbarResult.ActionPerformed) {
                                    val result = withContext(Dispatchers.IO) { store.undoAnnotation(mutation.actionId) }
                                    annotations = withContext(Dispatchers.IO) { store.annotations(book.id) }
                                    if (result != AnnotationUndoResult.UNDONE) {
                                        snackbar.showSnackbar(context.getString(R.string.annotation_undo_failed))
                                    }
                                }
                            } catch (failure: Exception) {
                                snackbar.showSnackbar(context.getString(R.string.language_error_save_annotation))
                            } finally {
                                annotationSaving = false
                            }
                        }
                    },
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                Row {
                    editingAnnotation?.let { annotation ->
                        TextButton(
                            enabled = !annotationSaving,
                            onClick = {
                                annotationSaving = true
                                scope.launch {
                                    try {
                                        val actionId = withContext(Dispatchers.IO) { store.deleteAnnotation(book.id, annotation) }
                                        annotations = withContext(Dispatchers.IO) { store.annotations(book.id) }
                                        annotationDialog = false
                                        if (snackbar.showSnackbar(context.getString(R.string.annotation_deleted), context.getString(R.string.undo)) == SnackbarResult.ActionPerformed) {
                                            val result = withContext(Dispatchers.IO) { store.undoAnnotation(actionId) }
                                            annotations = withContext(Dispatchers.IO) { store.annotations(book.id) }
                                            if (result != AnnotationUndoResult.UNDONE) {
                                                snackbar.showSnackbar(context.getString(R.string.annotation_undo_failed))
                                            }
                                        }
                                    } catch (failure: Exception) {
                                        snackbar.showSnackbar(context.getString(R.string.language_error_delete_annotation))
                                    } finally {
                                        annotationSaving = false
                                    }
                                }
                            },
                        ) { Text(stringResource(R.string.delete_annotation)) }
                    }
                    TextButton(enabled = !annotationSaving, onClick = { annotationDialog = false }) {
                        Text(stringResource(R.string.close))
                    }
                }
            },
        )
    }

    if (bookmarkDialog) {
        AlertDialog(
            onDismissRequest = { bookmarkDialog = false },
            title = { Text(stringResource(R.string.bookmarks)) },
            text = {
                if (bookmarks.isEmpty()) Text(stringResource(R.string.no_bookmarks))
                else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(bookmarks, key = { it.id }) { bookmark ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = {
                                    val chapters = document?.chapters.orEmpty()
                                    val native = nativeBookmarkTarget(bookmark.cfi, book.format, total)
                                    val target = if (book.format == "epub") {
                                        EpubCfi.chapterIndex(bookmark.cfi, chapters)
                                    } else native?.chapter
                                    if (target == null) return@TextButton
                                    bookmarkDialog = false
                                    followsNarration = false
                                    if (book.format == "pdf") position = target
                                    else if (book.format != "epub") {
                                        val offset = native?.offset ?: return@TextButton
                                        if (target == position) { resumeOffset = offset; persistCurrentOffset(offset) }
                                        else { pendingOffset = offset; position = target }
                                    } else {
                                        if (target == position) resumeOffset = readable?.offsetForCfi(bookmark.cfi) ?: 0
                                        else { pendingCfi = bookmark.cfi; position = target }
                                        enqueuePositionWrite { store.savePosition(book.id, target, bookmark.cfi, bookmark.percentage) }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(bookmark.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(bookmark.chapter, style = MaterialTheme.typography.bodySmall, color = InkflowPalette.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { store.deleteBookmark(book.id, bookmark.id) }
                                    bookmarks = withContext(Dispatchers.IO) { store.bookmarks(book.id) }
                                }
                            }) { Icon(Icons.Default.Delete, stringResource(R.string.delete_bookmark)) }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !bookmarkSaving && bookmarkAnchor != null && currentBookmark == null && total > 0,
                    onClick = { toggleBookmark(addOnly = true) },
                ) {
                    Icon(Icons.Default.Add, null)
                    Text(stringResource(R.string.add_bookmark))
                }
            },
            dismissButton = { TextButton(onClick = { bookmarkDialog = false }) { Text(stringResource(R.string.close)) } },
        )
    }
}

@Composable
private fun ReaderTextBackground(
    appearance: ReaderAppearance,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val image = appearance.backgroundImage
    val bitmap by produceState<Bitmap?>(null, context, image, appearance.isDark) {
        value = if (image == null) null else withContext(Dispatchers.IO) {
            ReaderAppearanceStore(context).bitmap(image, appearance.isDark)
        }
    }
    Box(modifier.background(appearance.background)) {
        if (image != null && bitmap != null) {
            val alignment = when (image.alignment) {
                "top" -> Alignment.TopCenter
                "bottom" -> Alignment.BottomCenter
                "left" -> Alignment.CenterStart
                "right" -> Alignment.CenterEnd
                else -> Alignment.Center
            }
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize().blur(image.blur.dp),
                alignment = alignment,
                contentScale = if (image.fit == "stretch") ContentScale.FillBounds else ContentScale.Crop,
                alpha = image.opacity,
            )
        }
        content()
    }
}

private fun vocabularySentence(text: String, start: Int, end: Int): String {
    val boundaries = charArrayOf('\n', '.', '!', '?', '。', '！', '？')
    val before = text.lastIndexOfAny(boundaries, startIndex = (start - 1).coerceAtLeast(0))
    val after = text.indexOfAny(boundaries, startIndex = end.coerceIn(0, text.length))
    val from = maxOf(0, start - 160, before + 1)
    val until = minOf(text.length, end + 160, if (after < 0) text.length else after + 1)
    return text.substring(from.coerceIn(0, text.length), until.coerceIn(from.coerceIn(0, text.length), text.length)).trim()
}
